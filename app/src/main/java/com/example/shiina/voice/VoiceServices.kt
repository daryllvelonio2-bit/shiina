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
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Custom voice services + fallback (P158): the one canonical list of
 * user-declared STT/TTS endpoints, persisted in [VoicePrefs] (keys sealed),
 * plus the STT/TTS fallback toggles. Speech input (#31) and Read aloud
 * (#32) only *pick* from this list through the shared
 * [VoiceServicePickerGroup]; adding/editing happens through the shared
 * [VoiceServiceEditorForm] on each page, with this page as the canonical
 * home. STT "Test endpoint" runs a real protocol handshake
 * ([VendorAsrRouting.probe] over a [VoicePrefs.VendorSttConfig] built from
 * the service — no audio sent); TTS services keep the honest HTTP
 * reachability probe only.
 */
@Composable
fun VoiceServicesRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableStateOf(0) }
    var editing by remember { mutableStateOf<VoiceServiceEntry?>(null) }
    var showForm by remember { mutableStateOf(false) }
    // IMP-073: system Back closes the inline form instead of popping this page.
    androidx.activity.compose.BackHandler(enabled = showForm) { showForm = false }
    var editingIsNew by remember { mutableStateOf(false) }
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
            services.forEachIndexed { index, service ->
                val entry = service.toEntry()
                val subtitle = listOf(service.kind, service.model).filter { it.isNotBlank() }
                    .joinToString(" · ").ifBlank { service.endpoint }
                VoiceServicePickerGroup(
                    entry = entry,
                    groupTitle = service.name,
                    pickable = false,
                    radioSubtitle = subtitle,
                    onEnabledChange = { enabled ->
                        VoicePrefs.setCustomServiceEnabled(context, service.id, enabled)
                        tick++
                    },
                    showTest = true,
                    testTitle = "Test endpoint",
                    testSubtitle = service.endpoint.ifBlank { "Not set" },
                    onTest = {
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
                    onEdit = { editing = entry; editingIsNew = false; showForm = true },
                    onDelete = {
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
                editing = VoicePrefs.CustomVoiceService().toEntry()
                editingIsNew = true
                showForm = true
            },
            large = false,
        )

        if (showForm) {
            val draft = editing ?: VoicePrefs.CustomVoiceService().toEntry()
            VoiceServiceEditorForm(
                initial = draft,
                showKind = true,
                showLanguage = false,
                isNew = editingIsNew,
                newLabel = "New custom service",
                editLabel = "Edit custom service",
                saveTitle = "Save service",
                saveSubtitle = null,
                onSave = { saved ->
                    VoicePrefs.saveCustomService(context, saved.toCustomVoiceService())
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
        GroupLabel("Fallback")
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
    }
}

/** Named screen for P158 (routes to [VoiceServicesRoot]). */
@Composable
fun VoiceServicesScreen(onBack: () -> Unit) = VoiceServicesRoot(onBack)

/**
 * Checklist #34 dedupe: the one Voice catalog is the installed-TTS-engine
 * page (`Feature.VOICE` → `VoiceCatalogPage` in `settings/FeaturePages.kt`).
 * The former `VoiceCatalogScreen` here reused the same "Voice catalog"
 * title for a read-only custom-services list that only forwarded to
 * [VoiceServicesRoot] — a second home for the same services job with no
 * callers. Custom services stay single-homed in [VoiceServicesRoot]
 * ([VoicePrefs.loadCustomServices] unchanged); nothing routed here.
 *
 * IMP-059: STT rows added here are merged into Speech input via
 * [VoicePrefs.loadSttServices]; fallback toggles are consumed by the STT/TTS
 * controllers (see VoiceSource / ReadAloudController).
 */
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
