package com.example.shiina.core.screen.uistate

import com.example.shiina.core.device.access.AppAccessDenied
import com.example.shiina.core.device.access.AppAccessPolicy
import com.example.shiina.core.device.access.AppAccessState
import kotlinx.coroutines.delay

/**
 * The phone port's app-access boundary: every [ScreenPort] member is written out explicitly here (no `by` delegation), so members added to the port later cannot slip through unchecked;
 * tests verify this member by member.
 *
 * Check foreground window ownership around screen reads and actions; opening by target (app, share, link naming an app) only checks the target.
 * The window probe [packages] only reads ownership, captures no content, and creates no screen for checking. When the blocklist is empty, nothing extra is done.
 *
 * Ask about windows less: [snapshot] and [peek] check directly with the window ownership in the screen just read, without asking again; when [windowToken] is given (a counter that changes whenever windows change),
 * a checked result is reused directly while windows and the list are unchanged and [CHECK_TTL_MS] has not elapsed (a screenshot right after the same read, preview frames).
 */
class AppAccessScreenPort(
    private val inner: ScreenPort,
    override val appAccess: AppAccessPolicy,
    private val packages: suspend () -> List<String?>,
    private val protectedUi: () -> Boolean = { false },
    private val ownPackage: String? = null,
    private val windowToken: (() -> Long)? = null,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) : ScreenPort {
    /** Window counter, list version, whether Shiina's own UI was being protected, and the time, from the last passed check. */
    private class Verified(val token: Long, val revision: Long, val guarded: Boolean, val at: Long)

    @Volatile private var verified: Verified? = null

    override suspend fun checkAppAccess() {
        val state = appAccess.current()
        val guarded = protectedUi()
        if (state.blocked.isEmpty() && !guarded) return
        if (stillVerified(state, guarded)) return
        val token = windowToken?.invoke()
        verify(state, packages(), guarded, token)
    }

    private fun stillVerified(state: AppAccessState, guarded: Boolean): Boolean {
        val v = verified ?: return false
        val token = windowToken?.invoke() ?: return false
        return v.token == token && v.revision == state.revision && v.guarded == guarded && clock() - v.at <= CHECK_TTL_MS
    }

    /** Check ownership of the [found] windows; if any ownership is unrecognized, ask about windows again after a short wait. Once passed, record it for [stillVerified] to reuse. */
    private suspend fun verify(state: AppAccessState, found: List<String?>, guarded: Boolean, token: Long?) {
        verified = null
        var s = state
        var targets = found
        var t = token
        if (s.blocked.isNotEmpty() && targets.any { it.isNullOrBlank() }) {
            delay(RETRY_MS)
            t = windowToken?.invoke()
            targets = packages()
            s = appAccess.current()
        }
        for (pkg in targets) {
            if (guarded && ownPackage != null && pkg == ownPackage) throw AppAccessDenied("app_access_protected", pkg)
            s.denial(pkg)?.let { throw it }
        }
        verified = t?.let { Verified(it, s.revision, guarded, clock()) }
    }

    /** Read one screen: whatever was read carries window ownership, checked with it after reading; when the port gives no windows, fall back to asking about windows. */
    private suspend fun observed(read: suspend () -> ScreenSnapshot): ScreenSnapshot {
        val state = appAccess.current()
        val guarded = protectedUi()
        if (state.blocked.isEmpty() && !guarded) return read()
        // Take the counter first: if windows change during the read, it will not be reused next time
        val token = windowToken?.invoke()
        val snap = read()
        verify(appAccess.current(), snap.accessPackages() ?: packages(), guarded, token)
        return snap
    }

    private suspend fun <T> checked(body: suspend () -> T): T {
        checkAppAccess()
        val value = body()
        checkAppAccess()
        return value
    }

    private fun target(packageName: String) {
        appAccess.current().denial(packageName)?.let { throw it }
    }

    // ---------- Screen reading ----------
    override suspend fun snapshot() = observed { inner.snapshot() }
    override suspend fun peek() = observed { inner.peek() }
    override suspend fun screenshotPng() = checked { inner.screenshotPng() }
    override suspend fun readVisibleText() = checked { inner.readVisibleText() }
    override suspend fun frameGrid() = checked { inner.frameGrid() }
    override suspend fun skipScan(thorough: Boolean, ids: List<String>) = checked { inner.skipScan(thorough, ids) }
    override val splashMemory get() = inner.splashMemory
    override suspend fun pageContent(cap: Int) = checked { inner.pageContent(cap) }
    override suspend fun clickSkip(key: Int) = checked { inner.clickSkip(key) }
    override fun uiChanges() = inner.uiChanges()
    override suspend fun tapSkip(x: Int, y: Int) = checked { inner.tapSkip(x, y) }
    override suspend fun isProtected() = checked { inner.isProtected() }
    override suspend fun checkScreen() = checked { inner.checkScreen() }

    // ---------- Actions on the current screen ----------
    override suspend fun tapRef(ref: String, snapshotId: String) = checked { inner.tapRef(ref, snapshotId) }
    override suspend fun tapXY(x: Int, y: Int) = checked { inner.tapXY(x, y) }
    override suspend fun doubleTapRef(ref: String, snapshotId: String) = checked { inner.doubleTapRef(ref, snapshotId) }
    override suspend fun doubleTapXY(x: Int, y: Int) = checked { inner.doubleTapXY(x, y) }
    override suspend fun longPressRef(ref: String, snapshotId: String, holdMs: Long) = checked { inner.longPressRef(ref, snapshotId, holdMs) }
    override suspend fun longPressXY(x: Int, y: Int, holdMs: Long) = checked { inner.longPressXY(x, y, holdMs) }
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String) = checked { inner.typeText(ref, snapshotId, text) }
    override suspend fun clearText(ref: String?, snapshotId: String?) = checked { inner.clearText(ref, snapshotId) }
    override suspend fun typeAt(x: Int, y: Int, text: String) = checked { inner.typeAt(x, y, text) }
    override suspend fun clearAt(x: Int, y: Int) = checked { inner.clearAt(x, y) }
    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean) = checked { inner.scroll(ref, snapshotId, down) }
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = checked { inner.swipe(x1, y1, x2, y2, durationMs) }
    override suspend fun idleScroll(fraction: Double) = checked { inner.idleScroll(fraction) }
    override suspend fun gesture(paths: List<List<Pair<Int, Int>>>, durationMs: Long) = checked { inner.gesture(paths, durationMs) }
    override suspend fun back() = checked { inner.back() }
    override suspend fun pressKey(keyCode: Int) = checked { inner.pressKey(keyCode) }
    override suspend fun setWheel(ref: String, snapshotId: String, value: String) = checked { inner.setWheel(ref, snapshotId, value) }

    // ---------- Waiting and events ----------
    override suspend fun waitStable(timeoutMs: Long) = checked { inner.waitStable(timeoutMs) }
    override suspend fun awaitChange(timeoutMs: Long) = checked { inner.awaitChange(timeoutMs) }
    override suspend fun waitFor(condition: String, value: String?, timeoutMs: Long) = checked { inner.waitFor(condition, value, timeoutMs) }
    override suspend fun nextEvent(kind: String, packageName: String?, timeoutMs: Long) = checked { inner.nextEvent(kind, packageName, timeoutMs) }
    override suspend fun watchEvents(kind: String, packageName: String?, durationMs: Long, maxEvents: Int) =
        checked { inner.watchEvents(kind, packageName, durationMs, maxEvents) }

    // ---------- Open by target: may leave a restricted app, checks only the target ----------
    override suspend fun openApp(packageName: String, cold: Boolean): ActionResult {
        target(packageName)
        return inner.openApp(packageName, cold)
    }

    override suspend fun openAppCopy(packageName: String, userId: Int, cold: Boolean): ActionResult {
        target(packageName)
        return inner.openAppCopy(packageName, userId, cold)
    }

    override suspend fun shareText(packageName: String, text: String): ActionResult {
        target(packageName)
        return inner.shareText(packageName, text)
    }

    /** Whether audio can be shared depends only on whether the inner port implements it, without touching the UI; an actual share checks the target app against the list. */
    override val canShareAudio: Boolean get() = inner.canShareAudio

    override suspend fun shareAudio(packageName: String, path: String, text: String?): ActionResult {
        target(packageName)
        return inner.shareAudio(packageName, path, text)
    }

    /** Whether an image can be shared depends only on whether the inner port implements it, without touching the UI; an actual share checks the target app against the list. */
    override val canShareImage: Boolean get() = inner.canShareImage

    override suspend fun shareImage(packageName: String, path: String, text: String?): ActionResult {
        target(packageName)
        return inner.shareImage(packageName, path, text)
    }

    /** Video sharing is like images: only the implementation matters, without touching the UI. */
    override val canShareVideo: Boolean get() = inner.canShareVideo

    override suspend fun shareVideo(packageName: String, path: String, text: String?): ActionResult {
        target(packageName)
        return inner.shareVideo(packageName, path, text)
    }

    /** Ones naming an app are checked here; ones not naming an app let the port pick the handling app from the list (only the port knows who opens it). */
    override suspend fun openLink(action: String?, uri: String?, packageName: String?): ActionResult {
        packageName?.let(::target)
        return inner.openLink(action, uri, packageName)
    }

    /** Only waits for the occupancy registration, without reading the screen; the target is checked first as when opening, and a restricted app need not be waited for -- reject on the spot. */
    override suspend fun awaitAppFree(packageName: String, userId: Int?, timeoutMs: Long): AppWait {
        target(packageName)
        return inner.awaitAppFree(packageName, userId, timeoutMs)
    }

    /** The handling app is picked by the port from the list (only the port knows who handles it); the foreground afterwards is checked as usual by the execution entry point. */
    override suspend fun systemAction(action: SystemAction) = inner.systemAction(action)

    // ---------- Touching no app UI: pass through as-is ----------
    override suspend fun systemCommand(command: String) = inner.systemCommand(command)
    override suspend fun bulkCalendarInsert(events: List<SystemAction.AddCalendarEvent>) = inner.bulkCalendarInsert(events)
    override suspend fun listApps() = inner.listApps()
    override suspend fun otherProfiles() = inner.otherProfiles()
    override suspend fun appCopies() = inner.appCopies()
    override val afterTask: AfterTaskMarks? get() = inner.afterTask
    /** Check the list both before and after taking over: if the app taken over is restricted, still reject it; the model can presentToUser it back. */
    override suspend fun takeUserApp() = checked { inner.takeUserApp() }
    override suspend fun presentToUser() = inner.presentToUser()

    companion object {
        /** How long to wait before re-asking when a window's ownership is unrecognized (a just-opened window takes a moment to become readable). */
        const val RETRY_MS = 100L

        /** How long a check result may be reused at most while windows are unchanged; covers the small gap before a window event arrives. */
        const val CHECK_TTL_MS = 1_000L
    }
}

/**
 * Ownership of each app window on this screen, following the port's window-probe rules: an app window's ownership is its package name (null when its root node cannot be read);
 * with no app window it is the recognizable foreground app, and with none of that it is an empty screen (empty list). When the port gives no window hierarchy (web, test ports) it is null, and the caller asks separately.
 */
internal fun ScreenSnapshot.accessPackages(): List<String?>? {
    val apps = windows.filter { it.type == "application" }
    if (apps.isNotEmpty()) return apps.map { it.packageName }
    if (hasWindow) return null
    return listOfNotNull(unreadableApp)
}
