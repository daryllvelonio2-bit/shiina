package com.example.shiina.memory

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.shiina.core.learn.memory.MemoryConflict
import com.example.shiina.core.learn.memory.MemoryConflictResolution
import com.example.shiina.core.learn.memory.MemoryConsolidation
import com.example.shiina.core.learn.memory.MemoryImportResult
import com.example.shiina.core.learn.memory.MemoryItem
import com.example.shiina.core.learn.memory.MemoryKind
import com.example.shiina.core.learn.memory.MemoryRecord
import com.example.shiina.core.learn.memory.MemorySource
import com.example.shiina.core.learn.memory.MemoryStatus
import com.example.shiina.core.learn.memory.MetaView
import com.example.shiina.core.learn.memory.RecordScope
import com.example.shiina.core.learn.memory.SearchHit
import com.example.shiina.core.learn.knowledge.AppKnowledgeDraft
import com.example.shiina.core.learn.knowledge.AppKnowledgeStage
import com.example.shiina.core.learn.knowledge.FrontMatter
import com.example.shiina.skills.AppKnowledgeFiles
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.SearchField
import com.example.shiina.ui.components.SelectChip
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.components.ShiinaTextField
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** User-facing memory categories offered when writing a memory by hand. */
internal enum class MemoryCategory(val label: String, val kind: MemoryKind, val keyword: String) {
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

// ---- IMP-103: cross-session FTS5 search + auto-save toggle (pure logic) ----

/**
 * Scopes an FTS5 memory search runs over (IMP-103): the selected scope
 * when one is picked, else Global plus every session scope — so a
 * session memory appears in search from the unfiltered Memory page.
 * Pure + testable; the UI supplies the session ids it can see.
 */
internal fun memorySearchScopes(
    selected: RecordScope?,
    sessionIds: Collection<String>,
): List<RecordScope> = when (selected) {
    null -> listOf(RecordScope.Global) + sessionIds.map { RecordScope.Session(it) }
    else -> listOf(selected)
}

/** Folder display for a search hit: the record's folder path, or "Root". */
internal fun memoryHitFolderLabel(folder: String): String =
    folder.trim().trim('/').ifBlank { "Root" }

/**
 * `subject.predicate = obj` line for a search hit row — the same shape
 * the scoped browser and inbox rows use, so search hits read alike.
 */
internal fun memoryHitLine(hit: SearchHit): String =
    if (hit.obj.isBlank()) "${hit.subject}.${hit.predicate}"
    else "${hit.subject}.${hit.predicate} = ${hit.obj}"

/**
 * Category for a session-scope search hit, mapped from its FTS category
 * onto the five Memories-tab categories (same kind mapping as
 * [categoryOf], so a hit lands in the section its Global twin would).
 */
internal fun memoryHitCategory(hit: SearchHit): MemoryCategory = when (hit.category) {
    "user_profile", "preference" -> MemoryCategory.Preferences
    "procedure" -> MemoryCategory.HowTos
    else -> MemoryCategory.AboutYou
}

/**
 * Whether the timed-out (15 s, no tap) auto-park counts as enabled
 * (IMP-103 toggle). [stored] is the persisted pref value, null when
 * never set — unset keeps today's behavior (park on timeout), so the
 * switch defaults ON and only an explicit OFF disables parking.
 */
internal fun memoryAutoSaveEnabled(stored: Boolean?): Boolean = stored ?: true

// ---- IMP-184: Memories-tab conflict banner subtitle (pure logic) ----

/**
 * Banner subtitle for the Memories-tab conflict row; null hides the row.
 * Takes the count (the Memories tab reads it off the store; the full
 * conflict list stays in the Inbox where resolution happens).
 */
internal fun memoryConflictBannerSubtitle(count: Int): String? =
    if (count <= 0) null
    else "$count conflicting ${if (count == 1) "fact needs" else "facts need"} a decision in the Inbox tab"

/** Banner subtitle for the Inbox auto-consolidation outcome; null hides the note. */
internal fun memoryAutoConsolidatedSubtitle(merged: Int): String? =
    if (merged <= 0) null else "Merged $merged near-duplicate(s) automatically."

/**
 * Auto-save toggle storage (IMP-103): one boolean in
 * `shiina_memory_prefs`, defaulting ON (null = never touched) so
 * existing installs keep parking timed-out remembers until the user
 * turns it off. Read fresh by the park path in ChatModels, so a flip
 * here takes effect on the very next timed-out remember.
 */
object MemoryAutoSavePrefs {
    private const val FILE = "shiina_memory_prefs"
    private const val KEY = "auto_save_enabled"

    fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Persisted value, or null when never set (see [memoryAutoSaveEnabled]). */
    fun stored(context: Context): Boolean? =
        prefs(context).let { if (it.contains(KEY)) it.getBoolean(KEY, true) else null }

    fun enabled(context: Context): Boolean = memoryAutoSaveEnabled(stored(context))

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY, enabled).apply()
    }
}

/**
 * The three jobs on the one Memory page (checklist #45): recall, triage, scope moves.
 * `internal` (not private) so Knowledge's "open Memory inbox" link can
 * name the landing tab without a host navigation change (#29 follow-up).
 */
enum class MemoryTab(val label: String) {
    Memories("Memories"),
    Inbox("Inbox"),
    AutoSaved("Auto-saved"),
}

/**
 * The memory page (P143/P144; deduped in checklist #45/#46).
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
 * One page, three segmented tabs (checklist #45/#46):
 * - **Memories** — the five user-facing categories in [MemoryCategory]
 *   (which map onto core's three [MemoryKind]s; the category is kept in
 *   the item's keywords so Projects/Automation stay distinct), with
 *   scope + folder filters instead of the separate folder browser
 *   ([MemoryFolderRoot] is now a thin alias opening this page at the
 *   requested scope). Scope is explicit on every row.
 * - **Inbox** — saver proposals awaiting the 3-choice approval
 *   ("Shiina noticed a few things…", Keep in session, Move to Global,
 *   Deny) plus the queued skill-import count. Deny/forget/clear keep
 *   their confirms and source context.
 * - **Auto-saved** — facts saved as ACTIVE without a tap (15 s timeout),
 *   tagged `auto-parked`, until the user moves them, keeps them
 *   (untags), or denies them (30-day fingerprint).
 * Scope moves are inline menus on each row (⋯ → "Move…"), never a
 * dialog-within-a-dialog: the session list opens inline in the menu.
 * Task summaries (P144) are NOT listed here (Shiina parity): they are a
 * machine-written lookup cache ("do it like last time"), not user memory.
 * They live in the same runtime's encrypted task-memory store, are looked
 * up at run start, and are still deleted by "Clear all memory" below
 * ([MemoryRuntime.wipeAll] clears both stores).
 */
@Composable
fun MemoryRoot(
    onBack: () -> Unit,
    initialScope: RecordScope? = null,
    initialTab: MemoryTab = MemoryTab.Memories,
) {
    val context = LocalContext.current
    val runtime = remember(context) { MemoryRuntime.of(context) }
    MemoryScreen(runtime = runtime, onBack = onBack, initialScope = initialScope, initialTab = initialTab)
}

/**
 * Page title with the opened scope named (checklist #46): the former
 * folder page said "Global memory" / "Session memory", so a deep link
 * into one session must still say which scope it opened at. A session
 * scope shows its conversation title when the store has one.
 */
@Composable
private fun memoryPageTitle(initialScope: RecordScope?): String {
    val context = LocalContext.current
    val title = remember(context, initialScope) {
        sessionsOf(context).firstOrNull { it.id == (initialScope as? RecordScope.Session)?.conversationId }
            ?.title?.ifBlank { null }
    }
    return when (initialScope) {
        null, RecordScope.Global -> "Memory"
        is RecordScope.Session -> if (title != null) "Memory · $title" else "Session memory"
    }
}

