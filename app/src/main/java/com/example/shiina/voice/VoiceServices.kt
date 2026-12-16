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
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Custom voice services + fallback (P158): user-declared STT/TTS endpoints,
 * persisted in [VoicePrefs] (keys sealed), plus the STT/TTS fallback
 * toggles. STT services are routed live through the vendor protocols in
 * this package: "Test endpoint" runs a real protocol handshake
 * ([VendorAsrRouting.probe] over a [VoicePrefs.VendorSttConfig] built from
 * the service — no audio sent), and a live session for the same config is
 * [vendorSttSession] (config -> protocol -> transport -> partials/final).
 * TTS services keep the honest HTTP reachability probe only. Blocked-host:
 * no screen here starts a live STT session for a custom service (that
 * surface lives on SpeechModels / a chat hold-to-talk host outside
 * `voice/`), and realtime (P160) remains blocked — see `RealtimeVoice.kt`.
 */
@Composable
fun VoiceServicesRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableStateOf(0) }
    var editing by remember { mutableStateOf<VoicePrefs.CustomVoiceService?>(null) }
    var showForm by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }

    PlainPage(title = "Voice services", onBack = onBack) {
        GroupLabel("Custom services")
        val services = remember(tick) { VoicePrefs.loadCustomServices(context) }
        if (services.isEmpty()) {
            GroupCard {
                Text(
                    "No custom voice services yet. Add your own speech-to-text or text-to-speech endpoint; the key is kept encrypted on this phone.",
                    style = ShiinaType.Caption,
                    color = c.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        } else {
            GroupCard {
                services.forEachIndexed { index, service ->
                    ListRow(
                        title = service.name,
                        subtitle = listOf(service.kind, service.model).filter { it.isNotBlank() }
                            .joinToString(" · ").ifBlank { service.endpoint },
                        first = index == 0,
                        showIcon = false,
                        chevron = false,
                        trailing = {
                            ShiinaSwitch(service.enabled, onCheckedChange = { enabled ->
                                VoicePrefs.setCustomServiceEnabled(context, service.id, enabled)
                                tick++
                            })
                        },
                    )
                    ListRow(
                        title = "Test endpoint",
                        subtitle = service.endpoint.ifBlank { "Not set" },
                        showIcon = false,
                        chevron = false,
                        onClick = {
                            testResult = "Testing ${service.name}…"
                            scope.launch {
                                testResult = if (service.kind == VoicePrefs.CustomVoiceService.SPEECH_TO_TEXT) {
                                    val config = VoicePrefs.VendorSttConfig(
                                        name = service.name,
                                        endpoint = service.endpoint,
                                        model = service.model,
                                        apiKey = service.apiKey,
                                    )
                                    val outcome = runCatching {
                                        withContext(Dispatchers.IO) { VendorAsrRouting.probe(config) }
                                    }
                                    outcome.fold(
                                        onSuccess = { "${service.name}: vendor handshake OK (${VendorAsrRouting.kindOf(config)}) — no audio was sent." },
                                        onFailure = { e -> "${service.name}: vendor probe failed — ${e.message ?: e.javaClass.simpleName}" },
                                    )
                                } else {
                                    val result = withContext(Dispatchers.IO) {
                                        VoiceEndpointTest.probe(service.endpoint)
                                    }
                                    "${service.name}: $result"
                                }
                            }
                        },
                    )
                    ListRow(
                        title = "Edit",
                        showIcon = false,
                        chevron = false,
                        onClick = {
                            editing = service
                            showForm = true
                        },
                    )
                    ListRow(
                        title = "Delete",
                        showIcon = false,
                        danger = true,
                        chevron = false,
                        onClick = {
                            VoicePrefs.deleteCustomService(context, service.id)
                            tick++
                            if (editing?.id == service.id) {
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
            text = "Add custom service",
            onClick = {
                editing = VoicePrefs.CustomVoiceService()
                showForm = true
            },
            large = false,
        )

        if (showForm) {
            val draft = editing ?: VoicePrefs.CustomVoiceService()
            CustomServiceForm(
                initial = draft,
                onSave = { saved ->
                    VoicePrefs.saveCustomService(context, saved)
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

        var fallbackStt by remember(tick) { mutableStateOf(VoicePrefs.getFallbackStt(context)) }
        var fallbackTts by remember(tick) { mutableStateOf(VoicePrefs.getFallbackTts(context)) }
        GroupCard(
            note = "When on, a failed service falls back to the next configured option (including the phone's built-in recognizer/engine where available).",
        ) {
            ListRow(
                title = "Fall back for speech to text",
                subtitle = "Use the next STT service when one fails",
                first = true,
                showIcon = false,
                chevron = false,
                trailing = {
                    ShiinaSwitch(fallbackStt, onCheckedChange = { on ->
                        fallbackStt = on
                        VoicePrefs.setFallbackStt(context, on)
                    })
                },
            )
            ListRow(
                title = "Fall back for text to speech",
                subtitle = "Use the next TTS option when one fails",
                showIcon = false,
                chevron = false,
                trailing = {
                    ShiinaSwitch(fallbackTts, onCheckedChange = { on ->
                        fallbackTts = on
                        VoicePrefs.setFallbackTts(context, on)
                    })
                },
            )
        }
        RowValue("")
    }
}

@Composable
private fun CustomServiceForm(
    initial: VoicePrefs.CustomVoiceService,
    onSave: (VoicePrefs.CustomVoiceService) -> Unit,
    onCancel: () -> Unit,
) {
    val c = LocalShiinaColors.current
    var name by remember(initial.id) { mutableStateOf(initial.name) }
    var kind by remember(initial.id) { mutableStateOf(initial.kind) }
    var endpoint by remember(initial.id) { mutableStateOf(initial.endpoint) }
    var model by remember(initial.id) { mutableStateOf(initial.model) }
    var apiKey by remember(initial.id) { mutableStateOf(initial.apiKey) }
    var enabled by remember(initial.id) { mutableStateOf(initial.enabled) }
    var problem by remember { mutableStateOf<String?>(null) }

    GroupLabel(if (initial.name.isBlank()) "New custom service" else "Edit custom service")
    GroupCard {
        VoiceTextField("Name", name, { name = it })
        ListRow(
            title = "Kind",
            subtitle = kind,
            first = true,
            showIcon = false,
            chevron = false,
            trailing = {
                ShiinaSwitch(kind == VoicePrefs.CustomVoiceService.TEXT_TO_SPEECH, onCheckedChange = { toTts ->
                    kind = if (toTts) VoicePrefs.CustomVoiceService.TEXT_TO_SPEECH
                    else VoicePrefs.CustomVoiceService.SPEECH_TO_TEXT
                })
            },
        )
        VoiceTextField("Endpoint (https://…)", endpoint, { endpoint = it })
        VoiceTextField("Model", model, { model = it })
        VoiceTextField("API key (stored encrypted)", apiKey, { apiKey = it }, secret = true)
        ListRow(
            title = "Enabled",
            showIcon = false,
            chevron = false,
            trailing = { ShiinaSwitch(enabled, onCheckedChange = { enabled = it }) },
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
        text = "Save service",
        onClick = {
            val problems = VoiceEndpointTest.validationProblems(name, endpoint, model)
            if (problems.isNotEmpty()) {
                problem = problems.joinToString(" ")
            } else {
                onSave(
                    initial.copy(
                        name = name.trim(),
                        kind = kind,
                        endpoint = endpoint.trim(),
                        model = model.trim(),
                        apiKey = apiKey,
                        enabled = enabled,
                    )
                )
            }
        },
        large = false,
    )
    ShiinaButton(text = "Cancel", onClick = onCancel, large = false)
}

/** Named screen for P158 (routes to [VoiceServicesRoot]). */
@Composable
fun VoiceServicesScreen(onBack: () -> Unit) = VoiceServicesRoot(onBack)

/**
 * Catalog of the same persisted custom services (P158 host name
 * VoiceCatalogScreen): lists [VoicePrefs.loadCustomServices] and opens the
 * services screen to add/edit. No second store is kept here.
 */
@Composable
fun VoiceCatalogScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    var showServices by remember { mutableStateOf(false) }
    if (showServices) { VoiceServicesRoot(onBack = onBack); return }
    PlainPage(title = "Voice catalog", onBack = onBack) {
        GroupLabel("Custom services")
        val services = remember(context) { VoicePrefs.loadCustomServices(context) }
        GroupCard {
            if (services.isEmpty()) {
                Text("No custom voice services yet.", style = ShiinaType.Caption, color = c.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
            } else services.forEachIndexed { i, svc ->
                ListRow(title = svc.name, subtitle = listOf(svc.kind, svc.model).filter { it.isNotBlank() }.joinToString(" \u00b7 ").ifBlank { svc.endpoint },
                    first = i == 0, showIcon = false, value = if (svc.enabled) "On" else "Off", chevron = false)
            }
        }
        ShiinaButton(text = "Manage services", onClick = { showServices = true }, large = false)
        RowValue("")
    }
}

@Composable
fun VoiceFallbackSection() {
    val context = LocalContext.current
    var fallbackStt by remember(context) { mutableStateOf(VoicePrefs.getFallbackStt(context)) }
    var fallbackTts by remember(context) { mutableStateOf(VoicePrefs.getFallbackTts(context)) }
    GroupLabel("Fallback")
    GroupCard(note = "When on, a failed service falls back to the next configured option (including the phone built-in where available).") {
        ListRow(title = "Fall back for speech to text", subtitle = "Use the next STT service when one fails", first = true, showIcon = false, chevron = false,
            trailing = { ShiinaSwitch(fallbackStt, onCheckedChange = { fallbackStt = it; VoicePrefs.setFallbackStt(context, it) }) })
        ListRow(title = "Fall back for text to speech", subtitle = "Use the next TTS option when one fails", showIcon = false, chevron = false,
            trailing = { ShiinaSwitch(fallbackTts, onCheckedChange = { fallbackTts = it; VoicePrefs.setFallbackTts(context, it) }) })
    }
}
