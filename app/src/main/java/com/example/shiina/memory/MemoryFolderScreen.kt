package com.example.shiina.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.example.shiina.core.learn.memory.MetaView
import com.example.shiina.core.learn.memory.RecordScope
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * P5 memory folder browser: breadcrumb root → subfolders → records.
 * Folder = a scope (global / one session) or a user subfolder inside one.
 * Move = cut to the in-memory clipboard; Paste = move into this folder
 * (another scope/folder allowed). Clipboard lives in [MemoryClipboard]
 * (survives navigation, not process death).
 */
object MemoryClipboard {
    sealed interface Cut {
        data class Record(val from: RecordScope, val folder: String, val id: String) : Cut
        data class FolderCut(val from: RecordScope, val folder: String) : Cut
    }
    @Volatile var cut: Cut? = null
    @Volatile var revision = 0
}

@Composable
fun MemoryFolderRoot(
    scopeWire: String,
    onBack: () -> Unit,
    onOpenFolder: (String) -> Unit,
    onOpenSessionMemory: (String) -> Unit,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val scope = remember(scopeWire) { RecordScope.parse(scopeWire) }
    var tick by remember { mutableStateOf(0) }
    fun refresh() { tick++ }

    var folder by remember(scopeWire) { mutableStateOf("") }
    var records by remember(scopeWire, folder, tick) { mutableStateOf<List<MetaView>>(emptyList()) }
    var subs by remember(scopeWire, folder, tick) { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var menuFor by remember { mutableStateOf<String?>(null) } // record id or "folder:<path>"
    var creatingFolder by remember { mutableStateOf(false) }
    var creatingRecord by remember { mutableStateOf(false) }
    var renamingFolder by remember { mutableStateOf<String?>(null) }
    var deletingFolder by remember { mutableStateOf<String?>(null) }
    var deletingRecord by remember { mutableStateOf<MetaView?>(null) }
    var editingRecord by remember { mutableStateOf<MetaView?>(null) }
    var sessionPicker by remember { mutableStateOf(false) }

    LaunchedEffect(scopeWire, folder, tick) {
        withContext(Dispatchers.IO) {
            val db = MemoryRuntime.of(context).storeDb()
            records = db.forScope(scope, folder.ifBlank { null })
            subs = db.subfolders(scope, folder)
        }
    }

    fun db() = MemoryRuntime.of(context).storeDb()
    fun cutLabel(): String? = when (val cut = MemoryClipboard.cut) {
        is MemoryClipboard.Cut.Record -> "Cut: ${cut.id}"
        is MemoryClipboard.Cut.FolderCut -> "Cut folder: ${cut.folder}"
        null -> null
    }

    PlainPage(
        title = when (scope) {
            RecordScope.Global -> "Global memory"
            is RecordScope.Session -> "Session memory"
        },
        onBack = onBack,
        right = {
            Box(
                Modifier.size(40.dp)
                    .clickable(role = androidx.compose.ui.semantics.Role.Button) { menuFor = "root" },
                contentAlignment = Alignment.Center,
            ) {
                Text("⋯", style = ShiinaType.Body, color = c.ink)
            }
            Box {
                DropdownMenu(expanded = menuFor == "root", onDismissRequest = { menuFor = null }) {
                    DropdownMenuItem(text = { Text("New folder") }, onClick = { menuFor = null; creatingFolder = true })
                    DropdownMenuItem(text = { Text("New memory") }, onClick = { menuFor = null; creatingRecord = true })
                    if (MemoryClipboard.cut != null) {
                        DropdownMenuItem(text = { Text("Paste here") }, onClick = {
                            menuFor = null
                            val cut = MemoryClipboard.cut
                            if (cut != null) {
                                val d = db()
                                when (cut) {
                                    is MemoryClipboard.Cut.Record -> d.moveRecord(cut.from, cut.id, scope, folder)
                                    is MemoryClipboard.Cut.FolderCut -> d.moveFolder(cut.from, cut.folder, scope, folder)
                                }
                                MemoryClipboard.cut = null
                                refresh()
                            }
                        })
                    }
                    DropdownMenuItem(text = { Text("Paste to session…") }, onClick = { menuFor = null; sessionPicker = true })
                }
            }
        },
    ) {
        // Breadcrumb: root (Global / Session id) → … → current folder
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            val rootLabel = when (scope) {
                RecordScope.Global -> "Global"
                is RecordScope.Session -> "Session"
            }
            Text(
                rootLabel, style = ShiinaType.Label, color = if (folder.isEmpty()) c.ink else c.ink3,
                modifier = Modifier.clickable { folder = "" }.padding(horizontal = 4.dp),
            )
            if (folder.isNotEmpty()) {
                val parts = folder.split("/").filter { it.isNotBlank() }
                parts.forEachIndexed { i, part ->
                    Text(" › ", style = ShiinaType.Label, color = c.ink3)
                    val upto = parts.take(i + 1).joinToString("/")
                    Text(
                        part, style = ShiinaType.Label, color = if (upto == folder) c.ink else c.ink3,
                        modifier = Modifier.clickable { folder = upto }.padding(horizontal = 4.dp),
                    )
                }
            }
        }
        cutLabel()?.let { label ->
            Text(label, style = ShiinaType.Hint, color = c.accent, modifier = Modifier.padding(bottom = 8.dp))
        }
        if (subs.isEmpty() && records.isEmpty()) {
            GroupCard {
                Column(Modifier.padding(16.dp)) {
                    Text("Nothing here yet.", style = ShiinaType.Body, color = c.ink2)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Use ⋯ to add a folder or a memory. Memories saved in this session show up here.",
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                }
            }
        } else {
            GroupCard {
                // NOTE: plain Column, NOT LazyColumn — PlainPage already
                // scrolls (verticalScroll), so a LazyColumn here gets
                // infinite height constraints and crashes the app.
                Column {
                    subs.forEach { (path, count) ->
                        val name = path.substringAfterLast('/')
                        Box {
                            ListRow(
                                title = name,
                                subtitle = "$count memories",
                                icon = ShiinaIcons.Folder,
                                onClick = { folder = path },
                                trailing = {
                                    Box(
                                        Modifier.size(40.dp)
                                            .clickable(role = androidx.compose.ui.semantics.Role.Button) { menuFor = "folder:$path" },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text("⋯", style = ShiinaType.Body, color = c.ink3)
                                    }
                                },
                            )
                            DropdownMenu(expanded = menuFor == "folder:$path", onDismissRequest = { menuFor = null }) {
                                DropdownMenuItem(text = { Text("Open") }, onClick = { menuFor = null; folder = path })
                                DropdownMenuItem(text = { Text("Move") }, onClick = {
                                    menuFor = null
                                    MemoryClipboard.cut = MemoryClipboard.Cut.FolderCut(scope, path)
                                    refresh()
                                })
                                DropdownMenuItem(text = { Text("Rename") }, onClick = { menuFor = null; renamingFolder = path })
                                DropdownMenuItem(text = { Text("Delete") }, onClick = { menuFor = null; deletingFolder = path })
                            }
                        }
                    }
                    records.forEach { rec ->
                        Box {
                            ListRow(
                                title = "${rec.subject}.${rec.predicate}",
                                subtitle = rec.obj,
                                icon = ShiinaIcons.Doc,
                                onClick = { editingRecord = rec },
                                trailing = {
                                    Box(
                                        Modifier.size(40.dp)
                                            .clickable(role = androidx.compose.ui.semantics.Role.Button) { menuFor = rec.id },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text("⋯", style = ShiinaType.Body, color = c.ink3)
                                    }
                                },
                            )
                            DropdownMenu(expanded = menuFor == rec.id, onDismissRequest = { menuFor = null }) {
                                DropdownMenuItem(text = { Text(if (rec.pinned) "Unpin" else "Pin") }, onClick = {
                                    menuFor = null
                                    db().setPinned(scope, rec.id, !rec.pinned)
                                    refresh()
                                })
                                DropdownMenuItem(text = { Text("Edit") }, onClick = { menuFor = null; editingRecord = rec })
                                DropdownMenuItem(text = { Text("Move") }, onClick = {
                                    menuFor = null
                                    MemoryClipboard.cut = MemoryClipboard.Cut.Record(scope, rec.folder, rec.id)
                                    refresh()
                                })
                                DropdownMenuItem(text = { Text("Delete") }, onClick = { menuFor = null; deletingRecord = rec })
                            }
                        }
                    }
                }
            }
        }
    }

    if (creatingFolder) {
        NamePromptDialog("New folder", hint = "Folder name") { name ->
            creatingFolder = false
            if (name.isNotBlank()) {
                // IMP-152: creating a folder must NOT rename anything — the
                // old renameFolder(scope, "", path) moved every root record
                // into the new folder. Folders are paths; an empty folder
                // exists simply by being navigable-to.
                refresh()
            }
        }
    }
    if (creatingRecord) {
        MemoryRecordDialog(title = "New memory", initialSubject = "user", initialPredicate = "", initialObj = "") { subject, predicate, obj ->
            creatingRecord = false
            db().put(scope, com.example.shiina.core.learn.memory.MemoryRecord(
                id = "", subject = subject, predicate = predicate, obj = obj,
                folder = folder, sourceType = "manual", body = "$subject $predicate $obj",
            ))
            refresh()
        }
    }
    renamingFolder?.let { path ->
        NamePromptDialog("Rename folder", hint = path.substringAfterLast('/'), initial = path.substringAfterLast('/')) { name ->
            renamingFolder = null
            if (name.isNotBlank()) {
                val parent = path.substringBeforeLast('/', "")
                val target = if (parent.isBlank()) name.trim('/') else "$parent/${name.trim('/')}"
                db().renameFolder(scope, path, target)
                refresh()
            }
        }
    }
    deletingFolder?.let { path ->
        AlertDialog(
            onDismissRequest = { deletingFolder = null },
            title = { Text("Delete folder?") },
            text = { Text("“$path” and everything in it will be deleted.") },
            confirmButton = {
                TextButton(onClick = {
                    deletingFolder = null
                    db().deleteFolder(scope, path)
                    refresh()
                }) { Text("Delete", color = c.bad) }
            },
            dismissButton = { TextButton(onClick = { deletingFolder = null }) { Text("Cancel") } },
        )
    }
    deletingRecord?.let { rec ->
        AlertDialog(
            onDismissRequest = { deletingRecord = null },
            title = { Text("Delete memory?") },
            text = { Text("${rec.subject}.${rec.predicate} = ${rec.obj}") },
            confirmButton = {
                TextButton(onClick = {
                    deletingRecord = null
                    db().deleteRecord(scope, rec.id)
                    refresh()
                }) { Text("Delete", color = c.bad) }
            },
            dismissButton = { TextButton(onClick = { deletingRecord = null }) { Text("Cancel") } },
        )
    }
    editingRecord?.let { rec ->
        MemoryRecordDialog(
            title = "Edit memory",
            initialSubject = rec.subject, initialPredicate = rec.predicate, initialObj = rec.obj,
        ) { subject, predicate, obj ->
            editingRecord = null
            val full = db().readRecord(scope, rec.id)
            if (full != null) {
                db().put(scope, full.copy(subject = subject, predicate = predicate, obj = obj, body = "$subject $predicate $obj"))
            }
            refresh()
        }
    }
    if (sessionPicker) {
        SessionPickerDialog(
            onDismiss = { sessionPicker = false },
            onPick = { sessionId ->
                sessionPicker = false
                val cut = MemoryClipboard.cut ?: return@SessionPickerDialog
                val d = db()
                when (cut) {
                    is MemoryClipboard.Cut.Record -> d.moveRecord(cut.from, cut.id, RecordScope.Session(sessionId), "")
                    is MemoryClipboard.Cut.FolderCut -> d.moveFolder(cut.from, cut.folder, RecordScope.Session(sessionId), "")
                }
                MemoryClipboard.cut = null
                refresh()
            },
        )
    }
}

