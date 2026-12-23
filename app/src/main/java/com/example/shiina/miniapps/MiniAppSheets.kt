package com.example.shiina.miniapps

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.core.miniapp.ActionKind
import com.example.shiina.core.miniapp.ActionResult
import com.example.shiina.core.miniapp.FeedState
import com.example.shiina.core.miniapp.PageCaller
import com.example.shiina.core.miniapp.RollbackResult
import com.example.shiina.core.miniapp.VersionInfo
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.SelectChip
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * P214/P215 + checklist #25: one Activity sheet for a mini app. The former
 * Change log / Versions / Data sources sheets and the Chat actions panel
 * are now the four sections of this sheet (section switch on top, Export
 * and Delete at the foot); collapsing presentation, never the
 * confirmations — per-batch undo stays a button, and restoring a version
 * with its data snapshot still needs the shape-compatibility warning
 * dialog below. All data comes from core that exists today:
 * - Actions: manifest-declared actions via `port.run`/`port.query`
 *   (source `user`); free-form chat is not wired for mini apps yet and
 *   the section says so.
 * - Log: `store.engine(id).recent(N)` + `undone()`, undo via `port.undo`.
 * - Versions: `store.versions(id)`, rollback via `MiniAppSaver.rollback`
 *   (snapshot manifests are already stored per version dir by the store;
 *   `NeedsSnapshot`/`NoSnapshot` are reported, never faked).
 * - Feeds: manifest `feeds` + persisted `FeedState` in the store entry.
 *   Toggling persists the config only — scheduling/execution needs the
 *   host trigger store + Run, which is not wired yet, and the section
 *   says so.
 */

enum class MiniAppActivitySection { Actions, Log, Versions, Feeds }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MiniAppSheetFrame(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val colors = LocalShiinaColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = colors.surface) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 640.dp).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(title, style = ShiinaType.Title, color = colors.ink)
            content()
            Spacer(Modifier.height(20.dp))
        }
    }
}

