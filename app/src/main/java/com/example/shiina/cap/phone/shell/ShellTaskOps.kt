package com.example.shiina.cap.phone.shell

import com.example.shiina.diagnostics.DiagLog

import android.annotation.SuppressLint
import android.content.ComponentName
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Display
import com.example.shiina.cap.phone.shell.ShellService.Behind
import com.example.shiina.cap.phone.shell.ShellService.Sorting
import com.example.shiina.cap.phone.shell.ShellService.Companion.TAG
import com.example.shiina.cap.phone.shell.ShellService.Companion.MAX_TASKS
import com.example.shiina.cap.phone.shell.ShellService.Companion.PER_USER_RANGE
import com.example.shiina.cap.phone.shell.ShellService.Companion.TASK_INFO
import com.example.shiina.cap.phone.shell.ShellService.Companion.WCT
import com.example.shiina.cap.phone.shell.ShellService.Companion.ACTIVITY_TYPE_UNDEFINED
import com.example.shiina.cap.phone.shell.ShellService.Companion.ACTIVITY_TYPE_STANDARD
import com.example.shiina.cap.phone.shell.ShellService.Companion.resolveTargetUid
import com.example.shiina.cap.phone.shell.ShellService.Companion.sameCopy

// Helper service: task-stack queries, moving displays, staying in the background, and closing out.
/** Whether this package has a visible task on the main screen, or is the main screen's top task. When [userId] is non-null only that user's copy counts (see [sameCopy]). */
internal fun ShellService.inUseOnMainScreen(packageName: String, userId: Int? = null): Boolean {
    val visibleField = runCatching { TASK_INFO.getField("isVisible") }.getOrNull()
    return tasksOn(Display.DEFAULT_DISPLAY).withIndex().any { (index, task) ->
        isCopy(task, packageName, userId) && (visibleField?.getBoolean(task) ?: (index == 0))
    }
}

/**
 * IActivityTaskManager.getTasks: sorted by recency; shell holds REAL_GET_TASKS and can see every app's tasks.
 * The overload shape differs per API level: (maxNum) alone on API 29, (maxNum,
 * ignoreChildren, needActive) added later, and a 4-parameter form taking displayId last
 * from API 31. Prefer the display form when present (INVALID_DISPLAY = no filtering);
 * otherwise fill whatever shape exists - first int is the cap, booleans false - and let
 * the caller filter by TaskInfo.displayId, which exists on every supported level.
 */
private fun ShellService.invokeGetTasks(displayId: Int?): List<*> {
    val methods = taskManager.javaClass.methods.filter { it.name == "getTasks" }
    val method = methods.firstOrNull { it.parameterTypes.size == 4 }
        ?: methods.maxByOrNull { it.parameterTypes.size }
        ?: throw IllegalStateException("no getTasks on IActivityTaskManager")
    var ints = 0
    val args = method.parameterTypes.map { t ->
        when {
            t == Int::class.javaPrimitiveType -> if (ints++ == 0) MAX_TASKS else (displayId ?: Display.INVALID_DISPLAY)
            t == Boolean::class.javaPrimitiveType -> false
            else -> null
        }
    }.toTypedArray()
    return method.invoke(taskManager, *args) as List<*>
}

internal fun ShellService.tasksOn(displayId: Int): List<Any> {
    val displayField = TASK_INFO.getField("displayId")
    return invokeGetTasks(displayId).filterNotNull().filter { displayField.getInt(it) == displayId }
}

/** Tasks on every display: passing INVALID_DISPLAY to the displayId overload means no display filtering. */
internal fun ShellService.allTasks(): List<Any> =
    invokeGetTasks(null).filterNotNull()

internal fun ShellService.task(taskId: Int): Any? {
    val idField = TASK_INFO.getField("taskId")
    return allTasks().firstOrNull { idField.getInt(it) == taskId }
}

