package com.example.shiina.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.shiina.core.learn.memory.MemoryItem
import com.example.shiina.core.learn.memory.MemoryKind
import com.example.shiina.core.learn.memory.MemorySource
import com.example.shiina.core.learn.memory.TaskMemory
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/**
 * The memory page (P143/P144).
 *
 * Mount contract for the host (agent 1): call [MemoryRoot]`(onBack)` —
 * e.g. replace the `Feature.MEMORY` branch's placeholder with
 * `MemoryRoot(onBack = { pop() })`, or mount it from any route that
 * should show memories. It reads through [MemoryRuntime] only (the
 * encrypted store); nothing here touches the memory files directly.
 *
 * Sections map 1:1 onto core's [MemoryKind] taxonomy:
 * fact → "About you", preference → "Preferences",
 * procedure → "Ways of doing things".
 * Task summaries (P144) are a collapsed, read-only "Past jobs" section
 * from the same runtime's task-memory store — never mixed into the
 * memory items above.
 */
@Composable
fun MemoryRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val runtime = remember(context) { MemoryRuntime.of(context) }
    MemoryScreen(runtime = runtime, onBack = onBack)
}

@Composable
fun MemoryScreen(runtime: MemoryRuntime, onBack: () -> Unit) {
    val colors = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    val items by runtime.items().collectAsState(initial = emptyList())
    var taskSummaries by remember { mutableStateOf<List<TaskMemory>>(emptyList()) }
    var pastJobsExpanded by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<MemoryItem?>(null) }
    var deleting by remember { mutableStateOf<MemoryItem?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        // First store access decrypts on IO; never block composition.
        taskSummaries = withContext(Dispatchers.IO) {
            runCatching {
                val store = runtime.taskMemory()
                store.reloadIfNeeded()
                store.items.value.sortedByDescending { it.createdAt }
            }.getOrDefault(emptyList())
        }
    }

    PlainPage(title = "Memory", onBack = onBack) {
        val byKind = items.groupBy { it.kind }

        MemorySection(
            label = "About you",
            items = byKind[MemoryKind.fact].orEmpty(),
            onEdit = { editing = it },
            onDelete = { deleting = it },
        )
        MemorySection(
            label = "Preferences",
            items = byKind[MemoryKind.preference].orEmpty(),
            onEdit = { editing = it },
            onDelete = { deleting = it },
        )
        MemorySection(
            label = "Ways of doing things",
            items = byKind[MemoryKind.procedure].orEmpty(),
            onEdit = { editing = it },
            onDelete = { deleting = it },
        )

        if (items.isEmpty()) {
            FooterNote("Nothing remembered yet. When you ask Shiina to remember something, it will appear here.")
        }

        // P144: task memory sits in its own collapsed section — it is a
        // machine-written experience cache, not user memory, so it is
        // listed read-only and never mixed into the sections above.
        Spacer(Modifier.height(8.dp))
        GroupLabel(if (pastJobsExpanded) "Past jobs ▾" else "Past jobs ▸")
        GroupCard {
            Row(
                modifier = Modifier.fillMaxWidth().clickable { pastJobsExpanded = !pastJobsExpanded }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (taskSummaries.isEmpty()) "No past jobs recorded"
                    else "${taskSummaries.size} past job${if (taskSummaries.size == 1) "" else "s"}",
                    style = ShiinaType.Body, color = colors.ink, modifier = Modifier.weight(1f),
                )
                Text(if (pastJobsExpanded) "Hide" else "Show", style = ShiinaType.Caption, color = colors.accent)
            }
            if (pastJobsExpanded) {
                taskSummaries.take(50).forEachIndexed { idx, t ->
                    ListRow(
                        title = t.goal.ifBlank { "(untitled job)" },
                        subtitle = buildString {
                            append(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(t.createdAt)))
                            if (t.conclusion.isNotBlank()) append(" · ${t.conclusion}")
                            val sites = (t.sites + t.apps).filter { it.isNotBlank() }
                            if (sites.isNotEmpty()) append("\n${sites.joinToString(", ")}")
                        },
                        first = idx == 0, chevron = false,
                    )
                }
                if (taskSummaries.size > 50) {
                    FooterNote("Showing the 50 most recent of ${taskSummaries.size}.")
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { confirmClear = true }) {
                Text(
                    "Clear all memory", style = ShiinaType.Caption,
                    color = if (items.isEmpty() && taskSummaries.isEmpty()) colors.ink3 else colors.bad,
                )
            }
        }
        notice?.let { FooterNote(it) }
        FooterNote("Memories are stored only on this device, encrypted.")
    }

    editing?.let { item ->
        EditMemoryDialog(
            item = item,
            onDismiss = { editing = null },
            onSave = { content, kind ->
                editing = null
                scope.launch(Dispatchers.IO) {
                    // update() rewrites content/source but keeps kind; a kind
                    // change is an explicit forget+add (new item, same words).
                    val outcome = withContext(Dispatchers.IO) {
                        runCatching {
                            val store = runtime.store()
                            store.reloadIfNeeded()
                            if (kind == item.kind) {
                                store.update(
                                    id = item.id, content = content, keywords = null,
                                    source = MemorySource(type = "manual", quote = content, atMs = System.currentTimeMillis()),
                                    userAsked = true,
                                ).exceptionOrNull()?.let { throw it }
                            } else {
                                val added = store.add(
                                    kind = kind, content = content, keywords = item.keywords,
                                    source = MemorySource(type = "manual", quote = content, atMs = System.currentTimeMillis()),
                                    userAsked = true,
                                )
                                added.exceptionOrNull()?.let { throw it }
                                store.forget(item.id).exceptionOrNull()?.let { throw it }
                            }
                        }
                    }
                    notice = outcome.exceptionOrNull()?.let { "Could not save: ${it.message}" }
                }
            },
        )
    }

    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Forget this?", style = ShiinaType.Title, color = colors.ink) },
            text = { Text(item.content, style = ShiinaType.Body, color = colors.ink2) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    scope.launch(Dispatchers.IO) {
                        runCatching { runtime.store().reloadIfNeeded(); runtime.store().forget(item.id) }
                            .onFailure { notice = "Could not forget: ${it.message}" }
                    }
                }) { Text("Forget", color = colors.bad) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Keep", color = colors.ink2) } },
            containerColor = colors.surface,
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear all memory?", style = ShiinaType.Title, color = colors.ink) },
            text = {
                Text(
                    "This permanently deletes every memory and every past-job summary on this device. This cannot be undone.",
                    style = ShiinaType.Body, color = colors.ink2,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    scope.launch(Dispatchers.IO) {
                        runCatching { runtime.wipeAll() }
                            .onFailure { notice = "Could not clear: ${it.message}" }
                    }
                }) { Text("Clear all", color = colors.bad) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel", color = colors.ink2) } },
            containerColor = colors.surface,
        )
    }
}