private fun formatTime(ms: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

/**
 * Checklist #25: the one Activity sheet. Sections are switched in place
 * (drafts/messages hoisted here, so a result like "Undid batch #n" stays
 * visible while switching). Export/Delete keep their existing dialogs and
 * confirms in the caller; this sheet only routes to them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MiniAppActivitySheet(
    appId: String,
    onDismiss: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val runtime = remember(appId) { MiniAppsRuntime.get(context) }
    var section by remember(appId) { mutableStateOf(MiniAppActivitySection.Actions) }
    var message by remember(appId) { mutableStateOf<String?>(null) }

    MiniAppSheetFrame("Activity", onDismiss) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SelectChip("Actions", selected = section == MiniAppActivitySection.Actions) {
                section = MiniAppActivitySection.Actions
            }
            SelectChip("Change log", selected = section == MiniAppActivitySection.Log) {
                section = MiniAppActivitySection.Log
            }
            SelectChip("Versions", selected = section == MiniAppActivitySection.Versions) {
                section = MiniAppActivitySection.Versions
            }
            SelectChip("Data sources", selected = section == MiniAppActivitySection.Feeds) {
                section = MiniAppActivitySection.Feeds
            }
        }
        if (message != null) FooterNote(message!!)

        when (section) {
            MiniAppActivitySection.Actions -> MiniAppActionsSection(
                appId = appId,
                runtime = runtime,
                onOpenLog = { text ->
                    message = text
                    section = MiniAppActivitySection.Log
                },
            )
            MiniAppActivitySection.Log -> MiniAppLogSection(appId, runtime) { message = it }
            MiniAppActivitySection.Versions -> MiniAppVersionsSection(appId, runtime) { message = it }
            MiniAppActivitySection.Feeds -> MiniAppFeedsSection(appId, runtime) { message = it }
        }

        GroupLabel("App")
        GroupCard {
            ListRow(
                title = "Export…",
                subtitle = "Save a .shiinaapp package of this app",
                icon = ShiinaIcons.Download,
                first = true,
                chevron = true,
                onClick = { onExport() },
            )
            ListRow(
                title = "Delete",
                subtitle = "Remove this app, its versions and its data",
                icon = ShiinaIcons.Close,
                danger = true,
                chevron = false,
                onClick = { onDelete() },
            )
        }
    }
}

/**
 * Declared actions (formerly the Chat actions panel under the page):
 * record/query through the core port with declared actions from the real
 * manifest. No chat engine is wired in Shiina yet, so free-form "ask
 * Shiina/it" is honestly unavailable — this section only runs actions the
 * manifest declares, via `port.run` (source `user`), and shows the port's
 * rejection text when an action cannot run.
 */
@Composable
private fun MiniAppActionsSection(
    appId: String,
    runtime: MiniAppsRuntime,
    onOpenLog: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val manifest by produceState<com.example.shiina.core.miniapp.MiniAppManifest?>(null, appId) {
        value = withContext(Dispatchers.IO) { runCatching { runtime.store.manifest(appId) }.getOrNull() }
    }
    var result by remember(appId) { mutableStateOf<String?>(null) }
    var busyAction by remember(appId) { mutableStateOf<String?>(null) }
    val colors = LocalShiinaColors.current

    Text(
        "Runs this app's declared actions through the same core port the page bridge uses. " +
            "Free-form chat with Shiina is not wired for mini apps yet.",
        style = ShiinaType.Caption, color = colors.ink3,
    )
    val m = manifest
    if (m == null) {
        Text("Manifest unavailable.", style = ShiinaType.Caption, color = colors.bad)
    } else if (m.actions.isEmpty()) {
        Text("This app declares no actions.", style = ShiinaType.Caption, color = colors.ink3)
    } else {
        m.actions.entries.sortedBy { it.key }.forEach { (name, decl) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(name, style = ShiinaType.Body, color = colors.ink)
                    Text(
                        "${decl.kind.name}" + (decl.title.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()),
                        style = ShiinaType.Caption, color = colors.ink3,
                    )
                }
                TextButton(
                    enabled = busyAction == null,
                    onClick = {
                        busyAction = name
                        scope.launch {
                            val outcome = withContext(Dispatchers.IO) {
                                runCatching {
                                    when (decl.kind) {
                                        ActionKind.query, ActionKind.aggregate -> runtime.port.query(
                                            appId, name, null, JsonObject(emptyMap()), forModel = false,
                                        )
                                        else -> runtime.port.run(
                                            appId, name, JsonObject(emptyMap()), "user",
                                            allowAsk = true, page = PageCaller { true },
                                        )
                                    }
                                }
                            }
                            busyAction = null
                            result = outcome.fold(
                                onSuccess = { r -> describeResult(name, r) },
                                onFailure = { e -> "$name failed: ${e.message ?: e.javaClass.simpleName}" },
                            )
                        }
                    },
                ) { Text(if (busyAction == name) "Running…" else "Run") }
            }
        }
        Text(
            "Actions run with no parameters. If an action needs parameters, use a declared query from the page, or say so in chat once it is wired.",
            style = ShiinaType.Hint, color = colors.ink3,
        )
    }
    if (result != null) {
        Spacer(Modifier.height(6.dp))
        Text(result!!, style = ShiinaType.Caption, color = colors.ink)
    }
    TextButton(onClick = {
        scope.launch {
            val log = withContext(Dispatchers.IO) {
                runCatching { runtime.store.engine(appId, runtime.zone).recent(5) }.getOrDefault(emptyList())
            }
            onOpenLog(
                if (log.isEmpty()) "No recent changes to undo."
                else log.firstOrNull { it.action != "undo" && !it.action.startsWith("undo:") }
                    ?.let { "Latest undoable batch is #${it.batch} (${it.summary}). Open Change log to undo it." }
                    ?: "No undoable batch in the recent change log.",
            )
        }
    }) { Text("What can I undo?") }
}

private fun describeResult(action: String, r: ActionResult): String = when (r) {
    is ActionResult.Wrote -> "$action done: ${r.op} batch #${r.batch}, ${r.rows.size} row(s)." +
        (r.note?.let { " $it" }.orEmpty())
    is ActionResult.Rows -> "$action returned ${r.rows.size} of ${r.total} row(s): " +
        r.rows.take(3).joinToString("; ") { row -> row.joinToString(", ") { cellText(it) } }
    is ActionResult.Rejected -> "$action was rejected (${r.code}): ${r.message}"
    is ActionResult.Deferred -> "$action needs the host (${r.decl.kind.name}) and was not carried out."
}

private fun cellText(e: JsonElement): String = when (e) {
    is JsonPrimitive -> e.content
    else -> e.toString()
}