internal fun ShellService.sortAndMove(displayId: Int, keep: Array<String>?, close: Array<String>?): Sorting {
    val closed = ArrayList<String>()
    val notes = LinkedHashSet<String>()
    // Already moved behind on the main screen; recorded even if an error occurs midway, so the next launch can pick up.
    val moved = ArrayList<AppsAfterTask.Fate>()
    val hidden = HashSet<Int>()
    try {
        val playing = playingUids()
        if (playing == null) notes += AppsAfterTask.NOTE_PLAYBACK_UNKNOWN
        val rows = tasksOn(displayId)
        val idField = TASK_INFO.getField("taskId")
        val byId = rows.associateBy { idField.getInt(it) }
        val fates = AppsAfterTask.decide(rows.map { afterTaskRow(it, playing) },
            AppsAfterTask.normalize(keep, myUser), AppsAfterTask.normalize(close, myUser))
        var supported = true
        for (f in fates) {
            if (!f.keep) { closed += AppsAfterTask.closedEntry(f); continue }
            if (!supported) { closed += AppsAfterTask.closedEntry(f.copy(keep = false, why = AppsAfterTask.Why.MoveUnsupported)); continue }
            when (keepBehind(byId.getValue(f.task.id))) {
                Behind.OK -> moved += f
                Behind.HIDDEN -> { moved += f; hidden += f.task.id }
                Behind.UNSUPPORTED -> {
                    supported = false
                    notes += AppsAfterTask.NOTE_MOVE_UNSUPPORTED
                    closed += AppsAfterTask.closedEntry(f.copy(keep = false, why = AppsAfterTask.Why.MoveUnsupported))
                }
            }
        }
        // Became audible again after being moved (never marked keep): move back to this display and close with it; if it cannot move back, close directly.
        val playingNow = if (moved.isEmpty()) null else playingUids()
        val nowLoud = moved.map { f -> AppsAfterTask.recheck(f, task(f.task.id)?.let { playingIn(it, playingNow) }) }.filter { !it.keep }
        for (f in nowLoud) {
            sendBackToClose(f.task.id, displayId)
            moved.removeAll { it.task.id == f.task.id }
            closed += AppsAfterTask.closedEntry(f)
        }
    } catch (t: Throwable) {
        DiagLog.error(TAG, "finishDisplay: cannot inspect tasks, closing the rest with the display", t)
        notes += "error ${t.javaClass.simpleName}"
    }
    return Sorting(moved, closed, notes, hidden)
}

/**
 * The last stretch of [finishDisplay], under lock: re-decides by [SettleBehind.closeOut]. Ones still visible after the wait timeout are moved back to this display and closed with it
 * (same path as ones audible again after moving, not left in front of the user), recorded as not kept ([AppsAfterTask.Why.StillInFront]); ones no longer on the main screen are no longer recorded;
 * records the kept ones and releases the display. When waiting was impossible (tasks unreadable, [settled] null) keep as-is and state in the result that it was not checked.
 */
internal fun ShellService.closeOut(displayId: Int, sorting: Sorting, settled: SettleBehind.Plan.Done?): Bundle {
    val (moved, closed, notes) = Triple(sorting.moved, sorting.closed, sorting.notes)
    if (settled == null) notes += AppsAfterTask.NOTE_SETTLE_UNKNOWN
    else try {
        // Do not hold the lock while waiting: back under lock, look again; ones taken by another task meanwhile, or already settled, are untouched.
        val ids = moved.mapTo(LinkedHashSet()) { it.task.id }
        val final = SettleBehind.closeOut(ids, settled.fallback, seenOnMain(ids))
        for (f in moved.filter { it.task.id in final.fallback }) {
            DiagLog.warn(TAG, "task ${f.task.id} is still in front on the main screen, closing it with display $displayId")
            sendBackToClose(f.task.id, displayId)
            closed += AppsAfterTask.closedEntry(f.copy(keep = false, why = AppsAfterTask.Why.StillInFront))
        }
        if (final.fallback.isNotEmpty()) notes += AppsAfterTask.NOTE_STILL_IN_FRONT
        if (final.gone.isNotEmpty()) Log.i(TAG, "tasks ${final.gone} left the main screen while settling; not keeping them")
        moved.removeAll { it.task.id !in final.kept }
    } catch (t: Throwable) {
        DiagLog.error(TAG, "finishDisplay: cannot recheck the main screen", t)
        notes += "error ${t.javaClass.simpleName}"
    }
    // Ones whose unhiding did not succeed: left on the main screen but invisible in recents; next time the same copy opens, resumeKept moves it back and unhides as a make-up.
    val hidden = moved.count { it.task.id in sorting.hidden }
    if (hidden > 0) notes += "$hidden ${AppsAfterTask.NOTE_LEFT_HIDDEN}"
    val keptAt = SystemClock.elapsedRealtime()
    synchronized(kept) { moved.forEach { kept[it.task.id] = KeptTask(it.key, keptAt) } }
    releaseDisplay(displayId)
    return Bundle().apply {
        putStringArray(AppsAfterTask.KEY_KEPT, moved.map { it.key }.toTypedArray())
        putStringArray(AppsAfterTask.KEY_CLOSED, closed.toTypedArray())
        putString(AppsAfterTask.KEY_NOTE, notes.joinToString("; ").ifEmpty { null })
    }
}