@Composable
fun MemoryScreen(
    runtime: MemoryRuntime,
    onBack: () -> Unit,
    initialScope: RecordScope? = null,
    initialTab: MemoryTab = MemoryTab.Memories,
) {
    val context = LocalContext.current
    val colors = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    val items by runtime.items().collectAsState(initial = emptyList())
    // P150: counts + queued import requests come from the same real store
    // (core MemoryStore via MemoryRuntime.items(), and the openRequest it owns).
    val counts = remember(items) { memoryCountsOf(items) }
    // Learned-note approvals single-homed here (#29 follow-up): draft +
    // trial counts from the same AppKnowledgeFiles store Knowledge reads.
    // The badge counts records AND learned notes awaiting a decision, so
    // Knowledge's link and this tab agree; the section itself lives in
    // [PendingInboxSection]. Errors degrade to 0 — the section re-reads.
    val notesStore = remember(context) { AppKnowledgeFiles(context.filesDir) }
    var noteWaiting by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        noteWaiting = withContext(Dispatchers.IO) {
            runCatching {
                notesStore.all().count {
                    it.stage == AppKnowledgeStage.Draft || it.stage == AppKnowledgeStage.Trial
                }
            }.getOrDefault(0)
        }
    }
    val openRequest by runtime.openRequest.collectAsState()
    val pendingImports = pendingImportRequestCount(openRequest)
    var editing by remember { mutableStateOf<MemoryItem?>(null) }
    var deleting by remember { mutableStateOf<MemoryItem?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var showSearch by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var showAdd by remember { mutableStateOf(false) }
    var showNewFolder by remember { mutableStateOf(false) }
    // IMP-073: system Back closes inline search/add/new-folder instead of popping Memory.
    androidx.activity.compose.BackHandler(enabled = showAdd || showSearch || showNewFolder) {
        when {
            showAdd -> showAdd = false
            showSearch -> { showSearch = false; query = "" }
            else -> showNewFolder = false
        }
    }
    var tab by remember { mutableStateOf(initialTab) }
    var scopeFilter by remember { mutableStateOf<RecordScope?>(initialScope) }
    var folderFilter by remember { mutableStateOf("") }
    // IMP-103: FTS5 cross-session search. The Global MemoryItem list is
    // filtered in memory as before, but a non-blank query ALSO runs the
    // store's FTS5 BM25 search over Global + every session scope (or the
    // single selected scope), so session memories appear in search.
    // Hits render in their own section below the scoped browser; tick
    // re-runs the search after pin writes (same pattern as the
    // scoped records).
    var searchHits by remember { mutableStateOf<List<SearchHit>>(emptyList()) }
    var searchTick by remember { mutableStateOf(0) }
    val trimmedQuery = query.trim()
    LaunchedEffect(trimmedQuery, scopeFilter, searchTick) {
        if (trimmedQuery.isEmpty()) {
            searchHits = emptyList()
        } else {
            withContext(Dispatchers.IO) {
                val sessionIds = sessionsOf(context).map { it.id }
                val scopes = memorySearchScopes(scopeFilter, sessionIds)
                searchHits = runCatching {
                    runtime.storeDb().search(trimmedQuery, scopes, limit = 50)
                }.getOrDefault(emptyList())
            }
        }
    }
    // IMP-103: auto-save (15 s no-tap park) toggle. Persisted in
    // MemoryAutoSavePrefs; the park path in ChatModels reads the same
    // pref fresh, so flipping this switch gates the very next park.
    var autoSaveOn by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        autoSaveOn = withContext(Dispatchers.IO) { MemoryAutoSavePrefs.enabled(context) }
    }
    // Scoped record views (folder reads) come from the same MemoryStoreDb
    // the folder page used; the Memories tab filters its MemoryItems by
    // matching each item to its record row. Tick re-reads after scoped writes.
    var scopedTick by remember { mutableStateOf(0) }
    var scopedRecords by remember { mutableStateOf<List<MetaView>>(emptyList()) }
    // IMP-184: conflicts counted on the landing Memories tab so the
    // resolution cards (Inbox) are discoverable without opening the
    // Inbox first — the item's Test opens Memory, not the Inbox tab.
    // Read-only here (findConflicts never writes); the banner tap
    // lands on the Inbox tab. Re-reads with scopedTick.
    var conflictCount by remember { mutableStateOf(0) }
    // Keyed on tab too: resolving a conflict in the Inbox bumps only the
    // Inbox-local tick, so returning to Memories must re-read or the
    // banner would keep claiming a conflict that is already settled.
    LaunchedEffect(scopedTick, tab) {
        conflictCount = withContext(Dispatchers.IO) {
            runCatching {
                val db = runtime.storeDb()
                memoryScopesOf(context).sumOf { scope ->
                    MemoryConsolidation.findConflicts(db, scope).size
                }
            }.getOrDefault(0)
        }
    }
    LaunchedEffect(scopedTick, scopeFilter) {
        withContext(Dispatchers.IO) {
            val db = runtime.storeDb()
            val sf = scopeFilter
            scopedRecords = if (sf == null) {
                val scopes = mutableListOf<RecordScope>(RecordScope.Global)
                runCatching {
                    com.example.shiina.chat.ConversationStore.of(context).list()
                        .forEach { scopes += RecordScope.Session(it.id) }
                }
                scopes.flatMap { db.forScope(it) }
            } else {
                db.forScope(sf)
            }
        }
    }

    PlainPage(
        title = memoryPageTitle(initialScope), onBack = onBack,
        right = {
            IconButton(onClick = {
                showSearch = !showSearch
                if (!showSearch) query = ""
            }) {
                Icon(ShiinaIcons.Search, contentDescription = "Search memories", tint = colors.ink)
            }
        },
    ) {
        // Segmented tabs (checklist #45): one page, three jobs — the
        // inbox and auto-saved sections no longer stack above the list.
        MemoryTabBar(
            tab = tab,
            onSelect = { tab = it },
            inboxCount = counts.pending + noteWaiting,
        )
        Spacer(Modifier.height(12.dp))
        if (showSearch) {
            SearchField(value = query, onValueChange = { query = it }, placeholder = "Search memories")
            Spacer(Modifier.height(12.dp))
        }
        // IMP-103: auto-save toggle — when OFF, a timed-out remember is
        // denied instead of parked (ChatModels reads the same pref).
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Auto-save timed-out remembers", style = ShiinaType.Body, color = colors.ink)
                Text(
                    "Saves as active memory when nobody answers in 15 s; review in Auto-saved.",
                    style = ShiinaType.Caption, color = colors.ink3,
                )
            }
            ShiinaSwitch(
                checked = autoSaveOn,
                onCheckedChange = { on ->
                    autoSaveOn = on
                    scope.launch(Dispatchers.IO) { MemoryAutoSavePrefs.setEnabled(context, on) }
                },
            )
        }
        Spacer(Modifier.height(4.dp))
        when (tab) {
            MemoryTab.Memories -> {
                ScopeFilterBar(
                    scopeFilter = scopeFilter,
                    onScope = { scopeFilter = it; folderFilter = "" },
                    folderFilter = folderFilter,
                    onFolder = { folderFilter = it },
                    onAddFolder = { name ->
                        // IMP-152: creating a folder must NOT rename/move anything —
                        // register an explicit empty folder in the selected scope
                        // (default Global) on IO, then target it as the filter.
                        val clean = name.trim().trim('/')
                        if (clean.isNotBlank()) {
                            val targetScope = scopeFilter ?: RecordScope.Global
                            scope.launch(Dispatchers.IO) {
                                runCatching { runtime.storeDb().createFolder(targetScope, clean) }
                                scopedTick++
                            }
                            folderFilter = clean
                        }
                    },
                    // IMP-152: ScopeFilterBar lists subfolders keyed on
                    // scopeFilter only; bump its reload tick when a new
                    // explicit folder is created so Work (0) appears in
                    // the folder menu without a manual refresh.
                    refreshKey = scopedTick,
                )
                ScopedRecordsSection(
                    runtime = runtime,
                    scopeFilter = scopeFilter,
                    folderFilter = folderFilter,
                    tick = scopedTick,
                    onTick = { scopedTick++ },
                    onOpenFolder = { folderFilter = it },
                )
                // IMP-103: FTS5 hits across Global + Sessions. Only
                // session-scope hits render here (Global hits already
                // show in the category list below, filtered in memory);
                // when a scope filter is active its hits show instead.
                // Each hit carries its folder link (tap → filter the
                // browser to that folder in that scope) and Pin/Unpin.
                if (trimmedQuery.isNotEmpty()) {
                    val shownHits = if (scopeFilter != null) searchHits
                    else searchHits.filter { it.scope != RecordScope.Global }
                    if (shownHits.isNotEmpty()) {
                        MemorySearchHitsSection(
                            hits = shownHits,
                            onPinToggle = { hit ->
                                scope.launch(Dispatchers.IO) {
                                    runCatching {
                                        runtime.storeDb().setPinned(hit.scope, hit.id, !hit.pinned)
                                    }
                                    searchTick++
                                    scopedTick++
                                }
                            },
                            onOpenFolder = { hit ->
                                scopeFilter = hit.scope
                                folderFilter = hit.folder
                            },
                        )
                        Spacer(Modifier.height(12.dp))
                    }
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
                    var filtered = if (trimmedQuery.isEmpty()) items else items.filter { item ->
                        item.content.contains(trimmedQuery, ignoreCase = true) ||
                            categoryOf(item).label.contains(trimmedQuery, ignoreCase = true) ||
                            item.keywords.any { it.contains(trimmedQuery, ignoreCase = true) }
                    }
                    scopeFilter?.let { sf ->
                        val sfWire = sf.wire
                        filtered = filtered.filter { item ->
                            val recScope = runCatching { item.source.conversationId }
                                .getOrNull()
                            // MemoryItem carries no scope; its conversationId is the
                            // session scope when set, else Global. The scoped record
                            // views above (folder browser / inbox) read MemoryStoreDb
                            // directly; here we keep the filter by wire for clarity.
                            val wire = if (recScope.isNullOrBlank()) RecordScope.Global.wire else "session:$recScope"
                            wire == sfWire
                        }
                    }
                    if (folderFilter.isNotBlank()) {
                        // Folder = a path inside one scope. Global MemoryItems keep
                        // their id as the record id (SqliteMemoryPersistence.put),
                        // so the folder filter matches item -> record by id; the
                        // scoped browser below lists session-scope records too.
                        filtered = filtered.filter { item ->
                            val rec = scopedRecords.firstOrNull { it.id == item.id }
                            rec != null && rec.folder == folderFilter
                        }
                    }
                    if (filtered.isEmpty()) {
                        Text(
                            if (folderFilter.isNotBlank()) "No memories in \u201c$folderFilter\u201d."
                            else "No memories match your search.",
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
                                    onPinToggle = { item ->
                                        // IMP-103: Pin/Unpin on the main list.
                                        // MemoryItem rows are Global-scope
                                        // records (SqliteMemoryPersistence),
                                        // so the store pin is the Global pin;
                                        // scoped records mirror it by id.
                                        scope.launch(Dispatchers.IO) {
                                            runCatching {
                                                runtime.store().setPinned(item.id, !item.pinned)
                                                runtime.storeDb().setPinned(RecordScope.Global, item.id, !item.pinned)
                                            }
                                            searchTick++
                                            scopedTick++
                                        }
                                    },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    ShiinaButton(text = "Write one yourself", onClick = { showAdd = true }, large = false)

                    if (pendingImports > 0 || counts.pending > 0 || conflictCount > 0) {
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
                                        "1 procedure waiting for your approval in the Inbox tab"
                                    } else {
                                        "${counts.pending} procedures waiting for your approval in the Inbox tab"
                                    },
                                    chevron = false, first = pendingImports == 0,
                                    onClick = { tab = MemoryTab.Inbox },
                                )
                            }
                            // IMP-184: conflicts surface on the landing tab;
                            // resolution cards live in the Inbox.
                            if (conflictCount > 0) {
                                ListRow(
                                    "Memory conflicts",
                                    subtitle = memoryConflictBannerSubtitle(conflictCount),
                                    chevron = false,
                                    first = pendingImports == 0 && counts.pending == 0,
                                    onClick = { tab = MemoryTab.Inbox },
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
            MemoryTab.Inbox -> {
                PendingInboxSection(runtime = runtime, onOpenAutoSaved = { tab = MemoryTab.AutoSaved })
            }
            MemoryTab.AutoSaved -> {
                AutoSavedSection(runtime = runtime)
            }
        }
    }

    if (showAdd) {
        MemoryEditDialog(
            title = "Write one yourself",
            initial = "" to "",
            initialCategory = MemoryCategory.AboutYou,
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
        val initial = remember(item.id) { splitMemoryContent(item.content) }
        MemoryEditDialog(
            title = "Edit memory",
            initial = initial,
            initialCategory = categoryOf(item),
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

/** Segmented tab bar: Memories / Inbox (count badge) / Auto-saved. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemoryTabBar(tab: MemoryTab, onSelect: (MemoryTab) -> Unit, inboxCount: Int) {
    val colors = LocalShiinaColors.current
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        MemoryTab.entries.forEach { t ->
            val label = when (t) {
                MemoryTab.Memories -> t.label
                MemoryTab.Inbox -> if (inboxCount > 0) "Inbox ($inboxCount)" else t.label
                MemoryTab.AutoSaved -> t.label
            }
            SelectChip(label, selected = tab == t) { onSelect(t) }
        }
    }
}

/**
 * Scope + folder filters (checklist #46): the folder browser's scope is a
 * filter here, never a separate page. Scope choices open inline; the
 * folder row lists subfolders of the selected scope (from the store's
 * metadata) plus "All folders". Creating a folder registers an explicit
 * (empty) folder path and targets the filter (IMP-152) — never a rename.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScopeFilterBar(
    scopeFilter: RecordScope?,
    onScope: (RecordScope?) -> Unit,
    folderFilter: String,
    onFolder: (String) -> Unit,
    onAddFolder: (String) -> Unit,
    // IMP-152: bumped by the caller after createFolder so a brand-new
    // empty folder appears in the menu (subfolders load is keyed on it).
    refreshKey: Int = 0,
) {
    val context = LocalContext.current
    val colors = LocalShiinaColors.current
    // Sessions for the inline scope menu (conversation titles, newest first
    // as the store lists them).
    val sessions = remember(context) {
        runCatching { com.example.shiina.chat.ConversationStore.of(context).list() }
            .getOrDefault(emptyList())
    }
    var scopeMenu by remember { mutableStateOf(false) }
    var folderMenu by remember { mutableStateOf(false) }
    var showNewFolder by remember { mutableStateOf(false) }
    // Subfolders of the selected scope, from the store metadata index.
    var subs by remember(scopeFilter, refreshKey) { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    LaunchedEffect(scopeFilter, refreshKey) {
        withContext(Dispatchers.IO) {
            val db = MemoryRuntime.of(context).storeDb()
            subs = (scopeFilter ?: RecordScope.Global).let { db.subfolders(it, "") }
        }
    }
    val scopeLabel = when (scopeFilter) {
        null -> "All scopes"
        RecordScope.Global -> "Global"
        is RecordScope.Session -> {
            val id = scopeFilter.conversationId
            sessions.firstOrNull { it.id == id }?.title?.ifBlank { "Session" }
                ?: "Session"
        }
    }
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                SelectChip(scopeLabel, selected = scopeFilter != null) { scopeMenu = true }
                DropdownMenu(expanded = scopeMenu, onDismissRequest = { scopeMenu = false }) {
                    DropdownMenuItem(
                        text = { Text(if (scopeFilter == null) "✓ All scopes" else "All scopes") },
                        onClick = { scopeMenu = false; onScope(null) },
                    )
                    DropdownMenuItem(
                        text = { Text(scopeLabelFor(RecordScope.Global, sessions)) },
                        onClick = { scopeMenu = false; onScope(RecordScope.Global) },
                    )
                    if (sessions.isEmpty()) {
                        DropdownMenuItem(
                            text = { Text("No sessions yet", color = colors.ink3) },
                            onClick = { scopeMenu = false },
                            enabled = false,
                        )
                    }
                    sessions.forEach { conv ->
                        val s = RecordScope.Session(conv.id)
                        DropdownMenuItem(
                            text = { Text(scopeLabelFor(s, sessions)) },
                            onClick = { scopeMenu = false; onScope(s) },
                        )
                    }
                }
            }
            Box {
                val folderLabel = if (folderFilter.isBlank()) "All folders" else folderFilter
                SelectChip(folderLabel, selected = folderFilter.isNotBlank()) { folderMenu = true }
                DropdownMenu(expanded = folderMenu, onDismissRequest = { folderMenu = false }) {
                    DropdownMenuItem(
                        text = { Text(if (folderFilter.isBlank()) "✓ All folders" else "All folders") },
                        onClick = { folderMenu = false; onFolder("") },
                    )
                    subs.forEach { (path, count) ->
                        DropdownMenuItem(
                            text = { Text("$path ($count)") },
                            onClick = { folderMenu = false; onFolder(path) },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("New folder…") },
                        onClick = { folderMenu = false; showNewFolder = true },
                    )
                }
            }
            if (scopeFilter != null || folderFilter.isNotBlank()) {
                TextButton(onClick = { onScope(null); onFolder("") }) {
                    Text("Clear filters", color = colors.accent)
                }
            }
        }
    }
    if (showNewFolder) {
        NamePromptDialog("New folder", hint = "Folder name") { name ->
            showNewFolder = false
            if (name.isNotBlank()) onAddFolder(name)
        }
    }
}

private fun scopeLabelFor(scope: RecordScope, sessions: List<com.example.shiina.core.chat.ConversationRecord>): String =
    when (scope) {
        RecordScope.Global -> "Global"
        is RecordScope.Session -> {
            val title = sessions.firstOrNull { it.id == scope.conversationId }?.title.orEmpty()
            if (title.isBlank()) "Session" else title
        }
    }


@Composable
private fun MemorySection(
    label: String,
    items: List<MemoryItem>,
    onEdit: (MemoryItem) -> Unit,
    onDelete: (MemoryItem) -> Unit,
    onPinToggle: (MemoryItem) -> Unit = {},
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
                // IMP-103: Pin/Unpin on every main-list row. Tinted when
                // pinned so the state reads at a glance (the meta line
                // already names "· Pinned").
                IconButton(onClick = { onPinToggle(item) }) {
                    Icon(
                        ShiinaIcons.Pin,
                        contentDescription = if (item.pinned) "Unpin memory" else "Pin memory",
                        tint = if (item.pinned) colors.accent else colors.ink3,
                    )
                }
                IconButton(onClick = { onEdit(item) }) {
                    Icon(ShiinaIcons.Pencil, contentDescription = "Edit memory", tint = colors.ink3)
                }
                IconButton(onClick = { onDelete(item) }) {
                    Icon(ShiinaIcons.Trash, contentDescription = "Delete memory", tint = colors.bad)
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

/**
 * IMP-103: FTS5 search hits that the in-memory Global list cannot show —
 * session-scope records (any scope when a scope filter is active).
 * Grouped by the same five categories as the main list; each row names
 * its scope + folder (the folder link: tap the folder chip to filter
 * the scoped browser to that folder) and carries Pin/Unpin. Snippets
 * are the store's redacted excerpts.
 */
@Composable
private fun MemorySearchHitsSection(
    hits: List<SearchHit>,
    onPinToggle: (SearchHit) -> Unit,
    onOpenFolder: (SearchHit) -> Unit,
) {
    val colors = LocalShiinaColors.current
    MemoryCategory.entries.forEach { category ->
        val categoryHits = hits.filter { memoryHitCategory(it) == category }
        if (categoryHits.isNotEmpty()) {
            GroupLabel("${category.label} · ${categoryHits.size} in search")
            GroupCard {
                categoryHits.forEachIndexed { idx, hit ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                memoryHitLine(hit), style = ShiinaType.Body, color = colors.ink,
                                maxLines = 3, overflow = TextOverflow.Ellipsis,
                            )
                            if (hit.snippet.isNotBlank()) {
                                Text(
                                    hit.snippet, style = ShiinaType.Caption, color = colors.ink2,
                                    maxLines = 3, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            val meta = buildString {
                                append(hit.scope.wire)
                                if (hit.pinned) append(" · Pinned")
                                append(" · ")
                                append(DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(hit.updatedAt)))
                            }
                            Text(meta, style = ShiinaType.Caption, color = colors.ink3)
                            // Folder link: tap to open that folder in its scope.
                            TextButton(onClick = { onOpenFolder(hit) }) {
                                Icon(
                                    ShiinaIcons.Folder, contentDescription = null,
                                    tint = colors.accent, modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.size(4.dp))
                                Text(
                                    memoryHitFolderLabel(hit.folder),
                                    style = ShiinaType.Caption, color = colors.accent,
                                )
                            }
                        }
                        IconButton(onClick = { onPinToggle(hit) }) {
                            Icon(
                                ShiinaIcons.Pin,
                                contentDescription = if (hit.pinned) "Unpin memory" else "Pin memory",
                                tint = if (hit.pinned) colors.accent else colors.ink3,
                            )
                        }
                    }
                    if (idx < categoryHits.lastIndex) {
                        Spacer(
                            Modifier.fillMaxWidth().height(0.5.dp).background(colors.hair)
                                .padding(horizontal = 16.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Confidence shown inline (checklist #45): the stored saver confidence
 * (1.0 = user-written / fully trusted) is "· Pinned" / "· Waiting" /
 * "· Updated" companions on the Memories-tab meta line; below 1.0 the
 * inbox/auto-saved rows also name it ("· confidence 72%") so a low-
 * confidence proposal is visibly less authoritative than a user quote.
 * The stored [MemoryRecord.quote] is shown as "You said:" whenever it
 * differs from the record body — the scoped views carry their full
 * record, so the quote survives the merge onto the one page.
 */
private fun confidenceLabel(confidence: Double): String? =
    if (confidence >= 0.999) null else "confidence ${(confidence * 100).toInt()}%"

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
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(autofocus) { if (autofocus) runCatching { focusRequester.requestFocus() } }
    ShiinaTextField(
        value = value, onValueChange = onValueChange,
        placeholder = placeholder,
        singleLine = singleLine,
        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
        minHeight = minHeight, cornerRadius = 12.dp,
        horizontalPadding = 12.dp, verticalPadding = 10.dp,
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

/**
 * The one add/edit dialog (dedupe: formerly AddMemoryDialog + EditMemoryDialog
 * duplicated the whole form). Title autofocuses (IMP-064).
 */
@Composable
private fun MemoryEditDialog(
    title: String,
    initial: Pair<String, String>,
    initialCategory: MemoryCategory,
    onDismiss: () -> Unit,
    onSave: (content: String, category: MemoryCategory) -> Unit,
) {
    val colors = LocalShiinaColors.current
    var titleText by remember { mutableStateOf(initial.first) }
    var description by remember { mutableStateOf(initial.second) }
    var category by remember { mutableStateOf(initialCategory) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = ShiinaType.Title, color = colors.ink) },
        text = {
            Column {
                MemoryCategoryPicker(selected = category, onSelect = { category = it })
                Spacer(Modifier.height(16.dp))
                MemoryInputBox("Title", titleText, { titleText = it }, autofocus = true)
                Spacer(Modifier.height(10.dp))
                MemoryInputBox(
                    "Description", description, { description = it },
                    singleLine = false, minHeight = 84.dp,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(memoryContentOf(titleText, description), category) },
                enabled = memoryContentOf(titleText, description).isNotEmpty(),
            ) { Text("Save", color = colors.accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = colors.ink2) } },
        containerColor = colors.surface,
    )
}

@Composable
private fun NamePromptDialog(
    title: String,
    hint: String,
    initial: String = "",
    onDismiss: () -> Unit = {},
    onConfirm: (String) -> Unit,
) {
    val colors = LocalShiinaColors.current
    var value by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = ShiinaType.Title, color = colors.ink) },
        text = {
            MemoryInputBox(hint, value, { value = it }, autofocus = true)
        },
        confirmButton = { TextButton(onClick = { onConfirm(value) }) { Text("Save", color = colors.accent) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = colors.ink2) } },
        containerColor = colors.surface,
    )
}

/**
 * Inline "move to…" menu (checklist #45/#46): Global + every session,
 * opened in place from a row's ⋯ menu — never a separate picker dialog.
 * [onMove] receives the destination scope; folder moves keep the
 * record's current folder unless [folder] is given (folder rows pass
 * the destination folder).
 */
@Composable
private fun MoveToMenuItems(
    currentScope: RecordScope,
    currentFolder: String,
    folder: String? = null,
    onMove: (RecordScope, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val colors = LocalShiinaColors.current
    val sessions = remember(context) {
        runCatching { com.example.shiina.chat.ConversationStore.of(context).list() }
            .getOrDefault(emptyList())
    }
    val destFolder = folder ?: currentFolder
    DropdownMenuItem(
        text = { Text(scopeLabelFor(RecordScope.Global, sessions)) },
        onClick = { onMove(RecordScope.Global, destFolder); onDismiss() },
    )
    if (sessions.isEmpty()) {
        DropdownMenuItem(
            text = { Text("No sessions yet", color = colors.ink3) },
            onClick = { onDismiss() },
            enabled = false,
        )
    }
    sessions.forEach { conv ->
        val s = RecordScope.Session(conv.id)
        DropdownMenuItem(
            text = { Text(scopeLabelFor(s, sessions)) },
            onClick = { onMove(s, destFolder); onDismiss() },
        )
    }
}

/**
 * Inbox: saver proposals still awaiting approval (checklist #45 tab),
 * plus learned app notes (checklist #29 follow-up — single home for
 * "should Shiina keep this?" decisions; Knowledge keeps only the
 * catalog + write-note + a link here).
 * Keep in session (stays in its scope, approved), Move to Global
 * (moved then approved — moveRecord renames on collision, so the new
 * id is approved), Deny (30-day fingerprint + pending delete). The
 * source quote context stays on every row: the stored quote is read
 * with the full record and shown as "You said: …" (MetaView carries no
 * quote, so each row re-reads its record once), plus the confidence
 * when below 1.0. Learned notes keep their own store
 * ([AppKnowledgeFiles]) and stage actions (Approve/Reject, trial
 * worked/didn't) — only the home moved, no persistence change.
 */
@Composable
private fun PendingInboxSection(runtime: MemoryRuntime, onOpenAutoSaved: () -> Unit) {
    val context = LocalContext.current
    val colors = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableStateOf(0) }
    var pending by remember(tick) { mutableStateOf<List<MetaView>>(emptyList()) }
    var quotes by remember(tick) { mutableStateOf<Map<String, String?>>(emptyMap()) }
    var autoCount by remember(tick) { mutableStateOf(0) }
    // IMP-184: conflicts (pending vs active with a different value in
    // the same scope, or two disagreeing pending rows) and
    // near-duplicate pairs for consolidation.
    var conflicts by remember(tick) { mutableStateOf<List<MemoryConflict>>(emptyList()) }
    var duplicatePairs by remember(tick) { mutableStateOf<List<Pair<MetaView, MetaView>>>(emptyList()) }
    // IMP-184 export/import: SAF save/open are the primary path (same
    // contracts as BackupHubRoot); the inline text box + Copy stay as
    // the paste fallback, and nothing leaves the device silently.
    var exportText by remember { mutableStateOf<String?>(null) }
    var exportTitle by remember { mutableStateOf("") }
    var importText by remember { mutableStateOf("") }
    var importNote by remember { mutableStateOf<String?>(null) }
    var denyBothConflict by remember { mutableStateOf<MemoryConflict?>(null) }
    var confirmConsolidation by remember { mutableStateOf(false) }
    var consolidationNote by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var moveMenuFor by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(tick) {
        withContext(Dispatchers.IO) {
            val db = runtime.storeDb()
            val scopes = mutableListOf<RecordScope>(RecordScope.Global)
            scopes += runCatching {
                com.example.shiina.chat.ConversationStore.of(context).list()
                    .map { RecordScope.Session(it.id) }
            }.getOrDefault(emptyList())
            // IMP-184 auto-consolidation: fold near-identical values
            // (>= MemoryConsolidation.AUTO_CONSOLIDATE_SIMILARITY) away
            // before reading, so the Inbox surfaced below only shows
            // what still needs a decision. Weaker pairs stay for the
            // confirm dialog; real conflicts never auto-merge.
            val merged = runCatching {
                MemoryConsolidation.autoConsolidateAllScopes(db, scopes)
            }.getOrDefault(0)
            if (merged > 0) consolidationNote = memoryAutoConsolidatedSubtitle(merged)
            pending = scopes.flatMap { db.pendingFor(it) }.distinctBy { "${it.scope.wire}:${it.id}" }
            conflicts = scopes.flatMap { scope ->
                MemoryConsolidation.findConflicts(db, scope)
            }.distinctBy { "${it.scope.wire}:${it.incoming.id}" }
            duplicatePairs = scopes.flatMap { scope ->
                MemoryConsolidation.nearDuplicatePairs(db, scope)
                    .map { it.first to it.second }
            }.distinctBy { "${it.first.scope.wire}:${it.first.id}:${it.second.id}" }
            // Source quote context per pending row (MetaView has no quote):
            // read the full record once per row so "You said: …" survives.
            // Keyed by scope+id: the same id can live in Global and a
            // session scope (composite PK), so bare id would collide.
            quotes = pending.associate { meta -> "${meta.scope.wire}:${meta.id}" to db.readRecord(meta.scope, meta.id)?.quote }
            autoCount = db.activeTagged(scopes, "auto-parked").size
        }
    }
    if (autoCount > 0) {
        TextButton(onClick = onOpenAutoSaved) {
            Text("$autoCount auto-saved — review in the Auto-saved tab", color = colors.accent)
        }
        Spacer(Modifier.height(8.dp))
    }
    // IMP-184: conflict resolution cards — the current value and the
    // newly noticed value side by side in one card, before the plain
    // approve/deny rows below. Keep either, merge both, or deny both.
    if (conflicts.isNotEmpty()) {
        GroupCard(note = "Conflicts") {
            Column(Modifier.padding(16.dp)) {
                Text(
                    "${conflicts.size} conflicting ${if (conflicts.size == 1) "fact" else "facts"} — Shiina already knows one value; a new one was noticed.",
                    style = ShiinaType.Body, color = colors.ink,
                )
                Spacer(Modifier.height(10.dp))
                conflicts.forEach { conflict ->
                    ConflictCard(
                        conflict = conflict,
                        onResolve = { resolution ->
                            if (resolution == MemoryConflictResolution.DELETE_BOTH) {
                                denyBothConflict = conflict
                            } else {
                                scope.launch(Dispatchers.IO) {
                                    runCatching {
                                        MemoryConsolidation.resolveConflict(
                                            runtime.storeDb(), conflict, resolution,
                                        )
                                    }
                                    tick++
                                }
                            }
                        },
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
    // IMP-184: near-duplicate consolidation — same fact stated twice.
    // Shown first; the merge itself runs behind a confirm (below) and
    // reports how many records were consolidated away.
    if (duplicatePairs.isNotEmpty()) {
        GroupCard(note = "Near-duplicates") {
            Column(Modifier.padding(16.dp)) {
                Text(
                    "${duplicatePairs.size} near-duplicate ${if (duplicatePairs.size == 1) "pair" else "pairs"} found.",
                    style = ShiinaType.Body, color = colors.ink,
                )
                Spacer(Modifier.height(6.dp))
                duplicatePairs.take(5).forEach { (a, b) ->
                    Text(
                        "${a.subject}.${a.predicate} = ${a.obj}  ·  ≈  ${b.obj}",
                        style = ShiinaType.Caption, color = colors.ink3, maxLines = 2,
                        modifier = Modifier.padding(vertical = 2.dp),
                    )
                }
                Spacer(Modifier.height(8.dp))
                TextButton(
                    enabled = !busy,
                    onClick = { confirmConsolidation = true },
                ) { Text("Consolidate duplicates", color = colors.accent) }
                consolidationNote?.let { note ->
                    Text(note, style = ShiinaType.Caption, color = colors.ink3)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
    // IMP-184: export/import memories as JSON/Markdown. SAF save/open
    // are the primary path (same contracts as BackupHubRoot): export
    // stages the document through cacheDir then streams it to the
    // picked Uri; import copies the picked file to cacheDir, reads
    // its text, and only then imports. The inline text box + Copy
    // button stay as the paste fallback; nothing leaves the device
    // silently. Export/import cover Global + every session scope;
    // each imported row lands in its own exported scope.
    val exportJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri: Uri? ->
        if (uri == null) {
            if (!busy) importNote = "Export cancelled — nothing was written."
            return@rememberLauncherForActivityResult
        }
        val text = exportText
        if (text == null) {
            importNote = "Export again — the document is no longer staged."
            return@rememberLauncherForActivityResult
        }
        busy = true
        scope.launch(Dispatchers.IO) {
            val error = runCatching {
                val staged = File(context.cacheDir, "memory-export.json")
                staged.writeText(text)
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    staged.inputStream().use { it.copyTo(out) }
                } ?: error("no output stream for picked destination")
            }.exceptionOrNull()?.message
            withContext(Dispatchers.Main) {
                busy = false
                importNote = if (error != null) {
                    "Export reached the picker but writing failed: $error"
                } else {
                    "Saved export: $exportTitle"
                }
            }
        }
    }
    val exportMdLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/markdown"),
    ) { uri: Uri? ->
        if (uri == null) {
            if (!busy) importNote = "Export cancelled — nothing was written."
            return@rememberLauncherForActivityResult
        }
        val text = exportText
        if (text == null) {
            importNote = "Export again — the document is no longer staged."
            return@rememberLauncherForActivityResult
        }
        busy = true
        scope.launch(Dispatchers.IO) {
            val error = runCatching {
                val staged = File(context.cacheDir, "memory-export.md")
                staged.writeText(text)
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    staged.inputStream().use { it.copyTo(out) }
                } ?: error("no output stream for picked destination")
            }.exceptionOrNull()?.message
            withContext(Dispatchers.Main) {
                busy = false
                importNote = if (error != null) {
                    "Export reached the picker but writing failed: $error"
                } else {
                    "Saved export: $exportTitle"
                }
            }
        }
    }
    val openDocLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) {
            if (!busy) importNote = "Import cancelled — nothing was imported."
            return@rememberLauncherForActivityResult
        }
        busy = true
        scope.launch(Dispatchers.IO) {
            val outcome = runCatching {
                val dest = File(context.cacheDir, "memory-import.json")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { input.copyTo(it) }
                } ?: error("no input stream for picked file")
                if (!dest.isFile || dest.length() == 0L) error("picked file is empty")
                val text = dest.readText()
                val db = runtime.storeDb()
                val result = MemoryConsolidation.importJson(db, RecordScope.Global, text)
                result to memoryScopesOf(context)
            }
            withContext(Dispatchers.Main) {
                busy = false
                val failure = outcome.exceptionOrNull()
                importNote = if (failure != null) {
                    "Import failed: the picked file could not be read (${failure.message})."
                } else {
                    importSummary(outcome.getOrThrow().first)
                }
                tick++
            }
        }
    }
    // IMP-184 verify: Markdown is importable too, not only JSON — the
    // export above writes the "# Shiina memories" shape importMarkdown
    // parses, so an exported .md round-trips back through this picker.
    val openMdLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) {
            if (!busy) importNote = "Import cancelled — nothing was imported."
            return@rememberLauncherForActivityResult
        }
        busy = true
        scope.launch(Dispatchers.IO) {
            val outcome = runCatching {
                val dest = File(context.cacheDir, "memory-import.md")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { input.copyTo(it) }
                } ?: error("no input stream for picked file")
                if (!dest.isFile || dest.length() == 0L) error("picked file is empty")
                val text = dest.readText()
                val db = runtime.storeDb()
                val result = MemoryConsolidation.importMarkdown(db, RecordScope.Global, text)
                result to memoryScopesOf(context)
            }
            withContext(Dispatchers.Main) {
                busy = false
                val failure = outcome.exceptionOrNull()
                importNote = if (failure != null) {
                    "Import failed: the picked file could not be read (${failure.message})."
                } else {
                    importSummary(outcome.getOrThrow().first)
                }
                tick++
            }
        }
    }
    GroupCard(note = "Export / import") {
        Column(Modifier.padding(16.dp)) {
            Text(
                "Export all memories (Global and every session) to a file, or import a JSON export back. Imported rows keep their exported scope.",
                style = ShiinaType.Caption, color = colors.ink3,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            val result = memoryExportAll(runtime, context)
                            withContext(Dispatchers.Main) {
                                exportTitle = "JSON export (${result.rows.size} records)"
                                exportText = result.jsonText
                                runCatching { exportJsonLauncher.launch(memoryExportFileName("json")) }
                                    .onFailure { importNote = "Export picker unavailable: ${it.message}" }
                            }
                        }
                    },
                ) { Text("Save JSON…") }
                TextButton(
                    enabled = !busy,
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            val result = memoryExportAll(runtime, context)
                            withContext(Dispatchers.Main) {
                                exportTitle = "Markdown export (${result.rows.size} records)"
                                exportText = result.markdownText
                                runCatching { exportMdLauncher.launch(memoryExportFileName("md")) }
                                    .onFailure { importNote = "Export picker unavailable: ${it.message}" }
                            }
                        }
                    },
                ) { Text("Save Markdown…") }
                TextButton(
                    enabled = !busy,
                    onClick = {
                        runCatching {
                            openDocLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                        }.onFailure { importNote = "Import picker unavailable: ${it.message}" }
                    },
                ) { Text("Open JSON…") }
                TextButton(
                    enabled = !busy,
                    onClick = {
                        runCatching {
                            openMdLauncher.launch(arrayOf("text/markdown", "text/plain", "*/*"))
                        }.onFailure { importNote = "Import picker unavailable: ${it.message}" }
                    },
                ) { Text("Open Markdown…") }
            }
            if (busy) {
                Spacer(Modifier.height(4.dp))
                Text("Working…", style = ShiinaType.Caption, color = colors.ink3)
            }
            if (exportTitle.isNotBlank() && exportText != null) {
                Spacer(Modifier.height(6.dp))
                Text(exportTitle, style = ShiinaType.Caption, color = colors.ink2)
                Spacer(Modifier.height(4.dp))
                MemoryInputBox("Export", exportText ?: "", onValueChange = { _ -> })
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        copyToClipboard(context, exportTitle, exportText ?: "")
                        importNote = "Copied $exportTitle to the clipboard."
                    }) { Text("Copy") }
                }
            }
            Spacer(Modifier.height(8.dp))
            MemoryInputBox("Paste JSON or Markdown to import", importText, onValueChange = { importText = it })
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    enabled = importText.isNotBlank() && !busy,
                    onClick = {
                        busy = true
                        scope.launch(Dispatchers.IO) {
                            // Paste accepts either export: JSON by shape,
                            // anything else is tried as the Markdown shape.
                            val trimmed = importText.trimStart()
                            val result = if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
                                MemoryConsolidation.importJson(
                                    runtime.storeDb(), RecordScope.Global, importText,
                                )
                            } else {
                                MemoryConsolidation.importMarkdown(
                                    runtime.storeDb(), RecordScope.Global, importText,
                                )
                            }
                            withContext(Dispatchers.Main) {
                                busy = false
                                importNote = importSummary(result)
                                tick++
                            }
                        }
                    },
                ) { Text("Import", color = colors.accent) }
            }
            importNote?.let { note ->
                Text(note, style = ShiinaType.Caption, color = colors.ink3)
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    // IMP-184: Delete both is destructive and runs behind this confirm;
    // both values are fingerprinted for 30 days on confirm.
    denyBothConflict?.let { conflict ->
        AlertDialog(
            onDismissRequest = { denyBothConflict = null },
            title = { Text("Delete both values?", style = ShiinaType.Title, color = colors.ink) },
            text = {
                Text(
                    "${conflict.subject}.${conflict.predicate}\n" +
                        "Kept now: ${conflict.existing.obj}\n" +
                        "Newly noticed: ${conflict.incoming.obj}\n\n" +
                        "Neither value will be kept. Shiina will not ask about these exact values again for 30 days.",
                    style = ShiinaType.Body, color = colors.ink2,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    denyBothConflict = null
                    scope.launch(Dispatchers.IO) {
                        runCatching {
                            MemoryConsolidation.resolveConflict(
                                runtime.storeDb(), conflict, MemoryConflictResolution.DELETE_BOTH,
                            )
                        }
                        tick++
                    }
                }) { Text("Delete both", color = colors.bad) }
            },
            dismissButton = {
                TextButton(onClick = { denyBothConflict = null }) { Text("Cancel", color = colors.ink2) }
            },
            containerColor = colors.surface,
        )
    }
    // IMP-184: consolidation merges each near-duplicate pair into its
    // newer record (tags/pin/quote preserved, loser kept in history).
    // Confirm first; the result is reported in the Near-duplicates card.
    if (confirmConsolidation) {
        AlertDialog(
            onDismissRequest = { confirmConsolidation = false },
            title = { Text("Consolidate duplicates?", style = ShiinaType.Title, color = colors.ink) },
            text = {
                Text(
                    "${duplicatePairs.size} near-duplicate ${if (duplicatePairs.size == 1) "pair" else "pairs"} will merge into the newer record " +
                        "in each scope. Tags, pins and quotes carry over; merged-away records stay in history.",
                    style = ShiinaType.Body, color = colors.ink2,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmConsolidation = false
                    busy = true
                    scope.launch(Dispatchers.IO) {
                        val merged = MemoryConsolidation.consolidateAllScopes(
                            runtime.storeDb(), memoryScopesOf(context),
                        )
                        withContext(Dispatchers.Main) {
                            busy = false
                            consolidationNote = if (merged == 0) {
                                "No duplicates needed merging."
                            } else {
                                "Consolidated $merged duplicate(s) away."
                            }
                            // The Near-duplicates card hides once pairs hit
                            // zero, so also surface the result in the
                            // export/import note, which always renders.
                            importNote = consolidationNote
                        }
                        tick++
                    }
                }) { Text("Consolidate", color = colors.accent) }
            },
            dismissButton = {
                TextButton(onClick = { confirmConsolidation = false }) { Text("Cancel", color = colors.ink2) }
            },
            containerColor = colors.surface,
        )
    }
    // Learned notes (#29 follow-up): same AppKnowledgeFiles store Knowledge
    // used to decide from. Read here alongside the record rows so both
    // kinds of "waiting for you" are decided in one inbox. The store is
    // file IO, so reads/writes run on IO and tick re-reads (same pattern
    // as the record rows above, whose DB calls now run on IO too, IMP-032).
    val notesStore = remember(context) { AppKnowledgeFiles(context.filesDir) }
    var drafts by remember(tick) { mutableStateOf<List<AppKnowledgeDraft>>(emptyList()) }
    LaunchedEffect(tick) {
        drafts = withContext(Dispatchers.IO) {
            runCatching { notesStore.all() }.getOrDefault(emptyList())
        }
    }
    val noteWaiting = drafts.count {
        it.stage == AppKnowledgeStage.Draft || it.stage == AppKnowledgeStage.Trial
    }
    // Footer note under the record rows when notes are also waiting, so
    // the tab never claims "Nothing waiting." while a note decision pends.
    fun learnedNotesFooter(): String? = when {
        noteWaiting == 0 && drafts.isEmpty() -> null
        noteWaiting == 1 -> "1 learned note also waiting below — approve it here."
        noteWaiting > 1 -> "$noteWaiting learned notes also waiting below — approve them here."
        else -> "Learned notes below."
    }
    // One decision wiring for all three call sites below (empty-record,
    // notes-only, mixed): same IO + tick pattern Knowledge used.
    @Composable
    fun learnedNotesSection() {
        LearnedNotesInboxSection(
            drafts = drafts,
            onApprove = { draft ->
                scope.launch(Dispatchers.IO) {
                    runCatching { notesStore.approve(draft.id) }
                    tick++
                }
            },
            onReject = { draft ->
                scope.launch(Dispatchers.IO) {
                    runCatching { notesStore.reject(draft.id) }
                    tick++
                }
            },
            onTrialOutcome = { draft, good ->
                scope.launch(Dispatchers.IO) {
                    runCatching { notesStore.recordTrial(draft.appName, good) }
                    tick++
                }
            },
        )
    }
    if (pending.isEmpty() && noteWaiting == 0) {
        GroupCard {
            Column(Modifier.padding(16.dp)) {
                Text("Nothing waiting.", style = ShiinaType.Body, color = colors.ink2)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Things Shiina noticed will appear here for your approval.",
                    style = ShiinaType.Caption, color = colors.ink3,
                )
                learnedNotesFooter()?.let { footer ->
                    Spacer(Modifier.height(6.dp))
                    Text(footer, style = ShiinaType.Caption, color = colors.ink3)
                }
            }
        }
        learnedNotesSection()
        if (drafts.isNotEmpty()) Spacer(Modifier.height(16.dp))
        return
    }
    if (pending.isEmpty()) {
        // Notes waiting but no record proposals: still show the notes
        // (the empty-record card above only fires when both are clear).
        learnedNotesSection()
        Spacer(Modifier.height(16.dp))
        return
    }
    GroupCard(note = "Waiting for you") {
        Column(Modifier.padding(16.dp)) {
            Text("Shiina noticed a few things worth remembering.", style = ShiinaType.Body, color = colors.ink)
            Spacer(Modifier.height(10.dp))
            pending.forEach { meta ->
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Text("${meta.subject}.${meta.predicate} = ${meta.obj}", style = ShiinaType.Body, color = colors.ink)
                    Spacer(Modifier.height(2.dp))
                    val metaLine = buildString {
                        append(if ("auto-parked" in meta.tags) "Auto-parked · ${meta.scope.wire}" else "From: ${meta.scope.wire}")
                        confidenceLabel(meta.confidence)?.let { append(" · $it") }
                    }
                    Text(metaLine, style = ShiinaType.Caption, color = colors.ink3)
                    quotes["${meta.scope.wire}:${meta.id}"]?.let { quote ->
                        Text(
                            "You said: “$quote”",
                            style = ShiinaType.Caption, color = colors.ink3, maxLines = 2,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    // IMP-032: SQLite on IO, never Main (approve/move/deny
                    // all touch SQLite; tick re-reads on IO via LaunchedEffect).
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            scope.launch(Dispatchers.IO) {
                                runtime.storeDb().approvePending(meta.scope, meta.id)
                                tick++
                            }
                        }) { Text("Keep in session") }
                        TextButton(onClick = {
                            scope.launch(Dispatchers.IO) {
                                val db = runtime.storeDb()
                                // Move to global then approve the NEW id
                                // (moveRecord renames on collision).
                                val rec = db.readRecord(meta.scope, meta.id)
                                val newId = if (rec != null) {
                                    db.moveRecord(meta.scope, meta.id, RecordScope.Global, rec.folder) ?: meta.id
                                } else meta.id
                                db.approvePending(RecordScope.Global, newId)
                                tick++
                            }
                        }) { Text("Move to Global") }
                        // Inline scope menu (no picker dialog): "Move…" opens
                        // the session list in place; picking one moves AND
                        // approves in that scope.
                        Box {
                            TextButton(onClick = { moveMenuFor = meta.id }) { Text("Move…") }
                            DropdownMenu(
                                expanded = moveMenuFor == meta.id,
                                onDismissRequest = { moveMenuFor = null },
                            ) {
                                MoveToMenuItems(
                                    currentScope = meta.scope,
                                    currentFolder = meta.folder,
                                    onMove = { dest, destFolder ->
                                        scope.launch(Dispatchers.IO) {
                                            val db = runtime.storeDb()
                                            val rec = db.readRecord(meta.scope, meta.id)
                                            val newId = if (rec != null) {
                                                db.moveRecord(meta.scope, meta.id, dest, destFolder) ?: meta.id
                                            } else meta.id
                                            db.approvePending(dest, newId)
                                            tick++
                                        }
                                    },
                                    onDismiss = { moveMenuFor = null },
                                )
                            }
                        }
                        TextButton(onClick = {
                            scope.launch(Dispatchers.IO) {
                                val db = runtime.storeDb()
                                db.deny(meta.scope, meta.subject, meta.predicate, meta.obj)
                                db.denyPending(meta.scope, meta.id)
                                tick++
                            }
                        }) { Text("Deny", color = colors.bad) }
                    }
                }
            }
        }
    }
    learnedNotesSection()
    Spacer(Modifier.height(16.dp))
}

