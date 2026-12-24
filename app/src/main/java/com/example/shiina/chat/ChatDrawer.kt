package com.example.shiina.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.example.shiina.core.chat.ChatTitles
import com.example.shiina.core.chat.ConversationRecord
import com.example.shiina.core.chat.ProjectRecord
import com.example.shiina.update.UpdateReadyStore
import com.example.shiina.ui.components.MenuGestureActions
import com.example.shiina.ui.components.ShiinaLogo
import com.example.shiina.ui.components.menuTapGestures
import com.example.shiina.ui.components.rememberMenuGestureActions
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * P75 ChatWithDrawer host: the chat content slides/scales over the drawer,
 * with a horizontal-drag edge gesture and a scrim tap to close. Extracted
 * verbatim from ShiinaApp's private host so the chat package owns it.
 */
@Composable
fun ChatWithDrawerHost(
    drawerOpen: Boolean,
    onDrawerOpenChange: (Boolean) -> Unit,
    content: @Composable () -> Unit,
    drawer: @Composable () -> Unit,
) {
    // Single source of truth for the drawer fraction. Animatable is stable
    // across recompositions, so pointerInput(Unit) reads its live value
    // during a drag instead of a stale composition-time capture.
    val progress = remember { Animatable(if (drawerOpen) 1f else 0f) }
    var dragging by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val latestOnDrawerOpenChange by rememberUpdatedState(onDrawerOpenChange)
    val latestDrawerOpen by rememberUpdatedState(drawerOpen)
    var drawerWidthPx by remember { mutableIntStateOf(0) }
    val latestDrawerWidthPx by rememberUpdatedState(drawerWidthPx)

    LaunchedEffect(drawerOpen) {
        if (!dragging) {
            progress.animateTo(if (drawerOpen) 1f else 0f, tween(256))
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val maxW = maxWidth
        val density = LocalDensity.current
        val drawerWidthDp = minOf(360.dp, maxW * 0.85f, maxW - 48.dp)
        val latestDrawerWidthDp by rememberUpdatedState(drawerWidthDp)
        val effective = progress.value

        if (effective > 0.01f) {
            Box(
                Modifier.width(drawerWidthDp).fillMaxSize()
                    .onSizeChanged { drawerWidthPx = it.width },
            ) { drawer() }
        }
        Box(
            modifier = Modifier.fillMaxSize()
                .offset { IntOffset((with(density) { drawerWidthDp.toPx() } * effective).roundToInt(), 0) }
                .graphicsLayer {
                    scaleY = 1f - 0.04f * effective
                    shadowElevation = 16.dp.toPx() * effective
                }
                .clip(RoundedCornerShape((32 * effective).dp))
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            dragging = true
                            // Cancel any running open/close animation so the
                            // grab takes over from the current position.
                            scope.launch { progress.snapTo(progress.value) }
                        },
                        onDragEnd = {
                            dragging = false
                            val target = progress.value > 0.4f
                            scope.launch {
                                progress.animateTo(if (target) 1f else 0f, tween(256))
                            }
                            latestOnDrawerOpenChange(target)
                        },
                        onDragCancel = {
                            dragging = false
                            val targetOpen = latestDrawerOpen
                            scope.launch {
                                progress.animateTo(if (targetOpen) 1f else 0f, tween(256))
                            }
                        },
                    ) { change, amount ->
                        change.consume()
                        // Measured drawer width wins; before the drawer is
                        // first composed (fully closed) fall back to the live
                        // width rule so an opening drag still tracks.
                        val w = latestDrawerWidthPx.toFloat().takeIf { it > 0f }
                            ?: latestDrawerWidthDp.toPx()
                        if (w > 0f) {
                            scope.launch {
                                progress.snapTo((progress.value + amount / w).coerceIn(0f, 1f))
                            }
                        }
                    }
                },
        ) {
            content()
            if (effective > 0.02f) {
                val c = LocalShiinaColors.current
                Box(
                    Modifier.fillMaxSize()
                        .background(
                            if (c.hasCustomBg) c.customScrim.copy(alpha = 0.45f * effective)
                            else c.bg.copy(alpha = 0.45f * effective),
                        )
                        .clickable { onDrawerOpenChange(false) },
                )
            }
        }
    }
}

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
    /** P5: active memories in this session's scope (drawer strip). */
    val memoryCount: Int = 0,
)

data class DrawerNavItem(val key: String, val label: String, val icon: ImageVector)

