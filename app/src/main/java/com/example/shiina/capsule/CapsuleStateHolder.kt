package com.example.shiina.capsule

import android.graphics.Bitmap
import com.example.shiina.core.agent.RunProgress
import com.example.shiina.core.agent.TaskState
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * P171–P180 floating-capsule contract (app-side only).
 *
 * The capsule overlay renders ONLY what this holder publishes. The future host
 * (chat / FrontDesk glue in ShiinaApp or ChatLoopRunner — deliberately not
 * touched here) registers [CapsuleActions] once and publishes state changes;
 * until then every flow keeps its honest empty default and the UI shows
 * empty/unavailable notes, never sample data.
 *
 * Core contracts found and reused by name (see the host report):
 * - `core/frontdesk/FrontDesk.kt`: `DeskTaskPhase.NeedsYou/Running`,
 *   `DeskTaskView.line/recent/need`, `DeskNeed.prompt/options/action`.
 * - `core/frontdesk/DeskEvent.kt`: `DeskEvent.NeedsAnswer/NeedsAction/Progress`.
 * - `core/device/shell/HelperRestore.kt`: `capsuleAlways` revive wish — the
 *   core already models "capsule always shown" as a restore reason; nothing
 *   app-side consumes it yet.
 * - `voice/CapsuleVoiceCallbacks.kt` (P155): `CapsuleVoiceCallbacks` +
 *   `capsuleVoiceCallbacks(...)` — consumed by CapsuleChatCard, not redefined.
 * No capsule/overlay type exists in core; names below are new app-side types.
 */

/** What the capsule itself looks like right now. Orange when [NeedsYou]. */
sealed interface CapsuleVisualState {
    /** Collapsed dot (arc closed, edge-snapped or hidden via the Hide slot). */
    data object Dot : CapsuleVisualState

    /** Idle half-circle docked at a screen edge; tap expands. */
    data object Idle : CapsuleVisualState

    /** Work in progress; [label] is the host-published progress line.
     *  IMP-168: [progress] is the optional 0..1 fraction of the running
     *  task (null = unknown, the ring spins); the capsule draws its
     *  determinate arc only when the host publishes a fraction. */
    data class Working(val label: String = "", val progress: Float? = null) : CapsuleVisualState

    /** Something needs the user; [count] is the host-published pending count. */
    data class NeedsYou(val count: Int = 1) : CapsuleVisualState

    /** Capsule hidden by the user/host; the service removes its window. */
    data object Closed : CapsuleVisualState
}

/** One thread/chatcard line published by the host: [role] is "user"/"shiina"/"system". */
data class CapsuleLine(val role: String, val text: String)

/**
 * Host-registered actions. Every field is nullable on purpose: null means
 * "the host has not wired this yet" and the UI must say so honestly instead
 * of pretending the action did something.
 *
 * [onSlotAction] receives the persisted slot id (see CapsuleShortcutsPrefs);
 * the host owns NEW_CHAT / VOICE_CALL / TEACH / OPEN_SHIINA / SAVED_TASK(id).
 * [onSetEnabled] is the master-switch hook: the host starts/stops
 * CapsuleService from it (service start is the host's job, P173).
 * [onOpenApp] is the P175 handoff: the host opens MainActivity. The capsule
 * service itself never launches activities (a background service launching
 * one is unreliable and would bypass host navigation).
 */