/** Tasks not kept are moved back to Shiina's display [displayId] and closed with it; if they cannot move back, closed directly. */
internal fun ShellService.sendBackToClose(taskId: Int, displayId: Int) {
    if (!moveRoot(taskId, displayId)) removeTask(taskId)
}

/** One task row for [AppsAfterTask.decide]: key, whether it is an ordinary app page, whether it is Shiina's own, whether it is audible right now. */
internal fun ShellService.afterTaskRow(t: Any, playing: Map<Int, Set<String>>?): AppsAfterTask.Task {
    val user = runCatching { TASK_INFO.getField("userId").getInt(t) }.getOrDefault(myUser)
    val pkgs = packagesOf(t).distinct()
    val type = runCatching { TASK_INFO.getField("topActivityType").getInt(t) }.getOrNull()
    return AppsAfterTask.Task(
        id = TASK_INFO.getField("taskId").getInt(t),
        keys = pkgs.map { AppsAfterTask.keyOf(it, user, myUser) },
        standard = type == null || type == ACTIVITY_TYPE_UNDEFINED || type == ACTIVITY_TYPE_STANDARD,
        own = pkgs.any { it in ownPackages },
        playing = playingIn(t, playing),
        muted = synchronized(muted) { pkgs.any { muted.contains(AppsAfterTask.keyOf(it, user, myUser)) } },
    )
}

/** This task's app (of the same user's copy) is audible right now; null when unreadable. */
internal fun ShellService.playingIn(task: Any, playing: Map<Int, Set<String>>?): Boolean? {
    playing ?: return null
    val user = runCatching { TASK_INFO.getField("userId").getInt(task) }.getOrNull()
    val pkgs = packagesOf(task)
    return playing.any { (uid, owners) -> (user == null || uid / PER_USER_RANGE == user) && pkgs.any { it in owners } }
}

/**
 * UIDs currently playing -> each UID's packages. First ask the audio service (AudioManager.getActivePlaybackConfigurations,
 * which only gives UIDs with MODIFY_AUDIO_ROUTING); when the UIDs obtained are redacted, fall back to `dumpsys audio`. Only player state started counts
 * (ones muted by Shiina still count as playing: muting is only silence, unmuting plays again). Null when neither can be read.
 */
internal fun ShellService.playingUids(): Map<Int, Set<String>>? {
    val uids = runCatching {
        val configs = context.getSystemService(AudioManager::class.java).activePlaybackConfigurations
        val uidOf = AudioPlaybackConfiguration::class.java.getMethod("getClientUid")
        val stateOf = AudioPlaybackConfiguration::class.java.getMethod("getPlayerState")
        val rows = configs.map { (uidOf.invoke(it) as Int) to (stateOf.invoke(it) as Int) }
        if (rows.any { it.first < 0 }) null
        else rows.filter { it.second == AppsAfterTask.PLAYER_STATE_STARTED }.map { it.first }.toSet()
    }.onFailure { DiagLog.warn(TAG, "playback configurations unavailable", it) }.getOrNull()
        ?: sh("dumpsys", "audio").takeIf { it.first == 0 }?.second?.let(AppsAfterTask::playingUids)
        ?: return null
    return uids.associateWith { uid ->
        runCatching { context.packageManager.getPackagesForUid(uid)?.toSet() }.getOrNull().orEmpty()
    }
}

