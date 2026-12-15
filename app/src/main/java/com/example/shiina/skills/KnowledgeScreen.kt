package com.example.shiina.skills

import androidx.compose.foundation.layout.Column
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
import com.example.shiina.core.learn.knowledge.GuideCatalog
import com.example.shiina.core.learn.knowledge.GuideView
import com.example.shiina.core.learn.knowledge.KNOWLEDGE_KINDS
import com.example.shiina.core.learn.knowledge.KnowledgeIndex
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
import kotlinx.coroutines.withContext

/**
 * P149 knowledge browser over the real core catalog ([GuideCatalog.loadBundled]
 * + `items`, filtered to [KNOWLEDGE_KINDS] = app/site knowledge). Detail uses
 * [GuideCatalog.view] with the guide's main file. REPORT: the public
 * `GuideInfo` model carries no tap-route/`links`/`open` fields (those live on
 * the internal index rows / `KnowledgeEntry`), so no recorded-steps list can
 * be shown from the public API; detail shows the guide content plus its
 * registered apps/sites only.
 *
 * REPORT: there is no public write API for learned knowledge notes in this
 * build — `KnowledgeStore` is read-only assembly (bundled + notes maps
 * supplied at construction), `KnowledgeIndex` writes only at build time, and
 * `GuideCatalog` has no save method. The detail view is therefore read-only
 * and says so; editing needs a store API (e.g. `KnowledgeStore.saveNote`).
 *
 * P150 memory section: counts come from the real core `MemoryStore` via
 * [MemoryRuntime.items] (`MemoryItem` list size; pending = `status == pending`).
 * REPORT (BLOCKED): no import-request type/API exists anywhere in `memory/`
 * or core `learn/memory/` (grep-proven: no `ImportRequest`, no pending-import
 * store), so the section shows the real counts and states that plainly
 * instead of listing invented requests.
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
fun KnowledgeRoot(onBack: () -> Unit, catalog: GuideCatalog? = null) {
    val context = LocalContext.current
    val runtime = remember(context) { MemoryRuntime.of(context) }
    val memoryItems by runtime.items().collectAsState(initial = emptyList())
    var search by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf<GuideCatalog?>(catalog) }
    var error by remember { mutableStateOf<String?>(null) }
    var detail by remember { mutableStateOf<KnowledgeEntryUi?>(null) }

    LaunchedEffect(catalog) {
        if (catalog == null) {
            try {
                loaded = withContext(Dispatchers.IO) { GuideCatalog.loadBundled() }
            } catch (e: Exception) {
                error = e.message ?: "Knowledge catalog could not be read."
            }
        }
    }

    PlainPage(title = "Knowledge", onBack = onBack) {
        Spacer(Modifier.height(8.dp))
        SearchField(value = search, onValueChange = { search = it }, placeholder = "Search apps and sites")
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
                        ListRow(
                            "No knowledge entries",
                            subtitle = "The bundled catalog is empty in this build (0 app/site guides).",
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
        GroupLabel("Memory")
        MemoryImportSection(
            MemoryImportUiState(
                totalItems = memoryItems.size,
                pendingApprovals = memoryItems.count { it.status == MemoryStatus.pending },
            ),
        )
        FooterNote(
            "Knowledge guides are read-only in this build: the catalog has no save API for learned notes yet. " +
                "Memories are counted from the on-device memory store."
        )
    }

    detail?.let { entry ->
        val cat = loaded
        if (cat != null) {
            KnowledgeDetailDialog(entry = entry, catalog = cat, onDismiss = { detail = null })
        }
    }
}

@Composable
fun KnowledgeDetailDialog(entry: KnowledgeEntryUi, catalog: GuideCatalog, onDismiss: () -> Unit) {
    val colors = LocalShiinaColors.current
    var content by remember(entry.kind, entry.name) { mutableStateOf<String?>(null) }
    var failure by remember(entry.kind, entry.name) { mutableStateOf<String?>(null) }

    LaunchedEffect(entry.kind, entry.name) {
        val qualified = "${entry.kind}:${entry.name}"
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
                Text(
                    "Read-only: the catalog has no learned-notes save API in this build.",
                    style = ShiinaType.Hint, color = colors.ink3,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** P150 state derived from the real memory store (see file header). */
data class MemoryImportUiState(
    val totalItems: Int,
    val pendingApprovals: Int,
    /** False today: no import-request API exists in the memory store. */
    val hasImportRequestApi: Boolean = false,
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
            "Import requests",
            subtitle = "No import-request API exists in the memory store, so there is nothing to list — " +
                "this does not claim that any import happened or was refused.",
            chevron = false,
        )
    }
}
