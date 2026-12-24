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
import com.example.shiina.ui.components.SelectChip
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
            cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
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

/** Which half of the merged saved-task dialog is showing. */
enum class SavedTaskDialogMode { Edit, Fill }

/**
 * The one saved-task dialog (checklist #13): Edit and Fill are near-identical
 * forms, so they share a single dialog with an Edit/Fill mode switch instead
 * of two separate dialogs. The template text and the per-blank fill values
 * live in this one dialog, so switching mode never loses either draft.
 *
 * Edit mode (formerly `SavedTaskEditorDialog`): title + instructions, with a
 * "Insert a blank" helper that appends `{{name}}` at the cursor and moves the
 * cursor onto it. Confirm saves through [SavedTaskStore] (Edit mode only);
 * nothing is run here.
 *
 * Fill mode (formerly `TaskFillDialog`): one field per distinct blank in the
 * current template, a live preview, and confirm returns the filled string
 * ONLY via [onFill]; [SavedTaskStore] is never touched in Fill mode, so the
 * stored template cannot be mutated by filling it. Cancel (or dismiss) invokes
 * [onDismiss] and nothing else — the caller's draft/composer is untouched
 * because this dialog holds no reference to it.
 *
 * Callers pass a stored task ([existing] with a real id) to get both modes.
 * A brand-new task (`existing == null`) has nothing to fill yet, and a bare
 * title+template (composer "+") has no stored record to edit, so those entry
 * points open on their own mode with the other segment hidden rather than
 * offered-then-broken.
 * [SavedTaskDialogMode] is public only so the [TaskFillDialog] entry point in
 * `ChatComposer.kt` can name the Fill mode without a second dialog type.
 */
@Composable
fun SavedTaskDialog(
    existing: SavedTask?,
    initialMode: SavedTaskDialogMode,
    showEdit: Boolean,
    showFill: Boolean,
    onDismiss: () -> Unit,
    onSaved: (SavedTask) -> Unit,
    onFill: (String) -> Unit,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    var title by remember(existing?.id) { mutableStateOf(existing?.title.orEmpty()) }
    var instructions by remember(existing?.id) {
        mutableStateOf(TextFieldValue(existing?.instructions.orEmpty()))
    }
    var fieldName by remember(existing?.id) { mutableStateOf("") }
    var mode by remember(existing?.id, initialMode) { mutableStateOf(initialMode) }
    var values by remember(existing?.id) { mutableStateOf(emptyMap<String, String>()) }
    val parsed = remember(instructions.text) { BlanksEngine.parse(instructions.text) }
    val filled = remember(instructions.text, values) {
        if (parsed.fields.isEmpty()) instructions.text else BlanksEngine.fill(instructions.text, values)
    }
    val fillComplete = !parsed.overLimit && parsed.fields.all { !values[it].isNullOrBlank() }
    val canSwitch = showEdit && showFill
    val dialogTitle = when {
        existing == null -> "New saved task"
        mode == SavedTaskDialogMode.Fill -> title.ifBlank { "Saved task" }
        else -> "Edit saved task"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = { Text(dialogTitle, style = ShiinaType.Title, color = c.ink) },
        text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
                if (canSwitch) {
                    Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                        SelectChip("Edit", selected = mode == SavedTaskDialogMode.Edit) {
                            mode = SavedTaskDialogMode.Edit
                        }
                        SelectChip("Fill", selected = mode == SavedTaskDialogMode.Fill) {
                            mode = SavedTaskDialogMode.Fill
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
                if (mode == SavedTaskDialogMode.Edit) {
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
                            cursorBrush = androidx.compose.ui.graphics.SolidColor(c2.accent),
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
                                cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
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
                        Spacer(Modifier.width(8.dp))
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
                } else {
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
                    if (filled != null && filled != instructions.text) {
                        Spacer(Modifier.height(12.dp))
                        Text("Preview", style = ShiinaType.Label, color = c.ink2)
                        Spacer(Modifier.height(6.dp))
                        Text(filled, style = ShiinaType.Caption, color = c.ink2)
                    }
                }
            }
        },
        confirmButton = {
            if (mode == SavedTaskDialogMode.Edit) {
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
            } else {
                TextButton(
                    enabled = fillComplete && filled != null,
                    onClick = { filled?.let(onFill) },
                ) { Text("Fill task", color = c.accent) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = c.ink) } },
        properties = DialogProperties(dismissOnClickOutside = false),
    )
}

/**
 * Editor entry point into [SavedTaskDialog]: opens on Edit (the former
 * `SavedTaskEditorDialog`). An existing task can switch to Fill; a new task
 * has nothing to fill until it is saved, so Fill is hidden.
 */
@Composable
fun SavedTaskEditorDialog(
    existing: SavedTask?,
    onDismiss: () -> Unit,
    onSaved: (SavedTask) -> Unit,
) {
    SavedTaskDialog(
        existing = existing,
        initialMode = SavedTaskDialogMode.Edit,
        showEdit = true,
        showFill = existing != null,
        onDismiss = onDismiss,
        onSaved = onSaved,
        onFill = {},
    )
}