/**
 * Moves task [row] on Shiina's display to the back of the main screen. After a successful move, a failed reorder/unhide never deletes the task: still-visible ones go to [settleBehind] to wait out the transition,
 * then get reordered to the back; ones hidden throughout return [Behind.HIDDEN], stated in the result, and unhidden when [resumeKept] moves them back next time.
 */
internal fun ShellService.keepBehind(row: Any): Behind {
    val id = TASK_INFO.getField("taskId").getInt(row)
    val token = runCatching { TASK_INFO.getField("token").get(row) }.getOrNull() ?: return Behind.UNSUPPORTED
    if (!transact { wct -> wctCall(wct, "setHidden", token, true) }) return Behind.UNSUPPORTED
    if (!moveRoot(id, Display.DEFAULT_DISPLAY)) {
        transact { wct -> wctCall(wct, "setHidden", token, false) }
        return Behind.UNSUPPORTED
    }
    // Reorder while hidden, then unhide, otherwise the system will not move it; both steps in one transaction.
    val placed = transact { wct ->
        wctCall(wct, "reorder", token, false)
        wctCall(wct, "setHidden", token, false)
    }
    if (placed) return Behind.OK
    // Do not leave it hidden; after unhiding, ones on top go to settleBehind to be reordered to the back.
    if (transact { wct -> wctCall(wct, "setHidden", token, false) }) return Behind.OK
    DiagLog.warn(TAG, "task $id is still hidden on the main screen; resumeKept will unhide it")
    return Behind.HIDDEN
}

/** Tasks in [ids] still on the main screen right now, and whether they are visible; when isVisible is unreadable, judge by "is it the main screen's top task" (tasks there are recency-ordered, fallback only). */
internal fun ShellService.seenOnMain(ids: Set<Int>): List<SettleBehind.Seen> {
    if (ids.isEmpty()) return emptyList()
    val idField = TASK_INFO.getField("taskId")
    val visibleField = runCatching { TASK_INFO.getField("isVisible") }.getOrNull()
    return tasksOn(Display.DEFAULT_DISPLAY).withIndex().mapNotNull { (index, row) ->
        val id = idField.getInt(row)
        if (id !in ids) null else SettleBehind.Seen(id, onMain = true, visible = visibleField?.getBoolean(row) ?: (index == 0))
    }
}

/**
 * Waits for tasks [moved] to the main screen to retreat out of the user's sight, rules in [SettleBehind]. Not called under [launchLock]: waits up to [SettleBehind.TIMEOUT_MS].
 * Returns null when the task list is unreadable (the caller keeps them as-is and states in the result that it was not checked).
 */
internal fun ShellService.settleBehind(moved: Set<Int>): SettleBehind.Plan.Done? = try {
    val start = SystemClock.uptimeMillis()
    var lastReorder: Long? = null
    var watching = moved
    val gone = LinkedHashSet<Int>()
    var done: SettleBehind.Plan.Done? = null
    while (done == null) {
        val now = SystemClock.uptimeMillis()
        when (val plan = SettleBehind.plan(watching, seenOnMain(watching), now - start, lastReorder?.let { now - it })) {
            is SettleBehind.Plan.Done -> done = plan.copy(gone = plan.gone + gone)
            is SettleBehind.Plan.Wait -> {
                gone += plan.gone
                watching = watching - plan.gone
                if (plan.reorder.isNotEmpty()) {
                    lastReorder = now
                    sendToBack(plan.reorder)
                }
                Thread.sleep(SettleBehind.POLL_MS)
            }
        }
    }
    if (done.fallback.isNotEmpty()) DiagLog.warn(TAG, "moved tasks ${done.fallback} are still visible on the main screen after ${SettleBehind.TIMEOUT_MS}ms")
    done
} catch (t: Throwable) {
    DiagLog.error(TAG, "cannot watch moved tasks settle on the main screen", t)
    null
}

