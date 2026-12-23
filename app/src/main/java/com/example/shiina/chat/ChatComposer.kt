package com.example.shiina.chat

import android.Manifest
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.shiina.core.ChatLogic
import com.example.shiina.core.chat.AttachmentNames
import com.example.shiina.settings.SkillsRegistry
import com.example.shiina.setup.VoiceInputController
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.tasks.BlanksEngine
import com.example.shiina.tasks.SavedTask
import com.example.shiina.tasks.SavedTaskStore
import com.example.shiina.tasks.TaskFillDialog
import com.example.shiina.files.TreeBrowser
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun DockedComposer(
    state: ChatState,
    note: String?,
    onDismissNote: () -> Unit,
    onShowPlus: () -> Unit,
    onShowModel: () -> Unit,
    /** P58: open this chat's thinking-level dialog. */
    onShowThinking: () -> Unit = {},
    /** P59: conversation the per-chat model override is persisted under. */
    conversationId: String = ChatModelChoice.SINGLE_CONVERSATION,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    // Real speech recognizer (P151/A20): one controller for this composer's
    // lifetime, destroyed when the composer leaves the tree.
    val voice = remember(context) { VoiceInputController(context) }
    val voiceState by voice.state.collectAsState()
    DisposableEffect(voice) { onDispose { voice.destroy() } }
    // hold-to-talk elapsed
    LaunchedEffect(state.holding) {
        if (state.holding) {
            state.holdSeconds = 0
            while (true) { delay(1000); state.holdSeconds++ }
        }
    }
    // RECORD_AUDIO (P151/A20): ask in-app; a denial surfaces as the honest
    // denied state in the listening card instead of silence.
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) {
            state.holding = false
            voice.cancel()
        } else {
            state.holding = true
            voice.start()
        }
    }
    Column(
        // Keep the bar above the keyboard (ime) and above the nav bar, whichever is taller.
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
            .padding(top = 10.dp, bottom = 6.dp),
    ) {
        // IMP-167: prompt templates quick-insert — saved tasks as one-tap
        // drafts ({{blank}} placeholders stay for the blanks dialog).
        val templates = remember(context) {
            runCatching { com.example.shiina.tasks.SavedTaskStore.load(context) }.getOrDefault(emptyList())
        }
        if (templates.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    .padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                templates.filter { it.enabled }.take(8).forEach { task ->
                    Surface(
                        color = c.fill, shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.clickable { state.draft = task.instructions },
                    ) {
                        Text(
                            task.title.ifBlank { task.instructions.take(24) },
                            style = ShiinaType.Caption, color = c.ink,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        // No in-composer working pill: ChatScreen already shows the running
        // task's real DeskPill (title/phase/elapsed/stop/process) above the
        // composer; a second hardcoded one here duplicated it.
        if (state.attachments.isNotEmpty()) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                state.attachments.forEach { att -> AttachmentChip(state, att) }
            }
        }
        if (note != null) {
            ComposerNote(note, onDismissNote)
        }
        // IMP-097: queued steers held for the next task — visible, with a
        // 48dp cancel per steer (previously invisible until interpreted).
        if (state.queuedSteers.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                state.queuedSteers.forEach { steer ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.fill)
                            .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Queued steer · ${steer.text}", style = ShiinaType.Hint, color = c.ink2,
                            maxLines = 2, modifier = Modifier.weight(1f),
                        )
                        Box(
                            modifier = Modifier.size(48.dp).clip(CircleShape)
                                .clickable(role = androidx.compose.ui.semantics.Role.Button) { state.cancelSteer(steer.id) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "Cancel queued steer", tint = c.ink2, modifier = Modifier.size(16.dp))
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
        AnimatedVisibility(state.holding) {
            ListeningCard(state, voiceState)
        }
        ComposerBar(state, onShowPlus, onShowModel, voice, { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }, onShowThinking, conversationId)
    }
}

/**
 * One picked attachment: its real display name, the size and type the content
 * resolver reported, and — for images — a real thumbnail of the file the user
 * picked. Nothing is shown that the pick did not report.
 */
@Composable
private fun AttachmentChip(state: ChatState, att: Attachment) {
    val c = LocalShiinaColors.current
    val picked = AttachmentMeta.of(att)
    Surface(color = c.fill, shape = RoundedCornerShape(12.dp)) {
        Row(modifier = Modifier.padding(8.dp).height(42.dp), verticalAlignment = Alignment.CenterVertically) {
            if (picked != null && AttachmentNames.isImage(picked.mime)) {
                AttachmentThumb(picked.uri, 34.dp)
                Spacer(Modifier.width(8.dp))
            }
            Column {
                Text(picked?.name ?: att.name, style = ShiinaType.Caption, color = c.ink, maxLines = 1)
                if (picked != null) {
                    val detail = AttachmentNames.detailLabel(picked.sizeBytes, picked.mime)
                    if (detail.isNotEmpty()) {
                        Text(detail, style = ShiinaType.Micro, color = c.ink3, maxLines = 1)
                    }
                }
            }
            Spacer(Modifier.width(6.dp))
            Icon(
                Icons.Filled.Close, contentDescription = "Remove", tint = c.ink3,
                modifier = Modifier.size(16.dp).clickable { AttachmentPicker.forget(att); state.removeAttachment(att) },
            )
        }
    }
}

/** A real thumbnail of a picked image, decoded off the main thread; an icon stands in when it cannot be decoded. */
@Composable
private fun AttachmentThumb(uri: Uri, size: Dp) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val maxPx = with(androidx.compose.ui.platform.LocalDensity.current) { (size * 2).roundToPx() }
    val cacheKey = "uri:$uri:$maxPx"
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
        initialValue = AttachmentThumbCache.get(cacheKey), uri, maxPx,
    ) {
        value = AttachmentThumbCache.get(cacheKey) ?: withContext(Dispatchers.IO) {
            decodeThumbnail(context, uri, maxPx)?.also { AttachmentThumbCache.put(cacheKey, it) }
        }
    }
    Box(
        modifier = Modifier.size(size).clip(RoundedCornerShape(8.dp)).background(c.surface),
        contentAlignment = Alignment.Center,
    ) {
        val image = bitmap
        if (image != null) {
            Image(
                bitmap = image, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        } else {
            Icon(ShiinaIcons.Doc, contentDescription = null, tint = c.ink3, modifier = Modifier.size(16.dp))
        }
    }
}

/** Downsampled decode of one picked image; null when the file cannot be decoded. */
private fun decodeThumbnail(context: Context, uri: Uri, maxPx: Int): androidx.compose.ui.graphics.ImageBitmap? =
    runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxPx && bounds.outHeight / (sample * 2) >= maxPx) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?.asImageBitmap()
    }.getOrNull()

