package com.example.shiina.capsule

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalView
import com.example.shiina.capsule.region.pressOrHold
import com.example.shiina.chat.MarkdownText
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.userBubble
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import com.example.shiina.voice.CapsuleVoiceCallbacks
import com.example.shiina.voice.ReadAloudHolder
import com.example.shiina.voice.VoicePrefs
import com.example.shiina.voice.shouldBargeIn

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
 * — this file creates no controller of its own. In the overlay service
 * (`capsule/CapsuleService.kt`) the host deliberately publishes no voice
 * callbacks, so the card there is text-only by design; an in-activity host
 * must supply [voice] + the RECORD_AUDIO permission result for
 * hold-to-talk to listen.
 *
 * The P175 block appears only while the holder state is NeedsYou: it shows
 * the host-published reason (or an honest "needs you" fallback when the
 * host published no words), an Answer row that sends through the holder,
 * Dismiss, and "Open Shiina" — which fires the holder's onOpenApp callback
 * so the host opens MainActivity. This composable launches nothing itself.
 *
 * Expanded-preview resize (P180) is real only through the host: when
 * [onCardScaleChange]/[onCardPinchZoom] are supplied (CapsuleService
 * supplies both), pinch on the card and the Smaller/Larger/Reset-size
 * row drive the service-owned, persisted window scale. When they are
 * null (any other host) no pinch handler and no size row is composed,
 * so the card never pretends to resize a window it does not own.
 *
 * P177/P178 capture + attach: the Capture-region chip requests the
 * region editor and the Ask-about-this-screen chip attaches the whole
 * screen (hold it for the region form, Shiina parity), both through
 * [CapsuleStateHolder]'s capture seam — null host callback notes
 * "not wired yet" and no bitmap is faked. A staged image shows as a
 * pending chip (Remove drops it); the Send button then sends text +
 * image via the holder's onSendImage seam (null-safe; WIRED in ShiinaApp
 * via `ChatState.attachImageFile` — see CapsuleService KDoc).
 * Confirming a capture never auto-sends. P179 QS tile is implemented
 * (`CapsuleTileService` + manifest entry; see CapsuleService KDoc).
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
fun CapsuleChatCard(
    voice: CapsuleVoiceCallbacks? = null,
    cardScale: Float = 1f,
    onCardScaleChange: ((Float) -> Unit)? = null,
    onCardPinchZoom: ((Float) -> Unit)? = null,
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
    // IMP-084: NeedsYou choice pills from the waiting state's options.
    val needsYouOptions by CapsuleStateHolder.needsYouOptions.collectAsState()
    val lastNote by CapsuleStateHolder.lastNote.collectAsState()
    val pendingImage by CapsuleStateHolder.pendingImage.collectAsState()
    val view = LocalView.current
    val holdEnabled = remember(context) { CapsuleShortcutsPrefs.isHoldToTalkEnabled(context) }
    var draft by remember { mutableStateOf("") }
    var answerDraft by remember { mutableStateOf("") }

    // IMP-177 hands-free (Capsule): the same persisted switch Chat/Voice
    // Call use (VoicePrefs.getHandsFree). On = the capsule's routed
    // session or VAD capture listens continuously and settled text fills
    // the draft for editing (never auto-sends); speech over a playing
    // reply barges in when the barge-in pref is on. Off (or no voice
    // callbacks) leaves hold-to-talk exactly as before.
    var handsFree by remember(context) { mutableStateOf(VoicePrefs.getHandsFree(context)) }
    var handsFreeStatus by remember { mutableStateOf<String?>(null) }
    val handsFreeCaptureState by voice?.handsFreeCapture?.state?.collectAsState()
        ?: remember { mutableStateOf(com.example.shiina.voice.StreamingVadCapture.State()) }
    var handsFreeLastSeq by remember { mutableStateOf(-1) }
    var handsFreeLastFinal by remember { mutableStateOf("") }
    val voiceState by voice?.state?.collectAsState()
        ?: remember { mutableStateOf(com.example.shiina.setup.VoiceUiState()) }
    val readAloud = remember(context) { ReadAloudHolder.controller(context) }
    val speaking by readAloud.speaking.collectAsState()

    fun appendHandsFreeDraft(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        draft = if (draft.isBlank()) clean else draft.trimEnd() + " " + clean
        handsFreeStatus = "Heard: $clean"
    }

    // Barge-in from the system recognizer's own speech-start (the
    // non-pack hands-free path has no VAD capture to watch). The gate
    // reads live playback straight off the controller — never the
    // `speaking` snapshot captured when this effect was last keyed —
    // so a reply that started after composition still barges in.
    DisposableEffect(voice, handsFree) {
        voice?.controller?.onSpeechStart = {
            if (shouldBargeIn(
                    handsFree,
                    VoicePrefs.getBargeIn(context),
                    readAloud.speaking.value,
                    readAloud.isStreaming(),
                )
            ) {
                readAloud.stop()
                handsFreeStatus = "Interrupted — listening to you."
            }
        }
        onDispose { voice?.controller?.onSpeechStart = null }
    }
    // Barge-in from the VAD capture (pack path): speech while TTS plays.
    LaunchedEffect(handsFree, handsFreeCaptureState.inSpeech, speaking) {
        if (!handsFree) return@LaunchedEffect
        if (shouldBargeIn(true, VoicePrefs.getBargeIn(context), speaking, readAloud.isStreaming()) &&
            handsFreeCaptureState.inSpeech
        ) {
            readAloud.stop()
            handsFreeStatus = "Interrupted — listening to you."
        }
    }
    // Pack path: each endpointed utterance transcribes into the draft.
    LaunchedEffect(handsFree, handsFreeCaptureState.utteranceSeq) {
        if (!handsFree) return@LaunchedEffect
        if (handsFreeCaptureState.utteranceSeq < 0 ||
            handsFreeCaptureState.utteranceSeq == handsFreeLastSeq
        ) return@LaunchedEffect
        handsFreeLastSeq = handsFreeCaptureState.utteranceSeq
        val pcm = voice?.handsFreeCapture?.utterancePcm ?: return@LaunchedEffect
        if (pcm.isEmpty()) return@LaunchedEffect
        val text = withContext(Dispatchers.IO) {
            runCatching { voice?.transcribeUtterance?.invoke(pcm) }.getOrNull()
        }?.trim()
        if (!text.isNullOrBlank()) appendHandsFreeDraft(text)
    }
    // System/Vendor path: settled finals land once, then relaunch.
    LaunchedEffect(handsFree, voiceState.listening, voiceState.finalText) {
        if (!handsFree || voice == null) return@LaunchedEffect
        if (voiceState.listening) return@LaunchedEffect
        val text = voiceState.finalText.trim()
        if (text.isNotBlank() && text != handsFreeLastFinal) {
            handsFreeLastFinal = text
            appendHandsFreeDraft(text)
        }
        if (!voice.isDisabled()) voice.startHandsFree()
    }
    // Card lifecycle: hands-free owns the mic only while the card is up.
    DisposableEffect(voice, handsFree) {
        if (handsFree && voice != null) {
            if (voice.isDisabled()) {
                handsFreeStatus = "Voice input is off — pick a speech engine in Speech input to dictate."
            } else {
                voice.startHandsFree()
                handsFreeStatus = if (voice.handsFreeSileroModel != null) {
                    "Hands-free on (Silero) — speak; pause to end a turn."
                } else {
                    "Hands-free on — speak; pause to end a turn."
                }
            }
        }
        onDispose { if (handsFree) voice?.stopHandsFree() }
    }

    // P180 pinch: composed only when the host owns a real window resize
    // (CapsuleService). Single-finger gestures are untouched by the
    // transform detector; the host clamps/persists the resulting scale.
    // rememberUpdatedState + a stable key: the host lambda is recreated
    // on every recomposition (each zoom tick), and keying the detector
    // on it would restart the gesture mid-pinch.
    val currentPinchZoom by rememberUpdatedState(onCardPinchZoom)
    val pinchModifier = if (onCardPinchZoom != null) {
        Modifier.pointerInput(Unit) {
            detectTransformGestures(onGesture = { _, _, zoom, _ ->
                if (zoom != 1f) currentPinchZoom?.invoke(zoom)
            })
        }
    } else Modifier

    Column(
        modifier = modifier.fillMaxWidth().then(pinchModifier)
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
                options = needsYouOptions,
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
        if (voice != null && holdEnabled && !handsFree) {
                CapsuleHoldToTalk(voice = voice, onTranscript = { heard ->
                    if (heard.isNotBlank()) draft = heard
                })
                Spacer(Modifier.width(4.dp))
            }
            if (voice != null && holdEnabled) {
                // IMP-177: hands-free toggle (persists via VoicePrefs, the
                // shared Chat/Voice Call switch). Tap starts listening;
                // the status row below offers Stop.
                Box(
                    Modifier.clip(RoundedCornerShape(10.dp))
                        .background(if (handsFree) c.accentSoft else c.fill)
                        .clickable(role = androidx.compose.ui.semantics.Role.Switch) {
                            val next = !handsFree
                            handsFree = next
                            VoicePrefs.setHandsFree(context, next)
                            if (next) {
                                if (voice.isDisabled()) {
                                    handsFreeStatus = "Voice input is off — pick a speech engine in Speech input to dictate."
                                } else {
                                    voice.startHandsFree()
                                    handsFreeStatus = "Hands-free on — speak; pause to end a turn."
                                }
                            } else {
                                voice.stopHandsFree()
                                handsFreeStatus = null
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (handsFree) "Hands-free on" else "Hands-free",
                        style = ShiinaType.Caption,
                        color = if (handsFree) c.accent else c.ink,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.width(4.dp))
            }
            Box(
                Modifier.size(40.dp).clip(CircleShape)
                    .background(if (draft.isBlank() && pendingImage == null) c.neutralSoft else c.ink)
                    .clickable(enabled = draft.isNotBlank() || pendingImage != null) {
                        // Staged image rides the explicit send tap only;
                        // an unwired image host keeps the image held.
                        if (pendingImage != null) {
                            if (CapsuleStateHolder.fireSendWithImage(draft)) draft = ""
                        } else {
                            CapsuleStateHolder.fireSend(draft)
                            draft = ""
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    ShiinaIcons.UpArrow, contentDescription = "Send",
                    tint = if (draft.isBlank() && pendingImage == null) c.ink3 else c.surface,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        if (voice != null && handsFree) {
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    handsFreeStatus ?: "Hands-free on — speak; pause to end a turn.",
                    style = ShiinaType.Hint, color = c.ink2, maxLines = 2,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "Stop", style = ShiinaType.Caption, color = c.bad,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp))
                        .clickable(role = androidx.compose.ui.semantics.Role.Button) {
                            handsFree = false
                            VoicePrefs.setHandsFree(context, false)
                            voice.stopHandsFree()
                            handsFreeStatus = null
                            CapsuleStateHolder.publishNote("Hands-free dictation stopped.")
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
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

        // P177/P178: staged capture chip + capture requests. Confirming a
        // capture lands here and never sends; Remove drops it unsent.
        val staged = pendingImage
        if (staged != null) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Image attached (${if (staged.region) "region" else "screen"})" +
                        if (staged.width > 0 && staged.height > 0) " · ${staged.width}×${staged.height}" else "",
                    style = ShiinaType.Caption, color = c.ink2, maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                CapsuleActionChip(label = "Remove", onClick = { CapsuleStateHolder.clearPendingImage() })
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CapsuleActionChip(label = "Capture region", onClick = { CapsuleStateHolder.requestRegionCapture() })
            // Tap = whole screen (P178); hold = region form (P177, Shiina ask-screen parity).
            val askScreen by rememberUpdatedState { CapsuleStateHolder.requestAskAboutScreen() }
            val askRegion by rememberUpdatedState { CapsuleStateHolder.requestRegionCapture() }
            Box(
                Modifier.clip(RoundedCornerShape(10.dp)).background(c.fill)
                    .pressOrHold(view, onClick = { askScreen() }, onLongPress = { askRegion() })
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text("Ask about this screen", style = ShiinaType.Caption, color = c.ink, maxLines = 1)
            }
        }

        // P180 size controls: only with a host-owned resize callback.
        // IMP-048: FlowRow wraps the steppers at small scales instead of
        // clipping them off the narrow card; the action set is unchanged.
        if (onCardScaleChange != null) {
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CapsuleActionChip(label = "Smaller", onClick = { onCardScaleChange.invoke(cardScale - 0.15f) })
                Text(
                    "Size ${"%.0f".format(cardScale * 100)}%",
                    style = ShiinaType.Caption, color = c.ink3, maxLines = 1,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
                CapsuleActionChip(label = "Larger", onClick = { onCardScaleChange.invoke(cardScale + 0.15f) })
                CapsuleActionChip(label = "Reset size", onClick = { onCardScaleChange.invoke(1f) })
            }
        }

        Spacer(Modifier.height(10.dp))

        // Actions: one open handoff (the former "Open full chat" +
        // "Open Shiina" chips both resolved to popToChat() in the host;
        // fireOpenFull still prefers onOpenFull when a host wires one),
        // stop, close. All via holder callbacks.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CapsuleActionChip(
                label = "Open Shiina",
                onClick = { CapsuleStateHolder.fireOpenFull() },
            )
            Spacer(Modifier.weight(1f))
            Box(
                Modifier.size(40.dp).clip(CircleShape).clickable { CapsuleStateHolder.fireStop() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(ShiinaIcons.Stop, contentDescription = "Stop", tint = c.ink, modifier = Modifier.size(22.dp))
            }
        }
    }
}

/** P175 block: prompt + answer field + Answer / Dismiss / handoff. Host words only. */
@Composable
private fun CapsuleEdgeContent(
    reason: String?,
    options: List<String> = emptyList(),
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
        // IMP-084: choice pills — tap sends the option as the answer.
        if (options.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEach { opt ->
                    CapsuleActionChip(label = opt, onClick = {
                        CapsuleStateHolder.fireAnswer(opt)
                    })
                }
            }
            Spacer(Modifier.height(8.dp))
        }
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
                .background(if (isUser) c.userBubble else c.fill)
                .padding(horizontal = 10.dp, vertical = 7.dp),
        ) {
            if (isUser) {
                Text(
                    line.text,
                    style = ShiinaType.Body.copy(fontSize = androidx.compose.ui.unit.TextUnit(14f, androidx.compose.ui.unit.TextUnitType.Sp)),
                    color = c.ink,
                )
            } else {
                // IMP-048: assistant lines render Markdown like the main
                // chat (chat/MarkdownText.kt, same app module); user lines
                // stay raw above. Color follows the bubble text color.
                MarkdownText(line.text, color = c.ink)
            }
        }
    }
}

