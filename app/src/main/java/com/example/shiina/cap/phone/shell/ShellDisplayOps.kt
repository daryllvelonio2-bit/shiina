package com.example.shiina.cap.phone.shell

import com.example.shiina.diagnostics.DiagLog

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.SystemClock
import android.view.Surface
import com.example.shiina.cap.phone.shell.ShellService.Companion.TAG
import com.example.shiina.cap.phone.shell.ShellService.Companion.TASK_INFO
import com.example.shiina.cap.phone.shell.ShellService.Companion.FLAG_OWN_DISPLAY_GROUP
import com.example.shiina.cap.phone.shell.ShellService.Companion.displayFlags
import com.example.shiina.cap.phone.shell.ShellService.Companion.IME_POLICY

// Helper service: virtual display creation, staying awake, orientation sync, and window modes
internal fun ShellService.createVirtualDisplay(surface: Surface, width: Int, height: Int, dpi: Int, trusted: Boolean): Int {
    val flags = displayFlags(Build.VERSION.SDK_INT, trusted)
    val vd = displayManager.createVirtualDisplay("shiina-agent", width, height, dpi, surface, flags)
    val id = vd.display.displayId
    synchronized(displays) { displays[id] = vd }
    setFullscreenWindowingMode(id)
    ensureOrientationWatch()
    setImePolicy(id)
    if (DisplayAwake.needed(flags, FLAG_OWN_DISPLAY_GROUP, displayGroup(id))) awake.start(id)
    return id
}

internal fun ShellService.pokeDisplay(displayId: Int): Boolean {
    val (power, method) = userActivity ?: return false
    return try {
        method.invoke(power, displayId, SystemClock.uptimeMillis(), DisplayAwake.EVENT_TOUCH, 0)
        true
    } catch (t: Throwable) {
        DiagLog.warn(TAG, "userActivity failed, display keep-awake off", t)
        false
    }
}

/** The display group this display belongs to (DisplayInfo.displayGroupId, a hidden field); null when unreadable. */
@SuppressLint("PrivateApi")
internal fun ShellService.displayGroup(displayId: Int): Int? = runCatching {
    val global = Class.forName("android.hardware.display.DisplayManagerGlobal").getMethod("getInstance").invoke(null)!!
    val info = global.javaClass.getMethod("getDisplayInfo", Int::class.java).invoke(global, displayId)!!
    info.javaClass.getField("displayGroupId").getInt(info)
}.getOrNull()

/** Launch only onto virtual displays this service itself created, so a caller passing a wrong display id (such as the main screen) cannot disturb the user. */
internal fun ShellService.ownDisplay(displayId: Int): Boolean = synchronized(displays) { displayId in displays }

/**
 * STEAL_TOP_FOCUS_DISABLED protects main-screen focus, but on some systems it also makes the system ignore background-activity display-move requests.
 * While a Shiina display exists, run an orientation watcher that corrects only this display's orientation, keeping the focus isolation.
 * The watcher is created outside the lock (registration needs a binder call); concurrent display creations keep only one watcher, and the extras are closed.
 */
internal fun ShellService.ensureOrientationWatch() {
    if (Build.VERSION.SDK_INT < 34 || synchronized(displays) { orientationWatch != null }) return
    val watch = runCatching {
        DisplayOrientationWatch(
            taskManager,
            active = { synchronized(displays) { displays.isNotEmpty() } },
            onRequestedOrientation = { taskId, orientation -> requestedOrientations[taskId] = orientation },
            onTaskRemoved = { taskId -> requestedOrientations.remove(taskId) },
            sync = ::syncDisplayOrientations,
        )
    }.onFailure { DiagLog.warn(TAG, "display orientation watcher unavailable", it) }.getOrNull() ?: return
    val spare = synchronized(displays) {
        if (orientationWatch == null && displays.isNotEmpty()) { orientationWatch = watch; null } else watch
    }
    spare?.close()
}

// Cached hidden-API reflection handles so hot orientation/display paths avoid repeated lookups.
private object DisplayReflect {
    val taskDisplayIdField by lazy { runCatching { TASK_INFO.getField("displayId") }.getOrNull() }
    val taskIdField by lazy { runCatching { TASK_INFO.getField("taskId") }.getOrNull() }
    val appCompatField by lazy { runCatching { TASK_INFO.getField("appCompatTaskInfo") }.getOrNull() }
    val wmService by lazy {
        runCatching {
            Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null)
        }.getOrNull()
    }
    val freezeDisplayRotationMethod by lazy {
        wmService?.javaClass?.methods?.firstOrNull { it.name == "freezeDisplayRotation" }
    }
    val setWindowingModeMethod by lazy {
        wmService?.javaClass?.let { cls ->
            runCatching { cls.getMethod("setWindowingMode", Int::class.java, Int::class.java) }.getOrNull()
        }
    }
    val setDisplayImePolicyMethod by lazy {
        wmService?.javaClass?.let { cls ->
            runCatching { cls.getMethod("setDisplayImePolicy", Int::class.java, Int::class.java) }.getOrNull()
        }
    }
}

