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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.shiina.settings.AppFacts
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ValueTone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * P227 DeviceDirectories destination — settings2 root, WIRED (P225): the host
 * mounts it as `Route.DeviceDirectories` in ShiinaApp and as
 * `Feature.DEVICE_DIRECTORIES` ("Device directories") in
 * `settings/FeaturePages.kt`; both pass only `onBack`, so rows stay
 * display-only (no path-param Files destination exists to open into).
 *
 * Shiina mapping (`files/ui/DeviceDirectoriesScreen.kt` +
 * `files/ui/DeviceDirectoryRows.kt`):
 * - `PageScaffold` + `GroupLabel` + `GroupCard` + `ListRow` with a value tail
 *   -> Shiina [PlainPage] / `GroupLabel` / `GroupCard` / [ListRow] (the same
 *   components `settings2/SandboxRoot.kt` and `ProactiveRoots.kt` use).
 * - `FolderGrantInfo(uri, name, location, available, writable)` -> the SAF
 *   section below: the grant URI and read/write flags come from the same
 *   `contentResolver.persistedUriPermissions` read `FolderAccessPage`
 *   (`settings/FeaturePages.kt`, read-only reference) uses, and the display
 *   name is probed from the tree document (`COLUMN_DISPLAY_NAME`, the same
 *   metadata Shiina's `GrantedFolderFiles.grants()` reads), falling back to the
 *   full URI string when the provider reports none. Shiina's readable/writable
 *   row value is kept as the row value ("Read · Write"); Shiina's
 *   available/unreadable state has no equivalent here because a persisted
 *   permission is by definition the access Android still holds for Shiina.
 *
 * Deliberately NOT Shiina's screen:
 * - The folder picker (`FolderGrantPicker` / OpenDocumentTree), the Repick
 *   button, the manual-path dialog and the remove/revoke dialog. In Shiina
 *   folders are picked and browsed in Files (`files/DeviceFileBrowser.kt`
 *   exists and carries its own OpenDocumentTree grant entry), so this page
 *   never grants or revokes anything.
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
 * consumer in this display-only page. The read logic that this page does need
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
 * host has not wired one) every row is display-only and its subtitle says so;
 * this root never navigates by itself. Loading runs off the main thread
 * (`produceState` + `Dispatchers.IO`, refreshed on `ON_RESUME` like Shiina's
 * `LifecycleEventEffect` refresh and Shiina's `PluginRegistryRoot` pattern).
 */
@Composable
fun DeviceDirectoriesRoot(
    onBack: () -> Unit,
    onOpenDirectory: ((String) -> Unit)? = null,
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

    PlainPage(title = "Device directories", onBack = onBack) {
        GroupLabel("Granted folders")
        GroupCard {
            val loaded = state
            when {
                loaded == null -> ListRow("Reading…", first = true, chevron = false)
                loaded.granted.isEmpty() -> ListRow(
                    "No granted folders",
                    subtitle = "No folder has been granted to Shiina yet. " +
                        "Folders are picked and browsed in Files.",
                    first = true, chevron = false,
                )
                else -> loaded.granted.forEachIndexed { idx, row ->
                    ListRow(
                        title = row.name,
                        subtitle = grantedSubtitle(row, onOpenDirectory == null),
                        value = grantedAccessLabel(row),
                        valueTone = if (row.read) ValueTone.Ok else ValueTone.Bad,
                        first = idx == 0,
                        chevron = onOpenDirectory != null,
                        onClick = onOpenDirectory?.let { handler -> { handler(row.uri) } },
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
            "Granted folders are Android's persisted URI permissions for Shiina; " +
                "folders are picked and browsed in Files. App directory sizes are read " +
                "from disk with a capped walk (depth $MAX_WALK_DEPTH, " +
                "$MAX_WALK_ENTRIES entries per directory; “≥” means the cap was hit)." +
                if (onOpenDirectory == null) {
                    " Rows are display-only here until the host wires opening a directory."
                } else {
                    ""
                },
        )
    }
}

/** One live SAF grant, as [FolderAccessPage] reads it plus a probed display name. */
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
    // Same read FolderAccessPage uses (settings/FeaturePages.kt): the SAF
    // persisted URI permissions Android holds for this app, nothing filtered
    // out and nothing invented. Runs on IO from the caller.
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
