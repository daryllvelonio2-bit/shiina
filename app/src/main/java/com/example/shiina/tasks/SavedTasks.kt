package com.example.shiina.tasks

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType

/**
 * Shared card text field matching the Settings form look (no new text-field
 * component invented): bordered surface box, hint text, Body style.
 */
@Composable
internal fun TaskTextField(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    minLines: Int = 1,
    maxLines: Int = 6,
) {
    val c = LocalShiinaColors.current
    BoxField(modifier) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            textStyle = ShiinaType.Body.copy(color = c.ink),
            minLines = minLines,
            maxLines = maxLines,
            decorationBox = { inner ->
                Column {
                    if (value.isEmpty()) Text(hint, style = ShiinaType.Body, color = c.ink3)
                    inner()
                }
            },
        )
    }
}

@Composable
internal fun BoxField(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val c = LocalShiinaColors.current
    androidx.compose.foundation.layout.Box(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.surface)
            .border(0.5.dp, c.hair, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) { content() }
}

/**
 * Saved-task editor dialog (P88): title + instructions, with a
 * "Insert a blank" helper that appends `{{name}}` at the cursor and, when
 * there is exactly one new blank, moves the cursor onto it.
 *
 * Saves through [SavedTaskStore] and invokes [onSaved] with the stored task.
 * Stores through the store only — never runs anything.
 */
@Composable
fun SavedTaskEditorDialog(
    existing: SavedTask?,
    onDismiss: () -> Unit,
    onSaved: (SavedTask) -> Unit,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    var title by remember(existing?.id) { mutableStateOf(existing?.title.orEmpty()) }
    var instructions by remember(existing?.id) {
        mutableStateOf(TextFieldValue(existing?.instructions.orEmpty()))
    }
    var fieldName by remember(existing?.id) { mutableStateOf("") }
    val parsed = remember(instructions.text) { BlanksEngine.parse(instructions.text) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = { Text(if (existing == null) "New saved task" else "Edit saved task", style = ShiinaType.Title, color = c.ink) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                Text("Title", style = ShiinaType.Label, color = c.ink2)
                Spacer(Modifier.height(6.dp))
                TaskTextField(title, { title = it }, "e.g. Summarise a meeting")
                Spacer(Modifier.height(12.dp))
                Text("Instructions", style = ShiinaType.Label, color = c.ink2)
                Spacer(Modifier.height(6.dp))
                // Raw text is what gets stored; markers stay literal {{name}}.
                val c2 = c
                BoxField {
                    BasicTextField(
                        value = instructions,
                        onValueChange = { instructions = it },
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = ShiinaType.Body.copy(color = c2.ink),
                        minLines = 4,
                        maxLines = 10,
                        decorationBox = { inner ->
                            Column {
                                if (instructions.text.isEmpty()) {
                                    Text("Write the task. Use {{name}} for parts you fill in each time.", style = ShiinaType.Body, color = c2.ink3)
                                }
                                inner()
                            }
                        },
                    )
                }
                if (parsed.overLimit) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Too many blanks — at most ${BlanksEngine.MAX_FIELDS} different names (you have ${parsed.distinctCount}).",
                        style = ShiinaType.Caption, color = c.bad,
                    )
                } else if (parsed.fields.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text("Blanks: " + parsed.fields.joinToString(", ") { BlanksEngine.plain("{{$it}}") },
                        style = ShiinaType.Caption, color = c.ink3)
                }
                Spacer(Modifier.height(12.dp))
                Text("Insert a blank", style = ShiinaType.Label, color = c.ink2)
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BoxField(Modifier.weight(1f)) {
                        BasicTextField(
                            value = fieldName,
                            onValueChange = { fieldName = it },
                            singleLine = true,
                            textStyle = ShiinaType.Body.copy(color = c.ink),
                            decorationBox = { inner ->
                                Column {
                                    if (fieldName.isEmpty()) Text("Blank name", style = ShiinaType.Body, color = c.ink3)
                                    inner()
                                }
                            },
                        )
                    }
                    Spacer(Modifier.weight(1f).padding(horizontal = 4.dp))
                    TextButton(
                        enabled = BlanksEngine.validName(fieldName.trim()),
                        onClick = {
                            val name = fieldName.trim()
                            val cursor = instructions.selection.start.coerceIn(0, instructions.text.length)
                            val marker = "{{$name}}"
                            val newText = instructions.text.substring(0, cursor) + marker + instructions.text.substring(cursor)
                            instructions = TextFieldValue(newText, TextRange(cursor + marker.length))
                            fieldName = ""
                        },
                    ) { Text("Insert", color = c.accent) }
                }
                if (fieldName.isNotEmpty() && !BlanksEngine.validName(fieldName.trim())) {
                    Text("A blank name is 1–${BlanksEngine.NAME_MAX} characters, no { } or line breaks.",
                        style = ShiinaType.Caption, color = c.bad)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = instructions.text.isNotBlank() && !parsed.overLimit,
                onClick = {
                    val base = existing ?: SavedTask(id = "", title = "", instructions = "")
                    val saved = SavedTaskStore.save(
                        context,
                        base.copy(title = title.trim(), instructions = instructions.text),
                    )
                    onSaved(saved)
                    onDismiss()
                },
            ) { Text("Save", color = c.accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = c.ink) } },
        properties = DialogProperties(dismissOnClickOutside = false),
    )
}

