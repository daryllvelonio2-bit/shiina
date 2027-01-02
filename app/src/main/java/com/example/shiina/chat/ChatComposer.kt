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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.shiina.core.ChatLogic
import com.example.shiina.core.chat.AttachmentNames
import com.example.shiina.settings.SkillsRegistry
import com.example.shiina.settings.ModelProfiles
import com.example.shiina.setup.VoiceInputController
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.components.ShiinaSwitch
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
    /** Checklist #7: open the one Next-turn sheet (model + effort + context). */
    onShowNextTurn: () -> Unit,
    /** IMP-169: open the Task Queue & Priority Manager from the queued-steer rows. */
    onShowQueue: () -> Unit = {},
    /** P59: conversation the per-chat model override is persisted under. */
    conversationId: String = ChatModelChoice.SINGLE_CONVERSATION,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    // IMP-167: prompt templates store (user-defined, filesDir JSON) plus
    // the legacy saved-task quick-insert list. The palette merges both.
    // The ticket is remembered so a save elsewhere (the templates page)
    // refreshes the palette without a restart.
    var templatesRefresh by remember { mutableStateOf(0) }
    val promptTemplates167 = remember(context, templatesRefresh) {
        runCatching { PromptTemplates.load(context) }.getOrDefault(emptyList())
    }
    // IMP-167: saved tasks + skills refresh too. The lists are keyed on
    // the same ticket as the templates, and the palette bumps it whenever
    // it opens, so a task/skill created or toggled elsewhere shows up
    // without a restart instead of the palette serving the lists read
    // once at first composition.
    val templates167 = remember(context, templatesRefresh) {
        runCatching { com.example.shiina.tasks.SavedTaskStore.load(context) }.getOrDefault(emptyList())
    }
    val skills167 = remember(context, templatesRefresh) {
        runCatching { com.example.shiina.settings.SkillsRegistry.load(context) }.getOrDefault(emptyList())
    }
    var fillTask167 by remember { mutableStateOf<com.example.shiina.tasks.SavedTask?>(null) }
    var manageTemplates167 by remember { mutableStateOf(false) }
    // Session agent picker (Agent chip beside Models): open while picking
    // who answers this conversation; creating a worker here binds it too.
    var showAgentPicker by remember(conversationId) { mutableStateOf(false) }
    var agentWorkersTick by remember { mutableStateOf(0) }
    // IMP-167: the composer owns its TextFieldValue so a palette pick can
    // land the cursor after the inserted text (or on its first blank).
    // state.draft stays the single source for the text itself; every write
    // here mirrors into it, and external writes (voice, quote, fills) are
    // picked up by the sync effect below.
    // IMP-167: slash palette dismissal. The palette is open while a slash
    // token matches; Esc dismisses it without clearing the draft, and the
    // latch keeps it shut until the token changes. Send clears the draft,
    // which drops the parsed token, so the palette closes on its own
    // (and the latch resets below); backspacing the slash away is the same.
    var slashDismissed by remember { mutableStateOf(false) }
    var slashDismissedFor by remember { mutableStateOf<String?>(null) }
    // IMP-167: the composer owns its TextFieldValue so a palette pick can
    // land the cursor after the inserted text (or on its first blank).
    // state.draft stays the single source for the text itself; every write
    // here mirrors into it, and external writes (voice, quote, fills) are
    // picked up by the sync effect below.
    var composerValue by remember {
        mutableStateOf(TextFieldValue(state.draft, TextRange(state.draft.length)))
    }
    fun setComposerText(text: String, cursor: Int = text.length) {
        val clamped = cursor.coerceIn(0, text.length)
        composerValue = TextFieldValue(text, TextRange(clamped))
        state.draft = text
    }
    // External draft writes (voice hold, fill-draft, send clearing the box)
    // follow into the field; a palette insert that already updated the
    // value is a no-op because the strings match. A cleared draft (send)
    // also clears the slash-dismiss latch so the next "/" token opens fresh.
    LaunchedEffect(state.draft) {
        if (composerValue.text != state.draft) {
            composerValue = TextFieldValue(state.draft, TextRange(state.draft.length))
        }
        if (SlashQuery.parse(state.draft) == null) {
            slashDismissed = false
            slashDismissedFor = null
        }
    }
    // Real speech recognizer (P151/A20): one controller for this composer's
    // lifetime, destroyed when the composer leaves the tree.
    val voice = remember(context) { VoiceInputController(context) }
    val voiceState by voice.state.collectAsState()
    // IMP-081: the live hold-to-talk session resolved from VoiceSource, so the
    // ListeningCard's Cancel/Send end the same session the mic really started
    // (pack/vendor sessions are not owned by the system voice controller).
    val holdSession = remember {
        mutableStateOf<com.example.shiina.voice.VoiceSource.Session?>(null)
    }
    // IMP-081: a hold still up when this composer leaves the tree (Activity
    // teardown mid-press, layout-branch swap) cannot wait for a gesture end
    // event, so the app-scoped hold flag is cleared with the controller — no
    // ListeningCard can outlive the gesture that raised it.
    DisposableEffect(voice) {
        onDispose {
            runCatching { holdSession.value?.cancel() }
            holdSession.value = null
            state.holding = false
            state.holdSeconds = 0
            voice.destroy()
        }
    }
    // hold-to-talk elapsed
    LaunchedEffect(state.holding) {
        if (state.holding) {
            state.holdSeconds = 0
            while (true) { delay(1000); state.holdSeconds++ }
        }
    }
    // RECORD_AUDIO (P151/A20): ask in-app; a denial surfaces as the honest
    // denied state in the listening card instead of silence.
    // IMP-081: on grant do NOT auto-start (the finger is already up, so a
    // hold-started recognizer would listen forever) — tell the user to
    // hold the mic again.
    var micGrantedNote by remember { mutableStateOf(false) }
    var handsFreePermissionTick by remember { mutableStateOf(0) }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) {
            state.holding = false
            voice.cancel()
        } else {
            state.holding = false
            micGrantedNote = true
            handsFreePermissionTick++
        }
    }
    // IMP-177: hands-free dictation in the composer. When an offline voice
    // pack is selected, the streaming VAD capture (Silero when a model file
    // exists, honest energy detection otherwise) endpoints speech and the
    // pack transcribes it; without a pack the system recognizer listens
    // continuously and its endpointed finals land in the draft. Speech start
    // while TTS plays interrupts the reply (barge-in).
    // IMP-090: "selected" is the Speech input choice (`pack:<name>`), not
    // merely the legacy enabled-pack marker: hands-free now follows
    // `getSpeechInputChoice` like hold-to-talk does, so Off/vendor/system
    // choices are honoured here too (the marker is only the fallback when
    // the choice names no pack).
    val handsFreePack = remember(context, state.handsFree) {
        com.example.shiina.voice.VoicePrefs.speechInputPack(context)
            ?: runCatching { com.example.shiina.voice.VoicePacksStore.enabledPackName(context) }.getOrNull()
    }
    val handsFreeCapture = remember { com.example.shiina.voice.StreamingVadCapture() }
    val handsFreeState by handsFreeCapture.state.collectAsState()
    var handsFreeStatus by remember { mutableStateOf<String?>(null) }
    var handsFreeOwnsRecognizer by remember { mutableStateOf(false) }
    var handsFreeLastSeq by remember { mutableStateOf(-1) }
    // IMP-090: last routed hands-free session (vendor restart-on-final handle).
    var handsFreeSession by remember { mutableStateOf<com.example.shiina.voice.VoiceSource.Session?>(null) }
    DisposableEffect(handsFreeCapture) {
        onDispose { handsFreeCapture.close() }
    }
    DisposableEffect(voice, handsFreePack) {
        voice.onSpeechStart = {
            // IMP-177: one `shouldBargeIn` gate for Chat/Capsule/Voice
            // Call (pure, JVM-tested). `state.bargeIn()` still decides
            // whether anything was actually playing before claiming the
            // interrupt in the status line.
            if (handsFreePack == null &&
                com.example.shiina.voice.shouldBargeIn(
                    state.handsFree,
                    com.example.shiina.voice.VoicePrefs.getBargeIn(context),
                    state.readAloud.speaking.value,
                    state.readAloud.isStreaming(),
                ) &&
                state.bargeIn()
            ) {
                handsFreeStatus = "Interrupted — listening to you."
            }
        }
        onDispose { voice.onSpeechStart = null }
    }
    LaunchedEffect(state.handsFree, handsFreePack, handsFreePermissionTick) {
        if (!state.handsFree) {
            handsFreeCapture.stop()
            // IMP-177 verify: cancel the routed vendor/pack session too —
            // toggle-off previously left its mic recording.
            runCatching { handsFreeSession?.cancel() }
            handsFreeSession = null
            if (handsFreeOwnsRecognizer) {
                voice.cancel()
                handsFreeOwnsRecognizer = false
            }
            handsFreeStatus = null
            return@LaunchedEffect
        }
        if (com.example.shiina.voice.VoiceSource.isMicDisabled(context)) {
            // IMP-090: Speech input Off — dictation stays off, honestly labelled.
            handsFreeCapture.stop()
            runCatching { handsFreeSession?.cancel() }
            handsFreeSession = null
            if (handsFreeOwnsRecognizer) {
                voice.cancel()
                handsFreeOwnsRecognizer = false
            }
            handsFreeStatus = "Voice input is off — pick a speech engine in Speech input to dictate."
            return@LaunchedEffect
        }
        if (voice.needsPermission()) {
            handsFreeStatus = "Microphone permission is off — allow it to use hands-free dictation."
            return@LaunchedEffect
        }
        if (handsFreePack != null) {
            runCatching { handsFreeSession?.cancel() }
            handsFreeSession = null
            if (handsFreeOwnsRecognizer) {
                voice.cancel()
                handsFreeOwnsRecognizer = false
            }
            val availability = com.example.shiina.voice.SileroVadLocator.availability(context)
            val model = (availability as? com.example.shiina.voice.VadAvailability.Silero)?.modelFile
            val started = handsFreeCapture.start(context, sileroModel = model)
            handsFreeStatus = when {
                !started -> handsFreeCapture.state.value.note ?: "Hands-free could not start the microphone."
                availability is com.example.shiina.voice.VadAvailability.Silero ->
                    "Hands-free on (Silero) — speak; pause to end a turn."
                else -> "Hands-free on (energy detection) — speak; pause to end a turn."
            }
        } else {
            handsFreeCapture.stop()
            voice.cancel()
            handsFreeStatus = "Hands-free on (system recognizer) — speak; pause to end a turn."
            handsFreeOwnsRecognizer = true
        }
    }
    // IMP-177 verify: fresh routed session per turn. VendorAsrSession is
    // one-shot (start() again is a no-op), so a settled vendor final must
    // rebuild the session — same pattern as VoiceCall.startRoutedHandsFree —
    // instead of re-starting the finished one. Cancelling first keeps one
    // mic owner when the effect below re-fires.
    fun startHandsFreeRouted() {
        runCatching { handsFreeSession?.cancel() }
        val session = com.example.shiina.voice.VoiceSource.session(
            context, voice,
            onFinal = { heard ->
                val trimmed = heard.trim()
                if (trimmed.isNotBlank()) {
                    state.appendDictation(trimmed)
                    handsFreeStatus = "Heard: $trimmed"
                    if (state.handsFree &&
                        !com.example.shiina.voice.VoiceSource.isMicDisabled(context)
                    ) {
                        startHandsFreeRouted()
                    }
                }
            },
            onError = { e ->
                handsFreeStatus = e.message ?: "Hands-free listening failed."
            },
        )
        handsFreeSession = session
        runCatching { session.start() }
    }
    LaunchedEffect(
        state.handsFree, handsFreePack, handsFreePermissionTick,
        voiceState.listening, voiceState.finalText,
    ) {
        if (!state.handsFree || handsFreePack != null) return@LaunchedEffect
        if (voiceState.listening) return@LaunchedEffect
        if (voice.needsPermission()) return@LaunchedEffect
        // IMP-090: start through the unified router, not the raw
        // controller, so System/Vendor/Off choices are honoured here too.
        // System keeps the live-final loop below; vendor finals append via
        // onFinal; Off resolves to a no-op session (nothing starts).
        if (com.example.shiina.voice.VoiceSource.isMicDisabled(context)) return@LaunchedEffect
        val text = voiceState.finalText.trim()
        if (text.isNotBlank()) {
            state.appendDictation(text)
            handsFreeStatus = "Heard: $text"
        }
        handsFreeOwnsRecognizer = true
        // IMP-177 verify: routed start lives in startHandsFreeRouted()
        // above (fresh session per turn; vendor finals relaunch there,
        // System finals restart via the voiceState keys above).
        startHandsFreeRouted()
    }
    LaunchedEffect(state.handsFree, handsFreePack, handsFreeState.inSpeech, handsFreeState.level) {
        if (!state.handsFree || handsFreePack == null) return@LaunchedEffect
        // IMP-177: same shared `shouldBargeIn` gate as the system path
        // above (and Capsule/Voice Call) — `speaking` alone missed the
        // gap between streaming segments, so `isStreaming()` counts too.
        if (handsFreeState.inSpeech &&
            com.example.shiina.voice.shouldBargeIn(
                true,
                com.example.shiina.voice.VoicePrefs.getBargeIn(context),
                state.readAloud.speaking.value,
                state.readAloud.isStreaming(),
            ) &&
            state.bargeIn()
        ) {
            handsFreeStatus = "Interrupted — listening to you."
        }
    }
    LaunchedEffect(state.handsFree, handsFreePack, handsFreeState.utteranceSeq) {
        if (!state.handsFree || handsFreePack == null) return@LaunchedEffect
        if (handsFreeState.utteranceSeq < 0 || handsFreeState.utteranceSeq == handsFreeLastSeq) {
            return@LaunchedEffect
        }
        handsFreeLastSeq = handsFreeState.utteranceSeq
        val pcm = handsFreeCapture.utterancePcm
        if (pcm.isEmpty()) return@LaunchedEffect
        val text = withContext(Dispatchers.IO) {
            runCatching {
                com.example.shiina.voice.transcribePack(
                    context, pcm,
                    com.example.shiina.voice.VoicePrefs.speechInputPack(context),
                )
            }.getOrNull()
        }?.trim()
        if (!text.isNullOrBlank()) {
            state.appendDictation(text)
            handsFreeStatus = "Heard: $text"
        }
    }
    Column(
        // IME insets are single-sourced at the ChatScreen root (imePadding
        // consumes them, so they are already zero here); only the nav-bar
        // floor remains. Padding for IME again here double-counted the
        // keyboard height and made the composer jump/gap when it opened.
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
            .navigationBarsPadding()
            .padding(top = 10.dp, bottom = 6.dp),
    ) {
        // IMP-167: prompt templates quick-insert — saved tasks as one-tap
        // drafts ({{blank}} placeholders stay for the blanks dialog). The
        // chips land in the composer text field with the cursor after them.
        val templates = templates167
        if (templates.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    .padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                templates.filter { it.enabled }.take(8).forEach { task ->
                    val title = task.title.ifBlank { task.instructions.take(24) }
                    Surface(
                        color = c.fill, shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.clickable {
                            if (com.example.shiina.tasks.BlanksEngine.hasBlanks(task.instructions)) fillTask167 = task
                            else setComposerText(task.instructions)
                        },
                    ) {
                        Text(
                            title,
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
                            .clickable(role = androidx.compose.ui.semantics.Role.Button) { onShowQueue() }
                            .semantics { contentDescription = "Manage queued steers in the task queue" }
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
                            Icon(ShiinaIcons.Close, contentDescription = "Cancel queued steer", tint = c.ink2, modifier = Modifier.size(16.dp))
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
        if (micGrantedNote) {
            ComposerNote("Microphone enabled — hold the mic to talk") { micGrantedNote = false }
        }
        if (state.handsFree) {
            Surface(
                color = c.fill, shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
            ) {
                Row(
                    modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        handsFreeStatus ?: "Hands-free on — speak; pause to end a turn.",
                        style = ShiinaType.Hint, color = c.ink,
                        modifier = Modifier.weight(1f),
                    )
                    if (voice.needsPermission()) {
                        Text(
                            "Allow", style = ShiinaType.Caption, color = c.accent,
                            modifier = Modifier.clip(RoundedCornerShape(10.dp))
                                .clickable(role = androidx.compose.ui.semantics.Role.Button) {
                                    micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                    Text(
                        "Stop", style = ShiinaType.Caption, color = c.bad,
                        modifier = Modifier.clip(RoundedCornerShape(10.dp))
                            .clickable(role = androidx.compose.ui.semantics.Role.Button) {
                                state.updateHandsFree(false)
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }
        AnimatedVisibility(state.holding) {
            ListeningCard(state, voiceState, voice, holdSession)
        }
        // IMP-167: slash-command quick-insert palette. Typing `/` (or
        // `/filter`) at the start of the draft pops prompt templates,
        // saved tasks, skills and built-in insert commands; tapping one
        // splices its text over the slash token (blanks dialog when a
        // saved task has {{…}}). Esc latches it shut for the token the
        // user is still editing; sending or backspacing the slash away
        // removes the token, so the palette closes on its own.
        val slash = if (slashDismissed) null else SlashQuery.parse(state.draft)
        if (slash != null) {
            // IMP-167: opening the palette (typing "/" or tapping "/ ")
            // re-reads the stores, so a task/skill/template created or
            // toggled elsewhere since the composer first composed shows
            // up live instead of the stale first-composition lists.
            LaunchedEffect(slash.query) { templatesRefresh++ }
            val hits = SlashQuery.filter(
                slash.query, templates167, skills167, promptTemplates167,
            )
            // Manage entry: the palette also offers creating a template
            // when none exist yet, so the feature is discoverable with an
            // empty store. Tapping it inserts a stub the user edits.
            val showManage = slash.query.isBlank()
            if (hits.isNotEmpty() || showManage) {
                Column(
                    Modifier.fillMaxWidth().padding(bottom = 8.dp)
                        .testTag("chat/slash-palette")
                        .clip(RoundedCornerShape(16.dp)).background(c.surface)
                        .border(0.5.dp, c.edge, RoundedCornerShape(16.dp))
                        .padding(vertical = 4.dp),
                ) {
                    hits.take(8).forEach { hit ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                val parsed = SlashQuery.parse(state.draft) ?: slash
                                val inserted = SlashQuery.applyChoice(state.draft, hit)
                                val cursor = SlashQuery.cursorForChoice(
                                    parsed.tokenStart, hit, inserted,
                                )
                                // IMP-167 (verify): select the first
                                // {{blank}} (when the pick carries one) so
                                // typing replaces it and the first Tab
                                // advances to the second blank; a pick
                                // without blanks keeps the caret landing.
                                val firstBlank = SlashQuery.firstBlankSelection(
                                    parsed.tokenStart, hit, inserted,
                                )
                                if (firstBlank != null) {
                                    composerValue = TextFieldValue(
                                        inserted,
                                        TextRange(firstBlank.first, firstBlank.last + 1),
                                    )
                                    state.draft = inserted
                                } else {
                                    setComposerText(inserted, cursor)
                                }
                                slashDismissed = false
                                slashDismissedFor = null
                                if (hit.task != null && com.example.shiina.tasks.BlanksEngine.hasBlanks(hit.insertText)) {
                                    fillTask167 = hit.task
                                }
                            }.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(hit.label, style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f), maxLines = 1)
                            Text(hit.kind, style = ShiinaType.Caption, color = c.ink3)
                        }
                    }
                    if (showManage) {
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                slashDismissed = false
                                slashDismissedFor = null
                                manageTemplates167 = true
                            }.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "New prompt template…",
                                style = ShiinaType.Body, color = c.ink,
                                modifier = Modifier.weight(1f), maxLines = 1,
                            )
                            Text("Template", style = ShiinaType.Caption, color = c.ink3)
                        }
                    }
                }
            }
        }
        // IMP-167: the "/ " button opens the palette without typing first:
        // it inserts a leading "/" on an empty draft (or at the cursor when
        // the draft is non-empty) so the same palette pops. Opening bumps
        // the refresh ticket so tasks/skills/templates are re-read.
        fun openSlashPalette() {
            templatesRefresh++
            val value = composerValue
            if (value.text.startsWith("/")) {
                slashDismissed = false
                slashDismissedFor = null
                return
            }
            val at = value.selection.start.coerceIn(0, value.text.length)
            val text = value.text.substring(0, at) + "/" + value.text.substring(at)
            setComposerText(text, at + 1)
            slashDismissed = false
            slashDismissedFor = null
        }
        // IMP-167: Tab / Shift-Tab jump between inline {{blank}} markers in
        // the draft (snippets-tabstop style, wrapping around). The whole
        // marker is selected so typing replaces it. With no blank in that
        // direction there is nothing to jump to: the handler still consumes
        // the key (ComposerField returns true) so a stray Tab never inserts
        // a tab character or moves focus out of the composer.
        fun jumpToBlank(forward: Boolean) {
            val value = composerValue
            val range = if (forward) {
                com.example.shiina.tasks.BlanksEngine.nextBlank(
                    value.text, value.selection.end, wrap = true,
                )
            } else {
                com.example.shiina.tasks.BlanksEngine.prevBlank(
                    value.text, value.selection.start, wrap = true,
                )
            } ?: return
            composerValue = TextFieldValue(value.text, selection = TextRange(range.first, range.last + 1))
            state.draft = value.text
        }
        ComposerBar(
            state, onShowPlus, onShowNextTurn, voice,
            { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }, holdSession, conversationId,
            composerValue = composerValue,
            onComposerValue = { next ->
                composerValue = next
                state.draft = next.text
                // Keep the dismiss latch tied to the token being edited:
                // a different query reopens the palette; clearing the
                // token (send, or backspacing the slash away) resets it.
                val parsed167 = SlashQuery.parse(next.text)
                if (slashDismissed && parsed167?.query != slashDismissedFor) {
                    slashDismissed = false
                    slashDismissedFor = null
                }
            },
            onOpenSlash = { openSlashPalette() },
            onDismissSlash = { slashDismissedFor = SlashQuery.parse(state.draft)?.query; slashDismissed = true },
            onJumpBlank = { forward -> jumpToBlank(forward) },
            onShowAgent = { showAgentPicker = true },
        )
    }
    if (showAgentPicker) {
        val workers = remember(context, agentWorkersTick, showAgentPicker) {
            runCatching { WorkerStore.load(context) }.getOrDefault(emptyList())
        }
        SessionAgentSheet(
            workers = workers,
            boundWorkerId = state.boundWorkerId,
            onDismiss = { showAgentPicker = false },
            onPickShiina = {
                state.setBoundWorker(null)
                showAgentPicker = false
            },
            onPickWorker = { worker ->
                state.setBoundWorker(worker.id)
                showAgentPicker = false
            },
            onCreateWorker = { name, description ->
                val created = WorkerStore.create(context, name, description)
                state.setBoundWorker(created.id)
                agentWorkersTick++
                showAgentPicker = false
            },
        )
    }
    fillTask167?.let { task ->
        com.example.shiina.tasks.TaskFillDialog(
            title = task.title.ifBlank { "Saved task" },
            template = task.instructions,
            onDismiss = { fillTask167 = null },
            onFill = { text -> fillTask167 = null; setComposerText(text) },
        )
    }
    // IMP-167: create/edit a prompt template. Opened from the palette's
    // manage row; saving writes through PromptTemplates and refreshes
    // the palette list.
    if (manageTemplates167) {
        PromptTemplateEditorDialog(
            existing = null,
            onDismiss = { manageTemplates167 = false },
            onSaved = {
                templatesRefresh++
                manageTemplates167 = false
            },
        )
    }
}

/**
 * IMP-167: create/edit/delete one prompt template. The name is the slash
 * query (stored via [PromptTemplates.normaliseName]); the body is the text
 * the palette inserts. Save is enabled only with both filled. Delete asks
 * first and is shown only for a stored template.
 */
@Composable
fun PromptTemplateEditorDialog(
    existing: PromptTemplate?,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    var name by remember(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
    var body by remember(existing?.id) { mutableStateOf(existing?.body.orEmpty()) }
    var enabled by remember(existing?.id) { mutableStateOf(existing?.enabled ?: true) }
    var confirmDelete by remember { mutableStateOf(false) }
    val canSave = PromptTemplates.normaliseName(name).isNotBlank() && body.isNotBlank()
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = {
            Text(
                if (existing == null) "New prompt template" else "Edit prompt template",
                style = ShiinaType.Title, color = c.ink,
            )
        },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                Text("Name (type /name in the composer)", style = ShiinaType.Label, color = c.ink2)
                Spacer(Modifier.height(6.dp))
                BasicTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                    textStyle = ShiinaType.Body.copy(color = c.ink),
                    cursorBrush = SolidColor(c.accent),
                    singleLine = true,
                    decorationBox = { inner ->
                        Box {
                            if (name.isEmpty()) {
                                Text("e.g. summarise", style = ShiinaType.Body, color = c.ink3)
                            }
                            inner()
                        }
                    },
                )
                Spacer(Modifier.height(12.dp))
                Text("Text to insert", style = ShiinaType.Label, color = c.ink2)
                Spacer(Modifier.height(6.dp))
                BasicTextField(
                    value = body,
                    onValueChange = { body = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                    textStyle = ShiinaType.Body.copy(color = c.ink),
                    cursorBrush = SolidColor(c.accent),
                    minLines = 3,
                    maxLines = 8,
                    decorationBox = { inner ->
                        Box {
                            if (body.isEmpty()) {
                                Text(
                                    "Write the prompt. It is inserted into the composer when picked.",
                                    style = ShiinaType.Body, color = c.ink3,
                                )
                            }
                            inner()
                        }
                    },
                )
                if (existing != null) {
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Enabled", style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
                        Text(
                            if (enabled) "On" else "Off",
                            style = ShiinaType.Caption, color = c.ink3,
                        )
                        Spacer(Modifier.width(8.dp))
                        ShiinaSwitch(checked = enabled, onCheckedChange = { enabled = it })
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canSave,
                onClick = {
                    val base = existing ?: PromptTemplate(id = "", name = "", body = "")
                    PromptTemplates.save(
                        context,
                        base.copy(
                            name = PromptTemplates.normaliseName(name),
                            body = body.trim(),
                            enabled = enabled,
                        ),
                    )
                    onSaved()
                },
            ) { Text("Save", color = c.accent) }
        },
        dismissButton = {
            Row {
                if (existing != null) {
                    TextButton(onClick = { confirmDelete = true }) { Text("Delete", color = c.bad) }
                }
                TextButton(onClick = onDismiss) { Text("Cancel", color = c.ink) }
            }
        },
    )
    if (confirmDelete && existing != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = c.surface,
            title = { Text("Delete template?", style = ShiinaType.Title, color = c.ink) },
            text = {
                Text(
                    "Delete /${existing.name}? This cannot be undone.",
                    style = ShiinaType.Body, color = c.ink2,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    PromptTemplates.remove(context, existing.id)
                    confirmDelete = false
                    onSaved()
                }) { Text("Delete", color = c.bad) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel", color = c.ink) }
            },
        )
    }
}

/**
 * IMP-167: manage sheet listing every prompt template with edit/delete.
 * Kept in the composer file beside the palette so the two stay wired
 * together; the list reads live from [PromptTemplates] on open.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PromptTemplatesSheet(onDismiss: () -> Unit) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState()
    var tick by remember { mutableStateOf(0) }
    val templates = remember(tick) { PromptTemplates.load(context) }
    var editing by remember { mutableStateOf<PromptTemplate?>(null) }
    var creating by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = c.surface) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 640.dp).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Prompt templates", style = ShiinaType.Title, color = c.ink, modifier = Modifier.weight(1f))
                Text(
                    "New",
                    style = ShiinaType.Body, color = c.accent,
                    modifier = Modifier.clickable { creating = true }.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
            Text(
                "Type /name in the composer to insert one. Edit here to change or remove them.",
                style = ShiinaType.Caption, color = c.ink3,
            )
            Spacer(Modifier.height(10.dp))
            if (templates.isEmpty()) {
                Text("No prompt templates yet.", style = ShiinaType.Body, color = c.ink2)
            } else {
                Surface(
                    color = c.surface, shape = RoundedCornerShape(16.dp),
                    border = androidx.compose.foundation.BorderStroke(0.5.dp, c.edge),
                ) {
                    Column {
                        templates.forEachIndexed { index, template ->
                            Row(
                                Modifier.fillMaxWidth().clickable { editing = template }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "/" + template.name,
                                        style = ShiinaType.Body.copy(color = if (template.enabled) c.ink else c.ink3),
                                        maxLines = 1,
                                    )
                                    Text(
                                        template.body.replace(Regex("\\s+"), " ").trim().take(80),
                                        style = ShiinaType.Caption, color = c.ink3, maxLines = 2,
                                    )
                                }
                                Text("Edit", style = ShiinaType.Caption, color = c.accent)
                            }
                            if (index < templates.lastIndex) {
                                Box(
                                    Modifier.fillMaxWidth().padding(start = 16.dp).height(0.5.dp)
                                        .background(c.hair),
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    if (creating) {
        PromptTemplateEditorDialog(
            existing = null,
            onDismiss = { creating = false },
            onSaved = { creating = false; tick++ },
        )
    }
    editing?.let { template ->
        PromptTemplateEditorDialog(
            existing = template,
            onDismiss = { editing = null },
            onSaved = { editing = null; tick++ },
        )
    }
}

/**
 * IMP-167: slash-command quick-insert. Pure parse/filter helpers so the
 * palette policy is JVM-testable without Compose.
 *
 * [parse] recognises a `/query` token at a word boundary (start or after a
 * space/newline; no spaces inside the token, query may be empty).
 * [filter] matches, case-insensitively and best first (label/name prefix,
 * then contains, then body/instructions): the user's prompt templates
 * ([PromptTemplates]), saved tasks (title/instructions), enabled skills,
 * and the built-in insert commands ([BUILT_INS]). A template or task hit
 * inserts its body verbatim; a skill hit inserts a "Use the … skill: "
 * prompt line so the desk can route to it; a built-in inserts a short
 * starter phrase the user edits. [applyChoice] splices the chosen text
 * over the `/query` token only, keeping whatever the user already typed
 * after it, and [cursorForChoice] lands the cursor after the insertion
 * (on its first blank when the text carries one).
 */
object SlashQuery {
    data class Parsed(val query: String, val tokenStart: Int = 0, val tokenEnd: Int)

    data class Hit(
        val label: String,
        val kind: String,
        val insertText: String,
        val prefix: String = "",
        val task: com.example.shiina.tasks.SavedTask? = null,
        val template: PromptTemplate? = null,
    )

    /**
     * Built-in slash commands that only insert text (no action is run):
     * the user picks one, edits the inserted starter, then sends.
     */
    val BUILT_INS: List<Hit> = listOf(
        Hit("/clear", "Built-in", " "),
        Hit("/summarise", "Built-in", "Summarise the following clearly and concisely:\n\n"),
        Hit("/explain", "Built-in", "Explain simply: "),
        Hit("/translate", "Built-in", "Translate to: "),
    )

    fun parse(draft: String): Parsed? {
        // The slash token must start at a word boundary (start or after space/newline).
        val start = draft.indexOf('/').takeIf { it >= 0 } ?: return null
        if (start > 0 && draft[start - 1] != ' ' && draft[start - 1] != '\n') return null
        val end = draft.indexOfFirst(start) { it == ' ' || it == '\n' }
            .let { if (it < 0) draft.length else it }
        val query = draft.substring(start + 1, end)
        if (query.any { it == '\n' }) return null
        return Parsed(query, start, end)
    }

    private fun String.indexOfFirst(from: Int, pred: (Char) -> Boolean): Int {
        for (i in from until length) if (pred(this[i])) return i
        return -1
    }

    fun filter(
        query: String,
        tasks: List<com.example.shiina.tasks.SavedTask>,
        skills: List<com.example.shiina.settings.SkillEntry>,
        templates: List<PromptTemplate> = emptyList(),
        limit: Int = 8,
    ): List<Hit> {
        val q = query.trim().lowercase()
        fun rankOf(text: String): Int = when {
            q.isEmpty() -> 2
            text.lowercase().startsWith(q) -> 0
            text.lowercase().contains(q) -> 1
            else -> 3
        }
        fun matches(rank: Int): Boolean = rank < 3 || q.isEmpty()
        val scored = mutableListOf<Pair<Int, Hit>>()
        templates.filter { it.enabled }.forEach { template ->
            val label = "/" + template.name
            val rank = minOf(rankOf(template.name), rankOf(template.body))
            if (matches(rank)) {
                scored += rank to Hit(label, "Template", template.body, template = template)
            }
        }
        tasks.filter { it.enabled }.forEach { task ->
            val label = task.title.ifBlank { task.instructions.take(40) }
            val rank = minOf(rankOf(label), rankOf(task.instructions))
            if (matches(rank)) {
                scored += rank to Hit(label, "Saved task", task.instructions, task = task)
            }
        }
        skills.filter { it.enabled && !it.pendingReview }.forEach { skill ->
            val rank = rankOf(skill.name)
            if (matches(rank)) {
                scored += rank to Hit(skill.name, "Skill", "Use the ${skill.name} skill: ", prefix = "")
            }
        }
        BUILT_INS.forEach { hit ->
            val rank = rankOf(hit.label.removePrefix("/"))
            if (matches(rank)) scored += rank to hit
        }
        // Stable order within a rank: templates, tasks, skills, built-ins,
        // each in stored order — the order they were appended above.
        return scored.sortedBy { it.first }.take(limit.coerceAtLeast(1)).map { it.second }
    }

    /** Splice [hit] over the parsed `/query` token, preserving surrounding text. */
    fun applyChoice(draft: String, hit: Hit): String {
        val parsed = parse(draft) ?: return draft
        return draft.substring(0, parsed.tokenStart) + hit.prefix + hit.insertText + draft.substring(parsed.tokenEnd)
    }

    /**
     * Cursor offset in [inserted] (the draft after [applyChoice]) for a pick
     * spliced at [tokenStart]: after the inserted text, or on its first
     * `{{blank}}` when the inserted text carries one. Pure, so the landing
     * policy is JVM-testable.
     */
    fun cursorForChoice(tokenStart: Int, hit: Hit, inserted: String): Int {
        val start = tokenStart.coerceIn(0, inserted.length)
        val insertedText = hit.prefix + hit.insertText
        val blankAt = insertedText.indexOf("{{")
        val cursor = if (blankAt >= 0) start + blankAt else start + insertedText.length
        return cursor.coerceIn(0, inserted.length)
    }

    /** Cursor landing spot after inserting a template with blanks (first `{{name}}`). */
    fun cursorAfterInsert(insertedPrefixLength: Int, template: String): Int {
        val at = template.indexOf("{{")
        return if (at >= 0) insertedPrefixLength + at else insertedPrefixLength + template.length
    }

    /**
     * IMP-167 (verify): selection for a palette pick whose inserted text
     * carries a `{{blank}}` — the first well-formed marker's full range in
     * [inserted] (the draft after [applyChoice]), as `start..endExclusive`,
     * or null when the pick has no blank. Selecting (not merely landing on)
     * the first marker means typing replaces it at once and the first Tab
     * (which searches strictly after the caret end) moves to the *second*
     * blank instead of skipping the first. Pure, so the landing policy is
     * JVM-testable.
     */
    fun firstBlankSelection(tokenStart: Int, hit: Hit, inserted: String): IntRange? {
        val start = tokenStart.coerceIn(0, inserted.length)
        val occurrence = com.example.shiina.tasks.BlanksEngine.parse(hit.prefix + hit.insertText)
            .occurrences.firstOrNull() ?: return null
        val from = start + occurrence.start
        val to = start + occurrence.endExclusive
        if (from !in 0..inserted.length || to !in 0..inserted.length || from >= to) return null
        // Guard: applyChoice spliced prefix+insertText at tokenStart, so the
        // offsets above must land on the same marker text in the draft.
        val marker = (hit.prefix + hit.insertText).substring(occurrence.start, occurrence.endExclusive)
        if (inserted.substring(from, to) != marker) return null
        return from until to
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
                ShiinaIcons.Close, contentDescription = "Remove", tint = c.ink3,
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
            ) { Icon(ShiinaIcons.Close, contentDescription = "Dismiss", tint = c.ink2, modifier = Modifier.size(14.dp)) }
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
private fun ListeningCard(
    state: ChatState,
    voice: com.example.shiina.setup.VoiceUiState,
    controller: VoiceInputController? = null,
    /** IMP-081: the session the hold really started (pack/vendor included). */
    session: androidx.compose.runtime.MutableState<com.example.shiina.voice.VoiceSource.Session?>? = null,
) {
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
                // IMP-081: explicit Cancel/Send so a stuck hold (e.g. after a
                // permission grant) can always be ended from the card.
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Cancel", style = ShiinaType.Caption, color = c.bad,
                        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(c.fill)
                            .clickable(role = androidx.compose.ui.semantics.Role.Button) {
                                controller?.cancel()
                                runCatching { session?.value?.cancel() }
                                session?.value = null
                                state.holding = false
                            }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                    Text(
                        "Send", style = ShiinaType.Caption.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = c.surface,
                        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(c.ink)
                            .clickable(role = androidx.compose.ui.semantics.Role.Button, enabled = heard.isNotBlank()) {
                                controller?.stop()
                                runCatching { session?.value?.stop() }
                                session?.value = null
                                state.draft = if (state.draft.isBlank()) heard else state.draft + " " + heard
                                state.holding = false
                                state.send()
                            }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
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
    /** Checklist #7: open the one Next-turn sheet (model + effort + context). */
    onShowNextTurn: () -> Unit,
    voice: VoiceInputController,
    onRequestMic: () -> Unit,
    /** IMP-081: the live hold-to-talk session, so the ListeningCard can end it. */
    holdSession: androidx.compose.runtime.MutableState<com.example.shiina.voice.VoiceSource.Session?>? = null,
    /** P59: conversation the per-chat model override is persisted under. */
    conversationId: String = ChatModelChoice.SINGLE_CONVERSATION,
    /** IMP-167: the composer's TextFieldValue (cursor ownership lives in DockedComposer). */
    composerValue: TextFieldValue? = null,
    onComposerValue: (TextFieldValue) -> Unit = {},
    /** IMP-167: the "/ " button opens the slash palette. */
    onOpenSlash: () -> Unit = {},
    /** IMP-167: Esc while the palette is open dismisses only the palette. */
    onDismissSlash: () -> Unit = {},
    /** IMP-167: Tab/Shift-Tab jump between inline `{{blank}}` markers. */
    onJumpBlank: (forward: Boolean) -> Unit = {},
    /** Session agent: open the picker for who answers this conversation. */
    onShowAgent: () -> Unit = {},
) {
    val c = LocalShiinaColors.current
    val twoLines = state.focused || state.draft.isNotEmpty() || state.working || state.chatModel != null || state.thinkingEffort != null || state.contextWindowOverride != null
    val placeholder = state.boundWorker?.let { "Message ${it.name.ifBlank { "Worker" }}…" }
        ?: ChatLogic.placeholder(state.hasHistory, state.working, state.needsAnswer, hasVoice = true)
    Surface(
        color = c.surface, shape = RoundedCornerShape(24.dp), shadowElevation = 10.dp,
        border = androidx.compose.foundation.BorderStroke(0.5.dp, c.glassEdge),
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
    ) {
        Column(Modifier.padding(6.dp)) {
            // The text field must keep the same slot in the composition in both layouts.
            // Focusing flips `twoLines`, and moving the field from one branch to the other
            // would recreate it mid-focus, so the keyboard would close as it opened.
            // When the chip row below shows the buttons inline, the field-row
            // slots collapse to zero so no duplicate buttons appear.
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                InlineSlot(visible = !twoLines) { PlusButton(onShowPlus) }
                InlineSlot(visible = !twoLines) { SlashButton(onOpenSlash) }
                ComposerField(state, placeholder, Modifier.weight(1f), composerValue, onComposerValue, onDismissSlash, onJumpBlank)
                InlineSlot(visible = !twoLines) { MicButton(state, voice, onRequestMic, holdSession) }
                InlineSlot(visible = !twoLines) { SendOrStop(state) }
            }
            // The chip row (Agent + Models) is ALWAYS composed, in both
            // layouts: hiding it behind focus/draft state made it vanish on
            // fresh sessions until the keyboard opened. Only the Models
            // chip's own × clears its overrides; focus changes never hide it.
            // In the single-line layout the buttons live in the field row
            // above, so this row carries only the chips.
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 2.dp)) {
                if (twoLines) {
                    PlusButton(onShowPlus)
                    SlashButton(onOpenSlash)
                }
                AgentChip(state, onShowAgent)
                NextTurnChip(state, conversationId, onShowNextTurn)
                Spacer(Modifier.weight(1f))
                if (twoLines) {
                    MicButton(state, voice, onRequestMic, holdSession)
                    SendOrStop(state)
                }
            }
        }
    }
}

