package com.example.shiina.chat

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.example.shiina.core.chat.ProjectRecord
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaTheme
import com.example.shiina.ui.theme.ShiinaType

// ------------------------------------------------------------------ prefs

/**
 * Drawer-nav ordering + 'More' expansion, persisted in SharedPreferences.
 * The order is the drawer keys in display order (main keys plus the MORE
 * keys, reordered as one list); keys added by a later build slot in at
 * their default position instead of vanishing.
 */
object DrawerNavPrefs {
    private const val PREFS = "shiina_drawer_nav"
    private const val KEY_ORDER = "order"
    private const val KEY_EXPANDED = "more_expanded"
    private const val KEY_PROJECTS_EXPANDED = "projects_expanded"

    fun loadExpanded(context: Context): Boolean =
        prefs(context).getBoolean(KEY_EXPANDED, false)

    fun saveExpanded(context: Context, expanded: Boolean) {
        prefs(context).edit().putBoolean(KEY_EXPANDED, expanded).apply()
    }

    fun loadOrder(context: Context): List<String> =
        prefs(context).getString(KEY_ORDER, null)
            ?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
            .orEmpty()

    fun saveOrder(context: Context, keys: List<String>) {
        prefs(context).edit().putString(KEY_ORDER, keys.joinToString(",")).apply()
    }

    /** Ids of the project groups the drawer shows expanded (P78). */
    fun loadExpandedProjects(context: Context): Set<String> =
        prefs(context).getString(KEY_PROJECTS_EXPANDED, null)
            ?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
            .orEmpty()