/**
 * Fill dialog (P91): asks for a value per distinct blank, previews the
 * filled instructions, and returns the filled string ONLY via [onFill].
 *
 * Cancel (or dismiss) invokes [onDismiss] and nothing else — the caller's
 * draft/composer is untouched because this dialog holds no reference to it.
 * The stored template is never mutated; [BlanksEngine.fill] is pure.
 */
@Composable
fun TaskFillDialog(
    title: String,
    template: String,
    onDismiss: () -> Unit,
    onFill: (String) -> Unit,
) {
    val c = LocalShiinaColors.current
    val parsed = remember(template) { BlanksEngine.parse(template) }
    var values by remember(template) { mutableStateOf(emptyMap<String, String>()) }
    val filled = remember(template, values) {
        if (parsed.fields.isEmpty()) template else BlanksEngine.fill(template, values)
    }
    val complete = !parsed.overLimit && parsed.fields.all { !values[it].isNullOrBlank() }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = { Text(title, style = ShiinaType.Title, color = c.ink) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                if (parsed.overLimit) {
                    Text("This task has ${parsed.distinctCount} different blanks; at most ${BlanksEngine.MAX_FIELDS} can be filled.",
                        style = ShiinaType.Caption, color = c.bad)
                } else if (parsed.fields.isEmpty()) {
                    Text("This task has no blanks.", style = ShiinaType.Caption, color = c.ink3)
                }
                parsed.fields.take(BlanksEngine.MAX_FIELDS).forEachIndexed { index, field ->
                    if (index > 0) Spacer(Modifier.height(10.dp))
                    Text(field, style = ShiinaType.Label, color = c.ink2)
                    Spacer(Modifier.height(6.dp))
                    TaskTextField(
                        values[field].orEmpty(),
                        { text -> values = values + (field to text) },
                        "Fill $field",
                    )
                }
                if (filled != null && filled != template) {
                    Spacer(Modifier.height(12.dp))
                    Text("Preview", style = ShiinaType.Label, color = c.ink2)
                    Spacer(Modifier.height(6.dp))
                    Text(filled, style = ShiinaType.Caption, color = c.ink2)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = complete && filled != null,
                onClick = { filled?.let(onFill) },
            ) { Text("Fill task", color = c.accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = c.ink) } },
        properties = DialogProperties(dismissOnClickOutside = false),
    )
}

/** Pure result holder so a caller can keep a filled draft out of the composer until confirmed. */
data class FilledTaskResult(val text: String, val cursorOffset: Int)

/**
 * "Save as task" from a message (P89): pre-fills title + instructions from
 * the message text. Host wires the long-press action to show this dialog;
 * [onSaved] receives the stored task. Saving is the only side effect.
 */
