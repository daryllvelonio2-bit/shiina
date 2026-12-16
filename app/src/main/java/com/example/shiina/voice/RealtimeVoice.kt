package com.example.shiina.voice

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RowValue
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Realtime voice configuration (P160): provider configs (name / endpoint /
 * model / voice; key sealed in [VoicePrefs]) with validation and an endpoint
 * reachability test. There is NO realtime transport client in this build, so
 * this screen states that plainly and never simulates a live session.
 *
 * BLOCKED (live realtime session; audit 2026-12-16): Shiina's realtime session
 * client is NOT self-contained (JDK+OkHttp+existing types), so it was not
 * ported. Exact missing Shiina files/classes in Shiina:
 * `calls/VolcRealtimeClient.kt` (`VolcRealtimeSession : CallRealtimeSession`
 * from `calls/CallRealtimeProvider.kt`, `CallPlaybackTruncation` from
 * `calls/CallPlaybackTruncation.kt`, `CallPlaybackQueue` constant from
 * `calls/CallPcmBridge.kt`, `CallVoiceProtocol` from
 * `calls/CallVoiceProfiles.kt`, `CallPolicy.isChineseLanguage` from
 * `calls/CallPolicy.kt`); `calls/OpenAiCallProtocol.kt` needs
 * `RetiredVoiceModels` + `VoiceCapability` (`voice/model/ *`) and
 * `CallMsg.ENDPOINT_INVALID`/`CallInvalid`/`requireCall`
 * (`calls/CallMsg.kt`); `voice/vendors/OpenAiRealtimeSpeech.kt` needs
 * `VendorHttp` (`voice/vendors/VendorHttp.kt`) + `VendorTts.pieces`
 * (`voice/vendors/VendorTts.kt`); `voice/model/RealtimeSelectionController.kt`
 * + `voice/model/adapters/RealtimeAdapters.kt` need the whole voice-model
 * catalog (`VoiceModelEnvironment`, `VoiceCatalogStore`,
 * `VoiceAdapterRegistry`, `ResolvedVoiceModel`, `RealtimeBinding`, …).
 * None of those files exist under Shiina `calls/` or `voice/model/`.
 * Configs below are validated + sealed only.
 */
@Composable
fun RealtimeVoiceRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableStateOf(0) }
    var editing by remember { mutableStateOf<VoicePrefs.RealtimeConfig?>(null) }
    var showForm by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }

    PlainPage(title = "Realtime voice", onBack = onBack) {
        GroupCard(note = "Transport not wired: no realtime session client class in this build (missing OpenAiRealtimeSpeech / RealtimeSelectionController / RealtimeAdapters / VolcRealtimeClient / VolcRealtimeProtocol / CallRealtimeProvider), so a saved config cannot start a live conversation yet. Configurations are validated and stored encrypted on this phone.") {
            Text(
                "Realtime transport is not wired in this build: blocked on the missing realtime session client (`OpenAiRealtimeSpeech`, `RealtimeSelectionController`, `RealtimeAdapters`, `VolcRealtimeClient`/`VolcRealtimeProtocol`, `CallRealtimeProvider`). Saving a provider here only stores its configuration — it does not connect, stream audio, or speak.",
                style = ShiinaType.Caption,
                color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }

        GroupLabel("Realtime providers")
        val configs = remember(tick) { VoicePrefs.loadRealtime(context) }
        if (configs.isEmpty()) {
            GroupCard {
                Text(
                    "No realtime providers saved. Add one when you have a realtime speech endpoint; the key is stored encrypted on this phone.",
                    style = ShiinaType.Caption,
                    color = c.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        } else {
            GroupCard {
                configs.forEachIndexed { index, config ->
                    ListRow(
                        title = config.name,
                        subtitle = listOf(config.model, config.voice).filter { it.isNotBlank() }
                            .joinToString(" · ").ifBlank { config.endpoint },
                        first = index == 0,
                        showIcon = false,
                        value = "Not connected",
                        chevron = false,
                    )
                    ListRow(
                        title = "Test endpoint",
                        subtitle = config.endpoint.ifBlank { "Not set" },
                        showIcon = false,
                        chevron = false,
                        onClick = {
                            testResult = "Testing ${config.name}…"
                            scope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    VoiceEndpointTest.probe(config.endpoint)
                                }
                                testResult = "${config.name}: $result (reachability only — no realtime session was started; blocked on missing realtime session client)"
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
                            VoicePrefs.deleteRealtime(context, config.id)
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
            text = "Add realtime provider",
            onClick = {
                editing = VoicePrefs.RealtimeConfig()
                showForm = true
            },
            large = false,
        )

        if (showForm) {
            val draft = editing ?: VoicePrefs.RealtimeConfig()
            RealtimeForm(
                initial = draft,
                onSave = { saved ->
                    VoicePrefs.saveRealtime(context, saved)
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
private fun RealtimeForm(
    initial: VoicePrefs.RealtimeConfig,
    onSave: (VoicePrefs.RealtimeConfig) -> Unit,
    onCancel: () -> Unit,
) {
    val c = LocalShiinaColors.current
    var name by remember(initial.id) { mutableStateOf(initial.name) }
    var endpoint by remember(initial.id) { mutableStateOf(initial.endpoint) }
    var model by remember(initial.id) { mutableStateOf(initial.model) }
    var voice by remember(initial.id) { mutableStateOf(initial.voice) }
    var apiKey by remember(initial.id) { mutableStateOf(initial.apiKey) }
    var problem by remember { mutableStateOf<String?>(null) }

    GroupLabel(if (initial.name.isBlank()) "New realtime provider" else "Edit realtime provider")
    GroupCard {
        VoiceTextField("Name", name, { name = it })
        VoiceTextField("Endpoint (wss://… or https://…)", endpoint, { endpoint = it })
        VoiceTextField("Model", model, { model = it })
        VoiceTextField("Voice", voice, { voice = it })
        VoiceTextField("API key (stored encrypted)", apiKey, { apiKey = it }, secret = true)
        Text(
            "Validation only: name, endpoint and model are required to save. Saving does not connect — transport is not wired in this build.",
            style = ShiinaType.Caption,
            color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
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
        text = "Save provider",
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
                        voice = voice.trim(),
                        apiKey = apiKey,
                    )
                )
            }
        },
        large = false,
    )
    ShiinaButton(text = "Cancel", onClick = onCancel, large = false)
}

/** Named screen for P160 (routes to [RealtimeVoiceRoot]). */
@Composable
fun RealtimeVoiceScreen(onBack: () -> Unit) = RealtimeVoiceRoot(onBack)