data class CapsuleActions(
    val onSlotAction: ((slotId: String) -> Unit)? = null,
    val onSend: ((String) -> Unit)? = null,
    val onStop: (() -> Unit)? = null,
    // Open-full/handoff is one job ("take me to Shiina"): [onOpenFull] is
    // the preferred seam, [onOpenApp] its fallback (the host registers
    // popToChat() for both today). The card shows a single "Open Shiina"
    // chip firing [fireOpenFull]; this pair stays so a host that wires
    // only onOpenApp still opens, and an unwired host still notes honestly.
    val onOpenFull: (() -> Unit)? = null,
    val onAnswer: ((String) -> Unit)? = null,
    val onDismissNeedsYou: (() -> Unit)? = null,
    /**
     * P175 handoff fallback (see [onOpenFull]): the host opens
     * MainActivity. The capsule service itself never launches activities
     * (a background service launching one is unreliable and would bypass
     * host navigation).
     */
    val onOpenApp: (() -> Unit)? = null,
    val onSetEnabled: ((Boolean) -> Unit)? = null,
    /**
     * P191: tap on flagged (Surface) notification hints. The host opens the
     * hint talk (one Shiina message in today's notices conversation) and
     * navigates to it; null = host not wired, the tap says so honestly.
     */
    val onOpenHints: (() -> Unit)? = null,
    /**
     * P177/P178 screenshot seam: suspends while the HOST takes a real
     * main-screen shot and maps it to [CapsuleCaptureShot]. The overlay
     * host (CapsuleService) hides its own window around this call and
     * restores it after — the callback must only screenshot, never hide
     * windows or fake a bitmap. Null = capture honestly unavailable:
     * [CapsuleStateHolder.requestRegionCapture] /
     * [CapsuleStateHolder.requestAskAboutScreen] then say so and the
     * region overlay is never shown over an invented frame.
     *
     * Exact host line (ShiinaApp's CapsuleActions registration; see
     * CapsuleService KDoc):
     * `onCaptureScreen = { when (val s = ScreenAccessibility.instance.value?.takeMainScreenshot()) { ... } }`
     * (a11y `takeMainScreenshot`, API 30+; no MediaProjection consent) —
     * wired in ShiinaApp.kt:431-441 (verified 2026-12-16).
     */
    val onCaptureScreen: (suspend () -> CapsuleCaptureShot)? = null,
    /**
     * P177/P178 send-with-image seam: sends [text] (may be empty) together
     * with the held [CapsulePendingImage]. Null = chat-side attach not
     * wired; [CapsuleStateHolder.fireSendWithImage] then leaves the image
     * held and notes that nothing was sent. WIRED in ShiinaApp
     * (ShiinaApp.kt:443-452): the host drives `ChatState.attachImageFile`
     * (chat/ChatModels.kt) on the staged file, fills [text] as the draft,
     * sends and pops to chat — see CapsuleService KDoc. This callback is
     * only the capsule-side seam, never a fake send.
     */
    val onSendImage: ((text: String, image: CapsulePendingImage) -> Unit)? = null,
    /**
     * P14: the conversation the next staged capture belongs to, supplied by
     * the host (ShiinaApp reads ChatState's active conversation) so the
     * capsule service can register the staged shot as a user screen in that
     * conversation's workspace at staging time. Null/unset = registration
     * skipped, nothing is invented.
     */
    val activeConversationId: (() -> String?)? = null,
)

/**
 * P177/P178 held image waiting for the next send: a staged JPEG file
 * ([filePath], the source of truth — written by `stageRegionEdit` /
 * `stageFullScreen` in RegionCapture.kt) and/or a live [bitmap] ref for
 * hosts that keep one. [region] marks an annotated crop vs a whole-screen
 * attach; [width]/[height] are the staged image's pixel size (0 = unknown).
 * Confirming a capture replaces this slot; cancelling leaves it untouched
 * (Shiina's `regionDelivery`/`restoreRegionInput` semantics).
 */
data class CapsulePendingImage(
    val filePath: String? = null,
    val bitmap: Bitmap? = null,
    val width: Int = 0,
    val height: Int = 0,
    val region: Boolean = false,
    /**
     * P14: workspace screen id minted when this staged shot was registered
     * as a user screen (chat/UserScreenCapture.registerStagedCapture);
     * null when unregistered. The send host composes the turn by this id
     * instead of attaching the file generically.
     */
    val screenId: String? = null,
)