@Composable
fun SaveAsTaskDialog(
    messageText: String,
    onDismiss: () -> Unit,
    onSaved: (SavedTask) -> Unit,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    var title by remember(messageText) { mutableStateOf("") }
    var instructions by remember(messageText) { mutableStateOf(messageText) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = { Text("Save as task", style = ShiinaType.Title, color = c.ink) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                Text("Title", style = ShiinaType.Label, color = c.ink2)
                Spacer(Modifier.height(6.dp))
                TaskTextField(title, { title = it }, "Task title")
                Spacer(Modifier.height(12.dp))
                Text("Instructions", style = ShiinaType.Label, color = c.ink2)
                Spacer(Modifier.height(6.dp))
                TaskTextField(instructions, { instructions = it }, "Instructions", minLines = 4, maxLines = 10)
                val fields = BlanksEngine.fields(instructions)
                if (fields.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text("Blanks: " + fields.joinToString(", "), style = ShiinaType.Caption, color = c.ink3)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = instructions.isNotBlank(),
                onClick = {
                    val saved = SavedTaskStore.upsert(context, title.trim(), instructions.trim())
                    onSaved(saved)
                    onDismiss()
                },
            ) { Text("Save task", color = c.accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = c.ink) } },
        properties = DialogProperties(dismissOnClickOutside = false),
    )
}

/**
 * Saved tasks root (P87): list with enable toggle, up/down reorder,
 * edit, delete confirm, and tap actions. Reachable from the drawer
 * ("Saved tasks") and Settings ("Saved tasks").
 *
 * Tap behaviour, in order:
 * 1. Blanked task (has `{{name}}` blanks) → [TaskFillDialog]; confirming
 *    calls [onFillDraft] with the filled text. Cancel leaves the draft alone.
 * 2. Plain task → [onFillDraft] with its instructions (fills composer for editing).
 * 3. When [onRunTask] is non-null, each row also shows a "Run" action that
 *    invokes it with the filled/plain instructions as a [SavedTask] copy;
 *    when null, no run affordance is shown (never faked).
 */
