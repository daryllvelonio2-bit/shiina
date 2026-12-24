package com.example.shiina.files

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.example.shiina.chat.ConversationStore
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import com.example.shiina.core.cap.sandbox.ShareRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** One real file the library can show. Size/date are always read from disk. */
data class LibraryFile(
    val file: File,
    val name: String,
    val sizeBytes: Long,
    val modifiedMs: Long,
    /** Host-truthful origin, derived from the path mapping in [LibraryScanner]. */
    val source: LibrarySource,
    /** Conversation title/id when the file lives in a conversation workspace. */
    val conversationLabel: String?,
    val kind: ViewerKind,
)

enum class LibrarySource(val label: String) {
    Workspace("Conversation workspace"),
    Downloads("Downloads"),
    Shared("Shared in"),
    Attachment("Attachment on disk"),
}

/** Filters: text query + optional source + optional type. Applied to the real list only. */
data class LibraryFilter(
    val query: String = "",
    val source: LibrarySource? = null,
    val kind: ViewerKind? = null,
)

/** IMP-088: library list order. [applySort] keeps the scan order (newest
 * first) as the default; ties break on lowercased name so equal keys never
 * shuffle between recompositions. */
enum class LibrarySort(val label: String) {
    NewestFirst("Newest first"),
    OldestFirst("Oldest first"),
    NameAZ("Name A–Z"),
    NameZA("Name Z–A"),
    SizeLargest("Size largest"),
    SizeSmallest("Size smallest"),
}

/** IMP-088: pure order for the library list; the source scan/filters are untouched. */
fun applySort(files: List<LibraryFile>, sort: LibrarySort): List<LibraryFile> = when (sort) {
    LibrarySort.NewestFirst -> files.sortedWith(compareByDescending<LibraryFile> { it.modifiedMs }.thenBy { it.name.lowercase() })
    LibrarySort.OldestFirst -> files.sortedWith(compareBy<LibraryFile> { it.modifiedMs }.thenBy { it.name.lowercase() })
    LibrarySort.NameAZ -> files.sortedWith(compareBy<LibraryFile> { it.name.lowercase() }.thenByDescending { it.modifiedMs })
    LibrarySort.NameZA -> files.sortedWith(compareByDescending<LibraryFile> { it.name.lowercase() }.thenByDescending { it.modifiedMs })
    LibrarySort.SizeLargest -> files.sortedWith(compareByDescending<LibraryFile> { it.sizeBytes }.thenBy { it.name.lowercase() })
    LibrarySort.SizeSmallest -> files.sortedWith(compareBy<LibraryFile> { it.sizeBytes }.thenBy { it.name.lowercase() })
}

/** IMP-088: honest refusal reasons for a library rename, checked before any disk write. */
enum class LibraryRenameError(val message: String) {
    Blank("Type a new name first."),
    InvalidName("That name cannot be used. Use a plain file name without / or \\ and control characters."),
    SameName("That is already the file's name."),
    TargetExists("A file with that name already exists in this folder."),
    SourceMissing("That file is no longer there."),
}

/** IMP-088: the trimmed name about to be used, or the reason it cannot be. */
fun libraryRenameName(current: String, requested: String): Pair<String?, LibraryRenameError?> {
    val trimmed = requested.trim()
    if (trimmed.isEmpty()) return null to LibraryRenameError.Blank
    if (!ShareRules.plainName(trimmed) || trimmed != ShareRules.fitName(trimmed)) {
        return null to LibraryRenameError.InvalidName
    }
    if (trimmed == current) return null to LibraryRenameError.SameName
    return trimmed to null
}

/** IMP-088: rename [file] to [requested] in its own folder; never overwrites.
 * Returns the new file, or throws [LibraryRenameException] carrying the reason. */
fun renameLibraryFile(file: File, requested: String): File {
    val (name, error) = libraryRenameName(file.name, requested)
    if (error != null) throw LibraryRenameException(error)
    val clean = name!!
    if (!file.isFile) throw LibraryRenameException(LibraryRenameError.SourceMissing)
    val dest = File(file.parentFile ?: File("."), clean)
    if (dest.exists()) throw LibraryRenameException(LibraryRenameError.TargetExists)
    if (!file.renameTo(dest)) {
        throw LibraryRenameException(LibraryRenameError.TargetExists, IOException("renameTo refused for ${file.name}"))
    }
    return dest
}