/**
 * Single publication point between the future host/chat and the capsule UI.
 *
 * Publish APIs are deliberately tiny ([publishVisualState], [publishThread],
 * [publishNeedsYou], [registerActions]). Host mapping notes:
 * - FrontDesk `active` views -> [CapsuleVisualState.Working] label from
 *   `DeskTaskView.line` (fallback `recent.lastOrNull()`), and
 *   [CapsuleVisualState.NeedsYou] count from views in `DeskTaskPhase.NeedsYou`.
 * - [needsYouReason] <- first NeedsYou view's `need?.prompt` (may be null).
 * - [chipLabel] <- the same progress line for the collapsed chip.
 * - [thread] <- host-owned chat lines; the capsule never reads ChatState.
 */
object CapsuleStateHolder {

    private val _visualState = MutableStateFlow<CapsuleVisualState>(CapsuleVisualState.Idle)
    val visualState: StateFlow<CapsuleVisualState> = _visualState.asStateFlow()

    /** Short label for the collapsed capsule chip; empty = no chip text. */
    private val _chipLabel = MutableStateFlow("")
    val chipLabel: StateFlow<String> = _chipLabel.asStateFlow()

    /** Why the capsule is orange; null when nothing is pending. */
    private val _needsYouReason = MutableStateFlow<String?>(null)
    val needsYouReason: StateFlow<String?> = _needsYouReason.asStateFlow()

    /** IMP-084: NeedsYou choice pills (the desk card's needOptions), shown in the Capsule. */
    private val _needsYouOptions = MutableStateFlow<List<String>>(emptyList())
    val needsYouOptions: StateFlow<List<String>> = _needsYouOptions.asStateFlow()

    /** Card title supplied by the host; empty = the card shows its own note. */
    private val _title = MutableStateFlow("")
    val title: StateFlow<String> = _title.asStateFlow()

    private val _thread = MutableStateFlow<List<CapsuleLine>>(emptyList())
    val thread: StateFlow<List<CapsuleLine>> = _thread.asStateFlow()

    private val _actions = MutableStateFlow<CapsuleActions?>(null)
    val actions: StateFlow<CapsuleActions?> = _actions.asStateFlow()

    /** P177/P178 held captured image; null = nothing staged. Confirm replaces, cancel keeps, send consumes. */
    private val _pendingImage = MutableStateFlow<CapsulePendingImage?>(null)
    val pendingImage: StateFlow<CapsulePendingImage?> = _pendingImage.asStateFlow()

    /**
     * One-shot capture requests (P177 region / P178 full-screen). The
     * overlay host (CapsuleService) collects and runs them; the card only
     * requests. No replay: a request nobody is hosting is dropped, never
     * queued into a stale surprise capture.
     */
    private val _captureRequests = MutableSharedFlow<CapsuleCaptureKind>(extraBufferCapacity = 1)
    val captureRequests: SharedFlow<CapsuleCaptureKind> = _captureRequests.asSharedFlow()

    /** Honest one-line note for the last no-op (null callback tapped, etc.). */
    private val _lastNote = MutableStateFlow<String?>(null)
    val lastNote: StateFlow<String?> = _lastNote.asStateFlow()

    /**
     * IMP-131: true only while [CapsuleService] has actually attached its
     * overlay window (published by the service itself on start/destroy).
     * The persisted enabled wish alone is NOT proof of running — the
     * system may kill the plain started service — so the QS tile derives
     * its state from this flag (see [CapsuleTilePolicy]) instead of
     * claiming STATE_ACTIVE for a capsule that is not on screen.
     */
    private val _serviceRunning = MutableStateFlow(false)
    val serviceRunning: StateFlow<Boolean> = _serviceRunning.asStateFlow()

    /** Published by CapsuleService only: overlay attached -> true. */
    fun publishServiceRunning(running: Boolean) {
        _serviceRunning.value = running
    }

    fun registerActions(actions: CapsuleActions?) {
        _actions.value = actions
    }