/** What the composer has to say about the last pick: a cancel, a denial or a file it could not read. */
@Composable
private fun ComposerNote(note: String, onDismiss: () -> Unit) {
    val c = LocalShiinaColors.current
    Surface(color = c.warnSoft, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(note, style = ShiinaType.Hint, color = c.ink, modifier = Modifier.weight(1f))
            Box(
                modifier = Modifier.size(48.dp).clip(CircleShape).clickable(role = androidx.compose.ui.semantics.Role.Button) { onDismiss() },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.Close, contentDescription = "Dismiss", tint = c.ink2, modifier = Modifier.size(14.dp)) }
        }
    }
}

/**
 * P154 listening overlay, above the composer while holding.
 *
 * Hold-to-talk gestures (P151/A20, documented here):
 * - press-and-hold the mic: listening starts; the heard partial text and the
 *   real recognizer RMS waveform show live;
 * - plain release: the heard words go into the draft box to edit;
 * - drag UP >= 80dp before release: send & submit (words go straight out);
 * - drag DOWN to cancel: the heard words are dropped.
 * The badge names the recognizer honestly from the device check in
 * [VoiceInputController]: "On-device" only when this phone really reported
 * on-device recognition; errors are shown verbatim, never fake text.
 */
@Composable
private fun ListeningCard(state: ChatState, voice: com.example.shiina.setup.VoiceUiState) {
    val c = LocalShiinaColors.current
    val heard = when {
        voice.finalText.isNotBlank() -> voice.finalText
        voice.partialText.isNotBlank() -> voice.partialText
        else -> ""
    }
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Surface(color = c.ink, shape = RoundedCornerShape(12.dp), modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text("Slide up to send · slide down to cancel", style = ShiinaType.Hint, color = c.surface, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
        }
        Spacer(Modifier.height(8.dp))
        Surface(color = c.glass, shape = RoundedCornerShape(20.dp), shadowElevation = 8.dp, border = androidx.compose.foundation.BorderStroke(0.5.dp, c.glassEdge)) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PulsingDot(c.accent, 10.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(if (voice.listening) "Listening…" else "Listening", style = ShiinaType.Title, color = c.ink)
                    Spacer(Modifier.width(8.dp))
                    Surface(color = c.fill, shape = RoundedCornerShape(8.dp)) {
                        // Honest label from the real device check (API 33+):
                        // "On-device" only when the phone reported it.
                        val badge = when {
                            voice.onDevice -> "On-device"
                            voice.onDeviceAvailable == false -> "Online recognizer"
                            else -> "Speech recognizer"
                        }
                        Text(badge, style = ShiinaType.Hint, color = c.ink2, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                    }
                    Spacer(Modifier.weight(1f))
                    Text(ChatLogic.formatClock(state.holdSeconds), style = ShiinaType.Hint, color = c.ink3)
                }
                Spacer(Modifier.height(10.dp))
                WaveformBars(voice.amplitude)
                Spacer(Modifier.height(10.dp))
                Text(
                    if (heard.isNotBlank()) heard else "Go ahead, I'm listening…",
                    style = ShiinaType.Title.copy(fontSize = androidx.compose.ui.unit.TextUnit(17f, androidx.compose.ui.unit.TextUnitType.Sp)),
                    color = c.ink,
                )
                Spacer(Modifier.height(6.dp))
                Text("Let go · the words go into the box", style = ShiinaType.Hint, color = c.ink3)
                if (voice.error != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(voice.error, style = ShiinaType.Hint, color = c.bad)
                }
            }
        }
    }
}

/** Real-amplitude bars (P151/A20): heights come from the recognizer's RMS. */
@Composable
private fun WaveformBars(amplitude: Float) {
    val c = LocalShiinaColors.current
    // The literal 14-bar fake list is gone: every bar is driven by the live
    // RMS level; silence collapses to the floor instead of a canned shape.
    val level = amplitude.coerceIn(0f, 1f)
    val heights = IntArray(14) { i ->
        val centre = 1f - kotlin.math.abs(i - 6.5f) / 7f
        (4f + 28f * level * (0.55f + 0.45f * centre)).toInt()
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(32.dp)) {
        heights.forEach { h ->
            Box(Modifier.width(3.dp).height(h.dp).clip(RoundedCornerShape(2.dp)).background(c.accent))
        }
    }
}

@Composable
private fun ComposerBar(
    state: ChatState,
    onShowPlus: () -> Unit,
    onShowModel: () -> Unit,
    voice: VoiceInputController,
    onRequestMic: () -> Unit,
    /** P58: thinking-level entry, shown only when the model offers levels. */
    onShowThinking: () -> Unit = {},
    /** P59: conversation the per-chat model override is persisted under. */
    conversationId: String = ChatModelChoice.SINGLE_CONVERSATION,
) {
    val c = LocalShiinaColors.current
    val twoLines = state.focused || state.draft.isNotEmpty() || state.working || state.chatModel != null
    val placeholder = ChatLogic.placeholder(state.hasHistory, state.working, state.needsAnswer, hasVoice = true)
    Surface(
        color = c.surface, shape = RoundedCornerShape(24.dp), shadowElevation = 10.dp,
        border = androidx.compose.foundation.BorderStroke(0.5.dp, c.glassEdge),
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
    ) {
        Column(Modifier.padding(6.dp)) {
            // The text field must keep the same slot in the composition in both layouts.
            // Focusing flips `twoLines`, and moving the field from one branch to the other
            // would recreate it mid-focus, so the keyboard would close as it opened.
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                InlineSlot(visible = !twoLines) { PlusButton(onShowPlus) }
                ComposerField(state, placeholder, Modifier.weight(1f))
                InlineSlot(visible = !twoLines) { MicButton(state, voice, onRequestMic) }
                InlineSlot(visible = !twoLines) { SendOrStop(state) }
            }
            if (twoLines) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 2.dp)) {
                    PlusButton(onShowPlus)
                    if (state.chatModel != null) {
                        ModelChip(state, conversationId)
                    }
                    ThinkingChip(state, onShowThinking)
                    Spacer(Modifier.weight(1f))
                    MicButton(state, voice, onRequestMic)
                    SendOrStop(state)
                }
            }
        }
    }
}

