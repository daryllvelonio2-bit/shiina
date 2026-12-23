package com.example.shiina.cap.phone.shell

import com.example.shiina.diagnostics.DiagLog

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.UserHandle
import android.os.SystemClock
import android.os.UserManager
import android.util.Log
import android.view.Display
import com.example.shiina.core.screen.uistate.AppCopies
import com.example.shiina.cap.phone.shell.ShellService.Companion.TAG
import com.example.shiina.cap.phone.shell.ShellService.Companion.PER_USER_RANGE
import com.example.shiina.cap.phone.shell.ShellService.Companion.START_OK
import com.example.shiina.cap.phone.shell.ShellService.Companion.START_IN_USE_ON_MAIN
import com.example.shiina.cap.phone.shell.ShellService.Companion.START_NOT_FOUND
import com.example.shiina.cap.phone.shell.ShellService.Companion.START_ERROR
import com.example.shiina.cap.phone.shell.ShellService.Companion.START_OK_COLD_IGNORED
import com.example.shiina.cap.phone.shell.ShellService.Companion.START_INVALID_LINK
import com.example.shiina.cap.phone.shell.ShellService.Companion.START_IN_USE_BY_OTHER
import com.example.shiina.cap.phone.shell.ShellService.Companion.START_UNRESOLVED
import com.example.shiina.cap.phone.shell.ShellService.Companion.PROFILE_API_VISIBILITY_HIDDEN
import com.example.shiina.cap.phone.shell.ShellService.Companion.TASK_INFO
import com.example.shiina.cap.phone.shell.ShellService.Companion.USER_CURRENT
import com.example.shiina.cap.phone.shell.ShellService.Companion.sameCopy

// Helper service: launching apps, links and sharing, system actions, clones and multi-user, own pages
/**
 * Call IActivityTaskManager.startActivityAsUser ([ShellService.startActivityAsUser]) under the shell package name, with [options] (which display it lands on).
 * True when the system accepted it (result >= 0); on refusal, record the result code ([what] marks which launch) and return false. Throws when the interface is unavailable, and the caller falls back to another route.
 */
/**
 * ActivityOptions for launching onto [displayId]. While the main screen is off, first wake the group holding Shiina's display (see [DisplayAwake.beforeUse]),
 * otherwise the app lands on a sleeping display and cannot be tapped after launch.
 */
internal fun ShellService.launchOptions(displayId: Int): ActivityOptions {
    awake.beforeUse(displayId)
    return ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
}

internal fun ShellService.startAsShell(intent: Intent, resolvedType: String?, options: Bundle, userId: Int, what: String): Boolean {
    // (caller, callingPackage, intent, resolvedType, resultTo, resultWho, requestCode,
    //  flags, profilerInfo, options, userId) on API 29-30; API 31+ inserts a
    //  callingFeatureId (null here) right after the calling package name.
    val method = startActivityAsUser
    val args: Array<Any?> = if (method.parameterTypes.size == 12) {
        arrayOf(null, ShellContext.SHELL_PACKAGE, null, intent, resolvedType, null, null, 0, 0, null, options, userId)
    } else {
        arrayOf(null, ShellContext.SHELL_PACKAGE, intent, resolvedType, null, null, 0, 0, null, options, userId)
    }
    val result = method.invoke(taskManager, *args) as Int
    if (result < 0) DiagLog.warn(TAG, "startActivityAsUser($what) -> $result")
    return result >= 0
}

/**
 * Pre-launch occupancy check: [onMain] true (the user is using it on the main screen) -> [START_IN_USE_ON_MAIN]; [packages] on another Shiina display
 * (only within [userId]'s user when non-null) -> [START_IN_USE_BY_OTHER]; neither gives null.
 * Unreadable task state gives [START_ERROR]: rather not launch than risk disturbing the user.
 */
