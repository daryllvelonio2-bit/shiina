package com.example.shiina.voice

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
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
import com.example.shiina.setup.VoiceInputController
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.components.RowValue
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Speech-to-text models (P153): the live on-device row from
 * [VoiceInputController]'s real capability flags, plus persisted vendor STT
 * configs (name / endpoint / model / language; key sealed in [VoicePrefs]).
 * "Test" is a protocol handshake probe only — no audio is sent and no
 * transcript is faked.
 *
 * Vendor protocols + transports are ported in this package (P153, from
 * Mika `voice/ *`: `DoubaoProtocol.kt`, `FunAsrProtocol.kt`,
 * `BailianProtocol.kt`, `LiveAsr.kt`, `DoubaoTransport.kt`, over the shared
 * socket in `StreamingAsrSocket.kt`) and are routed live from this screen:
 * "Test endpoint" runs the real protocol handshake
 * ([VendorAsrRouting.probe] — Doubao initial packet / Fun-ASR·Bailian
 * opening via `probeLiveAsr`, no audio sent), and "Listen (vendor, live)"
 * runs a [VendorAsrSession] (config -> protocol -> transport -> mic PCM ->
 * partials -> final via [VendorAsrCallbacks]; session/recorder adapted from
 * Mika `StreamingAsr.kt`/`PcmRecorder.kt` into `VendorAsrSession.kt`
 * without the unported `SpeechSession`/`SpeechServiceTarget`/
 * `SpeechEngineSpec` layer). Remaining blocked-host: vendor hold-to-talk
 * inside the chat composer/capsule — `setup/VoiceInputController` is
 * SpeechRecognizer-only (no PCM-chunk API) and `chat/ **` hosts are outside
 * `voice/`; a host calls [vendorSttSession] and routes the callbacks.
 */
/**
 * Transcribe [pcm] (16 kHz mono s16, the recorder's native rate) with the
 * enabled on-device pack (P152). Native model load is slow, hence IO.
 * Fails loudly when no pack is enabled or the pack shape is unsupported.
 */
private suspend fun transcribeEnabledPack(context: android.content.Context, pcm: ShortArray): String {
    val enabled = VoicePacksStore.enabledPackName(context)
        ?: error("No on-device voice pack is enabled — enable one in Voice packs first.")
    val packDir = File(VoicePacksStore.root(context), enabled)
    return withContext(Dispatchers.IO) {
        SherpaOfflineStt(packDir).use { it.transcribe(pcm) }
    }
}