/** Change log with per-batch undo (port.undo, source `user`). */
@Composable
private fun MiniAppLogSection(appId: String, runtime: MiniAppsRuntime, onMessage: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var refresh by remember(appId) { mutableStateOf(0) }

    val data by produceState<Pair<List<com.example.shiina.core.miniapp.LogLine>, Set<Long>>?>(
        null, appId, refresh,
    ) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val engine = runtime.store.engine(appId, runtime.zone)
                engine.recent(50) to engine.undone()
            }.getOrNull()
        }
    }

    val d = data
    when {
        d == null -> Text("Loading…", style = ShiinaType.Body, color = LocalShiinaColors.current.ink3)
        d.first.isEmpty() -> Text(
            "No changes recorded yet. Actions this app runs will appear here for 30 days.",
            style = ShiinaType.Body, color = LocalShiinaColors.current.ink3,
        )
        else -> {
            GroupCard {
                // Group log lines by batch, newest first (recent() is already batch-desc).
                val batches = d.first.groupBy { it.batch }.entries.sortedByDescending { it.key }
                batches.forEachIndexed { i, (batch, lines) ->
                    val alreadyUndone = batch in d.second || lines.any { it.action.startsWith("undo:") }
                    val undoBatch: Long? = lines.firstOrNull { it.action.startsWith("undo:") }
                        ?.action?.removePrefix("undo:")?.toLongOrNull()
                    val labelBatch = undoBatch ?: batch
                    ListRow(
                        title = "#$labelBatch · " + lines.joinToString(", ") { it.summary },
                        subtitle = (lines.firstOrNull()?.let { "${formatTime(it.atMs)} · ${it.source} · ${it.action}" }.orEmpty()) +
                            (if (alreadyUndone) " · undone" else ""),
                        icon = ShiinaIcons.List,
                        first = i == 0,
                        chevron = false,
                        value = if (alreadyUndone) "Undone" else null,
                    )
                    if (!alreadyUndone) {
                        Row(Modifier.fillMaxWidth().padding(start = 60.dp, end = 16.dp, bottom = 6.dp)) {
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = {
                                scope.launch {
                                    val r = withContext(Dispatchers.IO) {
                                        runCatching { runtime.port.undo(appId, batch, "user") }
                                    }
                                    onMessage(
                                        r.fold(
                                            onSuccess = { res ->
                                                when (res) {
                                                    is ActionResult.Wrote -> "Undid batch #$batch (${res.rows.size} row(s))."
                                                    is ActionResult.Rejected -> "Undo rejected (${res.code}): ${res.message}"
                                                    else -> "Undo finished."
                                                }
                                            },
                                            onFailure = { e -> "Undo failed: ${e.message ?: e.javaClass.simpleName}" },
                                        ),
                                    )
                                    refresh++
                                }
                            }) { Text("Undo this batch") }
                        }
                    }
                }
            }
            FooterNote("Undo restores only fields that have not changed since that batch. The change log keeps 30 days.")
        }
    }
}

/** Versions with rollback through MiniAppSaver (snapshot-aware). */
@Composable
private fun MiniAppVersionsSection(appId: String, runtime: MiniAppsRuntime, onMessage: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var refresh by remember(appId) { mutableStateOf(0) }
    var confirmSnapshotFor by remember(appId) { mutableStateOf<VersionInfo?>(null) }

    val data by produceState<Pair<List<VersionInfo>, Int?>?>(null, appId, refresh) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val entry = runtime.store.entry(appId)
                (entry?.let { runtime.store.versions(appId) } ?: emptyList<VersionInfo>()) to entry?.version
            }.getOrNull()
        }
    }

    fun rollback(version: Int, useSnapshot: Boolean) {
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { runtime.rollback(appId, version, useSnapshot) }
            }
            r.fold(
                onSuccess = { result ->
                    when (result) {
                        RollbackResult.Done -> {
                            onMessage("Now on version $version.")
                            refresh++
                        }
                        is RollbackResult.NeedsSnapshot -> {
                            confirmSnapshotFor = VersionInfo(version, result.atMs, "")
                        }
                        RollbackResult.NoSnapshot -> onMessage(
                            "Version $version needs a data snapshot that is no longer available, so it cannot be restored.",
                        )
                    }
                },
                onFailure = { e -> onMessage("Rollback failed: ${e.message ?: e.javaClass.simpleName}") },
            )
        }
    }

    val d = data
    when {
        d == null -> Text("Loading…", style = ShiinaType.Body, color = LocalShiinaColors.current.ink3)
        d.first.isEmpty() -> Text(
            "No versions recorded.",
            style = ShiinaType.Body, color = LocalShiinaColors.current.ink3,
        )
        else -> {
            GroupCard {
                d.first.sortedByDescending { it.version }.forEachIndexed { i, v ->
                    val current = v.version == d.second
                    ListRow(
                        title = "Version ${v.version}" + if (current) " (current)" else "",
                        subtitle = formatTime(v.atMs) + v.note.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty(),
                        icon = ShiinaIcons.Clock,
                        first = i == 0,
                        chevron = false,
                        value = if (current) "Current" else null,
                    )
                    if (!current) {
                        Row(Modifier.fillMaxWidth().padding(start = 60.dp, end = 16.dp, bottom = 6.dp)) {
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = { rollback(v.version, useSnapshot = false) }) {
                                Text("Use this version")
                            }
                        }
                    }
                }
            }
            FooterNote("The store keeps the last 20 versions and 3 data snapshots. Rolling back to a version whose tables are not a subset of the current schema needs its snapshot.")
        }
    }

    confirmSnapshotFor?.let { v ->
        AlertDialog(
            onDismissRequest = { confirmSnapshotFor = null },
            title = { Text("Restore version ${v.version} with its snapshot?") },
            text = {
                Text(
                    "This version's data shape is not a subset of the current one. Restoring the snapshot from " +
                        "that time will replace the app's current data — rows written since then will be lost.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmSnapshotFor = null
                    rollback(v.version, useSnapshot = true)
                }) { Text("Restore snapshot") }
            },
            dismissButton = { TextButton(onClick = { confirmSnapshotFor = null }) { Text("Cancel") } },
        )
    }
}

