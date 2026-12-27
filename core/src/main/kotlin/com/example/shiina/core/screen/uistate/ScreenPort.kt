package com.example.shiina.core.screen.uistate

import com.example.shiina.core.screen.visual.FrameGrid
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

const val DOUBLE_TAP_UNSUPPORTED = "double_tap_unsupported"

const val LONG_PRESS_UNSUPPORTED = "long_press_unsupported"

/** Interval between two taps: short enough to count as a double-tap (Android's double-tap limit is 300 ms). */
const val DOUBLE_TAP_GAP_MS = 120L

/** Default duration of a swipe gesture. */
const val DEFAULT_SWIPE_MS = 400L

/** Inverse of the tap conversion: n = round(p*999/(size-1)), clamped to 0-999. */
fun normalize(p: Int, size: Int): Int {
    if (size <= 1) return 0
    return min(999, max(0, (p * 999.0 / (size - 1)).roundToInt()))
}

/**
 * One element on screen. ref looks like "@e3"; center is in pixels (used inside the port, converted to 0-999 before reaching the model); bounds is [l,t,r,b], normalized to 0-999.
 * [hint]: what an input box shows is a hint/preset text (that is what name holds), not already-entered content.
 * [focused]: holds input focus (Enter and Space act on it).
 * [secret]: a password box.
 * [placeholder]: the input box's own hint (still there after typing, unrelated to the currently shown [name]); null when there is none.
 * [searchField]: the control is a search box by its own semantics (web type=search, role=searchbox, Enter key labeled search; Android search-box controls).
 * [states]: states currently true for the control (names from [UiStates]: selected, checked, expanded, pressed, disabled); flipping a switch shows up when judging action effects.
 * [href]: a web link's target (same-origin links give only the path, starting with /); null on the phone and for non-links.
 */
data class UiElement(
    val ref: String,
    val role: String,
    val name: String,
    val centerX: Int,
    val centerY: Int,
    val bounds: List<Int>,
    val resourceId: String?,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val hint: Boolean = false,
    val focused: Boolean = false,
    /** Keyboard shortcut the page declares for this control on the web (aria-keyshortcuts, accesskey converted to Alt+key), written like web_interact's key. */
    val keyShortcuts: List<String> = emptyList(),
    val secret: Boolean = false,
    val placeholder: String? = null,
    val searchField: Boolean = false,
    val states: Set<String> = emptySet(),
    val href: String? = null,
    /** Long-press only (a list row whose menu appears on press-and-hold): usable as a long-press target, but tapping it often does nothing, so it does not count as [clickable]. */
    val longClickable: Boolean = false,
) {
    /** A node with no name and no interaction carries no information for the model. */
    val meaningful: Boolean get() = name.isNotBlank() || clickable || editable || scrollable
}

/** Control-state names, shared by phone and web. */
object UiStates {
    const val CHECKED = "checked"
    const val SELECTED = "selected"
    const val EXPANDED = "expanded"
    const val PRESSED = "pressed"
    const val DISABLED = "disabled"
    val ALL = setOf(CHECKED, SELECTED, EXPANDED, PRESSED, DISABLED)
}

/**
 * [changedDuringRead]: the UI differs before and after reading this list (the page is moving on its own), so the list may not match the screen.
 * [protected]: there is clear evidence the current page is protected by the system against screenshots, so no frame can be seen.
 * [captureError]: the frame cannot be used as the current content, but there is no basis to assert screenshot protection; the value is a generic error code.
 * Accessibility elements read at this point can still be used, but black or stale frames must not be given to the vision model.
 * [hasWindow]: an app window is on screen (whether or not its root node could be read); only false with no elements is a truly empty screen.
 * [web]: page information when reading a web page; empty for phone reads.
 * [unreadableApp]: window contents cannot be read (secure window, splash screen, displayed elsewhere), but the port knows from the focused window or top task which app is foreground,
 * its package name; null when contents can be read or the foreground is unknown. With it, "no elements" does not mean "no app opened".
 */