@Composable
private fun ComposerField(
    state: ChatState,
    placeholder: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    composerValue: TextFieldValue? = null,
    onComposerValue: (TextFieldValue) -> Unit = {},
    onDismissSlash: () -> Unit = {},
    /** IMP-167: Tab (forward) / Shift-Tab (backward) jump to the next/prev inline `{{blank}}`. */
    onJumpBlank: (forward: Boolean) -> Unit = {},
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    // IMP-081: Enter-to-send opt-in (default off = newline). Read per key
    // press from the cached SettingsPrefs snapshot, so flipping the switch in
    // Developer options applies without recreating the composer.
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(state.focused) { if (state.focused) keyboard?.show() }
    Box(modifier) {
    BasicTextField(
        value = composerValue ?: TextFieldValue(state.draft, TextRange(state.draft.length)),
        onValueChange = {
            onComposerValue(it)
            state.draft = it.text
        },
        modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 8.dp)
            .testTag("chat/composer")
            .semantics { stateDescription = "Message input" }
            .focusRequester(focusRequester)
            .onFocusChanged { state.focused = it.isFocused }
            // IMP-061: hardware-keyboard shortcuts — Ctrl+Enter sends,
            // Esc drops focus (and the IME with it).
            // IMP-167: while the slash palette is open, Esc dismisses only
            // the palette; a second Esc (palette already shut) drops focus.
            // IMP-167: Tab / Shift-Tab jump between inline {{blank}} markers
            // in the draft (selecting the whole marker); with no blank in
            // that direction jumpToBlank is a no-op but the key is still
            // consumed, so no tab character is inserted.
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                when {
                    event.key == Key.Tab -> {
                        onJumpBlank(!event.isShiftPressed)
                        true
                    }
                    event.key == Key.Escape -> {
                        val paletteOpen = SlashQuery.parse(state.draft) != null
                        if (paletteOpen) {
                            onDismissSlash()
                            true
                        } else {
                            keyboard?.hide()
                            false
                        }
                    }
                    event.isCtrlPressed && event.key == Key.Enter -> {
                        if (state.draft.isNotBlank()) state.send()
                        true
                    }
                    // IMP-081: plain Enter sends only when the pref is on.
                    event.key == Key.Enter && com.example.shiina.settings.SettingsPrefs.getEnterToSend(context) -> {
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

/** IMP-167: the small "/ " button beside "+": opens the slash palette. */
@Composable
private fun SlashButton(onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Box(
        modifier = Modifier.size(40.dp).clip(CircleShape)
            .testTag("chat/slash-button")
            .semantics { role = Role.Button; stateDescription = "Prompt templates and commands" }
            .clickable(role = Role.Button) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text("/", style = ShiinaType.Body, color = c.ink)
    }
}

@Composable
private fun PlusButton(onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Box(
        modifier = Modifier.size(40.dp).clip(CircleShape)
            .testTag("chat/attach")
            .semantics { role = Role.Button; stateDescription = "Add attachment" }
            .clickable(role = Role.Button) { onClick() },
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
 * IMP-090: when Speech input is Off the mic is disabled outright (no
 * session starts, icon dims) instead of the hold silently doing nothing.
 */
@Composable
private fun MicButton(
    state: ChatState,
    voice: VoiceInputController,
    onRequestMic: () -> Unit,
    holdSession: androidx.compose.runtime.MutableState<com.example.shiina.voice.VoiceSource.Session?>? = null,
) {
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
    // IMP-090: Speech input = Off disables the mic. Read fresh at
    // composition (the choice is a prefs read; returning to chat after
    // changing it in Speech input recomposes this button).
    val micDisabled = com.example.shiina.voice.VoiceSource.isMicDisabled(context)
    Box(
        modifier = Modifier.size(40.dp).clip(CircleShape)
            .testTag("chat/mic")
            .semantics { stateDescription = when { micDisabled -> "Voice input is off"; state.holding -> "Hold to talk, listening — drag up to send, down to cancel"; else -> "Hold to talk" } }
            .pointerInput(micDisabled) {
                if (micDisabled) return@pointerInput
                val sendThresholdPx = 80.dp.toPx()
                var dragY = 0f
                var started = false
                detectDragGesturesAfterLongPress(
                    onDragStart = {
                        dragY = 0f
                        started = false
                        if (currentState.handsFree) {
                            // IMP-177: hands-free already owns the microphone;
                            // hold-to-talk is off until the mode is stopped.
                        } else if (currentVoice.needsPermission()) {
                            // IMP-081: ask only — never start a hold whose finger
                            // may already be up; the grant shows the hold-again note.
                            currentRequest()
                        } else {
                            routedFinal = ""
                            val session = com.example.shiina.voice.VoiceSource.session(
                                context, currentVoice,
                                onFinal = { routedFinal = it },
                            )
                            routedSession = session
                            holdSession?.value = session
                            started = true
                            // IMP-081: raise the ListeningCard only after the
                            // session really started, so a failed start cannot
                            // leave the card up with no recognizer behind it.
                            if (runCatching { session.start() }.isSuccess) {
                                currentState.holding = true
                            } else {
                                runCatching { session.cancel() }
                                routedSession = null
                                holdSession?.value = null
                                started = false
                            }
                        }
                    },
                    onDragEnd = {
                        val s = currentState
                        val v = currentVoice
                        if (started) {
                            val live = holdSession?.value ?: routedSession
                            val heard = (routedFinal.ifBlank { v.state.value.finalText.ifBlank { v.state.value.partialText } }).trim()
                            // IMP-081: the ListeningCard's Cancel/Send already
                            // ended this session (its holdSession slot is
                            // cleared) — drop the leftover session and never
                            // re-draft or re-send the words it carried.
                            if (holdSession != null && holdSession.value == null) {
                                runCatching { routedSession?.cancel() }
                                s.holding = false
                            } else when {
dragY <= -sendThresholdPx && heard.isNotBlank() -> {
                                    runCatching { live?.stop() }
                                    s.draft = heard
                                    s.holding = false
                                    s.send()
                                }
                                dragY > 0f -> {
                                    runCatching { live?.cancel() }
                                    s.holding = false
                                }
                                else -> {
                                    if (heard.isNotBlank()) s.draft = heard
                                    runCatching { live?.stop() }
                                    s.holding = false
                                }
                            }
                            routedSession = null
                            holdSession?.value = null
                        }
                        started = false
                    },
                    onDragCancel = {
                        if (started) {
                            runCatching { (holdSession?.value ?: routedSession)?.cancel() }
                            routedSession = null
                            holdSession?.value = null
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
    ) { Icon(ShiinaIcons.Waveform, contentDescription = if (micDisabled) "Voice input is off" else "Hold to talk", tint = if (micDisabled) c.ink3 else c.ink, modifier = Modifier.size(22.dp)) }
}

@Composable
private fun SendOrStop(state: ChatState) {
    val c = LocalShiinaColors.current
    val busyStop = state.working && !state.canSend
    if (busyStop) {
        Box(
            modifier = Modifier.size(48.dp).clip(CircleShape)
                .testTag("chat/stop")
                .semantics { role = Role.Button; stateDescription = "Stop" }
                .clickable(role = Role.Button) { state.stop() },
            contentAlignment = Alignment.Center,
        ) { Icon(ShiinaIcons.Stop, contentDescription = "Stop", tint = c.ink, modifier = Modifier.size(26.dp)) }
    } else {
        val enabled = state.canSend
        Box(
            modifier = Modifier.size(48.dp).clip(CircleShape)
                .testTag("chat/send")
                .semantics { role = Role.Button; stateDescription = if (enabled) "Send" else "Send, disabled" }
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

/**
 * Session-agent chip beside [NextTurnChip]: names who answers this
 * conversation (Shiina by default, or the bound worker). Tapping opens
 * [SessionAgentSheet]; picking binds/unbinds via [ChatState.setBoundWorker].
 */
@Composable
private fun AgentChip(state: ChatState, onShowAgent: () -> Unit) {
    val c = LocalShiinaColors.current
    val bound = state.boundWorker
    val label = "Agent: ${bound?.name?.ifBlank { "Worker" } ?: "Shiina"}"
    Surface(
        color = if (bound != null) c.accent.copy(alpha = 0.16f) else c.neutralSoft,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.padding(start = 4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 8.dp, end = 8.dp).height(28.dp)
                .clickable(role = androidx.compose.ui.semantics.Role.Button) { onShowAgent() },
        ) {
            Text("◎", style = ShiinaType.Hint, color = if (bound != null) c.accent else c.ink2)
            Spacer(Modifier.width(4.dp))
            Text(
                label, style = ShiinaType.Hint, color = if (bound != null) c.ink else c.ink2,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 120.dp),
            )
            Spacer(Modifier.width(2.dp))
            Text("▾", style = ShiinaType.Hint, color = c.ink2)
        }
    }
}

/**
 * Session-agent picker: Shiina (front desk) or one persistent worker
 * answers this conversation until changed. Picking a worker is the
 * user's go-ahead for this session (no per-send ask); "New worker…"
 * creates one with name + when-to-use-it and binds it immediately.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionAgentSheet(
    workers: List<Worker>,
    boundWorkerId: String?,
    onDismiss: () -> Unit,
    onPickShiina: () -> Unit,
    onPickWorker: (Worker) -> Unit,
    onCreateWorker: (name: String, description: String) -> Unit,
) {
    val c = LocalShiinaColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    var creating by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newDesc by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = c.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text("Session agent", style = ShiinaType.Title, color = c.ink)
            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                    .clickable(role = androidx.compose.ui.semantics.Role.Button) { onPickShiina() }
                    .padding(vertical = 12.dp, horizontal = 4.dp),
            ) {
                Text("✦", style = ShiinaType.Body, color = c.ink2)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Shiina", style = ShiinaType.Body, color = c.ink)
                    Text("Front desk — normal chat (default)", style = ShiinaType.Caption, color = c.ink3)
                }
                if (boundWorkerId == null) Text("✓", style = ShiinaType.Body, color = c.accent)
            }
            workers.forEach { worker ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .clickable(role = androidx.compose.ui.semantics.Role.Button) { onPickWorker(worker) }
                        .padding(vertical = 12.dp, horizontal = 4.dp),
                ) {
                    Text("⌘", style = ShiinaType.Body, color = c.ink2)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(worker.name.ifBlank { "Worker" }, style = ShiinaType.Body, color = c.ink)
                        val sub = worker.description.trim()
                        if (sub.isNotBlank()) {
                            Text(sub, style = ShiinaType.Caption, color = c.ink3, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (boundWorkerId == worker.id) {
                        Text("✓", style = ShiinaType.Body, color = c.accent)
                    } else {
                        Text("›", style = ShiinaType.Body, color = c.ink3)
                    }
                }
            }
            if (boundWorkerId != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .clickable(role = androidx.compose.ui.semantics.Role.Button) { onPickShiina() }
                        .padding(vertical = 12.dp, horizontal = 4.dp),
                ) {
                    Text("Turn off agent — back to Shiina", style = ShiinaType.Body, color = c.bad)
                }
            }
            if (!creating) {
                TextButton(onClick = { creating = true }) {
                    Text("New worker…", color = c.accent)
                }
            } else {
                BasicTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    textStyle = ShiinaType.Body.copy(color = c.ink),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(vertical = 8.dp),
                    decorationBox = { inner ->
                        Box {
                            if (newName.isEmpty()) Text("Worker name", style = ShiinaType.Body, color = c.ink3)
                            inner()
                        }
                    },
                )
                BasicTextField(
                    value = newDesc,
                    onValueChange = { newDesc = it },
                    textStyle = ShiinaType.Body.copy(color = c.ink),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(vertical = 8.dp),
                    decorationBox = { inner ->
                        Box {
                            if (newDesc.isEmpty()) Text("When to use it (e.g. use when coding the Shiina app)", style = ShiinaType.Body, color = c.ink3)
                            inner()
                        }
                    },
                )
                TextButton(
                    onClick = { onCreateWorker(newName.trim().ifBlank { "Worker" }, newDesc.trim()) },
                    enabled = newName.isNotBlank(),
                ) {
                    Text("Create and use", color = c.accent)
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

/**
 * Checklist #7 (+ entry-point fix): the one next-turn chip. Always visible
 * so a default chat can still set its first model/effort/context; with no
 * overrides it reads "Next turn · defaults" and only opens the sheet.
 * With overrides it shows them and its × resets this chat to defaults —
 * the same writes the old per-chip resets made ([ChatModelChoice.save] null
 * for the model).
 */
@Composable
private fun NextTurnChip(
    state: ChatState,
    conversationId: String,
    onShowNextTurn: () -> Unit,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val hasOverride = state.chatModel != null || state.thinkingEffort != null || state.contextWindowOverride != null
    val label = listOfNotNull(
        state.chatModel,
        state.thinkingEffort?.let { thinkingEffortLabel(it).lowercase() },
        state.contextWindowOverride?.let { contextWindowLabel(it, 0) },
    ).joinToString(" · ").ifBlank { "Next turn · defaults" }
    Surface(color = c.neutralSoft, shape = RoundedCornerShape(14.dp), modifier = Modifier.padding(start = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 8.dp, end = 2.dp).height(28.dp)) {
            Text("✦", style = ShiinaType.Hint, color = c.ink2)
            Spacer(Modifier.width(4.dp))
            Text(
                label, style = ShiinaType.Hint, color = c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 104.dp)
                    .clickable(role = androidx.compose.ui.semantics.Role.Button) { onShowNextTurn() },
            )
            if (hasOverride) {
                Box(
                    Modifier.size(48.dp).clip(CircleShape)
                        .clickable(role = androidx.compose.ui.semantics.Role.Button) {
                            state.chatModel = null
                            ChatModelChoice.save(context, conversationId, null)
                            state.thinkingEffort = null
                            state.contextWindowOverride = null
                            ChatContextChoice.save(context, conversationId, null)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(ShiinaIcons.Close, contentDescription = "Reset next-turn settings", tint = c.ink2, modifier = Modifier.size(14.dp))
                }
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
    /** IMP-192: older clipboard copies (newest first); tapping one appends it to the draft. */
    clipboardHistory: List<String> = emptyList(),
    /** IMP-192: quick-ask in one tap (instruction + [text] sent together). */
    onQuickAsk: (String, String) -> Unit = { _, _ -> },
    /** IMP-192: append a history entry to the typed draft (keeps existing text). */
    onPasteHistory: (String) -> Unit = {},
    /** IMP-192: wipe the whole clipboard history. */
    onClearHistory: () -> Unit = {},
    /** IMP-192: remove one history entry by newest-first position. */
    onRemoveHistoryEntry: (Int) -> Unit = {},
    /** IMP-192: remember the live clipboard copy without pasting it. */
    onSaveClipboardToHistory: (String) -> Unit = {},
    /** IMP-192: send a ready-made prompt about the pending attachments. */
    onAskAboutAttachments: (String) -> Unit = {},
    /** IMP-192: attach the live clipboard image (sheet stays open so "Describe" can follow). */
    onAttachClipboardImage: (PickedFile) -> Unit = {},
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
    // IMP-167: prompt templates sub-page (create/edit/delete + insert).
    var showTemplates167 by remember { mutableStateOf(false) }
    var templatesTick167 by remember { mutableStateOf(0) }
    val promptTemplates167 = remember(context, templatesTick167) {
        runCatching { PromptTemplates.load(context) }.getOrDefault(emptyList())
    }
    val templatesLabel167 = when (promptTemplates167.size) {
        0 -> "None yet"
        1 -> "1 template"
        else -> "${promptTemplates167.size} templates"
    }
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
        if (showTemplates167) {
            PromptTemplatesSheet(onDismiss = onDismiss)
        } else if (showPhotos) {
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
            // IMP-192: smart quick-ask chips + clipboard history, above the rows.
            // Source priority: the live clipboard (just copied) beats the newest
            // history entry, so chips always act on what the user just copied.
            // IMP-008: the live clip is read in a Main-bound LaunchedEffect,
            // not inline in composition — the system clipboard can only be
            // read while the app has focus on its own thread, so it stays on
            // Main, but it no longer blocks the sheet's first composition;
            // until it lands the quick-ask source is just the newest history
            // entry (never an invented clip). The history list itself is
            // loaded on Dispatchers.IO by ChatScreen.
            var liveClip by remember { mutableStateOf<String?>(null) }
            var liveClipImageUri by remember { mutableStateOf<Uri?>(null) }
            LaunchedEffect(Unit) {
                liveClip = runCatching { ClipboardReader.text(context) }.getOrNull()
                liveClipImageUri = runCatching { ClipboardReader.imageUri(context) }.getOrNull()
            }
            val quickAskSource = liveClip ?: clipboardHistory.firstOrNull()
            // IMP-192: live clipboard preview card — snippet (text) or a real
            // thumbnail (image), so the user sees what a chip will send before
            // tapping. The image card's single action attaches it (sheet
            // stays open for the attachment chips below).
            if (!quickAskSource.isNullOrBlank() || liveClipImageUri != null) {
                Surface(
                    color = c.fill, shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                ) {
                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        val imageUri = liveClipImageUri
                        if (imageUri != null) {
                            AttachmentThumb(imageUri, 40.dp)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Clipboard image", style = ShiinaType.Caption, color = c.ink, maxLines = 1)
                                if (!quickAskSource.isNullOrBlank()) {
                                    Text(
                                        QuickAsk.preview(quickAskSource),
                                        style = ShiinaType.Micro, color = c.ink3, maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Text(
                                "Attach",
                                style = ShiinaType.Caption, color = c.accent,
                                modifier = Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button) {
                                    val mime = runCatching { context.contentResolver.getType(imageUri) }
                                        .getOrNull()?.takeIf { it.isNotBlank() }
                                        ?: AttachmentNames.mimeFromName(imageUri.toString())
                                        ?: "image/*"
                                    val picked = PickedFile(
                                        uri = imageUri,
                                        name = AttachmentNames.nameFromUri(imageUri.toString()) ?: "Clipboard image",
                                        mime = mime,
                                        sizeBytes = null,
                                    )
                                    onAttachClipboardImage(picked)
                                }.padding(horizontal = 8.dp, vertical = 8.dp),
                            )
                        } else {
                            Text(
                                QuickAsk.preview(quickAskSource.orEmpty()),
                                style = ShiinaType.Caption, color = c.ink2, maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
            if (!quickAskSource.isNullOrBlank()) {
                Text("Quick ask:", style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(top = 10.dp))
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (chip in QuickAsk.chips(quickAskSource)) {
                        Surface(color = c.accentSoft, shape = RoundedCornerShape(50)) {
                            Text(
                                chip.label,
                                style = ShiinaType.Caption,
                                color = c.accent,
                                modifier = Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button) {
                                    onDismiss()
                                    onQuickAsk(chip.instruction, quickAskSource)
                                }.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
                if (ClipboardHistory.isSafeToRemember(quickAskSource) && quickAskSource !in clipboardHistory) {
                    Text(
                        "Save this copy to clipboard history",
                        style = ShiinaType.Caption, color = c.accent,
                        modifier = Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button) {
                            onSaveClipboardToHistory(quickAskSource)
                        }.padding(horizontal = 4.dp, vertical = 8.dp),
                    )
                }
            }
            if (clipboardHistory.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Clipboard history:", style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.weight(1f))
                    Text(
                        "Clear all",
                        style = ShiinaType.Caption, color = c.accent,
                        modifier = Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button) { onClearHistory() }.padding(horizontal = 4.dp, vertical = 8.dp),
                    )
                }
                clipboardHistory.take(5).forEachIndexed { index, entry ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            entry.replace("\n", " ").take(80),
                            style = ShiinaType.Caption, color = c.ink2,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                                .clickable(role = androidx.compose.ui.semantics.Role.Button) { onDismiss(); onPasteHistory(entry) }
                                .padding(horizontal = 4.dp, vertical = 8.dp),
                        )
                        Icon(
                            ShiinaIcons.Close, contentDescription = "Remove from clipboard history",
                            tint = c.ink3, modifier = Modifier.size(16.dp)
                                .clickable(role = androidx.compose.ui.semantics.Role.Button) { onRemoveHistoryEntry(index) }
                                .padding(4.dp),
                        )
                    }
                }
            }
            if (state.attachments.isNotEmpty()) {
                val names = state.attachments.joinToString(", ") { it.name }
                Text("Quick ask about attachments:", style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(top = 10.dp))
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (label in listOf("Describe", "Summarize", "Extract text")) {
                        Surface(color = c.accentSoft, shape = RoundedCornerShape(50)) {
                            Text(
                                label,
                                style = ShiinaType.Caption, color = c.accent,
                                modifier = Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button) {
                                    onDismiss()
                                    onAskAboutAttachments("$label these attachments: $names")
                                }.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Surface(color = c.surface, shape = RoundedCornerShape(16.dp), border = androidx.compose.foundation.BorderStroke(0.5.dp, c.edge)) {
                Column {
                    // Checklist #7: model / thinking effort / context window moved to the
                    // one Next-turn sheet (the composer's ✦ chip); the + sheet is attachments only.
                    PlusRowImage(ShiinaIcons.Cube, "Skills", skillLabel) { onDismiss(); onOpenSkills() }
                    PlusRowImage(ShiinaIcons.FolderPlus, "Grant folder", grantedFolderLabel) { onDismiss(); onGrantFolder() }
                    PlusRowImage(ShiinaIcons.Star, "Saved tasks", if (savedTasks.isEmpty()) "None yet" else "${savedTasks.size}") { showSavedTasks = true }
                    PlusRowImage(ShiinaIcons.Doc, "Prompt templates", templatesLabel167) { showTemplates167 = true }
                    PlusRowImage(
                        ShiinaIcons.Waveform,
                        "Hands-free dictation",
                        when {
                            !state.handsFree -> "Off"
                            com.example.shiina.voice.SileroVadLocator.availability(context) is
                                com.example.shiina.voice.VadAvailability.Silero -> "On (Silero)"
                            else -> "On (energy detection)"
                        },
                    ) { state.updateHandsFree(!state.handsFree) }
                    // IMP-177: barge-in toggle — talking over a reply stops
                    // it when hands-free is on. Read fresh from prefs on
                    // every sheet open (the persisted switch is the single
                    // source shared with Capsule/Voice Call).
                    val bargeInOn = remember { com.example.shiina.voice.VoicePrefs.getBargeIn(context) }
                    PlusRowImage(
                        ShiinaIcons.Waveform,
                        "Barge-in",
                        if (bargeInOn) "On" else "Off",
                    ) {
                        com.example.shiina.voice.VoicePrefs.setBargeIn(context, !bargeInOn)
                        onDismiss()
                    }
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

/** One selectable model: the id the provider really saved, its provider tag (kept for callers), and its declared context window (0 = unknown). */
data class ModelOption(val model: String, val provider: String, val contextTokens: Int = 0)

/** One configured provider in the modular picker: display name + its models (name + context window only). */
data class ProviderOption(val name: String, val models: List<ModelOption>)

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
    fun effortFor(context: Context, role: com.example.shiina.core.model.ModelRole): String? =
        storedEffortFor(context, role)
            ?: if (role == com.example.shiina.core.model.ModelRole.Main) globalEffort(context) else null

    /**
     * The per-role stored effort only, WITHOUT the global-effort fallback
     * [effortFor] applies to Main (IMP-162): preset apply/replacement and
     * `isActive` compare against the stored per-role values, so a preset
     * that leaves Main unspecified clears the role instead of inheriting
     * whatever global effort happens to be set.
     */
    fun storedEffortFor(context: Context, role: com.example.shiina.core.model.ModelRole): String? =
        prefs(context).getString("effort_${role.name.lowercase()}", null)
            ?.takeIf { it.isNotBlank() && it in EFFORT_LEVELS }

    fun setEffortFor(context: Context, role: com.example.shiina.core.model.ModelRole, effort: String?) {
        val key = "effort_${role.name.lowercase()}"
        val editor = prefs(context).edit()
        if (effort.isNullOrBlank() || effort !in EFFORT_LEVELS) editor.remove(key) else editor.putString(key, effort)
        editor.apply()
    }

    /**
     * All of [writes] in ONE editor transaction (IMP-162): a preset
     * applies its per-role efforts as a single replacement instead of
     * one apply per role, so no intermediate half-preset state lands.
     * Null/blank/unknown levels clear that role, exactly as
     * [setEffortFor].
     */
    fun setEffortsFor(context: Context, writes: Map<com.example.shiina.core.model.ModelRole, String?>) {
        if (writes.isEmpty()) return
        val editor = prefs(context).edit()
        writes.forEach { (role, effort) ->
            val key = "effort_${role.name.lowercase()}"
            if (effort.isNullOrBlank() || effort !in EFFORT_LEVELS) editor.remove(key) else editor.putString(key, effort)
        }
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

/** The thinking-effort levels the redesigned sheet offers, in order (no Off/Default rows). */
val sheetEffortLevels: List<String> = listOf("minimal", "low", "medium", "high", "xhigh", "max")

/** Which step of the modular sheet is showing. */
enum class NextTurnStep { Providers, Models, Effort }

/**
 * Step transitions for the modular sheet (pure, JVM-tested): tapping a
 * provider opens its models; tapping a model picks it and opens the
 * effort popup; any other step stays.
 */
fun nextTurnStepAfterProviderPick(step: NextTurnStep): NextTurnStep = NextTurnStep.Models

fun nextTurnStepAfterModelPick(step: NextTurnStep): NextTurnStep = NextTurnStep.Effort

/**
 * Modular model-picker sheet, top to bottom:
 * 1. "Add provider" button (opens Settings › Model via [onMoreModels]),
 *    then the configured providers list (e.g. NVIDIA, Free); Default
 *    stays on top for main-model chats.
 * 2. Tapping a provider shows only that provider's models (name + context).
 * 3. Tapping a model picks it and opens a small reasoning-effort popup
 *    ([ReasoningEffortPopup]: Minimal/Low/Medium/High/XHigh/Max); picking
 *    one applies it and dismisses the sheet. Writes unchanged:
 *    [ChatModelChoice] for the model, `ChatState.thinkingEffort` for effort.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NextTurnSheet(
    state: ChatState,
    defaultModel: String?,
    options: List<ProviderOption>,
    thinkingLevels: List<String>,
    thinkingFromProvider: Boolean,
    globalEffort: String?,
    modelTokens: Int,
    onPickModel: (String?) -> Unit,
    onPickEffort: (String?) -> Unit,
    onPickContext: (Int?) -> Unit,
    onMoreModels: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalShiinaColors.current
    val sheetState = rememberModalBottomSheetState()
    var step by remember { mutableStateOf(NextTurnStep.Providers) }
    var openedProvider by remember { mutableStateOf<ProviderOption?>(null) }
    var effortPopupFor by remember { mutableStateOf<String?>(null) }
    val chosenEffort = state.thinkingEffort
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = c.surface) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 640.dp).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            when (step) {
                NextTurnStep.Providers -> {
                    Text("Model", style = ShiinaType.Title, color = c.ink)
                    Spacer(Modifier.height(12.dp))
                    Surface(color = c.surface, shape = RoundedCornerShape(16.dp), border = androidx.compose.foundation.BorderStroke(0.5.dp, c.edge)) {
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable { onDismiss(); onMoreModels() }
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("+ Add provider", style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
                                Text("›", style = ShiinaType.Caption, color = c.ink3)
                            }
                            Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(0.5.dp).background(c.hair))
                            RadioRow("Default", null, selected = state.chatModel == null) {
                                onPickModel(null)
                                effortPopupFor = defaultModel
                                step = nextTurnStepAfterModelPick(step)
                            }
                            options.forEach { provider ->
                                Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(0.5.dp).background(c.hair))
                                Row(
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        openedProvider = provider
                                        step = nextTurnStepAfterProviderPick(step)
                                    }.padding(horizontal = 16.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(provider.name, style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
                                    Text("${provider.models.size}", style = ShiinaType.Caption, color = c.ink3)
                                    Spacer(Modifier.width(4.dp))
                                    Text("›", style = ShiinaType.Caption, color = c.ink3)
                                }
                            }
                            if (options.isEmpty()) {
                                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                                    Text("No providers configured", style = ShiinaType.Body, color = c.ink)
                                }
                            }
                        }
                    }
                }
                NextTurnStep.Models -> {
                    val provider = openedProvider
                    if (provider == null) {
                        Text("Model", style = ShiinaType.Title, color = c.ink)
                    } else {
                        Text(provider.name, style = ShiinaType.Title, color = c.ink)
                        Spacer(Modifier.height(12.dp))
                        Surface(color = c.surface, shape = RoundedCornerShape(16.dp), border = androidx.compose.foundation.BorderStroke(0.5.dp, c.edge)) {
                            Column {
                                provider.models.forEachIndexed { idx, option ->
                                    RadioRow(
                                        option.model,
                                        contextWindowShortLabel(option.contextTokens),
                                        selected = state.chatModel == option.model,
                                        first = idx == 0,
                                    ) {
                                        onPickModel(option.model)
                                        effortPopupFor = option.model
                                        step = nextTurnStepAfterModelPick(step)
                                    }
                                }
                            }
                        }
                    }
                }
                NextTurnStep.Effort -> {
                    Text(effortPopupFor ?: state.chatModel ?: "Default", style = ShiinaType.Title, color = c.ink)
                    Spacer(Modifier.height(12.dp))
                    Surface(color = c.surface, shape = RoundedCornerShape(16.dp), border = androidx.compose.foundation.BorderStroke(0.5.dp, c.edge)) {
                        Column {
                            sheetEffortLevels.forEachIndexed { idx, level ->
                                RadioRow(
                                    thinkingEffortLabel(level),
                                    null,
                                    selected = chosenEffort == level,
                                    first = idx == 0,
                                ) {
                                    onPickEffort(level)
                                    onDismiss()
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    val popupModel = effortPopupFor
    if (step == NextTurnStep.Effort && popupModel != null) {
        ReasoningEffortPopup(
            model = popupModel,
            selected = chosenEffort,
            onPick = { level ->
                onPickEffort(level)
                effortPopupFor = null
                onDismiss()
            },
            onDismiss = { onDismiss() },
        )
    }
}

/**
 * Reasoning-effort popup shown when a model is picked in the modular
 * picker: a small dialog with Minimal/Low/Medium/High/XHigh/Max only.
 * Picking a level applies it (host dismisses the sheet); tapping outside
 * or Cancel dismisses without changing the effort.
 */
@Composable
fun ReasoningEffortPopup(
    model: String,
    selected: String?,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalShiinaColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = { Text(model, style = ShiinaType.Title, color = c.ink) },
        text = {
            Column {
                sheetEffortLevels.forEachIndexed { idx, level ->
                    RadioRow(
                        thinkingEffortLabel(level),
                        null,
                        selected = selected == level,
                        first = idx == 0,
                    ) { onPick(level) }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = c.ink3) }
        },
    )
}

/** Human label for a thinking effort id (Shiina `reasoningLabel` English values). */
fun thinkingEffortLabel(effort: String?): String = when (effort) {
    null -> "Default"
    "none" -> "Off"
    "minimal" -> "Minimal"
    "low" -> "Low"
    "medium" -> "Medium"
    "high" -> "High"
    "xhigh" -> "XHigh"
    "max" -> "Max"
    else -> effort
}

/**
 * Short context-window label for one model row in the clean list: "200k",
 * "128k", "1M" — or null when unknown (row shows the name only).
 */
fun contextWindowShortLabel(tokens: Int): String? = when {
    tokens <= 0 -> null
    tokens % 1_000_000 == 0 -> "${tokens / 1_000_000}M"
    tokens % 1000 == 0 -> "${tokens / 1000}k"
    else -> "$tokens"
}
