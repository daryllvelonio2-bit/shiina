package com.example.shiina.settings2

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.shiina.files.RecentFolders
import com.example.shiina.files.TreeBrowser
import com.example.shiina.files.rememberOpenDocumentTreeLauncher
import com.example.shiina.settings.AppFacts
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.ShiinaIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * P227 DeviceDirectories destination — settings2 root, WIRED (P225): the host
 * mounts it as `Route.DeviceDirectories` in ShiinaApp (with an
 * `onOpenDirectory` that opens the row in Files) and as
 * `Feature.DEVICE_DIRECTORIES` ("Device directories") / `Feature.FOLDER`
 * ("Folder access") in `settings/FeaturePages.kt`. Checklist #74: the
 * FOLDER key is a kept alias only — both keys mount this page under the
 * one canonical "Device directories" title, and granting, removing and
 * opening folders work on every door: this page owns the SAF tree picker
 * entry below.
 *
 * Shiina mapping (`files/ui/DeviceDirectoriesScreen.kt` +
 * `files/ui/DeviceDirectoryRows.kt`):
 * - `PageScaffold` + `GroupLabel` + `GroupCard` + `ListRow` with a value tail
 *   -> Shiina [PlainPage] / `GroupLabel` / `GroupCard` / [ListRow] (the same
 *   components `settings2/SandboxRoot.kt` and `ProactiveRoots.kt` use).
 * - `FolderGrantInfo(uri, name, location, available, writable)` -> the SAF
 *   section below: the grant URI and read/write flags come from the same
 *   `contentResolver.persistedUriPermissions` read uses, and the display
 *   name is probed from the tree document (`COLUMN_DISPLAY_NAME`, the same
 *   metadata Shiina's `GrantedFolderFiles.grants()` reads), falling back to the
 *   full URI string when the provider reports none. Shiina's readable/writable
 *   row value is kept as the row value ("Read · Write"); Shiina's
 *   available/unreadable state has no equivalent here because a persisted
 *   permission is by definition the access Android still holds for Shiina.
 *
 * Deliberately NOT Shiina's screen:
 * - The manual-path dialog. Granting is the system folder picker
 *   (`OpenDocumentTree`, via `files/DeviceFileBrowser.kt`'s
 *   `rememberOpenDocumentTreeLauncher`, the same entry Files and the chat
 *   composer's "Grant folder" row use): picking a whole folder persists a
 *   read grant for its entire tree, which the agent reaches through
 *   `list_folder_files` / `list_device_files` / `copy_device_file`.
 *   "Remove access" rows below revoke that grant (with a confirm dialog).
 * - `directoryRows`' join of saved paths with grants and its `helperReads`
 *   probe (`hub.listFiles` per saved folder). Shiina's saved directory hints
 *   are already persisted by `AndroidDeviceFiles` (`chat/PhoneToolsHost.kt`,
 *   prefs `shiina_device_directories`) against SAF display locations; this
 *   page lists only what the task asks for — live SAF grants plus real app
 *   directories — and a saved hint without a grant is therefore not shown.
 * - Any size for granted folders: Shiina shows none, and a SAF/hybrid provider
 *   has no cheap disk walk. Sizes below are only for app directories, where a
 *   real [File] walk exists.
 *
 * `settings/DeviceDirectoryStore.kt` is intentionally NOT created: Shiina's
 * `DeviceDirectoryStore` is not a pure known-dirs table — it is Android-bound
 * state (`SharedPreferences` + kotlinx-serialization JSON schema/revision,
 * a helper-bridge `syncState` acknowledgement flow, and a shared-storage
 * `validPath` policy for what the phone helper may read). Shiina already
 * persists its directory hints in `AndroidDeviceFiles` and holds SAF grants
 * in the system, so a second store would duplicate that state with no
 * consumer in this page. The read logic that this page does need
 * (grants read, display-name probe, app-directory enumeration and the capped
 * size walk) is kept private in this file, per the task's fallback.
 *
 * App directories are enumerated from disk, never from a hardcoded list:
 * every immediate subdirectory of `filesDir` that `File.exists()` lists,
 * titled with its actual directory name (e.g. `workspace`, `personal`,
 * `skills` when present). Sizes come from a capped walk ([MAX_WALK_DEPTH] /
 * [MAX_WALK_ENTRIES] per directory); a `"≥ "`-prefixed value means the cap was
 * hit and the shown size is a partial lower bound, not the full directory.
 *
 * Tap behaviour: [onOpenDirectory] receives the granted-folder URI string for
 * SAF rows and the absolute path for app-directory rows. When it is null (the
 * host has not wired one) folder rows are display-only and their subtitle
 * says so; this root never navigates by itself. The "Grant a folder" row and
 * the per-folder "Remove access" rows always work here: they call the SAF
 * picker / revoke and refresh the list. Loading runs off the main thread
 * (`produceState` + `Dispatchers.IO`, refreshed on `ON_RESUME` like Shiina's
 * `LifecycleEventEffect` refresh and Shiina's `PluginRegistryRoot` pattern).
 */
@Composable
fun DeviceDirectoriesRoot(
    onBack: () -> Unit,
    onOpenDirectory: ((String) -> Unit)? = null,
    /** Page title; always the canonical "Device directories" (#74) — alias doors pass none. */
    title: String = "Device directories",
) {
    val context = LocalContext.current
    var resumeTick by remember { mutableStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val state by produceState<DeviceDirectoriesState?>(null, context, resumeTick) {
        value = withContext(Dispatchers.IO) {
            loadDeviceDirectories(context.applicationContext)
        }
    }
    // Whole-folder SAF grant: picking a folder persists read access to its
    // whole tree (the same launcher Files and the chat "+" sheet use). The
    // tick bump reloads the grant list the picker just changed.
    val launchGrantFolder = rememberOpenDocumentTreeLauncher { resumeTick++ }
    var pendingRevoke by remember { mutableStateOf<GrantedFolderRow?>(null) }

    PlainPage(title = title, onBack = onBack) {
        GroupLabel("Granted folders")
        GroupCard {
            val loaded = state
            ListRow(
                title = "Grant a folder",
                subtitle = "Pick a whole folder. Shiina can read files inside it; " +
                    "remove access below at any time.",
                icon = ShiinaIcons.FolderPlus,
                value = loaded?.granted?.size?.let { if (it == 1) "1 granted" else "$it granted" },
                first = true,
                onClick = { launchGrantFolder() },
            )
            when {
                loaded == null -> ListRow("Reading…", chevron = false)
                loaded.granted.isEmpty() -> ListRow(
                    "No granted folders",
                    subtitle = "No folder has been granted to Shiina yet.",
                    chevron = false,
                )
                else -> loaded.granted.forEach { row ->
                    ListRow(
                        title = row.name,
                        subtitle = grantedSubtitle(row, onOpenDirectory == null),
                        value = grantedAccessLabel(row),
                        valueTone = if (row.read) ValueTone.Ok else ValueTone.Bad,
                        chevron = onOpenDirectory != null,
                        onClick = onOpenDirectory?.let { handler -> { handler(row.uri) } },
                    )
                    ListRow(
                        title = "Remove access",
                        subtitle = row.name,
                        value = "Remove",
                        valueTone = ValueTone.Bad,
                        chevron = false,
                        danger = true,
                        onClick = { pendingRevoke = row },
                    )
                }
            }
        }
        GroupLabel("App directories (filesDir)")
        GroupCard {
            val loaded = state
            when {
                loaded == null -> ListRow("Reading…", first = true, chevron = false)
                loaded.appDirectories.isEmpty() -> ListRow(
                    "No app directories yet",
                    subtitle = "No folders are present under Shiina's filesDir on this phone.",
                    first = true, chevron = false,
                )
                else -> loaded.appDirectories.forEachIndexed { idx, row ->
                    ListRow(
                        title = row.name,
                        subtitle = appDirectorySubtitle(row, onOpenDirectory == null),
                        value = (if (row.truncated) "≥ " else "") + AppFacts.formatBytes(row.sizeBytes),
                        first = idx == 0,
                        chevron = onOpenDirectory != null,
                        onClick = onOpenDirectory?.let { handler -> { handler(row.path) } },
                    )
                }
            }
        }
        FooterNote(
            "Granted folders are Android's persisted URI permissions for Shiina. " +
                "Grant a folder above, in Files, or from the chat “+” sheet — Shiina " +
                "can then read files inside it. App directory sizes are read " +
                "from disk with a capped walk (depth $MAX_WALK_DEPTH, " +
                "$MAX_WALK_ENTRIES entries per directory; “≥” means the cap was hit)." +
                if (onOpenDirectory == null) {
                    " Folder rows are display-only on this route until the host wires opening a directory."
                } else {
                    ""
                },
        )
    }

    pendingRevoke?.let { row ->
        AlertDialog(
            onDismissRequest = { pendingRevoke = null },
            title = { Text("Remove access to ${row.name}?") },
            text = {
                Text(
                    "Shiina will no longer be able to read files in this folder. " +
                        "You can grant it again at any time.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val uri = runCatching { Uri.parse(row.uri) }.getOrNull()
                        if (uri != null) {
                            TreeBrowser.revokePermission(context, uri)
                            RecentFolders.forget(context, uri)
                        }
                        pendingRevoke = null
                        resumeTick++
                    },
                ) { Text("Remove access") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRevoke = null }) { Text("Cancel") }
            },
        )
    }
}

/** One live SAF grant, plus a probed display name. */
private data class GrantedFolderRow(
    val uri: String,
    val name: String,
    val read: Boolean,
    val write: Boolean,
)

/** One real `filesDir` subdirectory that exists on disk, with its capped-walk size. */
private data class AppDirectoryRow(
    val name: String,
    val path: String,
    val sizeBytes: Long,
    /** True when the depth/entry cap stopped the walk; [sizeBytes] is then a lower bound. */
    val truncated: Boolean,
)

private data class DeviceDirectoriesState(
    val granted: List<GrantedFolderRow>,
    val appDirectories: List<AppDirectoryRow>,
)

/** Cheap-walk caps: settings must stay responsive even over a large `filesDir`. */
private const val MAX_WALK_DEPTH = 4
private const val MAX_WALK_ENTRIES = 2_000

private fun grantedAccessLabel(row: GrantedFolderRow): String =
    listOfNotNull(
        if (row.read) "Read" else null,
        if (row.write) "Write" else null,
    ).joinToString(" · ").ifBlank { "No access" }

private fun grantedSubtitle(row: GrantedFolderRow, displayOnly: Boolean): String =
    listOfNotNull(
        row.uri.takeIf { it != row.name },
        "Display only".takeIf { displayOnly },
    ).joinToString(" · ").ifBlank { null } ?: listOfNotNull(
        "Display only".takeIf { displayOnly },
    ).joinToString(" · ")

private fun appDirectorySubtitle(row: AppDirectoryRow, displayOnly: Boolean): String =
    listOfNotNull(
        row.path,
        "Size capped — partial".takeIf { row.truncated },
        "Display only".takeIf { displayOnly },
    ).joinToString(" · ")

private fun loadDeviceDirectories(appContext: Context): DeviceDirectoriesState {
    // The SAF read: the persisted URI permissions Android holds for this app,
    // nothing filtered out and nothing invented. Runs on IO from the caller.
    val granted = runCatching { appContext.contentResolver.persistedUriPermissions }
        .getOrDefault(emptyList())
        .map { permission ->
            val uri = permission.uri
            GrantedFolderRow(
                uri = uri.toString(),
                name = safDisplayName(appContext, uri) ?: uri.toString(),
                read = permission.isReadPermission,
                write = permission.isWritePermission,
            )
        }
    // Real app directories only: whatever subdirectories actually exist under
    // filesDir right now, titled by their own names. No hardcoded candidates.
    val appDirectories = appContext.filesDir.listFiles()
        ?.filter { it.isDirectory && it.exists() }
        ?.sortedBy { it.name }
        .orEmpty()
        .map { dir ->
            val (bytes, truncated) = cappedDirSize(dir)
            AppDirectoryRow(
                name = dir.name,
                path = dir.absolutePath,
                sizeBytes = bytes,
                truncated = truncated,
            )
        }
    return DeviceDirectoriesState(granted = granted, appDirectories = appDirectories)
}

/** Tree-document display name for a SAF grant, or null when the provider reports none. */
private fun safDisplayName(context: Context, treeUri: Uri): String? = runCatching {
    val docUri = DocumentsContract.buildDocumentUriUsingTree(
        treeUri,
        DocumentsContract.getTreeDocumentId(treeUri),
    )
    context.contentResolver.query(
        docUri,
        arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
        null, null, null,
    )?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
    }
}.getOrNull()

/**
 * Recursive byte size of [root] that stops at [MAX_WALK_DEPTH] / [MAX_WALK_ENTRIES]
 * so a settings page never walks an unbounded tree. Returns the (possibly
 * partial) byte total and whether either cap truncated the walk. Unlike
 * [AppFacts.dirSize] this is depth/count-bounded, as this page requires.
 */
private fun cappedDirSize(root: File): Pair<Long, Boolean> {
    var total = 0L
    var visited = 0
    var truncated = false
    val stack = ArrayDeque<Pair<File, Int>>()
    stack.addLast(root to 0)
    while (stack.isNotEmpty()) {
        val (entry, depth) = stack.removeLast()
        if (++visited > MAX_WALK_ENTRIES) {
            truncated = true
            break
        }
        if (entry.isDirectory) {
            val children = entry.listFiles().orEmpty()
            if (depth >= MAX_WALK_DEPTH) {
                if (children.isNotEmpty()) truncated = true
            } else {
                children.forEach { stack.addLast(it to depth + 1) }
            }
        } else {
            total += entry.length()
        }
    }
    return total to truncated
}
