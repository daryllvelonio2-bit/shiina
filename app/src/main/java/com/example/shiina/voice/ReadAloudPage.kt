package com.example.shiina.voice

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.launch

/**
 * Read aloud (M19, ported from the upstream read-aloud page).
 *
 * The page is one radio list, like the image/video/speech pages:
 * - Off at the top (the `read_aloud_target` master switch: no read-aloud in
 *   chat, no reader here); the "Read every answer aloud" auto-read switch is
 *   a separate `auto_read_replies` preference that never hides this picker
 *   (IMP-058);
 * - "This phone": the system speech engine, with its engine, voice and rate
 *   rows hanging under the selected row, plus "try";
 * - one group per saved text-to-speech provider, each with its own voice name,
 *   rate and try;
 * - "Add provider" opens the voice-services page (that is where a service with
 *   an endpoint, model and key is added), and "When to read" holds the
 *   auto-read switch.
 *
 * There is no character cap: the reply is cut into sentences at synthesis
 * time, and the next segment is synthesised while the current one plays
 * ([ReadAloudPlayer]); the streaming and save-audio toggles of the old build
 * do not exist. The text block at the bottom reads whatever the user typed
 * with Play / Pause / Stop, so the page shows the full text and its controls.
 */
@Composable
fun ReadAloudRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val appContext = context.applicationContext
    val scope = rememberCoroutineScope()

    // IMP-058: one TtsEngine, owned by the shared controller. This page used
    // to construct a second private engine, so its state (speaking/ready)
    // never reflected reads started through the controller and Stop stayed
    // disabled while speaking. Observe the controller's engine directly;
    // engine list/voices/voice params go through it too.
    // M34: borrow the app-wide media holder's controller instead of
    // owning a private one: leaving this page stops playback but must
    // not shut down the shared instance chat and calls depend on.
    val controller = remember { ReadAloudHolder.controller(appContext) }
    DisposableEffect(controller) { onDispose { controller.stop() } }
    val playback by controller.playback.collectAsState()
    val progress by controller.progress.collectAsState()
    val readError by controller.error.collectAsState()
    val engineState by controller.engineState.collectAsState()
    val speaking by controller.speaking.collectAsState()

    var tick by remember { mutableStateOf(0) }
    var showEngines by remember { mutableStateOf(false) }
    var showVoices by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<VoiceServiceEntry?>(null) }
    var showForm by remember { mutableStateOf(false) }
    // IMP-073: system Back closes the inline sub-pages instead of popping this page.
    androidx.activity.compose.BackHandler(enabled = showForm || showEngines || showVoices) {
        when {
            showForm -> showForm = false
            showEngines -> showEngines = false
            else -> showVoices = false
        }
    }
    var editingIsNew by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var readText by remember { mutableStateOf("This is a read-aloud sample.") }

    // IMP-058: `off` is purely the read-aloud target (the master switch).
    // Auto-read (`auto_read_replies`) is a separate preference read below;
    // toggling it never changes `off`, so the picker stays visible.
    val target = remember(tick) { VoicePrefs.getReadAloudTarget(appContext) }
    val off = target == VoicePrefs.READ_ALOUD_OFF
    val voice = remember(tick) { VoicePrefs.getVoiceName(appContext) }
    var rate by remember(tick) { mutableStateOf(VoicePrefs.getRate(appContext)) }
    val engines = remember(tick) { controller.installedEngines() }
    val chosenEngine = remember(tick) { SettingsPrefs.getTtsEngine(appContext) }
    val services = remember(tick) { VoicePrefs.loadCustomServices(appContext) }
        .filter { it.kind == VoicePrefs.CustomVoiceService.TEXT_TO_SPEECH }

    // Picking a voice changes only the target (IMP-058); auto-read keeps
    // whatever the "Read every answer aloud" switch holds.
    fun selectSystem() {
        VoicePrefs.setReadAloudTarget(appContext, VoicePrefs.READ_ALOUD_SYSTEM)
        status = null
        tick++
    }

    fun selectService(id: String) {
        VoicePrefs.setReadAloudTarget(appContext, VoicePrefs.readAloudServiceTarget(id))
        status = null
        tick++
    }

    fun readNow(onDone: (String?) -> Unit = {}) {
        if (readText.isBlank()) return
        status = "Reading..."
        scope.launch { onDone(controller.read(readText)) }
    }

    PlainPage(title = "Read aloud", onBack = onBack) {
        Text(
            "Pick the voice that reads replies. Off keeps read-aloud out of chat entirely. A provider is read in sentences: the next one is synthesized while the current one plays. There is no character limit, and no streaming or save-audio switch.",
            style = ShiinaType.Caption, color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )

        GroupCard {
            RadioRow(
                title = "Off",
                subtitle = "Replies are not read out, and the reader below stays inactive.",
                selected = off,
                plain = true,
                first = true,
                onClick = {
                    controller.stop()
                    VoicePrefs.setReadAloudTarget(appContext, VoicePrefs.READ_ALOUD_OFF)
                    status = null
                    tick++
                },
            )
        }

        GroupLabel("This phone")
        GroupCard {
            RadioRow(
                title = "System speech (this phone)",
                subtitle = engineState.error
                    ?: "Offline \u00b7 Free \u00b7 ${chosenEngine ?: "system default engine"}",
                selected = !off && target == VoicePrefs.READ_ALOUD_SYSTEM,
                enabled = engines.isNotEmpty(),
                plain = true,
                first = true,
                onClick = { controller.stop(); selectSystem() },
            )
            if (!off && target == VoicePrefs.READ_ALOUD_SYSTEM) {
                ListRow(
                    title = "Engine",
                    subtitle = chosenEngine ?: "System default",
                    showIcon = false,
                    chevron = false,
                    value = when {
                        engines.isEmpty() -> "None"
                        engineState.ready -> "Ready"
                        else -> "Not started"
                    },
                ) { showEngines = true }
                ListRow(
                    title = "Voice",
                    subtitle = "Spoken by the phone's own engine",
                    showIcon = false,
                    chevron = false,
                    value = voice ?: "Engine default",
                ) { showVoices = true }
                SpeedRow(rate = rate, onChange = { rate = it; VoicePrefs.setRate(appContext, it) })
                ListRow(
                    title = "Try this voice",
                    subtitle = "Speaks the text in Read this text with the phone engine",
                    showIcon = false,
                    chevron = false,
                    value = if (speaking || engineState.speaking) "Speaking..." else "Try",
                    onClick = {
                        controller.stop()
                        readNow { failure -> status = failure ?: "Reading the text with the phone engine." }
                    },
                )
            }
        }

        services.forEach { service ->
            val entry = service.toEntry()
            val targetForService = VoicePrefs.readAloudServiceTarget(service.id)
            val selected = !off && target == targetForService
            val usable = service.endpoint.isNotBlank() && service.model.isNotBlank() && service.enabled
            VoiceServicePickerGroup(
                entry = entry,
                groupTitle = service.name.ifBlank { "Unnamed service" },
                pickable = true,
                selected = selected,
                selectable = usable,
                radioTitle = service.model.ifBlank { "No model set" },
                radioSubtitle = listOf(
                    service.endpoint.ifBlank { "No endpoint set" },
                    if (service.enabled) "Paid" else "Paid \u00b7 turned off on the voice-services page",
                ).joinToString(" \u00b7 "),
                radioOnClick = { controller.stop(); selectService(service.id) },
                showTest = selected,
                testTitle = "Try this voice",
                testSubtitle = "Synthesizes the text in Read this text through this service",
                testValue = if (playback is ReadAloudPlayback.Playing) "Playing..." else "Try",
                onTest = {
                    controller.stop()
                    readNow { failure ->
                        status = failure ?: "Read the text through ${service.name.ifBlank { "the provider" }}."
                    }
                },
                trailingRows = {
                    if (selected) {
                        // A saved provider carries its own voice names, so the page takes one as text
                        // rather than inventing a list the service may not accept.
                        var voiceText by remember(target) { mutableStateOf(voice.orEmpty()) }
                        VoiceTextField("Voice name (the provider's own voice)", voiceText, {
                            voiceText = it
                            VoicePrefs.setVoiceName(appContext, it.ifBlank { null })
                        })
                        SpeedRow(rate = rate, onChange = { rate = it; VoicePrefs.setRate(appContext, it) })
                    }
                },
                onEdit = { editing = entry; editingIsNew = false; showForm = true },
                onDelete = {
                    controller.stop()
                    if (VoicePrefs.getReadAloudTarget(appContext) == targetForService) {
                        // Fall back to the phone engine; auto-read is untouched (IMP-058).
                        VoicePrefs.setReadAloudTarget(appContext, VoicePrefs.READ_ALOUD_SYSTEM)
                    }
                    VoicePrefs.deleteCustomService(appContext, service.id)
                    tick++
                    if (editing?.id == service.id) { editing = null; showForm = false }
                },
            )
        }

        VoiceServiceAddRow(
            title = "Add provider",
            subtitle = "A text-to-speech service: endpoint, model, key",
        ) { editing = VoicePrefs.CustomVoiceService(kind = VoicePrefs.CustomVoiceService.TEXT_TO_SPEECH).toEntry(); editingIsNew = true; showForm = true }

        if (showForm) {
            val draft = editing ?: VoicePrefs.CustomVoiceService(kind = VoicePrefs.CustomVoiceService.TEXT_TO_SPEECH).toEntry()
            VoiceServiceEditorForm(
                initial = draft,
                showKind = true,
                showLanguage = false,
                isNew = editingIsNew,
                newLabel = "New provider",
                editLabel = "Edit provider",
                saveTitle = "Save provider",
                saveSubtitle = "Stores the endpoint, model and key on this phone",
                onSave = { saved ->
                    val toSave = when (saved.kind) {
                        VoicePrefs.CustomVoiceService.TEXT_TO_SPEECH -> saved.copy(kind = VoicePrefs.CustomVoiceService.TEXT_TO_SPEECH)
                        else -> saved.copy(kind = VoicePrefs.CustomVoiceService.SPEECH_TO_TEXT)
                    }
                    VoicePrefs.saveCustomService(appContext, toSave.toCustomVoiceService())
                    editing = null
                    showForm = false
                    tick++
                },
                onCancel = { editing = null; showForm = false },
            )
        }

        // IMP-058: auto-read is decoupled from the Off radio — toggling it
        // writes only `auto_read_replies`, never the target, so the voice
        // picker above stays visible with auto-read off. The switch is
        // shown whenever a voice is picked; with Off selected there is no
        // voice to read with, so it stays hidden (target-based, not
        // auto-read-based).
        if (!off) {
            GroupLabel("When to read")
            GroupCard {
                var autoRead by remember(tick) { mutableStateOf(VoicePrefs.getAutoReadReplies(appContext)) }
                ListRow(
                    title = "Read every answer aloud",
                    subtitle = "Speak each settled reply with the voice picked above",
                    first = true,
                    showIcon = false,
                    chevron = false,
                    trailing = {
                        ShiinaSwitch(autoRead, onCheckedChange = { on ->
                            autoRead = on
                            VoicePrefs.setAutoReadReplies(appContext, on)
                            if (!on) controller.stop()
                        })
                    },
                )
            }
        }

        GroupLabel("Read this text")
        GroupCard {
            MultilineVoiceField(readText) { readText = it }
            Text(
                when {
                    playback is ReadAloudPlayback.Playing -> "Playing segment ${progress.index} of ${progress.total}."
                    playback is ReadAloudPlayback.Paused -> "Paused at segment ${progress.index} of ${progress.total}."
                    playback is ReadAloudPlayback.Loading -> "Synthesizing..."
                    speaking || engineState.speaking -> "The phone engine is speaking."
                    else -> "Play reads the whole text above: it is cut into sentences and nothing is truncated."
                },
                style = ShiinaType.Caption, color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            val failure = (playback as? ReadAloudPlayback.Error)?.message ?: readError
            if (failure != null) {
                Text(
                    failure,
                    style = ShiinaType.Caption, color = c.bad,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            if (status != null) {
                Text(
                    status!!,
                    style = ShiinaType.Caption, color = c.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
        }

        val busy = playback is ReadAloudPlayback.Playing || playback is ReadAloudPlayback.Paused ||
            playback is ReadAloudPlayback.Loading
        ShiinaButton(
            text = "Play",
            enabled = !off && readText.isNotBlank() && !busy,
            onClick = { readNow { failure -> status = failure ?: "Reading the text above." } },
            large = false,
        )
        val providerTarget = target != VoicePrefs.READ_ALOUD_SYSTEM
        ShiinaButton(
            text = if (playback is ReadAloudPlayback.Paused) "Resume" else "Pause",
            enabled = providerTarget && busy,
            onClick = {
                when {
                    playback is ReadAloudPlayback.Paused -> { controller.resume(); status = "Resumed." }
                    controller.pause() -> status = "Paused."
                    else -> status = "The phone engine cannot pause; use Stop."
                }
            },
            large = false,
        )
        // IMP-058: Stop follows the shared controller's speaking/playback
        // state (plus the engine's own), so it enables while a system
        // read started through the controller is actually speaking.
        ShiinaButton(
            text = "Stop",
            enabled = busy || speaking || engineState.speaking,
            onClick = { controller.stop(); status = "Stopped." },
            large = false,
        )

        if (showEngines) {
            VoicePickerSheet(
                engines = engines,
                chosen = chosenEngine,
                onPick = { picked ->
                    SettingsPrefs.setTtsEngine(appContext, picked)
                    showEngines = false
                    tick++
                },
                onDismiss = { showEngines = false },
            )
        }
        if (showVoices) {
            val voices = remember(engineState.ready, tick) {
                if (engineState.ready) controller.voices().map { it.name } else emptyList()
            }
            GroupCard {
                RadioRow(
                    title = "Engine default voice",
                    subtitle = "Let the engine pick",
                    selected = voice == null,
                    plain = true,
                    first = true,
                    onClick = {
                        VoicePrefs.setVoiceName(appContext, null)
                        controller.setVoiceParams(null, rate, VoicePrefs.getPitch(appContext))
                        showVoices = false
                        tick++
                    },
                )
                voices.forEach { name ->
                    RadioRow(
                        title = name,
                        selected = voice == name,
                        plain = true,
                        first = false,
                        onClick = {
                            VoicePrefs.setVoiceName(appContext, name)
                            controller.setVoiceParams(name, rate, VoicePrefs.getPitch(appContext))
                            showVoices = false
                            tick++
                        },
                    )
                }
                if (voices.isEmpty()) {
                    Text(
                        "Voices appear after the engine starts (use Try once). Until then the engine's default voice is used.",
                        style = ShiinaType.Caption, color = c.ink3,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
        }
    }
}

/**
 * Rate slider: one persisted rate (M19 speed), shared by the phone engine and
 * every provider.
 */
@Composable
private fun SpeedRow(rate: Float, onChange: (Float) -> Unit) {
    val c = LocalShiinaColors.current
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("Speed: ${"%.2f".format(rate)}\u00d7", style = ShiinaType.Body, color = c.ink)
        Slider(value = rate, onValueChange = onChange, valueRange = 0.25f..4f)
    }
}

/** Multi-line text field for the block the reader speaks. */
@Composable
private fun MultilineVoiceField(value: String, onValueChange: (String) -> Unit) {
    val c = LocalShiinaColors.current
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text("Text to read", style = ShiinaType.Caption, color = c.ink3)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(top = 4.dp),
            textStyle = ShiinaType.Body.copy(color = c.ink),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
        )
    }
}

/** Named screen for M19 (routes to [ReadAloudRoot]). */
@Composable
fun ReadAloudScreen(onBack: () -> Unit) = ReadAloudRoot(onBack)