// M24 (upstream 0.1.65 DrawerNav): what the drawer leads with is reaching Shiina from outside the phone
// (another AI, a messaging channel) plus the most used tools; files and the rest sit under 'More'.
val DRAWER_NAV_MAIN = listOf(
    // Reaching Shiina from outside the phone: another AI uses it, a messaging channel sends it tasks.
    // The globe stays the browser, so this row uses a link icon.
    DrawerNavItem("connect", "Use from other AIs", ShiinaIcons.Link),
    DrawerNavItem("channels", "Messaging channels", ShiinaIcons.Chats),
    DrawerNavItem("browser", "Browser", ShiinaIcons.Globe),
    DrawerNavItem("saved", "Saved tasks", ShiinaIcons.Star),
    DrawerNavItem("workers", "Workers", ShiinaIcons.Person),
    DrawerNavItem("plans", "Scheduled tasks", ShiinaIcons.Clock),
)
val DRAWER_NAV_MORE = listOf(
    DrawerNavItem("files", "Files", ShiinaIcons.Doc),
    DrawerNavItem("mini", "Mini apps", ShiinaIcons.Cube),
    DrawerNavItem("calls", "AI calls", ShiinaIcons.Handset),
    DrawerNavItem("teach", "Teach Shiina", ShiinaIcons.Hand),
    // Connect hub (#84/#103/#104/#105): "CLI companion" left the drawer; the
    // "connect" item (Use from other AIs) is now the one hub page. Saved
    // orders containing "companion" drop it safely (unknown keys drop out).
)

private val DRAWER_NAV_BY_KEY: Map<String, DrawerNavItem> =
    (DRAWER_NAV_MAIN + DRAWER_NAV_MORE).associateBy { it.key }

/** A deleted conversation kept for the undo bar (new id on restore — the store mints ids). */
private data class DeletedSnapshot(
    val records: List<ConversationRecord>,
    val projectOf: Map<String, String?>,
)

private data class UndoBarState(val message: String, val onUndo: () -> Unit)

/**
 * IMP-082: the rows the bulk bar's "Select all" can tick.
 * Pure (id-to-section pairs + hit ids in, id set out) so
 * DrawerSelectAllTest can pin the surface rules without a device:
 * archived view ticks archived rows, a blank-query flat surface ticks
 * every non-archived session, and a non-blank query ticks search hits.
 */
