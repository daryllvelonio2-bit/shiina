package com.example.shiina.files

import android.net.Uri
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * P136 file library over real on-disk files (see [LibraryScanner]).
 * Batch "Add to chat" hands the selected real files to the host via
 * [onAddToDraft]; the host wires it to ChatState attachments (9 / stream).
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun FileLibraryRoot(
    onBack: () -> Unit,
    onAddToDraft: (List<File>) -> Unit,
    onOpenTerminal: () -> Unit = {},
    // P225: deep-entry from DeviceDirectories — a SAF tree to browse
    // immediately, or an absolute app-directory path to pre-filter by.
    initialTreeUri: Uri? = null,
    initialPath: String? = null,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    var refreshTick by remember { mutableStateOf(0) }
    val files by produceState<List<LibraryFile>>(emptyList(), refreshTick) {
        value = withContext(Dispatchers.IO) { runCatching { LibraryScanner.scan(context) }.getOrDefault(emptyList()) }
    }
    // IMP-088: a rescan is in flight (produceState re-runs on refreshTick);
    // the header Refresh affordance disables so double-taps cannot queue scans.
    var rescanning by remember { mutableStateOf(false) }
    LaunchedEffect(refreshTick) {
        if (refreshTick > 0) {
            rescanning = true
            kotlinx.coroutines.delay(600)
            rescanning = false
        }
    }
    var query by remember { mutableStateOf("") }
    var sourceFilter by remember { mutableStateOf<LibrarySource?>(null) }
    var kindFilter by remember { mutableStateOf<ViewerKind?>(null) }
    // IMP-088: list order (scan order is newest-first = the default); the
    // sort is applied after filtering so query/source/kind narrowing is
    // unchanged, and selection keys stay canonical paths either way.
    var sortOrder by remember { mutableStateOf(LibrarySort.NewestFirst) }
    var sortMenuOpen by remember { mutableStateOf(false) }
    var renamingFile by remember { mutableStateOf<LibraryFile?>(null) }
    var renaming by remember { mutableStateOf(false) }
    val filtered = remember(files, query, sourceFilter, kindFilter, initialPath, sortOrder) {
        val scoped = if (initialPath == null) files else files.filter { f ->
            runCatching { f.file.canonicalPath.startsWith(initialPath) }.getOrDefault(false)
        }
        applySort(LibraryScanner.applyFilter(scoped, LibraryFilter(query, sourceFilter, kindFilter)), sortOrder)
    }
    val selected = remember(files) { mutableStateOf<Set<String>>(emptySet()) }
    var selecting by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var openedFile by remember { mutableStateOf<File?>(null) }
    var browserTree by remember { mutableStateOf(initialTreeUri) }
    var notice by remember { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf(false) }
    var selectionOverflow by remember { mutableStateOf(false) }
    // IMP-172: compress destination choice (folder + progress); the core
    // walk and zip write live in [FileZip].
    var compressBusy by remember { mutableStateOf(false) }
    var compressProgress by remember { mutableStateOf<FileZip.ZipProgress?>(null) }
    var compressDest by remember { mutableStateOf<File?>(null) }
    var compressChoice by remember { mutableStateOf<List<File>?>(null) }
    var folderChoice by remember { mutableStateOf<List<File>>(emptyList()) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val launchTreeFix = scope
    val launchTree = rememberOpenDocumentTreeLauncher { uri -> browserTree = uri }

    LaunchedEffect(notice) {
        if (notice != null) {
            kotlinx.coroutines.delay(4_000)
            notice = null
        }
    }

    if (openedFile != null) {
        FileViewerRoot(openedFile!!) { openedFile = null }
        return
    }
    if (browserTree != null) {
        val tree = browserTree!!
        var tempOpened by remember(tree) { mutableStateOf<File?>(null) }
        if (tempOpened != null) {
            FileViewerRoot(tempOpened!!) { tempOpened = null }
        } else {
            DeviceFileBrowserRoot(
                treeUri = tree,
                onBack = { browserTree = null },
                onOpenFile = { uri, name ->
                    scope.launch {
                        val f = withContext(Dispatchers.IO) { uriToTempFile(context, uri, name) }
                        if (f != null) tempOpened = f else notice = "That file could not be opened."
                    }
                },
            )
        }
        return
    }

    fun toggleSelect(f: LibraryFile) {
        val key = f.file.canonicalPath
        selected.value = if (key in selected.value) selected.value - key else selected.value + key
        selecting = selected.value.isNotEmpty()
    }

    Column(modifier = Modifier.fillMaxSize().background(c.bg).statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.size(40.dp).clickable(onClick = onBack), contentAlignment = Alignment.Center) {
                Icon(ShiinaIcons.ChevronLeft, contentDescription = "Back", tint = c.ink, modifier = Modifier.size(22.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text("Files", style = ShiinaType.Title, color = c.ink)
                Text("${filtered.size} files", style = ShiinaType.Caption, color = c.ink3)
            }
            // IMP-088: sort + manual rescan. Sort is a DropdownMenu over
            // LibrarySort (current order marked with a check); Refresh bumps
            // refreshTick so produceState re-scans LibraryScanner on IO.
            Box {
                Text(
                    "Sort",
                    style = ShiinaType.Label, color = c.accent,
                    modifier = Modifier.clickable { sortMenuOpen = true }
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                )
                DropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                    LibrarySort.entries.forEach { option ->
                        val active = option == sortOrder
                        DropdownMenuItem(
                            text = { Text(option.label, color = if (active) c.accent else c.ink) },
                            leadingIcon = {
                                if (active) Icon(ShiinaIcons.Check, contentDescription = "Current sort", tint = c.accent, modifier = Modifier.size(18.dp))
                            },
                            onClick = {
                                sortOrder = option
                                sortMenuOpen = false
                            },
                        )
                    }
                }
            }
            Text(
                if (rescanning) "Refreshing…" else "Refresh",
                style = ShiinaType.Label, color = if (rescanning) c.ink3 else c.accent,
                modifier = Modifier.clickable(enabled = !rescanning) { refreshTick++ }
                    .padding(horizontal = 10.dp, vertical = 10.dp),
            )
            Text(
                "Folder",
                style = ShiinaType.Label, color = c.accent,
                modifier = Modifier.clickable(onClick = launchTree).padding(horizontal = 10.dp, vertical = 10.dp),
            )
            Text(
                "Terminal",
                style = ShiinaType.Label, color = c.accent,
                modifier = Modifier.clickable(onClick = onOpenTerminal).padding(horizontal = 10.dp, vertical = 10.dp),
            )
        }
        Box(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
                .background(c.surface, RoundedCornerShape(12.dp))
                .border(1.dp, c.hair, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 12.dp),
        ) {
            BasicTextField(
                cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
                value = query,
                onValueChange = { query = it },
                textStyle = ShiinaType.Value.copy(color = c.ink),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(ShiinaIcons.Search, contentDescription = null, tint = c.ink3, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        if (query.isEmpty()) {
                            Text("Search files", style = ShiinaType.Value, color = c.ink3)
                        }
                        inner()
                    }
                },
            )
        }
        // One search-first chip row (#18): sources and kinds present in the
        // scanned list share a single horizontally scrollable row, so
        // narrowing is one row of filters instead of two stacked rows.
        // Both filters still apply together via LibraryFilter.
        Row(
            modifier = Modifier.fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val sources = remember(files) { files.map { it.source }.distinct() }
            sources.forEach { src ->
                val active = sourceFilter == src
                Text(
                    src.label,
                    style = ShiinaType.Caption.copy(color = if (active) c.onAccent else c.ink2),
                    modifier = Modifier
                        .background(if (active) c.accent else c.fill, RoundedCornerShape(999.dp))
                        .clickable { sourceFilter = if (active) null else src }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
            val kinds = remember(files) { files.map { it.kind }.distinct() }
            kinds.forEach { k ->
                val active = kindFilter == k
                Text(
                    k.name.lowercase(),
                    style = ShiinaType.Caption.copy(color = if (active) c.onAccent else c.ink2),
                    modifier = Modifier
                        .background(if (active) c.accent else c.fill, RoundedCornerShape(999.dp))
                        .clickable { kindFilter = if (active) null else k }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
        RecentFoldersSection { uri -> browserTree = uri }
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(c.hair))
        if (notice != null) {
            Text(
                notice!!, style = ShiinaType.Caption, color = c.warn,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
        if (filtered.isEmpty()) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(
                    if (files.isEmpty()) "No files yet." else "No files match.",
                    style = ShiinaType.Body, color = c.ink2,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Conversation files, downloads and shared-in files appear here once they exist on this device.",
                    style = ShiinaType.Caption, color = c.ink3,
                )
            }
        } else {
            LazyColumn(modifier = Modifier.weight(1f)) {
                items(filtered, key = { it.file.canonicalPath }) { f ->
                    val isSel = f.file.canonicalPath in selected.value
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            // Opaque row surface: c.bg can be transparent (custom wallpaper).
                            .background(if (isSel) c.accentSoft else c.surface.copy(alpha = 1f))
                            .combinedClickable(
                                onClick = {
                                    if (selecting) toggleSelect(f) else openedFile = f.file
                                },
                                onLongClick = { toggleSelect(f) },
                            )
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (selecting) {
                            Box(
                                modifier = Modifier.size(22.dp)
                                    .border(1.5.dp, if (isSel) c.accent else c.ink3, RoundedCornerShape(6.dp))
                                    .background(if (isSel) c.accent else androidx.compose.ui.graphics.Color.Transparent, RoundedCornerShape(6.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (isSel) Icon(ShiinaIcons.Check, contentDescription = "Selected", tint = c.onAccent, modifier = Modifier.size(14.dp))
                            }
                            Spacer(Modifier.width(12.dp))
                        } else {
                            FileKindVisual(name = f.name, file = f.file)
                            Spacer(Modifier.width(12.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(f.name, style = ShiinaType.Value, color = c.ink, maxLines = 1)
                            val sub = buildList {
                                add(formatBytes(f.sizeBytes))
                                add(formatModified(f.modifiedMs))
                                add(f.source.label)
                                f.conversationLabel?.let { add(it) }
                            }.joinToString(" · ")
                            Text(sub, style = ShiinaType.Caption, color = c.ink3, maxLines = 1)
                        }
                    }
                }
            }
        }
        if (selecting && selected.value.isNotEmpty()) {
            val chosen = files.filter { it.file.canonicalPath in selected.value }
            Row(
                modifier = Modifier.fillMaxWidth().background(c.surface)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${chosen.size} selected",
                    style = ShiinaType.Label, color = c.ink2,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "Add to chat",
                    style = ShiinaType.Label, color = c.accent,
                    modifier = Modifier.clickable {
                        if (chosen.size > ShareInHandler.MAX_FILES) {
                            notice = "Pick at most ${ShareInHandler.MAX_FILES} files to add to a message."
                        } else {
                            onAddToDraft(chosen.map { it.file })
                            selected.value = emptySet()
                            selecting = false
                            onBack()
                        }
                    }.padding(horizontal = 10.dp, vertical = 8.dp),
                )
                Text(
                    if (exporting) "Exporting…" else "Export",
                    style = ShiinaType.Label, color = c.accent,
                    modifier = Modifier.clickable(enabled = !exporting) {
                        exporting = true
                        scope.launch {
                            // IMP-088/#18: loop every selected file instead of
                            // dropping 2..N. Each file keeps its image/gallery
                            // vs downloads routing; failures name the file.
                            if (chosen.isEmpty()) {
                                notice = "No file selected."
                            } else {
                                var done = 0
                                var failedName: String? = null
                                var failedMsg: String? = null
                                var lastSavedAs: String? = null
                                for (f in chosen) {
                                    val result = runCatching {
                                        if (ShareFileExporter.isImage(f.file.name)) {
                                            ShareFileExporter.exportToGallery(context, f.file, f.file.name)
                                        } else {
                                            ShareFileExporter.exportToDownloads(context, f.file, f.file.name)
                                        }
                                    }
                                    if (result.isSuccess) {
                                        done++
                                        lastSavedAs = result.getOrNull()?.savedAs
                                    } else if (failedName == null) {
                                        failedName = f.file.name
                                        failedMsg = result.exceptionOrNull()?.message ?: "unknown error"
                                    }
                                }
                                notice = when {
                                    failedName == null && chosen.size == 1 ->
                                        "Saved to ${lastSavedAs ?: "Downloads"}."
                                    failedName == null ->
                                        "Exported $done of ${chosen.size} files."
                                    done == 0 ->
                                        "Export failed: $failedName — $failedMsg"
                                    else ->
                                        "Exported $done of ${chosen.size} files. $failedName failed: $failedMsg"
                                }
                                if (done > 0) refreshTick++
                            }
                            exporting = false
                        }
                    }.padding(horizontal = 10.dp, vertical = 8.dp),
                )
                Text(
                    "Share",
                    style = ShiinaType.Label, color = c.accent,
                    modifier = Modifier.clickable {
                        // IMP-088/#18: share every selected file, not only the
                        // first. Single file keeps the existing ACTION_SEND
                        // intent; multiple files share one chooser over all
                        // of them (uniform MIME, or */* when mixed).
                        val intent = when {
                            chosen.isEmpty() -> null
                            chosen.size == 1 -> ShareFileExporter.shareIntent(context, chosen.first().file)
                            else -> ShareFileExporter.shareMultipleIntent(context, chosen.map { it.file })
                        }
                        if (intent != null) context.startActivity(intent)
                        else notice = "Sharing is not available on this build."
                    }.padding(horizontal = 10.dp, vertical = 8.dp),
                )
                // IMP-172: compress the selection to a .zip; the destination
                // folder is picked in a dialog (first file's folder, other
                // parents, or downloads) and progress is reported per file.
                if (compressBusy) {
                    val p = compressProgress
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        LinearProgressIndicator(
                            progress = {
                                if (p != null && p.total > 0) p.done.toFloat() / p.total else 0f
                            },
                            color = c.accent,
                            trackColor = c.fill,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (p != null) {
                            Text(
                                "Compressing ${p.done}/${p.total}: ${p.name}",
                                style = ShiinaType.Caption, color = c.ink2,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
                Text(
                    if (compressBusy) "Compressing…" else "Compress",
                    style = ShiinaType.Label, color = c.accent,
                    modifier = Modifier.clickable(enabled = !exporting && !compressBusy) {
                        if (chosen.isEmpty()) {
                            notice = "Select files to compress."
                        } else {
                            folderChoice = FileZip.destinationFolders(
                                zip = null,
                                selections = chosen.map { it.file },
                                downloadsDir = SandboxWorkspaceDirs.downloadsDir(context),
                            )
                            compressDest = chosen.first().file.parentFile ?: context.cacheDir
                            compressChoice = chosen.map { it.file }
                        }
                    }.padding(horizontal = 10.dp, vertical = 8.dp),
                )
                // #18: Delete demoted out of the primary selection row into
                // the "•••" overflow; the explicit delete confirmation below
                // is unchanged.
                Box {
                    Box(
                        modifier = Modifier.size(40.dp).clickable { selectionOverflow = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(ShiinaIcons.MoreDots, contentDescription = "More selection actions", tint = c.ink2, modifier = Modifier.size(22.dp))
                    }
                    DropdownMenu(expanded = selectionOverflow, onDismissRequest = { selectionOverflow = false }) {
                        if (chosen.size == 1) {
                            DropdownMenuItem(
                                text = { Text("Rename") },
                                leadingIcon = { Icon(ShiinaIcons.Pencil, contentDescription = null, tint = c.ink2, modifier = Modifier.size(20.dp)) },
                                onClick = {
                                    selectionOverflow = false
                                    renamingFile = chosen.first()
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Delete ${chosen.size} file(s)", color = c.bad) },
                            onClick = {
                                selectionOverflow = false
                                confirmDelete = true
                            },
                        )
                    }
                }
            }
        }
    }

    // IMP-088: rename one selected file in its own folder (never
    // overwrites). The write runs on IO via renameLibraryFile; on success
    // the rescan picks up the new name and the selection is cleared.
    renamingFile?.let { target ->
        RenameFileDialog(
            initial = target.name,
            busy = renaming,
            onDismiss = { if (!renaming) renamingFile = null },
            onConfirm = { requested ->
                renaming = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { renameLibraryFile(target.file, requested) }
                    }
                    renaming = false
                    renamingFile = null
                    result.fold(
                        onSuccess = { renamed ->
                            selected.value = emptySet()
                            selecting = false
                            refreshTick++
                            notice = "Renamed to ${renamed.name}."
                        },
                        onFailure = { e ->
                            notice = if (e is LibraryRenameException) e.error.message
                                else "Rename failed: ${e.message ?: e.javaClass.simpleName}"
                        },
                    )
                }
            },
        )
    }

    if (confirmDelete) {
        val chosen = files.filter { it.file.canonicalPath in selected.value }
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${chosen.size} file(s)?") },
            text = { Text("These files are deleted from this device. This cannot be undone.") },
            confirmButton = {
                Text(
                    "Delete",
                    color = c.bad,
                    modifier = Modifier.clickable {
                        confirmDelete = false
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                chosen.forEach { runCatching { it.file.delete() } }
                            }
                            selected.value = emptySet()
                            selecting = false
                            refreshTick++
                            notice = "Deleted ${chosen.size} file(s)."
                        }
                    }.padding(12.dp),
                )
            },
            dismissButton = {
                Text(
                    "Cancel", color = c.ink2,
                    modifier = Modifier.clickable { confirmDelete = false }.padding(12.dp),
                )
            },
        )
    }

    // IMP-172: pick where the .zip lands, then compress with progress.
    val pendingCompress = compressChoice
    if (pendingCompress != null) {
        val dest = compressDest ?: pendingCompress.firstOrNull()?.parentFile ?: context.cacheDir
        AlertDialog(
            onDismissRequest = { if (!compressBusy) compressChoice = null },
            title = { Text("Compress to .zip") },
            text = {
                Column {
                    Text(
                        "Save the archive in:",
                        style = ShiinaType.Body, color = c.ink2,
                    )
                    Spacer(Modifier.height(8.dp))
                    folderChoice.forEach { dir ->
                        val picked = dir.absolutePath == dest.absolutePath
                        Text(
                            FileZip.folderLabel(dir) + if (picked) "  ✓" else "",
                            style = ShiinaType.Value,
                            color = if (picked) c.accent else c.ink,
                            modifier = Modifier.clickable(enabled = !compressBusy) { compressDest = dir }
                                .padding(vertical = 8.dp),
                        )
                    }
                    if (compressBusy) {
                        val p = compressProgress
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = {
                                if (p != null && p.total > 0) p.done.toFloat() / p.total else 0f
                            },
                            color = c.accent,
                            trackColor = c.fill,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (p != null) {
                            Text(
                                "${p.done}/${p.total}: ${p.name}",
                                style = ShiinaType.Caption, color = c.ink2,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Text(
                    if (compressBusy) "Compressing…" else "Compress",
                    style = ShiinaType.Label, color = c.accent,
                    modifier = Modifier.clickable(enabled = !compressBusy) {
                        compressBusy = true
                        compressProgress = null
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching {
                                    FileZip.compressToZip(pendingCompress, dest) { p ->
                                        compressProgress = p
                                    }
                                }
                            }
                            compressBusy = false
                            compressChoice = null
                            compressProgress = null
                            result.fold(
                                onSuccess = { zip ->
                                    notice = "Compressed to ${zip.name}."
                                    selected.value = emptySet()
                                    selecting = false
                                    refreshTick++
                                },
                                onFailure = { e ->
                                    notice = "Compress failed: ${e.message ?: e.javaClass.simpleName}"
                                },
                            )
                        }
                    }.padding(12.dp),
                )
            },
            dismissButton = {
                Text(
                    "Cancel", color = c.ink2,
                    modifier = Modifier.clickable(enabled = !compressBusy) { compressChoice = null }
                        .padding(12.dp),
                )
            },
        )
    }
}

/** IMP-088: rename-name entry; blank/unchanged saves are refused, field takes focus on open. */
@Composable
private fun RenameFileDialog(
    initial: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember(initial) { mutableStateOf(initial) }
    val c = LocalShiinaColors.current
    val nameFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { nameFocus.requestFocus() }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Rename file") },
        text = {
            BasicTextField(
                cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
                value = name, onValueChange = { name = it }, singleLine = true,
                modifier = Modifier.fillMaxWidth().focusRequester(nameFocus),
                textStyle = ShiinaType.Body.copy(color = c.ink),
                decorationBox = { inner ->
                    Box {
                        if (name.isEmpty()) Text("New name", color = c.ink3, style = ShiinaType.Body)
                        inner()
                    }
                },
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name.trim()) },
                enabled = !busy && libraryRenameName(initial, name).second == null,
            ) { Text(if (busy) "Renaming…" else "Rename") }
        },
        dismissButton = {
            TextButton(onClick = { if (!busy) onDismiss() }, enabled = !busy) { Text("Cancel") }
        },
    )
}