data class ScreenSnapshot(
    val snapshotId: String,
    val packageName: String?,
    val elements: List<UiElement>,
    val width: Int,
    val height: Int,
    val changedDuringRead: Boolean = false,
    val protected: Boolean = false,
    val hasWindow: Boolean = true,
    val web: WebInfo? = null,
    val unreadableApp: String? = null,
    /** The full visible hierarchy of phone accessibility windows; web and test ports may omit it. */
    val windows: List<UiWindowTree> = emptyList(),
    /** An app that opened onto the user's main screen after the previous action and was just moved back before this read (see [OpenedElsewhere]); null when there is none. */
    val opened: OpenedElsewhere? = null,
    /** The frame is unusable but screenshot protection is not proven; see the [captureError] note above. */
    val captureError: String? = null,
)

/**
 * An action opened an app outside Shiina's screen, onto the user's main screen (when an app is not opened from its own page on Shiina's screen, the system places it on the main screen).
 * [packageName] is that app (when the system asks which one to open, the package of the asking window), [app] its display name.
 * [pulledBack]: already moved onto Shiina's screen and on top; when false it stayed untouched on the user's main screen (the app the user is using, or the system asking the user).
 * [inProfile]: when this app is installed in two copies (clone, work profile), which copy was opened, [MAIN_PROFILE] the main one or [OTHER_PROFILE] the other; null when only one copy is installed or it cannot be told.
 * [picker]: what opened is the system's "open with which one" window (the same app in two copies, several apps able to open it, etc.). It is never moved: it is left for the user to choose on their own screen,
 * and the task waits paused until they choose; [app] is the name of the app being asked about (when recognized).
 * [closed]: the user dismissed that question and nothing was opened. [byUser]: the chosen app needs the user's own handling, and the user finished handling it on their own screen and tapped continue.
 * [needsUser]: what surfaced on the main screen is a popup the user must handle by hand (sign-in verification, account confirmation, payment confirmation, and the like), left on the main screen for them to tap.
 */
data class OpenedElsewhere(
    val packageName: String, val app: String?, val pulledBack: Boolean, val inProfile: String? = null, val picker: Boolean = false,
    val closed: Boolean = false, val byUser: Boolean = false, val needsUser: Boolean = false,
) {
    /** Still on the user's main screen right now (the user is using it, or the system is asking the user). */
    val onUserScreen: Boolean get() = !pulledBack && !closed && !byUser

    fun toJson(): JsonObject = buildJsonObject {
        put("package", packageName)
        app?.let { put("app", it) }
        put("pulledBack", pulledBack)
        if (onUserScreen) put("onUserScreen", true)
        if (needsUser) put("needsUser", true)
        inProfile?.let { put("inProfile", it) }
        if (picker) put("picker", true)
        if (closed) put("closed", true)
        if (byUser) put("byUser", true)
    }

    companion object {
        const val MAIN_PROFILE = "main"
        const val OTHER_PROFILE = "other"
    }
}

/** UI events received from this task's virtual screen; notification events may come from the whole device. */
data class ScreenEvent(val type: String, val packageName: String?, val text: String?)

/** Targeted search result for a splash-screen "Skip" (see [ScreenPort.skipScan]): the topmost app window's package, and the few controls matched by text / control id; [width]/[height] are screen pixels. */
data class SkipScan(val packageName: String?, val nodes: List<SkipNode>, val width: Int, val height: Int)

/** One matched control: [bounds] in 0-999, [centerX]/[centerY] in pixels; [key] is handed back to [ScreenPort.clickSkip]. */
data class SkipNode(val key: Int, val text: String, val id: String?, val bounds: List<Int>, val centerX: Int, val centerY: Int)

/**
 * Remember the control id (full `package:id/name`) of each app's tapped splash "Skip" button, and check by it first next time, hitting it in one go.
 * Just a small program-side table, never entering app knowledge or prompts; most recently tapped first.
 */
interface SplashMemory {
    fun ids(pkg: String): List<String>
    fun remember(pkg: String, id: String)

    object None : SplashMemory {
        override fun ids(pkg: String) = emptyList<String>()
        override fun remember(pkg: String, id: String) {}
    }
}

/** Text lines read by on-device OCR from the current screen image, with bounds in the same 0-999 coordinates as accessibility elements; [confidence] is the recognizer's 0-1 confidence, null when absent. */
data class VisibleTextLine(val text: String, val bounds: List<Int>, val confidence: Float? = null)

/** Result of a command run by the built-in assistant as the Android shell user. */
data class SystemCommandResult(val exitCode: Int, val output: String)

/** Verification result of reading an input box back after typing; UNKNOWN when it cannot be read back (password box, unreadable node). */
enum class Verification(val wire: String) { MATCH("match"), MISMATCH("mismatch"), UNKNOWN("unknown") }

