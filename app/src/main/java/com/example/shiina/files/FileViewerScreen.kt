package com.example.shiina.files

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.webkit.MimeTypeMap
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.shiina.chat.MarkdownText
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** There is no second activity: the viewer is this full-screen Compose overlay. */
enum class ViewerKind { Markdown, Text, Html, Pdf, Image, Unsupported }

private val TEXT_EXTS = setOf("txt", "log", "json", "csv", "xml", "yaml", "yml", "kt", "java", "py", "js", "ts", "sh", "conf", "ini", "sql", "toml", "cfg", "kts", "mjs", "tsx", "bash", "css", "properties", "text")
private val IMAGE_EXTS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")

fun viewerKindFor(file: File): ViewerKind {
    val ext = file.name.substringAfterLast('.', "").lowercase()
    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext).orEmpty()
    return viewerKindFor(ext, mime)
}

/** Pure routing core (extension/mime only) so JVM tests need no Android APIs. */
fun viewerKindFor(ext: String, mime: String): ViewerKind = when {
    ext == "md" || ext == "markdown" || mime == "text/markdown" -> ViewerKind.Markdown
    ext == "html" || ext == "htm" || mime == "text/html" -> ViewerKind.Html
    ext == "pdf" || mime == "application/pdf" -> ViewerKind.Pdf
    ext in IMAGE_EXTS || mime.startsWith("image/") -> ViewerKind.Image
    ext in TEXT_EXTS || mime.startsWith("text/") ||
        mime in setOf("application/json", "application/xml") -> ViewerKind.Text
    else -> ViewerKind.Unsupported
}

/**
 * What a file row should show: the real picture for images, otherwise a
 * type-specific glyph instead of one universal document icon. Pure
 * (name/extension + optional mime only, no Android APIs) so it is JVM
 * testable; viewer routing above stays the authority for opening files.
 */
enum class FileDisplayKind { Folder, Image, Video, Audio, Pdf, Markdown, Html, Code, Text, Archive, Data, Generic }

private val DISPLAY_IMAGE_EXTS = IMAGE_EXTS + setOf("avif", "heic", "heif", "ico", "svg", "tif", "tiff")
private val VIDEO_EXTS = setOf("mp4", "m4v", "mkv", "webm", "mov", "avi", "3gp", "mpg", "mpeg", "wmv", "flv")
private val AUDIO_EXTS = setOf("mp3", "wav", "ogg", "oga", "m4a", "flac", "aac", "opus", "mid", "midi", "wma", "aif", "aiff")
private val ARCHIVE_EXTS = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "zst", "jar", "war", "ear", "apk", "aab")
private val ARCHIVE_MIMES = setOf(
    "application/zip", "application/x-zip-compressed", "application/x-tar", "application/gzip",
    "application/x-7z-compressed", "application/vnd.android.package-archive",
)
private val CODE_EXTS = setOf(
    "kt", "kts", "java", "py", "js", "mjs", "jsx", "ts", "tsx", "c", "h", "cpp", "hpp", "cc", "cs",
    "go", "rs", "rb", "php", "pl", "swift", "scala", "sh", "bash", "zsh", "fish", "sql", "css",
    "scss", "less", "vue", "hs", "lua", "r", "jl", "dart", "ex", "exs", "erl", "clj", "groovy",
)
private val DATA_EXTS = setOf(
    "json", "jsonl", "xml", "yaml", "yml", "toml", "ini", "cfg", "conf", "properties", "csv",
    "tsv", "xls", "xlsx", "ods",
)
private val DATA_MIMES = setOf(
    "application/json", "application/xml", "application/yaml", "application/x-yaml", "text/csv",
)
private val TEXT_DISPLAY_EXTS = setOf("txt", "log", "text", "rtf")

fun fileDisplayKindFor(name: String, mime: String? = null, isDirectory: Boolean = false): FileDisplayKind {
    if (isDirectory) return FileDisplayKind.Folder
    val m = mime?.lowercase()?.substringBefore(';')?.trim().orEmpty()
    val leaf = name.substringAfterLast('/').substringAfterLast('\\')
    val ext = if (!leaf.contains('.') || (leaf.startsWith(".") && leaf.count { it == '.' } == 1)) {
        ""
    } else {
        leaf.substringAfterLast('.').lowercase()
    }
    return when {
        m.startsWith("image/") || ext in DISPLAY_IMAGE_EXTS -> FileDisplayKind.Image
        m.startsWith("video/") || ext in VIDEO_EXTS -> FileDisplayKind.Video
        m.startsWith("audio/") || ext in AUDIO_EXTS -> FileDisplayKind.Audio
        m == "application/pdf" || ext == "pdf" -> FileDisplayKind.Pdf
        ext == "md" || ext == "markdown" || m == "text/markdown" -> FileDisplayKind.Markdown
        ext == "html" || ext == "htm" || m == "text/html" || m == "application/xhtml+xml" -> FileDisplayKind.Html
        ext in ARCHIVE_EXTS || m in ARCHIVE_MIMES -> FileDisplayKind.Archive
        ext in CODE_EXTS -> FileDisplayKind.Code
        ext in DATA_EXTS || m in DATA_MIMES -> FileDisplayKind.Data
        m.startsWith("text/") || ext in TEXT_DISPLAY_EXTS -> FileDisplayKind.Text
        else -> FileDisplayKind.Generic
    }
}

