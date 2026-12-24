package com.example.shiina.voice

import android.content.Context
import com.example.shiina.setup.VoiceInputController
import com.example.shiina.setup.VoiceUiState
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * IMP-177: pure barge-in gate shared by the capsule (and the pattern in
 * Chat/Voice Call) — speech starting while a reply is playing interrupts
 * it only when barge-in is on. Pure (no Android, no prefs): hosts pass the
 * persisted flags and the live playback state in, so the decision is
 * JVM-testable without a Context fake.
 */
fun shouldBargeIn(handsFree: Boolean, bargeInEnabled: Boolean, speaking: Boolean, streaming: Boolean): Boolean =
    handsFree && bargeInEnabled && (speaking || streaming)

/**
 * Callback contract for the floating capsule hold-to-talk (P155).
 *
 * The host (capsule) creates a [CapsuleVoiceCallbacks] once, drives
 * [startListening]/[stopListening] from its press gestures, and renders
 * [state] (listening flag, partial/final text, amplitude, error,
 * on-device capability). [onSend] is the host's send action for a settled
 * final transcript; [onEdit] is the host's "Edit" drop-target action. When
 * the capsule's disabled switch is off (or Speech input is Off, IMP-090),
 * the host must not call [startListening] at all. The host also owns the
 * RECORD_AUDIO permission surface: the System backend's start publishes
 * an honest denied error state when permission is missing instead of
 * listening.
 */
data class CapsuleVoiceCallbacks(
    val controller: VoiceInputController,
    val state: StateFlow<VoiceUiState>,
    val startListening: () -> Unit,
    val stopListening: () -> Unit,
    val onSend: (String) -> Unit,
    val onEdit: (String) -> Unit,
    /** IMP-090: cancel the routed session (pack/vendor included), not just the system recognizer. */
    val cancelListening: () -> Unit = {},
    /** IMP-090: true when Speech input is Off — hosts show the mic disabled and must not start. */
    val isDisabled: () -> Boolean = { false },
    // ---------------------------------------------------- hands-free (IMP-177)
    /**
     * Start hands-free dictation: a routed session stays live across
     * turns (System finals arrive on [state]; pack/vendor finals call
     * [onSend] via the routed session), and with an offline pack the
     * [handsFreeCapture] VAD endpoints utterances instead of the
     * session. Idempotent; no-op when Speech input is Off.
     */
    val startHandsFree: () -> Unit = {},
    /** Stop hands-free dictation and any routed session. Never starts playback. */
    val stopHandsFree: () -> Unit = {},
    /** The VAD capture behind hands-free (pack path); null-safe no-ops when unused. */
    val handsFreeCapture: StreamingVadCapture? = null,
    /** Silero model file for the capture, or null (honest energy fallback). */
    val handsFreeSileroModel: java.io.File? = null,
    /** IMP-177: transcribe one endpointed utterance (pack path only). */
    val transcribeUtterance: suspend (ShortArray) -> String? = { null },
)

/**
 * Build the P155 callback contract over a fresh (or host-supplied)
 * [VoiceInputController]. [onSend]/[onEdit] are the host's actions; they
 * receive the settled final transcript — never partials, never invented text.
 *
 * IMP-090: the speech-input choice is the router's business. [startListening]
 * resolves a fresh [VoiceSource.Session] on every hold (Off → no-op session,
 * System → the controller's live partials, `pack:<name>` → offline pack,
 * `stt:<id>` → vendor session), so flipping Speech input applies without
 * recreating the capsule callbacks. Router errors surface through
 * [CapsuleVoiceCallbacks.state]'s error slot only for the System backend;
 * pack/vendor errors are published into the controller's error state
 * (see [VoiceInputController.publishRouterError]) so the card never
 * spins silently.
 */
fun capsuleVoiceCallbacks(
    context: Context,
    controller: VoiceInputController = VoiceInputController(context),
    onSend: (String) -> Unit,
    onEdit: (String) -> Unit,
): CapsuleVoiceCallbacks {
    // STT selection routing (IMP-090): every hold resolves a fresh session
    // through the unified VoiceSource router (system/pack/vendor/off), so
    // the persisted choice is read at press time, not callback-build time.
    // Pack/vendor settle the final text via onFinal; system keeps the live
    // controller flow for partials. A router error must not spin silently:
    // publish it into the controller's error state the card already shows.
    var routed: VoiceSource.Session? = null
    fun startRouted() {
        routed = VoiceSource.session(
            context, controller,
            onFinal = { text -> if (text.isNotBlank()) onSend(text) },
            onError = { error ->
                controller.publishRouterError(error.message ?: "Listening failed.")
            },
        )
        routed?.start()
    }
    fun cancelRouted() {
        routed?.cancel()
        routed = null
    }
    // IMP-177 hands-free: mirrors Chat's composer (a routed session for
    // System/vendor, the VAD capture for an offline pack) behind the
    // capsule contract, so the card never owns a second mic path.
    // Settled text goes to onSend (the card mirrors it into its draft);
    // barge-in needs the shared playback controller, which the host owns
    // — see CapsuleChatCard's shouldBargeIn gate + ReadAloudHolder.stop().
    val capture = StreamingVadCapture()
    val sileroModel = (SileroVadLocator.availability(context) as? VadAvailability.Silero)?.modelFile
    // IMP-177 verify: vendor finals do not move controller state, so the
    // card's relaunch effect never re-fires for that backend. Track that
    // hands-free is still wanted and rebuild a fresh routed session per
    // settled final (VendorAsrSession is one-shot; VoiceCall pattern).
    val handsFreeActive = AtomicBoolean(false)
    fun startHandsFreeRouted() {
        if (VoiceSource.isMicDisabled(context)) return
        handsFreeActive.set(true)
        cancelRouted()
        routed = VoiceSource.session(
            context, controller,
            onFinal = { text ->
                if (text.isNotBlank()) {
                    onSend(text.trim())
                    if (handsFreeActive.get()) startHandsFreeRouted()
                }
            },
            onError = { error ->
                controller.publishRouterError(error.message ?: "Listening failed.")
            },
        )
        routed?.start()
    }
    fun startHandsFree() {
        if (VoiceSource.isMicDisabled(context)) return
        handsFreeActive.set(true)
        val pack = VoicePrefs.speechInputPack(context) != null ||
            runCatching { VoicePacksStore.enabledPackName(context) }.getOrNull() != null
        if (pack) {
            cancelRouted()
            capture.start(context, sileroModel = sileroModel)
        } else {
            capture.stop()
            startHandsFreeRouted()
        }
    }
    fun stopHandsFree() {
        handsFreeActive.set(false)
        capture.stop()
        cancelRouted()
    }
    return CapsuleVoiceCallbacks(
        controller = controller,
        state = controller.state,
        startListening = { startRouted() },
        stopListening = { routed?.stop(); routed = null },
        onSend = onSend,
        onEdit = onEdit,
        cancelListening = { cancelRouted() },
        isDisabled = { VoiceSource.isMicDisabled(context) },
        startHandsFree = { startHandsFree() },
        stopHandsFree = { stopHandsFree() },
        handsFreeCapture = capture,
        handsFreeSileroModel = sileroModel,
        transcribeUtterance = { pcm ->
            runCatching { transcribePack(context, pcm, VoicePrefs.speechInputPack(context)) }.getOrNull()
        },
    )
}