/** IMP-088: a library rename refusal; [cause] stays attached for logging. */
class LibraryRenameException(val error: LibraryRenameError, cause: Throwable? = null) :
    IOException(error.message, cause)

object LibraryScanner {
    /** Real conversation workspaces root (SandboxPortImpl's host layout). */
    fun workspacesRoot(context: Context): File = SandboxWorkspaceDirs.workspacesRoot(context)

    /**
     * Enumerates only files that exist on disk:
     * (a) conversation workspaces filesDir/workspaces (recursive),
     * (b) filesDir/downloads and filesDir/shared (recursive) when those dirs exist,
     * (c) attachment names carried by stored Turns (photos/audios/videos
     *     paths) that resolve to a real file inside a workspace.
     * Turn carries no attachment list — attachment names exist only on the
     * composer's pending ChatState, never on disk by name alone.
     */
    fun scan(context: Context): List<LibraryFile> {
        val app = context.applicationContext
        val out = mutableListOf<LibraryFile>()
        val seen = HashSet<String>()
        fun add(f: File, source: LibrarySource, convLabel: String?) {
            if (!f.isFile) return
            val key = f.canonicalPath
            if (!seen.add(key)) return
            val kind = viewerKindFor(f)
            out += LibraryFile(
                file = f,
                name = f.name,
                sizeBytes = f.length(),
                modifiedMs = f.lastModified(),
                source = source,
                conversationLabel = convLabel,
                kind = kind,
            )
        }
        val titles = conversationTitles(app)
        val wsRoot = workspacesRoot(app)
        if (wsRoot.isDirectory) {
            wsRoot.listFiles()?.forEach { convDir ->
                // Branch copies (.branches/<target>/<visitor>) are review
                // staging, not library files; the merged files surface under
                // the owner workspace once merged.
                if (convDir.name == SandboxWorkspaceDirs.BRANCHES_DIR) return@forEach
                if (!convDir.isDirectory) return@forEach
                val wsId = SandboxWorkspaceDirs.workspaceForDirName(convDir.name)
                val label = wsId?.let { titles[it] } ?: convDir.name
                convDir.walkTopDown().forEach { f ->
                    if (f.isFile) {
                        // The terminal log is a record, not a user file.
                        val rel = f.relativeTo(convDir).path.replace(File.separatorChar, '/')
                        if (rel == SandboxWorkspaceDirs.TERMINAL_LOG_REL) return@forEach
                        if (rel.startsWith(".shiina/out-")) return@forEach
                        add(f, LibrarySource.Workspace, label)
                    }
                }
            }
        }
        val downloads = SandboxWorkspaceDirs.downloadsDir(app)
        if (downloads.isDirectory) {
            downloads.walkTopDown().forEach { f -> if (f.isFile) add(f, LibrarySource.Downloads, null) }
        }
        val shared = SandboxWorkspaceDirs.sharedDir(app)
        if (shared.isDirectory) {
            shared.walkTopDown().forEach { f -> if (f.isFile) add(f, LibrarySource.Shared, null) }
        }
        // (c) Media recorded on stored turns, only when the file is really there.
        conversationIds(app).forEach { convId ->
            val wsDir = SandboxWorkspaceDirs.dirFor(app, convId)
            if (!wsDir.isDirectory) return@forEach
            val title = titles[convId]
            for (rel in turnMediaPaths(app, convId)) {
                val f = File(wsDir, rel)
                if (f.isFile) add(f, LibrarySource.Attachment, title)
            }
        }
        return out.sortedByDescending { it.modifiedMs }
    }

    fun applyFilter(files: List<LibraryFile>, filter: LibraryFilter): List<LibraryFile> {
        val q = filter.query.trim().lowercase()
        return files.filter { f ->
            (filter.source == null || f.source == filter.source) &&
                (filter.kind == null || f.kind == filter.kind) &&
                (q.isEmpty() || f.name.lowercase().contains(q) ||
                    (f.conversationLabel?.lowercase()?.contains(q) == true) ||
                    f.source.label.lowercase().contains(q) ||
                    f.kind.name.lowercase().contains(q))
        }
    }

    private fun conversationTitles(app: Context): Map<String, String> = runCatching {
        ConversationStore.of(app).list().associate { it.id to it.title }
    }.getOrDefault(emptyMap())

    private fun conversationIds(app: Context): List<String> = runCatching {
        ConversationStore.of(app).list().map { it.id }
    }.getOrDefault(emptyList())