private fun thumbnailSampleSize(width: Int, height: Int, targetPx: Int): Int {
    var sample = 1
    while (width / (sample * 2) >= targetPx && height / (sample * 2) >= targetPx) sample *= 2
    return sample
}

/** Plain mutable slot for the HtmlViewer WebView handle (no snapshot state). */
private class WebViewHolder {
    var value: WebView? = null
}

/** Downsampled first-frame decode of a local image file; null on any failure. */
internal fun decodeFileThumbnail(file: File, targetPx: Int = 192): Bitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
    val sample = thumbnailSampleSize(bounds.outWidth, bounds.outHeight, targetPx)
    BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
}.getOrNull()

/** Downsampled first-frame decode of a SAF/content image; null on any failure. */
internal fun decodeUriThumbnail(context: Context, uri: Uri, targetPx: Int = 192): Bitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
    val sample = thumbnailSampleSize(bounds.outWidth, bounds.outHeight, targetPx)
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
}.getOrNull()

// IMP-021: process-wide decoded-thumbnail cache for file rows. Scrolling an
// image row off-screen and back used to re-decode its file from scratch
// (produceState re-ran on every re-entry). Keyed by the same stable key
// FileKindVisual already computes (path+mtime+length for files, uri string
// for SAF/content) so a changed file decodes fresh, never serves stale.
// Bounded like AttachmentThumbCache/SourceThumbCache: 1/8 heap clamped to
// 4-16 MB, memory-only. Lazy so JVM unit tests never touch the
// android.util.LruCache stub. Decode failures ("misses") are not stored
// here (LruCache rejects nulls); they retry only when the key changes.
internal object FileThumbCache {
    private val maxBytes = (Runtime.getRuntime().maxMemory() / 8).toInt()
        .coerceIn(4 * 1024 * 1024, 16 * 1024 * 1024)
    private val cache: android.util.LruCache<String, Bitmap> by lazy {
        object : android.util.LruCache<String, Bitmap>(maxBytes) {
            override fun sizeOf(key: String, value: Bitmap): Int =
                maxOf(1, value.width * value.height * 4)
        }
    }

    fun get(key: String): Bitmap? = cache.get(key)

    fun put(key: String, value: Bitmap) {
        cache.put(key, value)
    }
}

/**
 * Leading visual for a file row: a real downsampled thumbnail for images
 * (image glyph while loading or on decode failure), a type-specific glyph
 * otherwise. [file] is for on-disk files, [uri] for SAF/content files.
 */
@Composable
fun FileKindVisual(
    name: String,
    mime: String? = null,
    isDirectory: Boolean = false,
    file: File? = null,
    uri: Uri? = null,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val kind = remember(name, mime, isDirectory) { fileDisplayKindFor(name, mime, isDirectory) }
    // IMP-021 residual: the row must not stat the file (lastModified/length)
    // on Main — that ran per visible row on every recomposition once the
    // cache seeded synchronously. The key is still path+mtime+length for
    // files (a changed file decodes fresh, never serves stale); it is now
    // computed inside the same off-Main decode below, and the synchronous
    // seed reads the plain-path key. SAF rows keep the (content-addressed)
    // uri string as their key.
    val pathKey = file?.absolutePath
    val thumbKey = pathKey ?: uri?.toString()
    // IMP-021: seed from the process-wide LruCache so a cache hit shows the
    // thumbnail synchronously with no decode; only a miss decodes (off-Main).
    val thumb by produceState<Bitmap?>(thumbKey?.let { FileThumbCache.get(it) }, kind, thumbKey) {
        if (kind != FileDisplayKind.Image || thumbKey == null) {
            value = null
        } else {
            val decoded = withContext(Dispatchers.IO) {
                // Stat + key + decode all off-Main: the cache key carries
                // mtime+length, so a file changed since it was cached
                // decodes fresh instead of serving the stale bitmap.
                val key = file?.let { "${it.absolutePath}:${it.lastModified()}:${it.length()}" }
                val cached = if (file != null) FileThumbCache.get(key!!) else FileThumbCache.get(thumbKey)
                cached ?: when {
                    file != null -> decodeFileThumbnail(file)
                    uri != null -> decodeUriThumbnail(context, uri)
                    else -> null
                }?.also { decodedBmp -> FileThumbCache.put(key ?: thumbKey, decodedBmp) }
            }
            value = decoded
        }
    }
    val (icon, tint) = when (kind) {
        FileDisplayKind.Folder -> ShiinaIcons.Folder to c.accent
        FileDisplayKind.Image -> ShiinaIcons.Image to c.accent
        FileDisplayKind.Video -> ShiinaIcons.Video to c.accent
        FileDisplayKind.Audio -> ShiinaIcons.Audio to c.warn
        FileDisplayKind.Pdf -> ShiinaIcons.Doc to c.bad
        FileDisplayKind.Markdown -> ShiinaIcons.Book to c.ink2
        FileDisplayKind.Html -> ShiinaIcons.Globe to c.ink2
        FileDisplayKind.Code -> ShiinaIcons.Code to c.ink2
        FileDisplayKind.Text -> ShiinaIcons.Doc to c.ink2
        FileDisplayKind.Archive -> ShiinaIcons.Cube to c.ink2
        FileDisplayKind.Data -> ShiinaIcons.Data to c.accent
        FileDisplayKind.Generic -> ShiinaIcons.Doc to c.ink2
    }
    Box(
        modifier = Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)).background(c.fill),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = thumb
        if (kind == FileDisplayKind.Image && bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
        }
    }
}

