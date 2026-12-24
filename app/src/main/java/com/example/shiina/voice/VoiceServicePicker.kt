package com.example.shiina.voice

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * One shared picker/editor for saved voice services (checklist #31/#32/#33).
 *
 * The three voice pages used to carry their own endpoint/model/key forms:
 * Speech input edited [VoicePrefs.VendorSttConfig] rows, Voice services
 * edited [VoicePrefs.CustomVoiceService] rows, and Read aloud detoured to
 * the whole Voice services page to add a provider. All three now render
 * through this file: [VoiceServicePickerGroup] (pick one, test, edit,
 * delete) and [VoiceServiceEditorForm] (the one endpoint/model/key form).
 *
 * IMP-059: persistence is now unified for STT — [VoicePrefs.loadSttServices]
 * merges the vendor and custom STT stores, so a service added on Voice
 * services appears in Speech input (and vice versa). Sealed-key format
 * (`apiKeySealed`) and prefs keys are unchanged; fallback semantics were
 * wired in the controllers (IMP-059). A
 * service is shown through the small [VoiceServiceEntry] projection; the
 * editor writes back through the caller's existing save function only.
 * STT entries project to [VoicePrefs.VendorSttConfig] for the vendor
 * handshake/listen paths; TTS entries stay
 * [VoicePrefs.CustomVoiceService] and keep the honest HTTP reachability
 * probe / provider synthesis.
 */

/** Display projection of one saved service, regardless of which store holds it. */
internal data class VoiceServiceEntry(
    val id: String,
    val name: String,
    val kind: String,
    val endpoint: String,
    val model: String,
    val apiKey: String,
    val enabled: Boolean,
    val language: String = "",
    val vendorKind: String = "",
)

/** STT projection: a [VoiceServiceEntry] as the config the vendor protocols consume. */
internal fun VoiceServiceEntry.toVendorSttConfig(): VoicePrefs.VendorSttConfig =
    VoicePrefs.VendorSttConfig(
        id = id,
        kind = vendorKind,
        name = name,
        endpoint = endpoint,
        model = model,
        language = language,
        apiKey = apiKey,
    )

/** TTS projection: a [VoiceServiceEntry] as the custom service the read-aloud player consumes. */
internal fun VoiceServiceEntry.toCustomVoiceService(): VoicePrefs.CustomVoiceService =
    VoicePrefs.CustomVoiceService(
        id = id,
        name = name,
        kind = kind,
        endpoint = endpoint,
        model = model,
        apiKey = apiKey,
        enabled = enabled,
        language = language,
    )

internal fun VoicePrefs.VendorSttConfig.toEntry(): VoiceServiceEntry = VoiceServiceEntry(
    id = id,
    name = name,
    kind = VoicePrefs.CustomVoiceService.SPEECH_TO_TEXT,
    endpoint = endpoint,
    model = model,
    apiKey = apiKey,
    enabled = endpoint.isNotBlank(),
    language = language,
    vendorKind = kind,
)

internal fun VoicePrefs.CustomVoiceService.toEntry(): VoiceServiceEntry = VoiceServiceEntry(
    id = id,
    name = name,
    kind = kind,
    endpoint = endpoint,
    model = model,
    apiKey = apiKey,
    enabled = enabled,
    language = language,
)

/**
 * The one service editor (Name / Kind / Endpoint / Model / Language / Key /
 * Enabled), used inline by all three voice pages. STT drafts
 * ([showLanguage]) keep the vendor-language radios and the vendor-kind
 * detection note; the API key field stays secret (masked) exactly as
 * before. [onSave] is the caller's existing store save — this editor
 * never writes prefs itself, and validation is the same
 * [VoiceEndpointTest.validationProblems] gate the old forms used.
 */
@Composable
internal fun VoiceServiceEditorForm(
    initial: VoiceServiceEntry,
    showKind: Boolean,
    showLanguage: Boolean,
    isNew: Boolean,
    newLabel: String,
    editLabel: String,
    saveTitle: String,
    saveSubtitle: String?,
    onSave: (VoiceServiceEntry) -> Unit,
    onCancel: () -> Unit,
) {
    // Keyed by the editing instance (not the entry id): a new draft carries a
    // fresh random id each time "Add provider" is tapped, and re-editing a
    // different service must not resurrect the previous draft's fields.
    val c = LocalShiinaColors.current
    val formKey = "${initial.id}:${if (isNew) "new" else "edit"}"
    var name by remember(formKey) { mutableStateOf(initial.name) }
    var kind by remember(formKey) { mutableStateOf(initial.kind) }
    var endpoint by remember(formKey) { mutableStateOf(initial.endpoint) }
    var model by remember(formKey) { mutableStateOf(initial.model) }
    var language by remember(formKey) { mutableStateOf(initial.language) }
    var apiKey by remember(formKey) { mutableStateOf(initial.apiKey) }
    var enabled by remember(formKey) { mutableStateOf(initial.enabled) }
    var problem by remember { mutableStateOf<String?>(null) }

    GroupLabel(if (isNew) newLabel else editLabel)
    GroupCard {
        VoiceTextField("Name", name, { name = it })
        if (showKind) {
            ListRow(
                title = "Kind",
                subtitle = kind,
                first = true,
                showIcon = false,
                chevron = false,
                trailing = {
                    ShiinaSwitch(
                        kind == VoicePrefs.CustomVoiceService.TEXT_TO_SPEECH,
                        onCheckedChange = { toTts ->
                            kind = if (toTts) VoicePrefs.CustomVoiceService.TEXT_TO_SPEECH
                            else VoicePrefs.CustomVoiceService.SPEECH_TO_TEXT
                        },
                    )
                },
            )
        }
        VoiceTextField(
            if (showLanguage) "Endpoint (wss://... Doubao/Bailian, ws://... Fun-ASR)" else "Endpoint (https://…)",
            endpoint,
            { endpoint = it },
        )
        VoiceTextField("Model", model, { model = it })
        if (showLanguage) {
            VoiceTextField("Language (e.g. en-US)", language, { language = it })
            Text(
                "Live vendor protocols send Auto, Chinese, English, Japanese, Cantonese or Korean; any other saved tag falls back to Auto at listen time.",
                style = ShiinaType.Caption, color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            vendorLanguageOptions().forEachIndexed { idx, (label, tag) ->
                RadioRow(title = label, subtitle = tag.ifBlank { null }, selected = language == tag, plain = true, first = idx == 0, onClick = { language = tag })
            }
            Text(
                "Vendor kind is detected from the endpoint, model and name: a DashScope endpoint or Bailian model is Bailian; a ByteDance endpoint, a Doubao resource id, or a name containing Doubao/volc is Doubao (binary v3); anything else is self-hosted Fun-ASR. Behind a custom Doubao endpoint, include Doubao in the name.",
                style = ShiinaType.Caption, color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        VoiceTextField("API key (stored encrypted)", apiKey, { apiKey = it }, secret = true)
        if (!showLanguage) {
            ListRow(
                title = "Enabled",
                showIcon = false,
                chevron = false,
                trailing = { ShiinaSwitch(enabled, onCheckedChange = { enabled = it }) },
            )
        }
        if (problem != null) {
            Text(
                problem!!,
                style = ShiinaType.Caption, color = c.bad,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
    ListRow(
        title = saveTitle,
        subtitle = saveSubtitle,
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
                        kind = kind,
                        endpoint = endpoint.trim(),
                        model = model.trim(),
                        language = language.trim(),
                        apiKey = apiKey,
                        enabled = enabled,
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

/**
 * One grouped service block: a [GroupLabel] + [GroupCard].
 *
 * Pickable pages (Speech input, Read aloud) get a radio header; the
 * canonical Voice services list gets a plain header row with the enable
 * switch trailing ([pickable] = false). The test row carries its
 * "no audio sent" copy in its subtitle and is shown only where the caller
 * shows it ([showTest]) — Speech input and Read aloud test the selected
 * service only, exactly as before. [trailingRows] holds page-specific
 * rows under the selected service (listen, voice name, speed).
 */
@Composable
internal fun VoiceServicePickerGroup(
    entry: VoiceServiceEntry,
    groupTitle: String,
    pickable: Boolean,
    selected: Boolean = false,
    selectable: Boolean = true,
    radioTitle: String = entry.name,
    radioSubtitle: String,
    radioOnClick: () -> Unit = {},
    onEnabledChange: ((Boolean) -> Unit)? = null,
    showTest: Boolean = true,
    testTitle: String,
    testSubtitle: String,
    testValue: String? = null,
    onTest: () -> Unit = {},
    trailingRows: @Composable () -> Unit = {},
    onEdit: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    GroupLabel(groupTitle)
    GroupCard {
        if (pickable) {
            RadioRow(
                title = radioTitle,
                subtitle = radioSubtitle,
                selected = selected,
                enabled = selectable,
                plain = true,
                first = true,
                onClick = radioOnClick,
            )
        } else {
            ListRow(
                title = entry.name,
                subtitle = radioSubtitle,
                first = true,
                showIcon = false,
                chevron = false,
                trailing = {
                    if (onEnabledChange != null) {
                        ShiinaSwitch(entry.enabled, onCheckedChange = onEnabledChange)
                    }
                },
            )
        }
        trailingRows()
        if (showTest) {
            ListRow(
                title = testTitle,
                subtitle = testSubtitle,
                showIcon = false,
                chevron = false,
                value = testValue,
                onClick = onTest,
            )
        }
        if (onEdit != null) {
            ListRow(title = "Edit", showIcon = false, chevron = false, onClick = onEdit)
        }
        if (onDelete != null) {
            ListRow(title = "Delete", showIcon = false, danger = true, chevron = false, onClick = onDelete)
        }
    }
}

/** "Add provider" row that opens the shared editor inline on the current page. */
@Composable
internal fun VoiceServiceAddRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    ListRow(
        title = title,
        subtitle = subtitle,
        first = true,
        showIcon = false,
        chevron = false,
        onClick = onClick,
    )
}
