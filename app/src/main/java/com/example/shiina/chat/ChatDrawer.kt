package com.example.shiina.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.shiina.core.chat.ChatTitles
import com.example.shiina.core.chat.ConversationRecord
import com.example.shiina.core.chat.ProjectRecord
import com.example.shiina.ui.components.ShiinaLogo
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.delay

/**
 * One drawer conversation row, derived from a stored conversation by the
 * caller: real title, real relative time, and only the markers the store
 * backs up (pin, archived, project). [running] is set only for the one
 * conversation ChatState says is working right now.
 */
data class SessionRow(
    val id: String,
    val title: String,
    val time: String,
    val section: String, // Running, Pinned, Recent, Archived
    val current: Boolean = false,
    val running: Boolean = false,
    val subtitle: String? = null,
    val chip: String? = null,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val projectId: String? = null,
)

data class DrawerNavItem(val key: String, val label: String, val icon: ImageVector)

val DRAWER_NAV_MAIN = listOf(
    DrawerNavItem("saved", "Saved tasks", ShiinaIcons.Star),
    DrawerNavItem("plans", "Scheduled tasks", ShiinaIcons.Clock),
    DrawerNavItem("files", "Files", ShiinaIcons.Doc),
)
val DRAWER_NAV_MORE = listOf(
    DrawerNavItem("browser", "Browser", ShiinaIcons.Globe),
    DrawerNavItem("mini", "Mini apps", ShiinaIcons.Cube),
    DrawerNavItem("calls", "AI calls", ShiinaIcons.Handset),
    DrawerNavItem("teach", "Teach Shiina", Icons.Filled.PushPin),
)

private val DRAWER_NAV_BY_KEY: Map<String, DrawerNavItem> =
    (DRAWER_NAV_MAIN + DRAWER_NAV_MORE).associateBy { it.key }

/** A deleted conversation kept for the undo bar (new id on restore — the store mints ids). */
private data class DeletedSnapshot(
    val records: List<ConversationRecord>,
    val projectOf: Map<String, String?>,
)

private data class UndoBarState(val message: String, val onUndo: () -> Unit)

