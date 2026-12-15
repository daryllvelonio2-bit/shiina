package com.example.shiina.voice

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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Speech-to-text models (P153): the live on-device row from
 * [VoiceInputController]'s real capability flags, plus persisted vendor STT
 * configs (name / endpoint / model / language; key sealed in [VoicePrefs]).
 * "Test" is an endpoint reachability probe only — no audio is sent and no
 * transcript is faked.
 */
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

    PlainPage(title = "Speech models", onBack = onBack) {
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
                        subtitle = listOf(config.model, config.language).filter { it.isNotBlank() }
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
                                val result = withContext(Dispatchers.IO) {
                                    VoiceEndpointTest.probe(config.endpoint)
                                }
                                testResult = "${config.name}: $result"
                                testingId = null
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
        VoiceTextField("Endpoint (https://…)", endpoint, { endpoint = it })
        VoiceTextField("Model", model, { model = it })
        VoiceTextField("Language (e.g. en-US)", language, { language = it })
        Text("Language picker", style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        SpeechLanguages.OPTIONS.forEach { (label, tag) ->
            RadioRow(title = label, subtitle = tag.ifBlank { null }, selected = language == tag, onClick = { language = tag })
        }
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


/** Named screen for P153 (routes to [SpeechModelRoot]). */
@Composable
fun SpeechModelScreen(onBack: () -> Unit) = SpeechModelRoot(onBack)