internal fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
    else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
}

internal fun formatModified(ms: Long): String =
    if (ms <= 0L) "—" else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(ms))

/**
 * Reads at most [capBytes] of a real file; returns (bytes, totalBytes, truncated).
 * The one capped reader shared by the text/markdown and HTML viewers.
 */
private suspend fun readBytesCapped(file: File, capBytes: Long): Triple<ByteArray, Long, Boolean> =
    withContext(Dispatchers.IO) {
        val total = file.length()
        val bytes = file.inputStream().use { input ->
            val buf = ByteArray(minOf(capBytes, Int.MAX_VALUE.toLong()).toInt().coerceAtLeast(0))
            var off = 0
            while (off < buf.size) {
                val n = input.read(buf, off, buf.size - off)
                if (n < 0) break
                off += n
            }
            if (off < buf.size) buf.copyOf(off) else buf
        }
        Triple(bytes, total, total > bytes.size)
    }

private const val TEXT_CAP_BYTES = 2L * 1024 * 1024
private const val HTML_CAP_BYTES = 4L * 1024 * 1024

/**
 * Full-screen file viewer overlay (P140). Renders the real file: Markdown via
 * chat's MarkdownText, text plain, HTML via WebView (real find-in-page),
 * PDF via PdfRenderer page bitmaps, images via BitmapFactory. Anything else
 * says so honestly and offers Share / Open-with. Zoom (pinch or buttons)
 * applies to image and PDF; find applies to text/markdown/HTML.
 */
@Composable
fun FileViewerRoot(file: File, onBack: () -> Unit) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val kind = remember(file.absolutePath) { viewerKindFor(file) }
    Column(modifier = Modifier.fillMaxSize().background(c.bg).statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(40.dp).clickable(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Icon(ShiinaIcons.ChevronLeft, contentDescription = "Back", tint = c.ink, modifier = Modifier.size(22.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(file.name, style = ShiinaType.Title, color = c.ink, maxLines = 1)
                Text(
                    "${formatBytes(file.length())} · ${formatModified(file.lastModified())}",
                    style = ShiinaType.Caption, color = c.ink3,
                )
            }
            val share = remember(file.absolutePath) { ShareFileExporter.shareIntent(context, file) }
            if (share != null) {
                Box(
                    modifier = Modifier.size(40.dp).clickable { context.startActivity(share) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(ShiinaIcons.Share, contentDescription = "Share", tint = c.ink, modifier = Modifier.size(20.dp))
                }
            }
            val open = remember(file.absolutePath) { ShareFileExporter.openIntent(context, file) }
            if (open != null) {
                Text(
                    "Open with",
                    style = ShiinaType.Label, color = c.accent,
                    modifier = Modifier.clickable { context.startActivity(open) }.padding(horizontal = 10.dp, vertical = 10.dp),
                )
            }
        }
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(c.hair))
        if (!file.isFile) {
            Text(
                "This file is no longer there.",
                style = ShiinaType.Body, color = c.ink2,
                modifier = Modifier.padding(20.dp),
            )
            return@Column
        }
        // IMP-172: archives get an Inspect / Extract surface instead of the
        // unsupported-type dead end; everything else keeps its viewer.
        if (FileZip.isZipFile(file)) {
            ZipViewer(file, context)
            return@Column
        }
        when (kind) {
            ViewerKind.Markdown, ViewerKind.Text -> TextViewer(file, markdown = kind == ViewerKind.Markdown)
            ViewerKind.Html -> HtmlViewer(file)
            ViewerKind.Pdf -> PdfViewer(file)
            ViewerKind.Image -> ImageViewer(file)
            ViewerKind.Unsupported -> Column(modifier = Modifier.padding(20.dp)) {
                Text(
                    "No viewer for this type on this device.",
                    style = ShiinaType.Body, color = c.ink2,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "You can still share it or open it in another app.",
                    style = ShiinaType.Caption, color = c.ink3,
                )
            }
        }
    }
}