/**
 * IMP-184: one conflict, values side by side. The current value sits
 * on the left (weight 1) and the newly noticed value on the right;
 * each column names its provenance (kept now / waiting, pinned,
 * source, scope+folder, quote). Actions: keep current, keep new,
 * merge both (new value with current tags/pin/quote/body merged in),
 * or deny both (confirm dialog in the caller). Two pending rows put
 * "Waiting" on both sides.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConflictCard(
    conflict: MemoryConflict,
    onResolve: (MemoryConflictResolution) -> Unit,
) {
    val colors = LocalShiinaColors.current
    val existing = conflict.existing
    val incoming = conflict.incoming
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(
            "${conflict.subject}.${conflict.predicate}",
            style = ShiinaType.Body, color = colors.ink,
        )
        Spacer(Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (existing.pending) "Waiting" else "Kept now",
                    style = ShiinaType.Caption, color = colors.ink2,
                )
                Text(existing.obj, style = ShiinaType.Body, color = colors.ink)
                Text(conflictMetaLine(existing), style = ShiinaType.Caption, color = colors.ink3)
            }
            Column(Modifier.weight(1f)) {
                Text("Newly noticed", style = ShiinaType.Caption, color = colors.accent)
                Text(incoming.obj, style = ShiinaType.Body, color = colors.ink)
                Text(conflictMetaLine(incoming), style = ShiinaType.Caption, color = colors.ink3)
            }
        }
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { onResolve(MemoryConflictResolution.KEEP_EXISTING) }) {
                Text("Keep kept")
            }
            TextButton(onClick = { onResolve(MemoryConflictResolution.KEEP_INCOMING) }) {
                Text("Keep new")
            }
            TextButton(onClick = { onResolve(MemoryConflictResolution.MERGE) }) {
                Text("Merge both")
            }
            TextButton(onClick = { onResolve(MemoryConflictResolution.DELETE_BOTH) }) {
                Text("Delete both", color = colors.bad)
            }
        }
    }
}

/** Provenance line under one conflict value: scope, folder, pin, source. */
private fun conflictMetaLine(meta: MetaView): String = buildString {
    append(meta.scope.wire)
    if (meta.folder.isNotBlank()) append(" · ${meta.folder}")
    if (meta.pinned) append(" · Pinned")
    if (meta.sourceType.isNotBlank()) append(" · ${meta.sourceType}")
    if (meta.tags.isNotEmpty()) append(" · ${meta.tags.joinToString(", ")}")
}