/** Reorders these tasks on the main screen to the very back (ones whose transition is unfinished are not failures; looked at again next round). */
internal fun ShellService.sendToBack(ids: Set<Int>) {
    val idField = TASK_INFO.getField("taskId")
    for (row in tasksOn(Display.DEFAULT_DISPLAY)) {
        val id = idField.getInt(row)
        if (id !in ids) continue
        DiagLog.warn(TAG, "moved task $id is still visible on the main screen, sending it back")
        val token = runCatching { TASK_INFO.getField("token").get(row) }.getOrNull() ?: continue
        transact { wct -> wctCall(wct, "reorder", token, false) }
    }
}

/** IActivityTaskManager.moveRootTaskToDisplay; falls back to `am display move-stack` (the same call) when the interface is absent. */
internal fun ShellService.moveRoot(taskId: Int, displayId: Int): Boolean = moveTask(taskId, displayId)

/**
 * The stack holding [taskId], parsed from `cmd activity stack list`
 * ("Stack id=<n>" headers followed by "  taskId=<n>: <component>" lines).
 * TaskInfo has no stackId field on Android 10, and `am display move-stack`
 * needs the stack id, not the task id (verified on device: task 3665 in stack 360).
 */
internal fun ShellService.stackIdForTask(taskId: Int): Int? {
    val (code, out) = sh("cmd", "activity", "stack", "list")
    if (code != 0) return null
    var stack: Int? = null
    for (line in out.lineSequence()) {
        val header = STACK_HEADER.find(line)
        if (header != null) {
            stack = header.groupValues[1].toIntOrNull()
            continue
        }
        if (stack != null && TASK_LINE.find(line)?.groupValues?.get(1)?.toIntOrNull() == taskId) return stack
    }
    return null
}

private val STACK_HEADER = Regex("""^Stack id=(\d+)""")
private val TASK_LINE = Regex("""^\s+taskId=(\d+):""")

/** IActivityTaskManager.removeTask (close the task, like swiping it away in recents); falls back to `am stack remove` when unavailable. */
internal fun ShellService.removeTask(taskId: Int): Boolean = try {
    taskManager.javaClass.getMethod("removeTask", Int::class.java).invoke(taskManager, taskId) as Boolean
} catch (t: Throwable) {
    DiagLog.warn(TAG, "removeTask unavailable, falling back to am", t)
    exec("am", "stack", "remove", "$taskId") == 0
}

/** Builds a WindowContainerTransaction and hands it to the system via IWindowOrganizerController.applyTransaction; returns false when any step fails. */
@SuppressLint("PrivateApi")
internal fun ShellService.transact(build: (Any) -> Unit): Boolean = try {
    val wct = WCT.getConstructor().newInstance()
    build(wct)
    val controller = taskManager.javaClass.getMethod("getWindowOrganizerController").invoke(taskManager)!!
    controller.javaClass.methods.first { it.name == "applyTransaction" && it.parameterTypes.size == 1 }.invoke(controller, wct)
    true
} catch (t: Throwable) {
    DiagLog.warn(TAG, "window container transaction failed", t)
    false
}

@SuppressLint("PrivateApi")
internal fun ShellService.wctCall(wct: Any, method: String, token: Any, flag: Boolean) {
    WCT.getMethod(method, Class.forName("android.window.WindowContainerToken"), Boolean::class.javaPrimitiveType).invoke(wct, token, flag)
}