@Composable
private fun ComposerField(state: ChatState, placeholder: String, modifier: Modifier = Modifier.fillMaxWidth()) {
    val c = LocalShiinaColors.current
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(state.focused) { if (state.focused) keyboard?.show() }
    Box(modifier) {
    BasicTextField(
        value = state.draft,
        onValueChange = { state.draft = it },
        modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 8.dp)
            .testTag("chat/composer")
            .semantics(mergeDescendants = true) { }
            .focusRequester(focusRequester)
            .onFocusChanged { state.focused = it.isFocused }
            // IMP-061: hardware-keyboard shortcuts — Ctrl+Enter sends,
            // Esc drops focus (and the IME with it).
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                when {
                    event.key == Key.Escape -> {
                        keyboard?.hide()
                        false
                    }
                    event.isCtrlPressed && event.key == Key.Enter -> {
                        if (state.draft.isNotBlank()) state.send()
                        true
                    }
                    else -> false
                }
            },
        textStyle = ShiinaType.Body.copy(color = c.ink, fontSize = androidx.compose.ui.unit.TextUnit(15.5f, androidx.compose.ui.unit.TextUnitType.Sp)),
        cursorBrush = SolidColor(c.accent),
        maxLines = 5,
        decorationBox = { inner ->
            Box {
                if (state.draft.isEmpty()) {
                    Text(placeholder, style = ShiinaType.Body, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                inner()
            }
        },
    )
    // While unfocused this overlay owns the tap and requests focus only;
    // the IME is shown once by the LaunchedEffect above on focus gain
    // (requesting both together can toggle-cancel the IME on some devices).
    if (!state.focused) {
        Box(
            Modifier.matchParentSize()
                .pointerInput(state) {
                    detectTapGestures(onPress = { _ ->
                        focusRequester.requestFocus()
                    })
                },
        )
    }
    }
}

/**
 * Holds a stable composition slot for a composer button: when [visible] is false the slot
 * still exists at zero size, so the sibling text field is never recreated (which would drop
 * focus and close the keyboard).
 */
@Composable
private fun InlineSlot(visible: Boolean, content: @Composable () -> Unit) {
    if (visible) content() else Spacer(Modifier.size(0.dp))
}

@Composable
private fun PlusButton(onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Box(
        modifier = Modifier.size(40.dp).clip(CircleShape).clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) { Icon(ShiinaIcons.Plus, contentDescription = "Add attachment", tint = c.ink, modifier = Modifier.size(20.dp)) }
}

/**
 * Hold-to-talk (P151/A20, P154). Press-and-hold starts the real recognizer;
 * partial text shows live in the listening card.
 *
 * Gestures while holding:
 * - release (no drag): heard words go into the draft box to edit;
 * - drag up >= 80dp before release: send & submit (draft set, then send());
 * - drag down: cancel — the heard words are dropped.
 * RECORD_AUDIO is asked through [onRequestMic] first; a denial just cancels
 * the hold (the controller surfaces the honest denied state).
 */
@Composable
private fun MicButton(state: ChatState, voice: VoiceInputController, onRequestMic: () -> Unit) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val currentState by rememberUpdatedState(state)
    val currentVoice by rememberUpdatedState(voice)
    val currentRequest by rememberUpdatedState(onRequestMic)
    // STT selection routing: the persisted speech-input choice decides the
    // session. System keeps the live partial card; pack/vendor deliver the
    // settled final text on release (no partials in the card — honest).
    var routedFinal by remember { mutableStateOf("") }
    var routedSession: com.example.shiina.voice.VoiceSource.Session? by remember { mutableStateOf(null) }
    Box(
        modifier = Modifier.size(40.dp).clip(CircleShape)
            .pointerInput(Unit) {
                val sendThresholdPx = 80.dp.toPx()
                var dragY = 0f
                var started = false
                detectDragGesturesAfterLongPress(
                    onDragStart = {
                        dragY = 0f
                        if (currentVoice.needsPermission()) {
                            currentRequest()
                        } else {
                            currentState.holding = true
                            routedFinal = ""
                            val session = com.example.shiina.voice.VoiceSource.session(
                                context, currentVoice,
                                onFinal = { routedFinal = it },
                            )
                            routedSession = session
                            session.start()
                            started = true
                        }
                    },
                    onDragEnd = {
                        val s = currentState
                        val v = currentVoice
                        if (started) {
                            val session = routedSession
                            val heard = (routedFinal.ifBlank { v.state.value.finalText.ifBlank { v.state.value.partialText } }).trim()
                            when {
dragY <= -sendThresholdPx && heard.isNotBlank() -> {
                                    session?.stop()
                                    s.draft = heard
                                    s.holding = false
                                    s.send()
                                }
                                dragY > 0f -> {
                                    session?.cancel()
                                    s.holding = false
                                }
                                else -> {
                                    if (heard.isNotBlank()) s.draft = heard
                                    session?.stop()
                                    s.holding = false
                                }
                            }
                            routedSession = null
                        }
                        started = false
                    },
                    onDragCancel = {
                        if (started) {
                            routedSession?.cancel()
                            routedSession = null
                            currentState.holding = false
                        }
                        started = false
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        dragY += dragAmount.y
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) { Icon(ShiinaIcons.Waveform, contentDescription = "Hold to talk", tint = c.ink, modifier = Modifier.size(22.dp)) }
}

@Composable
private fun SendOrStop(state: ChatState) {
    val c = LocalShiinaColors.current
    val busyStop = state.working && !state.canSend
    if (busyStop) {
        Box(
            modifier = Modifier.size(48.dp).clip(CircleShape)
                .testTag("chat/stop")
                .semantics(mergeDescendants = true) { role = Role.Button }
                .clickable(role = Role.Button) { state.stop() },
            contentAlignment = Alignment.Center,
        ) { Icon(ShiinaIcons.Stop, contentDescription = "Stop", tint = c.ink, modifier = Modifier.size(26.dp)) }
    } else {
        val enabled = state.canSend
        Box(
            modifier = Modifier.size(48.dp).clip(CircleShape)
                .testTag("chat/send")
                .semantics(mergeDescendants = true) { role = Role.Button }
                .background(if (enabled) c.ink else c.neutralSoft)
                .clickable(enabled = enabled, role = Role.Button) { state.send() },
            contentAlignment = Alignment.Center,
        ) {
            // c.bg is Transparent under a custom background, so the arrow would
            // vanish on the ink circle; opaque c.surface contrasts in both modes.
            Icon(
                ShiinaIcons.UpArrow, contentDescription = "Send",
                tint = if (enabled) c.surface.copy(alpha = 1f) else c.ink2, modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun ModelChip(state: ChatState, conversationId: String = ChatModelChoice.SINGLE_CONVERSATION) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    Surface(color = c.neutralSoft, shape = RoundedCornerShape(14.dp), modifier = Modifier.padding(start = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 8.dp, end = 2.dp).height(28.dp)) {
            Text("✦", style = ShiinaType.Hint, color = c.ink2)
            Spacer(Modifier.width(4.dp))
            Text(state.chatModel ?: "", style = ShiinaType.Hint, color = c.ink2, maxLines = 1, modifier = Modifier.widthIn(max = 120.dp))
            Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = androidx.compose.ui.semantics.Role.Button) { state.chatModel = null; ChatModelChoice.save(context, conversationId, null) }, contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Close, contentDescription = "Reset model", tint = c.ink2, modifier = Modifier.size(14.dp))
            }
        }
    }
}

/** P58 chip: this chat's thinking choice; tap opens [ThinkingLevelDialog]. */
@Composable
private fun ThinkingChip(state: ChatState, onShowThinking: () -> Unit) {
    val c = LocalShiinaColors.current
    val chosen = state.thinkingEffort ?: return
    Surface(color = c.neutralSoft, shape = RoundedCornerShape(14.dp), modifier = Modifier.padding(start = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 8.dp, end = 2.dp).height(28.dp)) {
            Text("✦", style = ShiinaType.Hint, color = c.ink2)
            Spacer(Modifier.width(4.dp))
            Text(
                thinkingEffortLabel(chosen), style = ShiinaType.Hint, color = c.ink2, maxLines = 1,
                modifier = Modifier.clickable { onShowThinking() },
            )
            Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = androidx.compose.ui.semantics.Role.Button) { state.thinkingEffort = null }, contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Close, contentDescription = "Reset thinking effort", tint = c.ink2, modifier = Modifier.size(14.dp))
            }
        }
    }
}