    private fun turnMediaPaths(app: Context, conversationId: String): List<String> = runCatching {
        val turns = ConversationStore.of(app).turns(conversationId)
        turns.flatMap { t -> t.photos.map { it.path } + t.audios.map { it.path } + t.videos.map { it.path } }
    }.getOrDefault(emptyList())
}

// ---------------------------------------------------------------------------
// P137 — SAF tree browser (DocumentsContract only; no new dependency).
// androidx.documentfile is NOT on the classpath of this build (app deps are
// core-ktx/activity-compose/compose/material3/icons/coroutines/serialization/
// okhttp — documentfile appears in neither build.gradle.kts nor
// libs.versions.toml), so children are walked with
// DocumentsContract.buildChildDocumentsUriUsingTree + a cursor query.
// ---------------------------------------------------------------------------

/** Last-used granted tree URIs, persisted in SharedPreferences. */
object RecentFolders {
    private const val PREFS = "shiina_recent_folders"
    private const val KEY = "tree_uris"

    fun load(context: Context): List<Uri> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return emptyList()
        return raw.lines().mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }
    }

    fun remember(context: Context, uri: Uri) {
        val kept = (listOf(uri) + load(context)).distinct().take(MAX_RECENT)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, kept.joinToString("\n") { it.toString() })
            .apply()
    }

    /** Drops [uri] from the recents (its grant was revoked); other recents stay. */
    fun forget(context: Context, uri: Uri) {
        val kept = load(context).filter { it != uri }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, kept.joinToString("\n") { it.toString() })
            .apply()
    }

    private const val MAX_RECENT = 8
}

data class TreeChild(
    val uri: Uri,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long?,
    val modifiedMs: Long?,
    val mime: String?,
)

/**
 * IMP-121: document (or tree) id a URI points at — the document id itself for
 * document URIs, the tree-root id otherwise. Single source for [TreeBrowser]
 * navigation and [com.example.shiina.pluginsapp.PluginStore] cycle guards.
 * Pure id extraction (no provider calls); null only when the URI carries
 * neither form.
 */
fun treeDocumentIdOf(context: Context, treeUri: Uri): String? =
    (if (DocumentsContract.isDocumentUri(context, treeUri)) {
        runCatching { DocumentsContract.getDocumentId(treeUri) }.getOrNull()
    } else {
        null
    }) ?: runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()