/**
 * The result of a screen action. Tests and ports read the pure helpers
 * ([refIsFresh], [resolveRefBounds], [wheelPassedTarget]) on the companion,
 * so they work without an instance.
 */
sealed interface ActionResult {
    companion object {
        /** A card/device label is stale unless it was issued during the current snapshot; blank ids never match. */
        fun refIsFresh(currentSnapshotId: String, snapshotId: String?): Boolean =
            !snapshotId.isNullOrBlank() && snapshotId == currentSnapshotId

        /** Bounds for [ref] only when [snapshotId] is the current snapshot's; a stale or blank id refuses to act on a reused ref. */
        fun resolveRefBounds(elements: List<UiElement>, currentSnapshotId: String, ref: String, snapshotId: String?): List<Int>? {
            if (!refIsFresh(currentSnapshotId, snapshotId)) return null
            return elements.firstOrNull { it.ref == ref }?.bounds
        }

        /** True when [value] has passed [target] in the stepping direction ([down] steps increasing). */
        fun wheelPassedTarget(value: Double, target: Double, down: Boolean): Boolean =
            if (down) value > target else value < target
    }
}
    /**
     * The action was issued. The remaining fields are facts the port verified afterwards; null/false means not verified or not applicable:
     * [changed] whether the UI changed across the action; [appSwitched] the current package when the foreground is no longer the target app;
     * [relocated] the ref had expired and, after relocating by the original element's features in the new UI, executed; [relocatedTo] is the relocated element's current name;
     * [switchedByTarget] the new foreground was opened by the target app in its own task (such as sharing to another app), not an external interruption; [verification] the input read-back result;
     * [hint] the port's supplementary note on this result (for example why verification was impossible), passed to the model as-is;
     * [secret] the typing target was a password box (the run record does not record its plaintext on that basis);
     * [settled] with DevTools on the web, true when network idle and a quiet page were reached after the action, false when the cap was hit without settling, otherwise null;
     * [coveredBy] the opened app is on top but another package's window covers it (permission popup, account picker): that package;
     * [chooser] after opening an app the system first asks "which one to open" (the same app installed twice, etc.), and the app has not reached the foreground until a choice is made;
     * [opened] this action opened an app onto the user's main screen (see [OpenedElsewhere]);
     * [inProfile] when the app that just reached the foreground is installed in two copies, which copy was opened (see [OpenedElsewhere.inProfile]): after the system asked which one to open,
     * and reported every time when the target app listed another copy or the other copy was the one requested; [profileUser] is the user id owning the copy now on screen,
     * [requestedUser] is the user copy requested at open time (null when the main copy was requested).
     */
    data class Ok(
        val changed: Boolean? = null,
        val appSwitched: String? = null,
        val relocated: Boolean = false,
        val relocatedTo: String? = null,
        val switchedByTarget: Boolean = false,
        val verification: Verification? = null,
        val hint: String? = null,
        val secret: Boolean = false,
        val settled: Boolean? = null,
        val coveredBy: String? = null,
        val chooser: LaunchChoice? = null,
        val opened: OpenedElsewhere? = null,
        val inProfile: String? = null,
        val profileUser: Int? = null,
        val requestedUser: Int? = null,
    ) : ActionResult

    /** When a ref has expired, reason is "ref_expired". [hint] is the port's supplementary note (for example what is covering the target), appended verbatim after the error explanation. */
    data class Failed(val reason: String, val hint: String? = null) : ActionResult
}

/** When opening an app, this app is currently in use by another task (the same app can be on only one screen at a time). */
const val APP_IN_USE_BY_OTHER_TASK = "app_in_use_by_other_task"

/** The result of [ScreenPort.awaitAppFree]. */
enum class AppWait {
    /** Released; it can now be opened. */
    Free,
    /** Still occupied when the timeout expired. */
    TimedOut,
    /** The task holding it is itself waiting for an app this task holds: waiting further would deadlock, so do not wait. */
    WouldDeadlock,
    /** This port does not contend with other tasks over apps, so there is nothing to wait for. */
    Unsupported,
}

/** The sole entry point through which the agent observes and operates the phone screen, implemented by the Android module. */
interface ScreenPort {
    val appAccess: com.example.shiina.core.device.access.AppAccessPolicy get() = com.example.shiina.core.device.access.AppAccessPolicy.ALLOW