/**
 * The  +  sheet. Every entry does something real:
 *
 * - Camera / Photos / Files hand a real URI back into the chat
 *   (the launchers themselves live in [ChatScreen], which stays composed while
 *   the system picker is up, so a pick is never lost to this sheet closing);
 * - "Grant folder" opens the system folder picker for a whole folder tree
 *   (the launcher also lives in [ChatScreen]); Shiina can then read files
 *   inside that folder, and the row shows how many folders are granted;
 * - Clipboard pastes the clipboard's own text into the message field;
 * - "Change model" opens the model sheet for this chat;
 * - "Skills" shows the real count in the local skills registry and opens the
 *   real skills page.
 *
 * Rows Shiina cannot back with real state are gone rather than pointing at a
 * placeholder.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlusSheet(
    state: ChatState,
    onDismiss: () -> Unit,
    onChangeModel: () -> Unit,
    onOpenSkills: () -> Unit,
    onCamera: () -> Unit,
    onPhotos: () -> Unit,
    /** Toggle one in-app recent photo (attach when absent, remove when present); sheet stays open. */
    onToggleRecent: (PickedFile) -> Unit = {},
    onFiles: () -> Unit,
    /** P119: grant a whole folder tree via the system picker (launcher in ChatScreen). */
    onGrantFolder: () -> Unit = {},
    onClipboard: () -> Unit,
    /** Fill [text] into the composer for editing (P92 baseline); ChatScreen
     *  wraps this with the replace-draft confirm and the blanks dialog. */
    onFillDraft: (String) -> Unit = {},
    /** P58: open this chat's thinking-level dialog. */
    onShowThinking: () -> Unit = {},
    /** P58: this model's effort levels (declared, else manual); empty hides the row. */
    thinkingLevels: List<String> = emptyList(),
    /** Per-session manual context window for this chat (tokens); null = Auto. */
    contextWindowOverride: Int? = null,
    /** The resolved model's own declared window (0 = unknown), shown on the Auto row. */
    modelContextTokens: Int = 0,
    /** Open this chat's context-window dialog. */
    onShowContextWindow: () -> Unit = {},
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    // P92: the + panel's saved-tasks sub-page. Remembered so returning from a
    // fill keeps the list; rows come from the real store, enabled only.
    val savedTasks = remember(context) { SavedTaskStore.load(context).filter { it.enabled } }
    var showSavedTasks by remember { mutableStateOf(false) }
    var showPhotos by remember { mutableStateOf(false) }
    var fillTask by remember { mutableStateOf<SavedTask?>(null) }
    // Recent photos shown in-app (no system picker): permission asked once on
    // first sheet open, then only via "Allow photo access" / "Change".
    var photoAccess by remember { mutableStateOf(RecentPhotos.access(context)) }
    var photoRefresh by remember { mutableStateOf(0) }
    val recentPhotos by produceState<List<PickedFile>?>(null, photoAccess, photoRefresh) {
        value = if (photoAccess == PhotoAccess.None) emptyList() else RecentPhotos.query(context)
    }
    val photoPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        RecentPhotos.markAsked(context)
        photoAccess = RecentPhotos.access(context)
        photoRefresh++
    }
    LaunchedEffect(Unit) {
        if (photoAccess == PhotoAccess.None && !RecentPhotos.asked(context)) {
            RecentPhotos.markAsked(context)
            photoPermissions.launch(RecentPhotos.permissions())
        }
    }
    val grantPhotos: () -> Unit = {
        RecentPhotos.markAsked(context)
        photoPermissions.launch(RecentPhotos.permissions())
    }
    // 1-based badge numbers for photos already attached to this message.
    val selectedOrders: Map<Uri, Int> = buildMap {
        state.attachments.forEachIndexed { index, att ->
            AttachmentMeta.of(att)?.uri?.let { put(it, index + 1) }
        }
    }
    // The same local registry the Settings › Skills page lists.
    val skillCount = remember(context) { runCatching { SkillsRegistry.count(context) }.getOrDefault(0) }
    val skillLabel = when (skillCount) {
        0 -> "No skills"
        1 -> "1 skill"
        else -> "$skillCount skills"
    }
    // Real persisted tree grants Android holds for Shiina right now (reader
    // count only; the picker that adds/removes them lives in ChatScreen and
    // in Settings › Device directories).
    val grantedFolderCount = remember(context) { TreeBrowser.grantedTrees(context).size }
    val grantedFolderLabel = when (grantedFolderCount) {
        0 -> "None yet"
        1 -> "1 folder"
        else -> "$grantedFolderCount folders"
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = c.surface) {
        if (showPhotos) {
            PlusPhotosPage(
                access = photoAccess,
                recent = recentPhotos,
                selectedOrders = selectedOrders,
                onToggle = onToggleRecent,
                onGrant = grantPhotos,
                onAllPhotos = { onDismiss(); onPhotos() },
                onBack = { showPhotos = false },
            )
        } else if (showSavedTasks) {
            SavedTasksPlusPage(
                tasks = savedTasks,
                onBack = { showSavedTasks = false },
                onPick = { task ->
                    if (BlanksEngine.hasBlanks(task.instructions)) fillTask = task
                    else { onDismiss(); onFillDraft(task.instructions) }
                },
            )
        } else {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                QuickAction(ShiinaIcons.Camera, "Camera") { onDismiss(); onCamera() }
                QuickAction(ShiinaIcons.Image, "Photos") { showPhotos = true }
                QuickAction(ShiinaIcons.Folder, "Files") { onDismiss(); onFiles() }
                QuickAction(ShiinaIcons.Paste, "Clipboard") { onDismiss(); onClipboard() }
            }
            val recentList = recentPhotos.orEmpty()
            if (photoAccess != PhotoAccess.None && recentList.isNotEmpty()) {
                PlusRecentRow(
                    recent = recentList,
                    selectedOrders = selectedOrders,
                    onToggle = onToggleRecent,
                    onMore = { showPhotos = true },
                )
            }
            Spacer(Modifier.height(8.dp))
            Surface(color = c.surface, shape = RoundedCornerShape(16.dp), border = androidx.compose.foundation.BorderStroke(0.5.dp, c.edge)) {
                Column {
                    PlusRowImage(ShiinaIcons.Sparkles, "Change model", state.chatModel ?: "Default") { onDismiss(); onChangeModel() }
                    PlusRowImage(
                        ShiinaIcons.Maximize, "Context window",
                        contextWindowLabel(contextWindowOverride, modelContextTokens),
                    ) { onDismiss(); onShowContextWindow() }
                    if (thinkingLevels.isNotEmpty()) {
                        PlusRowImage(
                            ShiinaIcons.Sliders, "Thinking effort",
                            thinkingEffortLabel(state.thinkingEffort ?: ThinkingChoice.globalEffort(context)),
                        ) { onDismiss(); onShowThinking() }
                    }
                    PlusRowImage(ShiinaIcons.Cube, "Skills", skillLabel) { onDismiss(); onOpenSkills() }
                    PlusRowImage(ShiinaIcons.FolderPlus, "Grant folder", grantedFolderLabel) { onDismiss(); onGrantFolder() }
                    PlusRowImage(ShiinaIcons.Star, "Saved tasks", if (savedTasks.isEmpty()) "None yet" else "${savedTasks.size}") { showSavedTasks = true }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
        }
    }
    fillTask?.let { task ->
        TaskFillDialog(
            title = task.title.ifBlank { "Saved task" },
            template = task.instructions,
            onDismiss = { fillTask = null },
            onFill = { text -> fillTask = null; onDismiss(); onFillDraft(text) },
        )
    }
}