@Composable
private fun NamePromptDialog(
    title: String,
    hint: String,
    initial: String = "",
    onDismiss: () -> Unit = {},
    onConfirm: (String) -> Unit,
) {
    var value by remember { mutableStateOf(TextFieldValue(initial)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            BasicTextField(
                value = value,
                onValueChange = { value = it },
                textStyle = ShiinaType.Body.copy(color = LocalShiinaColors.current.ink),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                decorationBox = { inner ->
                    Box {
                        if (value.text.isEmpty()) Text(hint, style = ShiinaType.Body, color = LocalShiinaColors.current.ink3)
                        inner()
                    }
                },
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(value.text) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun MemoryRecordDialog(
    title: String,
    initialSubject: String,
    initialPredicate: String,
    initialObj: String,
    onDismiss: () -> Unit = {},
    onConfirm: (String, String, String) -> Unit,
) {
    var subject by remember { mutableStateOf(TextFieldValue(initialSubject)) }
    var predicate by remember { mutableStateOf(TextFieldValue(initialPredicate)) }
    var obj by remember { mutableStateOf(TextFieldValue(initialObj)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                LabeledField("Subject", subject) { subject = it }
                Spacer(Modifier.height(10.dp))
                LabeledField("Predicate", predicate) { predicate = it }
                Spacer(Modifier.height(10.dp))
                LabeledField("Value", obj) { obj = it }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(subject.text.trim(), predicate.text.trim(), obj.text.trim()) },
                enabled = subject.text.isNotBlank() && predicate.text.isNotBlank() && obj.text.isNotBlank(),
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun LabeledField(label: String, value: TextFieldValue, onChange: (TextFieldValue) -> Unit) {
    Column {
        Text(label, style = ShiinaType.Label, color = LocalShiinaColors.current.ink3)
        Spacer(Modifier.height(4.dp))
        BasicTextField(
            value = value,
            onValueChange = onChange,
            textStyle = ShiinaType.Body.copy(color = LocalShiinaColors.current.ink),
            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
        )
    }
}

@Composable
private fun SessionPickerDialog(onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val context = LocalContext.current
    val sessions = remember(context) { com.example.shiina.chat.ConversationStore.of(context).list() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Paste to session") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                LazyColumn {
                    items(sessions, key = { it.id }) { s ->
                        Text(
                            s.title.ifBlank { "New chat" },
                            style = ShiinaType.Body, color = LocalShiinaColors.current.ink,
                            modifier = Modifier.fillMaxWidth()
                                .clickable { onPick(s.id) }
                                .padding(horizontal = 8.dp, vertical = 12.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