/**
 * Data sources. Shows every feed the manifest declares with its
 * trigger (schedule / web condition / notification) and persists the
 * on/off + bound-apps config in the store entry's `FeedState`. Execution
 * (plans, notification listening, Runs) is host work not wired yet — the
 * section says so plainly instead of claiming feeds run.
 */
@Composable
private fun MiniAppFeedsSection(appId: String, runtime: MiniAppsRuntime, onMessage: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var refresh by remember(appId) { mutableStateOf(0) }

    val data by produceState<Pair<com.example.shiina.core.miniapp.MiniAppManifest, Map<String, FeedState>>?>(
        null, appId, refresh,
    ) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val entry = runtime.store.entry(appId) ?: return@runCatching null
                runtime.store.manifest(appId) to entry.feeds
            }.getOrNull()
        }
    }

    Text(
        "Saving a switch here stores its configuration on this device. Scheduling and running feeds " +
            "(plans, web checks, notification listening) is not wired in Shiina yet, so enabled sources will not fire until the host adds it.",
        style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
    )
    val d = data
    when {
        d == null -> Text("Loading…", style = ShiinaType.Body, color = LocalShiinaColors.current.ink3)
        d.first.feeds.isEmpty() -> Text(
            "This mini app declares no data sources.",
            style = ShiinaType.Body, color = LocalShiinaColors.current.ink3,
        )
        else -> {
            GroupLabel("Sources")
            GroupCard {
                d.first.feeds.forEachIndexed { i, feed ->
                    val state = d.second[feed.id] ?: FeedState()
                    ListRow(
                        title = feed.title.ifBlank { feed.id },
                        subtitle = feedTriggerText(feed) + " → ${feed.then}",
                        icon = ShiinaIcons.Data,
                        first = i == 0,
                        chevron = false,
                        value = if (state.enabled) "On" else "Off",
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(start = 60.dp, end = 16.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (state.apps.isEmpty()) "Saved, not executing" else "Apps: ${state.apps.joinToString()} · saved, not executing",
                            style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
                            modifier = Modifier.weight(1f),
                        )
                        ShiinaSwitch(
                            checked = state.enabled,
                            onCheckedChange = { checked ->
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        runCatching {
                                            runtime.store.update(appId) { e ->
                                                e.copy(feeds = e.feeds + (feed.id to state.copy(enabled = checked)))
                                            }
                                        }
                                    }
                                    onMessage("${feed.title.ifBlank { feed.id }} ${if (checked) "enabled (saved; execution not wired yet)" else "disabled" }.")
                                    refresh++
                                }
                            },
                        )
                    }
                }
            }
            FooterNote("Notification sources keep the apps bound in this app's settings; exports clear those bindings.")
        }
    }
}

private fun feedTriggerText(feed: com.example.shiina.core.miniapp.FeedDecl): String {
    feed.on.schedule?.let { s ->
        val parts = buildList {
            s.everyMinutes?.let { add("every $it min") }
            if (s.dailyAt.isNotEmpty()) add("daily at ${s.dailyAt.joinToString()}")
            if (s.weekdays.isNotEmpty()) add("weekdays ${s.weekdays.joinToString()}")
        }
        return "Schedule: " + parts.joinToString(", ")
    }
    feed.on.webCheck?.let { w -> return "Web check every ${w.everyMinutes} min: ${w.condition}" }
    feed.on.notification?.let { n ->
        return "Notification" + n.apps.takeIf { it.isNotEmpty() }?.let { " from ${it.joinToString()}" }.orEmpty() +
            ": /${n.match}/"
    }
    return "Source"
}