internal inline fun ShellService.inUseCode(packages: Collection<String>, displayId: Int, userId: Int? = null, onMain: () -> Boolean): Int? = try {
    when {
        onMain() -> START_IN_USE_ON_MAIN
        onOtherOwnDisplay(packages, displayId, userId) -> START_IN_USE_BY_OTHER
        else -> null
    }
} catch (t: Throwable) {
    DiagLog.error(TAG, "cannot inspect main-screen tasks", t)
    START_ERROR
}

/** Among the packages that can handle a link or system action, one has a task on the main screen (see [ShellLinks.inUse] for the rule). */
internal fun ShellService.linkInUseOnMain(packages: List<String>): Boolean =
    ShellLinks.inUse(packages, tasksOn(Display.DEFAULT_DISPLAY).flatMap(::packagesOf).toSet())

/**
 * Launch [packageName] in [userId]'s user (see [startApp]); occupancy looks only at that copy (package + user).
 * For Shiina's own user, launch as before (USER_CURRENT, the PackageManager entry); for another user, first resolve its launch entry within that user,
 * then launch as that user, falling back to `am start --user` when the interface is unavailable.
 */
internal fun ShellService.start(displayId: Int, packageName: String, userId: Int): Int = synchronized(launchLock) {
    if (!ownDisplay(displayId)) return START_ERROR
    inUseCode(listOf(packageName), displayId, userId) { inUseOnMainScreen(packageName, userId) }?.let { return it }
    // The task the last run left behind is still at the back of the main screen: move the whole task back and continue on that page instead of opening a fresh one from the start
    if (resumeKept(displayId, packageName, userId)) return START_OK
    val intent = launchIntent(packageName, userId) ?: return START_NOT_FOUND
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val options = launchOptions(displayId).toBundle()
    // For another user's copy, first use the launcher-icon route: some systems prompt 'open with which one' for programmatically started copies, while this route never prompts
    val component = intent.component
    if (userId != myUser && component != null && startAsLauncher(component, userId, options)) {
        rehomeIfMislanded(displayId, packageName, userId)
        return START_OK
    }
    val ok = try {
        startAsShell(intent, null, options, if (userId == myUser) USER_CURRENT else userId, "$packageName, user $userId")
    } catch (t: Throwable) {
        DiagLog.warn(TAG, "startActivityAsUser unavailable, falling back to am start", t)
        val component = intent.component?.flattenToShortString() ?: return START_NOT_FOUND
        val user = if (userId == myUser) emptyArray() else arrayOf("--user", "$userId")
        exec("am", "start", *user, "--display", "$displayId", "-n", component) == 0
    }
    if (ok) rehomeIfMislanded(displayId, packageName, userId)
    return if (ok) START_OK else START_ERROR
}

/**
 * Open [component], a launch page in another user [userId], the way the launcher would: ILauncherApps.startActivityAsUser (the interface behind LauncherApps.startMainActivity),
 * with the same [options] (launching onto Shiina's display). The system checks the caller against that user: shell holds cross-user permission,
 * and the package name matches its own uid. False when the interface is absent or refused (throws), and the caller switches to startActivityAsUser.
 */
internal fun ShellService.startAsLauncher(component: ComponentName, userId: Int, options: Bundle): Boolean = try {
    val la = launcherApps ?: throw IllegalStateException("no launcherapps service")
    val user = UserHandle.getUserHandleForUid(userId * PER_USER_RANGE)
    // From Android 11: (caller, callingPackage, callingFeatureId, component, sourceBounds, opts, user); earlier versions lack callingFeatureId
    val m = la.javaClass.methods.first { it.name == "startActivityAsUser" && it.parameterTypes.size in 6..7 && ComponentName::class.java in it.parameterTypes }
    val args: Array<Any?> = if (m.parameterTypes.size == 7) arrayOf(null, ShellContext.SHELL_PACKAGE, null, component, null, options, user)
    else arrayOf(null, ShellContext.SHELL_PACKAGE, component, null, options, user)
    m.invoke(la, *args)
    true
} catch (t: Throwable) {
    DiagLog.warn(TAG, "launcher-style start of ${component.flattenToShortString()} in user $userId failed", t)
    false
}

