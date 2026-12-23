package com.example.shiina.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.shiina.core.learn.memory.MemoryItem
import com.example.shiina.core.learn.memory.MemoryKind
import com.example.shiina.core.learn.memory.MemorySource
import com.example.shiina.core.learn.memory.MemoryStatus
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.SearchField
import com.example.shiina.ui.components.SelectChip
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** User-facing memory categories offered when writing a memory by hand. */
private enum class MemoryCategory(val label: String, val kind: MemoryKind, val keyword: String) {
    AboutYou("About you", MemoryKind.fact, "category:about_you"),
    Preferences("Preferences", MemoryKind.preference, "category:preferences"),
    Projects("Projects", MemoryKind.fact, "category:projects"),
    Automation("Automation", MemoryKind.procedure, "category:automation"),
    HowTos("How-tos", MemoryKind.procedure, "category:how_tos"),
}

private fun categoryOf(item: MemoryItem): MemoryCategory =
    MemoryCategory.entries.firstOrNull { it.keyword in item.keywords }
        ?: when (item.kind) {
            MemoryKind.fact -> MemoryCategory.AboutYou
            MemoryKind.preference -> MemoryCategory.Preferences
            MemoryKind.procedure -> MemoryCategory.HowTos
        }

/**
 * The memory page (P143/P144).
 *
 * Mount contract for the host (agent 1): call [MemoryRoot]`(onBack)` —
 * e.g. replace the `Feature.MEMORY` branch's placeholder with
 * `MemoryRoot(onBack = { pop() })`, or mount it from any route that
 * should show memories. It reads through [MemoryRuntime] only (live
 * records in the SQLite store under `memory/memory.db` — plaintext
 * SQLite, but inside the backup-excluded `memory/` directory; the
 * legacy sealed blobs beside it are AES-GCM encrypted); nothing here
 * touches the memory files directly.
 *
 * With no memories the page is a single empty state — "Shiina doesn't
 * have any memories yet" plus a "Write one yourself" button — with a
 * search icon (only) in the top bar. With memories, they are grouped
 * under the five user-facing categories in [MemoryCategory], which map
 * onto core's three [MemoryKind]s (fact/preference/procedure); the
 * category is kept in the item's keywords so Projects/Automation stay
 * distinct in the list. Pending items are badged and counted (P150),
 * together with any skill import request queued in
 * [MemoryRuntime.openRequest] for the Skills import preview.
 * Task summaries (P144) are NOT listed here (Shiina parity): they are a
 * machine-written lookup cache ("do it like last time"), not user memory.
 * They live in the same runtime's encrypted task-memory store, are looked
 * up at run start, and are still deleted by "Clear all memory" below
 * ([MemoryRuntime.wipeAll] clears both stores).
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
    // P150: counts + queued import requests come from the same real store
    // (core MemoryStore via MemoryRuntime.items(), and the openRequest it owns).
    val counts = remember(items) { memoryCountsOf(items) }
    val openRequest by runtime.openRequest.collectAsState()
    val pendingImports = pendingImportRequestCount(openRequest)
    var editing by remember { mutableStateOf<MemoryItem?>(null) }
    var deleting by remember { mutableStateOf<MemoryItem?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var showSearch by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var showAdd by remember { mutableStateOf(false) }

    PlainPage(
        title = "Memory", onBack = onBack,
        right = {
            IconButton(onClick = {
                showSearch = !showSearch
                if (!showSearch) query = ""
            }) {
                Icon(ShiinaIcons.Search, contentDescription = "Search memories", tint = colors.ink)
            }
        },
    ) {
        // P6 pending inbox: saver proposals awaiting the 3-choice approval.
        PendingInboxSection(runtime = runtime)
        if (showSearch) {
            SearchField(value = query, onValueChange = { query = it }, placeholder = "Search memories")
            Spacer(Modifier.height(12.dp))
        }

        if (items.isEmpty()) {
            Spacer(Modifier.height(48.dp))
            Text(
                "Shiina doesn't have any memories yet",
                style = ShiinaType.Body, color = colors.ink2, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            Spacer(Modifier.height(24.dp))
            ShiinaButton(text = "Write one yourself", onClick = { showAdd = true })
            notice?.let { FooterNote(it) }
        } else {
            val trimmedQuery = query.trim()
            val filtered = if (trimmedQuery.isEmpty()) items else items.filter { item ->
                item.content.contains(trimmedQuery, ignoreCase = true) ||
                    categoryOf(item).label.contains(trimmedQuery, ignoreCase = true) ||
                    item.keywords.any { it.contains(trimmedQuery, ignoreCase = true) }
            }
            if (filtered.isEmpty()) {
                Text(
                    "No memories match your search.",
                    style = ShiinaType.Body, color = colors.ink2, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp),
                )
            } else {
                MemoryCategory.entries.forEach { category ->
                    val categoryItems = filtered.filter { categoryOf(it) == category }
                    if (categoryItems.isNotEmpty()) {
                        MemorySection(
                            label = category.label,
                            items = categoryItems,
                            onEdit = { editing = it },
                            onDelete = { deleting = it },
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            ShiinaButton(text = "Write one yourself", onClick = { showAdd = true }, large = false)

            if (pendingImports > 0 || counts.pending > 0) {
                GroupLabel("Waiting on this device")
                GroupCard {
                    if (pendingImports > 0) {
                        ListRow(
                            "Import requests",
                            subtitle = "$pendingImports queued — open Skills to preview the shared skill",
                            chevron = false, first = true,
                        )
                    }
                    if (counts.pending > 0) {
                        ListRow(
                            "Pending approvals",
                            subtitle = if (counts.pending == 1) {
                                "1 procedure waiting for your approval below"
                            } else {
                                "${counts.pending} procedures waiting for your approval below"
                            },
                            chevron = false, first = pendingImports == 0,
                        )
                    }
                }
            }

            // P144: task summaries are deliberately not listed on this page
            // (Shiina parity — lookup cache, not user memory); "Clear all memory"
            // still deletes them via MemoryRuntime.wipeAll().
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { confirmClear = true }) {
                    Text(
                        "Clear all memory", style = ShiinaType.Caption,
                        color = colors.bad,
                    )
                }
            }
            notice?.let { FooterNote(it) }
            // IMP-151 honesty: live records are plaintext SQLite inside the
            // backup-excluded memory/ directory; sealed blobs beside them
            // are AES-GCM. Do not claim the whole store is encrypted.
            FooterNote("Memories stay on this device only (excluded from cloud backup).")
        }
    }

    if (showAdd) {
        AddMemoryDialog(
            onDismiss = { showAdd = false },
            onSave = { content, category ->
                showAdd = false
                scope.launch(Dispatchers.IO) {
                    val outcome = withContext(Dispatchers.IO) {
                        runCatching {
                            val store = runtime.store()
                            store.reloadIfNeeded()
                            store.add(
                                kind = category.kind, content = content, keywords = listOf(category.keyword),
                                source = MemorySource(type = "manual", quote = content, atMs = System.currentTimeMillis()),
                                userAsked = true,
                            ).exceptionOrNull()?.let { throw it }
                        }
                    }
                    notice = outcome.exceptionOrNull()?.let { "Could not save: ${it.message}" }
                }
            },
        )
    }

    editing?.let { item ->
        EditMemoryDialog(
            item = item,
            onDismiss = { editing = null },
            onSave = { content, category ->
                editing = null
                scope.launch(Dispatchers.IO) {
                    // update() rewrites content/source but keeps kind; a kind
                    // change is an explicit forget+add (new item, same words).
                    val outcome = withContext(Dispatchers.IO) {
                        runCatching {
                            val store = runtime.store()
                            store.reloadIfNeeded()
                            if (category.kind == item.kind) {
                                store.update(
                                    id = item.id, content = content, keywords = listOf(category.keyword),
                                    source = MemorySource(type = "manual", quote = content, atMs = System.currentTimeMillis()),
                                    userAsked = true,
                                ).exceptionOrNull()?.let { throw it }
                            } else {
                                val added = store.add(
                                    kind = category.kind, content = content, keywords = listOf(category.keyword),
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
    GroupLabel("$label · ${items.size}")
    GroupCard {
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
                        if (item.status == MemoryStatus.pending) append(" · Waiting for your approval")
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

private fun sourceLabel(item: MemoryItem): String = when (item.source.type) {
    "user_said" -> "You said"
    "manual" -> "You wrote"
    "inferred" -> "Shiina inferred"
    else -> item.source.type.ifBlank { "Saved" }
}

@Composable
private fun MemoryInputBox(
    placeholder: String,
    value: String,
    onValueChange: (String) -> Unit,
    singleLine: Boolean = true,
    minHeight: Dp = 42.dp,
    autofocus: Boolean = false,
) {
    val colors = LocalShiinaColors.current
    val focusRequester = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(autofocus) { if (autofocus) runCatching { focusRequester.requestFocus() } }
    BasicTextField(
        value = value, onValueChange = onValueChange, singleLine = singleLine,
        textStyle = ShiinaType.Body.copy(color = colors.ink),
        cursorBrush = SolidColor(colors.accent),
        modifier = Modifier.fillMaxWidth().heightIn(min = minHeight)
            .focusRequester(focusRequester)
            .clip(RoundedCornerShape(12.dp)).background(colors.fill)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) Text(placeholder, style = ShiinaType.Body, color = colors.ink3)
                inner()
            }
        },
    )
}

/** All categories as the dialog header: one wrapping row of chips at the top. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemoryCategoryPicker(selected: MemoryCategory, onSelect: (MemoryCategory) -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        MemoryCategory.entries.forEach { category ->
            SelectChip(category.label, selected = category == selected) { onSelect(category) }
        }
    }
}

/** Title + description compose the single stored memory text (first line = title). */
private fun memoryContentOf(title: String, description: String): String =
    listOf(title.trim(), description.trim()).filter { it.isNotEmpty() }.joinToString("\n")