    /** Only checks window ownership, without reading screen content. An empty screen is fine; windows with unknown ownership are rejected. */
    suspend fun checkAppAccess() {}

    suspend fun snapshot(): ScreenSnapshot

    /** Read one screen without registering refs (the model's refs are unaffected); used for irreversibility judgment. */
    suspend fun peek(): ScreenSnapshot = snapshot()
    suspend fun screenshotPng(): ByteArray?
    /** Optional on-device text recognition; null means the current frame is unreadable or the port has no OCR. */
    suspend fun readVisibleText(): List<VisibleTextLine>? = null
    suspend fun tapRef(ref: String, snapshotId: String): ActionResult
    suspend fun tapXY(x: Int, y: Int): ActionResult
    /** Double-tap (the two taps fall within the system's double-tap window); unsupported ports report double_tap_unsupported. */
    suspend fun doubleTapRef(ref: String, snapshotId: String): ActionResult = ActionResult.Failed(DOUBLE_TAP_UNSUPPORTED)
    suspend fun doubleTapXY(x: Int, y: Int): ActionResult = ActionResult.Failed(DOUBLE_TAP_UNSUPPORTED)
    /**
     * Long-press: hold the target for [holdMs] milliseconds before lifting, for controls whose menu opens only on long-press.
     * If the control has its own long-press action, send it; otherwise hold in place at the control's center; unsupported ports report long_press_unsupported.
     */
    suspend fun longPressRef(ref: String, snapshotId: String, holdMs: Long): ActionResult = ActionResult.Failed(LONG_PRESS_UNSUPPORTED)
    suspend fun longPressXY(x: Int, y: Int, holdMs: Long): ActionResult = ActionResult.Failed(LONG_PRESS_UNSUPPORTED)
    suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult
    suspend fun clearText(ref: String?, snapshotId: String?): ActionResult

    /**
     * Type into the input box at this point ([x], [y] in pixels): tap it first; if that yields a focused input box, type normally; when no input box is visible in the tree, paste via the clipboard,
     * and verify against on-screen text before and after typing; if nothing at all changed after pasting, point_not_typed (that point probably is not an input box, or focus was not obtained).
     * By default, tap first then type into the focused box, without separately verifying that point.
     */
    suspend fun typeAt(x: Int, y: Int, text: String): ActionResult =
        tapXY(x, y).let { if (it is ActionResult.Ok) typeText(null, null, text) else it }

