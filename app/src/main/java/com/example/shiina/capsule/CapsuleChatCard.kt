package com.example.shiina.capsule

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import com.example.shiina.voice.CapsuleVoiceCallbacks

/**
 * P174 expandable capsule chat card + P175 NeedsYou handoff block.
 *
 * Everything renders from CapsuleStateHolder: title, thread lines and the
 * NeedsYou prompt come from holder flows; send/stop/open/answer/dismiss
 * dispatch through the holder's guarded CapsuleActions. Hold-to-talk
 * appears ONLY when [voice] is supplied non-null AND the persisted
 * hold-to-talk switch is on; otherwise the honest text-only note shows.
 * [voice] is supplied by the host via
 * `voice/capsuleVoiceCallbacks(context, controller, onSend, onEdit)` (P155)
 * — this file creates no controller of its own.
 *
 * The P175 block appears only while the holder state is NeedsYou: it shows
 * the host-published reason (or an honest "needs you" fallback when the
 * host published no words), an Answer row that sends through the holder,
 * Dismiss, and "Open Shiina" — which fires the holder's onOpenApp callback
 * so the host opens MainActivity. This composable launches nothing itself.
 */
@Composable
fun CapsuleChatCard(
    voice: CapsuleVoiceCallbacks? = null,
    onClose: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val visualState by CapsuleStateHolder.visualState.collectAsState()
    val holderTitle by CapsuleStateHolder.title.collectAsState()
    val thread by CapsuleStateHolder.thread.collectAsState()
    val chipLabel by CapsuleStateHolder.chipLabel.collectAsState()
    val needsYouReason by CapsuleStateHolder.needsYouReason.collectAsState()
    val lastNote by CapsuleStateHolder.lastNote.collectAsState()
    val holdEnabled = remember(context) { CapsuleShortcutsPrefs.isHoldToTalkEnabled(context) }
    var draft by remember { mutableStateOf("") }
    var answerDraft by remember { mutableStateOf("") }

    Column(
        modifier = modifier.fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(c.surface)
            .border(0.5.dp, c.hair, RoundedCornerShape(22.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        // Title row: host title wins; chip label is the honest fallback.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    holderTitle.ifBlank { "Shiina capsule" },
                    style = ShiinaType.BodyStrong, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (chipLabel.isNotBlank()) {
                    Text(chipLabel, style = ShiinaType.Caption, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            CardIconButton(
                contentDescription = "Close capsule card",
                onClick = onClose,
            ) { Icon(ShiinaIcons.Close, contentDescription = null, tint = c.ink2, modifier = Modifier.size(18.dp)) }
        }

        Spacer(Modifier.height(8.dp))

        // P175: NeedsYou prompt + Answer/Dismiss + handoff, only while pending.
        if (visualState is CapsuleVisualState.NeedsYou) {
            CapsuleEdgeContent(
                reason = needsYouReason,
                answerDraft = answerDraft,
                onAnswerDraftChange = { answerDraft = it },
                onAnswer = {
                    CapsuleStateHolder.fireAnswer(answerDraft)
                    answerDraft = ""
                },
                onDismiss = { CapsuleStateHolder.fireDismissNeedsYou() },
                onOpenApp = { CapsuleStateHolder.fireOpenApp() },
            )
            Spacer(Modifier.height(10.dp))
        }

        // Thread: host-published lines only. Empty = honest empty state.
        if (thread.isEmpty()) {
            Text(
                "No messages yet. Send one below — the host publishes replies here.",
                style = ShiinaType.Caption, color = c.ink3,
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(thread, key = { index, line -> "$index:${line.role}:${line.text.hashCode()}" }) { _, line ->
                    CapsuleThreadLine(line)
                }
            }
        }

        if (lastNote != null) {
            Spacer(Modifier.height(6.dp))
            Text(lastNote.orEmpty(), style = ShiinaType.Hint, color = c.warn)
        }

        Spacer(Modifier.height(10.dp))

        // Input row: text always; hold-to-talk only with voice + switch on.
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                textStyle = ShiinaType.Body.copy(color = c.ink),
                cursorBrush = SolidColor(c.accent),
                maxLines = 4,
                decorationBox = { inner ->
                    Box {
                        if (draft.isEmpty()) {
                            Text("Message Shiina…", style = ShiinaType.Body, color = c.ink3, maxLines = 1)
                        }
                        inner()
                    }
                },
            )
            if (voice != null && holdEnabled) {
                CapsuleHoldToTalk(voice = voice, onTranscript = { heard ->
                    if (heard.isNotBlank()) draft = heard
                })
                Spacer(Modifier.width(4.dp))
            }
            Box(
                Modifier.size(40.dp).clip(CircleShape)
                    .background(if (draft.isBlank()) c.neutralSoft else c.ink)
                    .clickable(enabled = draft.isNotBlank()) {
                        CapsuleStateHolder.fireSend(draft)
                        draft = ""
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    ShiinaIcons.UpArrow, contentDescription = "Send",
                    tint = if (draft.isBlank()) c.ink3 else c.surface,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        if (voice == null) {
            Spacer(Modifier.height(4.dp))
            Text(
                "Voice input is not connected here — text only.",
                style = ShiinaType.Hint, color = c.ink3,
            )
        } else if (!holdEnabled) {
            Spacer(Modifier.height(4.dp))
            Text(
                "Hold-to-talk is off (Floating capsule settings) — text only.",
                style = ShiinaType.Hint, color = c.ink3,
            )
        }

        Spacer(Modifier.height(10.dp))

        // Actions: open-full (handoff), stop, close. All via holder callbacks.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CapsuleActionChip(
                label = "Open full chat",
                onClick = { CapsuleStateHolder.fireOpenFull() },
            )
            CapsuleActionChip(
                label = "Open Shiina",
                onClick = { CapsuleStateHolder.fireOpenApp() },
            )
            Spacer(Modifier.weight(1f))
            Box(
                Modifier.size(40.dp).clip(CircleShape).clickable { CapsuleStateHolder.fireStop() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Stop, contentDescription = "Stop", tint = c.ink, modifier = Modifier.size(22.dp))
            }
        }
    }
}

/** P175 block: prompt + answer field + Answer / Dismiss / handoff. Host words only. */
@Composable
private fun CapsuleEdgeContent(
    reason: String?,
    answerDraft: String,
    onAnswerDraftChange: (String) -> Unit,
    onAnswer: () -> Unit,
    onDismiss: () -> Unit,
    onOpenApp: () -> Unit,
) {
    val c = LocalShiinaColors.current
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(c.warnSoft)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            reason?.takeIf { it.isNotBlank() } ?: "Shiina needs you.",
            style = ShiinaType.BodyStrong, color = c.ink,
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                value = answerDraft,
                onValueChange = onAnswerDraftChange,
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                textStyle = ShiinaType.Body.copy(color = c.ink),
                cursorBrush = SolidColor(c.accent),
                maxLines = 3,
                decorationBox = { inner ->
                    Box {
                        if (answerDraft.isEmpty()) {
                            Text("Answer…", style = ShiinaType.Body, color = c.ink3, maxLines = 1)
                        }
                        inner()
                    }
                },
            )
            Box(
                Modifier.clip(RoundedCornerShape(10.dp)).background(c.ink)
                    .clickable(enabled = answerDraft.isNotBlank()) { onAnswer() }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("Answer", style = ShiinaType.Caption, color = c.surface, maxLines = 1)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CapsuleActionChip(label = "Dismiss", onClick = onDismiss)
            CapsuleActionChip(label = "Open Shiina", onClick = onOpenApp)
            // P191: flagged hints tap opens the one-message hint talk (host).
            CapsuleActionChip(label = "Flagged notices", onClick = { CapsuleStateHolder.fireOpenHints() })
        }
    }
}