/**
 * Correct each display's orientation from its top task's app-window aspect. Inside the lock, only snapshot the displays;
 * task queries, field reads, freezeDisplayRotation, and fallback `wm` commands all run outside the lock, never blocking creation, release, or launches.
 */
@SuppressLint("PrivateApi")
internal fun ShellService.syncDisplayOrientations() {
    val ours = synchronized(displays) { displays.toMap() }
    if (ours.isEmpty()) return
    val displayIdField = DisplayReflect.taskDisplayIdField ?: return
    val taskIdField = DisplayReflect.taskIdField ?: return
    val appCompatField = DisplayReflect.appCompatField
    val top = allTasks().groupBy { displayIdField.getInt(it) }
    for ((id, vd) in ours) runCatching {
        val task = top[id]?.firstOrNull() ?: return@runCatching
        val taskId = taskIdField.getInt(task)
        val compat = runCatching { appCompatField?.get(task) }.getOrNull() ?: task
        val cls = compat.javaClass
        // From Android 15 there is an explicit letterbox flag; on 14 the dimensions are filled only in some letterbox modes.
        if (runCatching { cls.getField("topActivityBoundsLetterboxed").getBoolean(compat) }.getOrDefault(true).not()) return@runCatching
        val width = runCatching { cls.getField("topActivityLetterboxWidth").getInt(compat) }.getOrDefault(0)
        val height = runCatching { cls.getField("topActivityLetterboxHeight").getInt(compat) }.getOrDefault(0)
        val display = vd.display
        val mode = display.mode
        val rotation = DisplayOrientation.rotation(
            mode.physicalWidth, mode.physicalHeight, display.rotation, width, height,
            requestedOrientations[taskId] ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
        ) ?: return@runCatching
        // This display may already have been released after the snapshot
        if (!ownDisplay(id)) return@runCatching
        val wm = DisplayReflect.wmService
        val method = DisplayReflect.freezeDisplayRotationMethod
        val ok = wm != null && method != null && runCatching {
            if (method.parameterTypes.size == 3) method.invoke(wm, id, rotation, "shiina") else method.invoke(wm, id, rotation)
        }.isSuccess
        if (!ok) exec("wm", "user-rotation", "-d", "$id", "lock", "$rotation")
    }.onFailure { DiagLog.warn(TAG, "orientation sync failed on display $id", it) }
}

/**
 * Configure only the just-created Shiina display, never the main screen. Some systems default a new external/virtual display to freeform,
 * shrinking apps into small windows and making accessibility coordinates suffer from window scaling. Right after creation, before launching anything, explicitly use fullscreen mode,
 * and later launches, page jumps, and tasks moved back from the main screen all inherit this display's policy.
 */
@SuppressLint("PrivateApi")
internal fun ShellService.setFullscreenWindowingMode(displayId: Int) {
    val wm = DisplayReflect.wmService
    val method = DisplayReflect.setWindowingModeMethod
    val ok = wm != null && method != null && runCatching {
        // WindowConfiguration.WINDOWING_MODE_FULLSCREEN = 1 (hidden constant)
        method.invoke(wm, displayId, 1)
    }.isSuccess
    if (!ok) {
        DiagLog.warn(TAG, "setWindowingMode failed, falling back to wm")
        if (exec("wm", "set-display-windowing-mode", "-d", "$displayId", "1") != 0) {
            DiagLog.warn(TAG, "could not set fullscreen windowing mode on display $displayId")
        }
    }
}

/** Leave what Shiina's screen shows: the virtual display has no launcher, so home closes the tasks open on it. */
internal fun ShellService.homeDisplayOnScreen(displayId: Int): Boolean {
    if (!ownDisplay(displayId)) return false
    return try {
        val idField = DisplayReflect.taskIdField ?: TASK_INFO.getField("taskId")
        for (task in tasksOn(displayId)) removeTask(idField.getInt(task))
        tasksOn(displayId).isEmpty()
    } catch (t: Throwable) {
        DiagLog.warn(TAG, "homeDisplay failed", t)
        false
    }
}

/** IWindowManager.setDisplayImePolicy: the IME never pops onto the user's main screen. See IME_POLICY for the chosen strategy. */
@SuppressLint("PrivateApi")
internal fun ShellService.setImePolicy(displayId: Int) {
    // Per-display IME policy exists from Android 11; below it the call would only log a missing-method warning.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
    val wm = DisplayReflect.wmService
    val method = DisplayReflect.setDisplayImePolicyMethod
    if (wm == null || method == null) return
    runCatching {
        method.invoke(wm, displayId, IME_POLICY)
    }.onFailure { DiagLog.warn(TAG, "setDisplayImePolicy failed", it) }
}