/** IMP-184: one-line import outcome shared by the SAF and paste paths. */
private fun importSummary(result: MemoryImportResult): String = buildString {
    append("Imported ${result.imported} record(s)")
    if (result.skipped > 0) append(", skipped ${result.skipped}")
    if (result.secretSkipped > 0) append(", skipped ${result.secretSkipped} secret-shaped")
    append(".")
}

/** IMP-184: copy [text] under [label] with the system clipboard. */
private fun copyToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
}

/** IMP-184: file name offered by the SAF save pickers. */
private fun memoryExportFileName(ext: String): String {
    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
    return "shiina-memories-$stamp.$ext"
}

/**
 * IMP-184: export Global plus every session scope (the same scope
 * list the Inbox reads). Call on Dispatchers.IO.
 */
private fun memoryExportAll(runtime: MemoryRuntime, context: Context) =
    MemoryConsolidation.exportAllScopes(runtime.storeDb(), memoryScopesOf(context))

/** Global plus every session scope, newest conversations first as listed. */
private fun memoryScopesOf(context: Context): List<RecordScope> {
    val scopes = mutableListOf<RecordScope>(RecordScope.Global)
    scopes += runCatching {
        com.example.shiina.chat.ConversationStore.of(context).list()
            .map { RecordScope.Session(it.id) }
    }.getOrDefault(emptyList())
    return scopes
}

