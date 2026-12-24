package com.example.shiina.cap.phone.vdisplay

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import androidx.core.content.FileProvider
import com.example.shiina.cap.phone.PhoneServices
import com.example.shiina.cap.phone.shell.SystemIntents
import com.example.shiina.core.device.shell.KeyInjection
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.APP_IN_USE_BY_OTHER_TASK
import com.example.shiina.core.screen.uistate.KeyInjectDenied
import com.example.shiina.core.screen.uistate.DOUBLE_TAP_GAP_MS
import com.example.shiina.core.screen.uistate.DEFAULT_SWIPE_MS
import com.example.shiina.core.screen.uistate.OpenedElsewhere
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.SystemAction
import com.example.shiina.core.screen.uistate.SystemActionResult
import kotlinx.coroutines.delay
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * The port a run operates: Shiina's own screen while the shell helper is
 * connected, the user's screen through the accessibility port otherwise. Built
 * per run (see ChatLoopRunner); the display itself is process-wide.
 */
fun virtualScreenPort(context: Context): ScreenPort {
    val app = context.applicationContext
    val fallback = com.example.shiina.a11y.AnyAppScreenPort(app)
    return VirtualScreenPort(app, fallback)
}

/**
 * Decision constants and helper for gating any launch that would fall back to
 * the user's main screen (display 0) when Shiina's virtual display is down.
 * There is deliberately no persisted "remember main screen" choice.
 */
object MainScreenLaunchGate {
    const val SETUP_OPTION = "Set up virtual screen"
    const val OPEN_OPTION = "Open on main screen"
    const val CANCEL_OPTION = "Cancel"
    const val DECLINED_CODE = "main_screen_declined"
    val OPTIONS: List<String> = listOf(SETUP_OPTION, OPEN_OPTION, CANCEL_OPTION)

    enum class Decision { OPEN_MAIN, SETUP, CANCEL }

    fun promptFor(what: String, reason: String? = null): String {
        val why = when (reason) {
            VirtualDisplayHost.NO_HELPER ->
                "The phone helper (Shizuku / wireless debugging) isn't connected right now."
            VirtualDisplayHost.CREATE_FAILED ->
                "The phone helper is connected, but couldn't create Shiina's virtual screen."
            else ->
                "Shiina's virtual screen isn't available right now."
        }
        return "$why $what would open on your main screen instead. Set up the virtual screen (Shiina can start it itself, no PC needed), allow it on your main screen once, or cancel?"
    }

    fun decide(answer: String?): Decision {
        val norm = answer?.trim().orEmpty()
        return when {
            norm.equals(OPEN_OPTION, ignoreCase = true) -> Decision.OPEN_MAIN
            norm.equals(SETUP_OPTION, ignoreCase = true) -> Decision.SETUP
            else -> Decision.CANCEL
        }
    }

    fun isApproved(answer: String?): Boolean = decide(answer) == Decision.OPEN_MAIN

    suspend fun confirm(
        what: String,
        ask: (suspend (what: String) -> Boolean)?,
    ): Boolean {
        if (ask == null) return false
        return runCatching { ask(what) }.getOrDefault(false)
    }
}

/**
 * The screen a run operates. Shiina's own virtual screen while the shell helper
 * is connected (apps opened there never appear on the user's screen). When the
 * virtual screen is unavailable, launch verbs never blindly fall back to the
 * user's main screen: they ask via [askMainScreen] first and refuse cleanly if
 * declined, timed out, or headless.
 *
 * Reads are by sight on the virtual screen: Shiina's accessibility service can
 * read the user's screen only (Android 11+ exposes other displays to it, the
 * phones this ships to include Android 10), so [snapshot] reports the top app
 * with no elements - the state core already treats as "contents unreadable,
 * here is the frame" - and find_visually works from [screenshotPng].
 *
 * App identity reads are virtual-first: the fallback (accessibility) port
 * reads the user's screen only, so delegating `currentApp`/`diagnose`/
 * `systemCommand` to it while Shiina's screen is up reports the wrong screen
 * ("no_app_open" while an app is visibly open here, foreground events made for
 * an open that never happened). Instead the top package is read from the
 * virtual display itself, and system commands run there.
 */