fun visibleSelectAllIds(
    archivedView: Boolean,
    query: String,
    sessionSections: List<Pair<String, String>>,
    searchHitIds: List<String>,
): Set<String> = when {
    archivedView -> sessionSections.filter { it.second == "Archived" }.map { it.first }.toSet()
    query.isNotBlank() -> searchHitIds.toSet()
    else -> sessionSections.filter { it.second != "Archived" }.map { it.first }.toSet()
}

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
    onOpenTerminal: (String) -> Unit = {},
    /** P5: open this conversation's memory folder (strip tap + long-press Memory). */
    onOpenSessionMemory: (String) -> Unit = {},
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current

    // P77 red-dot state, both real: setup incomplete (host-supplied
    // `setupIncomplete`, from the live settings) OR a downloaded update
    // waiting to install in UpdateReadyStore. IMP-004: keyed by the
    // store tick below so recompositions don't re-read prefs + stat the
    // file on every pass; store changes still refresh it via tick.
    var tick by remember { mutableIntStateOf(0) }
    val pendingUpdate = remember(context, tick) { UpdateReadyStore.ready(context) != null }

    // Re-read the stores on every change (both post to the main thread), so
    // project membership and search hits stay fresh without the caller
    // having to rebuild this composable.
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
    // IMP-004: one membership map for the whole drawer build. The old
    // search-row path called projectsStore.projectOf(id) per hit, each
    // re-scanning every project under the store lock (N+1).
    val projectIdByConversation = remember(projects) {
        buildMap<String, String> {
            projects.forEach { project -> project.conversationIds.forEach { put(it, project.id) } }
        }
    }
    val groupedIds = remember(projects) { projects.flatMap { it.conversationIds }.toSet() }

    var moreExpanded by remember { mutableStateOf(DrawerNavPrefs.loadExpanded(context)) }
    var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var archivedView by remember { mutableStateOf(false) }

    // IMP-010: one shared menu anchor for every drawer surface (main list,
    // projects, search, archived). Long-press opens it; item taps dismiss
    // before acting via ConversationMenu's onDismiss (DrawerActions).
    val menuActions = rememberMenuGestureActions()
    // IMP-073/082: system Back exits drawer search (hiding the IME) and
    // system Back closes multi-select — checked before the host's pop.
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboardController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    var selectMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    androidx.activity.compose.BackHandler(enabled = selectMode) {
        selectMode = false
        selectedIds = emptySet()
    }
    androidx.activity.compose.BackHandler(enabled = searching) {
        query = ""
        searching = false
        focusManager.clearFocus()
        keyboardController?.hide()
    }
    // Back-compat projections for the secondary surfaces (search/archived/
    // projects) that still receive the anchor as a plain String? param.
    val menuForId = menuActions.openId
    var renameTarget by remember { mutableStateOf<SessionRow?>(null) }
    var deleteTarget by remember { mutableStateOf<SessionRow?>(null) }

    // Project dialogs / menus.
    var createProjectOpen by remember { mutableStateOf(false) }
    var renameProject by remember { mutableStateOf<ProjectRecord?>(null) }
    var envProject by remember { mutableStateOf<ProjectRecord?>(null) }
    var deleteProject by remember { mutableStateOf<ProjectRecord?>(null) }
    val projectMenuActions = rememberMenuGestureActions()
    val projectMenuForId = projectMenuActions.openId
    var expandedProjectIds by remember { mutableStateOf(DrawerNavPrefs.loadExpandedProjects(context)) }

    var undoBar by remember { mutableStateOf<UndoBarState?>(null) }
    LaunchedEffect(undoBar) {
        if (undoBar != null) {
            delay(UNDO_BAR_MS)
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
            // IMP-165: drop the persisted alternative-branch index too — its
            // turn indices mean nothing once the conversation is gone (and
            // an undo restore re-creates the turns under the same id, so the
            // stale map must not leak into the restored chat).
            TurnAltStore.forget(context, id)
            // IMP-164: drop the conversation's message pins for the same
            // reason — an undo restore must not resurrect pins for turns
            // that no longer exist.
            ChatPins.forget(context, id)
            onConversationDeleted(id)
        }
        showUndo(
            if (ids.size == 1) "Deleted 1 chat" else "Deleted ${ids.size} chats",
        ) { restoreDeleted(snapshot) }
    }

    fun archiveConversations(ids: List<String>, archive: Boolean) {
        for (id in ids) store.setArchived(id, archive)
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
        when (action) {
            ConversationAction.Pin -> store.setPinned(row.id, true)
            ConversationAction.Unpin -> store.setPinned(row.id, false)
            ConversationAction.Rename -> renameTarget = row
            ConversationAction.Archive -> archiveConversations(listOf(row.id), archive = true)
            ConversationAction.Unarchive -> archiveConversations(listOf(row.id), archive = false)
            ConversationAction.Delete -> deleteTarget = row
            // IMP-082: enter multi-select with this row pre-checked.
            ConversationAction.Select -> {
                selectMode = true
                selectedIds = setOf(row.id)
            }
            ConversationAction.Branch -> branchConversation(row)
            ConversationAction.Terminal -> onOpenTerminal(row.id)
            ConversationAction.ResendLast -> {
                val last = store.turns(row.id).lastOrNull { it.userText.isNotBlank() }?.userText
                if (last.isNullOrBlank()) {
                    showUndo("No message to resend in this chat") { }
                } else {
                    onResendLast(row, last)
                }
            }
            ConversationAction.MemoryOpen, ConversationAction.MemoryNew -> onOpenSessionMemory(row.id)
        }
    }

    fun onRowLongPress(row: SessionRow) {
        // Long-press opens only the conversation menu. The bottom batch bar
        // (Archive/Delete/Done) that used to spawn alongside it is removed,
        // and long-press no longer enters selection mode.
        menuActions.open(row.id)
    }

    fun onRowClick(row: SessionRow) {
        // IMP-082: in multi-select, a tap toggles the row instead of opening it.
        if (selectMode) {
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
                menuActions = menuActions,
                onClick = { onRowClick(row) },
                onLongClick = { menuActions.open(row.id) },
                onMemoryClick = { onOpenSessionMemory(row.id) },
                selectionChecked = if (selectMode) row.id in selectedIds else null,
            )
            if (menuActions.isOpen(row.id)) {
                ConversationMenu(
                    row = row,
                    expanded = true,
                    projects = projects,
                    onDismiss = { menuActions.dismiss() },
                    onAction = { handleAction(row, it) },
                    onAssignProject = { projectId ->
                        projectsStore.assign(row.id, projectId)
                    },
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
                    projectId = projectIdByConversation[record.id],
                )
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(c.bg).statusBarsPadding().navigationBarsPadding(),
    ) {
        // Masthead: Update pill, settings gear (red dot while setup is
        // incomplete or an update is downloaded and ready) and the
        // new-chat button — every one wired.
        Row(
            modifier = Modifier.fillMaxWidth().height(68.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShiinaLogo(size = 36.dp, radius = 10.dp)
            Spacer(Modifier.width(10.dp))
            Text(
                "Shiina",
                style = ShiinaType.Title.copy(
                    fontSize = androidx.compose.ui.unit.TextUnit(20f, androidx.compose.ui.unit.TextUnitType.Sp),
                    fontWeight = FontWeight.SemiBold,
                ),
                color = c.ink,
            )
            Spacer(Modifier.weight(1f))
            UpdateButton { onOpenUpdate() }
            Spacer(Modifier.width(10.dp))
            NewChatButton { onNewChat() }
        }

        if (archivedView) {
            ArchivedBody(
                rows = sessions.filter { it.section == "Archived" },
                onBack = { archivedView = false },
                onRowClick = { onRowClick(it) },
                onRowLongPress = { onRowLongPress(it) },
                menuActions = menuActions,
                onMenuAction = { row, action -> handleAction(row, action) },
                onAssignProject = { row, projectId ->
                    projectsStore.assign(row.id, projectId)
                },
                onOpenSessionMemory = onOpenSessionMemory,
                projects = projects,
                currentSessionId = currentSessionId,
                selectMode = selectMode,
                selectedIds = selectedIds,
            )
        } else {
            // IMP-016: the long conversation sections are LazyColumn items
            // (keyed by row id, shared scroll state), so a 100-chat drawer
            // composes only the rows on screen instead of every row on
            // every tick++. The fixed header blocks (nav list, projects,
            // search header, empty state) stay regular items in the same
            // list — same order, same spacing; the trailing 96dp spacer
            // is the bottom padding so the last row clears the floating
            // bottom stack exactly as before.
            val listState = rememberLazyListState()
            LazyColumn(state = listState, modifier = Modifier.weight(1f)) {
                if (query.isBlank()) {
                    item(key = "nav") {
                        DrawerNavList(
                            expanded = moreExpanded,
                            onExpanded = {
                                moreExpanded = it
                                DrawerNavPrefs.saveExpanded(context, it)
                            },
                            onNav = onNav,
                            onNewProject = { createProjectOpen = true },
                        )
                    }
                    item(key = "projects") {
                        ProjectsSection(
                            projects = projects,
                            sessions = sessions,
                            expandedProjectIds = expandedProjectIds,
                            onToggleProject = { id ->
                                expandedProjectIds = if (id in expandedProjectIds) expandedProjectIds - id else expandedProjectIds + id
                                DrawerNavPrefs.saveExpandedProjects(context, expandedProjectIds)
                            },
                            currentSessionId = currentSessionId,
                            onNewProject = { createProjectOpen = true },
                            projectMenuActions = projectMenuActions,
                            onRenameProject = { renameProject = it },
                            onEnvProject = { envProject = it },
                            onDeleteProject = { deleteProject = it },
                            onRowClick = { onRowClick(it) },
                            onRowLongPress = { onRowLongPress(it) },
                            menuActions = menuActions,
                            onMenuAction = { row, action -> handleAction(row, action) },
                            onAssignProject = { row, projectId ->
                                projectsStore.assign(row.id, projectId)
                            },
                            onOpenSessionMemory = onOpenSessionMemory,
                            selectMode = selectMode,
                            selectedIds = selectedIds,
                        )
                    }
                }

                when {
                    query.isNotBlank() -> {
                        item(key = "search") {
                            ChatSearch(
                                query = query,
                                hits = searchHits,
                                onRowClick = { onRowClick(it) },
                                onRowLongPress = { onRowLongPress(it) },
                                menuActions = menuActions,
                                menuForId = menuForId,
                                projects = projects,
                                currentSessionId = currentSessionId,
                                onMenuDismiss = { menuActions.dismiss() },
                                onMenuAction = { row, action -> handleAction(row, action) },
                                onAssignProject = { row, projectId ->
                                    projectsStore.assign(row.id, projectId)
                                },
                                onOpenSessionMemory = onOpenSessionMemory,
                                selectMode = selectMode,
                                selectedIds = selectedIds,
                            )
                        }
                    }
                    sessions.isEmpty() -> {
                        item(key = "empty") {
                            Column(Modifier.padding(horizontal = 24.dp, vertical = 24.dp)) {
                                Text("No chats yet", style = ShiinaType.Body, color = c.ink)
                                Text("Start a new chat and it will show up here.", style = ShiinaType.Hint, color = c.ink3)
                            }
                        }
                    }
                    else -> {
                        listOf("Running", "Pinned", "Recent").forEach { section ->
                            val rows = sessions.filter { it.section == section && it.id !in groupedIds }
                            if (rows.isNotEmpty()) {
                                item(key = "section:$section", contentType = { "section-header" }) {
                                    Text(section, style = ShiinaType.Label, color = c.ink3, modifier = Modifier.padding(start = 24.dp, top = 24.dp, bottom = 6.dp))
                                }
                                items(
                                    items = rows,
                                    key = { "chat:${it.id}" },
                                    contentType = { "conversation-row" },
                                ) { row ->
                                    anchoredRow(row)
                                }
                            }
                        }
                        val archived = sessions.filter { it.section == "Archived" }
                        if (archived.isNotEmpty()) {
                            item(key = "archived-link", contentType = { "archived-link" }) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().clickable { archivedView = true }.padding(horizontal = 24.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("Archived", style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
                                    Text("${archived.size}", style = ShiinaType.Hint, color = c.ink3)
                                    Icon(ShiinaIcons.ChevronRight, contentDescription = null, tint = c.ink3, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
                item(key = "tail-spacer") { Spacer(Modifier.height(96.dp)) }
            }
        }

        // IMP-082: "Select all" ticks the rows on whichever surface shows.
        val visibleDrawerIds: Set<String> = visibleSelectAllIds(
            archivedView = archivedView,
            query = query,
            sessionSections = sessions.map { it.id to it.section },
            searchHitIds = searchHits.map { it.id },
        )

        // Floating bottom stack: undo bar (when shown), then the search pill + settings gear.
        Box(Modifier.fillMaxWidth()) {
            // No bar background: the search pill and the settings gear float
            // straight on the drawer, so a custom background image shows
            // through instead of a solid strip along the bottom.
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                undoBar?.let { bar ->
                    UndoBar(
                        message = bar.message,
                        onUndo = { bar.onUndo(); undoBar = null },
                        onDismiss = { undoBar = null },
                    )
                }
                // IMP-082: multi-select bulk bar (reached via "Select chats").
                if (selectMode) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surface)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            if (selectedIds.isEmpty()) "Select chats" else "${selectedIds.size} selected",
                            style = ShiinaType.Body.copy(fontWeight = FontWeight.Medium), color = c.ink,
                            modifier = Modifier.weight(1f),
                        )
                        // IMP-082: bulk-select the visible surface's rows in one
                        // tap (still respects the ticked set — nothing is
                        // widened silently beyond what the drawer shows).
                        TextButton(
                            enabled = visibleDrawerIds.isNotEmpty(),
                            onClick = { selectedIds = visibleDrawerIds },
                        ) { Text("Select all", color = c.ink) }
                        TextButton(
                            enabled = selectedIds.isNotEmpty(),
                            onClick = {
                                archiveConversations(selectedIds.toList(), archive = true)
                                selectMode = false; selectedIds = emptySet()
                            },
                        ) { Text("Archive", color = c.ink) }
                        TextButton(
                            enabled = selectedIds.isNotEmpty(),
                            onClick = {
                                deleteConversations(selectedIds.toList())
                                selectMode = false; selectedIds = emptySet()
                            },
                        ) { Text("Delete", color = c.bad) }
                        TextButton(onClick = { selectMode = false; selectedIds = emptySet() }) {
                            Text("Done", color = c.ink)
                        }
                    }
                }
                DrawerGlass(
                    query = query,
                    onQueryChange = { query = it; searching = it.isNotEmpty() || searching },
                    searching = searching,
                    onCancelSearch = {
                        // IMP-082: Cancel dismisses the keyboard — clears the
                        // query, exits search mode, clears focus and hides
                        // the IME. DrawerGlass reuses this one callback for
                        // both its Cancel text and its clear (X) glyph, so
                        // the X exits search the same way (the field drops
                        // focus rather than staying focused on an empty
                        // query); searching stays true only while the field
                        // itself keeps focus (onSearchFocused / Back below).
                        query = ""; searching = false
                        focusManager.clearFocus()
                        keyboardController?.hide()
                    },
                    setupIncomplete = setupIncomplete,
                    onOpenSettings = onOpenSettings,
                    pendingUpdate = pendingUpdate,
                    onSearchFocused = { searching = true },
                    canSearch = sessions.isNotEmpty(),
                )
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

    if (createProjectOpen) {
        ProjectNameDialog(
            onDismiss = { createProjectOpen = false },
            onSave = { name ->
                val created = projectsStore.create(name)
                createProjectOpen = false
                if (created != null) {
                    expandedProjectIds = expandedProjectIds + created.id
                    DrawerNavPrefs.saveExpandedProjects(context, expandedProjectIds)
                }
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
                DrawerNavPrefs.saveExpandedProjects(context, expandedProjectIds)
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
        modifier = Modifier.height(40.dp)
            .testTag("drawer-update-button")
            .semantics { role = androidx.compose.ui.semantics.Role.Button }
            .clickable(role = androidx.compose.ui.semantics.Role.Button) { onClick() },
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(ShiinaIcons.UpArrow, contentDescription = null, tint = c.surface, modifier = Modifier.size(16.dp))
            Text("Update", style = ShiinaType.Body.copy(fontWeight = FontWeight.Medium), color = c.surface, maxLines = 1)
        }
    }
}

/**
 * The settings gear; red dot while any attention state holds (the caller
 * folds setup-incomplete and pending-update via [drawerSettingsNeedsDot]).
 */
@Composable
fun SettingsButton(setupIncomplete: Boolean, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Box {
        Surface(
            color = c.glass, shape = CircleShape, shadowElevation = 4.dp,
            border = BorderStroke(0.5.dp, c.glassEdge),
            modifier = Modifier.size(48.dp).testTag("drawer-settings-button")
                .semantics { role = androidx.compose.ui.semantics.Role.Button; stateDescription = "Settings" }
                .clickable(role = androidx.compose.ui.semantics.Role.Button) { onClick() },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(ShiinaIcons.Gear, contentDescription = "Settings", tint = c.ink, modifier = Modifier.size(20.dp))
            }
        }
        if (setupIncomplete) {
            Box(
                Modifier.size(12.dp).align(Alignment.TopEnd).padding(2.dp)
                    .testTag("drawer-settings-dot")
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
        modifier = Modifier.size(48.dp).testTag("drawer-new-chat-button")
            .semantics { role = androidx.compose.ui.semantics.Role.Button; stateDescription = "New chat" }
            .clickable(role = androidx.compose.ui.semantics.Role.Button) { onClick() },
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
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DrawerNavList(
    expanded: Boolean,
    onExpanded: (Boolean) -> Unit,
    onNav: (String) -> Unit,
    onNewProject: () -> Unit,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    var order by remember { mutableStateOf(DrawerNavPrefs.loadOrder(context)) }
    var reorderKey by remember { mutableStateOf<String?>(null) }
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
            modifier = Modifier.fillMaxWidth().height(52.dp)
                .combinedClickable(
                    onClick = { onNav(item.key) },
                    onLongClick = { reorderKey = item.key },
                )
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(item.icon, contentDescription = null, tint = c.ink, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Text(item.label, style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
            if (reorderKey == item.key) {
                ReorderButtons(
                    canUp = at > 0,
                    canDown = at >= 0 && at < sectionKeys.lastIndex,
                    onUp = { move(sectionKeys, item.key, -1) },
                    onDown = { move(sectionKeys, item.key, +1) },
                )
            }
        }
    }

    Column(Modifier.padding(top = 4.dp)) {
        // IMP-082: "Done" chip exits reorder mode (there was no exit before).
        if (reorderKey != null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Reordering…", style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.weight(1f))
                Box(
                    Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp)).background(c.fill)
                        .clickable(role = androidx.compose.ui.semantics.Role.Button) { reorderKey = null }
                        .padding(horizontal = 16.dp),
                    ) {
                        Text("Done", style = ShiinaType.Body, color = c.ink, maxLines = 1)
                }
            }
        }
        mainKeys.forEach { key -> DRAWER_NAV_BY_KEY[key]?.let { navRowWithReorder(it, mainKeys) } }
        Column(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(24.dp)).background(c.fill),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().clickable { onExpanded(!expanded) }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(ShiinaIcons.Grid, contentDescription = null, tint = c.ink, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(12.dp))
                Text("More", style = ShiinaType.Body, color = c.ink)
                Icon(
                    if (expanded) ShiinaIcons.ChevronDown else ShiinaIcons.ChevronRight,
                    contentDescription = if (expanded) "Hide more" else "Show more",
                    tint = c.ink3, modifier = Modifier.padding(start = 4.dp).size(16.dp),
                )
                Spacer(Modifier.weight(1f))
                Text("Long-press to reorder", style = ShiinaType.Caption, color = c.ink3)
            }
            if (expanded) {
                moreKeys.forEach { key -> DRAWER_NAV_BY_KEY[key]?.let { navRowWithReorder(it, moreKeys) } }
                NavRow(DrawerNavItem("project", "New project", ShiinaIcons.FolderPlus)) { onNewProject() }
            }
        }
    }
}

@Composable
private fun NavRow(item: DrawerNavItem, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Row(
        modifier = Modifier.fillMaxWidth().height(52.dp).clickable { onClick() }.padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(item.icon, contentDescription = null, tint = c.ink, modifier = Modifier.size(24.dp))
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
    // IMP-010: shared holders replace the raw menuForId/projectMenuForId
    // strings + open/dismiss lambdas threaded through every drawer surface.
    projectMenuActions: MenuGestureActions,
    onRenameProject: (ProjectRecord) -> Unit,
    onEnvProject: (ProjectRecord) -> Unit,
    onDeleteProject: (ProjectRecord) -> Unit,
    onRowClick: (SessionRow) -> Unit,
    onRowLongPress: (SessionRow) -> Unit,
    menuActions: MenuGestureActions,
    onMenuAction: (SessionRow, ConversationAction) -> Unit,
    onAssignProject: (SessionRow, String?) -> Unit,
    onOpenSessionMemory: (String) -> Unit = {},
    currentSessionId: String = "",
    // IMP-082: live multi-select state so project rows show checks too.
    selectMode: Boolean = false,
    selectedIds: Set<String> = emptySet(),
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
                Modifier.size(48.dp).clip(CircleShape).clickable(role = androidx.compose.ui.semantics.Role.Button) { onNewProject() },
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
                Icon(ShiinaIcons.Folder, contentDescription = null, tint = c.ink2, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(project.name, style = ShiinaType.Body, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (project.env.isNotEmpty()) {
                        // IMP-082: never print sealed env values in the drawer —
                        // keys + count only (same rule as EnvVarsRoot).
                        Text(
                            "${project.env.size} env var(s): ${project.env.keys.joinToString(", ")}",
                            style = ShiinaType.Hint, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text("${members.size}", style = ShiinaType.Hint, color = c.ink3)
                Box {
                    ProjectMenuButton(onClick = { projectMenuActions.open(project.id) })
                    if (projectMenuActions.isOpen(project.id)) {
                        ProjectMenu(
                            project = project,
                            expanded = true,
                            onDismiss = { projectMenuActions.dismiss() },
                            onRename = { onRenameProject(project) },
                            onEnv = { onEnvProject(project) },
                            onDelete = { onDeleteProject(project) },
                        )
                    }
                }
                Icon(
                    if (expanded) ShiinaIcons.ChevronDown else ShiinaIcons.ChevronRight,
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
                                currentId = currentSessionId,
                                menuActions = menuActions,
                                onClick = { onRowClick(row) },
                                onLongClick = { menuActions.open(row.id) },
                                onMemoryClick = { onOpenSessionMemory(row.id) },
                                selectionChecked = if (selectMode) row.id in selectedIds else null,
                            )
                            if (menuActions.isOpen(row.id)) {
                                ConversationMenu(
                                    row = row.copy(projectId = project.id),
                                    expanded = true,
                                    projects = projects,
                                    onDismiss = { menuActions.dismiss() },
                                    onAction = { onMenuAction(row, it) },
                                    onAssignProject = { onAssignProject(row, it) },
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
    onRowClick: (SessionRow) -> Unit,
    onRowLongPress: (SessionRow) -> Unit,
    // IMP-010: shared holder (one open menu across drawer surfaces);
    // menuForId/onMenuDismiss remain as the legacy fallback for callers
    // that predate the holder.
    menuActions: MenuGestureActions? = null,
    menuForId: String? = null,
    projects: List<ProjectRecord> = emptyList(),
    currentSessionId: String = "",
    onMenuDismiss: () -> Unit = {},
    onMenuAction: (SessionRow, ConversationAction) -> Unit = { _, _ -> },
    onAssignProject: (SessionRow, String?) -> Unit = { _, _ -> },
    onOpenSessionMemory: (String) -> Unit = {},
    // IMP-082: live multi-select state so search rows show checks too.
    selectMode: Boolean = false,
    selectedIds: Set<String> = emptySet(),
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
        Box {
            ConversationEntry(
                row = row,
                currentId = currentSessionId,
                menuActions = menuActions,
                onClick = { onRowClick(row) },
                onLongClick = { onRowLongPress(row) },
                onMemoryClick = { onOpenSessionMemory(row.id) },
                selectionChecked = if (selectMode) row.id in selectedIds else null,
            )
            // Long-press in search must show the same menu as elsewhere;
            // anchoring it here is what the shared holder (or legacy
            // menuForId) drives.
            if ((menuActions?.isOpen(row.id) ?: false) || menuForId == row.id) {
                ConversationMenu(
                    row = row,
                    expanded = true,
                    projects = projects,
                    onDismiss = { menuActions?.dismiss(); onMenuDismiss() },
                    onAction = { onMenuAction(row, it) },
                    onAssignProject = { onAssignProject(row, it) },
                )
            }
        }
    }
}

// ------------------------------------------------------------------ rows

/**
 * One conversation row: an accent dot while that chat is running, title
 * with a pin marker when pinned, an optional real subtitle/chip, and the
 * real relative time. Long-press is handled by the caller (menu).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ConversationEntry(
    row: SessionRow,
    currentId: String,
    menuActions: MenuGestureActions? = null,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onMemoryClick: (() -> Unit)? = null,
    // IMP-082: multi-select affordance — null outside select mode; in
    // select mode a checked row shows an accent check disc (and stays
    // menu-openable via long-press as before).
    selectionChecked: Boolean? = null,
) {
    val c = LocalShiinaColors.current
    val isCurrent = row.id == currentId
    // IMP-010: when the caller supplies the shared holder, the row binds
    // its long-press straight to it; otherwise the caller's onLongClick
    // keeps driving (legacy search/archived call sites pass onLongClick).
    val tapModifier = if (menuActions != null) {
        Modifier.menuTapGestures(menuActions, row.id, onTap = onClick)
    } else {
        Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (selectionChecked == true || isCurrent) c.fill
                else androidx.compose.ui.graphics.Color.Transparent,
            )
            .then(
                if (selectionChecked == true) Modifier.border(1.dp, c.accent, RoundedCornerShape(12.dp))
                else Modifier,
            )
            .then(tapModifier)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selectionChecked != null) {
            Box(
                Modifier.size(22.dp).clip(CircleShape)
                    .background(if (selectionChecked) c.accent else androidx.compose.ui.graphics.Color.Transparent)
                    .then(if (selectionChecked) Modifier else Modifier.border(1.dp, c.ink3, CircleShape))
                    .semantics { stateDescription = if (selectionChecked) "Selected" else "Not selected" },
                contentAlignment = Alignment.Center,
            ) {
                if (selectionChecked) {
                    Icon(
                        ShiinaIcons.Check, contentDescription = null, tint = c.surface,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
        }
        if (row.running) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(c.accent))
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (row.pinned) {
                    Icon(ShiinaIcons.Pin, contentDescription = "Pinned", tint = c.ink3, modifier = Modifier.size(14.dp))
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
        // P5 memory strip: tap opens this session's memory folder.
        // 40dp minimum touch target (was ~20dp, competing with the row's
        // combinedClickable); the inner clickable consumes the tap.
        if (row.memoryCount > 0) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = 40.dp, minHeight = 40.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isCurrent) c.surface else c.fill)
                    .then(if (onMemoryClick != null) Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button) { onMemoryClick() } else Modifier)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                Icon(ShiinaIcons.Doc, contentDescription = "Memories in this session", tint = c.ink2, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("${row.memoryCount}", style = ShiinaType.Micro, color = c.ink2, maxLines = 1)
            }
            Spacer(Modifier.width(4.dp))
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
            Icon(ShiinaIcons.ArrowBack, contentDescription = "Back", tint = c.ink, modifier = Modifier.size(20.dp))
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
    currentId: String = "",
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onMemoryClick: (() -> Unit)? = null,
    // IMP-082: see ConversationEntry.selectionChecked.
    selectionChecked: Boolean? = null,
) {
    ConversationEntry(
        row = row,
        currentId = currentId,
        onClick = onClick,
        onLongClick = onLongClick,
        onMemoryClick = onMemoryClick,
        selectionChecked = selectionChecked,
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
    onBack: () -> Unit,
    onRowClick: (SessionRow) -> Unit,
    onRowLongPress: (SessionRow) -> Unit,
    menuActions: MenuGestureActions,
    onMenuAction: (SessionRow, ConversationAction) -> Unit,
    onAssignProject: (SessionRow, String?) -> Unit,
    onOpenSessionMemory: (String) -> Unit = {},
    projects: List<ProjectRecord>,
    currentSessionId: String = "",
    // IMP-082: live multi-select state so archived rows show checks too.
    selectMode: Boolean = false,
    selectedIds: Set<String> = emptySet(),
) {
    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
        ArchiveHeader(count = rows.size, onBack = onBack)
        // IMP-016: lazy rows (keyed by conversation id), same header/spacer
        // geometry as the old eager scroll column.
        val listState = rememberLazyListState()
        LazyColumn(state = listState, modifier = Modifier.weight(1f)) {
            if (rows.isEmpty()) {
                item(key = "empty") { ArchiveEmpty() }
            } else {
                items(
                    items = rows,
                    key = { "archived:${it.id}" },
                    contentType = { "archived-row" },
                ) { row ->
                    Box {
                        ArchiveEntry(
                            row = row,
                            currentId = currentSessionId,
                            onClick = { onRowClick(row) },
                            onLongClick = { onRowLongPress(row) },
                            onMemoryClick = { onOpenSessionMemory(row.id) },
                            selectionChecked = if (selectMode) row.id in selectedIds else null,
                        )
                        if (menuActions.isOpen(row.id)) {
                            ConversationMenu(
                                row = row,
                                expanded = true,
                                projects = projects,
                                onDismiss = { menuActions.dismiss() },
                                onAction = { onMenuAction(row, it) },
                                onAssignProject = { onAssignProject(row, it) },
                            )
                        }
                    }
                }
            }
            item(key = "tail-spacer") { Spacer(Modifier.height(96.dp)) }
        }
    }
}