    /** Clear the input box at this point, done the same way as [typeAt]. */
    suspend fun clearAt(x: Int, y: Int): ActionResult =
        tapXY(x, y).let { if (it is ActionResult.Ok) clearText(null, null) else it }
    suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ActionResult
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = DEFAULT_SWIPE_MS): ActionResult

    /**
     * Gently nudge-scroll while dwelling ([fraction] of a screen or viewport height, positive is downward), tapping nothing. On the web this uses the same native input as scrolling down, without moving the pointer;
     * on the phone it slowly swipes a small distance over the large scrollable content occupying most of the screen. When scrolling is currently inconvenient (a dialog is up, an IME is showing, an input box holds focus, or no scrollable content is visible), do not scroll,
     * Returns false; true when it scrolled. Does not scroll by default.
     */
    suspend fun idleScroll(fraction: Double): Boolean = false
    /** Multi-touch gesture; each path is pixel points ordered by time, and all fingers move together. */
    suspend fun gesture(paths: List<List<Pair<Int, Int>>>, durationMs: Long): ActionResult = ActionResult.Failed("unsupported")
    suspend fun back(): ActionResult
    suspend fun pressKey(keyCode: Int): ActionResult
    suspend fun openApp(packageName: String, cold: Boolean = false): ActionResult

    /**
     * Open copy [packageName] installed in another user [userId] (clone, work profile, see [appCopies]); otherwise same as [openApp].
     * Fails with copy_not_found when that user is unusable or the app is not installed there. Unsupported ports return unsupported.
     */
    suspend fun openAppCopy(packageName: String, userId: Int, cold: Boolean = false): ActionResult = ActionResult.Failed("unsupported")

    /**
     * When [packageName] (the copy in another user [userId]; null is the main copy) is in use by another task ([APP_IN_USE_BY_OTHER_TASK]),
     * wait at most [timeoutMs] for it to be released. Only wait, do not open: once released, the caller opens it again. When the holding task is itself waiting for an app this task holds,
     * that would be a mutual wait (neither can ever proceed), so do not wait and return [AppWait.WouldDeadlock] immediately. Ports that do not contend over apps return [AppWait.Unsupported].
     */
    suspend fun awaitAppFree(packageName: String, userId: Int?, timeoutMs: Long): AppWait = AppWait.Unsupported

    /**
     * Open a link or an Android settings page on the agent's screen (when [action] is null, open [uri] as VIEW); [packageName] restricts which app opens it.
     * Failure reasons: link_unresolved (no app can open it), invalid_link, app_in_use_by_user. Unsupported ports return unsupported.
     */
    suspend fun openLink(action: String?, uri: String?, packageName: String?): ActionResult = ActionResult.Failed("unsupported")

    /**
     * Share a piece of text to [packageName] (ACTION_SEND text/plain), opening its share page on the agent's screen; only open it, never send.
     * Fails with cannot_share when this app has no page receiving text shares; otherwise as in [openApp] (screen creation, user currently using it, system asking which one to open). Unsupported ports return unsupported.
     */
    suspend fun shareText(packageName: String, text: String): ActionResult = ActionResult.Failed("unsupported")

    /** Whether this port can share audio; when it cannot, the phone tools do not offer phone_share_audio. */
    val canShareAudio: Boolean get() = false

    /**
     * Share an audio clip from the workspace to [packageName] (ACTION_SEND + EXTRA_STREAM, with a content URI readable by the recipient), opening its share page on the agent's screen;
     * only open it, never send. Fails with cannot_share when this app has no page receiving audio shares; unsupported ports return unsupported.
     */
    suspend fun shareAudio(packageName: String, path: String, text: String?): ActionResult = ActionResult.Failed("unsupported")
    /** Whether this port can share images (ACTION_SEND + EXTRA_STREAM); when it cannot, the phone tools do not offer phone_share_image. */
    val canShareImage: Boolean get() = false

    /**
     * Share an image from the workspace to [packageName] (ACTION_SEND + EXTRA_STREAM, with a content URI readable by the recipient), opening its share page on the agent's screen;
     * only open it, never send. Fails with cannot_share when this app has no page receiving image shares; unsupported ports return unsupported.
     */
    suspend fun shareImage(packageName: String, path: String, text: String?): ActionResult = ActionResult.Failed("unsupported")

    /** Whether this port can share video; when it cannot, the phone tools do not offer phone_share_video. */
    val canShareVideo: Boolean get() = false

    /**
     * Share a video from the workspace to [packageName] (ACTION_SEND + EXTRA_STREAM, with a content URI readable by the recipient), opening its share page on the agent's screen;
     * only open it, never send. Fails with cannot_share when this app has no page receiving video shares; unsupported ports return unsupported.
     */
    suspend fun shareVideo(packageName: String, path: String, text: String?): ActionResult = ActionResult.Failed("unsupported")

    /**
     * Perform a system action through the standard Android interface (see [SystemAction]): first check whether any app handles it, reporting not_supported when none does; when one does, hand it over to that app on the agent's screen
     * (creating the screen on first use, and not opening it when the user is using that app on the main screen). Unsupported ports return unsupported.
     */
    suspend fun systemAction(action: SystemAction): SystemActionResult = SystemActionResult(ActionResult.Failed("unsupported"))

    /**
     * Write a batch of events through the Android calendar provider in one go, without opening any calendar UI. The caller has fully validated every event;
     * Return the corresponding failure reason on insufficient permission, no writable calendar, or an uncertain write outcome; never silently retry through another path.
     */
    suspend fun bulkCalendarInsert(events: List<SystemAction.AddCalendarEvent>): SystemActionResult =
        SystemActionResult(ActionResult.Failed(SystemActionResult.NOT_SUPPORTED))

    /**
     * Turn the wheel identified by ref [ref] (or one of its items) to show [value]: complete it in the port in one go (type when typing works, scroll accessibility-wise step by step when that works,
     * otherwise drag by about one step's height), reading back after every few attempts. Unsupported ports report unsupported.
     */
    suspend fun setWheel(ref: String, snapshotId: String, value: String): WheelOutcome =
        WheelOutcome(false, null, null, 0, "none", error = "unsupported")
    suspend fun waitStable(timeoutMs: Long): Boolean
    /**
     * Wait for this screen's next UI change, at most [timeoutMs]; returns true when it arrives. Event-driven ports wake on UI events (accessibility events, page changes),
     * while unsupported ports wait out the full timeout and return false, and the caller re-reads on an interval.
     */
    suspend fun awaitChange(timeoutMs: Long): Boolean { delay(timeoutMs.coerceAtLeast(0)); return false }
    /** Wait for an event-driven UI condition; condition: appear/disappear/activity/stable. */
    suspend fun waitFor(condition: String, value: String?, timeoutMs: Long): Boolean = false
    /** Listen for UI events from the virtual screen, or global notifications; subscribed only during the call. */
    suspend fun nextEvent(kind: String, packageName: String?, timeoutMs: Long): ScreenEvent? = null
    /** Continuously collect events over a period; a single subscription does not miss changes between events. */
    suspend fun watchEvents(kind: String, packageName: String?, durationMs: Long, maxEvents: Int): List<ScreenEvent> =
        listOfNotNull(nextEvent(kind, packageName, durationMs))
    /** Run a command directly through the task's shell helper. */
    suspend fun systemCommand(command: String): SystemCommandResult? = null
    suspend fun listApps(): List<Pair<String, String>> // package name, display name

    /** Apps also installed in another user of this phone (clone, work profile, etc.): package name -> those users' names. Empty when not found or unsupported. */
    suspend fun otherProfiles(): Map<String, List<String>> = emptyMap()

    /** Openable another-copy apps (installed in another user such as a clone or work profile; rules in [AppCopies]); empty when not found or unsupported. */
    suspend fun appCopies(): List<AppCopy> = emptyList()

    /**
     * What to do with this app when the task ends (see [AfterTaskMarks]): only record it, touching nothing now. Ports without end-of-task disposition return null.
     */
    val afterTask: AfterTaskMarks? get() = null

    /** Bring the app currently open on the user's main screen onto the agent's screen to continue working on it; unsupported ports report unsupported. */
    suspend fun takeUserApp(): ActionResult = ActionResult.Failed("unsupported")

    /** Move the app in use on the agent's screen to the top of the user's main screen (hand it back to the user). */
    suspend fun presentToUser(): ActionResult = ActionResult.Failed("unsupported")

    /** Screen diagnosis; null when the port does not support it, and the caller falls back to a rough judgment from the element list. */
    suspend fun checkScreen(): ScreenCheck? = null

    /** Whether the current page is protected by the system against screenshots. */
    suspend fun isProtected(): Boolean = false

    /**
     * Targeted search for splash ads: have the system search inside the app process by words like "Skip" / "skip" and common ad control ids, returning only the few matches instead of reading the whole tree (fast even on large pages).
     * When [thorough] is false, only the most common words are checked (each check is one round trip to the app, which is busy right after starting).
     * [ids] are remembered button ids (see [SplashMemory]), checked first every round, and a hit means no word search this round. Null for unsupported ports.
     */
    suspend fun skipScan(thorough: Boolean = true, ids: List<String> = emptyList()): SkipScan? = null

    /** Skip buttons remembered for each app on this phone; unsupported ports remember nothing. */
    val splashMemory: SplashMemory get() = SplashMemory.None

    /** Number of controls with text or tappability in the topmost app window, counting stops at [cap]: used to tell splash pages from normal pages. Large pages need node-by-node fetching, which is slow (seconds), so keep it off fast paths. */
    suspend fun pageContent(cap: Int): Int? = null

    /** Tap the [key] from [skipScan]'s most recent result: send an accessibility click to the control (or a tappable ancestor), falling back to a center gesture. */
    suspend fun clickSkip(key: Int): Boolean = false

    /** Quick-tap at ([x],[y]) without effect verification (for a second tap on a skip button, speed matters); defaults to [tapXY]. */
    suspend fun tapSkip(x: Int, y: Int): Boolean = tapXY(x, y) is ActionResult.Ok

    /** A signal that this screen's UI changed (content, page, window): only a hint, carrying no content; unsupported ports have no signal. */
    fun uiChanges(): kotlinx.coroutines.flow.Flow<Unit> = kotlinx.coroutines.flow.emptyFlow()

    /** The luminance grid the current frame is reduced to (for judging action effects, see [FrameGrid.sample]); null when there is no frame or the port does not support it. Must stay cheap: no image encoding. */
    suspend fun frameGrid(): FrameGrid? = null
}