@Composable
private fun CapsuleThreadLine(line: CapsuleLine) {
    val c = LocalShiinaColors.current
    val isUser = line.role.equals("user", ignoreCase = true)
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        Box(
            Modifier.clip(RoundedCornerShape(14.dp))
                .background(if (isUser) c.accentSoft else c.fill)
                .padding(horizontal = 10.dp, vertical = 7.dp),
        ) {
            Text(
                line.text,
                style = ShiinaType.Body.copy(fontSize = androidx.compose.ui.unit.TextUnit(14f, androidx.compose.ui.unit.TextUnitType.Sp)),
                color = c.ink,
            )
        }
    }
}

/**
 * Hold-to-talk over the P155 callback contract (P155): long-press starts,
 * plain release SENDS the settled transcript straight via
 * [CapsuleVoiceCallbacks.onSend] (and fills [onTranscript] so the card
 * draft mirrors it), drag UP past the Edit threshold routes to
 * [CapsuleVoiceCallbacks.onEdit] ("Edit" drop target, draft kept for
 * review), drag DOWN cancels and discards. The switch gate lives in the
 * caller: when hold-to-talk is off, this is never composed and start is
 * never called (per the P155 contract note).
 */
@Composable
private fun CapsuleHoldToTalk(voice: CapsuleVoiceCallbacks, onTranscript: (String) -> Unit) {
    val c = LocalShiinaColors.current
    val voiceState by voice.state.collectAsState()
    var dropTarget by remember { mutableStateOf<String?>(null) }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (dropTarget != null) {
            Text(dropTarget!!, style = ShiinaType.Caption,
                color = if (dropTarget!!.startsWith("Edit")) c.accent else c.ink3,
                modifier = Modifier.padding(bottom = 4.dp))
        }
        Box(
            Modifier.size(40.dp).clip(CircleShape)
                .background(if (voiceState.listening) c.accentSoft else c.fill)
                .pointerInput(voice) {
                    var dragY = 0f
                    var started = false
                    val editThresholdPx = 48.dp.toPx()
                    detectDragGesturesAfterLongPress(
                        onDragStart = { dragY = 0f; started = true; voice.startListening() },
                        onDrag = { change, amount -> change.consume(); dragY += amount.y
                            dropTarget = when {
                                dragY <= -editThresholdPx -> "Edit \u2014 release to keep as draft"
                                dragY >= editThresholdPx -> "Release to cancel"
                                else -> "Listening\u2026 drag up for Edit, down to cancel"
                            } },
                        onDragEnd = {
                            val heard = voice.state.value.finalText.ifBlank { voice.state.value.partialText }.trim()
                            when {
                                dragY >= editThresholdPx -> { voice.stopListening(); voice.controller.cancel() }
                                dragY <= -editThresholdPx -> { voice.stopListening(); if (heard.isNotEmpty()) { voice.onEdit(heard); onTranscript(heard) } }
                                else -> { voice.stopListening(); if (heard.isNotEmpty()) { voice.onSend(heard); onTranscript(heard) } }
                            }
                            dropTarget = null; dragY = 0f; started = false
                        },
                        onDragCancel = { if (started) { voice.controller.cancel(); dropTarget = null } },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(ShiinaIcons.Waveform, contentDescription = "Hold to talk",
                tint = if (voiceState.listening) c.accent else c.ink, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
private fun CardIconButton(
    contentDescription: String,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    Box(
        Modifier.size(36.dp).clip(CircleShape).clickable { onClick() },
        contentAlignment = Alignment.Center,
        content = { icon() },
    )
}

@Composable
private fun CapsuleActionChip(label: String, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Box(
        Modifier.clip(RoundedCornerShape(10.dp)).background(c.fill)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = ShiinaType.Caption, color = c.ink, maxLines = 1)
    }
}
