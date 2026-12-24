package com.example.shiina.cap.phone.shell

import com.example.shiina.diagnostics.DiagLog

import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import android.util.Log
import android.view.Display
import android.view.KeyCharacterMap
import android.view.Surface
import com.example.shiina.core.device.shell.DevtoolsSocket
import com.example.shiina.core.device.shell.HelperHandoff
import com.example.shiina.core.device.shell.KeyInjection
import com.example.shiina.core.screen.uistate.AppCopies
import com.example.shiina.device.MainScreen
import com.example.shiina.device.SystemPackages
import java.io.File
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess
import com.example.shiina.shell.IShiinaShell

/**
 * Runs resident as shell (uid 2000), holding the agent's virtual display, in the built-in helper process ([HelperMain]).
 * When the process ends, the virtual display and the apps on it are destroyed together, so it must stay resident rather than run as one-shot commands.
 *
 * Hidden interfaces are all called by reflection, falling back to shell commands with the same effect when reflection fails.
 */
class ShellService(
    /** Only calls from this uid (Shiina) are accepted. */
    internal val allowedUid: Int,
    /** Directory for the mute ledger; a location shell identity can write. */
    stateDir: File = File("/data/local/tmp"),
) : IShiinaShell.Stub() {
    internal val context: Context = ShellContext.create()
    internal val displays = HashMap<Int, VirtualDisplay>()
    internal var orientationWatch: DisplayOrientationWatch? = null
    internal val requestedOrientations = ConcurrentHashMap<Int, Int>()
    /** Muted package -> PLAY_AUDIO mode before muting ("default" means previously unset), kept in [stateDir], resumed at next start after a process kill. */
    internal val muted = AudioMuteLedger(File(stateDir, "shiina_audio_mute_$allowedUid"))
    /** Key for players given a silence curve when PLAY_AUDIO cannot stop them ([AppAudioKey]) -> player ids silenced; removed together when PLAY_AUDIO is restored. */
    internal val silencedPlayers = HashMap<String, MutableSet<Int>>()
    internal val callAudio = ShellCallAudio(context)
    // Bundle copies nested PFDs into the reply but does not close the server originals. Close after writing the reply,
    // otherwise the audio thread never receives EOF when the client closes the pipe.
    internal val returnedCallPipes = ThreadLocal<List<ParcelFileDescriptor>>()
    internal data class FilePolicyState(val session: String, val revision: Long, val roots: List<String>, val recursive: List<Boolean>, val policy: DeviceFilePolicy)
    internal val filePolicyLock = Any()
    @Volatile internal var filePolicy: FilePolicyState? = null
    /** Shiina's user: the original copy of the app is installed here; other users' copies are separate copies (clones, work profiles). */
    internal val myUser = allowedUid / PER_USER_RANGE

    // getSystemService cannot be used: the DisplayManager obtained that way is bound to the system context, and its package name does not match the shell uid.
    @SuppressLint("PrivateApi")
    internal val displayManager: DisplayManager =
        DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
            .apply { isAccessible = true }.newInstance(context)

    // The clipboard must be accessed under the shell package name (the system only honors the "no copied overlay" mark for clipboards from shell); reads bypass the Settings query inside ClipboardManager that a shell process cannot pass.
    internal val clipboard = ShellClipboard(context)
    internal val clipLock = Any()
    /** Between occupancy check and launch, another task's launch cannot interleave: when two tasks launch the same app at once only one can succeed. */
    internal val launchLock = Any()
    /** The user's clipboard before setClipText (null means it really was empty; unreadable ones are never swapped out); [clipSaved] false means nothing awaits restore. */
    internal var savedClip: ClipData? = null
    internal var clipSaved = false
    /** The last text Shiina put in; before restoring, use it to judge whether the clipboard is still Shiina's (if the user copied something else meanwhile, leave it). */
    internal var ourText: String? = null

    internal val taskManager: Any by lazy {
        Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!!
    }

    /**
     * IActivityTaskManager.startActivityAsUser as this system spells it: 12 parameters on
     * API 31+ (with a callingFeatureId after the package name), 11 on API 29-30 without it.
     * Looked up once and kept (Binder classes have hundreds of methods). When absent it
     * throws on every use and callers fall back to other paths.
     */
    internal val startActivityAsUser: Method by lazy {
        val methods = taskManager.javaClass.methods.filter { it.name == "startActivityAsUser" }
        methods.firstOrNull { it.parameterTypes.size == 12 }
            ?: methods.firstOrNull { it.parameterTypes.size == 11 }
            ?: methods.first()
    }

    override fun createDisplay(surface: Surface, width: Int, height: Int, dpi: Int): Int = try {
        createVirtualDisplay(surface, width, height, dpi, trusted = true)
    } catch (t: Throwable) {
        if (!retryWithoutTrust(t)) {
            DiagLog.error(TAG, "createDisplay failed", t)
            -1
        } else {
            // When shell lacks ADD_TRUSTED_DISPLAY (some systems do not grant it): drop the trusted-only flags and build again.
            // After falling back the display has no focus of its own; the self-check page reading its flags reports "own focus no" with a hint that the main screen's focus may be affected (Advice.FocusShared).
            DiagLog.warn(TAG, "createDisplay without trusted display flags, retrying", t)
            try {
                createVirtualDisplay(surface, width, height, dpi, trusted = false)
            } catch (t: Throwable) {
                DiagLog.error(TAG, "createDisplay failed", t)
                -1
            }
        }
    }

    override fun resizeDisplay(displayId: Int, surface: Surface, width: Int, height: Int, dpi: Int): Boolean = synchronized(displays) {
        val vd = displays[displayId] ?: return@synchronized false
        if (width !in 1..4096 || height !in 1..4096 || dpi !in 72..1000 || !surface.isValid) return@synchronized false
        val old = android.util.DisplayMetrics().also { vd.display.getRealMetrics(it) }
        val oldMode = vd.display.mode
        val oldSurface = vd.surface
        try {
            vd.resize(width, height, dpi)
            vd.surface = surface
            oldSurface?.release()
            true
        } catch (e: Exception) {
            runCatching { vd.resize(oldMode.physicalWidth, oldMode.physicalHeight, old.densityDpi); vd.surface = oldSurface }
            DiagLog.warn(TAG, "resizeDisplay failed", e)
            false
        }
    }

    /** A virtual display grouped separately never sleeps, see [DisplayAwake]. */
    internal val awake by lazy {
        val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "shiina-display-awake").apply { isDaemon = true } }
        DisplayAwake(::pokeDisplay, { r ->
            val f = timer.scheduleWithFixedDelay(r, 0, DisplayAwake.PERIOD_MS, TimeUnit.MILLISECONDS)
            return@DisplayAwake { f.cancel(false) }
        }, wake = ::wakeOwnDisplay, mainOn = { mainScreen.on }, now = SystemClock::uptimeMillis, pause = SystemClock::sleep)
    }

    /** Whether the user's main screen is lit (not Shiina's virtual display group), see [MainScreen]. */
    internal val mainScreen by lazy { MainScreen(context) }

    /**
     * Wakes only the group containing Shiina's own virtual display; the main screen is untouched, see [DisplayWake]. The main screen and others' displays are never touched;
     * when the system has no per-display wake interface, return false rather than falling back to a global wake that would light the main screen.
     */
    internal fun wakeOwnDisplay(displayId: Int): Boolean =
        displayId > Display.DEFAULT_DISPLAY && ownDisplay(displayId) &&
            DisplayWake.wake(powerService, wakeWithDisplay, context.opPackageName, SystemClock.uptimeMillis(), displayId)

    /** The system's IPowerManager; null when unavailable. */
    @get:SuppressLint("PrivateApi")
    private val powerService: Any? by lazy {
        runCatching {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "power")
            Class.forName("android.os.IPowerManager\$Stub").getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)!!
        }.onFailure { DiagLog.warn(TAG, "IPowerManager unavailable: ${it.message}") }.getOrNull()
    }

    /** IPowerManager and its per-display user-activity method; null when unavailable (logged once; the display works as usual, just with nobody keeping it awake). */
    internal val userActivity: Pair<Any, Method>? by lazy {
        runCatching {
            val power = powerService ?: error("no IPowerManager")
            power to (DisplayAwake.userActivityMethod(power.javaClass) ?: error("no per-display userActivity"))
        }.onFailure { DiagLog.warn(TAG, "display keep-awake unavailable: ${it.message}") }.getOrNull()
    }

    /** IPowerManager's per-display-number wake method, see [DisplayWake]; null when absent. */
    private val wakeWithDisplay: Method? by lazy {
        powerService?.let { DisplayWake.method(it.javaClass) }.also { if (it == null) Log.i(TAG, "no wakeUpWithDisplayId: legacy main-screen wake, no per-display wake") }
    }

    override fun releaseDisplay(displayId: Int) {
        awake.stop(displayId)
        // Under lock only detach; closing the watcher (binder) and releasing the display happen outside the lock.
        val (vd, watch) = synchronized(displays) {
            displays.remove(displayId) to (if (displays.isEmpty()) orientationWatch.also { orientationWatch = null } else null)
        }
        watch?.close()
        if (watch != null) requestedOrientations.clear()
        vd?.release()
    }

    /** Whether this helper still owns [displayId]; false after the task-end finish released it (see [closeOut]). */
    override fun isDisplayAlive(displayId: Int): Boolean = ownDisplay(displayId)

    /**
     * First confirm the user is not using this app on the main screen: if it has a visible task there, do not launch (return [START_IN_USE_ON_MAIN]),
     * otherwise the system would move away or interrupt the interface the user is looking at. Background tasks may be pulled onto the virtual display.
     * Then resolve the launch entry (some activities in a package are trampolines; launching them directly jumps away at once, leaving only an empty task on the virtual display),
     * called under the shell package name via IActivityTaskManager.startActivityAsUser, with ActivityOptions.setLaunchDisplayId.
     * Occupancy only looks at the original copy (in Shiina's user): when the user uses on the main screen the copy installed in another user, this copy is not blocked.
     */
    override fun startApp(displayId: Int, packageName: String): Int = start(displayId, packageName, myUser)

    /** ILauncherApps (the system service behind LauncherApps); null when unavailable. */
    internal val launcherApps: Any? by lazy {
        runCatching {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "launcherapps")
            Class.forName("android.content.pm.ILauncherApps\$Stub").getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)
        }.onFailure { DiagLog.warn(TAG, "launcherapps service unavailable", it) }.getOrNull()
    }

    /**
     * Only when all of this app's tasks are on Shiina's displays is the process ended and relaunched (back to the initial page).
     * When it still has tasks on other displays (user state) never end it; launch normally instead and return [START_OK_COLD_IGNORED];
     * when the user is using it on the main screen, do not launch.
     */
    override fun restartApp(displayId: Int, packageName: String): Int = restart(displayId, packageName, myUser)

    /** Opens in another user copy: only copies judged usable by [appCopyUsers] are recognized (private spaces and other people's users are never touched), rules in [AppCopies]. */
    override fun startAppInUser(displayId: Int, packageName: String, userId: Int, cold: Boolean): Int {
        if (userId == myUser) return if (cold) restartApp(displayId, packageName) else startApp(displayId, packageName)
        if (!ownDisplay(displayId)) return START_ERROR
        val usable = try {
            users()?.let { AppCopies.usable(myUser, it) }
        } catch (t: Throwable) {
            DiagLog.error(TAG, "cannot read users", t)
            null
        } ?: return START_ERROR
        if (userId !in usable) {
            DiagLog.warn(TAG, "refused to start $packageName in user $userId")
            return START_USER_NOT_ALLOWED
        }
        return if (cold) restart(displayId, packageName, userId) else start(displayId, packageName, userId)
    }

    override fun appCopyUsers(): Bundle? = try {
        users()?.let { users ->
            Bundle().apply {
                putIntArray(KEY_COPY_USERS, AppCopies.usable(myUser, users).toIntArray())
                putString(KEY_COPY_SUMMARY, AppCopies.summary(myUser, users))
            }
        }
    } catch (t: Throwable) {
        DiagLog.error(TAG, "appCopyUsers failed", t)
        null
    }

    /**
     * Opens a link or settings page. The shell side re-checks the link against [ShellLinks]; returns [START_UNRESOLVED] when unresolvable.
     * When an app that can open it has a task on the main screen, do not launch: a NEW_TASK link may land in that task, appearing before the user.
     * When exactly one app can open it, target that page directly, so the system does not choose another.
     */
    override fun startView(displayId: Int, action: String?, uri: String?, packageName: String?): Int =
        launchView(displayId, action, uri, packageName)

    /**
     * Shares text to [packageName]: ACTION_SEND text/plain with EXTRA_TEXT, handed only to this package. Returns [START_UNRESOLVED] when it has no page receiving text shares;
     * as with [startApp], when the user uses it on the main screen it is not launched. With exactly one receiving page it is targeted directly; with several, the system asks which.
     */
    override fun startShare(displayId: Int, packageName: String, text: String): Int = launchShare(displayId, packageName, text)

    /**
     * Shares a workspace file to [packageName]: ACTION_SEND + EXTRA_STREAM, with a content URI the recipient may read, handed only to this package.
     * Returns [START_UNRESOLVED] when it has no page receiving this kind of share; when the user uses it on the main screen it is not launched. Only the share page is opened; whether to send is tapped by the model on that page.
     */
    override fun startShareFile(displayId: Int, packageName: String, uri: String, mime: String, text: String): Int =
        launchShareFile(displayId, packageName, uri, mime, text)

    /**
     * System actions (see [SystemIntents]): only those few kinds of intent are allowed. Returns [START_UNRESOLVED] when no page can take it; as with [startView],
     * when the taking app has a task on the main screen it is not launched. First launched as shell; on failure (the taking page requires a permission shell lacks, such as setting alarms) Shiina's prepared
     * [asShiina] is sent: launched as Shiina (permissions checked as Shiina), while display and background-launch checks use the sender (shell), so it still lands on this display.
     */
    override fun startSystemAction(displayId: Int, intent: Intent, asShiina: android.app.PendingIntent?): Int =
        launchSystemAction(displayId, intent, asShiina)

    override fun displayOfTask(taskId: Int): Int = try {
        task(taskId)?.let { TASK_INFO.getField("displayId").getInt(it) } ?: -1
    } catch (t: Throwable) {
        DiagLog.error(TAG, "displayOfTask failed", t)
        -1
    }

    override fun displayOfPackage(packageName: String): Int = try {
        val ours = synchronized(displays) { displays.keys.toSet() }
        val displayField = TASK_INFO.getField("displayId")
        allTasks().filter { packageName in packagesOf(it) }.map { displayField.getInt(it) }.firstOrNull { it in ours } ?: -1
    } catch (t: Throwable) {
        DiagLog.error(TAG, "displayOfPackage failed", t)
        -1
    }

    override fun displayOfPackageInUser(packageName: String, userId: Int): Int = try {
        val ours = synchronized(displays) { displays.keys.toSet() }
        val displayField = TASK_INFO.getField("displayId")
        allTasks().filter { isCopy(it, packageName, userId) }.map { displayField.getInt(it) }.firstOrNull { it in ours } ?: -1
    } catch (t: Throwable) {
        DiagLog.error(TAG, "displayOfPackageInUser failed", t)
        -1
    }

    override fun packageOfTask(taskId: Int): String? = try {
        task(taskId)?.let { t ->
            listOf("topActivity", "baseActivity").firstNotNullOfOrNull { (TASK_INFO.getField(it).get(t) as? ComponentName)?.packageName }
        }
    } catch (t: Throwable) {
        DiagLog.error(TAG, "packageOfTask failed", t)
        null
    }

    override fun findTaskForPackage(packageName: String, userId: Int, displayId: Int): IntArray? = try {
        val user = TASK_INFO.getField("userId")
        val display = TASK_INFO.getField("displayId")
        val appUser = userId.takeIf { it >= 0 } ?: myUser
        val current = allTasks().asSequence()
            .filter { user.getInt(it) == appUser && packageName in packagesOf(it) }
            .minByOrNull {
                when (display.getInt(it)) {
                    displayId -> 0
                    Display.DEFAULT_DISPLAY -> 1
                    else -> 2
                }
            }
        if (current == null) intArrayOf()
        else intArrayOf(TASK_INFO.getField("taskId").getInt(current), display.getInt(current))
    } catch (e: Exception) {
        DiagLog.warn(TAG, "findTaskForPackage failed", e)
        null
    }

    override fun topTaskId(displayId: Int): Int = try {
        tasksOn(displayId).firstOrNull()?.let { TASK_INFO.getField("taskId").getInt(it) } ?: -1
    } catch (t: Throwable) {
        DiagLog.error(TAG, "topTaskId failed", t)
        -1
    }

    override fun topActivity(displayId: Int): String? = try {
        if (!ownDisplay(displayId)) null else tasksOn(displayId).firstOrNull()?.let {
            (TASK_INFO.getField("topActivity").get(it) as? ComponentName)?.className
        }
    } catch (t: Throwable) {
        DiagLog.error(TAG, "topActivity failed", t)
        null
    }

    /**
     * IActivityTaskManager.moveRootTaskToDisplay(taskId, displayId), i.e. the call behind `am display move-stack`.
     * Verified manually on a real device (Android 14): tasks move both ways between virtual display and main screen. Tasks Shiina launches are all root tasks.
     * Note: the `am display move-stack` fallback takes a stackId, not a taskId; they differ on
     * EMUI (task 3654 lives in stack 344). Passing the taskId made the move fail with
     * "Unknown stackId" and the task stayed on the wrong display. TaskInfo has no stackId
     * field on Android 10, so resolve it from `cmd activity stack list` instead; the
     * reflected call also does not exist on this firmware, so the am path is the real one.
     */
    override fun moveTask(taskId: Int, displayId: Int): Boolean = try {
        taskManager.javaClass.getMethod("moveRootTaskToDisplay", Int::class.java, Int::class.java)
            .invoke(taskManager, taskId, displayId)
        true
    } catch (t: Throwable) {
        DiagLog.warn(TAG, "moveRootTaskToDisplay unavailable, falling back to am", t)
        val stackId = stackIdForTask(taskId) ?: taskId
        exec("am", "display", "move-stack", "$stackId", "$displayId") == 0
    }

    /**
     * Tasks left behind on the main screen when a task ends: task id -> key ([AppsAfterTask.keyOf]) and the recorded time. Next time Shiina opens the same app copy it is moved back ([resumeKept]).
     * Once the user themselves pulls it to the foreground it is the user's, never moved or closed again ([KeptTask.userTookOver]).
     * Memory only: after a helper restart it is unknown, and opening goes through the launch entry as usual (the system will mostly pull this background task over anyway).
     */
    internal val kept = HashMap<Int, KeptTask>()

    /**
     * Task end: by [AppsAfterTask] decide each task on this display's fate, move kept ones to the back of the main screen, then release this display (the display carries
     * FLAG_DESTROY_CONTENT_ON_REMOVAL, so unmoved ones close with the display). Order: decide fates -> move kept -> look once more for audible ones -> wait for them to retreat out of sight ([SettleBehind])
     * -> ones still visible move back to this display -> release. Muting is restored by Shiina afterwards, so kept apps do not suddenly sound at restore time.
     *
     * How moving to the back works (all stock Android APIs): first hide the task with WindowContainerTransaction.setHidden,
     * then moveRootTaskToDisplay to the main screen (the system always puts it on top; hidden, it is not shown, takes no focus, and does not pause the page the user is using),
     * then in the same transaction reorder to the back and unhide. When hiding or moving itself fails it closes with the display as usual.
     *
     * Moving and closing out happen under [launchLock]; the transition wait in between (at most [SettleBehind.TIMEOUT_MS]) does not hold the lock, so other tasks can still launch apps normally.
     * Tasks taken onto another task's display during this stretch are no longer managed; kept tasks are also recorded into [kept] only at close-out, so [resumeKept] will not take them while waiting.
     */
    override fun finishDisplay(displayId: Int, keep: Array<String>?, close: Array<String>?): Bundle? {
        val sorting = synchronized(launchLock) {
            if (!ownDisplay(displayId)) return null
            sortAndMove(displayId, keep, close)
        }
        val settled = settleBehind(sorting.moved.mapTo(LinkedHashSet()) { it.task.id })
        return synchronized(launchLock) { closeOut(displayId, sorting, settled) }
    }

    /** First stretch of [finishDisplay]: kept ones ([moved]) are already moved to the main screen; [hidden] are ones whose post-move unhide did not succeed. */
    internal class Sorting(
        val moved: MutableList<AppsAfterTask.Fate>,
        val closed: MutableList<String>,
        val notes: MutableSet<String>,
        val hidden: Set<Int>,
    )

    /** OK: moved to the back of the main screen; HIDDEN: moved over, but unhiding failed, still hidden; UNSUPPORTED: this system cannot move. */
    internal enum class Behind { OK, HIDDEN, UNSUPPORTED }

    internal val ownPackages: Set<String> by lazy {
        runCatching { context.packageManager.getPackagesForUid(allowedUid)?.toSet() }.getOrNull().orEmpty()
    }

    /** Main-screen task record: watching starts before agent actions, see [MainScreenWatch]. Built on first use (thread, task-stack listener). */
    internal val mainWatch by lazy { MainScreenWatch({ taskManager }, ::taskRows) }

    override fun watchMainScreen(windowMs: Int): Int = try {
        mainWatch.watch(windowMs)
    } catch (t: Throwable) {
        DiagLog.error(TAG, "watchMainScreen failed", t)
        -1
    }

    override fun mainArrivals(sinceUptimeMs: Long): Bundle? = try {
        mainWatch.arrivals(sinceUptimeMs)
    } catch (t: Throwable) {
        DiagLog.error(TAG, "mainArrivals failed", t)
        null
    }

    override fun userOfTask(taskId: Int): Int = try {
        task(taskId)?.let { TASK_INFO.getField("userId").getInt(it) } ?: -1
    } catch (t: Throwable) {
        DiagLog.error(TAG, "userOfTask failed", t)
        -1
    }

    /** The latest key-injection result ([KeyInjection] values), recorded at the injection entry points in ShellInputOps.kt. */
    @Volatile internal var keyInjectResult = KeyInjection.UNKNOWN

    /** When no key has been injected yet, check whether the helper has INJECT_EVENTS: with debug security switches off, shell lacks it on some systems (#1107). */
    override fun keyInjectState(): Int {
        val r = keyInjectResult
        if (r != KeyInjection.UNKNOWN) return r
        val granted = runCatching {
            context.checkPermission(INJECT_EVENTS, Process.myPid(), Process.myUid()) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(true)
        return if (granted) KeyInjection.UNKNOWN else KeyInjection.NOT_GRANTED
    }

    // Key, text, and touch injection are in ShellInputOps.kt.
    override fun injectKey(displayId: Int, keyCode: Int): Boolean = sendKey(displayId, keyCode)

    /** Home on Shiina's screen: close what is open on that display (it has no launcher to return to). */
    override fun homeDisplay(displayId: Int): Boolean = homeDisplayOnScreen(displayId)

    /** Ctrl+A / Ctrl+V on our own virtual display, sending modifier down and up together; a failed modifier release does not mark already-sent body keys as unsent. */
    override fun injectCtrlKey(displayId: Int, keyCode: Int): Int = sendCtrlKey(displayId, keyCode)

    override fun injectAsciiText(displayId: Int, taskId: Int, packageName: String, text: String): Int = sendAsciiText(displayId, taskId, packageName, text)

    override fun injectTap(displayId: Int, x: Int, y: Int): Boolean = sendTap(displayId, x, y)

    /**
     * One stroke of one finger: down, move point by point at [times], up at the last point; each event is injected at its own moment (event time is that moment),
     * so the speed the app sees is the pace Shiina scheduled. Sent only to Shiina's own display. Returns false when the down never injects (the caller takes another path);
     * when a mid-stroke point fails after the down, it still continues and always makes up the up at the end, never leaving the finger held down.
     */
    override fun injectStroke(displayId: Int, xs: IntArray, ys: IntArray, times: LongArray): Boolean = sendStroke(displayId, xs, ys, times)

    override fun injectTouchEvent(
        displayId: Int,
        action: Int,
        downTime: Long,
        eventTime: Long,
        pointerIds: IntArray?,
        xs: FloatArray?,
        ys: FloatArray?,
    ): Boolean = sendTouchEvent(displayId, action, downTime, eventTime, pointerIds, xs, ys)

    override fun listUsers(): String? = sh("pm", "list", "users").takeIf { it.first == 0 }?.second

    override fun listPackages(userId: Int): String? =
        sh("pm", "list", "packages", "--user", "$userId").takeIf { it.first == 0 }?.second

    override fun isSystemPackage(packageName: String): Boolean = try {
        val flags = context.packageManager.getApplicationInfo(packageName, 0).flags
        flags and (android.content.pm.ApplicationInfo.FLAG_SYSTEM or android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    /**
     * `appops set <pkg> PLAY_AUDIO deny`; on first muting record the original mode (also to file), restored on unmute.
     * deny rather than ignore: `ignore` merely suppresses sound while the app still counts as "playing" and still holds audio focus, stealing sound from the foreground playing app (#483/#228);
     * `deny` stops its audio from starting, so it holds no focus. Previously unset modes restore to allow; default is never written (see [AudioMuteLedger.restoreMode]).
     * Returns false on command failure, without recording the original mode (when the original value cannot be read, nothing changes). Acts on Shiina's user (the original copy).
     */
    override fun setAudioMuted(packageName: String, muted: Boolean): Boolean = audioMuted(packageName, null, muted)

    /** As [setAudioMuted], acting on the copy in [userId]'s user (clone, work profile); records are kept separately by [AppAudioKey]. */
    override fun setAudioMutedInUser(packageName: String, userId: Int, muted: Boolean): Boolean {
        if (userId == myUser) return audioMuted(packageName, null, muted)
        return audioMuted(packageName, otherUser(userId) ?: return false, muted)
    }

    /** At startup, restores packages whose unmute was missed last time (recorded ones only). */
    fun recoverMuted() {
        synchronized(muted) { muted.restoreAll(::writeRecorded) }
    }

    override fun getAudioMode(packageName: String): String? = audioMode(packageName, null)

    override fun getAudioModeInUser(packageName: String, userId: Int): String? {
        if (userId == myUser) return audioMode(packageName, null)
        return audioMode(packageName, otherUser(userId) ?: return null)
    }

    /** "default" (never set) is written as allow, for the reason in [AudioMuteLedger.restoreMode]. */
    override fun setAudioMode(packageName: String, mode: String): Boolean = audioMode(packageName, null, mode)

    override fun setAudioModeInUser(packageName: String, userId: Int, mode: String): Boolean {
        if (userId == myUser) return audioMode(packageName, null, mode)
        return audioMode(packageName, otherUser(userId) ?: return false, mode)
    }

    /**
     * Among [keys] (mute keys, see [AppAudioKey])'s apps and the apps on Shiina's display [displayId], those truly audible right now (playing and muted by no reason,
     * rules in [AudiblePlayback]). Null when the system does not report player mute reasons (before Android 14) or they are unreadable.
     */
    override fun audibleApps(displayId: Int, keys: Array<String>?): Array<String>? = try {
        audibleKeysOn(displayId, keys)
    } catch (t: Throwable) {
        DiagLog.warn(TAG, "cannot read audible apps", t)
        null
    }

    /** Second path when PLAY_AUDIO cannot stop it: apply a silence curve to this copy's currently playing players; true when at least one was applied. Removed together when PLAY_AUDIO is restored. */
    override fun silencePlayers(packageName: String, userId: Int): Boolean {
        val user = if (userId == myUser) null else otherUser(userId) ?: return false
        return try {
            silenceApp(packageName, user)
        } catch (t: Throwable) {
            DiagLog.warn(TAG, "cannot silence players", t)
            false
        }
    }

    /**
     * Whether this package (in [userId]'s user) has a visible task on the main screen: the user is using it there. Muting acts by package, so muting it then would silence what the user is holding,
     * and Shiina does not mute it based on this. When the main screen cannot be inspected, answer "in use": rather not mute than mute what the user is using.
     */
    override fun visibleOnMainScreen(packageName: String, userId: Int): Boolean =
        try {
            inUseOnMainScreen(packageName, userId)
        } catch (t: Throwable) {
            DiagLog.error(TAG, "cannot inspect main-screen tasks", t)
            true
        }

    /**
     * Only touches the user's original clipboard when it can be read: unreadable cannot distinguish "originally empty" from "has content but unseen",
     * and overwriting then could not be restored, so return [CLIP_UNREADABLE] and leave the clipboard as-is.
     */
    override fun setClipText(text: String): Int = putClipText(text)

    override fun restoreClip(): Boolean = restoreSavedClip()

    override fun savedClipText(): String? = savedClipTextNow()

    override fun readClipText(): String? = runCatching {
        if (!canReadClipboard()) return@runCatching null
        clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
    }.getOrNull()

    override fun restoreClipText(original: String, ours: String): Boolean = restoreClipTextTo(original, ours)

    private val systemAudio by lazy { ShellSystemAudio(context) }

    override fun recordSystemAudio(seconds: Int, info: Bundle): android.os.ParcelFileDescriptor? = try {
        val (fd, meta) = systemAudio.open(seconds)
        info.putAll(meta)
        fd
    } catch (t: Throwable) {
        DiagLog.warn(TAG, "recordSystemAudio failed", t)
        info.putString("error", t.message ?: t.javaClass.simpleName)
        null
    }

    public override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        // The built-in helper process does not end with Shiina, and its Binder may be obtained by others: only Shiina may call interface methods.
        if (code in FIRST_CALL_TRANSACTION..LAST_CALL_TRANSACTION &&
            Binder.getCallingUid() != allowedUid
        ) {
            throw SecurityException("caller ${Binder.getCallingUid()} is not allowed")
        }
        try {
            return super.onTransact(code, data, reply, flags)
        } finally {
            returnedCallPipes.get()?.let { pipes ->
                returnedCallPipes.remove()
                pipes.forEach { runCatching { it.close() } }
            }
        }
    }

    override fun setDeviceFilePolicy(protocol: Int, session: String?, revision: Long, roots: Array<out String>?, recursive: BooleanArray?): Bundle = asCallAudioShell {
        synchronized(filePolicyLock) {
            fun reply(status: String) = Bundle().apply { putString("status", status); putInt("protocol", 1); putString("session", session); putLong("revision", revision) }
            if (protocol != 1 || session.isNullOrBlank() || session.length > 64 || revision < 0 || roots == null || recursive == null) return@synchronized reply("invalid")
            val previous = filePolicy?.takeIf { it.session == session }
            val paths = roots.toList()
            val flags = recursive.toList()
            if (previous != null && (revision < previous.revision || (revision == previous.revision && (paths != previous.roots || flags != previous.recursive)))) {
                return@synchronized reply("stale_policy")
            }
            if (previous != null && revision == previous.revision) return@synchronized reply("ok")
            val policy = try { DeviceFilePolicy.create(roots, recursive, myUser) } catch (_: Exception) { return@synchronized reply("invalid") }
            filePolicy = FilePolicyState(session, revision, paths, flags, policy)
            reply("ok")
        }
    }

    override fun listFiles(path: String?, afterName: String?, limit: Int): Bundle =
        deviceFileCall { ShellFiles.list(path, afterName, limit, myUser, it) }

    override fun searchFiles(path: String?, name: String?, extension: String?, modifiedAfter: Long, modifiedBefore: Long, maxDepth: Int, maxEntries: Int, timeoutMs: Int): Bundle =
        deviceFileCall { ShellFiles.search(path, name, extension, modifiedAfter, modifiedBefore, maxDepth, maxEntries, timeoutMs, myUser, it) }

    override fun openFile(path: String?): Bundle = deviceFileCall { ShellFiles.open(path, myUser, it) }

    override fun probeCallAudio(mode: Int): Bundle = asCallAudioShell { callAudio.probe(mode) }

    override fun openCallAudio(mode: Int, owner: IBinder): Bundle = asCallAudioShell {
        callAudio.open(mode, owner).also { result ->
            if (result.getBoolean("ready")) {
                val down = result.getParcelable<ParcelFileDescriptor>("downlink")
                val up = result.getParcelable<ParcelFileDescriptor>("uplink")
                returnedCallPipes.set(listOfNotNull(down, up))
            }
        }
    }

    override fun stopCallAudio(owner: IBinder) = asCallAudioShell { callAudio.stop(owner) }

    override fun flushCallAudio(owner: IBinder): Boolean = asCallAudioShell { callAudio.flush(owner) }

    override fun callAudioStats(owner: IBinder): Bundle = asCallAudioShell { callAudio.stats(owner) }

    override fun identity(): IntArray = intArrayOf(Process.myUid(), Process.myPid())

    /**
     * When this service is root (under Shizuku's root mode the UserService follows Shizuku at uid 0) it starts a built-in helper: it is also root,
     * its entry drops to shell the way adbd-as-root does before starting (see HelperProcess.relaunchAsShell), with handoff the same as wireless debugging.
     * This process cannot drop itself: Binder recognizes the identity from when /dev/binder was opened, and after dropping this service becomes unusable.
     */
    override fun startShellHelper(apkPath: String, packageName: String, appUid: Int, certPin: String, nonce: String): Boolean {
        if (!HelperHandoff.mustDropRoot(Process.myUid())) return false
        return try {
            val p = ProcessBuilder(HelperHandoff.helperArgs(packageName, appUid, certPin))
                .apply { environment()["CLASSPATH"] = apkPath }
                .redirectOutput(File("/dev/null")).redirectError(File("/dev/null"))
                .start()
            p.outputStream.use { it.write(HelperHandoff.stdinLine(nonce)) }
            true
        } catch (t: Throwable) {
            DiagLog.warn(TAG, "could not start a shell helper", t)
            false
        }
    }

    override fun runSystemCommand(displayId: Int, command: String): Bundle {
        if (!ownDisplay(displayId)) return commandResult(-1, "No task display is active.")
        return exec(command, displayId)
    }

    override fun runCommand(command: String): Bundle = exec(command, null)

    /** The helper process looks at the restore wish Shiina hands over (see [setRestoreWish]); after Shiina dies this decides whether to pull it back up. */
    @Volatile var onRestoreWish: ((Int) -> Unit)? = null

    override fun setRestoreWish(flags: Int) {
        onRestoreWish?.invoke(flags)
    }

    internal val deviceUnlock by lazy { DeviceUnlockInput(context,
        inject = { inject(it, Display.DEFAULT_DISPLAY, waitForFinish = true) },
        injectTo = { event, uid -> injectTo(event, Display.DEFAULT_DISPLAY, uid) },
        command = { exec(*it.toTypedArray()) == 0 },
        wakeMain = { DisplayWake.wake(powerService, wakeWithDisplay, context.opPackageName, SystemClock.uptimeMillis(), Display.DEFAULT_DISPLAY) }) }

    override fun wakeDevice(): Boolean = deviceUnlock.wake()
    override fun dismissDeviceKeyguard(): Boolean = deviceUnlock.dismiss()
    override fun revealDeviceCredential(): Boolean = deviceUnlock.reveal()
    override fun revealDeviceCredentialTap(x: Int, y: Int): Boolean = deviceUnlock.tap(x, y)
    override fun enterDeviceCredential(kind: Int, credential: ByteArray, clear: Int): Boolean = deviceUnlock.enter(kind, credential, clear)

    override fun openDevtoolsSocket(name: String): ParcelFileDescriptor? {
        val pid = DevtoolsSocket.pidOf(name) ?: return null
        // Connect only to Shiina's own process's debug socket: other apps' web pages do not go through here.
        val uid = runCatching { DevtoolsSocket.procUid(File("/proc/$pid/status").readText()) }.getOrNull()
        if (uid != allowedUid) {
            DiagLog.warn(TAG, "devtools socket refused: pid $pid is not Shiina's (uid $uid)")
            return null
        }
        val socket = LocalSocket()
        return try {
            socket.connect(LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT))
            ParcelFileDescriptor.dup(socket.fileDescriptor)
        } catch (e: Exception) {
            DiagLog.warn(TAG, "devtools socket $name: ${e.message}")
            null
        } finally {
            // What was handed out is a duplicated fd; close this copy.
            runCatching { socket.close() }
        }
    }

    override fun releaseAll() {
        synchronized(filePolicyLock) { filePolicy = null }
        asCallAudioShell { callAudio.stopAll() }
        restoreClip()
        synchronized(muted) { muted.packages() }.forEach { key ->
            AppAudioKey.parse(key)?.let { (pkg, user) -> audioMuted(pkg, user, false) } ?: synchronized(muted) { muted.remove(key) }
        }
        awake.stopAll()
        val (all, watch) = synchronized(displays) {
            displays.values.toList().also { displays.clear() } to orientationWatch.also { orientationWatch = null }
        }
        watch?.close()
        all.forEach { it.release() }
    }

    override fun destroy() {
        releaseAll()
        exitProcess(0)
    }

    companion object {
        internal const val TAG = "ShiinaShell"
        internal const val INJECT_EVENTS = "android.permission.INJECT_EVENTS"
        internal const val MAX_TASKS = 100
        internal const val TAP_MS = 50L
        // injectStroke stroke caps: point count, milliseconds from down to up.
        internal const val STROKE_MAX_POINTS = 1_024
        internal const val STROKE_MAX_MS = 10_000L
        internal const val CMD_TIMEOUT_S = 10L
        internal const val COMMAND_OUTPUT_MAX = 64 * 1024
        internal const val READER_JOIN_MS = 1_000L
        internal val MODE_RE = Regex("[a-z_]+")
        internal const val PER_USER_RANGE = 100_000

        const val START_OK = 0
        const val START_IN_USE_ON_MAIN = 1
        const val START_NOT_FOUND = 2
        const val START_ERROR = 3
        /** Cold start was turned into a normal launch: the app still has tasks outside Shiina's displays. */
        const val START_OK_COLD_IGNORED = 4
        /** startView: no app can open this link. */
        const val START_UNRESOLVED = 5
        /** startView: the link is not allowed to open (see [ShellLinks]). */
        const val START_INVALID_LINK = 6
        /** This app is in use by another task on another of Shiina's displays. */
        const val START_IN_USE_BY_OTHER = 7
        /** startAppInUser: that user copy is not among the usable ones (see [AppCopies]). */
        const val START_USER_NOT_ALLOWED = 8

        // appCopyUsers's Bundle
        const val KEY_COPY_USERS = "users"
        const val KEY_COPY_SUMMARY = "summary"
        // UserProperties.PROFILE_API_VISIBILITY_HIDDEN
        internal const val PROFILE_API_VISIBILITY_HIDDEN = 1

        // setClipText results
        const val CLIP_SET = 0
        const val CLIP_UNREADABLE = 1
        const val CLIP_FAILED = 2
        internal const val CLIP_LABEL = "Shiina"
        // setClipText's result
        internal const val OPSTR_READ_CLIPBOARD = "android:read_clipboard"
        internal const val READ_CLIPBOARD_IN_BACKGROUND = "android.permission.READ_CLIPBOARD_IN_BACKGROUND"

        internal val TASK_INFO: Class<*> by lazy { Class.forName("android.app.TaskInfo") }
        internal val WCT: Class<*> by lazy { Class.forName("android.window.WindowContainerTransaction") }
        internal const val INJECT_MODE_ASYNC = 0 // InputManager.INJECT_INPUT_EVENT_MODE_ASYNC
        internal const val INJECT_MODE_WAIT_FOR_RESULT = 1 // InputManager.INJECT_INPUT_EVENT_MODE_WAIT_FOR_RESULT
        internal const val INJECT_MODE_WAIT_FOR_FINISH = 2 // InputManager.INJECT_INPUT_EVENT_MODE_WAIT_FOR_FINISH
        internal const val VIRTUAL_KEYBOARD = -1 // KeyCharacterMap.VIRTUAL_KEYBOARD
        internal const val USER_CURRENT = -2 // UserHandle.USER_CURRENT
        // WindowConfiguration.ACTIVITY_TYPE_*: desktop, recents, assistant, and the like are other kinds.
        internal const val ACTIVITY_TYPE_UNDEFINED = 0
        internal const val ACTIVITY_TYPE_STANDARD = 1

        // DisplayManager.VIRTUAL_DISPLAY_FLAG_* (partly hidden constants)
        internal const val FLAG_PUBLIC = 1 shl 0
        internal const val FLAG_OWN_CONTENT_ONLY = 1 shl 3
        internal const val FLAG_SUPPORTS_TOUCH = 1 shl 6
        internal const val FLAG_ROTATES_WITH_CONTENT = 1 shl 7
        internal const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        internal const val FLAG_TRUSTED = 1 shl 10
        internal const val FLAG_OWN_DISPLAY_GROUP = 1 shl 11
        internal const val FLAG_ALWAYS_UNLOCKED = 1 shl 12
        internal const val FLAG_TOUCH_FEEDBACK_DISABLED = 1 shl 13
        internal const val FLAG_OWN_FOCUS = 1 shl 14
        internal const val FLAG_STEAL_TOP_FOCUS_DISABLED = 1 shl 16

        /**
         * Flags for building a virtual display. When [trusted] is false, drop the trusted-display-dependent ones: on some systems shell lacks
         * ADD_TRUSTED_DISPLAY, and carrying TRUSTED is rejected by the system with a SecurityException; OWN_DISPLAY_GROUP, ALWAYS_UNLOCKED,
         * and OWN_FOCUS/STEAL_TOP_FOCUS_DISABLED are likewise trusted-only. The rest are unrelated to trust and stay.
         */
        internal fun displayFlags(sdk: Int, trusted: Boolean): Int {
            var flags = FLAG_PUBLIC or FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH or
                FLAG_ROTATES_WITH_CONTENT or FLAG_DESTROY_CONTENT_ON_REMOVAL
            if (sdk >= Build.VERSION_CODES.TIRAMISU) {
                flags = flags or FLAG_TOUCH_FEEDBACK_DISABLED
                if (trusted) flags = flags or FLAG_TRUSTED or FLAG_OWN_DISPLAY_GROUP or FLAG_ALWAYS_UNLOCKED
            }
            // With only OWN_FOCUS, launching an app on the virtual display or the app opening a new page makes it the "top focus display",
            // clearing the main screen's focus window; STEAL_TOP_FOCUS_DISABLED (needs OWN_FOCUS and TRUSTED together) stops it stealing the main screen's focus.
            if (sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && trusted) {
                flags = flags or FLAG_OWN_FOCUS or FLAG_STEAL_TOP_FOCUS_DISABLED
            }
            return flags
        }

        /**
         * Injection mode. Keys wait for the system to decide the target (WAIT_FOR_RESULT): with no window able to take keys on the display, injection reports failure and callers fall back to shell commands
         * or report action failure, no longer "sent therefore done"; waits only for dispatch, not app processing, at most the system's own injection timeout.
         * Touch still does not wait (ASYNC): a stroke must be delivered point by point on schedule, and waiting for dispatch would scramble the pace. [waitForFinish] ones (main-screen unlock input) wait for app processing.
         */
        internal fun injectMode(key: Boolean, waitForFinish: Boolean): Int = when {
            waitForFinish -> INJECT_MODE_WAIT_FOR_FINISH
            key -> INJECT_MODE_WAIT_FOR_RESULT
            else -> INJECT_MODE_ASYNC
        }

        /**
         * A down/up pair: only when the down itself failed to inject do we take [fallback] (shell command); after the down has been delivered, falling back would cause one extra full click/keypress,
         * so only make up the up (retry once on failure).
         */
        internal inline fun sendPair(down: () -> Boolean, up: () -> Boolean, fallback: () -> Boolean): Boolean {
            if (!down()) return fallback()
            return up() || up()
        }

        /**
         * Whether a directed-injection target uid exists. Directed injection overloads exist only from Android 13 (`injectInputEvent(event, mode, targetUid)`),
         * earlier versions can only use undirected injection; a missing package name or a negative resolved uid (not installed) also count as not directed.
         */
        internal fun resolveTargetUid(sdkInt: Int, packageName: String?, userId: Int, uidLookup: (String, Int) -> Int): Int? =
            if (sdkInt < 33 || packageName == null) null else uidLookup(packageName, userId).takeIf { it >= 0 }

        /** Only a missing-permission failure (SecurityException, e.g. shell lacking ADD_TRUSTED_DISPLAY) is worth retrying without trusted flags; other failures report as usual. */
        internal fun retryWithoutTrust(t: Throwable): Boolean = t is SecurityException

        /** Injection rejected by the system for missing permission: SecurityException arrives wrapped in InvocationTargetException on reflective calls; follow the cause chain. */
        internal fun deniedByPermission(t: Throwable): Boolean = generateSequence(t) { it.cause }.any { it is SecurityException }

        // WindowManager.DISPLAY_IME_POLICY_LOCAL = 0, _FALLBACK_DISPLAY = 1, _HIDE = 2.
        // HIDE: focusing an input field on the virtual display never raises the IME on
        // either display, so the main screen stays undisturbed while the user plays.
        // Text reaches the field without an IME: directed key injection (sendAsciiText)
        // for the agent, and the takeover screen's own text field forwarded the same way.
        internal const val IME_POLICY = 2

        // SystemUI convention: a clipboard from shell carrying this suppresses the "copied" overlay (otherwise it pops on the user's main screen).
        internal const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE" // ClipDescription.EXTRA_IS_SENSITIVE(API 33)
        internal const val EXTRA_SUPPRESS_CLIPBOARD_OVERLAY = "${SystemPackages.SYSTEM_UI}.SUPPRESS_CLIPBOARD_OVERLAY"

        /**
         * Whether a task (packages on the page [taskPackages], owning user [taskUser], null when unreadable) is [packageName]'s copy in [userId]'s user.
         * When [userId] is empty all copies count; when the task's user is unreadable it counts as the copy (rather be taken as occupied than disturb the user).
         */
        internal fun sameCopy(taskPackages: Collection<String>, taskUser: Int?, packageName: String, userId: Int?): Boolean =
            packageName in taskPackages && (userId == null || taskUser == null || taskUser == userId)

        /** Parses `appops get <pkg> PLAY_AUDIO`: "PLAY_AUDIO: ignore; time=..." -> "ignore"; unset -> "default". */
        internal fun parsePlayAudioMode(output: String): String = AudioMuteLedger.parseSetMode(output) ?: "default"
    }
}
