package com.example.shiina.voice

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.settings.TtsEngine
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.components.RowValue
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * Voice model / text-to-speech screen (P156) + read-aloud toggle (P157).
 *
 * Engine choice uses the existing [TtsEngine] installed-engine list and the
 * existing [SettingsPrefs] `ttsEngine` key; rate/pitch/voice persist in
 * [VoicePrefs] and are applied through [TtsEngine.setVoiceParams].
 * Preview speaks only through the real engine. [SystemTtsRows] and
 * [VoicePickerSheet] below are the reusable engine rows (P156); the sheet
 * copy no longer claims per-voice selection is unexposed — the wrapper's
 * `voices()` list is offered in the Voice picker section on this page.
 */
@Composable
fun VoiceModelRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val appContext = context.applicationContext
    val tts = remember { TtsEngine(appContext) }
    DisposableEffect(tts) { onDispose { tts.shutdown() } }
    val ttsState by tts.state.collectAsState()

    var tick by remember { mutableStateOf(0) }
    var showPicker by remember { mutableStateOf(false) }
    var previewText by remember { mutableStateOf("This is a voice preview.") }

    val engines = remember(tick) { tts.installedEngines() }
    val chosen = remember(tick) { SettingsPrefs.getTtsEngine(appContext) }

    PlainPage(title = "Voice model", onBack = onBack) {
        GroupLabel("Text to speech")
        GroupCard {
            ListRow(
                title = "Engine",
                subtitle = chosen ?: "System default",
                first = true,
                showIcon = false,
                value = when {
                    engines.isEmpty() -> "None installed"
                    ttsState.ready -> "Ready"
                    ttsState.error != null -> "Not ready"
                    else -> "Not started"
                },
                valueTone = when {
                    engines.isEmpty() -> ValueTone.Bad
                    ttsState.ready -> ValueTone.Ok
                    else -> ValueTone.Warn
                },
                chevron = false,
                onClick = { showPicker = true },
            )
            if (ttsState.error != null) {
                Text(
                    ttsState.error!!,
                    style = ShiinaType.Caption,
                    color = c.bad,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            ListRow(
                title = "Installed engines",
                subtitle = engines.joinToString(", ").ifBlank { "No text-to-speech engine found on this phone." },
                showIcon = false,
                chevron = false,
            )
        }

        GroupLabel("Read replies aloud")
        var readAloud by remember(tick) { mutableStateOf(VoicePrefs.getReadAloud(appContext)) }
        GroupCard(note = "Off by default. When on, assistant replies are spoken with the engine above.") {
            ListRow(
                title = "Read every answer aloud",
                subtitle = "Allow Shiina to speak replies",
                first = true,
                showIcon = false,
                chevron = false,
                trailing = {
                    ShiinaSwitch(readAloud, onCheckedChange = { on ->
                        readAloud = on
                        VoicePrefs.setReadAloud(appContext, on)
                        if (!on) tts.stop()
                    })
                },
            )
        }

        GroupLabel("Voice settings")
        var rate by remember(tick) { mutableStateOf(VoicePrefs.getRate(appContext)) }
        var pitch by remember(tick) { mutableStateOf(VoicePrefs.getPitch(appContext)) }
        GroupCard {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text("Rate: ${"%.2f".format(rate)}×", style = ShiinaType.Body, color = c.ink)
                Slider(
                    value = rate,
                    onValueChange = { value ->
                        rate = value
                        VoicePrefs.setRate(appContext, value)
                    },
                    valueRange = 0.25f..4f,
                )
                Spacer(Modifier.height(8.dp))
                Text("Pitch: ${"%.2f".format(pitch)}×", style = ShiinaType.Body, color = c.ink)
                Slider(
                    value = pitch,
                    onValueChange = { value ->
                        pitch = value
                        VoicePrefs.setPitch(appContext, value)
                    },
                    valueRange = 0.25f..4f,
                )
                Text(
                    "Saved on this phone and applied to the real speech engine on the next preview or spoken reply.",
                    style = ShiinaType.Caption,
                    color = c.ink3,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }

        GroupLabel("Voice picker")
        GroupCard {
            val voices = remember(ttsState.ready, tick) { if (ttsState.ready) tts.voices().map { it.name } else emptyList() }
            val chosenVoice = VoicePrefs.getVoiceName(appContext)
            if (voices.isEmpty()) {
                Text("Voices appear after the engine starts (tap Preview once). Until then the engine default voice is used.",
                    style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
            } else {
                RadioRow(title = "Engine default voice", selected = chosenVoice == null, onClick = {
                    VoicePrefs.setVoiceName(appContext, null); tick++
                })
                voices.forEach { v ->
                    RadioRow(title = v, selected = chosenVoice == v, onClick = {
                        VoicePrefs.setVoiceName(appContext, v)
                        tts.setVoiceParams(v, VoicePrefs.getRate(appContext), VoicePrefs.getPitch(appContext))
                        tick++
                    })
                }
            }
        }

        GroupLabel("Preview")
        GroupCard {
            VoiceTextField("Preview text", previewText, { previewText = it })
        }
        ShiinaButton(
            text = if (ttsState.speaking) "Stop preview" else "Preview voice",
            enabled = previewText.isNotBlank() && engines.isNotEmpty(),
            onClick = {
                if (ttsState.speaking) tts.stop() else {
                    tts.setVoiceParams(VoicePrefs.getVoiceName(appContext), VoicePrefs.getRate(appContext), VoicePrefs.getPitch(appContext))
                    tts.speak(previewText)
                }
            },
            large = false,
        )
        Text(
            "Preview uses the real phone speech engine. If no engine is installed, nothing is spoken and the screen says so above.",
            style = ShiinaType.Caption,
            color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        RowValue("")
    }

    if (showPicker) {
        VoicePickerSheet(
            engines = engines,
            chosen = chosen,
            onPick = { engine ->
                SettingsPrefs.setTtsEngine(appContext, engine)
                showPicker = false
                tick++
            },
            onDismiss = { showPicker = false },
        )
    }
}

/** System TTS engine rows (P156), reusable inside any plain-list page. */
@Composable
fun SystemTtsRows(
    engines: List<String>,
    chosen: String?,
    onPick: (String?) -> Unit,
) {
    GroupCard {
        RadioRow(
            title = "System default",
            subtitle = "Let Android choose the speech engine",
            selected = chosen == null,
            onClick = { onPick(null) },
        )
        engines.forEachIndexed { index, engine ->
            RadioRow(
                title = engine,
                subtitle = if (index == 0) "Installed on this phone" else null,
                selected = chosen == engine,
                onClick = { onPick(engine) },
            )
        }
        if (engines.isEmpty()) {
            Text(
                "No text-to-speech engine is installed on this phone.",
                style = ShiinaType.Caption,
                color = LocalShiinaColors.current.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoicePickerSheet(
    engines: List<String>,
    chosen: String?,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalShiinaColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.surface,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text("Speech engine", style = ShiinaType.Title, color = c.ink)
            Spacer(Modifier.height(4.dp))
            Text(
                "Installed text-to-speech engines on this phone. Pick a voice (with rate/pitch) in the Voice picker section of the Voice model page; preview there uses the real engine.",
                style = ShiinaType.Caption,
                color = c.ink3,
            )
            Spacer(Modifier.height(12.dp))
            SystemTtsRows(
                engines = engines,
                chosen = chosen,
                onPick = { engine ->
                    onPick(engine)
                    onDismiss()
                },
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}


/** Named screen for P156 (routes to [VoiceModelRoot]). */
@Composable
fun VoiceModelScreen(onBack: () -> Unit) = VoiceModelRoot(onBack)