@Composable
fun SavedTasksRoot(
    onBack: () -> Unit,
    onFillDraft: (String) -> Unit = {},
    onRunTask: ((SavedTask) -> Unit)? = null,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    var tick by remember { mutableStateOf(0) }
    val tasks = remember(tick) { SavedTaskStore.load(context) }
    var editing by remember { mutableStateOf<SavedTask?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<SavedTask?>(null) }
    var filling by remember { mutableStateOf<SavedTask?>(null) }
    var editMode by remember { mutableStateOf(false) }

    fun refresh() { tick++ }

    PlainPage(
        title = "Saved tasks",
        onBack = onBack,
        right = {
            Text(
                if (editMode) "Done" else "Edit",
                style = ShiinaType.Body, color = c.ink,
                modifier = Modifier.clickable { editMode = !editMode }.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        },
    ) {
        if (tasks.isEmpty()) {
            GroupCard {
                Column(Modifier.padding(16.dp)) {
                    Text("No saved tasks yet.", style = ShiinaType.Body, color = c.ink2)
                    Spacer(Modifier.height(6.dp))
                    Text("Save a message as a task, or create one above. Use {{name}} for parts you fill in each time.",
                        style = ShiinaType.Caption, color = c.ink3)
                }
            }
        } else {
            GroupCard {
                tasks.forEachIndexed { index, task ->
                    val fields = BlanksEngine.fields(task.instructions)
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            androidx.compose.foundation.layout.Box(
                                Modifier.size(30.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(ShiinaIcons.Bubble, contentDescription = null, tint = c.ink2, modifier = Modifier.size(24.dp))
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(
                                Modifier.weight(1f).clickable {
                                    when {
                                        fields.isNotEmpty() -> filling = task
                                        else -> onFillDraft(task.instructions)
                                    }
                                },
                            ) {
                                Text(
                                    task.title.ifBlank { "Untitled task" },
                                    style = ShiinaType.Body.copy(color = if (task.enabled) c.ink else c.ink3),
                                    maxLines = 1,
                                )
                                Text(
                                    BlanksEngine.plain(task.instructions).take(120),
                                    style = ShiinaType.Caption, color = c.ink3, maxLines = 1,
                                )
                                if (editMode && fields.isNotEmpty()) {
                                    Text(
                                        fields.joinToString(" · ") { BlanksEngine.plain("{{$it}}") },
                                        style = ShiinaType.Caption, color = c.ink3,
                                    )
                                }
                            }
                            if (!editMode) {
                                Icon(
                                    Icons.Filled.KeyboardArrowRight, contentDescription = null,
                                    tint = c.ink3.copy(alpha = 0.6f), modifier = Modifier.size(18.dp),
                                )
                            } else {
                                ShiinaSwitch(
                                    checked = task.enabled,
                                    onCheckedChange = { on ->
                                        SavedTaskStore.setEnabled(context, task.id, on)
                                        refresh()
                                    },
                                )
                            }
                        }
                        if (editMode) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(onClick = { editing = task }) { Text("Edit", color = c.ink2) }
                                TextButton(
                                    enabled = index > 0,
                                    onClick = { SavedTaskStore.move(context, task.id, up = true); refresh() },
                                ) {
                                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Move up", tint = if (index > 0) c.ink2 else c.ink3)
                                    Text("Up", color = if (index > 0) c.ink2 else c.ink3)
                                }
                                TextButton(
                                    enabled = index < tasks.lastIndex,
                                    onClick = { SavedTaskStore.move(context, task.id, up = false); refresh() },
                                ) {
                                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Move down", tint = if (index < tasks.lastIndex) c.ink2 else c.ink3)
                                    Text("Down", color = if (index < tasks.lastIndex) c.ink2 else c.ink3)
                                }
                                if (onRunTask != null) {
                                    TextButton(onClick = {
                                        if (fields.isNotEmpty()) filling = task
                                        else onRunTask(task)
                                    }) {
                                        Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null, tint = c.accent)
                                        Text("Run", color = c.accent)
                                    }
                                }
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick = { deleting = task }) { Text("Delete", color = c.bad) }
                            }
                        }
                        BoxDivider()
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { creating = true }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.foundation.layout.Box(
                        Modifier.size(30.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, tint = c.ink2, modifier = Modifier.size(24.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Text("Add task", style = ShiinaType.Body, color = c.ink)
                }
            }
        }
        FooterNoteTasks()
    }

    if (creating) {
        SavedTaskEditorDialog(
            existing = null,
            onDismiss = { creating = false },
            onSaved = { refresh() },
        )
    }
    editing?.let { task ->
        SavedTaskEditorDialog(
            existing = task,
            onDismiss = { editing = null },
            onSaved = { refresh() },
        )
    }
    filling?.let { task ->
        TaskFillDialog(
            title = task.title.ifBlank { "Saved task" },
            template = task.instructions,
            onDismiss = { filling = null },
            onFill = { text ->
                filling = null
                onFillDraft(text)
            },
        )
    }
    deleting?.let { task ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            containerColor = c.surface,
            title = { Text(task.title.ifBlank { "Saved task" }, style = ShiinaType.Title, color = c.ink) },
            text = { Text("Delete this saved task? This cannot be undone.", style = ShiinaType.Body, color = c.ink2) },
            confirmButton = {
                TextButton(onClick = {
                    SavedTaskStore.remove(context, task.id)
                    deleting = null
                    refresh()
                }) { Text("Delete", color = c.bad) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel", color = c.ink) } },
        )
    }
}

@Composable
private fun BoxDivider() {
    val c = LocalShiinaColors.current
    androidx.compose.foundation.layout.Box(
        Modifier.fillMaxWidth().padding(start = 16.dp).height(0.5.dp).background(c.hair),
    )
}

@Composable
private fun FooterNoteTasks() {
    Text(
        "Tap a task to start a new chat with it in the input; you send it when ready. To change, delete or reorder, tap Edit.",
        style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}
