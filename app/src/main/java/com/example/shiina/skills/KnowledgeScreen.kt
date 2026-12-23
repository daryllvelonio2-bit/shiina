package com.example.shiina.skills

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import android.content.Intent
import android.net.Uri
import com.example.shiina.core.learn.knowledge.AppKnowledgeDraft
import com.example.shiina.core.learn.knowledge.AppKnowledgeStage
import com.example.shiina.core.learn.knowledge.GuideCatalog
import com.example.shiina.core.learn.knowledge.KnowledgeIndex
import com.example.shiina.core.learn.knowledge.KnowledgeStore
import com.example.shiina.core.learn.knowledge.GuideView
import com.example.shiina.core.learn.knowledge.KNOWLEDGE_KINDS
import com.example.shiina.core.learn.memory.MemoryStatus
import com.example.shiina.memory.MemoryRuntime
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.SearchField
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * P149 knowledge browser over the real core catalog ([GuideCatalog.loadBundled]
 * + `items`, filtered to [KNOWLEDGE_KINDS] = app/site knowledge). Detail uses
 * [GuideCatalog.view] with the guide's main file, plus the entry's tap
 * routes: `open` + `links` are read from the bundled resources directly
 * (the public `GuideInfo` model does not carry them; the APP.md/SITE.md
 * front matter does, parsed with core `FrontMatter`). Tapping a route
 * launches it (app link via VIEW intent, site via the browser surface
 * callback when the host supplies one).
 *
 * Learned notes (P149): the on-device [AppKnowledgeFiles] store holds
 * per-app supplements (draft -> trial -> verified, Shiina stage rules).
 * The "Learned notes" section lists them with approve/reject and
 * trial-outcome recording; a new note can be written for any app entry.
 * Consumption: `KnowledgeStore(learnedNotes = store.notes())` appends
 * the in-use note to that app's bundled body for task matching.
 *
 * P150 memory section: counts come from the real core `MemoryStore` via
 * [MemoryRuntime.items] (total; pending = `status == pending`), plus the
 * real task-memory count from `TaskMemoryStore.items` and the queued
 * import-request count from `MemoryRuntime.openRequest` (a skill shared
 * into the app queues one request, consumed by the Skills import preview).
 */

/** One knowledge row derived from a real catalog entry. */
data class KnowledgeEntryUi(
    val kind: String,
    val name: String,
    val display: String,
    val description: String,
    val files: List<String>,
    val apps: List<String> = emptyList(),
    val sites: List<String> = emptyList(),
)

fun knowledgeEntriesOf(catalog: GuideCatalog): List<KnowledgeEntryUi> =
    catalog.items
        .filter { it.kind in KNOWLEDGE_KINDS }
        .sortedWith(compareBy({ it.kind }, { it.display.lowercase() }))
        .map { info ->
            KnowledgeEntryUi(
                kind = info.kind,
                name = info.name,
                display = info.display,
                description = info.description,
                files = info.files,
                apps = info.apps,
                sites = info.sites,
            )
        }

/**
 * Mount contract (agent 1): push route for Knowledge, e.g. a "Knowledge"
 * row in Settings or from Skills. [catalog] defaults to the bundled catalog;
 * pass `GuideCatalog.withPersonal(...)` once an app `PersonalSkills` store
 * exists so personal skills appear too.
 */