/**
 * Learned app notes in the Memory Inbox (#29 follow-up): the former
 * Knowledge "Learned notes" decision surface, moved verbatim — same
 * [AppKnowledgeFiles] store, same stage rules (Draft → Approve/Reject,
 * Trial → worked/didn't), same body rendering (front-matter body).
 * Knowledge now keeps only the catalog, write-note, and a link here.
 * Renders nothing when there are no notes, so the Inbox stays exactly
 * as it was for record-only users.
 */
@Composable
private fun LearnedNotesInboxSection(
    drafts: List<AppKnowledgeDraft>,
    onApprove: (AppKnowledgeDraft) -> Unit,
    onReject: (AppKnowledgeDraft) -> Unit,
    onTrialOutcome: (AppKnowledgeDraft, Boolean) -> Unit,
) {
    if (drafts.isEmpty()) return
    val colors = LocalShiinaColors.current
    GroupCard(note = "Learned notes") {
        Column(Modifier.padding(16.dp)) {
            Text(
                "Notes Shiina learned about an app, waiting for your approval.",
                style = ShiinaType.Body, color = colors.ink2,
            )
            Spacer(Modifier.height(10.dp))
            drafts.forEachIndexed { idx, d ->
                val stage = when (d.stage) {
                    AppKnowledgeStage.Draft -> "Waiting for your approval"
                    AppKnowledgeStage.Trial -> "Trial — verify it once, or Shiina drops it"
                    AppKnowledgeStage.Verified -> "Verified"
                    AppKnowledgeStage.Archived -> "Archived"
                }
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Text(
                        d.display.ifBlank { d.appName },
                        style = ShiinaType.Body, color = colors.ink,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "$stage · ${d.packageName.ifBlank { d.appName }}",
                        style = ShiinaType.Caption, color = colors.ink3,
                    )
                    val body = FrontMatter.parse(d.markdown).second.trim()
                    if (body.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(body, style = ShiinaType.Caption, color = colors.ink2)
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (d.stage == AppKnowledgeStage.Draft) {
                            TextButton(onClick = { onApprove(d) }) { Text("Approve", color = colors.accent) }
                            TextButton(onClick = { onReject(d) }) { Text("Reject", color = colors.bad) }
                        }
                        if (d.stage == AppKnowledgeStage.Trial) {
                            TextButton(onClick = { onTrialOutcome(d, true) }) {
                                Text("Used it — worked", color = colors.accent)
                            }
                            TextButton(onClick = { onTrialOutcome(d, false) }) {
                                Text("Used it — did not work", color = colors.bad)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Auto-saved: facts saved as ACTIVE memory without a tap (15 s timeout),
 * tagged `auto-parked` — listed here until the user moves them to
 * Global/Session (inline menu), keeps them (untag), or denies them
 * (30-day fingerprint). Scope moves are inline; no picker dialog. The
 * stored quote + confidence ride along as on the Inbox rows.
 */
@Composable
private fun AutoSavedSection(runtime: MemoryRuntime) {
    val context = LocalContext.current
    val colors = LocalShiinaColors.current
    var tick by remember { mutableStateOf(0) }
    var autoSaved by remember(tick) { mutableStateOf<List<MetaView>>(emptyList()) }
    var quotes by remember(tick) { mutableStateOf<Map<String, String?>>(emptyMap()) }
    var moveMenuFor by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(tick) {
        val (loaded, loadedQuotes) = withContext(Dispatchers.IO) {
            val db = runtime.storeDb()
            val scopes = mutableListOf<RecordScope>(RecordScope.Global)
            runCatching {
                com.example.shiina.chat.ConversationStore.of(context).list()
                    .forEach { scopes += RecordScope.Session(it.id) }
            }
            val rows = db.activeTagged(scopes, "auto-parked")
            rows to rows.associate { meta -> "${meta.scope.wire}:${meta.id}" to db.readRecord(meta.scope, meta.id)?.quote }
        }
        autoSaved = loaded
        quotes = loadedQuotes
    }
    if (autoSaved.isEmpty()) {
        GroupCard {
            Column(Modifier.padding(16.dp)) {
                Text("Nothing auto-saved.", style = ShiinaType.Body, color = colors.ink2)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Facts Shiina saved automatically when nobody answered in time will appear here.",
                    style = ShiinaType.Caption, color = colors.ink3,
                )
            }
        }
        return
    }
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
                    val metaLine = buildString {
                        append("Auto-saved · ${meta.scope.wire}")
                        confidenceLabel(meta.confidence)?.let { append(" · $it") }
                    }
                    Text(metaLine, style = ShiinaType.Caption, color = colors.ink3)
                    quotes["${meta.scope.wire}:${meta.id}"]?.let { quote ->
                        Text(
                            "You said: “$quote”",
                            style = ShiinaType.Caption, color = colors.ink3, maxLines = 2,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    runtime.storeDb().moveRecord(meta.scope, meta.id, RecordScope.Global, meta.folder)
                                }
                                tick++
                            }
                        }) { Text("Move to Global") }
                        Box {
                            TextButton(onClick = { moveMenuFor = meta.id }) { Text("Move…") }
                            DropdownMenu(
                                expanded = moveMenuFor == meta.id,
                                onDismissRequest = { moveMenuFor = null },
                            ) {
                                MoveToMenuItems(
                                    currentScope = meta.scope,
                                    currentFolder = meta.folder,
                                    onMove = { dest, destFolder ->
                                        scope.launch {
                                            withContext(Dispatchers.IO) {
                                                runtime.storeDb().moveRecord(meta.scope, meta.id, dest, destFolder)
                                            }
                                            tick++
                                        }
                                    },
                                    onDismiss = { moveMenuFor = null },
                                )
                            }
                        }
                        TextButton(onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    runtime.storeDb().setTags(meta.scope, meta.id, meta.tags.filter { it != "auto-parked" })
                                }
                                tick++
                            }
                        }) { Text("Keep") }
                        TextButton(onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    val db = runtime.storeDb()
                                    db.deny(meta.scope, meta.subject, meta.predicate, meta.obj)
                                    db.deleteRecord(meta.scope, meta.id)
                                }
                                tick++
                            }
                        }) { Text("Deny", color = colors.bad) }
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(16.dp))
}