/**
 * The intent used to open [packageName]: in Shiina's own user, the PackageManager launch entry; in another user, that user's launch activity
 * (the hidden queryIntentActivitiesAsUser interface, falling back to `cmd package query-activities --user`). Null when none is found.
 */
@SuppressLint("PrivateApi")
internal fun ShellService.launchIntent(packageName: String, userId: Int): Intent? {
    if (userId == myUser) return context.packageManager.getLaunchIntentForPackage(packageName)
    val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(packageName)
    val found = try {
        val pm = context.packageManager
        val m = pm.javaClass.getMethod("queryIntentActivitiesAsUser", Intent::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        (m.invoke(pm, query, 0, userId) as List<*>).filterIsInstance<ResolveInfo>().map { it.activityInfo.packageName to it.activityInfo.name }
    } catch (t: Throwable) {
        DiagLog.warn(TAG, "queryIntentActivitiesAsUser failed, asking the package service", t)
        val args = ActivityQuery.args(Intent.ACTION_MAIN, category = Intent.CATEGORY_LAUNCHER, packageName = packageName, user = "$userId")
        sh(*args.toTypedArray()).takeIf { it.first == 0 }?.second?.let(ActivityQuery::parse)
    }
    val (pkg, cls) = found?.firstOrNull { it.first == packageName } ?: return null
    return Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(ComponentName(pkg, cls))
}

/** Any of these packages has a task on another Shiina display (not [displayId]): an app another task is using. With [userId] non-null, only that user's copy counts. */
internal fun ShellService.onOtherOwnDisplay(packages: Collection<String>, displayId: Int, userId: Int? = null): Boolean {
    val others = synchronized(displays) { displays.keys.toSet() } - displayId
    if (others.isEmpty()) return false
    val displayField = TASK_INFO.getField("displayId")
    return allTasks().any { t -> displayField.getInt(t) in others && packages.any { isCopy(t, it, userId) } }
}

/** The task is [packageName]'s copy in [userId]'s user (see [sameCopy] for the rule). */
internal fun ShellService.isCopy(task: Any, packageName: String, userId: Int?): Boolean =
    sameCopy(packagesOf(task), runCatching { TASK_INFO.getField("userId").getInt(task) }.getOrNull(), packageName, userId)

/**
 * Some launchers are trampolines: the exported entry activity forwards to the real
 * activity with a fresh start that drops the requested display (Huawei Browser's
 * `.Main2` -> `.BrowserPCActivity` lands on display 0 even with `--display 10`, so
 * the previous app stays in front on Shiina's screen). After a launch that reported
 * success, pull the copy's tasks onto [displayId] when any landed on the main
 * screen. The pre-launch occupancy check ([inUseCode]) already refused the launch
 * when the user was using the app, so a task that just landed on display 0 here is
 * the one we started; it must not be re-checked with [inUseOnMainScreen], which
 * would see it resumed there and refuse the move.
 *
 * All of the copy's tasks are scanned every poll, not just the newest: a
 * trampoline leaves its entry task behind on the requested display (verified
 * on device: Browser's empty `.Main2` task sits on the virtual display while
 * `.BrowserPCActivity` lands on display 0), so the newest-by-activity task can
 * already be "home" while the real page is stranded. Stranded tasks are moved
 * as soon as they appear; polling continues briefly after the first sighting
 * so a late-arriving escape is still caught.
 */
internal fun ShellService.rehomeIfMislanded(displayId: Int, packageName: String, userId: Int) {
    try {
        val idField = TASK_INFO.getField("taskId")
        val displayField = TASK_INFO.getField("displayId")
        val deadline = SystemClock.uptimeMillis() + REHOME_WAIT_MS
        var firstSeenMs = -1L
        while (true) {
            val now = SystemClock.uptimeMillis()
            val tasks = allTasks().filter { isCopy(it, packageName, userId) }
            if (tasks.isNotEmpty() && firstSeenMs < 0L) firstSeenMs = now
            val stranded = tasks.filter { displayField.getInt(it) == Display.DEFAULT_DISPLAY }
            if (stranded.isNotEmpty()) {
                for (task in stranded) {
                    val id = idField.getInt(task)
                    if (moveRoot(id, displayId)) {
                        Log.i(TAG, "task $id ($packageName) landed off display $displayId; moved it there")
                    } else {
                        DiagLog.warn(TAG, "task $id ($packageName) landed off display $displayId; could not move it there")
                    }
                }
                return
            }
            // Nothing stranded: done once tasks have been visible for a short
            // grace period (a trampoline's escape lands within it), or at deadline.
            if (firstSeenMs >= 0L && now - firstSeenMs >= REHOME_GRACE_MS) return
            if (now >= deadline) return
            Thread.sleep(REHOME_POLL_MS)
        }
    } catch (t: Throwable) {
        DiagLog.warn(TAG, "rehome check failed for $packageName", t)
    }
}

private const val REHOME_WAIT_MS = 4_000L
private const val REHOME_GRACE_MS = 1_000L
private const val REHOME_POLL_MS = 150L

/** [restartApp] acts on the copy in [userId]'s user: only that copy's tasks are considered and only that user's process is ended; a copy installed in another user is untouched. */
internal fun ShellService.restart(displayId: Int, packageName: String, userId: Int): Int = synchronized(launchLock) {
    // Displays this service did not create (including the main screen) are never touched, and their processes are never ended first either
    if (!ownDisplay(displayId)) return START_ERROR
    val decision = try {
        // Another task is using it on another Shiina display: never end its process
        if (onOtherOwnDisplay(listOf(packageName), displayId, userId)) return START_IN_USE_BY_OTHER
        // Restarting from scratch: the copy the last task left at the back of the main screen is Shiina's own leftover, so close it first; it does not count as user state
        dropKept(packageName, userId)
        val displayField = TASK_INFO.getField("displayId")
        val taskDisplays = allTasks().filter { isCopy(it, packageName, userId) }.map { displayField.getInt(it) }
        ColdStart.decide(taskDisplays, displayId, inUseOnMainScreen(packageName, userId))
    } catch (t: Throwable) {
        DiagLog.error(TAG, "cannot inspect tasks", t)
        return START_ERROR
    }
    if (launchIntent(packageName, userId) == null) return START_NOT_FOUND
    when (decision) {
        ColdStart.IN_USE -> START_IN_USE_ON_MAIN
        ColdStart.WARM -> start(displayId, packageName, userId).let { if (it == START_OK) START_OK_COLD_IGNORED else it }
        ColdStart.RESTART -> {
            val user = if (userId == myUser) "current" else "$userId"
            if (exec("am", "force-stop", "--user", user, packageName) != 0) return START_ERROR
            start(displayId, packageName, userId)
        }
    }
}

/**
 * This phone's users, read via stock Android's UserInfo / UserProperties (hidden-interface reflection): flags, type, profile group, whether running, quiet mode,
 * whether media is shared with the current user, whether hidden from other apps. Null when the user list is unreadable; individually unreadable fields stay empty (counted as unsatisfied; see [AppCopies]).
 */
@SuppressLint("PrivateApi")
internal fun ShellService.users(): List<AppCopies.User>? {
    val um = runCatching { context.getSystemService(UserManager::class.java) }.getOrNull()
        ?: UserManager::class.java.getMethod("get", Context::class.java).invoke(null, context) as UserManager
    val list = (runCatching { um.javaClass.getMethod("getAliveUsers").invoke(um) }.getOrNull()
        ?: runCatching { um.javaClass.getMethod("getUsers").invoke(um) }.getOrNull()) as? List<*> ?: return null
    val info = Class.forName("android.content.pm.UserInfo")
    // The system's own names for the flags (the same UserInfo.flagsToString dumpsys user uses, including system-custom flags); when reflection fails, read dumpsys user
    val flagsToString = runCatching { info.getMethod("flagsToString", Int::class.javaPrimitiveType) }.getOrNull()
    val dumped by lazy { sh("dumpsys", "user").takeIf { it.first == 0 }?.second?.let(AppCopies::parseDumpsys).orEmpty() }
    return list.filterNotNull().map { u ->
        val id = info.getField("id").getInt(u)
        val flags = info.getField("flags").getInt(u)
        val handle = UserHandle.getUserHandleForUid(id * PER_USER_RANGE)
        val props = runCatching { um.javaClass.getMethod("getUserProperties", UserHandle::class.java).invoke(um, handle) }.getOrNull()
        fun prop(name: String): Any? = props?.let { p -> runCatching { p.javaClass.getMethod(name).invoke(p) }.getOrNull() }
        val names = flagsToString?.let { m -> runCatching { (m.invoke(null, flags) as? String)?.let(::flagNames) }.getOrNull() }
            ?: dumped[id]?.flagNames
        val group = runCatching { info.getField("profileGroupId").getInt(u) }.getOrDefault(AppCopies.NO_PROFILE_GROUP)
        val running = runCatching { um.isUserRunning(handle) }.getOrDefault(false)
        AppCopies.User(
            id = id,
            flags = flags,
            type = runCatching { info.getField("userType").get(u) as? String }.getOrNull(),
            profileGroupId = group,
            running = running,
            unlocked = running && runCatching { um.isUserUnlocked(handle) }.getOrDefault(false),
            quiet = runCatching { um.isQuietModeEnabled(handle) }.getOrDefault(false),
            mediaShared = prop("isMediaSharedWithParent") as? Boolean,
            hidden = (prop("getProfileApiVisibility") as? Int)?.let { it == PROFILE_API_VISIBILITY_HIDDEN },
            flagNames = names,
            // parentId in dumpsys is the profile group (written only when it is neither itself nor 'no group'); include it when read
            parentId = group.takeIf { it != id && it != AppCopies.NO_PROFILE_GROUP } ?: if (flagsToString == null) dumped[id]?.parentId else null,
        )
    }
}

/** Split a flagsToString result (such as "CLONED_PROFILE|FULL|INITIALIZED", braces on some versions) into names. */
internal fun ShellService.flagNames(s: String): List<String> = s.trim('{', '}', ' ').split('|', ' ', ',').map(String::trim).filter(String::isNotEmpty)

/**
 * Open Shiina's compatibility self-check page ([SystemIntents.OWN_PAGE_CLASS]) on this display as the shell user, via the same route as [startApp]
 * (startActivityAsUser with setLaunchDisplayId, falling back to `am start --display`). That page is open only to holders of INTERACT_ACROSS_USERS_FULL
 * (shell has it, ordinary apps do not); shell launches are exempt from background-activity-start limits. The package must be Shiina's own; no other component is ever opened.
 */
internal fun ShellService.startOwnPage(displayId: Int, intent: Intent): Int {
    val component = intent.component ?: return START_INVALID_LINK
    val mine = runCatching { context.packageManager.getPackagesForUid(allowedUid)?.toList() }.getOrNull().orEmpty()
    // Only Shiina can reach this service; verify the package once more (when Shiina's package is unknown, recognize the class name only)
    if (component.className != SystemIntents.OWN_PAGE_CLASS || (mine.isNotEmpty() && component.packageName !in mine)) return START_INVALID_LINK
    // Open a fresh page every time: clear the old page with its task, so the new one is certainly on top of Shiina's display
    val page = Intent().setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    val options = launchOptions(displayId).toBundle()
    val ok = try {
        startAsShell(page, null, options, USER_CURRENT, "own page")
    } catch (t: Throwable) {
        DiagLog.warn(TAG, "startActivityAsUser unavailable, falling back to am start", t)
        exec("am", "start", "--display", "$displayId", "--activity-clear-task", "-n", component.flattenToShortString()) == 0
    }
    return if (ok) START_OK else START_ERROR
}

/**
 * Activities that can handle [intent], as (package name, full class name). When the system API cannot answer on this side, ask the system service instead (see [ActivityQuery]); null when neither works.
 * [type] is the intent's data type (supplied separately in the command).
 */
internal fun ShellService.activitiesFor(intent: Intent, type: String?): List<Pair<String, String>>? = try {
    // Non-exported activities resolve but cannot be started (they sneak in when querying by package, such as Taobao's search-result page): treat them as no handler
    context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        .filter { it.activityInfo.exported }
        .map { it.activityInfo.packageName to it.activityInfo.name }
} catch (t: Throwable) {
    DiagLog.warn(TAG, "queryIntentActivities failed, asking the package service", t)
    val args = ActivityQuery.args(intent.action!!, type, intent.dataString, intent.categories?.firstOrNull(), intent.`package`)
    sh(*args.toTypedArray()).takeIf { it.first == 0 }?.second?.let(ActivityQuery::parse)
        .also { if (it == null) DiagLog.error(TAG, "cannot resolve ${intent.action}") }
}

internal fun ShellService.packagesOf(task: Any): List<String> = listOf("baseActivity", "topActivity").mapNotNull {
    (TASK_INFO.getField(it).get(task) as? ComponentName)?.packageName
}

/** Implementation of [ShellService.startView]. */
internal fun ShellService.launchView(displayId: Int, action: String?, uri: String?, packageName: String?): Int = synchronized(launchLock) {
    if (!ownDisplay(displayId)) return START_ERROR
    ShellLinks.refuse(action, uri, packageName)?.let { return it }
    val intent = Intent(action ?: Intent.ACTION_VIEW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    uri?.let { intent.data = Uri.parse(it) }
    packageName?.let { intent.setPackage(it) }
    // Web-style links go only to activities declared openable from a link, never to an app's internal pages
    if (action == null) intent.addCategory(Intent.CATEGORY_BROWSABLE)
    val candidates = activitiesFor(intent, null) ?: return START_ERROR
    if (candidates.isEmpty()) return START_UNRESOLVED
    val handlers = candidates.map { it.first }.distinct()
    inUseCode(handlers, displayId) { linkInUseOnMain(handlers) }?.let { return it }
    candidates.singleOrNull()?.let { (pkg, cls) -> intent.component = ComponentName(pkg, cls) }
    val options = launchOptions(displayId).toBundle()
    val ok = try {
        startAsShell(intent, null, options, USER_CURRENT, "link")
    } catch (t: Throwable) {
        DiagLog.warn(TAG, "startActivityAsUser unavailable, falling back to am start", t)
        val target = intent.component?.let { listOf("-n", it.flattenToShortString()) }
            ?: (listOf("-a", intent.action!!) + listOfNotNull(uri?.let { "-d" }, uri) + listOfNotNull(packageName?.let { "-p" }, packageName) +
                (if (action == null) listOf("-c", Intent.CATEGORY_BROWSABLE) else emptyList()))
        exec("am", "start", "--display", "$displayId", *target.toTypedArray()) == 0
    }
    if (ok) handlers.forEach { rehomeIfMislanded(displayId, it, myUser) }
    return if (ok) START_OK else START_ERROR
}

/** Implementation of [ShellService.startShare]. */
internal fun ShellService.launchShare(displayId: Int, packageName: String, text: String): Int = synchronized(launchLock) {
    if (!ownDisplay(displayId)) return START_ERROR
    val intent = ShareIntent.of(packageName, text)
    val candidates = activitiesFor(intent, ShareIntent.TYPE) ?: return START_ERROR
    if (candidates.isEmpty()) return START_UNRESOLVED
    inUseCode(listOf(packageName), displayId) { inUseOnMainScreen(packageName) }?.let { return it }
    candidates.singleOrNull()?.let { (pkg, cls) -> intent.component = ComponentName(pkg, cls) }
    val options = launchOptions(displayId).toBundle()
    val ok = try {
        startAsShell(intent, ShareIntent.TYPE, options, USER_CURRENT, "share")
    } catch (t: Throwable) {
        DiagLog.warn(TAG, "startActivityAsUser unavailable, falling back to am start", t)
        exec(*ShareIntent.amArgs(displayId, packageName, text, intent.component?.flattenToShortString()).toTypedArray()) == 0
    }
    if (ok) rehomeIfMislanded(displayId, packageName, myUser)
    return if (ok) START_OK else START_ERROR
}

/** Implementation of [ShellService.startShareFile]. */
internal fun ShellService.launchShareFile(displayId: Int, packageName: String, uri: String, mime: String, text: String): Int = synchronized(launchLock) {
    if (!ownDisplay(displayId)) return START_ERROR
    val target = Uri.parse(uri)
    val intent = ShareIntent.ofFile(packageName, target, mime, text)
    val candidates = activitiesFor(intent, mime) ?: return START_ERROR
    if (candidates.isEmpty()) return START_UNRESOLVED
    inUseCode(listOf(packageName), displayId) { inUseOnMainScreen(packageName) }?.let { return it }
    candidates.singleOrNull()?.let { (pkg, cls) -> intent.component = ComponentName(pkg, cls) }
    val options = launchOptions(displayId).toBundle()
    val ok = try {
        startAsShell(intent, mime, options, USER_CURRENT, "share file")
    } catch (t: Throwable) {
        DiagLog.warn(TAG, "startActivityAsUser unavailable, falling back to am start", t)
        exec(*ShareIntent.amArgsFile(displayId, packageName, target, mime, text, intent.component?.flattenToShortString()).toTypedArray()) == 0
    }
    if (ok) rehomeIfMislanded(displayId, packageName, myUser)
    return if (ok) START_OK else START_ERROR
}

/** Implementation of [ShellService.startSystemAction]. */
internal fun ShellService.launchSystemAction(displayId: Int, intent: Intent, asShiina: PendingIntent?): Int = synchronized(launchLock) {
    if (!ownDisplay(displayId)) return START_ERROR
    // Shiina's own compatibility self-check page: open it directly on this display as the shell user
    if (intent.component?.className == SystemIntents.OWN_PAGE_CLASS) return startOwnPage(displayId, intent)
    if (!SystemIntents.allowed(intent.action, intent.dataString)) return START_INVALID_LINK
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val candidates = activitiesFor(intent, intent.type) ?: return START_ERROR
    if (candidates.isEmpty()) return START_UNRESOLVED
    val handlers = candidates.map { it.first }.distinct()
    inUseCode(handlers, displayId) { linkInUseOnMain(handlers) }?.let { return it }
    val options = launchOptions(displayId)
    val asShell = try {
        startAsShell(intent, intent.type, options.toBundle(), USER_CURRENT, "${intent.action}")
    } catch (t: Throwable) {
        DiagLog.warn(TAG, "startActivityAsUser(${intent.action}) refused as shell", t)
        false
    }
    if (asShell) {
        handlers.forEach { rehomeIfMislanded(displayId, it, myUser) }
        return START_OK
    }
    if (asShiina == null) return START_ERROR
    // From Android 14, a PendingIntent's sender must explicitly allow it to start an activity from the background
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        options.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
    }
    return try {
        asShiina.send(context, 0, null, null, null, null, options.toBundle())
        handlers.forEach { rehomeIfMislanded(displayId, it, myUser) }
        START_OK
    } catch (t: Throwable) {
        DiagLog.warn(TAG, "sending ${intent.action} as Shiina failed", t)
        START_ERROR
    }
}