/**
 * Fill entry point into [SavedTaskDialog]: opens on Fill (the former
 * `TaskFillDialog`). Only a stored [SavedTask] carries both modes; a bare
 * title+template (composer "+") has nothing to edit, so Edit is hidden and
 * the template is shown exactly as passed.
 */
@Composable
fun TaskFillDialog(
    title: String,
    template: String,
    onDismiss: () -> Unit,
    onFill: (String) -> Unit,
) {
    SavedTaskDialog(
        existing = SavedTask(id = FILL_ONLY_TASK_ID, title = title, instructions = template),
        initialMode = SavedTaskDialogMode.Fill,
        showEdit = false,
        showFill = true,
        onDismiss = onDismiss,
        onSaved = {},
        onFill = onFill,
    )
}

private const val FILL_ONLY_TASK_ID = "__fill_only__"

/** Pure result holder so a caller can keep a filled draft out of the composer until confirmed. */
data class FilledTaskResult(val text: String, val cursorOffset: Int)

/** Where a confirmed blank-fill lands (IMP-103: Fill vs Run-now semantics). */
enum class FillOutcome {
    /** Confirm only put the filled text into the composer draft (row tap / Fill). */
    DraftOnly,

    /** Confirm both filled the blanks AND executed the task immediately (Run). */
    RunNow,
}

/**
 * IMP-103: decide what a confirmed fill does. Pure + testable so the
 * Run-after-fill behavior does not depend on Compose state.
 *
 * [fillForRun] is the intent tracked in `SavedTasksRoot` when the fill
 * dialog was opened: true only when it came from the row's **Run**
 * action. A plain row tap (or a dialog re-opened for editing) leaves it
 * false, so confirming fills the draft only. The executed text is the
 * filled string itself — Run never re-opens the template.
 */
internal fun resolveFillOutcome(fillForRun: Boolean, filledText: String): FillOutcome =
    if (fillForRun && filledText.isNotBlank()) FillOutcome.RunNow else FillOutcome.DraftOnly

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
 *
 * IMP-103 Fill vs Run-now: opening the fill dialog from a plain row tap
 * leaves [fillForRun] false (confirm → draft only), while the **Run**
 * action sets it true so confirming the blanks executes the filled task
 * immediately via [onRunTask] (see [resolveFillOutcome]). Cancel always
 * clears the intent without running or drafting anything.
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
    // IMP-103: why the fill dialog is open. Row tap → fill the draft only;
    // Run → fill then execute. Tracked here so confirm can branch honestly.
    var fillForRun by remember { mutableStateOf(false) }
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
                                        fields.isNotEmpty() -> {
                                            // IMP-103: plain tap = Fill (draft
                                            // only), never a silent run.
                                            fillForRun = false
                                            filling = task
                                        }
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
                                    ShiinaIcons.ChevronRight, contentDescription = null,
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
                                    Icon(ShiinaIcons.ChevronUp, contentDescription = "Move up", tint = if (index > 0) c.ink2 else c.ink3)
                                    Text("Up", color = if (index > 0) c.ink2 else c.ink3)
                                }
                                TextButton(
                                    enabled = index < tasks.lastIndex,
                                    onClick = { SavedTaskStore.move(context, task.id, up = false); refresh() },
                                ) {
                                    Icon(ShiinaIcons.ChevronDown, contentDescription = "Move down", tint = if (index < tasks.lastIndex) c.ink2 else c.ink3)
                                    Text("Down", color = if (index < tasks.lastIndex) c.ink2 else c.ink3)
                                }
                                if (onRunTask != null) {
                                    TextButton(onClick = {
                                        if (fields.isNotEmpty()) {
                                            // IMP-103: Run on a blanked task
                                            // opens the fill dialog in
                                            // fill-for-run mode, so confirming
                                            // executes (it previously only
                                            // filled the draft).
                                            fillForRun = true
                                            filling = task
                                        } else onRunTask(task)
                                    }) {
                                        Icon(ShiinaIcons.Chats, contentDescription = null, tint = c.accent)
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
                        Icon(ShiinaIcons.Plus, contentDescription = null, tint = c.ink2, modifier = Modifier.size(24.dp))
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
            onDismiss = {
                // IMP-103: cancel never runs and never drafts; the
                // fill-for-run intent clears with the dialog.
                filling = null
                fillForRun = false
            },
            onFill = { text ->
                filling = null
                val forRun = fillForRun
                fillForRun = false
                when (resolveFillOutcome(forRun, text)) {
                    FillOutcome.RunNow -> {
                        // IMP-103: Run-after-fill executes the FILLED text
                        // immediately (the host navigates to chat and
                        // sends); the template itself is never mutated.
                        onRunTask?.invoke(task.copy(instructions = text)) ?: onFillDraft(text)
                    }
                    FillOutcome.DraftOnly -> onFillDraft(text)
                }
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