/**
 * Scoped-record browser (former folder page, checklist #46): the records
 * of the selected scope/folder as ⋯-menu rows — Open/Edit, Pin, Move…
 * (inline session list), Rename/Delete folder, New folder/memory,
 * Paste here / Paste to session… — all in place, no separate page.
 * Cut/paste clipboard state is the same [MemoryClipboard] the folder
 * page used, so a cut here pastes there and vice versa. Shown only
 * when a scope or folder filter is active (the unfiltered Memories
 * list above is the default view); otherwise it stays collapsed to a
 * single "Browse folders" row so nothing is hidden. Row subtitles keep
 * the former page's context: scope wire + folder underneath, plus the
 * stored quote ("You said: …") and confidence when below 1.0.
 */
@Composable
private fun ScopedRecordsSection(
    runtime: MemoryRuntime,
    scopeFilter: RecordScope?,
    folderFilter: String,
    tick: Int,
    onTick: () -> Unit,
    onOpenFolder: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val colors = LocalShiinaColors.current
    // IMP-032: every SQLite write below runs on IO; reads already do via
    // LaunchedEffect above. refresh() only flips ticks (Main-safe state).
    val ioScope = rememberCoroutineScope()
    var expanded by remember(scopeFilter, folderFilter) { mutableStateOf(scopeFilter != null || folderFilter.isNotBlank()) }
    val scope = scopeFilter ?: RecordScope.Global
    var localTick by remember { mutableStateOf(0) }
    val effectiveTick = tick + localTick
    fun refresh() { localTick++; onTick() }
    var records by remember(scope, folderFilter, effectiveTick) { mutableStateOf<List<MetaView>>(emptyList()) }
    var quotes by remember(scope, folderFilter, effectiveTick) { mutableStateOf<Map<String, String?>>(emptyMap()) }
    var subs by remember(scope, folderFilter, effectiveTick) { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    var creatingFolder by remember { mutableStateOf(false) }
    var creatingRecord by remember { mutableStateOf(false) }
    var renamingFolder by remember { mutableStateOf<String?>(null) }
    var deletingFolder by remember { mutableStateOf<String?>(null) }
    var deletingRecord by remember { mutableStateOf<MetaView?>(null) }
    var editingRecord by remember { mutableStateOf<MetaView?>(null) }

    LaunchedEffect(scope, folderFilter, effectiveTick) {
        withContext(Dispatchers.IO) {
            val db = runtime.storeDb()
            records = db.forScope(scope, folderFilter.ifBlank { null })
            quotes = records.associate { rec -> rec.id to db.readRecord(scope, rec.id)?.quote }
            subs = db.subfolders(scope, folderFilter)
        }
    }

    fun db() = runtime.storeDb()
    fun cutLabel(): String? = when (val cut = MemoryClipboard.cut) {
        is MemoryClipboard.Cut.Record -> "Cut: ${cut.id}"
        is MemoryClipboard.Cut.FolderCut -> "Cut folder: ${cut.folder}"
        null -> null
    }

    // Inline "Paste to session…" items (checklist #46): Global + every
    // session in place on the ⋯ menu — picking one pastes the cut there
    // (record → session root, folder → its path), exactly what the former
    // SessionPickerDialog did, without the dialog.
    @Composable
    fun menuForPasteToSessionItems() {
        val cut = MemoryClipboard.cut ?: return
        fun paste(dest: RecordScope) {
            val c = MemoryClipboard.cut ?: return
            ioScope.launch(Dispatchers.IO) {
                val d = db()
                when (c) {
                    is MemoryClipboard.Cut.Record -> d.moveRecord(c.from, c.id, dest, "")
                    is MemoryClipboard.Cut.FolderCut -> d.moveFolder(c.from, c.folder, dest, "")
                }
                MemoryClipboard.cut = null
                menuFor = null
                refresh()
            }
        }
        DropdownMenuItem(
            text = { Text("Paste to Global") },
            onClick = { paste(RecordScope.Global) },
        )
        sessionsOf(context).forEach { conv ->
            val s = RecordScope.Session(conv.id)
            DropdownMenuItem(
                text = { Text("Paste to ${scopeLabelFor(s, sessionsOf(context))}") },
                onClick = { paste(s) },
            )
        }
    }

    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth()
                .clickable(role = Role.Button) { expanded = !expanded }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (expanded) "Folders in ${scopeLabelFor(scope, sessionsOf(context))}"
                else "Browse folders",
                style = ShiinaType.Body, color = colors.ink,
                modifier = Modifier.weight(1f),
            )
            Text(
                if (expanded) "Hide" else "Show",
                style = ShiinaType.Caption, color = colors.accent,
            )
        }
        if (!expanded) {
            return@Column
        }
        cutLabel()?.let { label ->
            Text(label, style = ShiinaType.Hint, color = colors.accent, modifier = Modifier.padding(bottom = 8.dp))
        }
        // Folder-scoped ⋯ actions (new folder/memory, paste) live on the
        // section header row so they stay one tap from the browser.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                TextButton(onClick = { menuFor = "root" }) { Text("⋯") }
                DropdownMenu(expanded = menuFor == "root", onDismissRequest = { menuFor = null }) {
                    DropdownMenuItem(text = { Text("New folder") }, onClick = { menuFor = null; creatingFolder = true })
                    DropdownMenuItem(text = { Text("New memory") }, onClick = { menuFor = null; creatingRecord = true })
                    if (MemoryClipboard.cut != null) {
                        DropdownMenuItem(text = { Text("Paste here") }, onClick = {
                            menuFor = null
                            val cut = MemoryClipboard.cut
                            if (cut != null) {
                                ioScope.launch(Dispatchers.IO) {
                                    val d = db()
                                    when (cut) {
                                        is MemoryClipboard.Cut.Record -> d.moveRecord(cut.from, cut.id, scope, folderFilter)
                                        is MemoryClipboard.Cut.FolderCut -> d.moveFolder(cut.from, cut.folder, scope, folderFilter)
                                    }
                                    MemoryClipboard.cut = null
                                    refresh()
                                }
                            }
                        })
                        // Inline paste-to-session (checklist #46): the
                        // session list opens in place — never the former
                        // SessionPickerDialog. Picking a session pastes
                        // the cut there (record keeps no folder, folder
                        // keeps its path), same as the old picker.
                        menuForPasteToSessionItems()
                    }
                }
            }
            Text(
                "Records in ${scopeLabelFor(scope, sessionsOf(context))}${if (folderFilter.isNotBlank()) " · $folderFilter" else ""}",
                style = ShiinaType.Caption, color = colors.ink3,
            )
        }
        if (subs.isEmpty() && records.isEmpty()) {
            GroupCard {
                Column(Modifier.padding(16.dp)) {
                    Text("Nothing here yet.", style = ShiinaType.Body, color = colors.ink2)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Use ⋯ to add a folder or a memory. Memories saved in this session show up here.",
                        style = ShiinaType.Caption, color = colors.ink3,
                    )
                }
            }
        } else {
            GroupCard {
                Column {
                    subs.forEach { (path, count) ->
                        val name = path.substringAfterLast('/')
                        Box {
                            ListRow(
                                title = name,
                                subtitle = "$count memories",
                                icon = ShiinaIcons.Folder,
                                onClick = { onOpenFolder(path) },
                                trailing = {
                                    Box(
                                        Modifier.size(40.dp)
                                            .clickable(role = Role.Button) { menuFor = "folder:$path" },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text("⋯", style = ShiinaType.Body, color = colors.ink3)
                                    }
                                },
                            )
                            DropdownMenu(expanded = menuFor == "folder:$path", onDismissRequest = { menuFor = null }) {
                                DropdownMenuItem(text = { Text("Open") }, onClick = {
                                    menuFor = null
                                    onOpenFolder(path)
                                })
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
                        val recSubtitle = buildString {
                            append(rec.obj)
                            append(" · ${rec.scope.wire}")
                            if (rec.folder.isNotBlank()) append(" · ${rec.folder}")
                            confidenceLabel(rec.confidence)?.let { append(" · $it") }
                            if (rec.pinned) append(" · Pinned")
                        }
                        val recQuote = quotes[rec.id]
                        Box {
                            ListRow(
                                title = "${rec.subject}.${rec.predicate}",
                                subtitle = recSubtitle,
                                icon = ShiinaIcons.Doc,
                                onClick = { editingRecord = rec },
                                trailing = {
                                    Box(
                                        Modifier.size(40.dp)
                                            .clickable(role = Role.Button) { menuFor = rec.id },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text("⋯", style = ShiinaType.Body, color = colors.ink3)
                                    }
                                },
                            )
                            DropdownMenu(expanded = menuFor == rec.id, onDismissRequest = { menuFor = null }) {
                                DropdownMenuItem(text = { Text(if (rec.pinned) "Unpin" else "Pin") }, onClick = {
                                    menuFor = null
                                    ioScope.launch(Dispatchers.IO) {
                                        db().setPinned(scope, rec.id, !rec.pinned)
                                        refresh()
                                    }
                                })
                                DropdownMenuItem(text = { Text("Edit") }, onClick = { menuFor = null; editingRecord = rec })
                                DropdownMenuItem(text = { Text("Move") }, onClick = {
                                    menuFor = null
                                    MemoryClipboard.cut = MemoryClipboard.Cut.Record(scope, rec.folder, rec.id)
                                    refresh()
                                })
                                DropdownMenuItem(text = { Text("Delete") }, onClick = { menuFor = null; deletingRecord = rec })
                            }
                            if (recQuote != null) {
                                Text(
                                    "You said: “$recQuote”",
                                    style = ShiinaType.Caption, color = colors.ink3, maxLines = 2,
                                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
                                )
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
                // IMP-152: register an explicit empty folder under the current
                // folder (never a rename); root memories stay at root.
                val clean = name.trim().trim('/')
                val parent = folderFilter.trim().trim('/')
                val full = if (parent.isBlank()) clean else "$parent/$clean"
                if (full.isNotBlank()) ioScope.launch(Dispatchers.IO) {
                    db().createFolder(scope, full)
                    refresh()
                }
            }
        }
    }
    if (creatingRecord) {
        RecordEditDialog(
            title = "New memory",
            initialSubject = "user", initialPredicate = "", initialObj = "",
        ) { subject, predicate, obj ->
            creatingRecord = false
            ioScope.launch(Dispatchers.IO) {
                db().put(scope, MemoryRecord(
                    id = "", subject = subject, predicate = predicate, obj = obj,
                    folder = folderFilter, sourceType = "manual", body = "$subject $predicate $obj",
                ))
                refresh()
            }
        }
    }
    renamingFolder?.let { path ->
        NamePromptDialog("Rename folder", hint = path.substringAfterLast('/'), initial = path.substringAfterLast('/')) { name ->
            renamingFolder = null
            if (name.isNotBlank()) {
                val parent = path.substringBeforeLast('/', "")
                val target = if (parent.isBlank()) name.trim('/') else "$parent/${name.trim('/')}"
                ioScope.launch(Dispatchers.IO) {
                    db().renameFolder(scope, path, target)
                    refresh()
                }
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
                    ioScope.launch(Dispatchers.IO) {
                        db().deleteFolder(scope, path)
                        refresh()
                    }
                }) { Text("Delete", color = colors.bad) }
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
                    ioScope.launch(Dispatchers.IO) {
                        db().deleteRecord(scope, rec.id)
                        refresh()
                    }
                }) { Text("Delete", color = colors.bad) }
            },
            dismissButton = { TextButton(onClick = { deletingRecord = null }) { Text("Cancel") } },
        )
    }
    editingRecord?.let { rec ->
        RecordEditDialog(
            title = "Edit memory",
            initialSubject = rec.subject, initialPredicate = rec.predicate, initialObj = rec.obj,
        ) { subject, predicate, obj ->
            editingRecord = null
            ioScope.launch(Dispatchers.IO) {
                val full = db().readRecord(scope, rec.id)
                if (full != null) {
                    db().put(scope, full.copy(subject = subject, predicate = predicate, obj = obj, body = "$subject $predicate $obj"))
                }
                refresh()
            }
        }
    }
}