    /** Stage the held image (capture confirm); replaces any previous one. */
    fun publishPendingImage(image: CapsulePendingImage?) {
        _pendingImage.value = image
    }

    /** Drop the held image without sending (chip Remove / after a sent image). */
    fun clearPendingImage() {
        _pendingImage.value = null
    }

    /**
     * IMP-168: live ring fraction from a running [TaskState].
     *
     * The host publishes this into [CapsuleVisualState.Working.progress];
     * null = honest unknown (the ring spins). Sources, in priority order:
     * - [RunProgress.Replay]: (step - 1) / total, clamped to 0..1.
     * - [RunProgress.Task] with done/total: done / total, clamped.
     * - otherwise null: a model step in flight has no honest fraction,
     *   and a guessed percentage would lie about task completion.
     *
     * Kept in the app-side holder (not core) because it only maps core
     * [TaskState] to the capsule's display fraction; core stays untouched.
     */
    fun progressFraction(state: TaskState): Float? {
        val running = state as? TaskState.Running ?: return null
        // IMP-105: spawn_agent batch drain is an honest fraction too;
        // Retrying / SwitchingModel carry no fraction (ring spins).
        (running.subStatus as? com.example.shiina.core.agent.SubStatus.SubtasksDone)?.takeIf { it.total > 0 }?.let {
            return (it.done.toFloat() / it.total.toFloat()).coerceIn(0f, 1f)
        }
        return when (val p = running.progress) {
            is RunProgress.Replay ->
                if (p.total > 0) ((p.step - 1).toFloat() / p.total.toFloat()).coerceIn(0f, 1f) else null
            is RunProgress.Task -> {
                val done = p.done
                val total = p.total
                if (done != null && total != null && total > 0)
                    (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                else null
            }
            else -> null
        }
    }

    fun publishVisualState(state: CapsuleVisualState) {
        _visualState.value = state
    }

    fun publishChipLabel(label: String) {
        _chipLabel.value = label
    }

    fun publishTitle(value: String) {
        _title.value = value
    }

    /** Publish the card thread; copies so later host mutation cannot leak in. */
    fun publishThread(lines: List<CapsuleLine>) {
        _thread.value = lines.toList()
    }

    fun appendLine(line: CapsuleLine) {
        _thread.update { it + line }
    }

    /** Atomically publish the NeedsYou reason + visual state (P175). */
    fun publishNeedsYou(reason: String?, count: Int = 1, options: List<String> = emptyList()) {
        _needsYouReason.value = reason?.trim()?.takeIf { it.isNotEmpty() }
        _needsYouOptions.value = options.mapNotNull { it.trim().takeIf { t -> t.isNotEmpty() } }
        _visualState.value = CapsuleVisualState.NeedsYou(count.coerceAtLeast(1))
    }

    fun clearNeedsYou() {
        _needsYouReason.value = null
        _needsYouOptions.value = emptyList()
        if (_visualState.value is CapsuleVisualState.NeedsYou) {
            _visualState.value = CapsuleVisualState.Idle
        }
    }

    fun publishNote(note: String?) {
        _lastNote.value = note?.trim()?.takeIf { it.isNotEmpty() }
    }

    // --- guarded dispatchers: null-safe, honest notes, never fake success ---

    fun fireSlotAction(slotId: String) {
        val cb = _actions.value?.onSlotAction
        if (cb == null) {
            publishNote("Shortcut host not wired yet — nothing opened.")
            return
        }
        cb(slotId)
    }

    fun fireSend(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val cb = _actions.value?.onSend
        if (cb == null) {
            publishNote("Chat host not wired yet — message not sent.")
            return
        }
        cb(trimmed)
    }

    fun fireStop() {
        val cb = _actions.value?.onStop
        if (cb == null) {
            publishNote("Stop host not wired yet — nothing stopped.")
            return
        }
        cb()
    }

    fun fireOpenFull() {
        val cb = _actions.value?.onOpenFull ?: _actions.value?.onOpenApp
        if (cb == null) {
            publishNote("Open-full host not wired yet.")
            return
        }
        cb()
    }

    fun fireAnswer(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val cb = _actions.value?.onAnswer
        if (cb == null) {
            publishNote("Answer host not wired yet — nothing sent.")
            return
        }
        cb(trimmed)
        clearNeedsYou()
    }

    fun fireDismissNeedsYou() {
        val cb = _actions.value?.onDismissNeedsYou
        if (cb == null) {
            publishNote("Dismiss host not wired yet — still needs you.")
            return
        }
        cb()
        clearNeedsYou()
    }

    /** P14: host-supplied active conversation for staging-time screen registration; null when unwired. */
    fun activeConversationId(): String? = _actions.value?.activeConversationId?.invoke()?.takeIf { it.isNotBlank() }

    /** P191: flagged-hints tap — host opens the one-message hint talk. */
    fun fireOpenHints() {
        val cb = _actions.value?.onOpenHints
        if (cb == null) {
            publishNote("Flagged notices host not wired yet — nothing opened.")
            return
        }
        cb()
    }

    /** P175 handoff: host opens the app; the service never launches it itself. */
    fun fireOpenApp() {
        val cb = _actions.value?.onOpenApp
        if (cb == null) {
            publishNote("Handoff host not wired yet — open Shiina from the launcher.")
            return
        }
        cb()
    }

    /**
     * P177: ask the overlay host to capture and open the region editor.
     * Null capture callback = honestly unavailable, no overlay, no fake
     * bitmap. The host collects [captureRequests] and owns the
     * hide-window -> screenshot -> restore dance around [captureScreen].
     */
    fun requestRegionCapture() = requestCapture(CapsuleCaptureKind.Region)

    /** P178: ask the overlay host to attach the whole current screen (no editor). */
    fun requestAskAboutScreen() = requestCapture(CapsuleCaptureKind.FullScreen)

    private fun requestCapture(kind: CapsuleCaptureKind) {
        if (_actions.value?.onCaptureScreen == null) {
            publishNote("Screen capture is not wired yet — nothing captured.")
            return
        }
        _captureRequests.tryEmit(kind)
    }

    /**
     * Run the host's capture callback (host = overlay service, which has
     * already hidden its window). Null when no host wired one — callers
     * treat that as unavailable, never as an empty/blank shot.
     */
    suspend fun captureScreen(): CapsuleCaptureShot? = _actions.value?.onCaptureScreen?.invoke()

    /**
     * P177/P178 send tap with the held image attached. Nothing auto-sends:
     * this fires only from an explicit user send. Returns true when the
     * host callback consumed the image (slot cleared here); false when
     * there is no image or no host callback (image stays held, honest
     * note says nothing was sent).
     */
    fun fireSendWithImage(text: String): Boolean {
        val image = _pendingImage.value
        if (image == null) {
            publishNote("No captured image to send.")
            return false
        }
        val cb = _actions.value?.onSendImage
        if (cb == null) {
            publishNote("Image send is not wired yet — image kept, nothing sent.")
            return false
        }
        cb(text.trim(), image)
        _pendingImage.value = null
        return true
    }

    /**
     * Master-switch hook (P173); the host starts/stops CapsuleService.
     *
     * IMP-131: returns whether the host callback accepted the request
     * (invoked without throwing). Callers that persist an enabled wish
     * (the QS tile) must roll back on false — the old fire-and-forget
     * form let the tile show STATE_ACTIVE for a service that never
     * started. When no host is registered it still publishes the honest
     * "not wired yet" note and returns false.
     */
    fun fireSetEnabled(enabled: Boolean): Boolean {
        val cb = _actions.value?.onSetEnabled
        if (cb == null) {
            publishNote(
                if (enabled) "Capsule service start is not wired yet."
                else "Capsule service stop is not wired yet.",
            )
            return false
        }
        return runCatching { cb(enabled) }.isSuccess
    }
}