/**
 * Recent photos directly in the + sheet: newest four thumbnails plus a
 * "More" tile into the full in-app grid. Tap toggles selection (sheet stays
 * open); [selectedOrders] gives each attached photo its 1-based badge.
 */
@Composable
private fun PlusRecentRow(
    recent: List<PickedFile>,
    selectedOrders: Map<Uri, Int>,
    onToggle: (PickedFile) -> Unit,
    onMore: () -> Unit,
) {
    val c = LocalShiinaColors.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        recent.take(4).forEach { picked ->
            Box(Modifier.weight(1f)) {
                RecentCell(picked, selectedOrders[picked.uri], onToggle)
            }
        }
        Box(
            Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(10.dp)).background(c.fill)
                .clickable { onMore() },
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Icon(ShiinaIcons.Image, contentDescription = null, tint = c.ink2, modifier = Modifier.size(22.dp))
                Text("More", style = ShiinaType.Caption, color = c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** One recent photo: square thumbnail; selected gets accent wash, 2.5dp frame and numbered badge, otherwise an empty ring. */
@Composable
private fun RecentCell(photo: PickedFile, order: Int?, onToggle: (PickedFile) -> Unit) {
    val c = LocalShiinaColors.current
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier.fillMaxWidth().aspectRatio(1f).clip(shape).background(c.fill)
            .clickable { onToggle(photo) },
    ) {
        RecentThumb(photo.uri, Modifier.matchParentSize())
        if (order != null) {
            Box(Modifier.matchParentSize().background(c.accent.copy(alpha = 0.12f)).border(2.5.dp, c.accent, shape))
        }
        Box(
            Modifier.align(Alignment.TopEnd).padding(5.dp).size(22.dp)
                .background(if (order != null) c.accent else Color.Black.copy(alpha = 0.18f), CircleShape)
                .border(1.5.dp, if (order != null) c.accent else Color.White, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (order != null) Text("$order", style = ShiinaType.Micro, color = c.onAccent)
        }
    }
}

/** Real thumbnail of a gallery image via MediaStore loadThumbnail (honours EXIF orientation), falling back to the chip decoder. */
@Composable
private fun RecentThumb(uri: Uri, modifier: Modifier = Modifier) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val px = 256
    val cacheKey = "recent:$uri:$px"
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
        initialValue = AttachmentThumbCache.get(cacheKey), uri,
    ) {
        value = AttachmentThumbCache.get(cacheKey) ?: withContext(Dispatchers.IO) {
            (runCatching {
                if (Build.VERSION.SDK_INT >= 28) {
                    context.contentResolver.loadThumbnail(uri, Size(px, px), null).asImageBitmap()
                } else {
                    decodeThumbnail(context, uri, px)
                }
            }.getOrNull() ?: decodeThumbnail(context, uri, px))?.also { AttachmentThumbCache.put(cacheKey, it) }
        }
    }
    Box(modifier.background(c.fill), contentAlignment = Alignment.Center) {
        val image = bitmap
        if (image != null) {
            Image(bitmap = image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        } else {
            Icon(ShiinaIcons.Image, contentDescription = null, tint = c.ink3, modifier = Modifier.size(20.dp))
        }
    }
}

/** In-app recent-photos page: 4-column grid of MediaStore images; "All photos" falls back to the system picker. */
@Composable
private fun PlusPhotosPage(
    access: PhotoAccess,
    recent: List<PickedFile>?,
    selectedOrders: Map<Uri, Int>,
    onToggle: (PickedFile) -> Unit,
    onGrant: () -> Unit,
    onAllPhotos: () -> Unit,
    onBack: () -> Unit,
) {
    val c = LocalShiinaColors.current
    Column(Modifier.fillMaxWidth().height(520.dp).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Text("‹", style = ShiinaType.Title, color = c.ink, modifier = Modifier.clickable { onBack() }.padding(end = 8.dp))
            Text(
                if (access == PhotoAccess.Partial) "Photos you let Shiina access" else "Recent photos",
                style = ShiinaType.Label, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (access == PhotoAccess.Partial) {
                Text("Change", style = ShiinaType.Hint, color = c.accent, modifier = Modifier.clickable { onGrant() }.padding(horizontal = 6.dp, vertical = 4.dp))
            }
            Text("All photos", style = ShiinaType.Hint, color = c.accent, modifier = Modifier.clickable { onAllPhotos() }.padding(horizontal = 6.dp, vertical = 4.dp))
        }
        when {
            access == PhotoAccess.None -> Column(
                Modifier.fillMaxSize().padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
            ) {
                Text(
                    "To pick photos here, allow Shiina to access your photos",
                    style = ShiinaType.Caption, color = c.ink2, textAlign = TextAlign.Center,
                )
                Box(
                    Modifier.clip(RoundedCornerShape(percent = 50)).background(c.accent).clickable { onGrant() }
                        .padding(horizontal = 18.dp, vertical = 9.dp),
                ) {
                    Text("Allow photo access", style = ShiinaType.Caption, color = c.onAccent)
                }
                Text(
                    "You can also tap \u201CAll photos\u201D above to use the system photo picker",
                    style = ShiinaType.Hint, color = c.ink3, textAlign = TextAlign.Center,
                )
            }
            recent == null -> Box(Modifier.fillMaxSize())
            recent.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No photos yet", style = ShiinaType.Caption, color = c.ink3)
            }
            else -> LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                contentPadding = PaddingValues(top = 2.dp, bottom = 12.dp),
            ) {
                items(recent, key = { it.uri }) { picked ->
                    RecentCell(picked, selectedOrders[picked.uri], onToggle)
                }
            }
        }
    }
}