    fun saveExpandedProjects(context: Context, ids: Set<String>) {
        prefs(context).edit().putString(KEY_PROJECTS_EXPANDED, ids.joinToString(",")).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** Every drawer-nav key, in default order: MAIN first, then the MORE list. */
val ALL_DRAWER_NAV_KEYS: List<String> =
    DRAWER_NAV_MAIN.map { it.key } + DRAWER_NAV_MORE.map { it.key }

/**
 * The persisted order applied to [all]: saved keys that still exist keep
 * their saved relative order, unknown saved keys drop out, and keys with
 * no saved position keep their default spot.
 *
 * M24 — one-time order migration (upstream `normalizeNavOrder` + `RaisedNav`):
 * an order saved before "connect"/"channels" were in the drawer has no
 * "connect" key, so [RAISED_DRAWER_NAV_KEYS] move to the top exactly once.
 * The first drag saves an order that contains "connect", so this never runs
 * again and the user's own order wins from then on.
 */
fun orderedDrawerKeys(saved: List<String>): List<String> {
    if (saved.isEmpty()) return ALL_DRAWER_NAV_KEYS
    val base = if ("connect" in saved) saved
    else RAISED_DRAWER_NAV_KEYS + saved.filter { it !in RAISED_DRAWER_NAV_KEYS }
    val known = ALL_DRAWER_NAV_KEYS.toSet()
    val kept = base.filter { it in known }.distinct()
    val missing = ALL_DRAWER_NAV_KEYS.filter { it !in kept }
    val out = kept.toMutableList()
    for (key in missing) {
        val defaultAt = ALL_DRAWER_NAV_KEYS.indexOf(key)
        var insertAt = out.size
        for (i in out.indices) {
            if (ALL_DRAWER_NAV_KEYS.indexOf(out[i]) > defaultAt) { insertAt = i; break }
        }
        out.add(insertAt, key)
    }
    return out
}

/**
 * M24 — rows raised to the front of the drawer after they already existed
 * (upstream `RaisedNav`): a saved order without "connect" predates them.
 * "browser" moves up too — it was under 'More' before this order.
 */
val RAISED_DRAWER_NAV_KEYS: List<String> = listOf("connect", "channels", "browser")

// ------------------------------------------------------- conversation menu

/** What can be done to one conversation row (long-press menu / batch bar). */
enum class ConversationAction { Pin, Unpin, Rename, Archive, Unarchive, Delete, Branch, ResendLast, Terminal, MemoryOpen, MemoryNew, Select }

/**
 * The long-press menu for one conversation: pin/unpin, rename, archive/
 * unarchive, delete, memories, and project membership stay at the top
 * level; the rare actions (branch into a new conversation, resend its
 * last message, open its Linux terminal) sit one tap deeper under
 * "More actions" so the everyday rows lead. Every item is wired by the
 * caller to the real store; nothing here is decorative.
 */
@Composable
fun ConversationMenu(
    row: SessionRow,
    expanded: Boolean,
    projects: List<ProjectRecord>,
    onDismiss: () -> Unit,
    onAction: (ConversationAction) -> Unit,
    onAssignProject: (String?) -> Unit,
) {
    val c = LocalShiinaColors.current
    var moreExpanded by remember { mutableStateOf(false) }
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = Modifier.clip(RoundedCornerShape(16.dp)),
    ) {
        if (row.pinned) {
            MenuItem(ShiinaIcons.Bookmark, "Unpin") { onDismiss(); onAction(ConversationAction.Unpin) }
        } else {
            MenuItem(ShiinaIcons.BookmarkOutline, "Pin") { onDismiss(); onAction(ConversationAction.Pin) }
        }
        MenuItem(ShiinaIcons.Pencil, "Rename") { onDismiss(); onAction(ConversationAction.Rename) }
        if (row.archived) {
            MenuItem(ShiinaIcons.Archive, "Unarchive") { onDismiss(); onAction(ConversationAction.Unarchive) }
        } else {
            MenuItem(ShiinaIcons.Archive, "Archive") { onDismiss(); onAction(ConversationAction.Archive) }
        }
        MenuItem(ShiinaIcons.Trash, "Delete") { onDismiss(); onAction(ConversationAction.Delete) }
        // IMP-082: multi-select bulk actions ("Select chats" entry point).
        MenuItem(ShiinaIcons.Check, "Select chats") { onDismiss(); onAction(ConversationAction.Select) }
        // P5 memory section: this session's folder follows the chat.
        DrawerMenuDivider()
        MenuItem(ShiinaIcons.Doc, "Memories") { onDismiss(); onAction(ConversationAction.MemoryOpen) }
        MenuItem(ShiinaIcons.Doc, "New memory") { onDismiss(); onAction(ConversationAction.MemoryNew) }
        if (projects.isNotEmpty()) {
            DrawerMenuDivider()
            if (row.projectId != null) {
                MenuItem(ShiinaIcons.Grid, "Remove from project") { onDismiss(); onAssignProject(null) }
            }
            projects.forEach { project ->
                MenuItem(ShiinaIcons.FolderPlus, project.name) { onDismiss(); onAssignProject(project.id) }
            }
        }
        // Rare actions, one tap deeper (#6): branching copies the chat's
        // turns into a new conversation, resend replays its last user
        // message, terminal opens its Linux terminal.
        DrawerMenuDivider()
        DropdownMenuItem(
            text = { Text("More actions", style = ShiinaType.Body) },
            leadingIcon = { Icon(ShiinaIcons.MoreDots, contentDescription = null, tint = c.ink2, modifier = Modifier.size(20.dp)) },
            trailingIcon = {
                Icon(
                    if (moreExpanded) ShiinaIcons.ChevronDown else ShiinaIcons.ChevronRight,
                    contentDescription = if (moreExpanded) "Hide more actions" else "Show more actions",
                    tint = c.ink3,
                    modifier = Modifier.size(18.dp),
                )
            },
            onClick = { moreExpanded = !moreExpanded },
        )
        if (moreExpanded) {
            MenuItem(ShiinaIcons.Copy, "Branch") { onDismiss(); onAction(ConversationAction.Branch) }
            MenuItem(ShiinaIcons.Retry, "Resend last message") { onDismiss(); onAction(ConversationAction.ResendLast) }
            MenuItem(ShiinaIcons.Terminal, "Terminal") { onDismiss(); onAction(ConversationAction.Terminal) }
        }
    }
}

@Composable
private fun MenuItem(icon: ImageVector, label: String, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    DropdownMenuItem(
        text = { Text(label, style = ShiinaType.Body) },
        leadingIcon = { Icon(icon, contentDescription = null, tint = c.ink2, modifier = Modifier.size(20.dp)) },
        onClick = onClick,
    )
}

@Composable
private fun DrawerMenuDivider() {
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).height(1.dp).background(LocalShiinaColors.current.fill))
}

// ------------------------------------------------------------------ undo bar

/** One-line undo bar (the in-drawer Snackbar): what happened, and Undo.
 *  IMP-095: single duration owner — callers use [UNDO_BAR_MS]. */
const val UNDO_BAR_MS = 8_000L

@Composable
fun UndoBar(message: String, onUndo: () -> Unit, onDismiss: () -> Unit) {
    val c = LocalShiinaColors.current
    Surface(color = c.ink, shape = RoundedCornerShape(16.dp), shadowElevation = 8.dp) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(message, style = ShiinaType.Body, color = c.surface, modifier = Modifier.weight(1f), maxLines = 2)
            TextButton(onClick = onUndo) { Text("Undo", color = c.surface, style = ShiinaType.Body.copy(fontWeight = FontWeight.Medium)) }
            TextButton(onClick = onDismiss) { Text("Dismiss", color = c.surface, style = ShiinaType.Body) }
        }
    }
}

// ---------------------------------------------------------------- dialogs