@Composable
fun KnowledgeRoot(
    onBack: () -> Unit,
    catalog: GuideCatalog? = null,
    onOpenSite: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val runtime = remember(context) { MemoryRuntime.of(context) }
    val memoryItems by runtime.items().collectAsState(initial = emptyList())
    var search by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf<GuideCatalog?>(catalog) }
    var error by remember { mutableStateOf<String?>(null) }
    var detail by remember { mutableStateOf<KnowledgeEntryUi?>(null) }
    val notesStore = remember(context) { AppKnowledgeFiles(context.filesDir) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var drafts by remember { mutableStateOf<List<AppKnowledgeDraft>>(emptyList()) }
    var noteTick by remember { mutableStateOf(0) }
    var noteError by remember { mutableStateOf<String?>(null) }
    var writingFor by remember { mutableStateOf<KnowledgeEntryUi?>(null) }
    val taskItems by runtime.taskMemory().items.collectAsState(initial = emptyList())
    val openRequest by runtime.openRequest.collectAsState()

    LaunchedEffect(catalog) {
        if (catalog == null) {
            try {
                loaded = withContext(Dispatchers.IO) { GuideCatalog.loadBundled() }
            } catch (e: Exception) {
                error = e.message ?: "Knowledge catalog could not be read."
            }
        }
    }

    LaunchedEffect(noteTick) {
        drafts = withContext(Dispatchers.IO) { runCatching { notesStore.all() }.getOrDefault(emptyList()) }
        @Suppress("UNUSED_EXPRESSION") noteTick
    }

    PlainPage(title = "Knowledge", onBack = onBack) {
        Spacer(Modifier.height(8.dp))
        SearchField(value = search, onValueChange = { search = it }, placeholder = "Search apps and sites")
        val noteErr = noteError
        if (noteErr != null) {
            Spacer(Modifier.height(8.dp))
            GroupCard {
                ListRow(noteErr, chevron = false, first = true)
            }
        }
        Spacer(Modifier.height(12.dp))

        val current = loaded
        when {
            error != null -> {
                GroupCard {
                    ListRow("Catalog unavailable", subtitle = error!!, chevron = false, first = true)
                }
            }
            current == null -> {
                GroupCard {
                    ListRow("Reading knowledge…", chevron = false, first = true)
                }
            }
            else -> {
                val all = knowledgeEntriesOf(current)
                val query = search.trim().lowercase()
                val shown = if (query.isEmpty()) all else all.filter { e ->
                    listOf(e.name, e.display, e.description).any { it.lowercase().contains(query) } ||
                        e.apps.any { it.lowercase().contains(query) } ||
                        e.sites.any { it.lowercase().contains(query) }
                }
                GroupLabel(
                    when {
                        all.isEmpty() -> "0 entries"
                        query.isEmpty() -> "${all.size} entries"
                        else -> "${shown.size} of ${all.size} entries"
                    }
                )
                GroupCard {
                    if (all.isEmpty()) {
                        // Checklist #29: the empty catalog is not a dead end —
                        // the next step is writing a learned note below.
                        ListRow(
                            "No knowledge entries",
                            subtitle = "The bundled catalog is empty in this build (0 app/site guides). Write a learned note below to add one.",
                            chevron = false, first = true,
                        )
                    } else if (shown.isEmpty()) {
                        ListRow("No matches", subtitle = "Nothing matches \"$search\"", chevron = false, first = true)
                    }
                    shown.forEachIndexed { idx, entry ->
                        ListRow(
                            title = entry.display,
                            subtitle = buildString {
                                append(if (entry.kind == KnowledgeIndex.APP) "App" else "Site")
                                append(" · ")
                                append(entry.name)
                                if (entry.description.isNotBlank()) {
                                    append(" — ")
                                    append(entry.description)
                                }
                            },
                            chevron = true, first = idx == 0,
                        ) { detail = entry }
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        GroupLabel("Learned notes on this device")
        LearnedNotesSection(
            drafts = drafts,
            onApprove = { draft ->
                scope.launch(Dispatchers.IO) {
                    runCatching { notesStore.approve(draft.id) }
                    noteTick++
                }
            },
            onReject = { draft ->
                scope.launch(Dispatchers.IO) {
                    runCatching { notesStore.reject(draft.id) }
                    noteTick++
                }
            },
            onTrialOutcome = { draft, good ->
                scope.launch(Dispatchers.IO) {
                    runCatching { notesStore.recordTrial(draft.appName, good) }
                    noteTick++
                }
            },
        )

        Spacer(Modifier.height(16.dp))
        GroupLabel("Memory")
        MemoryImportSection(
            MemoryImportUiState(
                totalItems = memoryItems.size,
                pendingApprovals = memoryItems.count { it.status == MemoryStatus.pending },
                taskSummaries = taskItems.size,
                pendingImportRequests = if (openRequest?.import != null) 1 else 0,
            ),
        )
        FooterNote(
            "Guides are the bundled catalog. Learned notes live on this device and are appended to " +
                "that app's guide when Shiina works in it. Memories are counted from the on-device store."
        )
    }

    writingFor?.let { entry ->
        WriteLearnedNoteDialog(
            entry = entry,
            onDismiss = { writingFor = null },
            onSave = { text ->
                scope.launch(Dispatchers.IO) {
                    val pkg = knowledgePackages(entry).firstOrNull().orEmpty()
                    // IMP-156: surface refusal instead of closing silently.
                    val savedNote = runCatching {
                        notesStore.putUserNote(
                            appName = entry.name, display = entry.display,
                            packageName = pkg, markdown = text,
                            nowMs = System.currentTimeMillis(),
                        )
                    }.getOrNull()
                    withContext(Dispatchers.Main) {
                        if (savedNote == null) {
                            noteError = "Couldn't save that note — please try again."
                        }
                        writingFor = null
                        noteTick++
                    }
                }
            },
        )
    }

    detail?.let { entry ->
        val cat = loaded
        if (cat != null) {
            KnowledgeDetailDialog(
                entry = entry, catalog = cat,
                onDismiss = { detail = null },
                onOpenSite = onOpenSite,
                onWriteNote = { writingFor = entry },
            )
        }
    }
}

@Composable
fun KnowledgeDetailDialog(
    entry: KnowledgeEntryUi,
    catalog: GuideCatalog,
    onDismiss: () -> Unit,
    onOpenSite: ((String) -> Unit)? = null,
    onWriteNote: (() -> Unit)? = null,
) {
    val colors = LocalShiinaColors.current
    val context = LocalContext.current
    var content by remember(entry.kind, entry.name) { mutableStateOf<String?>(null) }
    var failure by remember(entry.kind, entry.name) { mutableStateOf<String?>(null) }
    var routes by remember(entry.kind, entry.name) { mutableStateOf<List<KnowledgeRouteUi>>(emptyList()) }

    LaunchedEffect(entry.kind, entry.name) {
        val qualified = "${entry.kind}:${entry.name}"
        routes = withContext(Dispatchers.IO) { knowledgeRoutes(entry) }
        val view = withContext(Dispatchers.IO) { catalog.view(qualified, note = "", among = KNOWLEDGE_KINDS) }
        when (view) {
            is GuideView.Found -> content = view.content
            is GuideView.Failed -> failure = view.message
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(entry.display) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    buildString {
                        append(if (entry.kind == KnowledgeIndex.APP) "App" else "Site")
                        append(" · ")
                        append(entry.name)
                        if (entry.description.isNotBlank()) append(" — ${entry.description}")
                    },
                    style = ShiinaType.Caption, color = colors.ink3,
                )
                if (entry.apps.isNotEmpty()) {
                    Text("Apps: ${entry.apps.joinToString()}", style = ShiinaType.Caption, color = colors.ink3, modifier = Modifier.padding(top = 2.dp))
                }
                if (entry.sites.isNotEmpty()) {
                    Text("Sites: ${entry.sites.joinToString()}", style = ShiinaType.Caption, color = colors.ink3, modifier = Modifier.padding(top = 2.dp))
                }
                Spacer(Modifier.height(8.dp))
                when {
                    failure != null -> Text(
                        failure!!, style = ShiinaType.Caption, color = colors.bad,
                    )
                    content == null -> Text("Reading…", style = ShiinaType.Caption, color = colors.ink3)
                    else -> SkillReadingView(content!!, Modifier.fillMaxWidth().heightIn(max = 360.dp))
                }
                if (routes.isNotEmpty()) {
                    Text("Tap routes", style = ShiinaType.Caption, color = colors.ink3,
                        modifier = Modifier.padding(top = 10.dp))
                    routes.forEach { route ->
                        Text(
                            "› ${route.label}",
                            style = ShiinaType.Caption, color = colors.accent,
                            modifier = Modifier.padding(top = 4.dp)
                                .clickable { launchKnowledgeRoute(context, route, onOpenSite) },
                        )
                    }
                }
                val writeNote = onWriteNote
                if (writeNote != null) {
                    TextButton(onClick = writeNote) { Text("Write a learned note for this ${if (entry.kind == KnowledgeIndex.APP) "app" else "site"}") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** P150 state derived from the real memory store (see file header). */
data class MemoryImportUiState(
    val totalItems: Int,
    val pendingApprovals: Int,
    /** Past-job summaries in the real task-memory store (P144 count). */
    val taskSummaries: Int = 0,
    /** Skill files shared into the app and queued for the import preview (P150). */
    val pendingImportRequests: Int = 0,
)

@Composable
fun MemoryImportSection(state: MemoryImportUiState) {
    GroupCard {
        ListRow(
            "Saved memories",
            subtitle = if (state.totalItems == 1) "1 item on this device" else "${state.totalItems} items on this device",
            chevron = false, first = true,
        )
        ListRow(
            "Pending approvals",
            subtitle = if (state.pendingApprovals == 0) "None waiting" else "${state.pendingApprovals} waiting for your approval",
            chevron = false,
        )
        ListRow(
            "Past-job summaries",
            subtitle = if (state.taskSummaries == 0) "None recorded yet" else "${state.taskSummaries} recorded (used for \u201cdo it like last time\u201d searches)",
            chevron = false,
        )
        ListRow(
            "Import requests",
            subtitle = if (state.pendingImportRequests > 0) {
                "${state.pendingImportRequests} queued — open Skills to preview the shared skill"
            } else {
                "None queued — a skill file shared to Shiina opens the import preview in Skills"
            },
            chevron = false,
        )
    }
}

// ----------------------------------------------------------------------
// P149 tap routes + learned notes (real bundled front matter + store).

/** One tappable route from an entry's front matter (`open` / `links`). */
data class KnowledgeRouteUi(val label: String, val uri: String, val packageName: String? = null)

/**
 * Reads the entry's bundled APP.md/SITE.md front matter (`open`, `links`)
 * straight from resources — the public GuideInfo model omits them, but
 * they are the recorded tap routes for this app/site.
 */
fun knowledgeRoutes(entry: KnowledgeEntryUi): List<KnowledgeRouteUi> {
    val loader = KnowledgeScreen::class.java.classLoader ?: return emptyList()
    val rel = "${KnowledgeIndex.dirOf(entry.kind)}/${entry.name}/${KnowledgeIndex.fileOf(entry.kind)}"
    val text = loader.getResourceAsStream(rel)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: return emptyList()
    val meta = com.example.shiina.core.learn.knowledge.FrontMatter.parse(text).first
    fun many(k: String): List<String> = when (val v = meta[k]) {
        is List<*> -> v.filterIsInstance<String>().map(String::trim).filter(String::isNotEmpty)
        is String -> listOf(v.trim()).filter(String::isNotEmpty)
        else -> emptyList()
    }
    val open = (meta["open"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
    val routes = mutableListOf<KnowledgeRouteUi>()
    open?.let { routes += KnowledgeRouteUi("Open ${entry.display}", it) }
    for (raw in many("links")) {
        val parts = raw.split('|').map(String::trim)
        if (parts.size in 2..3 && parts.all(String::isNotEmpty)) {
            routes += KnowledgeRouteUi(parts[0], parts[1], parts.getOrNull(2))
        }
    }
    return routes
}

fun knowledgePackages(entry: KnowledgeEntryUi): List<String> {
    val loader = KnowledgeScreen::class.java.classLoader ?: return emptyList()
    val rel = "${KnowledgeIndex.dirOf(entry.kind)}/${entry.name}/${KnowledgeIndex.fileOf(entry.kind)}"
    val text = loader.getResourceAsStream(rel)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: return emptyList()
    val meta = com.example.shiina.core.learn.knowledge.FrontMatter.parse(text).first
    return when (val v = meta["packages"]) {
        is List<*> -> v.filterIsInstance<String>().map(String::trim).filter(String::isNotEmpty)
        is String -> listOfNotNull(v.trim().takeIf { it.isNotEmpty() })
        else -> emptyList()
    }
}

/** Launch a route: web links go to the host browser surface when given, else a VIEW intent. */
fun launchKnowledgeRoute(
    context: android.content.Context,
    route: KnowledgeRouteUi,
    onOpenSite: ((String) -> Unit)? = null,
): Boolean {
    val isWeb = route.uri.startsWith("http://") || route.uri.startsWith("https://")
    if (isWeb && route.packageName.isNullOrBlank() && onOpenSite != null) {
        onOpenSite(route.uri)
        return true
    }
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(route.uri))
    route.packageName?.takeIf { it.isNotBlank() }?.let { intent.setPackage(it) }
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching { context.startActivity(intent); true }.getOrDefault(false)
}

/** Knowledge-screen classloader anchor (bundled resources live on this classpath). */
private object KnowledgeScreen

@Composable
private fun LearnedNotesSection(
    drafts: List<AppKnowledgeDraft>,
    onApprove: (AppKnowledgeDraft) -> Unit,
    onReject: (AppKnowledgeDraft) -> Unit,
    onTrialOutcome: (AppKnowledgeDraft, Boolean) -> Unit,
) {
    val colors = LocalShiinaColors.current
    GroupCard {
        if (drafts.isEmpty()) {
            ListRow(
                "No learned notes yet",
                subtitle = "Notes Shiina learns about an app appear here for your approval",
                chevron = false, first = true,
            )
        }
        drafts.forEachIndexed { idx, d ->
            val stage = when (d.stage) {
                AppKnowledgeStage.Draft -> "Waiting for your approval"
                AppKnowledgeStage.Trial -> "Trial — verify it once, or Shiina drops it"
                AppKnowledgeStage.Verified -> "Verified"
                AppKnowledgeStage.Archived -> "Archived"
            }
            Column(Modifier.fillMaxWidth()) {
                ListRow(
                    title = d.display.ifBlank { d.appName },
                    subtitle = "$stage · ${d.packageName.ifBlank { d.appName }}",
                    chevron = false, first = idx == 0,
                )
                val body = com.example.shiina.core.learn.knowledge.FrontMatter.parse(d.markdown).second.trim()
                if (body.isNotBlank()) {
                    Text(body, style = ShiinaType.Caption, color = colors.ink2,
                        modifier = Modifier.padding(start = 16.dp, bottom = 4.dp))
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)) {
                    if (d.stage == AppKnowledgeStage.Draft) {
                        Text("Approve", style = ShiinaType.Caption, color = colors.accent,
                            modifier = Modifier.clickable { onApprove(d) }.padding(horizontal = 8.dp, vertical = 8.dp))
                        Text("Reject", style = ShiinaType.Caption, color = colors.bad,
                            modifier = Modifier.clickable { onReject(d) }.padding(horizontal = 8.dp, vertical = 8.dp))
                    }
                    if (d.stage == AppKnowledgeStage.Trial) {
                        Text("Used it — worked", style = ShiinaType.Caption, color = colors.accent,
                            modifier = Modifier.clickable { onTrialOutcome(d, true) }.padding(horizontal = 8.dp, vertical = 8.dp))
                        Text("Used it — did not work", style = ShiinaType.Caption, color = colors.bad,
                            modifier = Modifier.clickable { onTrialOutcome(d, false) }.padding(horizontal = 8.dp, vertical = 8.dp))
                    }
                }
            }
        }
        ListRow(
            "Write a note for an app",
            subtitle = "Open an app guide above and use Write a learned note there",
            chevron = false,
        )
    }
}

@Composable
private fun WriteLearnedNoteDialog(
    entry: KnowledgeEntryUi,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var text by remember(entry.kind, entry.name) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Learned note for ${entry.display}") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    "Short facts only (what to tap, what to avoid). It waits for your approval under Learned notes, then Shiina uses it with that app's guide.",
                    style = ShiinaType.Hint, color = LocalShiinaColors.current.ink3,
                )
                SkillTextField("Note", text, singleLine = false) { text = it }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(text.trim()) }, enabled = text.isNotBlank()) { Text("Save draft") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