@Composable
private fun FindBar(
    query: String,
    onQuery: (String) -> Unit,
    countLabel: String,
    onPrev: () -> Unit,
    onNext: () -> Unit,
) {
    val c = LocalShiinaColors.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.weight(1f).background(c.fill, RoundedCornerShape(10.dp))
                .padding(horizontal = 4.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            androidx.compose.foundation.text.BasicTextField(
                cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
                value = query,
                onValueChange = onQuery,
                textStyle = ShiinaType.Value.copy(color = c.ink),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp),
                decorationBox = { inner ->
                    if (query.isEmpty()) {
                        Text("Find in file", style = ShiinaType.Value, color = c.ink3)
                    }
                    inner()
                },
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(countLabel, style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.width(64.dp))
        Text(
            "‹", style = ShiinaType.Title, color = c.ink,
            modifier = Modifier.clickable(onClick = onPrev).padding(horizontal = 8.dp, vertical = 6.dp),
        )
        Text(
            "›", style = ShiinaType.Title, color = c.ink,
            modifier = Modifier.clickable(onClick = onNext).padding(horizontal = 8.dp, vertical = 6.dp),
        )
    }
}

/**
 * IMP-172 zip surface: entry list (inspect) plus Extract, which lets the
 * user pick the destination folder (archive folder, a new folder named for
 * the archive beside it, or downloads) and reports progress, the real file
 * count, skipped unsafe entries, and the first error.
 */