/** This copy of the app's tasks left on the main screen (not in front of the user) by the last task. Ones the user has since used themselves do not count and are no longer remembered. */
internal fun ShellService.keptOnMain(packageName: String, userId: Int): List<Any> {
    if (synchronized(kept) { kept.isEmpty() }) return emptyList()
    val idField = TASK_INFO.getField("taskId")
    val displayField = TASK_INFO.getField("displayId")
    val visibleField = runCatching { TASK_INFO.getField("isVisible") }.getOrNull()
    val activeField = runCatching { TASK_INFO.getField("lastActiveTime") }.getOrNull()
    val all = allTasks()
    val ids = synchronized(kept) {
        // Tasks already gone, and tasks the user themselves pulled to the foreground, are no longer remembered.
        val alive = all.associateBy { idField.getInt(it) }
        kept.entries.removeAll { (id, k) ->
            val t = alive[id] ?: return@removeAll true
            k.userTookOver(runCatching { activeField?.getLong(t) }.getOrNull())
                .also { if (it) Log.i(TAG, "kept task $id was used by the user since; leaving it alone") }
        }
        kept.keys.toSet()
    }
    return all.filter { t ->
        idField.getInt(t) in ids && displayField.getInt(t) == Display.DEFAULT_DISPLAY && isCopy(t, packageName, userId) &&
            visibleField?.getBoolean(t) != true
    }
}

/** Moves the task left behind on the main screen back to Shiina's display; returns false when there is none, or it cannot move (the caller launches as usual). */
internal fun ShellService.resumeKept(displayId: Int, packageName: String, userId: Int): Boolean {
    val row = runCatching { keptOnMain(packageName, userId).firstOrNull() }.getOrNull() ?: return false
    val id = TASK_INFO.getField("taskId").getInt(row)
    if (!moveRoot(id, displayId)) return false
    // Ones that did not get unhidden at close-out: moving back makes up the unhide once more.
    val token = runCatching { TASK_INFO.getField("token").get(row) }.getOrNull()
    if (token != null && !transact { wct -> wctCall(wct, "setHidden", token, false) }) {
        DiagLog.warn(TAG, "task $id is still hidden after moving it back to display $displayId")
    }
    synchronized(kept) { kept.remove(id) }
    return true
}

/** Before a cold start, closes this copy left behind on the main screen by the last task (left by Shiina itself, not user state). */
internal fun ShellService.dropKept(packageName: String, userId: Int) {
    keptOnMain(packageName, userId).forEach { t ->
        val id = TASK_INFO.getField("taskId").getInt(t)
        if (removeTask(id)) synchronized(kept) { kept.remove(id) }
    }
}

/** All displays' tasks, converted to [MainScreenLog.Task]; an unreadable page kind counts as an ordinary app page. */
internal fun ShellService.taskRows(): List<MainScreenLog.Task> {
    val id = TASK_INFO.getField("taskId")
    val display = TASK_INFO.getField("displayId")
    val user = runCatching { TASK_INFO.getField("userId") }.getOrNull()
    val type = runCatching { TASK_INFO.getField("topActivityType") }.getOrNull()
    return allTasks().map { t ->
        val top = TASK_INFO.getField("topActivity").get(t) as? ComponentName
        MainScreenLog.Task(
            taskId = id.getInt(t),
            displayId = display.getInt(t),
            packageName = top?.packageName ?: (TASK_INFO.getField("baseActivity").get(t) as? ComponentName)?.packageName,
            userId = user?.getInt(t) ?: -1,
            topActivity = top?.className,
            standard = type?.getInt(t)?.let { it == ACTIVITY_TYPE_UNDEFINED || it == ACTIVITY_TYPE_STANDARD } ?: true,
        )
    }
}

/** The uid of the virtual display's top task (the target of directed injection); null when unresolvable (falls back to undirected injection). */
internal fun ShellService.topTaskUid(displayId: Int): Int? = try {
    val task = tasksOn(displayId).firstOrNull() ?: return null
    val top = TASK_INFO.getField("topActivity").get(task) as? ComponentName
    val packageName = top?.packageName ?: return null
    val userId = TASK_INFO.getField("userId").getInt(task)
    resolveTargetUid(Build.VERSION.SDK_INT, packageName, userId) { pkg, user ->
        val pm = context.packageManager
        pm.javaClass.getMethod("getPackageUidAsUser", String::class.java, Int::class.java, Int::class.java)
            .invoke(pm, pkg, 0, user) as Int
    }
} catch (t: Throwable) {
    DiagLog.warn(TAG, "resolve top task uid on display $displayId failed", t)
    null
}