private fun splitMemoryContent(content: String): Pair<String, String> {
    val trimmed = content.trim()
    val at = trimmed.indexOf('\n')
    return if (at < 0) trimmed to "" else trimmed.substring(0, at).trim() to trimmed.substring(at + 1).trim()
}

@Composable
private fun AddMemoryDialog(
    onDismiss: () -> Unit,
    onSave: (content: String, category: MemoryCategory) -> Unit,
) {
    val colors = LocalShiinaColors.current
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var category by remember { mutableStateOf(MemoryCategory.AboutYou) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Write one yourself", style = ShiinaType.Title, color = colors.ink) },
        text = {
            Column {
                MemoryCategoryPicker(selected = category, onSelect = { category = it })
                Spacer(Modifier.height(16.dp))
                MemoryInputBox("Title", title, { title = it }, autofocus = true)
                Spacer(Modifier.height(10.dp))
                MemoryInputBox(
                    "Description", description, { description = it },
                    singleLine = false, minHeight = 84.dp,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(memoryContentOf(title, description), category) },
                enabled = memoryContentOf(title, description).isNotEmpty(),
            ) { Text("Save", color = colors.accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = colors.ink2) } },
        containerColor = colors.surface,
    )
}

@Composable
private fun EditMemoryDialog(
    item: MemoryItem,
    onDismiss: () -> Unit,
    onSave: (content: String, category: MemoryCategory) -> Unit,
) {
    val colors = LocalShiinaColors.current
    val initial = remember(item.id) { splitMemoryContent(item.content) }
    var title by remember(item.id) { mutableStateOf(initial.first) }
    var description by remember(item.id) { mutableStateOf(initial.second) }
    var category by remember(item.id) { mutableStateOf(categoryOf(item)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit memory", style = ShiinaType.Title, color = colors.ink) },
        text = {
            Column {
                MemoryCategoryPicker(selected = category, onSelect = { category = it })
                Spacer(Modifier.height(16.dp))
                MemoryInputBox("Title", title, { title = it }, autofocus = true)
                Spacer(Modifier.height(10.dp))
                MemoryInputBox(
                    "Description", description, { description = it },
                    singleLine = false, minHeight = 84.dp,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(memoryContentOf(title, description), category) },
                enabled = memoryContentOf(title, description).isNotEmpty(),
            ) { Text("Save", color = colors.accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = colors.ink2) } },
        containerColor = colors.surface,
    )
}

/**
 * Auto-saved: facts saved as ACTIVE memory without a tap (15 s timeout),
 * tagged `auto-parked` — listed here until the user moves them to
 * Global/Session, keeps them (untag), or denies them (30-day
 * fingerprint). Below: saver proposals still awaiting approval.
 */
@Composable
private fun PendingInboxSection(runtime: MemoryRuntime) {
    val context = LocalContext.current
    val colors = LocalShiinaColors.current
    var tick by remember { mutableStateOf(0) }
    var pending by remember(tick) { mutableStateOf<List<com.example.shiina.core.learn.memory.MetaView>>(emptyList()) }
    var autoSaved by remember(tick) { mutableStateOf<List<com.example.shiina.core.learn.memory.MetaView>>(emptyList()) }
    var sessionPickerFor by remember { mutableStateOf<com.example.shiina.core.learn.memory.MetaView?>(null) }
    LaunchedEffect(tick) {
        withContext(Dispatchers.IO) {
            val db = runtime.storeDb()
            // Pending scopes: global + every session scope present in the
            // metadata index (pendingFor per known scope; kept cheap).
            val scopes = mutableListOf(com.example.shiina.core.learn.memory.RecordScope.Global)
            pending = scopes.flatMap { db.pendingFor(it) }
            // Session scopes: discover from active+pending metadata via search scope list is
            // not exposed; folder browser covers sessions. Inbox shows global
            // proposals plus the open conversation's (if any) via extra query below.
            val extra = runCatching {
                com.example.shiina.chat.ConversationStore.of(context).list()
                    .flatMap { db.pendingFor(com.example.shiina.core.learn.memory.RecordScope.Session(it.id)) }
            }.getOrDefault(emptyList())
            pending = (pending + extra).distinctBy { it.id }
            // Auto-saved = ACTIVE rows tagged auto-parked, across all scopes.
            val allScopes = mutableListOf<com.example.shiina.core.learn.memory.RecordScope>(com.example.shiina.core.learn.memory.RecordScope.Global)
            runCatching {
                com.example.shiina.chat.ConversationStore.of(context).list()
                    .forEach { allScopes += com.example.shiina.core.learn.memory.RecordScope.Session(it.id) }
            }
            autoSaved = db.activeTagged(allScopes, "auto-parked")
        }
    }
    if (autoSaved.isNotEmpty()) {
        GroupCard(note = "Auto-saved") {
            Column(Modifier.padding(16.dp)) {
                Text(
                    "Saved automatically when nobody answered in time. Active memory — move it to Global or a session, keep it, or deny it.",
                    style = ShiinaType.Body, color = colors.ink,
                )
                Spacer(Modifier.height(10.dp))
                autoSaved.forEach { meta ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        Text("${meta.subject}.${meta.predicate} = ${meta.obj}", style = ShiinaType.Body, color = colors.ink)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "Auto-saved · ${meta.scope.wire}",
                            style = ShiinaType.Caption, color = colors.ink3,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = {
                                val db = runtime.storeDb()
                                db.moveRecord(meta.scope, meta.id, com.example.shiina.core.learn.memory.RecordScope.Global, meta.folder)
                                tick++
                            }) { Text("Move to Global") }
                            TextButton(onClick = { sessionPickerFor = meta }) { Text("Move to Session…") }
                            TextButton(onClick = {
                                val db = runtime.storeDb()
                                db.setTags(meta.scope, meta.id, meta.tags.filter { it != "auto-parked" })
                                tick++
                            }) { Text("Keep") }
                            TextButton(onClick = {
                                val db = runtime.storeDb()
                                db.deny(meta.scope, meta.subject, meta.predicate, meta.obj)
                                db.deleteRecord(meta.scope, meta.id)
                                tick++
                            }) { Text("Deny", color = colors.bad) }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
    sessionPickerFor?.let { meta ->
        AlertDialog(
            onDismissRequest = { sessionPickerFor = null },
            title = { Text("Move to session") },
            text = {
                Column {
                    val sessions = runCatching { com.example.shiina.chat.ConversationStore.of(context).list() }.getOrDefault(emptyList())
                    if (sessions.isEmpty()) {
                        Text("No sessions yet.", style = ShiinaType.Body, color = colors.ink2)
                    }
                    sessions.forEach { conv ->
                        TextButton(onClick = {
                            val db = runtime.storeDb()
                            db.moveRecord(
                                meta.scope, meta.id,
                                com.example.shiina.core.learn.memory.RecordScope.Session(conv.id),
                                meta.folder,
                            )
                            sessionPickerFor = null
                            tick++
                        }) { Text(conv.title.ifBlank { "New chat" }) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { sessionPickerFor = null }) { Text("Cancel") } },
        )
    }
    if (pending.isEmpty()) return
    GroupCard(note = "Waiting for you") {
        Column(Modifier.padding(16.dp)) {
            Text("Shiina noticed a few things worth remembering.", style = ShiinaType.Body, color = colors.ink)
            Spacer(Modifier.height(10.dp))
            pending.forEach { meta ->
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Text("${meta.subject}.${meta.predicate} = ${meta.obj}", style = ShiinaType.Body, color = colors.ink)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        if ("auto-parked" in meta.tags) "Auto-parked · ${meta.scope.wire}"
                        else "From: ${meta.scope.wire}",
                        style = ShiinaType.Caption, color = colors.ink3,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            val db = runtime.storeDb()
                            db.approvePending(meta.id)
                            tick++
                        }) { Text("Keep in session") }
                        TextButton(onClick = {
                            val db = runtime.storeDb()
                            // Move to global then approve the NEW id
                            // (moveRecord renames on collision).
                            val rec = db.readRecord(meta.scope, meta.id)
                            val newId = if (rec != null) {
                                db.moveRecord(meta.scope, meta.id, com.example.shiina.core.learn.memory.RecordScope.Global, rec.folder) ?: meta.id
                            } else meta.id
                            db.approvePending(newId)
                            tick++
                        }) { Text("Move to Global") }
                        TextButton(onClick = {
                            val db = runtime.storeDb()
                            db.deny(meta.scope, meta.subject, meta.predicate, meta.obj)
                            db.denyPending(meta.id)
                            tick++
                        }) { Text("Deny", color = colors.bad) }
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(16.dp))
}