/** Rename one conversation; a blank name is refused, the saved name is trimmed. */
@Composable
fun RenameConversationDialog(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    val c = LocalShiinaColors.current
    // IMP-064: the name field takes focus on open (safe action = editing).
    val nameFocus = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(Unit) { nameFocus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename chat") },
        text = {
            BasicTextField(
                cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
                value = name, onValueChange = { name = it }, singleLine = true,
                modifier = androidx.compose.ui.Modifier.focusRequester(nameFocus),
                textStyle = ShiinaType.Body.copy(color = c.ink),
                decorationBox = { inner ->
                    Box {
                        if (name.isEmpty()) Text("Chat name", color = c.ink3, style = ShiinaType.Body)
                        inner()
                    }
                },
            )
        },
        confirmButton = {
            TextButton(onClick = { onSave(name) }, enabled = name.isNotBlank()) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Confirm deleting one conversation. Running tasks are named when the caller knows them. */
@Composable
fun DeleteConversationDialog(title: String, runningNote: String?, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete chat?") },
        text = {
            Text(
                buildString {
                    append("“").append(title).append("” and its messages will be deleted. This cannot be undone")
                    append(" — an undo snapshot is kept until you dismiss it.")
                    if (!runningNote.isNullOrBlank()) append("\n\n").append(runningNote)
                },
                style = ShiinaType.Body,
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Delete") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Create a project, or rename one ([initial] blank = create). Blank names are refused. */
@Composable
fun ProjectNameDialog(
    initial: String = "",
    title: String = "New project",
    confirmLabel: String = "Save",
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var name by remember { mutableStateOf(initial) }
    val c = LocalShiinaColors.current
    val creating = initial.isBlank()
    // IMP-064: name field takes focus on open.
    val nameFocus = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(Unit) { nameFocus.requestFocus() }
    Dialog(onDismissRequest = onDismiss) {
        // IMP-042: Dialog runs in a new window, so the caller's ShiinaTheme
        // (LocalShiinaColors/MaterialTheme) does not reach this content;
        // re-provide the live colors and Material scheme inside the window.
        CompositionLocalProvider(LocalShiinaColors provides c) {
            ShiinaTheme(darkTheme = c.darkEffective) {
                Surface(shape = RoundedCornerShape(28.dp), color = c.surface) {
                    Column(Modifier.padding(24.dp)) {
                        Text(
                            title,
                            style = ShiinaType.Title.copy(fontSize = androidx.compose.ui.unit.TextUnit(20f, androidx.compose.ui.unit.TextUnitType.Sp)),
                            color = c.ink,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            if (creating) {
                                "Chats in a project share one set of files: what one chat downloads or creates, " +
                                    "the next can pick up right away. Good for things you finish over several sittings."
                            } else {
                                "Give this project a name. Chats can be grouped under it."
                            },
                            style = ShiinaType.Body, color = c.ink2,
                        )
                        Spacer(Modifier.height(16.dp))
                        Box(
                            modifier = Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp)).background(c.fill)
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                        ) {
                            BasicTextField(
                                value = name, onValueChange = { name = it }, singleLine = true,
                                modifier = Modifier.fillMaxWidth().focusRequester(nameFocus),
                                textStyle = ShiinaType.Body.copy(color = c.ink),
                                cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
                                decorationBox = { inner ->
                                    if (name.isEmpty()) {
                                        Text(
                                            if (creating) "Project name, e.g. \"Home budget\"" else "Project name",
                                            color = c.ink3, style = ShiinaType.Body,
                                        )
                                    }
                                    inner()
                                },
                            )
                        }
                        Spacer(Modifier.height(16.dp))
                        Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
                            Box(
                                modifier = Modifier.weight(1f).height(52.dp)
                                    .clip(RoundedCornerShape(26.dp)).background(c.fill)
                                    .clickable { onDismiss() },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("Cancel", style = ShiinaType.BodyStrong, color = c.ink)
                            }
                            Box(
                                modifier = Modifier.weight(1f).height(52.dp)
                                    .clip(RoundedCornerShape(26.dp)).background(c.fill)
                                    .clickable(enabled = name.isNotBlank()) { onSave(name) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    confirmLabel, style = ShiinaType.BodyStrong,
                                    color = if (name.isNotBlank()) c.ink else c.ink3,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Key=value editor for a project's env vars: one "KEY=value" line per
 * row, Add row / remove row. Blank or malformed lines are dropped on
 * save; keys are trimmed, values keep their spaces after the first '='.
 * IMP-082: values are Keystore-sealed at rest (ProjectStore) and must
 * never be printed in plaintext — the field below masks the whole line
 * with a password transformation (so neither the KEY nor the value is
 * readable on screen; the row stays editable because the mask is
 * visual only and the full typed string round-trips through
 * parseEnvRows unchanged), and the hint says values are masked.
 */
@Composable
fun ProjectEnvDialog(project: ProjectRecord, onDismiss: () -> Unit, onSave: (Map<String, String>) -> Unit) {
    val c = LocalShiinaColors.current
    val rows = remember(project.id) {
        mutableStateListOf<String>().apply {
            project.env.forEach { (k, v) -> add("$k=$v") }
            if (isEmpty()) add("")
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Environment — ${project.name}") },
        text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                Text("One KEY=value per line. Values are masked and saved sealed with the project.", style = ShiinaType.Hint, color = c.ink3)
                Spacer(Modifier.height(8.dp))
                rows.forEachIndexed { index, value ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        BasicTextField(
                            cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
                            value = value,
                            onValueChange = { rows[index] = it },
                            singleLine = true,
                            // IMP-082: password-mask the whole KEY=value line so a
                            // sealed env value never shows in plaintext (the
                            // stored string is untouched — visual mask only).
                            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                            textStyle = ShiinaType.Body.copy(color = c.ink),
                            modifier = Modifier.weight(1f)
                                .clip(RoundedCornerShape(10.dp)).background(c.fill)
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Remove", style = ShiinaType.Body, color = c.ink3,
                            modifier = Modifier.clickable { rows.removeAt(index) }.padding(8.dp),
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "+ Add variable", style = ShiinaType.Body.copy(fontWeight = FontWeight.Medium), color = c.ink,
                    modifier = Modifier.clickable { rows += "" }.padding(8.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(parseEnvRows(rows)) }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** "KEY=value" lines -> map; blank lines and lines without '=' or with a blank key are dropped. */
fun parseEnvRows(rows: List<String>): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    for (row in rows) {
        val at = row.indexOf('=')
        if (at < 0) continue
        val key = row.substring(0, at).trim()
        if (key.isEmpty()) continue
        out[key] = row.substring(at + 1).trim()
    }
    return out
}

/** Confirm deleting a project, naming how many chats move back to ungrouped. */
@Composable
fun DeleteProjectDialog(project: ProjectRecord, conversationCount: Int, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete project?") },
        text = {
            Text(
                if (conversationCount == 0) {
                    "“${project.name}” will be deleted. It has no chats in it."
                } else {
                    "“${project.name}” will be deleted. Its $conversationCount ${if (conversationCount == 1) "chat moves" else "chats move"} to ungrouped — no chat is deleted."
                },
                style = ShiinaType.Body,
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Delete") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** The ⋮ menu on a project header: rename, env vars, delete. */
@Composable
fun ProjectMenu(
    project: ProjectRecord,
    expanded: Boolean,
    onDismiss: () -> Unit,
    onRename: () -> Unit,
    onEnv: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = LocalShiinaColors.current
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = Modifier.clip(RoundedCornerShape(16.dp)),
    ) {
        DropdownMenuItem(
            text = { Text("Rename project", style = ShiinaType.Body) },
            leadingIcon = { Icon(ShiinaIcons.Pencil, contentDescription = null, tint = c.ink2, modifier = Modifier.size(20.dp)) },
            onClick = { onDismiss(); onRename() },
        )
        DropdownMenuItem(
            text = { Text("Environment variables", style = ShiinaType.Body) },
            leadingIcon = { Icon(ShiinaIcons.Folder, contentDescription = null, tint = c.ink2, modifier = Modifier.size(20.dp)) },
            onClick = { onDismiss(); onEnv() },
        )
        DropdownMenuItem(
            text = { Text("Delete project", style = ShiinaType.Body) },
            leadingIcon = { Icon(ShiinaIcons.Trash, contentDescription = null, tint = c.ink2, modifier = Modifier.size(20.dp)) },
            onClick = { onDismiss(); onDelete() },
        )
    }
}

/** The small ⋮ button that opens [ProjectMenu]. */
@Composable
fun ProjectMenuButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = LocalShiinaColors.current
    Box(
        modifier.size(36.dp).clip(CircleShape).clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(ShiinaIcons.MoreDots, contentDescription = "Project options", tint = c.ink3, modifier = Modifier.size(18.dp))
    }
}

/** Up/down reorder buttons for one drawer-nav row (persisted via [DrawerNavPrefs]). */
@Composable
fun ReorderButtons(canUp: Boolean, canDown: Boolean, onUp: () -> Unit, onDown: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            ShiinaIcons.ChevronUp, contentDescription = "Move up",
            tint = if (canUp) LocalShiinaColors.current.ink2 else LocalShiinaColors.current.fill,
            modifier = Modifier.size(48.dp).clickable(enabled = canUp, role = androidx.compose.ui.semantics.Role.Button) { onUp() },
        )
        Icon(
            ShiinaIcons.ChevronDown, contentDescription = "Move down",
            tint = if (canDown) LocalShiinaColors.current.ink2 else LocalShiinaColors.current.fill,
            modifier = Modifier.size(48.dp).clickable(enabled = canDown, role = androidx.compose.ui.semantics.Role.Button) { onDown() },
        )
    }
}