@Composable
private fun MemorySection(
    label: String,
    items: List<MemoryItem>,
    onEdit: (MemoryItem) -> Unit,
    onDelete: (MemoryItem) -> Unit,
) {
    val colors = LocalShiinaColors.current
    GroupLabel(label)
    GroupCard {
        if (items.isEmpty()) {
            ListRow("Nothing here yet", chevron = false, first = true)
        } else {
            items.forEachIndexed { idx, item ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            item.content, style = ShiinaType.Body, color = colors.ink,
                            maxLines = 4, overflow = TextOverflow.Ellipsis,
                        )
                        val meta = buildString {
                            append(sourceLabel(item))
                            if (item.pinned) append(" · Pinned")
                            if (item.replaces != null) append(" · Updated")
                            append(" · ")
                            append(DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(item.updatedAt)))
                        }
                        Text(meta, style = ShiinaType.Caption, color = colors.ink3)
                        if (item.source.quote != null && item.source.quote != item.content) {
                            Text(
                                "You said: “${item.source.quote}”",
                                style = ShiinaType.Caption, color = colors.ink3, maxLines = 2,
                            )
                        }
                    }
                    IconButton(onClick = { onEdit(item) }) {
                        Icon(Icons.Filled.Edit, contentDescription = "Edit memory", tint = colors.ink3)
                    }
                    IconButton(onClick = { onDelete(item) }) {
                        Icon(Icons.Filled.Close, contentDescription = "Delete memory", tint = colors.bad)
                    }
                }
                if (idx < items.lastIndex) {
                    Spacer(
                        Modifier.fillMaxWidth().height(0.5.dp).background(colors.hair)
                            .padding(horizontal = 16.dp),
                    )
                }
            }
        }
    }
}

private fun sourceLabel(item: MemoryItem): String = when (item.source.type) {
    "user_said" -> "You said"
    "manual" -> "You wrote"
    "inferred" -> "Shiina inferred"
    else -> item.source.type.ifBlank { "Saved" }
}

@Composable
private fun EditMemoryDialog(
    item: MemoryItem,
    onDismiss: () -> Unit,
    onSave: (content: String, kind: MemoryKind) -> Unit,
) {
    val colors = LocalShiinaColors.current
    var text by remember(item.id) { mutableStateOf(item.content) }
    var kind by remember(item.id) { mutableStateOf(item.kind) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit memory", style = ShiinaType.Title, color = colors.ink) },
        text = {
            Column {
                BasicTextField(
                    value = text, onValueChange = { text = it }, singleLine = false,
                    textStyle = TextStyle(color = colors.ink, fontSize = ShiinaType.Body.fontSize),
                    cursorBrush = SolidColor(colors.accent),
                    modifier = Modifier.fillMaxWidth(),
                    decorationBox = { inner ->
                        if (text.isEmpty()) Text("Memory", style = ShiinaType.Body, color = colors.ink3)
                        inner()
                    },
                )
                Spacer(Modifier.height(10.dp))
                Text("Kind", style = ShiinaType.Label, color = colors.ink2)
                Spacer(Modifier.height(4.dp))
                MemoryKind.entries.forEach { k ->
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .clickable { kind = k }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            when (k) {
                                MemoryKind.fact -> "About you"
                                MemoryKind.preference -> "Preferences"
                                MemoryKind.procedure -> "Ways of doing things"
                            },
                            style = ShiinaType.Body,
                            color = if (k == kind) colors.ink else colors.ink3,
                            modifier = Modifier.weight(1f),
                        )
                        if (k == kind) {
                            Text("✓", style = ShiinaType.Body, color = colors.accent)
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Saved through the encrypted memory store. Changing the kind keeps your wording.",
                    style = ShiinaType.Hint, color = colors.ink3,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(text.trim(), kind) },
                enabled = text.trim().isNotEmpty(),
            ) { Text("Save", color = colors.accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = colors.ink2) } },
        containerColor = colors.surface,
    )
}