/**
 * Hold-to-talk over the P155 callback contract (P155): long-press starts,
 * plain release SENDS the settled transcript straight via
 * [CapsuleVoiceCallbacks.onSend] (and fills [onTranscript] so the card
 * draft mirrors it), drag UP past the Edit threshold routes to
 * [CapsuleVoiceCallbacks.onEdit] ("Edit" drop target, draft kept for
 * review), drag DOWN cancels and discards. While listening the heard
 * partial/final text + honest error show above the button, mirroring the
 * P154 composer card. The switch gate lives in the caller: when
 * hold-to-talk is off, this is never composed and start is never called
 * (per the P155 contract note).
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
        // Heard text + honest error while listening (P154 parity, P155 card).
        val heard = voiceState.finalText.ifBlank { voiceState.partialText }.trim()
        if (voiceState.listening && heard.isNotEmpty()) {
            Text(heard, style = ShiinaType.Caption, color = c.ink2, maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(bottom = 4.dp))
        }
        if (voiceState.error != null && !voiceState.listening) {
            Text(voiceState.error!!, style = ShiinaType.Hint, color = c.bad, maxLines = 2,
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
                        onDragStart = { dragY = 0f; started = true; if (!voice.isDisabled()) voice.startListening() },
                        onDrag = { change, amount -> change.consume(); dragY += amount.y
                            dropTarget = when {
                                dragY <= -editThresholdPx -> "Edit \u2014 release to keep as draft"
                                dragY >= editThresholdPx -> "Release to cancel"
                                else -> "Listening\u2026 drag up for Edit, down to cancel"
                            } },
                        onDragEnd = {
                            // stop() keeps finalText but the recognizer may
                            // not have settled it yet on release: prefer the
                            // live partial already shown, never invented text.
                            val settled = voice.state.value.finalText.ifBlank { voice.state.value.partialText }.trim()
                            when {
                                dragY >= editThresholdPx -> { voice.cancelListening() }
                                dragY <= -editThresholdPx -> { voice.stopListening(); if (settled.isNotEmpty()) { voice.onEdit(settled); onTranscript(settled) } }
                                else -> { voice.stopListening(); if (settled.isNotEmpty()) { voice.onSend(settled); onTranscript(settled) } }
                            }
                            dropTarget = null; dragY = 0f; started = false
                        },
                        onDragCancel = { if (started) { voice.cancelListening(); dropTarget = null } },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            val capsuleMicOff = voice.isDisabled()
            Icon(ShiinaIcons.Waveform, contentDescription = if (capsuleMicOff) "Voice input is off" else "Hold to talk",
                tint = if (capsuleMicOff) c.ink3 else if (voiceState.listening) c.accent else c.ink, modifier = Modifier.size(22.dp))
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