object TreeBrowser {
    /**
     * Children of [treeUri]. For a tree root this is the root's own children;
     * for a document URI inside the tree (what subdirectory taps produce via
     * `buildDocumentUriUsingTree`) it lists that document's children. The
     * original implementation always called `getTreeDocumentId`, so every
     * subfolder re-listed the root — breaking navigation and, via
     * `PluginStore.copyTree`, recursing the root infinitely. Falls back to
     * the tree-document id when the URI isn't a document URI. (IMP-121/IMP-029)
     */
    fun children(context: Context, treeUri: Uri): List<TreeChild> {
        val resolver = context.contentResolver
        val docId = treeDocumentIdOf(context, treeUri)
            ?: DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val out = mutableListOf<TreeChild>()
        runCatching {
            resolver.query(childrenUri, projection, null, null, null)?.use { c ->
                val idAt = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameAt = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeAt = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeAt = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_SIZE)
                val modAt = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                while (c.moveToNext()) {
                    val childId = c.getString(idAt) ?: continue
                    val mime = if (c.isNull(mimeAt)) null else c.getString(mimeAt)
                    out += TreeChild(
                        uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId),
                        name = if (c.isNull(nameAt)) childId.substringAfterLast('/') else c.getString(nameAt) ?: childId,
                        isDirectory = mime == DocumentsContract.Document.MIME_TYPE_DIR,
                        sizeBytes = if (c.isNull(sizeAt)) null else c.getLong(sizeAt),
                        modifiedMs = if (c.isNull(modAt)) null else c.getLong(modAt),
                        mime = mime,
                    )
                }
            }
        }
        return out.sortedWith(compareByDescending<TreeChild> { it.isDirectory }.thenBy { it.name.lowercase() })
    }

    /**
     * Display name of the document [treeUri] points at: the tree root for a
     * tree URI, or that document itself for a document URI inside the tree
     * (breadcrumb segments). Falls back to the trailing document-id segment.
     */
    fun rootName(context: Context, treeUri: Uri): String {
        val docId: String = treeDocumentIdOf(context, treeUri) ?: return treeUri.toString()
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        runCatching {
            context.contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null,
            )?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) return c.getString(0) ?: docId
            }
        }
        return docId.substringAfterLast(':').ifEmpty { docId }
    }

    /**
     * Display name of [uri] as providers expose it (`OpenableColumns`
     * `DISPLAY_NAME`) — the name a non-tree document URI (single-file SAF
     * pick, e.g. a plugin `.zip`) actually carries. Falls back to the last
     * path segment, then null. IMP-121: `importZip` on a non-tree URI must
     * not name the plugin after the whole content URI.
     */
    fun displayNameOf(context: Context, uri: Uri): String? {
        val columns = arrayOf(android.provider.OpenableColumns.DISPLAY_NAME)
        runCatching {
            context.contentResolver.query(uri, columns, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val at = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (at >= 0 && !c.isNull(at)) {
                        val name = c.getString(at)?.trim()?.takeIf { it.isNotEmpty() }
                        if (name != null) return name
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** Persists read (and write, where offered) access for a granted tree. */
    fun takePermission(context: Context, uri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }.recoverCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** Tree URIs Android still holds a persisted read grant for, in grant order. */
    fun grantedTrees(context: Context): List<Uri> = runCatching {
        context.contentResolver.persistedUriPermissions
            .filter { DocumentsContract.isTreeUri(it.uri) && it.isReadPermission }
            .map { it.uri }
    }.getOrDefault(emptyList())

    /** Releases the persisted read/write grant for [uri]; a missing grant is a no-op. */
    fun revokePermission(context: Context, uri: Uri) {
        runCatching {
            val permission = context.contentResolver.persistedUriPermissions
                .firstOrNull { it.uri == uri } ?: return
            val flags = (if (permission.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                (if (permission.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
            if (flags != 0) {
                context.contentResolver.releasePersistableUriPermission(uri, flags)
            }
        }
    }
}

@Composable
fun DeviceFileBrowserRoot(
    treeUri: Uri,
    onBack: () -> Unit,
    onOpenFile: (Uri, String) -> Unit = { _, _ -> },
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    var current by remember(treeUri) { mutableStateOf(treeUri) }
    val trail by produceState<List<Uri>>(listOf(treeUri), current) {
        value = withContext(Dispatchers.IO) {
            val chain = mutableListOf<Uri>()
            var cursor: Uri? = current
            var guard = 0
            while (cursor != null && guard++ < 32) {
                chain += cursor
                val docId = treeDocumentIdOf(context, cursor) ?: break
                val parentId = docId.substringBeforeLast('/', "")
                if (parentId.isEmpty() || parentId == docId) break
                cursor = runCatching {
                    DocumentsContract.buildDocumentUriUsingTree(treeUri, parentId)
                }.getOrNull() ?: break
            }
            chain.reversed()
        }
    }
    val children by produceState<List<TreeChild>?>(null, current) {
        value = withContext(Dispatchers.IO) { runCatching { TreeBrowser.children(context, current) }.getOrNull() }
    }
    // IMP-021: breadcrumb labels resolve off-Main (rootName runs a blocking
    // ContentResolver.query per segment); fall back to the document id until
    // the IO result lands. Keyed by the trail so a folder change re-resolves.
    val trailLabels by produceState<Map<Uri, String>>(emptyMap(), trail) {
        value = withContext(Dispatchers.IO) { trail.associateWith { TreeBrowser.rootName(context, it) } }
    }
    Column(modifier = Modifier.fillMaxSize().background(c.bg).statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.size(40.dp).clickable(onClick = onBack), contentAlignment = Alignment.Center) {
                Icon(ShiinaIcons.ChevronLeft, contentDescription = "Back", tint = c.ink, modifier = Modifier.size(22.dp))
            }
            Text(
                "Folder",
                style = ShiinaType.Title, color = c.ink,
                modifier = Modifier.weight(1f),
            )
        }
        // Breadcrumb trail (real document ids, top = the granted root).
        Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp)) {
            trail.forEachIndexed { i, uri ->
                val label = trailLabels[uri]
                    ?: treeDocumentIdOf(context, uri)
                        ?.substringAfterLast(':')?.ifEmpty { null }
                    ?: uri.toString()
                val isLast = i == trail.lastIndex
                Text(
                    label,
                    style = if (isLast) ShiinaType.Label else ShiinaType.Value,
                    color = if (isLast) c.ink else c.accent,
                    maxLines = 1,
                    modifier = Modifier.clickable(enabled = !isLast) { current = uri }.padding(vertical = 4.dp),
                )
                if (!isLast) Text("  /  ", style = ShiinaType.Value, color = c.ink3, modifier = Modifier.padding(vertical = 4.dp))
            }
        }
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(c.hair))
        val list = children
        when {
            list == null -> Text(
                "Reading folder…", style = ShiinaType.Body, color = c.ink2, modifier = Modifier.padding(20.dp))
            list.isEmpty() -> Text(
                "This folder is empty, or Shiina can no longer read it.",
                style = ShiinaType.Body, color = c.ink2, modifier = Modifier.padding(20.dp))
            else -> LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(list, key = { it.uri.toString() }) { child ->
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .background(c.surface.copy(alpha = 1f))
                            .clickable {
                            if (child.isDirectory) current = child.uri else onOpenFile(child.uri, child.name)
                        }.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FileKindVisual(
                            name = child.name,
                            mime = child.mime,
                            isDirectory = child.isDirectory,
                            uri = child.uri,
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(child.name, style = ShiinaType.Value, color = c.ink, maxLines = 1)
                            val meta = buildList {
                                child.sizeBytes?.let { add(formatBytes(it)) }
                                child.modifiedMs?.let { add(formatModified(it)) }
                                if (child.isDirectory) add("Folder") else child.mime?.let { add(it) }
                            }.joinToString(" · ")
                            if (meta.isNotEmpty()) Text(meta, style = ShiinaType.Caption, color = c.ink3)
                        }
                        if (child.isDirectory) {
                            Icon(ShiinaIcons.ChevronRight, contentDescription = null, tint = c.ink3, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

/** The SAF grant entry: OpenDocumentTree launcher + persisted permission + recent folders. */
@Composable
fun rememberOpenDocumentTreeLauncher(onGranted: (Uri) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            // IMP-021 residual: takePersistableUriPermission + the recents
            // SharedPreferences write ran on Main in this callback. Persist
            // off-Main, then hand the granted uri to the caller.
            scope.launch {
                withContext(Dispatchers.IO) {
                    TreeBrowser.takePermission(context, uri)
                    RecentFolders.remember(context, uri)
                }
                onGranted(uri)
            }
        }
    }
    return remember(launcher) { { launcher.launch(null) } }
}

@Composable
fun RecentFoldersSection(onOpen: (Uri) -> Unit) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val recents by produceState<List<Uri>>(emptyList()) {
        value = withContext(Dispatchers.IO) { RecentFolders.load(context) }
    }
    // IMP-021: recent-folder labels resolve off-Main in one IO batch (each
    // rootName is a blocking ContentResolver.query); fall back to the
    // document id until the IO result lands.
    val recentLabels by produceState<Map<Uri, String>>(emptyMap(), recents) {
        value = withContext(Dispatchers.IO) { recents.associateWith { TreeBrowser.rootName(context, it) } }
    }
    if (recents.isEmpty()) return
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("Recent folders", style = ShiinaType.Label, color = c.ink2)
        Spacer(Modifier.height(6.dp))
        recents.forEach { uri ->
            Row(
                modifier = Modifier.fillMaxWidth()
                    .background(c.surface, RoundedCornerShape(10.dp))
                    .clickable(onClick = { onOpen(uri) })
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(ShiinaIcons.FolderPlus, contentDescription = null, tint = c.ink2, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    recentLabels[uri]
                        ?: treeDocumentIdOf(context, uri)
                            ?.substringAfterLast(':')?.ifEmpty { null }
                        ?: uri.toString(),
                    style = ShiinaType.Value, color = c.ink, maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                Icon(ShiinaIcons.ChevronRight, contentDescription = null, tint = c.ink3, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

internal fun uriToTempFile(context: Context, uri: Uri, name: String): File? {
    val dir = File(context.cacheDir, "uri-view").apply { mkdirs() }
    val safeName = name.substringAfterLast('/').takeIf { it.isNotBlank() } ?: "file"
    val dest = ShareFileExporter.uniqueFile(dir, safeName)
    return runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { out -> input.copyTo(out) }
        } ?: return null
        dest
    }.getOrNull()
}
