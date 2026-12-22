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
 * the capsule's disabled switch is off, the host must not call
 * [startListening] at all. The host also owns the RECORD_AUDIO permission
 * surface: [VoiceInputController.start] publishes an honest denied error
 * state when permission is missing instead of listening.
 */
data class CapsuleVoiceCallbacks(
    val controller: VoiceInputController,
    val state: StateFlow<VoiceUiState>,
    val startListening: () -> Unit,
    val stopListening: () -> Unit,
    val onSend: (String) -> Unit,
    val onEdit: (String) -> Unit,
)

/**
 * Build the P155 callback contract over a fresh (or host-supplied)
 * [VoiceInputController]. [onSend]/[onEdit] are the host's actions; they
 * receive the settled final transcript — never partials, never invented text.
 */
fun capsuleVoiceCallbacks(
    context: Context,
    controller: VoiceInputController = VoiceInputController(context),
    onSend: (String) -> Unit,
    onEdit: (String) -> Unit,
): CapsuleVoiceCallbacks {
    // STT selection routing: pack/vendor choices settle through the same
    // VoiceSource seam as the composer (final text only); system keeps the
    // live controller flow for partials.
    var routed: VoiceSource.Sess

[tool argument clipped when replayed: middle omitted]

r = VoiceSource.session(
            context, controller,
            onFinal = { text -> if (text.isNotBlank()) onSend(text) },
        )
        routed?.start()
    }
    return CapsuleVoiceCallbacks(
        controller = controller,
        state = controller.state,
        startListening = { startRouted() },
        stopListening = { routed?.stop(); routed = null },
        onSend = onSend,
        onEdit = onEdit,
    )
}
