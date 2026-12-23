package com.example.shiina.voice

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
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
import com.example.shiina.ui.components.StatusPill
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Speech input (M20, ported from the upstream redesigned page): three kinds of
 * choice and nothing else.
 * - Off: voice input is not used anywhere in the app.
 * - This phone: the system recognizer, every installed offline pack, and one
 *   row that opens the voice-pack page (download/delete happens there).
 * - One group per provider: each saved vendor speech-to-text service, with its
 *   own "try" (protocol handshake, no audio) and live listen.
 * The old pile of ad-hoc services, fallback chains and a separate "other
 * speech services" entry is gone; fallback stays on the Voice services page.
 *
 * The persisted choice lives in [VoicePrefs] (`speech_input_choice`) and is the
 * single source for what the rest of the app should use.
 */
@Composable
fun SpeechInputRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    val controller = remember { VoiceInputController(context) }
    DisposableEffect(controller) { onDispose { controller.destroy() } }
    val voiceState by controller.state.collectAsState()

    var tick by remember { mutableStateOf(0) }
    var showPacks by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    var editing by remember { mutableStateOf<VoicePrefs.VendorSttConfig?>(null) }
    var showForm by remember { mutableStateOf(false) }

    var testingId by remember { mutableStateOf<String?>(null) }
    var vendorSession by remember { mutableStateOf<VendorAsrSession?>(null) }
    var listeningId by remember { mutableStateOf<String?>(null) }
    var pendingListen by remember { mutableStateOf<VoicePrefs.VendorSttConfig?>(null) }

    // Offline packs: mic PCM accumulated until stop, then transcribed by the
    // enabled on-device pack (16 kHz mono, the sherpa sample rate).
    var offlineRecorder by remember { mutableStateOf<VendorMicRecorder?>(null) }
    var offlineJob by remember { mutableStateOf<Job?>(null) }
    var offlineListening by remember { mutableStateOf(false) }
    var pendingOffline by remember { mutableStateOf(false) }

    DisposableEffect(offlineRecorder) {
        val active = offlineRecorder
        onDispose { active?.cancel() }
    }
    // Cancel a vendor session if this page goes away mid-listen.
    DisposableEffect(vendorSession) {
        val active = vendorSession
        onDispose { active?.cancel() }
    }

    if (showPacks) {
        VoicePacksScreen(onBack = { showPacks = false; tick++ })
        return
    }

    fun startVendorListen(config: VoicePrefs.VendorSttConfig) {
        vendorSession?.cancel()
        listeningId = config.id
        status = "Listening via ${config.name}... tap Listen again to finish."
        val session = vendorSttSession(
            config,
            VendorAsrCallbacks(
                onPartial = { stable, tail ->
                    status = "${config.name} (heard): ${joinAsr(listOf(stable, tail))}"
                },
                onFinal = { text ->
                    status = "${config.name}: $text"
                    listeningId = null
                    vendorSession = null
                },
                onError = { e ->
                    status = "${config.name}: ${e.message ?: e.javaClass.simpleName}"
                    listeningId = null
                    vendorSession = null
                },
            ),
        )
        vendorSession = session
        session.start()
    }

    fun startOfflineListen(packName: String) {
        vendorSession?.cancel()
        listeningId = null
        vendorSession = null
        val recorder = VendorMicRecorder()
        if (!recorder.start()) {
            status = "Microphone could not start (no mic or permission)."
            return
        }
        offlineRecorder = recorder
        offlineListening = true
        status = "Listening on-device ($packName)... tap again to transcribe."
        val captured = mutableListOf<ShortArray>()
        offlineJob = scope.launch {
            for (chunk in recorder.chunks) captured += chunk
            val pcm = ShortArray(captured.sumOf { it.size }).also { out ->
                var offset = 0
                for (chunk in captured) {
                    chunk.copyInto(out, offset)
                    offset += chunk.size
                }
            }
            offlineListening = false
            offlineRecorder = null
            offlineJob = null
            status = runCatching {
                "On-device: " + transcribeEnabledPack(context, pcm)
            }.fold(
                onSuccess = { it },
                onFailure = { "On-device transcription failed - ${it.message ?: it.javaClass.simpleName}" },
            )
        }
    }

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val config = pendingListen
        val pack = if (pendingOffline) VoicePrefs.speechInputPack(context) else null
        pendingListen = null
        pendingOffline = false
        when {
            granted && pack != null -> startOfflineListen(pack)
            granted && config != null -> startVendorListen(config)
            !granted -> status = "Microphone permission denied - listening needs it."
        }
    }

    PlainPage(title = "Speech input", onBack = onBack) {
        Text(
            "Choose how Shiina listens. Off turns voice input off; This phone uses the system recognizer and offline packs; each provider group below is one saved speech-to-text service.",
            style = ShiinaType.Caption, color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )

        val choice = remember(tick) { VoicePrefs.getSpeechInputChoice(context) }
        GroupCard {
            RadioRow(
                title = "Off",
                subtitle = "Voice input is not used; the microphone button stays inactive.",
                selected = choice == VoicePrefs.SPEECH_INPUT_OFF,
                onClick = {
                    vendorSession?.cancel(); vendorSession = null; listeningId = null
                    VoicePrefs.setSpeechInputChoice(context, VoicePrefs.SPEECH_INPUT_OFF)
                    status = null
                    tick++
                },
            )
        }

        GroupLabel("This phone")
        GroupCard {
            val available = controller.isAvailable()
            val systemNote = when {
                !available -> "No speech recognizer is installed on this phone."
                voiceState.onDeviceAvailable == true -> "Live \u00b7 Offline \u00b7 Free"
                voiceState.onDeviceAvailable == null -> "Live \u00b7 Online (on-device state unknown below Android 13) \u00b7 Free"
                else -> "Live \u00b7 Online \u00b7 Free"
            }
            RadioRow(
                title = "System speech recognition",
                subtitle = systemNote,
                selected = choice == VoicePrefs.SPEECH_INPUT_SYSTEM,
                enabled = available,
                onClick = {
                    vendorSession?.cancel(); vendorSession = null; listeningId = null
                    VoicePrefs.setSpeechInputChoice(context, VoicePrefs.SPEECH_INPUT_SYSTEM)
                    status = null
                    tick++
                },
            )
            if (choice == VoicePrefs.SPEECH_INPUT_SYSTEM && voiceState.error != null) {
                Text(
                    voiceState.error!!,
                    style = ShiinaType.Caption, color = c.bad,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            val packs = remember(tick) { VoicePacksStore.scan(context) }
            val chosenPack = choice.removePrefix(VoicePrefs.SPEECH_INPUT_PACK_PREFIX)
                .takeIf { choice.startsWith(VoicePrefs.SPEECH_INPUT_PACK_PREFIX) }
            packs.forEach { pack ->
                val availability = remember(pack.absolutePath, tick) { VoicePacksStore.availability(context, pack) }
                val selected = chosenPack == pack.name
                RadioRow(
                    title = pack.name,
                    subtitle = listOf(
                        "After speech",
                        "Offline",
                        "Free",
                        if (availability.available) "${availability.modelCount} file(s)"
                        else "unavailable: ${availability.missing.firstOrNull() ?: "unusable pack"}",
                    ).joinToString(" \u00b7 "),
                    selected = selected,
                    enabled = availability.available,
                    onClick = {
                        vendorSession?.cancel(); vendorSession = null; listeningId = null
                        VoicePrefs.setSpeechInputChoice(context, VoicePrefs.speechInputPackTarget(pack.name))
                        // The rest of the app reads the enabled pack marker; keep it in step with the choice.
                        VoicePacksStore.setEnabledPack(context, pack.name)
                        tick++
                    },
                )
                if (selected) {
                    ListRow(
                        title = if (offlineListening) "Stop listening (transcribe offline)" else "Try this pack",
                        subtitle = "Records one utterance and transcribes it on this phone.",
                        showIcon = false,
                        chevron = false,
                        value = if (offlineListening) "Listening..." else null,
                        onClick = {
                            when {
                                offlineListening -> offlineRecorder?.stop()
                                controller.needsPermission() -> {
                                    pendingOffline = true
                                    micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                                else -> startOfflineListen(pack.name)
                            }
                        },
                    )
                }
            }
            // A selection whose pack is gone (restored from a backup, deleted on the pack page) stays visible and says so.
            if (chosenPack != null && packs.none { it.name == chosenPack }) {
                ListRow(
                    title = chosenPack,
                    subtitle = "The selected pack is not on this phone any more. Download it on the voice-pack page.",
                    showIcon = false,
                    chevron = false,
                    trailing = { StatusPill("Needs download", ValueTone.Warn) },
                )
            }

            val installed = packs.count { VoicePacksStore.availability(context, it).available }
            ListRow(
                title = "Voice packs",
                subtitle = if (packs.isEmpty()) "Download an offline pack to recognize speech without the network."
                else "$installed of ${packs.size} pack(s) usable \u00b7 download and delete here",
                showIcon = false,
                chevron = false,
                value = if (packs.isEmpty()) "None" else "$installed/${packs.size}",
                valueTone = if (installed > 0) ValueTone.Ok else ValueTone.Warn,
            ) { showPacks = true }
        }

        val vendors = remember(tick) { VoicePrefs.loadVendorStt(context) }
        vendors.forEach { config ->
            val selected = choice == VoicePrefs.speechInputServiceTarget(config.id)
            val note = listOf(
                config.model.ifBlank { "no model set" },
                config.language.ifBlank { "auto language" },
                vendorKindLabel(config),
                "Paid",
            ).joinToString(" \u00b7 ")
            GroupLabel(config.name)
            GroupCard {
                RadioRow(
                    title = config.name,
                    subtitle = note,
                    selected = selected,
                    enabled = config.endpoint.isNotBlank(),
                    onClick = {
                        VoicePrefs.setSpeechInputChoice(context, VoicePrefs.speechInputServiceTarget(config.id))
                        tick++
                    },
                )
                if (selected) {
                    ListRow(
                        title = "Try this service",
                        subtitle = "Opens the vendor protocol handshake. No audio is sent.",
                        showIcon = false,
                        chevron = false,
                        value = if (testingId == config.id) "Testing..." else null,
                        onClick = {
                            testingId = config.id
                            status = null
                            scope.launch {
                                val outcome = runCatching {
                                    withContext(Dispatchers.IO) { VendorAsrRouting.probe(config) }
                                }
                                status = outcome.fold(
                                    onSuccess = { "${config.name}: vendor handshake OK (${VendorAsrRouting.kindOf(config)}) - no audio was sent." },
                                    onFailure = { e -> "${config.name}: vendor probe failed - ${e.message ?: e.javaClass.simpleName}" },
                                )
                                testingId = null
                            }
                        },
                    )
                    ListRow(
                        title = if (listeningId == config.id) "Stop listening (send)" else "Listen (vendor, live)",
                        subtitle = config.endpoint.ifBlank { "No endpoint set" },
                        showIcon = false,
                        chevron = false,
                        value = if (listeningId == config.id) "Listening..." else null,
                        onClick = {
                            when {
                                listeningId == config.id -> {
                                    vendorSession?.release()
                                    status = "Finishing ${config.name}..."
                                }
                                controller.needsPermission() -> {
                                    pendingListen = config
                                    micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                                else -> startVendorListen(config)
                            }
                        },
                    )
                }
                ListRow(
                    title = "Edit",
                    showIcon = false,
                    chevron = false,
                    onClick = { editing = config; showForm = true },
                )
                ListRow(
                    title = "Delete",
                    showIcon = false,
                    danger = true,
                    chevron = false,
                    onClick = {
                        vendorSession?.cancel(); vendorSession = null; listeningId = null
                        if (VoicePrefs.getSpeechInputChoice(context) == VoicePrefs.speechInputServiceTarget(config.id)) {
                            VoicePrefs.setSpeechInputChoice(context, VoicePrefs.SPEECH_INPUT_SYSTEM)
                        }
                        VoicePrefs.deleteVendorStt(context, config.id)
                        tick++
                        if (editing?.id == config.id) { editing = null; showForm = false }
                    },
                )
            }
        }

        if (status != null) {
            Text(
                status!!,
                style = ShiinaType.Caption, color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        ListRow(
            title = "Add provider",
            subtitle = "A saved speech-to-text service: endpoint, model, language, key",
            first = true,
            showIcon = false,
            chevron = false,
        ) { editing = VoicePrefs.VendorSttConfig(); showForm = true }

        if (showForm) {
            VendorSttForm(
                initial = editing ?: VoicePrefs.VendorSttConfig(),
                onSave = { saved ->
                    VoicePrefs.saveVendorStt(context, saved)
                    editing = null
                    showForm = false
                    tick++
                },
                onCancel = { editing = null; showForm = false },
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

    GroupLabel(if (initial.name.isBlank()) "New provider" else "Edit provider")
    GroupCard {
        VoiceTextField("Name", name, { name = it })
        VoiceTextField("Endpoint (wss://... Doubao/Bailian, ws://... Fun-ASR)", endpoint, { endpoint = it })
        VoiceTextField("Model", model, { model = it })
        VoiceTextField("Language (e.g. en-US)", language, { language = it })
        Text(
            "Live vendor protocols send Auto, Chinese, English, Japanese, Cantonese or Korean; any other saved tag falls back to Auto at listen time.",
            style = ShiinaType.Caption, color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        vendorLanguageOptions().forEach { (label, tag) ->
            RadioRow(title = label, subtitle = tag.ifBlank { null }, selected = language == tag, onClick = { language = tag })
        }
        Text(
            "Vendor kind is detected from the endpoint, model and name: a DashScope endpoint or Bailian model is Bailian; a ByteDance endpoint, a Doubao resource id, or a name containing Doubao/volc is Doubao (binary v3); anything else is self-hosted Fun-ASR. Behind a custom Doubao endpoint, include Doubao in the name.",
            style = ShiinaType.Caption, color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        VoiceTextField("API key (stored encrypted)", apiKey, { apiKey = it }, secret = true)
        if (problem != null) {
            Text(
                problem!!,
                style = ShiinaType.Caption, color = c.bad,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
    ListRow(
        title = "Save provider",
        subtitle = "Stores the endpoint, model, language and key on this phone",
        first = true,
        showIcon = false,
        chevron = false,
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
    )
    ListRow(
        title = "Cancel",
        showIcon = false,
        chevron = false,
        onClick = onCancel,
    )
}

/** Named screen for M20 (routes to [SpeechInputRoot]). */
@Composable
fun SpeechInputScreen(onBack: () -> Unit) = SpeechInputRoot(onBack)
