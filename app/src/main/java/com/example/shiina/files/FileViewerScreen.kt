package com.example.shiina.files

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.webkit.MimeTypeMap
import android.webkit.WebView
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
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
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** There is no second activity: the viewer is this full-screen Compose overlay. */
enum class ViewerKind { Markdown, Text, Html, Pdf, Image, Unsupported }

private val TEXT_EXTS = setOf("txt", "log", "json", "csv", "xml", "yaml", "yml", "kt", "java", "py", "js", "ts", "sh", "conf", "ini", "sql")
private val IMAGE_EXTS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")

fun viewerKindFor(file: File): ViewerKind {
    val ext = file.name.substringAfterLast('.', "").lowercase()
    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext).orEmpty()
    return when {
        ext == "md" || ext == "markdown" || mime == "text/markdown" -> ViewerKind.Markdown
        ext == "html" || ext == "htm" || mime == "text/html" -> ViewerKind.Html
        ext == "pdf" || mime == "application/pdf" -> ViewerKind.Pdf
        ext in IMAGE_EXTS || mime.startsWith("image/") -> ViewerKind.Image
        ext in TEXT_EXTS || mime.startsWith("text/") ||
            mime in setOf("application/json", "application/xml") -> ViewerKind.Text
        else -> ViewerKind.Unsupported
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

/** Reads at most [capBytes] of a real file; returns (text, totalBytes, truncated). */
private suspend fun readTextCapped(file: File, capBytes: Long): Triple<String, Long, Boolean> =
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
        Triple(bytes.toString(Charsets.UTF_8), total, total > bytes.size)
    }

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
    Column(modifier = Modifier.fillMaxSize().background(c.bg)) {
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

private const val TEXT_CAP_BYTES = 2L * 1024 * 1024

@Composable
private fun TextViewer(file: File, markdown: Boolean) {
    val c = LocalShiinaColors.current
    val loaded by produceState<Triple<String, Long, Boolean>?>(null, file.absolutePath) {
        value = runCatching { readTextCapped(file, TEXT_CAP_BYTES) }.getOrNull()
    }
    var query by remember(file.absolutePath) { mutableStateOf("") }
    var current by remember(file.absolutePath) { mutableIntStateOf(0) }
    val data = loaded
    if (data == null) {
        Text("Reading…", style = ShiinaType.Body, color = c.ink2, modifier = Modifier.padding(20.dp))
        return
    }
    val (text, total, truncated) = data
    val matches = remember(text, query) { matchRanges(text, query) }
    LaunchedEffect(query) { current = 0 }
    Column(modifier = Modifier.fillMaxSize()) {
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
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            if (markdown && query.isEmpty()) {
                MarkdownText(text)
            } else {
                Text(
                    highlighted(text, matches, current),
                    style = ShiinaType.Body.copy(color = c.ink),
                )
            }
            Spacer(Modifier.height(32.dp))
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
    var webView by remember(file.absolutePath) { mutableStateOf<WebView?>(null) }
    var count by remember(file.absolutePath) { mutableIntStateOf(0) }
    var stepped by remember(file.absolutePath) { mutableIntStateOf(0) }
    val html by produceState<String?>(null, file.absolutePath) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val cap = 4 * 1024 * 1024
                file.inputStream().use { input ->
                    val buf = ByteArray(cap)
                    var off = 0
                    while (off < cap) {
                        val n = input.read(buf, off, cap - off)
                        if (n < 0) break
                        off += n
                    }
                    buf.copyOf(off).toString(Charsets.UTF_8)
                }
            }.getOrNull()
        }
    }
    Column(modifier = Modifier.fillMaxSize()) {
        FindBar(
            query = query,
            onQuery = { query = it; count = 0; stepped = 0 },
            countLabel = if (query.isEmpty()) "" else "${if (count == 0) 0 else stepped.coerceIn(1, count)} of $count",
            onPrev = {
                webView?.let { wv ->
                    if (count > 0) {
                        stepped = if (stepped <= 1) count else stepped - 1
                        runCatching { wv.findNext(false) }
                    }
                }
            },
            onNext = {
                webView?.let { wv ->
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
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).also { wv ->
                        wv.settings.javaScriptEnabled = false
                        wv.settings.builtInZoomControls = true
                        wv.settings.displayZoomControls = false
                        webView = wv
                    }
                },
                update = { wv ->
                    // Base URL is the file itself, so relative resources resolve next to it.
                    wv.loadDataWithBaseURL(file.toURI().toString(), content, "text/html", "UTF-8", null)
                },
                modifier = Modifier.fillMaxSize(),
            )
            LaunchedEffect(query, webView, content) {
                val wv = webView
                if (wv != null && query.isNotEmpty()) {
                    runCatching { wv.findAllAsync(query) }
                    if (count > 0) {
                        stepped = 1
                        runCatching { wv.findNext(true) }
                    }
                } else if (query.isEmpty()) {
                    count = 0
                    stepped = 0
                }
            }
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
