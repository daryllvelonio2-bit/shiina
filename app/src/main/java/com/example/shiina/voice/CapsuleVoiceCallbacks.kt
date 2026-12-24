package com.example.shiina.voice

import android.content.Context
import com.example.shiina.setup.VoiceInputController
import com.example.shiina.setup.VoiceUiState
import kotlinx.coroutines.flow.StateFlow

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
    return CapsuleVoiceCallbacks(
        controller = controller,
        state = controller.state,
        startListening = { startRouted() },
        stopListening = { routed?.stop(); routed = null },
        onSend = onSend,
        onEdit = onEdit,
        cancelListening = { cancelRouted() },
        isDisabled = { VoiceSource.isMicDisabled(context) },
    )
}