@Composable
private fun ZipViewer(file: File, context: Context) {
    val c = LocalShiinaColors.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var entries by remember(file.absolutePath) { mutableStateOf<List<Pair<String, Long>>?>(null) }
    var status by remember(file.absolutePath) { mutableStateOf<String?>(null) }
    var busy by remember(file.absolutePath) { mutableStateOf(false) }
    var progress by remember(file.absolutePath) { mutableStateOf<FileZip.ZipProgress?>(null) }
    var showExtract by remember(file.absolutePath) { mutableStateOf(false) }
    var extractParent by remember(file.absolutePath) {
        mutableStateOf<File?>(file.parentFile)
    }
    var extractChildName by remember(file.absolutePath) {
        mutableStateOf(
            file.name.removeSuffix(".zip").removeSuffix(".ZIP")
                .ifBlank { "extracted" },
        )
    }
    val parents = remember(file.absolutePath, context) {
        FileZip.destinationFolders(
            zip = file,
            selections = emptyList(),
            downloadsDir = SandboxWorkspaceDirs.downloadsDir(context),
        )
    }
    LaunchedEffect(file.absolutePath) {
        entries = withContext(Dispatchers.IO) {
            runCatching { FileZip.inspectZip(file) }.getOrDefault(emptyList())
        }
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                when {
                    entries == null -> "Inspecting archive…"
                    busy -> "Extracting…"
                    else -> "${entries!!.size} entries"
                },
                style = ShiinaType.Label, color = c.ink2,
                modifier = Modifier.weight(1f),
            )
            Text(
                "Extract",
                style = ShiinaType.Label, color = c.accent,
                modifier = Modifier.clickable(enabled = !busy) { showExtract = true }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
        if (busy) {
            val p = progress
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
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
        if (status != null) {
            Text(
                status!!, style = ShiinaType.Caption, color = c.ink2,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(c.hair))
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            val list = entries
            if (list == null) {
                Text("Reading…", style = ShiinaType.Body, color = c.ink2)
            } else if (list.isEmpty()) {
                Text("This archive has no entries.", style = ShiinaType.Body, color = c.ink2)
            } else {
                list.forEach { (name, size) ->
                    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text(name, style = ShiinaType.Value, color = c.ink, modifier = Modifier.weight(1f))
                        if (!name.endsWith("/")) {
                            Text(formatBytes(size), style = ShiinaType.Caption, color = c.ink3)
                        }
                    }
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    if (showExtract) {
        val parent = extractParent ?: file.parentFile ?: context.cacheDir
        val named = FileZip.childFolder(parent, extractChildName)
        val dest = named ?: File(parent, "extracted")
        AlertDialog(
            onDismissRequest = { if (!busy) showExtract = false },
            title = { Text("Extract archive") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text("Extract into:", style = ShiinaType.Body, color = c.ink2)
                    Spacer(Modifier.height(8.dp))
                    parents.forEach { dir ->
                        val picked = dir.absolutePath == parent.absolutePath
                        Text(
                            FileZip.folderLabel(dir) + if (picked) "  ✓" else "",
                            style = ShiinaType.Value,
                            color = if (picked) c.accent else c.ink,
                            modifier = Modifier.clickable(enabled = !busy) { extractParent = dir }
                                .padding(vertical = 8.dp),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "New folder (blank = parent):",
                        style = ShiinaType.Caption, color = c.ink2,
                    )
                    Spacer(Modifier.height(4.dp))
                    BasicTextField(
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
                        value = extractChildName,
                        onValueChange = { extractChildName = it },
                        textStyle = ShiinaType.Value.copy(color = c.ink),
                        singleLine = true,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                            .background(c.fill, RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                    )
                    if (extractChildName.isNotBlank() && named == null) {
                        Text(
                            "That name cannot be used inside the chosen folder.",
                            style = ShiinaType.Caption, color = c.bad,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    if (busy) {
                        val p = progress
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
                    if (busy) "Extracting…" else "Extract",
                    style = ShiinaType.Label, color = c.accent,
                    modifier = Modifier.clickable(enabled = !busy &&
                        (extractChildName.isBlank() || named != null)) {
                        busy = true
                        progress = null
                        showExtract = false
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching {
                                    FileZip.extractZipDetailed(file, dest) { p ->
                                        progress = p
                                    }
                                }
                            }
                            busy = false
                            progress = null
                            status = result.fold(
                                onSuccess = { r ->
                                    val skipNote = if (r.skipped > 0) {
                                        " ${r.skipped} unsafe entr${if (r.skipped == 1) "y" else "ies"} skipped."
                                    } else {
                                        ""
                                    }
                                    "Extracted ${r.files} file(s) into ${dest.name}.$skipNote"
                                },
                                onFailure = {
                                    "Extract failed: ${it.message ?: it.javaClass.simpleName}"
                                },
                            )
                        }
                    }.padding(12.dp),
                )
            },
            dismissButton = {
                Text(
                    "Cancel", color = c.ink2,
                    modifier = Modifier.clickable(enabled = !busy) { showExtract = false }
                        .padding(12.dp),
                )
            },
        )
    }
}

@Composable
private fun TextViewer(file: File, markdown: Boolean) {
    val c = LocalShiinaColors.current
    var loadTick by remember(file.absolutePath) { mutableIntStateOf(0) }
    val loaded by produceState<Triple<String, Long, Boolean>?>(null, file.absolutePath, loadTick) {
        val (bytes, total, truncated) = runCatching { readBytesCapped(file, TEXT_CAP_BYTES) }.getOrNull()
            ?: return@produceState
        value = Triple(bytes.toString(Charsets.UTF_8), total, truncated)
    }
    var query by remember(file.absolutePath) { mutableStateOf("") }
    var current by remember(file.absolutePath) { mutableIntStateOf(0) }
    // IMP-172 quick editor: draft is seeded from the loaded text; edits are
    // tracked so Cancel and back can ask before discarding. Truncated
    // (capped) reads are never editable, so a save can never silently drop
    // the part of the file the viewer did not show.
    var editing by remember(file.absolutePath) { mutableStateOf(false) }
    var draft by remember(file.absolutePath) { mutableStateOf("") }
    var editStatus by remember(file.absolutePath) { mutableStateOf<String?>(null) }
    var saving by remember(file.absolutePath) { mutableStateOf(false) }
    var confirmDiscard by remember(file.absolutePath) { mutableStateOf(false) }
    val editScope = androidx.compose.runtime.rememberCoroutineScope()
    val data = loaded
    if (data == null) {
        Text("Reading…", style = ShiinaType.Body, color = c.ink2, modifier = Modifier.padding(20.dp))
        return
    }
    val (text, total, truncated) = data
    // IMP-172: seed the edit draft from the loaded text once per load, so the
    // editor always starts from exactly what the viewer showed.
    LaunchedEffect(text, truncated, loadTick) {
        if (!truncated && draft.isEmpty()) draft = text
    }
    val dirty = editing && draft != text
    // IMP-172: back while editing with unsaved changes asks first.
    androidx.activity.compose.BackHandler(enabled = editing && dirty && !saving) {
        confirmDiscard = true
    }
    val matches = remember(text, query) { matchRanges(text, query) }
    LaunchedEffect(query) { current = 0 }
    // IMP-086: layout of the highlighted Text (null until it reports;
    // the MarkdownText branch never reports, so the scroll effect below
    // must key on the layout arriving, not just on current/matches).
    var textLayout by remember(file.absolutePath) { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
    Column(modifier = Modifier.fillMaxSize()) {
        // IMP-172 edit bar: hidden for truncated reads (see above) and for
        // file types that are not text/code at all.
        if (!truncated && FileZip.isEditableTextName(file.name)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (editing) {
                    Text(
                        if (saving) "Saving…" else "Save",
                        style = ShiinaType.Label, color = c.accent,
                        modifier = Modifier.clickable(enabled = !saving) {
                            saving = true
                            editScope.launch {
                                val ok = withContext(Dispatchers.IO) {
                                    runCatching { FileZip.saveTextAtomically(file, draft) }
                                        .getOrDefault(false)
                                }
                                saving = false
                                if (ok) {
                                    editing = false
                                    editStatus = "Saved."
                                    loadTick++
                                } else {
                                    editStatus = "Save failed; the file was not changed."
                                }
                            }
                        }.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                    Text(
                        "Cancel",
                        style = ShiinaType.Label, color = c.ink2,
                        modifier = Modifier.clickable(enabled = !saving) {
                            if (dirty) {
                                confirmDiscard = true
                            } else {
                                draft = text
                                editing = false
                                editStatus = null
                            }
                        }.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                } else {
                    Text(
                        "Edit",
                        style = ShiinaType.Label, color = c.accent,
                        modifier = Modifier.clickable {
                            draft = text
                            editStatus = null
                            editing = true
                        }.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                if (editStatus != null) {
                    Text(editStatus!!, style = ShiinaType.Caption, color = c.ink3)
                }
            }
        }
        FindBar(
            query = query,
            onQuery = { query = it },
            countLabel = if (query.isEmpty()) "" else "${if (matches.isEmpty()) 0 else current + 1} of ${matches.size}",
            onPrev = { if (matches.isNotEmpty()) current = (current - 1 + matches.size) % matches.size },
            onNext = { if (matches.isNotEmpty()) current = (current + 1) % matches.size },
        )
        if (truncated) {
            Text(
                "Showing the first ${formatBytes(text.toByteArray(Charsets.UTF_8).size.toLong())} of ${formatBytes(total)}.",
                style = ShiinaType.Caption, color = c.warn,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        val scroll = rememberScrollState()
        // IMP-086: scroll the active Find match into view. The highlighted
        // Text reports its layout; resolve the match offset to its line
        // top and animate the column scroll to it. Keyed on the layout
        // SIZE, not the layout object: the object is rebuilt on every
        // re-highlight (each Find keystroke), which would re-scroll and
        // wipe the user's manual scroll, while size only changes when
        // the layout itself changes — including null -> first layout,
        // which is what makes the first match scroll once Text reports.
        LaunchedEffect(current, matches, textLayout?.size) {
            val layout = textLayout ?: return@LaunchedEffect
            val range = matches.getOrNull(current) ?: return@LaunchedEffect
            val line = layout.getLineForOffset(range.first)
            val y = layout.getLineTop(line).toInt().coerceAtLeast(0)
            runCatching { scroll.animateScrollTo(y) }
        }
        if (editing) {
            // IMP-172 editor surface: monospace text field over the same
            // scroll area; Save writes it back atomically (above).
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(scroll)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                BasicTextField(
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
                    value = draft,
                    onValueChange = { draft = it },
                    textStyle = ShiinaType.Body.copy(
                        color = c.ink,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    ),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp),
                )
                Spacer(Modifier.height(32.dp))
            }
        } else {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            if (markdown && query.isEmpty()) {
                MarkdownText(text)
            } else {
                Text(
                    highlighted(text, matches, current),
                    style = ShiinaType.Body.copy(color = c.ink),
                    onTextLayout = { textLayout = it },
                )
            }
            Spacer(Modifier.height(32.dp))
        }
        }
        if (confirmDiscard) {
            AlertDialog(
                onDismissRequest = { confirmDiscard = false },
                title = { Text("Discard changes?") },
                text = { Text("Your edits to ${file.name} have not been saved.") },
                confirmButton = {
                    Text(
                        "Discard", color = c.bad,
                        modifier = Modifier.clickable {
                            confirmDiscard = false
                            draft = text
                            editing = false
                            editStatus = null
                        }.padding(12.dp),
                    )
                },
                dismissButton = {
                    Text(
                        "Keep editing", color = c.ink2,
                        modifier = Modifier.clickable { confirmDiscard = false }.padding(12.dp),
                    )
                },
            )
        }
        if (saving) {
            Text(
                "Saving…", style = ShiinaType.Caption, color = c.ink2,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
    }
}

private fun matchRanges(text: String, query: String): List<IntRange> {
    if (query.isEmpty()) return emptyList()
    val out = mutableListOf<IntRange>()
    var from = 0
    while (true) {
        val at = text.indexOf(query, from, ignoreCase = true)
        if (at < 0) break
        out += at until (at + query.length)
        from = at + query.length.coerceAtLeast(1)
    }
    return out
}

@Composable
private fun highlighted(text: String, matches: List<IntRange>, current: Int): androidx.compose.ui.text.AnnotatedString {
    val c = LocalShiinaColors.current
    return buildAnnotatedString {
        var last = 0
        matches.forEachIndexed { i, r ->
            if (r.first < last) return@forEachIndexed
            append(text.substring(last, r.first))
            withStyle(
                SpanStyle(
                    background = if (i == current) c.accent.copy(alpha = 0.35f) else c.accent.copy(alpha = 0.14f),
                    fontWeight = if (i == current) FontWeight.Bold else FontWeight.Normal,
                )
            ) { append(text.substring(r.first, r.last + 1)) }
            last = r.last + 1
        }
        append(text.substring(last))
    }
}

@Composable
private fun HtmlViewer(file: File) {
    val c = LocalShiinaColors.current
    var query by remember(file.absolutePath) { mutableStateOf("") }
    // IMP-021 residual: the WebView handle and its find listener live in
    // remember (not mutableState) so factory/onRelease never write snapshot
    // state during composition, and the load happens exactly once in the
    // factory — never from update, which re-runs on every Find keystroke.
    // Because the identity is stable across recompositions, typing in Find
    // during the async HTML read no longer removes/recreates (and destroys)
    // the AndroidView mid-load.
    val webViewHolder = remember(file.absolutePath) { WebViewHolder() }
    fun webView(): WebView? = webViewHolder.value
    var count by remember(file.absolutePath) { mutableIntStateOf(0) }
    var stepped by remember(file.absolutePath) { mutableIntStateOf(0) }
    // Real count/active match from the WebView itself (same plumbing as the
    // browser's find bar) — without this the count label could never update
    // and prev/next were gated off forever.
    DisposableEffect(file.absolutePath) {
        onDispose {
            webViewHolder.value?.let { wv ->
                wv.setFindListener(null)
                wv.destroy()
            }
            webViewHolder.value = null
        }
    }
    val html by produceState<String?>(null, file.absolutePath) {
        value = runCatching { readBytesCapped(file, HTML_CAP_BYTES) }
            .getOrNull()
            ?.let { (bytes, _, _) -> bytes.toString(Charsets.UTF_8) }
    }
    // IMP-086: pageLoaded gates find dispatch on the page actually being
    // loaded. findAllAsync before loadDataWithBaseURL finishes is lost
    // (0 of 0 forever); the client re-dispatches the pending query on
    // onPageFinished, and the effect below re-dispatches on query change
    // once loaded. query/stepped/count are read live (snapshot state), so
    // the listener registered in the factory never sees a stale query.
    var pageLoaded by remember(file.absolutePath) { mutableStateOf(false) }
    LaunchedEffect(query, file.absolutePath, pageLoaded) {
        val wv = webView() ?: return@LaunchedEffect
        val q = query
        if (q.isEmpty()) {
            count = 0
            stepped = 0
            if (pageLoaded) runCatching { wv.findAllAsync("") }
        } else if (pageLoaded) {
            runCatching { wv.findAllAsync(q) }
        } else {
            count = 0
            stepped = 0
        }
    }
    Column(modifier = Modifier.fillMaxSize()) {
        FindBar(
            query = query,
            onQuery = { query = it; count = 0; stepped = 0 },
            countLabel = if (query.isEmpty()) "" else "${if (count == 0) 0 else stepped.coerceIn(1, count)} of $count",
            onPrev = {
                webView()?.let { wv ->
                    if (count > 0) {
                        stepped = if (stepped <= 1) count else stepped - 1
                        runCatching { wv.findNext(false) }
                    }
                }
            },
            onNext = {
                webView()?.let { wv ->
                    if (count > 0) {
                        stepped = if (stepped >= count) 1 else stepped + 1
                        runCatching { wv.findNext(true) }
                    }
                }
            },
        )
        val content = html
        if (content == null) {
            Text("Reading…", style = ShiinaType.Body, color = c.ink2, modifier = Modifier.padding(20.dp))
        } else {
            // IMP-021: load once in factory (never in update, which re-runs on
            // every Find keystroke) and destroy the WebView on release.
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).also { wv ->
                        wv.settings.javaScriptEnabled = false
                        wv.settings.builtInZoomControls = true
                        wv.settings.displayZoomControls = false
                        webViewHolder.value = wv
                        wv.setFindListener { activeMatchOrdinal, numberOfMatches, isDoneCounting ->
                            if (query.isNotEmpty() && isDoneCounting) {
                                count = numberOfMatches
                                stepped = if (numberOfMatches == 0) 0 else activeMatchOrdinal.coerceIn(1, numberOfMatches)
                            }
                        }
                        // IMP-086: mark the page ready only when the load
                        // finishes, then re-dispatch any find typed during
                        // the async read/load (which the effect above would
                        // otherwise have sent into an unloaded page).
                        wv.webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView, url: String?) {
                                super.onPageFinished(view, url)
                                pageLoaded = true
                                val q = query
                                if (q.isNotEmpty()) runCatching { view.findAllAsync(q) }
                            }
                        }
                        // Base URL is the file itself, so relative resources resolve next to it.
                        wv.loadDataWithBaseURL(file.toURI().toString(), content, "text/html", "UTF-8", null)
                    }
                },
                onRelease = { wv ->
                    wv.setFindListener(null)
                    wv.destroy()
                    if (webViewHolder.value === wv) webViewHolder.value = null
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun ZoomBar(scale: Float, onZoom: (Float) -> Unit) {
    val c = LocalShiinaColors.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "−", style = ShiinaType.Title, color = c.ink,
            modifier = Modifier.clickable { onZoom(scale * 0.8f) }.padding(horizontal = 12.dp, vertical = 8.dp),
        )
        Text(
            "${(scale * 100).toInt()}%",
            style = ShiinaType.Label, color = c.ink2,
            modifier = Modifier.clickable { onZoom(1f) }.padding(horizontal = 6.dp, vertical = 8.dp),
        )
        Text(
            "+", style = ShiinaType.Title, color = c.ink,
            modifier = Modifier.clickable { onZoom(scale * 1.25f) }.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun ImageViewer(file: File) {
    val c = LocalShiinaColors.current
    var scale by remember(file.absolutePath) { mutableStateOf(1f) }
    val state = rememberTransformableState { zoom, _, _ ->
        scale = (scale * zoom).coerceIn(0.4f, 6f)
    }
    val bitmap by produceState<Bitmap?>(null, file.absolutePath) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                // Viewer bound is per-dimension (either axis over target), unlike
                // the thumbnail helper which requires both axes large.
                var sample = 1
                while (bounds.outWidth / (sample * 2) > 2048 || bounds.outHeight / (sample * 2) > 2048) sample *= 2
                BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
            }.getOrNull()
        }
    }
    Column(modifier = Modifier.fillMaxSize()) {
        ZoomBar(scale) { scale = it.coerceIn(0.4f, 6f) }
        Box(
            modifier = Modifier.fillMaxSize().padding(12.dp),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = bitmap
            if (bmp == null) {
                Text("Decoding image…", style = ShiinaType.Body, color = c.ink2)
            } else {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = file.name,
                    modifier = Modifier.fillMaxSize()
                        .transformable(state)
                        .graphicsLayer(scaleX = scale, scaleY = scale),
                )
            }
        }
    }
}

@Composable
private fun PdfViewer(file: File) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    var page by remember(file.absolutePath) { mutableIntStateOf(0) }
    var scale by remember(file.absolutePath) { mutableStateOf(1f) }
    val renderer = remember(file.absolutePath) {
        runCatching {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            PdfRenderer(pfd) to pfd
        }.getOrNull()
    }
    DisposableEffect(file.absolutePath) {
        onDispose {
            renderer?.first?.close()
            renderer?.second?.close()
        }
    }
    val totalPages = renderer?.first?.pageCount ?: 0
    val bucket = (scale * 2).toInt().coerceIn(1, 8)
    val shownWidthPx = remember(context) {
        (context.resources.displayMetrics.widthPixels * 0.92f).toInt().coerceAtLeast(320)
    }
    val bitmap by produceState<Bitmap?>(null, file.absolutePath, page, bucket) {
        value = withContext(Dispatchers.IO) {
            val r = renderer?.first ?: return@withContext null
            runCatching {
                r.openPage(page.coerceIn(0, (r.pageCount - 1).coerceAtLeast(0))).use { p ->
                    val w = (shownWidthPx * bucket / 2).coerceIn(1, 2400)
                    val h = (w.toFloat() * p.height / p.width.coerceAtLeast(1)).toInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(android.graphics.Color.WHITE)
                    p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }.getOrNull()
        }
    }
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ZoomBar(scale) { scale = it.coerceIn(0.5f, 4f) }
            Spacer(Modifier.weight(1f))
            Text(
                "‹", style = ShiinaType.Title, color = c.ink,
                modifier = Modifier.clickable { if (page > 0) page-- }.padding(horizontal = 10.dp, vertical = 8.dp),
            )
            Text(
                if (totalPages > 0) "${page + 1} / $totalPages" else "0 / 0",
                style = ShiinaType.Label, color = c.ink2,
            )
            Text(
                "›", style = ShiinaType.Title, color = c.ink,
                modifier = Modifier.clickable { if (page < totalPages - 1) page++ }.padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
        Box(
            modifier = Modifier.fillMaxSize().padding(12.dp),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = bitmap
            if (renderer == null) {
                Text("This PDF could not be opened.", style = ShiinaType.Body, color = c.ink2)
            } else if (bmp == null) {
                Text("Rendering page…", style = ShiinaType.Body, color = c.ink2)
            } else {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Page ${page + 1} of $file",
                        modifier = Modifier.fillMaxWidth()
                            .border(1.dp, c.hair, RoundedCornerShape(4.dp))
                            .graphicsLayer(scaleX = scale, scaleY = scale),
                    )
                }
            }
        }
    }
}