/** P92 sub-page: enabled saved tasks only; picking fills the composer for editing (never sends). */
@Composable
private fun SavedTasksPlusPage(
    tasks: List<SavedTask>,
    onBack: () -> Unit,
    onPick: (SavedTask) -> Unit,
) {
    val c = LocalShiinaColors.current
    Column(
        Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Text("‹", style = ShiinaType.Title, color = c.ink, modifier = Modifier.clickable { onBack() }.padding(end = 8.dp))
            Text("Saved tasks", style = ShiinaType.Title, color = c.ink, modifier = Modifier.weight(1f))
        }
        if (tasks.isEmpty()) {
            Text("No saved tasks yet.", style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp))
        } else {
            Surface(color = c.surface, shape = RoundedCornerShape(16.dp), border = androidx.compose.foundation.BorderStroke(0.5.dp, c.edge)) {
                Column {
                    tasks.forEachIndexed { index, task ->
                        Column(
                            Modifier.fillMaxWidth().clickable { onPick(task) }.padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            Text(task.title.ifBlank { "Untitled task" }, style = ShiinaType.Body.copy(color = c.ink))
                            Text(
                                BlanksEngine.plain(task.instructions).replace(Regex("\\s+"), " ").trim().take(80),
                                style = ShiinaType.Caption, color = c.ink3, maxLines = 2,
                            )
                        }
                        if (index < tasks.lastIndex) {
                            Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(0.5.dp).background(c.hair))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun QuickAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { onClick() }.padding(8.dp)) {
        Icon(icon, contentDescription = label, tint = c.ink, modifier = Modifier.size(26.dp))
        Spacer(Modifier.height(4.dp))
        Text(label, style = ShiinaType.Caption, color = c.ink2)
    }
}

@Composable
private fun PlusRowImage(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, trailing: String?, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Row(
        modifier = Modifier.fillMaxWidth().clickable { onClick() }.padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = c.ink2, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Text(label, style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
        if (trailing != null) Text(trailing, style = ShiinaType.Caption, color = c.ink3)
        Text("  ›", style = ShiinaType.Caption, color = c.ink3)
    }
}

/**
 * The model chosen for one conversation, kept per conversation id so a restart
 * restores the same override. "Default" means "no override" and clears the
 * entry, leaving the persisted main model
 * ([com.example.shiina.settings.ProviderStore.loadMainModel]) to answer.
 *
 * The key is the conversation the host routed with; Shiina keeps one
 * conversation today (the desk and the turn store both call it
 * "shiina-chat"), so that id is the default until the host passes a session id.
 */
object ChatModelChoice {
    const val SINGLE_CONVERSATION = "shiina-chat"
    private const val PREFS = "shiina_chat_choices"
    private const val KEY_PREFIX = "model:"

    fun load(context: Context, conversationId: String): String? =
        prefs(context).getString(KEY_PREFIX + conversationId, null)?.takeIf { it.isNotBlank() }

    fun save(context: Context, conversationId: String, model: String?) {
        val key = KEY_PREFIX + conversationId
        val editor = prefs(context).edit()
        if (model.isNullOrBlank()) editor.remove(key) else editor.putString(key, model)
        editor.apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** One selectable model: the id the provider really saved, and the provider it came from. */
data class ModelOption(val model: String, val provider: String)

/**
 * P58 global thinking effort (Settings › Advanced model): the persisted
 * main-model effort every chat follows until it picks its own. Null = no
 * effort field is sent.
 */
object ThinkingChoice {
    private const val PREFS = "shiina_thinking"
    private const val KEY_GLOBAL = "global_effort"

    fun globalEffort(context: Context): String? =
        prefs(context).getString(KEY_GLOBAL, null)?.takeIf { it.isNotBlank() }

    fun setGlobalEffort(context: Context, effort: String?) {
        val editor = prefs(context).edit()
        if (effort.isNullOrBlank()) editor.remove(KEY_GLOBAL) else editor.putString(KEY_GLOBAL, effort)
        editor.apply()
    }

    // Per-role reasoning efforts (Shiina RoleChoices.reasoningEfforts parity):
    // keyed "effort_<role>", validated against the known effort levels;
    // a blank/unknown level clears. RoleChoices.effectiveRoles consumes this
    // map so light/vision builds carry their role effort, never invented:
    // Main falls back to the global effort when no per-role value is stored.
    fun effortFor(context: Context, role: com.example.shiina.core.model.ModelRole): String? {
        val stored = prefs(context).getString("effort_${role.name.lowercase()}", null)
            ?.takeIf { it.isNotBlank() }
        if (stored != null && stored in EFFORT_LEVELS) return stored
        return if (role == com.example.shiina.core.model.ModelRole.Main) globalEffort(context) else null
    }

    fun setEffortFor(context: Context, role: com.example.shiina.core.model.ModelRole, effort: String?) {
        val key = "effort_${role.name.lowercase()}"
        val editor = prefs(context).edit()
        if (effort.isNullOrBlank() || effort !in EFFORT_LEVELS) editor.remove(key) else editor.putString(key, effort)
        editor.apply()
    }

    /** The full per-role map [RoleChoices.effectiveRoles] consumes (all roles, Main included). */
    fun effortsByRole(context: Context): Map<com.example.shiina.core.model.ModelRole, String?> =
        com.example.shiina.core.model.ModelRole.entries.associateWith { effortFor(context, it) }

    /** Levels the effort pickers offer (mirrors AdvancedModelPage radios). */
    val EFFORT_LEVELS = setOf("minimal", "low", "medium", "high", "xhigh", "max")

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/**
 * The context window picked for one chat, kept per conversation id (same
 * store and keying as [ChatModelChoice]) so a restart restores the same
 * pick. Null means Auto (the model's own declared window); a stored value
 * is clamped to 500k by [com.example.shiina.core.agent.SessionContextWindow]
 * when it is read for a run, so an old or hand-edited value can never ask
 * for more.
 */
object ChatContextChoice {
    private const val PREFS = "shiina_chat_choices"
    private const val KEY_PREFIX = "context:"

    fun load(context: Context, conversationId: String): Int? {
        val raw = prefs(context).getInt(KEY_PREFIX + conversationId, 0)
        return com.example.shiina.core.agent.SessionContextWindow.clampOverride(raw.takeIf { it > 0 })
    }

    fun save(context: Context, conversationId: String, tokens: Int?) {
        val key = KEY_PREFIX + conversationId
        val editor = prefs(context).edit()
        val clamped = com.example.shiina.core.agent.SessionContextWindow.clampOverride(tokens)
        if (clamped == null) editor.remove(key) else editor.putInt(key, clamped)
        editor.apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/**
 * The real conversation context of one chat: the provider-reported total
 * input tokens of its latest main-loop call (see
 * [com.example.shiina.core.model.usage.ConversationUsage.latestMainInput]),
 * kept per conversation id alongside [ChatContextChoice] so a restart or a
 * switch back restores the same reading. Null until a main call with
 * reported usage has succeeded in that conversation.
 */
object ChatConversationContext {
    private const val PREFS = "shiina_chat_choices"
    private const val KEY_PREFIX = "context_used:"

    fun load(context: Context, conversationId: String): Int? {
        val raw = prefs(context).getInt(KEY_PREFIX + conversationId, 0)
        return raw.takeIf { it > 0 }
    }

    fun save(context: Context, conversationId: String, tokens: Int) {
        if (conversationId.isBlank() || tokens <= 0) return
        prefs(context).edit().putInt(KEY_PREFIX + conversationId, tokens).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** Whole-percent share of [used] in [window] for the usage sheet; null when the window is unknown. */
internal fun contextPercent(used: Int, window: Int): Int? =
    if (window > 0) used * 100 / window else null

/**
 * Human label for a manual context pick: "Auto" with the model's declared
 * size when known, else the pick itself ("128k", trailing K dropped).
 */
fun contextWindowLabel(overrideTokens: Int?, modelTokens: Int): String {
    if (overrideTokens != null) {
        return if (overrideTokens % 1000 == 0) "${overrideTokens / 1000}k" else "$overrideTokens"
    }
    return if (modelTokens > 0) {
        "Auto · " + if (modelTokens % 1000 == 0) "${modelTokens / 1000}k" else "$modelTokens"
    } else {
        "Auto"
    }
}

/** Preset manual context sizes offered for one chat, largest last (max 500k). */
val contextWindowPresets: List<Int> = listOf(32_000, 64_000, 128_000, 200_000, 256_000, 500_000)

/**
 * This chat's manual context window: Auto (the model's own size), a preset
 * up to 500k, or a custom number of tokens (clamped to 500k). Applies to
 * the next task in this chat; a running task keeps the window it started
 * with. Choosing above the model's declared window is allowed — the
 * provider still enforces its real limit and the loop compacts harder
 * when it answers context-too-long.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContextWindowDialog(
    current: Int?,
    modelTokens: Int,
    onPick: (Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalShiinaColors.current
    val sheetState = rememberModalBottomSheetState()
    var custom by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = c.surface) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 560.dp).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text("Context window", style = ShiinaType.Title, color = c.ink)
            Spacer(Modifier.height(4.dp))
            Text(
                "How much conversation this chat plans around before compacting. Applies from the next task in this chat. A running task keeps its window.",
                style = ShiinaType.Caption, color = c.ink3,
            )
            Spacer(Modifier.height(12.dp))
            Surface(color = c.surface, shape = RoundedCornerShape(16.dp), border = androidx.compose.foundation.BorderStroke(0.5.dp, c.edge)) {
                Column {
                    val autoLabel = if (modelTokens > 0) {
                        "Auto · " + if (modelTokens % 1000 == 0) "${modelTokens / 1000}k (model)" else "$modelTokens (model)"
                    } else {
                        "Auto (model's own size)"
                    }
                    RadioRow(autoLabel, null, selected = current == null) {
                        onPick(null); onDismiss()
                    }
                    contextWindowPresets.forEach { tokens ->
                        RadioRow(contextWindowLabel(tokens, modelTokens), null, selected = current == tokens) {
                            onPick(tokens); onDismiss()
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Surface(color = c.surface, shape = RoundedCornerShape(16.dp), border = androidx.compose.foundation.BorderStroke(0.5.dp, c.edge)) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text("Custom tokens (max 500,000)", style = ShiinaType.Body, color = c.ink)
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BasicTextField(
                            value = custom,
                            onValueChange = { text -> custom = text.filter { it.isDigit() }.take(9) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            textStyle = ShiinaType.Body.copy(color = c.ink),
                            cursorBrush = SolidColor(c.accent),
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        val parsed = custom.toIntOrNull()
                        val clamped = com.example.shiina.core.agent.SessionContextWindow.clampOverride(parsed)
                        Text(
                            "Use",
                            style = ShiinaType.Body,
                            color = if (clamped != null) c.accent else c.ink3,
                            modifier = Modifier.clip(RoundedCornerShape(10.dp))
                                .then(if (clamped != null) Modifier.clickable { onPick(clamped); onDismiss() } else Modifier)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                    val parsedRaw = custom.toIntOrNull()
                    if (parsedRaw != null && parsedRaw > com.example.shiina.core.agent.SessionContextWindow.MAX_TOKENS) {
                        Text(
                            "Above 500k — will be clamped to 500,000.",
                            style = ShiinaType.Caption, color = c.warn,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "Above the model's own window the provider still enforces its real limit; Shiina then compacts harder and resends instead of failing.",
                style = ShiinaType.Caption, color = c.ink3,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** Human label for a thinking effort id (Shiina `reasoningLabel` English values). */
fun thinkingEffortLabel(effort: String?): String = when (effort) {
    null -> "Default"
    "none" -> "Off"
    "minimal" -> "Minimal"
    "low" -> "Low"
    "medium" -> "Medium"
    "high" -> "High"
    "xhigh" -> "Extra high"
    "max" -> "Max"
    else -> effort
}

/**
 * P58 ThinkingLevelDialog: this chat's effort. "Default" follows the global
 * ([ThinkingChoice]); the other rows are the current model's declared
 * levels, or — when the provider declared none — the manual levels Shiina
 * offers for the manual protocols, labelled as not-from-provider.
 * Applies to the next task only ([ChatState.consumeNextTaskEffort]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThinkingLevelDialog(
    state: ChatState,
    levels: List<String>,
    fromProvider: Boolean,
    globalEffort: String?,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalShiinaColors.current
    val follow = "Default" + (globalEffort?.let { " · ${thinkingEffortLabel(it)}" } ?: "")
    val sheetState = rememberModalBottomSheetState()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = c.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text("Thinking effort", style = ShiinaType.Title, color = c.ink)
            Spacer(Modifier.height(4.dp))
            Text("Applies to the next task in this chat only.", style = ShiinaType.Caption, color = c.ink3)
            Spacer(Modifier.height(12.dp))
            Surface(color = c.surface, shape = RoundedCornerShape(16.dp), border = androidx.compose.foundation.BorderStroke(0.5.dp, c.edge)) {
                Column {
                    RadioRow(follow, null, selected = state.thinkingEffort == null) {
                        onPick(null); onDismiss()
                    }
                    if (levels.isEmpty()) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                            Text(
                                "This model declares no thinking levels, so no effort is sent.",
                                style = ShiinaType.Caption, color = c.ink3,
                            )
                        }
                    } else {
                        levels.forEach { level ->
                            RadioRow(thinkingEffortLabel(level), null, selected = state.thinkingEffort == level) {
                                onPick(level); onDismiss()
                            }
                        }
                        if (!fromProvider) {
                            Text(
                                "Levels are not from the provider — the server decides what it accepts.",
                                style = ShiinaType.Caption, color = c.ink3,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                    }
                    val chosen = state.thinkingEffort
                    if (chosen != null && levels.isNotEmpty() && chosen !in levels) {
                        Text(
                            "Saved choice is not offered by this model now.",
                            style = ShiinaType.Caption, color = c.warn,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/**
 * The in-chat model sheet: "Default" plus the models the saved providers really
 * hold ([ModelOption]s built from ProviderStore). With no provider saved it says
 * so and offers the real Settings › Model page instead of a list of invented ids.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainModelSheet(
    state: ChatState,
    defaultModel: String?,
    options: List<ModelOption>,
    onDismiss: () -> Unit,
    onPick: (String?) -> Unit,
    onMoreModels: () -> Unit,
) {
    val c = LocalShiinaColors.current
    val sheetState = rememberModalBottomSheetState()
    val chosenMissing = state.chatModel?.takeIf { chosen -> options.none { it.model == chosen } }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = c.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text("Main model for this chat", style = ShiinaType.Title, color = c.ink)
            Spacer(Modifier.height(4.dp))
            Text("Applies to the next task in this chat. A running task keeps its model.", style = ShiinaType.Caption, color = c.ink3)
            Spacer(Modifier.height(12.dp))
            Surface(color = c.surface, shape = RoundedCornerShape(16.dp), border = androidx.compose.foundation.BorderStroke(0.5.dp, c.edge)) {
                Column {
                    if (options.isEmpty()) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                            Text("No models configured — add one in Settings", style = ShiinaType.Body, color = c.ink)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Providers and their models are saved in Settings › Model.",
                                style = ShiinaType.Caption, color = c.ink3,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { onDismiss(); onMoreModels() }.padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Open Settings › Model", style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
                            Text("  ›", style = ShiinaType.Caption, color = c.ink3)
                        }
                    } else {
                        RadioRow("Default", "Main model: ${defaultModel ?: "No main model selected"}", selected = state.chatModel == null) {
                            onPick(null); onDismiss()
                        }
                        if (chosenMissing != null) {
                            // A saved choice whose provider is gone: say so instead of marking a model that is not offered.
                            RadioRow(chosenMissing, "Saved choice — no saved provider offers it now", selected = true) { onDismiss() }
                        }
                        options.forEach { option ->
                            RadioRow(option.model, option.provider, selected = state.chatModel == option.model) {
                                onPick(option.model); onDismiss()
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { onDismiss(); onMoreModels() }.padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("More models", style = ShiinaType.Body, color = c.ink)
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
