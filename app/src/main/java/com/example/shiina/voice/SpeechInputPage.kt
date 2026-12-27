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
 *
 * IMP-059: the provider list reads [VoicePrefs.loadSttServices] — the merged
 * vendor + custom STT store — so a service added in Voice services appears
 * here (and vice versa); edit/delete sync the same-id row in the other store.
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
    // IMP-073: system Back closes the inline sub-pages instead of popping this page.
    androidx.activity.compose.BackHandler(enabled = showForm || showPacks) {
        if (showForm) showForm = false else showPacks = false
    }
    var editingIsNew by remember { mutableStateOf(false) }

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
        VoicePacksRoot(onBack = { showPacks = false; tick++ })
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
        var total = 0
        offlineJob = scope.launch {
            for (chunk in recorder.chunks) {
                val room = OFFLINE_MAX_SAMPLES - total
                if (room <= 0) break
                val take = minOf(chunk.size, room)
                captured += if (take == chunk.size) chunk else chunk.copyOf(take)
                total += take
                if (total >= OFFLINE_MAX_SAMPLES) {
                    recorder.stop()
                    break
                }
            }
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
                plain = true,
                first = true,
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
                plain = true,
                first = true,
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
                    plain = true,
                    first = false,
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

        // IMP-177: hands-free dictation + barge-in. The same persisted
        // switches Chat, the Capsule, and Voice Call read — this page is
        // where they are discovered and turned on. Hands-free endpoints
        // speech with Silero VAD when a silero model file exists on the
        // phone, otherwise with honest energy detection (same behavior,
        // labelled); barge-in lets speech over a playing reply stop it.
        GroupLabel("Hands-free")
        GroupCard {
            val handsFreeOn = remember(tick) { VoicePrefs.getHandsFree(context) }
            val silero = remember(tick) {
                SileroVadLocator.availability(context) is VadAvailability.Silero
            }
            ListRow(
                title = "Hands-free dictation",
                subtitle = if (handsFreeOn) {
                    if (silero) "On (Silero) \u00b7 speak; pause to end a turn. Shared with Chat, Capsule, and Voice Call."
                    else "On (energy detection) \u00b7 no Silero model on this phone yet; same hands-free behavior, less precise."
                } else {
                    "Off by default \u00b7 when on, speech start/end drives dictation in Chat, the Capsule, and Voice Call \u2014 no holding the mic."
                },
                showIcon = false,
                chevron = false,
                trailing = {
                    com.example.shiina.ui.components.ShiinaSwitch(
                        checked = handsFreeOn,
                        onCheckedChange = { on ->
                            VoicePrefs.setHandsFree(context, on)
                            status = if (on) {
                                "Hands-free on \u2014 speak; pause to end a turn."
                            } else {
                                "Hands-free off."
                            }
                            tick++
                        },
                    )
                },
            )
            val bargeInOn = remember(tick) { VoicePrefs.getBargeIn(context) }
            ListRow(
                title = "Barge-in",
                subtitle = "Talking over a reply being read aloud stops it at once (Chat, Capsule, Voice Call).",
                showIcon = false,
                chevron = false,
                trailing = {
                    com.example.shiina.ui.components.ShiinaSwitch(
                        checked = bargeInOn,
                        onCheckedChange = { on ->
                            VoicePrefs.setBargeIn(context, on)
                            tick++
                        },
                    )
                },
            )
        }

        // IMP-059: merged store — services added on Voice services appear here too.
        val vendors = remember(tick) { VoicePrefs.loadSttServices(context) }
        vendors.forEach { config ->
            val entry = config.toEntry()
            val selected = choice == VoicePrefs.speechInputServiceTarget(config.id)
            val note = listOf(
                config.model.ifBlank { "no model set" },
                config.language.ifBlank { "auto language" },
                vendorKindLabel(config),
                "Paid",
            ).joinToString(" \u00b7 ")
            VoiceServicePickerGroup(
                entry = entry,
                groupTitle = config.name,
                pickable = true,
                selected = selected,
                selectable = config.endpoint.isNotBlank(),
                radioTitle = config.name,
                radioSubtitle = note,
                radioOnClick = {
                    VoicePrefs.setSpeechInputChoice(context, VoicePrefs.speechInputServiceTarget(config.id))
                    tick++
                },
                showTest = selected,
                testTitle = "Try this service",
                testSubtitle = "Opens the vendor protocol handshake. No audio is sent.",
                testValue = if (testingId == config.id) "Testing..." else null,
                onTest = {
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
                trailingRows = {
                    if (selected) {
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
                },
                onEdit = { editing = config; editingIsNew = false; showForm = true },
                onDelete = {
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

        if (status != null) {
            Text(
                status!!,
                style = ShiinaType.Caption, color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        VoiceServiceAddRow(
            title = "Add provider",
            subtitle = "A saved speech-to-text service: endpoint, model, language, key",
        ) { editing = VoicePrefs.VendorSttConfig(); editingIsNew = true; showForm = true }

        if (showForm) {
            val draftConfig = editing ?: VoicePrefs.VendorSttConfig()
            VoiceServiceEditorForm(
                initial = draftConfig.toEntry(),
                showKind = false,
                showLanguage = true,
                isNew = editingIsNew,
                newLabel = "New provider",
                editLabel = "Edit provider",
                saveTitle = "Save provider",
                saveSubtitle = "Stores the endpoint, model, language and key on this phone",
                onSave = { saved ->
                    VoicePrefs.saveVendorStt(context, saved.toVendorSttConfig())
                    editing = null
                    showForm = false
                    tick++
                },
                onCancel = { editing = null; showForm = false },
            )
        }
    }
}

/** Named screen for M20 (routes to [SpeechInputRoot]). */
@Composable
fun SpeechInputScreen(onBack: () -> Unit) = SpeechInputRoot(onBack)

/** 120 s cap on the offline PCM buffer (16 kHz mono PCM16). */
private const val OFFLINE_MAX_SAMPLES = 120 * 16_000
