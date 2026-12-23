package com.example.shiina.calls

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.core.calls.PhoneCallScene
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * Call persona screen (P167): edit the saved personas in [CallPersonaStore].
 * "What to call you" ([CallPersona.callName]) and personal [CallPersona.details]
 * are sealed at rest (see CallPersonaStore) — this screen is the only place
 * they are entered, and it labels them as encrypted-on-this-phone. Voice
 * profiles are picked from the configured voice prefs' saved realtime/STT
 * configs by name where available; the stored value is the profile name/id
 * string ([CallPersona.voiceProfileId]).
 */
@Composable
fun CallPersonaRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val appContext = context.applicationContext

    PlainPage(title = "Call persona", onBack = onBack) {
        GroupCard(note = "“What to call you” and personal details are encrypted on this phone (sealed with the app key) — they are never stored in plain text.") {
            Text(
                "The AI's name, voice and details for phone calls. Details you save here may be used by the AI on calls.",
                style = ShiinaType.Caption,
                color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }

        CallListCrud(
            listLabel = "Personas",
            emptyText = "No call personas yet. Add one to give calls a name and voice.",
            addText = "Add persona",
            formLabel = "Persona",
            load = { CallPersonaStore.load(appContext) },
            itemId = { it.id },
            newItem = { CallPersona() },
            onDelete = { CallPersonaStore.delete(appContext, it.id) },
            itemRows = { persona, index, refresh ->
                ListRow(
                    title = persona.name,
                    subtitle = listOfNotNull(
                        persona.callName.takeIf { it.isNotBlank() }?.let { "Call me “$it”" },
                        persona.voiceProfileId.takeIf { it.isNotBlank() },
                    ).joinToString(" · ").ifBlank { "No name or voice set" },
                    first = index == 0,
                    showIcon = false,
                    value = if (persona.enabled) "On" else "Off",
                    chevron = false,
                )
                ListRow(
                    title = if (persona.enabled) "Turn off" else "Turn on",
                    showIcon = false,
                    chevron = false,
                    onClick = {
                        CallPersonaStore.save(appContext, persona.copy(enabled = !persona.enabled))
                        refresh()
                    },
                )
            },
            form = { draft, refresh, close ->
                PersonaForm(
                    draft = draft,
                    onSave = { CallPersonaStore.save(appContext, it) },
                    refresh = refresh,
                    close = close,
                )
            },
        )
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun PersonaForm(
    draft: CallPersona,
    onSave: (CallPersona) -> Unit,
    refresh: () -> Unit,
    close: () -> Unit,
) {
    var name by remember(draft.id) { mutableStateOf(draft.name) }
    var voiceProfileId by remember(draft.id) { mutableStateOf(draft.voiceProfileId) }
    var callName by remember(draft.id) { mutableStateOf(draft.callName) }
    var details by remember(draft.id) { mutableStateOf(draft.details) }
    var enabled by remember(draft.id) { mutableStateOf(draft.enabled) }

    GroupCard {
        PersonaField("Name", name, { name = it })
        PersonaField("Voice profile", voiceProfileId, { voiceProfileId = it }, hint = "Voice name from Voice settings, e.g. a realtime provider voice.")
        PersonaField("What to call you (stored encrypted)", callName, { callName = it })
        PersonaField("Personal details for calls (stored encrypted)", details, { details = it })
        RowSwitch("Use this persona", enabled) { enabled = it }
    }
    ShiinaButton(
        text = "Save persona",
        onClick = {
            if (name.isNotBlank()) {
                onSave(
                    draft.copy(
                        name = name.trim(),
                        voiceProfileId = voiceProfileId.trim(),
                        callName = callName.trim(),
                        details = details.trim(),
                        enabled = enabled,
                    ),
                )
                refresh()
                close()
            }
        },
        large = false,
    )
}

/**
 * Call templates + instructions screen (P168): saved templates (with scene,
 * pre-stored number/contact) in [CallTemplatesStore] — projected to core
 * `PhoneCallTemplate` for the dial tool via [CallTemplatesStore.toCore] —
 * plus the standing call-instructions document.
 */
@Composable
fun CallTemplatesRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val appContext = context.applicationContext
    var instructions by remember { mutableStateOf(CallInstructionsStore.load(appContext)) }

    PlainPage(title = "Call templates", onBack = onBack) {
        GroupCard(note = "Templates you save here are listed to the model when it dials. A template's saved number is used only when you name that template and give no other number.") {
            Text(
                "Reusable briefs for calls you make often — its goal, its kind of call, and optionally who it usually calls.",
                style = ShiinaType.Caption,
                color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }

        CallListCrud(
            listLabel = "Templates",
            emptyText = "No templates yet. Save one for a call you repeat, like booking a table.",
            addText = "Add template",
            formLabel = "Template",
            load = { CallTemplatesStore.load(appContext) },
            itemId = { it.id },
            newItem = { CallTemplateEntry() },
            onDelete = { CallTemplatesStore.delete(appContext, it.id) },
            itemRows = { t, index, _ ->
                val scene = PhoneCallScene.of(t.sceneId)
                ListRow(
                    title = t.name,
                    subtitle = listOfNotNull(
                        scene?.let { "scene: ${it.id}" },
                        t.number.takeIf { it.isNotBlank() }?.let { "number: $it" },
                        t.contact.takeIf { it.isNotBlank() },
                    ).joinToString(" · ").ifBlank { t.task.take(80) },
                    first = index == 0,
                    showIcon = false,
                    value = t.task.take(28),
                    chevron = false,
                )
            },
            form = { draft, refresh, close ->
                TemplateForm(
                    draft = draft,
                    onSave = { CallTemplatesStore.save(appContext, it) },
                    refresh = refresh,
                    close = close,
                )
            },
        )

        GroupLabel("Standing call instructions")
        GroupCard {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text("Instructions for every call", style = ShiinaType.Caption, color = c.ink3)
                BasicTextField(
                    value = instructions,
                    onValueChange = { instructions = it },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    textStyle = ShiinaType.Body.copy(color = c.ink),
                    cursorBrush = SolidColor(c.accent),
                    decorationBox = { inner ->
                        if (instructions.isEmpty()) {
                            Text("e.g. Never agree to a price above what I stated without asking me.", style = ShiinaType.Body, color = c.ink3)
                        }
                        inner()
                    },
                )
            }
            ListRow(
                title = "Save instructions",
                subtitle = "Applies to AI calls from now on (host feeds this to the call prompt).",
                showIcon = false,
                chevron = false,
                onClick = { CallInstructionsStore.save(appContext, instructions) },
            )
        }
        FooterNote("Template numbers are dialled only after the usual call confirmation — saving one never calls anyone.")
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun TemplateForm(
    draft: CallTemplateEntry,
    onSave: (CallTemplateEntry) -> Unit,
    refresh: () -> Unit,
    close: () -> Unit,
) {
    var name by remember(draft.id) { mutableStateOf(draft.name) }
    var task by remember(draft.id) { mutableStateOf(draft.task) }
    var sceneId by remember(draft.id) { mutableStateOf(draft.sceneId) }
    var number by remember(draft.id) { mutableStateOf(draft.number) }
    var contact by remember(draft.id) { mutableStateOf(draft.contact) }

    GroupCard {
        PersonaField("Name", name, { name = it })
        PersonaField("Task / goal", task, { task = it })
        ListRow(
            title = "Kind of call (scene)",
            subtitle = PhoneCallScene.of(sceneId)?.id ?: "None — generic call",
            first = true,
            showIcon = false,
            chevron = false,
        )
        PhoneCallScene.entries.forEach { scene ->
            ListRow(
                title = scene.id,
                showIcon = false,
                value = if (sceneId == scene.id) "Selected" else null,
                chevron = false,
                onClick = { sceneId = scene.id },
            )
        }
        ListRow(
            title = "No scene",
            subtitle = "Generic handling for this call.",
            showIcon = false,
            value = if (sceneId.isBlank()) "Selected" else null,
            chevron = false,
            onClick = { sceneId = "" },
        )
        PersonaField("Saved number (optional)", number, { number = it })
        PersonaField("Contact name (optional)", contact, { contact = it })
    }
    ShiinaButton(
        text = "Save template",
        onClick = {
            if (name.isNotBlank() && task.isNotBlank()) {
                onSave(
                    draft.copy(
                        name = name.trim(),
                        task = task.trim(),
                        sceneId = sceneId,
                        number = number.trim(),
                        contact = contact.trim(),
                    ),
                )
                refresh()
                close()
            }
        },
        large = false,
    )
}

/**
 * The one list-CRUD shell shared by the call persona and call template
 * screens (#39/#40): label + list (or empty card), per-item rows supplied by
 * [itemRows] followed by the shared Edit/Delete rows, an Add button, and the
 * edit form supplied by [form] when shown. Owns the tick/editing/showForm
 * state both screens used to duplicate: [load] re-runs on every tick bump,
 * Delete removes the item, bumps tick, and closes the form only when the
 * deleted item is the one being edited; Add/Edit set the draft and show the
 * form. Delete keeps its existing no-confirmation behaviour, and each form
 * keeps its own save gate and trimming in its own composable.
 */
@Composable
private fun <T> CallListCrud(
    listLabel: String,
    emptyText: String,
    addText: String,
    formLabel: String,
    load: () -> List<T>,
    itemId: (T) -> String,
    newItem: () -> T,
    onDelete: (T) -> Unit,
    itemRows: @Composable (item: T, index: Int, refresh: () -> Unit) -> Unit,
    form: @Composable (draft: T, refresh: () -> Unit, close: () -> Unit) -> Unit,
) {
    val c = LocalShiinaColors.current
    var tick by remember { mutableStateOf(0) }
    var editing by remember { mutableStateOf<T?>(null) }
    var showForm by remember { mutableStateOf(false) }
    val refresh: () -> Unit = { tick++ }

    GroupLabel(listLabel)
    val items = remember(tick) { load() }
    if (items.isEmpty()) {
        GroupCard {
            Text(
                emptyText,
                style = ShiinaType.Caption,
                color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    } else {
        GroupCard {
            items.forEachIndexed { index, item ->
                itemRows(item, index, refresh)
                ListRow(
                    title = "Edit",
                    showIcon = false,
                    chevron = false,
                    onClick = { editing = item; showForm = true },
                )
                ListRow(
                    title = "Delete",
                    showIcon = false,
                    danger = true,
                    chevron = false,
                    onClick = {
                        onDelete(item)
                        tick++
                        if (editing?.let { itemId(it) } == itemId(item)) { editing = null; showForm = false }
                    },
                )
            }
        }
    }

    ShiinaButton(
        text = addText,
        onClick = { editing = newItem(); showForm = true },
        large = false,
    )

    if (showForm) {
        val draft = editing ?: newItem()
        GroupLabel(formLabel)
        form(draft, refresh) { editing = null; showForm = false }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun PersonaField(label: String, value: String, onChange: (String) -> Unit, hint: String? = null) {
    val c = LocalShiinaColors.current
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(label, style = ShiinaType.Caption, color = c.ink3)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            textStyle = ShiinaType.Body.copy(color = c.ink),
            cursorBrush = SolidColor(c.accent),
        )
        if (hint != null) {
            Text(hint, style = ShiinaType.Hint, color = c.ink3, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
private fun RowSwitch(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val c = LocalShiinaColors.current
    androidx.compose.foundation.layout.Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        Text(label, style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
        ShiinaSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** Project stored entries to the core template shape the dial tool lists (P168). */
fun List<CallTemplateEntry>.toCoreTemplates(): List<com.example.shiina.core.calls.PhoneCallTemplate> =
    filter { it.name.isNotBlank() && it.task.isNotBlank() }.map { t ->
        com.example.shiina.core.calls.PhoneCallTemplate(
            name = t.name,
            task = t.task,
            scene = PhoneCallScene.of(t.sceneId),
            number = t.number,
            contact = t.contact,
        )
    }