class VirtualScreenPort(
    context: Context,
    private val fallback: ScreenPort,
    private val host: VirtualDisplayHost = VirtualDisplayHost.of(context),
) : ScreenPort by fallback {

    /**
     * IMP-135: parallel-child isolation. The virtual display is
     * process-wide (one host, one display), so parallel children — which
     * SpawnAgent strips of the phone verbs — get an isolated port whose
     * [screen] is always null: every call delegates to the a11y fallback
     * and the shared display is never touched. Set by the child host
     * before the port is handed to tools.
     */
    @Volatile
    var isolated: Boolean = false

    private val appContext = context.applicationContext

    private val seq = AtomicLong(0)

    private val pendingSeq = AtomicLong((System.nanoTime() and 0x3fffL).toLong())

    /**
     * Late-bound confirmation callback wired by the run host. Called every time
     * a launch would have to fall back to the user's main screen (display 0).
     * Null in headless/test runs: fallback launches are refused rather than
     * opening on the main screen blindly. Never remembers a "yes".
     */
    @Volatile
    var askMainScreen: (suspend (what: String) -> Boolean)? = null

    /** Ask the user before letting [what] open on the main screen. */
    private suspend fun confirmMainScreen(what: String): Boolean =
        MainScreenLaunchGate.confirm(what, askMainScreen)

    private fun mainScreenDeclined(what: String): ActionResult =
        ActionResult.Failed(
            MainScreenLaunchGate.DECLINED_CODE,
            "Shiina's virtual screen is unavailable and $what was not opened on your main screen.",
        )

    /** The display id when Shiina's screen is up; null when it is not, and the fallback screen is used. */
    private suspend fun screen(): Int? = if (isolated) null else host.ensureDisplay()

    // ------------------------------------------------------------- app reads

    /** Packages opened on Shiina's screen during this run (virtual path only). */
    private val openedHere = LinkedHashSet<String>()

    /**
     * The app open on Shiina's screen; null while the fallback port alone
     * answers (no screen up) or the virtual screen is empty. Peeked without
     * stamping activity, so repeated app reads cannot keep a finished task's
     * app alive by polling.
     */
    private suspend fun virtualTop(): String? =
        if (!isolated && host.displayId.value > 0) host.peekTopPackage() else null

    /** True when [pkg] is the app currently open on Shiina's screen. */
    private suspend fun virtualOpen(pkg: String?): Boolean =
        pkg != null && pkg == virtualTop()

    override suspend fun checkScreen(): com.example.shiina.core.screen.uistate.ScreenCheck? {
        val topPkg = virtualTop() ?: return fallback.checkScreen()
        return com.example.shiina.core.screen.uistate.ScreenCheck(
            state = com.example.shiina.core.screen.uistate.ScreenState.BLANK,
            currentApp = topPkg,
            needsHuman = false,
            cause = "Open on Shiina's screen; its window is read by sight there (no element tree).",
        )
    }

    override suspend fun systemCommand(command: String): com.example.shiina.core.screen.uistate.SystemCommandResult? {
        val id = screen() ?: return fallback.systemCommand(command)
        return host.systemCommand(command)?.let { (exitCode, output) ->
            com.example.shiina.core.screen.uistate.SystemCommandResult(exitCode = exitCode, output = output)
        }
    }

    /** Apps this run opened on Shiina's screen; marks an app at task end by its key. */
    internal fun openedHereSnapshot(): List<String> = openedHere.toList()

    /**
     * Discard this run's after-task marks at run end (after the finish sort):
     * the port is per-run, so leftovers must never carry into the next run's
     * disposition. [AfterTaskMarks] has no clear; a fresh instance replaces
     * the shared one.
     */
    @Synchronized
    internal fun discardAfterTaskMarks() {
        afterTaskMarks = com.example.shiina.core.screen.uistate.AfterTaskMarks()
    }

    /** Run-end disposition marks, shared process-wide per run host instance. */
    @Volatile private var afterTaskMarks = com.example.shiina.core.screen.uistate.AfterTaskMarks()

    override val afterTask: com.example.shiina.core.screen.uistate.AfterTaskMarks get() = afterTaskMarks

    // ------------------------------------------------------------------ read

    override suspend fun snapshot(): ScreenSnapshot {
        val id = screen() ?: return fallback.snapshot()
        val top = host.topPackage()
        return ScreenSnapshot(
            snapshotId = "screen-$id-${seq.incrementAndGet()}",
            packageName = null,
            elements = emptyList(),
            width = host.width,
            height = host.height,
            hasWindow = top != null,
            unreadableApp = top,
        )
    }

    override suspend fun peek(): ScreenSnapshot = snapshot()

    override suspend fun screenshotPng(): ByteArray? {
        // An up-but-empty display has no current picture: its cached frame is
        // the last (closed) app and must not be handed to vision as current.
        // With nothing open the fallback's own capture is the honest frame.
        if (screen() == null || !host.hasOpenApp()) return fallback.screenshotPng()
        return host.awaitFrame()
    }

    override suspend fun isProtected(): Boolean = false

    /**
     * Elements are not read on Shiina's screen (see the class note): a ref tap
     * cannot be honored, and the honest answer is the one core has for an
     * expired ref, pointing at the by-sight route instead of guessing a point.
     */
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult =
        if (screen() == null) onUserScreen(fallback.tapRef(ref, snapshotId), "the action ran on your own screen instead of Shiina's")
        else ActionResult.Failed("ref_expired", SEE_AND_TAP)

    override suspend fun doubleTapRef(ref: String, snapshotId: String): ActionResult =
        if (screen() == null) onUserScreen(fallback.doubleTapRef(ref, snapshotId), "the action ran on your own screen instead of Shiina's")
        else ActionResult.Failed("ref_expired", SEE_AND_TAP)

    override suspend fun longPressRef(ref: String, snapshotId: String, holdMs: Long): ActionResult =
        if (screen() == null) onUserScreen(fallback.longPressRef(ref, snapshotId, holdMs), "the action ran on your own screen instead of Shiina's")
        else ActionResult.Failed("ref_expired", SEE_AND_TAP)

    /**
     * Multi-touch has no route onto Shiina's screen yet: with the screen up it
     * refuses honestly instead of silently gesturing on the user's own screen;
     * without it, the fallback gestures for real and the result says so.
     */
    override suspend fun gesture(paths: List<List<Pair<Int, Int>>>, durationMs: Long): ActionResult =
        if (screen() == null) onUserScreen(fallback.gesture(paths, durationMs), "the action ran on your own screen instead of Shiina's")
        else ActionResult.Failed("unsupported", "Multi-touch gestures are not available on Shiina's screen yet.")

    // ---------------------------------------------------------------- actions

    /** Clamp a point into the virtual display so an edge tap lands on-screen instead of being dropped. */
    private fun clampX(x: Int): Int = x.coerceIn(0, (host.width - 1).coerceAtLeast(0))
    private fun clampY(y: Int): Int = y.coerceIn(0, (host.height - 1).coerceAtLeast(0))

    override suspend fun tapXY(x: Int, y: Int): ActionResult {
        if (screen() == null) return onUserScreen(fallback.tapXY(x, y), "the action ran on your own screen instead of Shiina's")
        return if (host.tap(clampX(x), clampY(y))) ActionResult.Ok() else refused("The tap did not reach Shiina's screen.")
    }

    override suspend fun doubleTapXY(x: Int, y: Int): ActionResult {
        if (screen() == null) return onUserScreen(fallback.doubleTapXY(x, y), "the action ran on your own screen instead of Shiina's")
        val cx = clampX(x); val cy = clampY(y)
        if (!host.tap(cx, cy)) return refused("The tap did not reach Shiina's screen.")
        delay(DOUBLE_TAP_GAP_MS)
        return if (host.tap(cx, cy)) ActionResult.Ok() else refused("The second tap did not reach Shiina's screen.")
    }

    override suspend fun longPressXY(x: Int, y: Int, holdMs: Long): ActionResult {
        if (screen() == null) return onUserScreen(fallback.longPressXY(x, y, holdMs), "the action ran on your own screen instead of Shiina's")
        return if (host.press(clampX(x), clampY(y), holdMs)) ActionResult.Ok() else refused("The press did not reach Shiina's screen.")
    }

    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult {
        if (screen() == null) return onUserScreen(fallback.swipe(x1, y1, x2, y2, durationMs), "the action ran on your own screen instead of Shiina's")
        val path = line(clampX(x1), clampY(y1), clampX(x2), clampY(y2))
        return if (host.stroke(path.first, path.second, path.third)) ActionResult.Ok()
        else refused("The swipe did not reach Shiina's screen.")
    }

    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ActionResult {
        if (screen() == null) return onUserScreen(fallback.scroll(ref, snapshotId, down), "the action ran on your own screen instead of Shiina's")
        val h = host.height
        val w = host.width
        val from = if (down) (h * 0.72).toInt() else (h * 0.28).toInt()
        val to = if (down) (h * 0.28).toInt() else (h * 0.72).toInt()
        val path = line(w / 2, from, w / 2, to)
        return if (host.stroke(path.first, path.second, path.third)) ActionResult.Ok()
        else refused("The scroll did not reach Shiina's screen.")
    }

    override suspend fun back(): ActionResult {
        if (screen() == null) return onUserScreen(fallback.back(), "the action ran on your own screen instead of Shiina's")
        val r = if (host.key(KeyEvent.KEYCODE_BACK)) ActionResult.Ok() else refused("The back key did not reach Shiina's screen.")
        return keyDenied(r)
    }

    override suspend fun pressKey(keyCode: Int): ActionResult {
        if (screen() == null) return onUserScreen(fallback.pressKey(keyCode), "the action ran on your own screen instead of Shiina's")
        val r = if (host.key(keyCode)) ActionResult.Ok() else refused("The key did not reach Shiina's screen.")
        return keyDenied(r)
    }

    /**
     * M30 — a failed key press on Shiina's screen is reported as a key-injection
     * denial (vendor security switch in Developer options, named in [KeyInjection.VENDOR_FIX])
     * when the helper's last injection was refused for lack of INJECT_EVENTS; other failures keep
     * their generic wording. Successes that completed another way still get the reminder via
     * [KeyInjectDenied.annotate].
     */
    private fun keyDenied(r: ActionResult): ActionResult {
        val denied = runCatching { PhoneServices.of(appContext)?.hub?.shell?.value?.keyInjectState() }.getOrNull() == KeyInjection.DENIED
        return if (denied) KeyInjectDenied.annotate(r, KeyInjection.VENDOR_FIX) else r
    }

    /**
     * Type into the box that holds focus on Shiina's screen: plain text goes in
     * as text, anything else (letters with accents, symbols) goes in by pasting
     * the clipboard, which the helper sets and restores for the user.
     */
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult {
        if (screen() == null) return onUserScreen(fallback.typeText(ref, snapshotId, text), "the action ran on your own screen instead of Shiina's")
        val task = host.topTask()
        val pkg = host.topPackage().orEmpty()
        if (task <= 0 || pkg.isEmpty()) return ActionResult.Failed("no_app_open", "Nothing is open on Shiina's screen to type into.")
        if (text.isNotEmpty() && text.all { it.code in 0x20..0x7e }) {
            return when (host.text(text, task, pkg)) {
                VirtualDisplayHost.TEXT_FULL -> ActionResult.Ok()
                VirtualDisplayHost.TEXT_PARTIAL -> ActionResult.Ok(hint = "Only part of the text arrived; check the box before sending.")
                else -> refused("The text did not reach Shiina's screen.")
            }
        }
        return paste(text)
    }

    override suspend fun clearText(ref: String?, snapshotId: String?): ActionResult {
        if (screen() == null) return onUserScreen(fallback.clearText(ref, snapshotId), "the action ran on your own screen instead of Shiina's")
        if (!host.chord(KeyEvent.KEYCODE_A)) return refused("Select-all did not reach Shiina's screen.")
        return if (host.key(KeyEvent.KEYCODE_DEL)) ActionResult.Ok() else refused("Deleting the text did not reach Shiina's screen.")
    }

    override suspend fun openApp(packageName: String, cold: Boolean): ActionResult {
        if (screen() == null) {
            if (!confirmMainScreen("Opening $packageName")) return mainScreenDeclined(packageName)
            val r = fallback.openApp(packageName, cold)
            // Mark it: the app really did open on the user's own screen, so the
            // run's record and the model both see that nothing was virtual.
            return if (r is ActionResult.Ok) {
                (onUserScreen(r, "opened $packageName") as ActionResult.Ok).copy(
                    opened = OpenedElsewhere(packageName, null, pulledBack = false),
                )
            } else {
                r
            }
        }
        return when (val code = host.launch(packageName, cold)) {
            VirtualDisplayHost.START_OK, VirtualDisplayHost.START_OK_COLD_IGNORED -> {
                openedHere += packageName
                ActionResult.Ok()
            }
            VirtualDisplayHost.START_NOT_FOUND -> ActionResult.Failed("app_not_found", "$packageName is not installed on this phone.")
            VirtualDisplayHost.START_IN_USE -> ActionResult.Failed("app_in_use_by_user", APP_OPENED_BY_USER)
            START_IN_USE_BY_OTHER -> ActionResult.Failed(APP_IN_USE_BY_OTHER_TASK, OTHER_TASK_HAS_IT)
            VirtualDisplayHost.START_ERROR -> ActionResult.Failed(
                "display_error",
                "Shiina's screen refused to open $packageName (helper error). It was rebuilt once and also refused; " +
                    "wait a moment, then try again, or open it with phone_launch_app cold=true.",
            )
            else -> refused("The app did not open on Shiina's screen (helper code $code).")
        }
    }

    /**
     * Links, shares and other-user copies go through the helper onto Shiina's
     * screen while it is up ([VirtualDisplayHost.openView] and friends); with
     * no screen up they ask before using the fallback port, instead of
     * silently opening on the user's own screen.
     */
    override suspend fun openLink(action: String?, uri: String?, packageName: String?): ActionResult {
        if (screen() == null) {
            val what = uri?.let { "Opening $it" } ?: "Opening ${packageName ?: "that link"}"
            if (!confirmMainScreen(what)) return mainScreenDeclined(what)
            return onUserScreen(fallback.openLink(action, uri, packageName), "opened the link on your own screen instead of Shiina's")
        }
        return when (val code = host.openView(action, uri, packageName)) {
            VirtualDisplayHost.START_OK, VirtualDisplayHost.START_OK_COLD_IGNORED -> ActionResult.Ok()
            VirtualDisplayHost.START_UNRESOLVED -> ActionResult.Failed("link_unresolved", "No app on this phone can open that link.")
            VirtualDisplayHost.START_INVALID_LINK -> ActionResult.Failed("invalid_link", "That link cannot be opened.")
            VirtualDisplayHost.START_IN_USE -> ActionResult.Failed("app_in_use_by_user", APP_OPENED_BY_USER)
            START_IN_USE_BY_OTHER -> ActionResult.Failed(APP_IN_USE_BY_OTHER_TASK, OTHER_TASK_HAS_IT)
            VirtualDisplayHost.START_ERROR -> ActionResult.Failed("display_error", "Shiina's screen refused to open that link (helper error, rebuilt once). Wait a moment and try again.")
            else -> refused("The link did not open on Shiina's screen (helper code $code).")
        }
    }

    override suspend fun shareText(packageName: String, text: String): ActionResult {
        if (screen() == null) {
            val what = "Sharing text to $packageName"
            if (!confirmMainScreen(what)) return mainScreenDeclined(what)
            return onUserScreen(fallback.shareText(packageName, text), "shared on your own screen instead of Shiina's")
        }
        return when (val code = host.shareTextTo(packageName, text)) {
            VirtualDisplayHost.START_OK, VirtualDisplayHost.START_OK_COLD_IGNORED -> ActionResult.Ok()
            VirtualDisplayHost.START_UNRESOLVED -> ActionResult.Failed("cannot_share", "That app has no page that receives shared text.")
            VirtualDisplayHost.START_IN_USE -> ActionResult.Failed("app_in_use_by_user", APP_OPENED_BY_USER)
            START_IN_USE_BY_OTHER -> ActionResult.Failed(APP_IN_USE_BY_OTHER_TASK, OTHER_TASK_HAS_IT)
            VirtualDisplayHost.START_ERROR -> ActionResult.Failed("display_error", "Shiina's screen refused that share (helper error, rebuilt once). Wait a moment and try again.")
            else -> refused("The share did not open on Shiina's screen (helper code $code).")
        }
    }

    override suspend fun shareAudio(packageName: String, path: String, text: String?): ActionResult =
        shareFileOnScreen(packageName, path, text, "audio/*") { fallback.shareAudio(packageName, path, text) }

    override suspend fun shareImage(packageName: String, path: String, text: String?): ActionResult =
        shareFileOnScreen(packageName, path, text, "image/*") { fallback.shareImage(packageName, path, text) }

    override suspend fun shareVideo(packageName: String, path: String, text: String?): ActionResult =
        shareFileOnScreen(packageName, path, text, "video/*") { fallback.shareVideo(packageName, path, text) }

    private suspend fun shareFileOnScreen(
        packageName: String,
        path: String,
        text: String?,
        mime: String,
        fallbackShare: suspend () -> ActionResult,
    ): ActionResult {
        if (screen() == null) {
            val what = "Sharing a file to $packageName"
            if (!confirmMainScreen(what)) return mainScreenDeclined(what)
            return onUserScreen(fallbackShare(), "shared on your own screen instead of Shiina's")
        }
        val file = workspaceFile(path) ?: return ActionResult.Failed("cannot_share", "That file is not available to share.")
        val uri = runCatching {
            FileProvider.getUriForFile(appContext, appContext.packageName + ".fileprovider", file)
        }.getOrNull()?.toString() ?: return ActionResult.Failed("cannot_share", "That file cannot be shared.")
        return when (val code = host.shareFileTo(packageName, uri, mime, text)) {
            VirtualDisplayHost.START_OK, VirtualDisplayHost.START_OK_COLD_IGNORED -> ActionResult.Ok()
            VirtualDisplayHost.START_UNRESOLVED -> ActionResult.Failed("cannot_share", "That app has no page that receives this kind of share.")
            VirtualDisplayHost.START_IN_USE -> ActionResult.Failed("app_in_use_by_user", APP_OPENED_BY_USER)
            START_IN_USE_BY_OTHER -> ActionResult.Failed(APP_IN_USE_BY_OTHER_TASK, OTHER_TASK_HAS_IT)
            VirtualDisplayHost.START_ERROR -> ActionResult.Failed("display_error", "Shiina's screen refused that share (helper error, rebuilt once). Wait a moment and try again.")
            else -> refused("The share did not open on Shiina's screen (helper code $code).")
        }
    }

    /**
     * System actions (alarm/timer/calendar insert) open their handler on
     * Shiina's screen through the helper while it is up, instead of the
     * accessibility port's `startActivity`, which would land on the user's
     * screen. A [PendingIntent] as this app lets the helper land the action
     * when the clock refuses shell (SET_ALARM needs the calling app's own
     * grant); the helper still forces the launch display. Without a screen
     * it asks before falling back, never opening on the main screen blindly.
     */
    override suspend fun systemAction(action: SystemAction): SystemActionResult {
        if (screen() == null) {
            val what = "Running system action ${action.javaClass.simpleName}"
            if (!confirmMainScreen(what)) {
                return SystemActionResult(mainScreenDeclined(what))
            }
            val r = fallback.systemAction(action)
            return if (r.result is ActionResult.Ok) {
                r.copy(result = onUserScreen(r.result, "ran on your own screen instead of Shiina's") as ActionResult.Ok)
            } else {
                r
            }
        }
        val before = nextAlarmMs()
        val readable = before != null || runCatching {
            appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        }.getOrNull() != null
        val intent = SystemIntents.toIntent(SystemIntents.spec(action))
        val pending = runCatching {
            val code = pendingSeq.incrementAndGet().toInt()
            PendingIntent.getActivity(
                appContext, code, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }.getOrNull()
        return when (val code = host.systemAction(intent, pending)) {
            VirtualDisplayHost.START_OK, VirtualDisplayHost.START_OK_COLD_IGNORED -> SystemActionResult(
                result = ActionResult.Ok(),
                handledBy = host.topPackage(),
                nextAlarmBefore = before,
                nextAlarmAfter = nextAlarmMs(),
                alarmReadable = readable,
                showing = !action.silent,
            )
            VirtualDisplayHost.START_UNRESOLVED -> SystemActionResult(
                ActionResult.Failed(SystemActionResult.NOT_SUPPORTED), alarmReadable = readable,
            )
            VirtualDisplayHost.START_IN_USE -> SystemActionResult(
                ActionResult.Failed("app_in_use_by_user", APP_OPENED_BY_USER), alarmReadable = readable,
            )
            START_IN_USE_BY_OTHER -> SystemActionResult(
                ActionResult.Failed(APP_IN_USE_BY_OTHER_TASK, OTHER_TASK_HAS_IT), alarmReadable = readable,
            )
            else -> SystemActionResult(
                ActionResult.Failed("launch_failed", "The action did not open on Shiina's screen (helper code $code)."),
                alarmReadable = readable,
            )
        }
    }

    private fun nextAlarmMs(): Long? = runCatching {
        val am = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return null
        am.nextAlarmClock?.triggerTime
    }.getOrNull()

    override suspend fun openAppCopy(packageName: String, userId: Int, cold: Boolean): ActionResult {
        if (screen() == null) {
            val what = "Opening $packageName (user $userId)"
            if (!confirmMainScreen(what)) return mainScreenDeclined(what)
            return onUserScreen(fallback.openAppCopy(packageName, userId, cold), "opened $packageName on your own screen instead of Shiina's")
        }
        return when (val code = host.launchInUser(packageName, userId, cold)) {
            VirtualDisplayHost.START_OK, VirtualDisplayHost.START_OK_COLD_IGNORED -> {
                openedHere += packageName
                ActionResult.Ok()
            }
            VirtualDisplayHost.START_NOT_FOUND -> ActionResult.Failed("copy_not_found", "$packageName is not installed in that copy.")
            VirtualDisplayHost.START_USER_NOT_ALLOWED -> ActionResult.Failed("copy_not_found", "That copy of the app cannot be used here.")
            VirtualDisplayHost.START_IN_USE -> ActionResult.Failed("app_in_use_by_user", APP_OPENED_BY_USER)
            START_IN_USE_BY_OTHER -> ActionResult.Failed(APP_IN_USE_BY_OTHER_TASK, OTHER_TASK_HAS_IT)
            VirtualDisplayHost.START_ERROR -> ActionResult.Failed("display_error", "Shiina's screen refused to open that copy (helper error, rebuilt once). Wait a moment and try again.")
            else -> refused("The app did not open on Shiina's screen (helper code $code).")
        }
    }

    /** Map a `/workspace/...` sandbox path to a real file under filesDir/workspace (same roots and escape refusal as the fallback port). */
    private fun workspaceFile(path: String): File? {
        // IMP-146: strip every leading slash so an absolute child can never
        // escape the root via File(parent, child) resolution, and require a
        // separator-boundary canonical containment (a bare startsWith lets
        // "workspace-evil" satisfy a "workspace" root).
        val rel = path.removePrefix("/workspace/").removePrefix("/workspace")
            .trimStart('/').trimStart('\\')
        if (rel.isBlank() || rel.split('/').any { it == ".." || it == "." }) return null
        fun inside(file: File, root: File): Boolean {
            val rp = root.canonicalPath
            val fp = file.canonicalPath
            return fp == rp || fp.startsWith(rp + File.separator)
        }
        val roots = listOf(
            File(appContext.filesDir, "workspace"),
            File(appContext.filesDir, "sandbox/workspace"),
            File(appContext.cacheDir, "workspace"),
        )
        for (root in roots) {
            val f = File(root, rel)
            if (f.exists() && f.isFile && inside(f, root)) return f
        }
        val direct = File(appContext.filesDir, rel)
        if (direct.exists() && direct.isFile && inside(direct, appContext.filesDir)) {
            return direct
        }
        return null
    }

    override suspend fun waitStable(timeoutMs: Long): Boolean {
        // Frames only: no tree to stabilize. Wait a beat so an action's picture settles.
        delay(minOf(timeoutMs, STABLE_MS.coerceAtLeast(0)))
        return true
    }

    /** Put [text] on Shiina's screen through the clipboard; the helper restores the user's own clipboard afterwards. */
    private suspend fun paste(text: String): ActionResult {
        if (!host.setClip(text)) return refused("Shiina could not prepare the clipboard.")
        if (!host.chord(KeyEvent.KEYCODE_V)) return refused("Pasting did not reach Shiina's screen.")
        return ActionResult.Ok(hint = PASTED)
    }

    /** A stroke through [x1],[y1] to [x2],[y2], its points spread evenly over [durationMs]. */
    private fun line(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = DEFAULT_SWIPE_MS): Triple<IntArray, IntArray, LongArray> {
        val steps = (durationMs / STEP_MS).coerceIn(2, 40).toInt()
        val xs = IntArray(steps + 1)
        val ys = IntArray(steps + 1)
        val times = LongArray(steps + 1)
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            xs[i] = (x1 + (x2 - x1) * t).toInt()
            ys[i] = (y1 + (y2 - y1) * t).toInt()
            times[i] = durationMs * i / steps
        }
        return Triple(xs, ys, times)
    }

    private fun refused(why: String, code: String = "operation_failed"): ActionResult =
        ActionResult.Failed(code, why)

    /**
     * The verb reached the user's own screen instead of Shiina's: the phone
     * helper is what makes Shiina's screen exist, and without it the fallback
     * port acts for real on the user's phone. Saying so keeps the run honest —
     * a tool result that claims success while the user watches their own screen
     * move is the worst answer of all.
     */
    private fun onUserScreen(r: ActionResult, what: String): ActionResult {
        if (r !is ActionResult.Ok) return r
        val note = "No Shiina screen is up (the phone helper is not connected): $what."
        return r.copy(hint = r.hint?.let { "$note $it" } ?: note)
    }

    private companion object {
        /** Points along a swipe are this far apart in time. */
        const val STEP_MS = 20L

        /** How long a read waits for the picture to settle. */
        const val STABLE_MS = 300L

        /** The helper's "the app is on the user's screen" launch code. */
        const val START_IN_USE_BY_OTHER = 7

        const val SEE_AND_TAP = "Shiina's own screen is read by sight: use find_visually, then tap the point it gives."
        const val APP_OPENED_BY_USER = "You are using that app on your own screen; bring it over or close it first."
        const val OTHER_TASK_HAS_IT = "Another running task is using that app on Shiina's screen."
        const val PASTED = "The text went in by pasting: check the box before sending."
    }
}