@Composable
fun DrawerContent(
    sessions: List<SessionRow>,
    currentSessionId: String,
    setupIncomplete: Boolean,
    store: ConversationStore,
    projectsStore: ProjectStore,
    conversationWorking: Boolean = false,
    onClose: () -> Unit,
    onNewChat: () -> Unit,
    onOpenSession: (SessionRow) -> Unit,
    onNav: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenUpdate: () -> Unit,
    onResendLast: (SessionRow, String) -> Unit,
    onConversationDeleted: (String) -> Unit,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current

    // Re-read the stores on every change (both post to the main thread), so
    // project membership and search hits stay fresh without the caller
    // having to rebuild this composable.
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(store, projectsStore) {
        val listener: () -> Unit = { tick++ }
        store.observe(listener)
        projectsStore.observe(listener)
        onDispose {
            store.unobserve(listener)
            projectsStore.unobserve(listener)
        }
    }
    val projects = remember(tick) { projectsStore.list() }
    val hasProjects = projects.isNotEmpty()
    val groupedIds = remember(projects) { projects.flatMap { it.conversationIds }.toSet() }

    var moreExpanded by remember { mutableStateOf(DrawerNavPrefs.loadExpanded(context)) }
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var archivedView by remember { mutableStateOf(false) }

    // Selection mode (long-press): the picked rows drive the batch bar.
    var selecting by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    // Long-press menu anchor + dialogs.
    var menuForId by remember { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<SessionRow?>(null) }
    var deleteTarget by remember { mutableStateOf<SessionRow?>(null) }
    var deleteSelectedConfirm by remember { mutableStateOf(false) }

    // Project dialogs / menus.
    var createProjectOpen by remember { mutableStateOf(false) }
    var renameProject by remember { mutableStateOf<ProjectRecord?>(null) }
    var envProject by remember { mutableStateOf<ProjectRecord?>(null) }
    var deleteProject by remember { mutableStateOf<ProjectRecord?>(null) }
    var projectMenuForId by remember { mutableStateOf<String?>(null) }
    var expandedProjectIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    var undoBar by remember { mutableStateOf<UndoBarState?>(null) }
    LaunchedEffect(undoBar) {
        if (undoBar != null) {
            delay(8_000)
            undoBar = null
        }
    }

    fun showUndo(message: String, onUndo: () -> Unit) {
        undoBar = UndoBarState(message, onUndo)
    }

    fun restoreDeleted(snapshot: DeletedSnapshot) {
        for (record in snapshot.records) {
            // create() mints a fresh id (the store has no create-with-id),
            // so the restored chat is a copy under a new id: same title,
            // turns, pin/archive flags and project, new row.
            val copy = store.create(
                title = record.title.ifBlank { ChatTitles.NEW_TITLE },
                atMs = record.createdAtMs,
            )
            for (turn in record.turns) store.appendTurn(copy.id, turn)
            if (record.pinned) store.setPinned(copy.id, true)
            if (record.archived) store.setArchived(copy.id, true)
            snapshot.projectOf[record.id]?.let { projectsStore.assign(copy.id, it) }
        }
    }

    fun snapshotOf(ids: List<String>): DeletedSnapshot {
        val records = ids.mapNotNull { store.find(it) }
        return DeletedSnapshot(records, records.associate { it.id to projectsStore.projectOf(it.id) })
    }

    fun deleteConversations(ids: List<String>) {
        val snapshot = snapshotOf(ids)
        for (id in ids) {
            store.delete(id)
            projectsStore.unassign(id)
            onConversationDeleted(id)
        }
        selecting = false
        selectedIds = emptySet()
        showUndo(
            if (ids.size == 1) "Deleted 1 chat" else "Deleted ${ids.size} chats",
        ) { restoreDeleted(snapshot) }
    }

    fun archiveConversations(ids: List<String>, archive: Boolean) {
        for (id in ids) store.setArchived(id, archive)
        selecting = false
        selectedIds = emptySet()
        val verb = if (archive) "Archived" else "Unarchived"
        val undoVerb = if (archive) "Unarchived" else "Archived"
        showUndo(
            if (ids.size == 1) "$verb 1 chat" else "$verb ${ids.size} chats",
        ) { for (id in ids) store.setArchived(id, !archive) }
    }

    fun branchConversation(row: SessionRow) {
        val source = store.find(row.id) ?: return
        val copy = store.create(title = source.title.ifBlank { ChatTitles.NEW_TITLE })
        for (turn in source.turns) store.appendTurn(copy.id, turn)
        projectsStore.projectOf(row.id)?.let { projectsStore.assign(copy.id, it) }
        showUndo("Branched chat") {
            store.delete(copy.id)
            projectsStore.unassign(copy.id)
        }
    }

    fun handleAction(row: SessionRow, action: ConversationAction) {
        // A menu action finishes any in-flight selection session.
        selecting = false
        selectedIds = emptySet()
        when (action) {
            ConversationAction.Pin -> store.setPinned(row.id, true)
            ConversationAction.Unpin -> store.setPinned(row.id, false)
            ConversationAction.Rename -> renameTarget = row
            ConversationAction.Archive -> archiveConversations(listOf(row.id), archive = true)
            ConversationAction.Unarchive -> archiveConversations(listOf(row.id), archive = false)
            ConversationAction.Delete -> deleteTarget = row
            ConversationAction.Branch -> branchConversation(row)
            ConversationAction.ResendLast -> {
                val last = store.turns(row.id).lastOrNull { it.userText.isNotBlank() }?.userText
                if (last.isNullOrBlank()) {
                    showUndo("No message to resend in this chat") { }
                } else {
                    onResendLast(row, last)
                }
            }
            ConversationAction.AssignProject -> Unit // handled via ConversationMenu.onAssignProject
        }
    }

    fun onRowLongPress(row: SessionRow) {
        if (!selecting) {
            selecting = true
            selectedIds = setOf(row.id)
        } else {
            selectedIds = if (row.id in selectedIds) selectedIds - row.id else selectedIds + row.id
        }
        menuForId = row.id
    }

    fun onRowClick(row: SessionRow) {
        if (selecting) {
            selectedIds = if (row.id in selectedIds) selectedIds - row.id else selectedIds + row.id
        } else {
            onOpenSession(row)
        }
    }

    @Composable
    fun anchoredRow(row: SessionRow) {
        Box {
            ConversationEntry(
                row = row,
                currentId = currentSessionId,
                selecting = selecting,
                selected = row.id in selectedIds,
                onClick = { onRowClick(row) },
                onLongClick = { onRowLongPress(row) },
            )
            if (menuForId == row.id) {
                ConversationMenu(
                    row = row,
                    expanded = true,
                    projects = projects,
                    onDismiss = { menuForId = null },
                    onAction = { handleAction(row, it) },
                    onAssignProject = { projectId ->
                        selecting = false
                        selectedIds = emptySet()
                        projectsStore.assign(row.id, projectId)
                    },
                    onProjectMenu = { },
                )
            }
        }
    }

    val searchHits: List<SessionRow> = remember(query, tick) {
        if (query.isBlank()) {
            emptyList()
        } else {
            store.search(query).map { record ->
                val running = conversationWorking && record.id == currentSessionId
                SessionRow(
                    id = record.id,
                    title = record.title.ifBlank { ChatTitles.NEW_TITLE },
                    time = ChatTitles.relativeTime(record.updatedAtMs, System.currentTimeMillis()),
                    section = when {
                        record.archived -> "Archived"
                        running -> "Running"
                        record.pinned -> "Pinned"
                        else -> "Recent"
                    },
                    running = running,
                    subtitle = if (running) "Working" else null,
                    chip = if (record.archived) "Archived" else null,
                    pinned = record.pinned,
                    archived = record.archived,
                    projectId = projectsStore.projectOf(record.id),
                )
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(c.bg).statusBarsPadding().navigationBarsPadding(),
    ) {
        // Masthead: Update pill, settings gear (red dot while setup is
        // incomplete) and the new-chat button — every one wired.
        Row(
            modifier = Modifier.fillMaxWidth().height(68.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShiinaLogo(size = 28.dp, radius = 8.dp)
            Spacer(Modifier.width(10.dp))
            Text(
                "Shiina",
                style = ShiinaType.Title.copy(
                    fontSize = androidx.compose.ui.unit.TextUnit(20f, androidx.compose.ui.unit.TextUnitType.Sp),
                    fontWeight = FontWeight.Medium,
                ),
                color = c.ink,
            )
            Spacer(Modifier.weight(1f))
            UpdateButton { onOpenUpdate() }
            Spacer(Modifier.width(10.dp))
            SettingsButton(setupIncomplete = setupIncomplete) { onOpenSettings() }
            Spacer(Modifier.width(10.dp))
            NewChatButton { onNewChat() }
        }

        if (archivedView) {
            ArchivedBody(
                rows = sessions.filter { it.section == "Archived" },
                selecting = selecting,
                selectedIds = selectedIds,
                onBack = { archivedView = false },
                onRowClick = { onRowClick(it) },
                onRowLongPress = { onRowLongPress(it) },
                menuForId = menuForId,
                onMenuDismiss = { menuForId = null },
                onMenuAction = { row, action -> handleAction(row, action) },
                onAssignProject = { row, projectId ->
                    selecting = false
                    selectedIds = emptySet()
                    projectsStore.assign(row.id, projectId)
                },
                projects = projects,
            )
        } else {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                if (query.isBlank()) {
                    DrawerNavList(
                        expanded = moreExpanded,
                        onExpanded = {
                            moreExpanded = it
                            DrawerNavPrefs.saveExpanded(context, it)
                        },
                        hasProjects = hasProjects,
                        onNav = onNav,
                        onNewProject = { createProjectOpen = true },
                    )
                    ProjectsSection(
                        projects = projects,
                        sessions = sessions,
                        expandedProjectIds = expandedProjectIds,
                        onToggleProject = { id ->
                            expandedProjectIds = if (id in expandedProjectIds) expandedProjectIds - id else expandedProjectIds + id
                        },
                        onNewProject = { createProjectOpen = true },
                        projectMenuForId = projectMenuForId,
                        onProjectMenuOpen = { projectMenuForId = it },
                        onProjectMenuDismiss = { projectMenuForId = null },
                        onRenameProject = { renameProject = it },
                        onEnvProject = { envProject = it },
                        onDeleteProject = { deleteProject = it },
                        selecting = selecting,
                        selectedIds = selectedIds,
                        onRowClick = { onRowClick(it) },
                        onRowLongPress = { onRowLongPress(it) },
                        menuForId = menuForId,
                        onMenuDismiss = { menuForId = null },
                        onMenuAction = { row, action -> handleAction(row, action) },
                        onAssignProject = { row, projectId ->
                            selecting = false
                            selectedIds = emptySet()
                            projectsStore.assign(row.id, projectId)
                        },
                    )
                }

                when {
                    query.isNotBlank() -> ChatSearch(
                        query = query,
                        hits = searchHits,
                        selecting = selecting,
                        selectedIds = selectedIds,
                        onRowClick = { onRowClick(it) },
                        onRowLongPress = { onRowLongPress(it) },
                    )
                    sessions.isEmpty() -> {
                        Column(Modifier.padding(horizontal = 24.dp, vertical = 24.dp)) {
                            Text("No chats yet", style = ShiinaType.Body, color = c.ink)
                            Text("Start a new chat and it will show up here.", style = ShiinaType.Hint, color = c.ink3)
                        }
                    }
                    else -> {
                        listOf("Running", "Pinned", "Recent").forEach { section ->
                            val rows = sessions.filter { it.section == section && it.id !in groupedIds }
                            if (rows.isNotEmpty()) {
                                Text(section, style = ShiinaType.Label, color = c.ink3, modifier = Modifier.padding(start = 24.dp, top = 24.dp, bottom = 6.dp))
                                rows.forEach { anchoredRow(it) }
                            }
                        }
                        val archived = sessions.filter { it.section == "Archived" }
                        if (archived.isNotEmpty()) {
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable { archivedView = true }.padding(horizontal = 24.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Archived", style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
                                Text("${archived.size}", style = ShiinaType.Hint, color = c.ink3)
                                Icon(Icons.Filled.KeyboardArrowRight, contentDescription = null, tint = c.ink3, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
                Spacer(Modifier.height(96.dp))
            }
        }

        // Floating bottom stack: undo bar, then the batch select bar while
        // selecting, otherwise the search pill + settings gear.
        Box(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth()
                    .background(if (c.hasCustomBg) c.customScrim.copy(alpha = 0.75f) else c.bg.copy(alpha = 0.75f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                undoBar?.let { bar ->
                    UndoBar(
                        message = bar.message,
                        onUndo = { bar.onUndo(); undoBar = null },
                        onDismiss = { undoBar = null },
                    )
                }
                if (selecting) {
                    SelectBar(
                        count = selectedIds.size,
                        onArchive = {
                            val ids = selectedIds.toList()
                            // In the archive view the batch action unarchives.
                            archiveConversations(ids, archive = !archivedView)
                            if (archivedView) undoBar = UndoBarState(
                                if (ids.size == 1) "Unarchived 1 chat" else "Unarchived ${ids.size} chats",
                            ) { for (id in ids) store.setArchived(id, true) }
                        },
                        onDelete = { deleteSelectedConfirm = true },
                        onDone = {
                            selecting = false
                            selectedIds = emptySet()
                        },
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Surface(
                            color = if (searching) c.fill else c.glass,
                            shape = RoundedCornerShape(24.dp),
                            shadowElevation = 6.dp,
                            border = BorderStroke(0.5.dp, c.glassEdge),
                            modifier = Modifier.weight(1f).height(48.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 14.dp)) {
                                Icon(Icons.Filled.Search, contentDescription = null, tint = c.ink2, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                BasicTextField(
                                    value = query,
                                    onValueChange = { query = it; searching = it.isNotEmpty() || searching },
                                    modifier = Modifier.weight(1f),
                                    textStyle = ShiinaType.Body.copy(color = c.ink),
                                    singleLine = true,
                                    decorationBox = { inner ->
                                        Box {
                                            if (query.isEmpty()) Text("Search chats", style = ShiinaType.Body, color = c.ink3)
                                            inner()
                                        }
                                    },
                                )
                                if (query.isNotEmpty()) {
                                    Icon(
                                        Icons.Filled.Close, contentDescription = "Clear search", tint = c.ink3,
                                        modifier = Modifier.size(18.dp).clickable { query = ""; searching = false },
                                    )
                                }
                            }
                        }
                        if (searching) {
                            Text(
                                "Cancel", style = ShiinaType.Body, color = c.ink,
                                modifier = Modifier.clickable { query = ""; searching = false }.padding(8.dp),
                            )
                        } else {
                            SettingsButton(setupIncomplete = setupIncomplete) { onOpenSettings() }
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------- dialogs

    renameTarget?.let { row ->
        RenameConversationDialog(
            initial = row.title,
            onDismiss = { renameTarget = null },
            onSave = { name ->
                store.rename(row.id, name)
                renameTarget = null
            },
        )
    }

    deleteTarget?.let { row ->
        val runningNote = if (conversationWorking && row.id == currentSessionId) {
            "This chat is working right now. Deleting it stops its place here; work already written to the store stays written."
        } else {
            null
        }
        DeleteConversationDialog(
            title = row.title,
            runningNote = runningNote,
            onDismiss = { deleteTarget = null },
            onConfirm = {
                deleteTarget = null
                deleteConversations(listOf(row.id))
            },
        )
    }

    if (deleteSelectedConfirm) {
        DeleteSelectedDialog(
            count = selectedIds.size,
            onDismiss = { deleteSelectedConfirm = false },
            onConfirm = {
                deleteSelectedConfirm = false
                deleteConversations(selectedIds.toList())
            },
        )
    }

    if (createProjectOpen) {
        ProjectNameDialog(
            onDismiss = { createProjectOpen = false },
            onSave = { name ->
                val created = projectsStore.create(name)
                createProjectOpen = false
                if (created != null) expandedProjectIds = expandedProjectIds + created.id
            },
        )
    }

    renameProject?.let { project ->
        ProjectNameDialog(
            initial = project.name,
            title = "Rename project",
            confirmLabel = "Save",
            onDismiss = { renameProject = null },
            onSave = { name ->
                projectsStore.rename(project.id, name)
                renameProject = null
            },
        )
    }

    envProject?.let { project ->
        ProjectEnvDialog(
            project = project,
            onDismiss = { envProject = null },
            onSave = { env ->
                projectsStore.setEnv(project.id, env)
                envProject = null
            },
        )
    }

    deleteProject?.let { project ->
        val liveIds = sessions.map { it.id }.toSet()
        DeleteProjectDialog(
            project = project,
            conversationCount = project.conversationIds.count { it in liveIds },
            onDismiss = { deleteProject = null },
            onConfirm = {
                projectsStore.delete(project.id)
                expandedProjectIds = expandedProjectIds - project.id
                deleteProject = null
            },
        )
    }
}

// ------------------------------------------------------------ header bits

/** The black Update pill in the masthead; opens the Update feature page. */
@Composable
fun UpdateButton(onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Surface(
        color = c.ink, shape = CircleShape,
        modifier = Modifier.height(36.dp).clickable { onClick() },
    ) {
        Row(
            modifier = Modifier.padding(start = 11.dp, end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(ShiinaIcons.UpArrow, contentDescription = null, tint = c.surface, modifier = Modifier.size(16.dp))
            Text("Update", style = ShiinaType.Body.copy(fontWeight = FontWeight.Medium), color = c.surface, maxLines = 1)
        }
    }
}

/** The settings gear; red dot while setup is incomplete. */
@Composable
fun SettingsButton(setupIncomplete: Boolean, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Box {
        Surface(
            color = c.glass, shape = CircleShape, shadowElevation = 4.dp,
            border = BorderStroke(0.5.dp, c.glassEdge),
            modifier = Modifier.size(48.dp).clickable { onClick() },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(ShiinaIcons.Gear, contentDescription = "Settings", tint = c.ink, modifier = Modifier.size(20.dp))
            }
        }
        if (setupIncomplete) {
            Box(
                Modifier.size(12.dp).align(Alignment.TopEnd).padding(2.dp)
                    .clip(CircleShape).background(c.bad, CircleShape),
            )
        }
    }
}

/** The new-chat pencil button. */
@Composable
fun NewChatButton(onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Surface(
        color = c.glass, shape = CircleShape, shadowElevation = 6.dp,
        border = BorderStroke(0.5.dp, c.glassEdge),
        modifier = Modifier.size(48.dp).clickable { onClick() },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(ShiinaIcons.Pencil, contentDescription = "New chat", tint = c.ink, modifier = Modifier.size(20.dp))
        }
    }
}

// --------------------------------------------------------------- nav list

/**
 * The drawer's destination rows: MAIN always visible, MORE behind the
 * expandable 'More' divider. Rows reorder with the up/down buttons on
 * each row; the order and the expanded state persist in
 * [DrawerNavPrefs] (SharedPreferences) across restarts.
 */
@Composable
fun DrawerNavList(
    expanded: Boolean,
    onExpanded: (Boolean) -> Unit,
    hasProjects: Boolean,
    onNav: (String) -> Unit,
    onNewProject: () -> Unit,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    var order by remember { mutableStateOf(DrawerNavPrefs.loadOrder(context)) }
    val allKeys = orderedDrawerKeys(order)
    val mainKeys = allKeys.filter { key -> DRAWER_NAV_MAIN.any { it.key == key } }
    val moreKeys = allKeys.filter { key -> DRAWER_NAV_MORE.any { it.key == key } }

    fun move(sectionKeys: List<String>, key: String, delta: Int) {
        val at = sectionKeys.indexOf(key)
        val to = at + delta
        if (at < 0 || to !in sectionKeys.indices) return
        val reordered = sectionKeys.toMutableList().apply {
            val item = removeAt(at)
            add(to, item)
        }
        val main = if (sectionKeys === mainKeys) reordered else mainKeys
        val more = if (sectionKeys === moreKeys) reordered else moreKeys
        val combined = main + more
        order = combined
        DrawerNavPrefs.saveOrder(context, combined)
    }

    @Composable
    fun navRowWithReorder(item: DrawerNavItem, sectionKeys: List<String>) {
        val at = sectionKeys.indexOf(item.key)
        Row(
            modifier = Modifier.fillMaxWidth().height(46.dp).clickable { onNav(item.key) }.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(item.icon, contentDescription = null, tint = c.ink2, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Text(item.label, style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
            ReorderButtons(
                canUp = at > 0,
                canDown = at >= 0 && at < sectionKeys.lastIndex,
                onUp = { move(sectionKeys, item.key, -1) },
                onDown = { move(sectionKeys, item.key, +1) },
            )
        }
    }

    Column(Modifier.padding(top = 4.dp)) {
        mainKeys.forEach { key -> DRAWER_NAV_BY_KEY[key]?.let { navRowWithReorder(it, mainKeys) } }
        Row(
            modifier = Modifier.fillMaxWidth().clickable { onExpanded(!expanded) }.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(ShiinaIcons.Grid, contentDescription = null, tint = c.ink2, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Text("More", style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
            Icon(
                if (expanded) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowRight,
                contentDescription = if (expanded) "Hide more" else "Show more",
                tint = c.ink3, modifier = Modifier.size(18.dp),
            )
        }
        if (expanded) {
            Text(
                "Use the arrows to reorder. Saved on this device.",
                style = ShiinaType.Hint, color = c.ink3,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
            )
            moreKeys.forEach { key -> DRAWER_NAV_BY_KEY[key]?.let { navRowWithReorder(it, moreKeys) } }
            if (!hasProjects) {
                NavRow(DrawerNavItem("project", "New project", ShiinaIcons.FolderPlus)) { onNewProject() }
            }
        }
    }
}

@Composable
private fun NavRow(item: DrawerNavItem, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Row(
        modifier = Modifier.fillMaxWidth().height(46.dp).clickable { onClick() }.padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(item.icon, contentDescription = null, tint = c.ink2, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Text(item.label, style = ShiinaType.Body, color = c.ink)
    }
}

// --------------------------------------------------------------- projects

/**
 * The Projects section: an expandable group per project listing its
 * chats, a '+' to create one, and a ⋮ menu (rename / env vars / delete)
 * on every header. Grouped chats live here instead of the flat lists.
 */
@Composable
private fun ProjectsSection(
    projects: List<ProjectRecord>,
    sessions: List<SessionRow>,
    expandedProjectIds: Set<String>,
    onToggleProject: (String) -> Unit,
    onNewProject: () -> Unit,
    projectMenuForId: String?,
    onProjectMenuOpen: (String) -> Unit,
    onProjectMenuDismiss: () -> Unit,
    onRenameProject: (ProjectRecord) -> Unit,
    onEnvProject: (ProjectRecord) -> Unit,
    onDeleteProject: (ProjectRecord) -> Unit,
    selecting: Boolean,
    selectedIds: Set<String>,
    onRowClick: (SessionRow) -> Unit,
    onRowLongPress: (SessionRow) -> Unit,
    menuForId: String?,
    onMenuDismiss: () -> Unit,
    onMenuAction: (SessionRow, ConversationAction) -> Unit,
    onAssignProject: (SessionRow, String?) -> Unit,
) {
    val c = LocalShiinaColors.current
    val byId = sessions.associateBy { it.id }
    Column {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp, top = 20.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Projects", style = ShiinaType.Label, color = c.ink3, modifier = Modifier.weight(1f))
            Box(
                Modifier.size(36.dp).clip(CircleShape).clickable { onNewProject() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(ShiinaIcons.FolderPlus, contentDescription = "New project", tint = c.ink3, modifier = Modifier.size(20.dp))
            }
        }
        if (projects.isEmpty()) {
            Text(
                "No projects yet. Group related chats under one.",
                style = ShiinaType.Hint, color = c.ink3,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
            )
        }
        projects.forEach { project ->
            val members = project.conversationIds.mapNotNull { byId[it] }
            val expanded = project.id in expandedProjectIds
            Row(
                modifier = Modifier.fillMaxWidth().clickable { onToggleProject(project.id) }.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Folder, contentDescription = null, tint = c.ink2, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(project.name, style = ShiinaType.Body, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (project.env.isNotEmpty()) {
                        Text(
                            project.env.entries.joinToString(" · ") { "${it.key}=${it.value}" },
                            style = ShiinaType.Hint, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text("${members.size}", style = ShiinaType.Hint, color = c.ink3)
                Box {
                    ProjectMenuButton(onClick = { onProjectMenuOpen(project.id) })
                    if (projectMenuForId == project.id) {
                        ProjectMenu(
                            project = project,
                            expanded = true,
                            onDismiss = onProjectMenuDismiss,
                            onRename = { onRenameProject(project) },
                            onEnv = { onEnvProject(project) },
                            onDelete = { onDeleteProject(project) },
                        )
                    }
                }
                Icon(
                    if (expanded) Icons.Filled.KeyboardArrowDown else Icons.Filled.KeyboardArrowRight,
                    contentDescription = null, tint = c.ink3, modifier = Modifier.size(18.dp),
                )
            }
            if (expanded) {
                if (members.isEmpty()) {
                    Text(
                        "No chats in this project yet.",
                        style = ShiinaType.Hint, color = c.ink3,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
                    )
                } else {
                    members.forEach { row ->
                        Box {
                            ConversationEntry(
                                row = row.copy(projectId = project.id),
                                currentId = "",
                                selecting = selecting,
                                selected = row.id in selectedIds,
                                onClick = { onRowClick(row) },
                                onLongClick = { onRowLongPress(row) },
                            )
                            if (menuForId == row.id) {
                                ConversationMenu(
                                    row = row.copy(projectId = project.id),
                                    expanded = true,
                                    projects = projects,
                                    onDismiss = onMenuDismiss,
                                    onAction = { onMenuAction(row, it) },
                                    onAssignProject = { onAssignProject(row, it) },
                                    onProjectMenu = { },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ----------------------------------------------------------------- search

/**
 * Search results: the conversations whose title or message text matches
 * (from `ConversationStore.search`), with the real hit count. Tapping a
 * hit opens that conversation.
 */
@Composable
fun ChatSearch(
    query: String,
    hits: List<SessionRow>,
    selecting: Boolean = false,
    selectedIds: Set<String> = emptySet(),
    onRowClick: (SessionRow) -> Unit,
    onRowLongPress: (SessionRow) -> Unit,
) {
    val c = LocalShiinaColors.current
    Text(
        if (hits.size == 1) "1 chat matches \u201C$query\u201D" else "${hits.size} chats match \u201C$query\u201D",
        style = ShiinaType.Label, color = c.ink3,
        modifier = Modifier.padding(start = 24.dp, top = 16.dp, bottom = 6.dp),
    )
    if (hits.isEmpty()) {
        Column(Modifier.padding(horizontal = 24.dp, vertical = 16.dp)) {
            Text("No chats match \u201C$query\u201D", style = ShiinaType.Body, color = c.ink)
            Text("Searches titles and chat text", style = ShiinaType.Hint, color = c.ink3)
        }
    }
    hits.forEach { row ->
        ConversationEntry(
            row = row,
            currentId = "",
            selecting = selecting,
            selected = row.id in selectedIds,
            onClick = { onRowClick(row) },
            onLongClick = { onRowLongPress(row) },
        )
    }
}

// ------------------------------------------------------------------ rows

/**
 * One conversation row: selection check while selecting, otherwise the
 * chat icon (accent dot while that chat is running), title with a pin
 * marker when pinned, an optional real subtitle/chip, and the real
 * relative time. Long-press is handled by the caller (menu + selection).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ConversationEntry(
    row: SessionRow,
    currentId: String,
    selecting: Boolean = false,
    selected: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val c = LocalShiinaColors.current
    val isCurrent = row.id == currentId
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (isCurrent) c.fill else androidx.compose.ui.graphics.Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selecting) {
            Box(
                Modifier.size(22.dp).clip(CircleShape)
                    .background(if (selected) c.accent else androidx.compose.ui.graphics.Color.Transparent, CircleShape)
                    .border(1.5.dp, if (selected) c.accent else c.ink3, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Icon(ShiinaIcons.Check, contentDescription = "Selected", tint = c.surface, modifier = Modifier.size(14.dp))
                }
            }
            Spacer(Modifier.width(10.dp))
        } else if (row.running) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(c.accent))
            Spacer(Modifier.width(10.dp))
        } else {
            Icon(ShiinaIcons.Chats, contentDescription = null, tint = c.ink3, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (row.pinned) {
                    Icon(Icons.Filled.PushPin, contentDescription = "Pinned", tint = c.ink3, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    row.title,
                    style = ShiinaType.Body.copy(
                        fontSize = androidx.compose.ui.unit.TextUnit(15f, androidx.compose.ui.unit.TextUnitType.Sp),
                        fontWeight = if (isCurrent) FontWeight.Medium else FontWeight.Normal,
                    ),
                    color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            if (row.subtitle != null) Text(row.subtitle, style = ShiinaType.Hint, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (row.chip != null) {
            Box(
                Modifier.clip(RoundedCornerShape(6.dp)).background(c.fill).padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(row.chip, style = ShiinaType.Micro, color = c.ink2, maxLines = 1)
            }
            Spacer(Modifier.width(8.dp))
        }
        Text(row.time, style = ShiinaType.Hint, color = c.ink3, modifier = Modifier.padding(top = 2.dp))
    }
}

// ---------------------------------------------------------------- archive

/** The Archived view's header: back, title, real count. */
@Composable
fun ArchiveHeader(count: Int, onBack: () -> Unit) {
    val c = LocalShiinaColors.current
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 12.dp)) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).clickable { onBack() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = c.ink, modifier = Modifier.size(20.dp))
        }
        Text("Archived", style = ShiinaType.Title, color = c.ink, modifier = Modifier.weight(1f))
        Text(
            if (count == 1) "1 archived" else "$count archived",
            style = ShiinaType.Hint, color = c.ink3,
            modifier = Modifier.clickable { onBack() }.padding(8.dp),
        )
    }
}

/** One row in the Archived view (tap opens, long-press menu unarchives). */
@Composable
fun ArchiveEntry(
    row: SessionRow,
    selecting: Boolean = false,
    selected: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    ConversationEntry(
        row = row,
        currentId = "",
        selecting = selecting,
        selected = selected,
        onClick = onClick,
        onLongClick = onLongClick,
    )
}

/** Shown when there is nothing archived. */
@Composable
fun ArchiveEmpty() {
    val c = LocalShiinaColors.current
    Column(Modifier.padding(horizontal = 24.dp, vertical = 24.dp)) {
        Text("No archived chats", style = ShiinaType.Body, color = c.ink)
        Text("Chats you archive will show up here.", style = ShiinaType.Hint, color = c.ink3)
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.ArchivedBody(
    rows: List<SessionRow>,
    selecting: Boolean,
    selectedIds: Set<String>,
    onBack: () -> Unit,
    onRowClick: (SessionRow) -> Unit,
    onRowLongPress: (SessionRow) -> Unit,
    menuForId: String?,
    onMenuDismiss: () -> Unit,
    onMenuAction: (SessionRow, ConversationAction) -> Unit,
    onAssignProject: (SessionRow, String?) -> Unit,
    projects: List<ProjectRecord>,
) {
    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
        ArchiveHeader(count = rows.size, onBack = onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            if (rows.isEmpty()) {
                ArchiveEmpty()
            } else {
                rows.forEach { row ->
                    Box {
                        ArchiveEntry(
                            row = row,
                            selecting = selecting,
                            selected = row.id in selectedIds,
                            onClick = { onRowClick(row) },
                            onLongClick = { onRowLongPress(row) },
                        )
                        if (menuForId == row.id) {
                            ConversationMenu(
                                row = row,
                                expanded = true,
                                projects = projects,
                                onDismiss = onMenuDismiss,
                                onAction = { onMenuAction(row, it) },
                                onAssignProject = { onAssignProject(row, it) },
                                onProjectMenu = { },
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(96.dp))
        }
    }
}