/** Subject/predicate/value editor (former folder page's MemoryRecordDialog). */
@Composable
private fun RecordEditDialog(
    title: String,
    initialSubject: String,
    initialPredicate: String,
    initialObj: String,
    onDismiss: () -> Unit = {},
    onConfirm: (String, String, String) -> Unit,
) {
    val colors = LocalShiinaColors.current
    var subject by remember { mutableStateOf(initialSubject) }
    var predicate by remember { mutableStateOf(initialPredicate) }
    var obj by remember { mutableStateOf(initialObj) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = ShiinaType.Title, color = colors.ink) },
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
                onClick = { onConfirm(subject.trim(), predicate.trim(), obj.trim()) },
                enabled = subject.isNotBlank() && predicate.isNotBlank() && obj.isNotBlank(),
            ) { Text("Save", color = colors.accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = colors.ink2) } },
        containerColor = colors.surface,
    )
}

@Composable
private fun LabeledField(label: String, value: String, onChange: (String) -> Unit) {
    val colors = LocalShiinaColors.current
    Column {
        Text(label, style = ShiinaType.Label, color = colors.ink3)
        Spacer(Modifier.height(4.dp))
        MemoryInputBox(label, value, onChange)
    }
}

private fun sessionsOf(context: android.content.Context): List<com.example.shiina.core.chat.ConversationRecord> =
    runCatching { com.example.shiina.chat.ConversationStore.of(context).list() }.getOrDefault(emptyList())