@Composable
fun SpeechModelRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    val controller = remember { VoiceInputController(context) }
    DisposableEffect(controller) { onDispose { controller.destroy() } }
    val voiceState by controller.state.collectAsState()

    var tick by remember { mutableStateOf(0) }
    var editing by remember { mutableStateOf<VoicePrefs.VendorSttConfig?>(null) }
    var showForm by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testingId by remember { mutableStateOf<String?>(null) }
    var vendorSession by remember { mutableStateOf<VendorAsrSession?>(null) }
    var vendorListeningId by remember { mutableStateOf<String?>(null) }
    var pendingListen by remember { mutableStateOf<VoicePrefs.VendorSttConfig?>(null) }

    // P152 offline listen: mic PCM (VendorMicRecorder, 16 kHz mono — the
    // sherpa sample rate, so no resampling) accumulated until stop, then
    // transcribed by the enabled on-device pack via SherpaOfflineStt.
    var offlineRecorder by remember { mutableStateOf<VendorMicRecorder?>(null) }
    var offlineJob by remember { mutableStateOf<Job?>(null) }
    var offlineListening by remember { mutableStateOf(false) }
    var pendingOffline by remember { mutableStateOf(false) }

    DisposableEffect(offlineRecorder) {
        val active = offlineRecorder
        onDispose { active?.stop() }
    }

    // Cancel a vendor session if this screen goes away mid-listen. Keyed on
    // the session instance: replacing/finishing one cancels the old (already
    // finished sessions cancel idempotently) and never touches the new one.
    DisposableEffect(vendorSession) {
        val active = vendorSession
        onDispose { active?.cancel() }
    }

    fun startVendorListen(config: VoicePrefs.VendorSttConfig) {
        vendorSession?.cancel()
        vendorListeningId = config.id
        testResult = "Listening via ${config.name}… tap Listen again to finish."
        val session = vendorSttSession(config, VendorAsrCallbacks(
            onPartial = { stable, tail ->
                testResult = "${config.name} (heard): ${joinAsr(listOf(stable, tail))}"
            },
            onFinal = { text ->
                testResult = "${config.name}: $text"
                vendorListeningId = null
                vendorSession = null
            },
            onError = { e ->
                testResult = "${config.name}: ${e.message ?: e.javaClass.simpleName}"
                vendorListeningId = null
                vendorSession = null
            },
        ))
        vendorSession = session
        session.start()
    }

    fun startOfflineListen() {
        vendorSession?.cancel()
        vendorListeningId = null
        vendorSession = null
        val enabled = VoicePacksStore.enabledPackName(context)
        if (enabled == null) {
            testResult = "No on-device voice pack is enabled — turn one on in Voice packs first."
            return
        }
        val recorder = VendorMicRecorder()
        if (!recorder.start()) {
            testResult = "Microphone could not start (no mic or permission)."
            return
        }
        offlineRecorder = recorder
        offlineListening = true
        testResult = "Listening on-device ($enabled)… tap again to transcribe."
        val captured = mutableListOf<ShortArray>()
        offlineJob = scope.launch {
            for (chunk in recorder.chunks) captured += chunk
            val pcm = ShortArray(captured.sumOf { it.size }).also { out ->
                var offset = 0
                for (c in captured) {
                    c.copyInto(out, offset)
                    offset += c.size
                }
            }
            offlineListening = false
            offlineRecorder = null
            offlineJob = null
            testResult = runCatching {
                "On-device: " + transcribeEnabledPack(context, pcm)
            }.fold(
                onSuccess = { it },
                onFailure = { "On-device transcription failed — ${it.message ?: it.javaClass.simpleName}" },
            )
        }
    }

    val listenLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val cfg = pendingListen
        val wasOffline = pendingOffline
        pendingListen = null
        pendingOffline = false
        when {
            granted && wasOffline -> startOfflineListen()
            granted && cfg != null -> startVendorListen(cfg)
            !granted -> testResult = "Microphone permission denied — listening needs it."
        }
    }

    PlainPage(title = "Speech models", onBack = onBack) {
        GroupCard(note = "Vendor live transcription is wired in this package: Test runs the real protocol handshake (no audio sent) and Listen streams mic PCM through the saved Doubao/FunASR/Bailian protocol to live partials/final. The chat composer still uses the phone recognizer below — vendor hold-to-talk in chat is host wiring outside voice/.") {
            Text(
                "Wired here: `Test endpoint` opens the vendor protocol handshake (Doubao initial packet, or Fun-ASR/Bailian opening + auth) and `Listen (vendor, live)` runs a live session over it — mic PCM in, live partials, settled final only. Nothing is transcribed by the phone recognizer through these rows.",
                style = ShiinaType.Caption,
                color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
        GroupLabel("On this phone")
        GroupCard {
            val onDeviceText = when (voiceState.onDeviceAvailable) {
                true -> "On-device available"
                false -> "No on-device recognizer"
                null -> "On-device unknown (Android < 13)"
            }
            ListRow(
                title = "Phone speech recognition",
                subtitle = if (voiceState.onDevice) "Recognizing on-device right now"
                else "System recognizer${if (controller.isAvailable()) "" else " — none installed"}",
                first = true,
                showIcon = false,
                value = onDeviceText,
                valueTone = when (voiceState.onDeviceAvailable) {
                    true -> ValueTone.Ok
                    false -> ValueTone.Bad
                    null -> ValueTone.Warn
                },
                chevron = false,
            )
            ListRow(
                title = "Recognizer status",
                subtitle = voiceState.error ?: if (voiceState.listening) "Listening…" else "Idle",
                showIcon = false,
                value = if (controller.isAvailable()) "Installed" else "Not installed",
                chevron = false,
            )
            ListRow(
                title = if (offlineListening) "Stop listening (transcribe offline)" else "Listen (offline pack)",
                subtitle = VoicePacksStore.enabledPackName(context)
                    ?: "No pack enabled — turn one on in Voice packs",
                showIcon = false,
                value = if (offlineListening) "Listening…" else null,
                chevron = false,
                onClick = {
                    when {
                        offlineListening -> offlineRecorder?.stop()
                        controller.needsPermission() -> {
                            pendingOffline = true
                            listenLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                        else -> startOfflineListen()
                    }
                },
            )
        }

        GroupLabel("Vendor speech to text")
        val vendors = remember(tick) { VoicePrefs.loadVendorStt(context) }
        if (vendors.isEmpty()) {
            GroupCard {
                Text(
                    "No vendor speech-to-text services saved. Add one with its endpoint, model and language; the key is stored encrypted on this phone.",
                    style = ShiinaType.Caption,
                    color = c.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        } else {
            GroupCard {
                vendors.forEachIndexed { index, config ->
                    ListRow(
                        title = config.name,
                        subtitle = listOf(config.model, config.language, vendorKindLabel(config)).filter { it.isNotBlank() }
                            .joinToString(" · ").ifBlank { config.endpoint },
                        first = index == 0,
                        showIcon = false,
                        value = if (config.endpoint.isBlank()) "No endpoint" else "Saved",
                        chevron = false,
                    )
                    ListRow(
                        title = "Test endpoint",
                        subtitle = config.endpoint.ifBlank { "Not set" },
                        showIcon = false,
                        value = if (testingId == config.id) "Testing…" else null,
                        chevron = false,
                        onClick = {
                            testingId = config.id
                            testResult = null
                            scope.launch {
                                val outcome = runCatching {
                                    withContext(Dispatchers.IO) { VendorAsrRouting.probe(config) }
                                }
                                testResult = outcome.fold(
                                    onSuccess = { "${config.name}: vendor handshake OK (${VendorAsrRouting.kindOf(config)}) — no audio was sent." },
                                    onFailure = { e -> "${config.name}: vendor probe failed — ${e.message ?: e.javaClass.simpleName}" },
                                )
                                testingId = null
                            }
                        },
                    )
                    ListRow(
                        title = if (vendorListeningId == config.id) "Stop listening (send)" else "Listen (vendor, live)",
                        subtitle = config.endpoint.ifBlank { "Not set" },
                        showIcon = false,
                        value = if (vendorListeningId == config.id) "Listening…" else null,
                        chevron = false,
                        onClick = {
                            when {
                                vendorListeningId == config.id -> {
                                    vendorSession?.release()
                                    testResult = "Finishing ${config.name}…"
                                }
                                controller.needsPermission() -> {
                                    pendingListen = config
                                    listenLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                                else -> startVendorListen(config)
                            }
                        },
                    )
                    ListRow(
                        title = "Edit",
                        showIcon = false,
                        chevron = false,
                        onClick = {
                            editing = config
                            showForm = true
                        },
                    )
                    ListRow(
                        title = "Delete",
                        showIcon = false,
                        danger = true,
                        chevron = false,
                        onClick = {
                            VoicePrefs.deleteVendorStt(context, config.id)
                            tick++
                            if (editing?.id == config.id) {
                                editing = null
                                showForm = false
                            }
                        },
                    )
                }
            }
        }

        if (testResult != null) {
            Text(
                testResult!!,
                style = ShiinaType.Caption,
                color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        ShiinaButton(
            text = "Add vendor service",
            onClick = {
                editing = VoicePrefs.VendorSttConfig()
                showForm = true
            },
            large = false,
        )

        if (showForm) {
            val draft = editing ?: VoicePrefs.VendorSttConfig()
            VendorSttForm(
                initial = draft,
                onSave = { saved ->
                    VoicePrefs.saveVendorStt(context, saved)
                    editing = null
                    showForm = false
                    tick++
                },
                onCancel = {
                    editing = null
                    showForm = false
                },
            )
        }
        RowValue("")
    }
}

@Composable
private fun VendorSttForm(
    initial: VoicePrefs.VendorSttConfig,
    onSave: (VoicePrefs.VendorSttConfig) -> Unit,
    onCancel: () -> Unit,
) {
    val c = LocalShiinaColors.current
    var name by remember(initial.id) { mutableStateOf(initial.name) }
    var endpoint by remember(initial.id) { mutableStateOf(initial.endpoint) }
    var model by remember(initial.id) { mutableStateOf(initial.model) }
    var language by remember(initial.id) { mutableStateOf(initial.language) }
    var apiKey by remember(initial.id) { mutableStateOf(initial.apiKey) }
    var problem by remember { mutableStateOf<String?>(null) }

    GroupLabel(if (initial.name.isBlank()) "New vendor service" else "Edit vendor service")
    GroupCard {
        VoiceTextField("Name", name, { name = it })
        VoiceTextField("Endpoint (wss://… Doubao/Bailian, ws://… Fun-ASR)", endpoint, { endpoint = it })
        VoiceTextField("Model", model, { model = it })
        VoiceTextField("Language (e.g. en-US)", language, { language = it })
        Text("Language picker", style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        Text(
            "Live vendor protocols send Auto, Chinese, English, Japanese, Cantonese or Korean; any other saved tag falls back to Auto at listen time.",
            style = ShiinaType.Caption,
            color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        vendorLanguageOptions().forEach { (label, tag) ->
            RadioRow(title = label, subtitle = tag.ifBlank { null }, selected = language == tag, onClick = { language = tag })
        }
        Text(
            "Vendor kind is detected from the endpoint, model and name: a DashScope endpoint or Bailian model \u2192 Bailian; a ByteDance endpoint, a Doubao resource id, or a name containing \u201cDoubao\u201d/\u201cvolc\u201d \u2192 Doubao (binary v3); anything else \u2192 self-hosted Fun-ASR. Behind a custom Doubao endpoint, include \u201cDoubao\u201d in the name.",
            style = ShiinaType.Caption,
            color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        VoiceTextField("API key (stored encrypted)", apiKey, { apiKey = it }, secret = true)
        if (problem != null) {
            Text(
                problem!!,
                style = ShiinaType.Caption,
                color = c.bad,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
    ShiinaButton(
        text = "Save service",
        onClick = {
            val problems = VoiceEndpointTest.validationProblems(name, endpoint, model)
            if (problems.isNotEmpty()) {
                problem = problems.joinToString(" ")
            } else {
                onSave(
                    initial.copy(
                        name = name.trim(),
                        endpoint = endpoint.trim(),
                        model = model.trim(),
                        language = language.trim(),
                        apiKey = apiKey,
                    )
                )
            }
        },
        large = false,
    )
    ShiinaButton(
        text = "Cancel",
        onClick = onCancel,
        large = false,
    )
}

/** One labelled plain text field row, matching the settings form look. */
@Composable
internal fun VoiceTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    secret: Boolean = false,
) {
    val c = LocalShiinaColors.current
    androidx.compose.foundation.layout.Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(label, style = ShiinaType.Caption, color = c.ink3)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            singleLine = true,
            textStyle = ShiinaType.Body.copy(color = c.ink),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
            visualTransformation = if (secret) {
                androidx.compose.ui.text.input.PasswordVisualTransformation()
            } else {
                androidx.compose.ui.text.input.VisualTransformation.None
            },
        )
    }
}


/**
 * Language-picker rows the live vendor protocols can actually send (P153):
 * Auto plus every [SpeechLanguages] tag [VendorAsrRouting.languageOf] maps
 * to a concrete [AsrLanguage]. Tags the protocols cannot express (e.g.
 * es-ES, fr-FR) are not offered as choices — silently storing one and then
 * falling back to Auto at listen time would misstate what was selected.
 * The free-text field above still preserves/edits any previously saved tag.
 */
internal fun vendorLanguageOptions(): List<Pair<String, String>> =
    SpeechLanguages.OPTIONS.filter { it.second.isEmpty() || VendorAsrRouting.languageOf(it.second) != AsrLanguage.Auto }

/** Human label for the protocol [VendorAsrRouting.kindOf] detects for [config] (P153). */
internal fun vendorKindLabel(config: VoicePrefs.VendorSttConfig): String = when (VendorAsrRouting.kindOf(config)) {
    VendorAsrKind.Doubao -> "Doubao (binary v3)"
    VendorAsrKind.FunAsr -> "Fun-ASR self-hosted"
    VendorAsrKind.Bailian -> "Bailian/DashScope"
}

/** Named screen for P153 (routes to [SpeechModelRoot]). */
@Composable
fun SpeechModelScreen(onBack: () -> Unit) = SpeechModelRoot(onBack)
