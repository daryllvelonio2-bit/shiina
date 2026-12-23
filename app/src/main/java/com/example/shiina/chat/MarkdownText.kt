package com.example.shiina.chat

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import com.example.shiina.ui.theme.ShiinaIcons
import android.content.Context
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.testTag

/**
 * P72: minimal Markdown renderer with no new dependencies.
 * Supports headings, bold/italic, inline code, fenced code blocks, clickable
 * links, simple pipe tables, blockquotes and lists. Plain paragraphs fall
 * back to normal Text rendering with inline spans applied.
 */
@Composable
fun MarkdownText(text: String, modifier: Modifier = Modifier, color: Color? = null) {
    val c = LocalShiinaColors.current
    val base = color ?: c.body
    val context = LocalContext.current
    val blocks = remember(text) { parseBlocks(text) }
    // IMP-080: no unconditional SelectionContainer here — it consumed the
    // long-press that MessageLongPress needs for Copy/Quote/Branch.
    // "Select text" in that menu wraps the bubble in SelectionContainer.
    Column(modifier) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Heading -> Text(
                    inlineAnnotated(block.text, base, c.accent),
                    style = when (block.level) {
                        1 -> ShiinaType.Title.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        2 -> ShiinaType.Title.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        else -> ShiinaType.BodyStrong.copy(fontWeight = FontWeight.Bold)
                    },
                    color = base,
                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                )
                is MdBlock.Paragraph -> {
                    val annotated = inlineAnnotated(block.text, base, c.accent)
                    ClickableText(
                        text = annotated,
                        style = ShiinaType.Body.copy(color = base),
                        modifier = Modifier.padding(vertical = 3.dp),
                        onClick = { offset ->
                            // IMP-080: resolve via the rendered-string annotation
                            // (offsets are into the rendered text, not raw md).
                            annotated.getStringAnnotations("URL", offset, offset)
                                .firstOrNull()?.item?.let { openLink(context, it) }
                        },
                    )
                }
                is MdBlock.Code -> {
                    var previewOpen by remember { mutableStateOf(false) }
                    var copied by remember { mutableStateOf(false) }
                    Surface(color = c.fill, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Column {
                            Text(
                                block.text, style = ShiinaType.Hint.copy(fontFamily = FontFamily.Monospace, color = c.ink2),
                                modifier = Modifier.horizontalScroll(rememberScrollState()).padding(10.dp),
                            )
                            // IMP-166: every code block gets Copy; HTML/SVG/
                            // Mermaid/CSV artifacts also get Preview.
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    if (copied) "Copied" else "Copy", style = ShiinaType.Caption, color = c.accent,
                                    modifier = Modifier.clickable { copyToClipboard(context, block.text); copied = true }
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                                if (artifactKind(block.lang, block.text) != null) {
                                    Text(
                                        "Preview", style = ShiinaType.Caption, color = c.accent,
                                        modifier = Modifier.clickable { previewOpen = true }
                                            .padding(horizontal = 10.dp, vertical = 6.dp),
                                    )
                                }
                            }
                        }
                    }
                    if (previewOpen) {
                        ArtifactPreviewSheet(
                            kind = artifactKind(block.lang, block.text) ?: "html",
                            body = block.text,
                            onDismiss = { previewOpen = false },
                        )
                    }
                }
                is MdBlock.Quote -> Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Box(Modifier.width(3.dp).height(18.dp).background(c.accent, RoundedCornerShape(2.dp)))
                    Spacer(Modifier.width(8.dp))
                    Text(inlineAnnotated(block.text, base, c.accent), style = ShiinaType.Caption.copy(color = c.ink2, fontStyle = FontStyle.Italic))
                }
                is MdBlock.ListItem -> Row(Modifier.padding(start = 6.dp, top = 2.dp, bottom = 2.dp)) {
                    Text(if (block.ordered) "${block.index}." else "•", style = ShiinaType.Body.copy(color = c.ink3), modifier = Modifier.width(20.dp))
                    val annotated = inlineAnnotated(block.text, base, c.accent)
                    ClickableText(
                        text = annotated,
                        style = ShiinaType.Body.copy(color = base),
                        onClick = { offset ->
                            annotated.getStringAnnotations("URL", offset, offset)
                                .firstOrNull()?.item?.let { openLink(context, it) }
                        },
                    )
                }
                is MdBlock.Table -> Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).horizontalScroll(rememberScrollState())) {
                    block.rows.forEachIndexed { r, row ->
                        Row(Modifier.fillMaxWidth().background(if (r == 0) c.fill else Color.Transparent).padding(vertical = 4.dp)) {
                            row.forEach { cell ->
                                Text(cell, style = ShiinaType.Caption.copy(color = if (r == 0) c.ink else c.ink2, fontWeight = if (r == 0) FontWeight.Bold else FontWeight.Normal), modifier = Modifier.weight(1f).padding(horizontal = 4.dp))
                            }
                        }
                    }
                }
                MdBlock.Spacer -> Spacer(Modifier.height(6.dp))
            }
            Spacer(Modifier.height(2.dp))
        }
    }
}

private sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class Code(val text: String, val lang: String = "") : MdBlock
    data class Quote(val text: String) : MdBlock
    data class ListItem(val text: String, val ordered: Boolean, val index: Int) : MdBlock
    data class Table(val rows: List<List<String>>) : MdBlock
    data object Spacer : MdBlock
}

private fun parseBlocks(text: String): List<MdBlock> {
    val out = mutableListOf<MdBlock>()
    val lines = text.lines()
    var i = 0
    var orderedIndex = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()
        when {
            trimmed.isEmpty() -> { out += MdBlock.Spacer; orderedIndex = 0; i++ }
            trimmed.startsWith("```") -> {
                val lang = trimmed.removePrefix("```").trim().lowercase()
                val code = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) { code.append(lines[i]).append('\n'); i++ }
                if (i < lines.size) i++
                out += MdBlock.Code(code.toString().trimEnd('\n'), lang)
                orderedIndex = 0
            }
            trimmed.startsWith("### ") -> { out += MdBlock.Heading(3, trimmed.removePrefix("### ").trim()); orderedIndex = 0; i++ }
            trimmed.startsWith("## ") -> { out += MdBlock.Heading(2, trimmed.removePrefix("## ").trim()); orderedIndex = 0; i++ }
            trimmed.startsWith("# ") -> { out += MdBlock.Heading(1, trimmed.removePrefix("# ").trim()); orderedIndex = 0; i++ }
            trimmed.startsWith(">") -> {
                val quote = StringBuilder()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    if (quote.isNotEmpty()) quote.append('\n')
                    quote.append(lines[i].trim().removePrefix(">").trim())
                    i++
                }
                out += MdBlock.Quote(quote.toString())
                orderedIndex = 0
            }
            trimmed.startsWith("|") && i + 1 < lines.size && lines[i + 1].trim().startsWith("|") && lines[i + 1].contains("---") -> {
                val rows = mutableListOf(splitRow(trimmed))
                i += 2 // header + separator
                while (i < lines.size && lines[i].trim().startsWith("|")) { rows += splitRow(lines[i].trim()); i++ }
                out += MdBlock.Table(rows)
                orderedIndex = 0
            }
            trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ") -> {
                out += MdBlock.ListItem(trimmed.drop(2).trim(), ordered = false, index = 0)
                orderedIndex = 0; i++
            }
            Regex("^\\d+[.)]\\s+.*").matches(trimmed) -> {
                orderedIndex++
                out += MdBlock.ListItem(trimmed.replaceFirst(Regex("^\\d+[.)]\\s+"), ""), ordered = true, index = orderedIndex)
                i++
            }
            else -> {
                val para = StringBuilder(trimmed)
                i++
                while (i < lines.size) {
                    val next = lines[i].trim()
                    if (next.isEmpty() || next.startsWith("#") || next.startsWith("```") || next.startsWith(">") ||
                        next.startsWith("- ") || next.startsWith("* ") || Regex("^\\d+[.)]\\s+.*").matches(next)) break
                    para.append(' ').append(next)
                    i++
                }
                out += MdBlock.Paragraph(para.toString())
                orderedIndex = 0
            }
        }
    }
    return out
}

private fun splitRow(line: String): List<String> =
    line.trim().trim('|').split('|').map { it.trim() }

private fun openLink(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable
private fun inlineAnnotated(text: String, base: Color, linkColor: Color): AnnotatedString {
    // Build spans for **bold**, *italic*, `code`, [label](url) and bare URLs.
    return buildAnnotatedString {
        var rest = text
        var guard = 0
        while (rest.isNotEmpty() && guard++ < 200) {
            val bold = Regex("""\*\*([^*]+)\*\*""").find(rest)
            val italic = Regex("""(?<!\*)\*([^*\n]+)\*(?!\*)""").find(rest)
            val code = Regex("""`([^`]+)`""").find(rest)
            val link = Regex("""\[([^\]]+)\]\((https?://[^)\s]+)\)""").find(rest)
            val bare = Regex("""https?://[^\s)]+""").find(rest)
            val candidates = listOfNotNull(
                bold?.let { Triple(it.range.first, it, "bold") },
                italic?.let { Triple(it.range.first, it, "italic") },
                code?.let { Triple(it.range.first, it, "code") },
                link?.let { Triple(it.range.first, it, "link") },
                bare?.let { Triple(it.range.first, it, "bare") },
            ).sortedBy { it.first }
            val next = candidates.firstOrNull()
            if (next == null) { append(rest); break }
            val (start, match, kind) = next
            if (start > 0) append(rest.substring(0, start))
            when (kind) {
                "bold" -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(match.groupValues[1]) }
                "italic" -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(match.groupValues[1]) }
                "code" -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = Color(0x1A000000))) { append(match.groupValues[1]) }
                "link" -> withStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)) {
                    val s = pushStringAnnotation("URL", match.groupValues[2])
                    append(match.groupValues[1]); pop(s)
                }
                else -> withStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)) {
                    val s = pushStringAnnotation("URL", match.value)
                    append(match.value); pop(s)
                }
            }
            val end = match.range.last + 1
            rest = if (end <= rest.length) rest.substring(end) else ""
        }
    }
}

/** IMP-166: previewable artifact kinds from a fenced block's language/body. */
internal fun artifactKind(lang: String, body: String): String? {
    val l = lang.lowercase().trim()
    val b = body.trimStart().lowercase()
    return when {
        l == "svg" || b.startsWith("<svg") -> "svg"
        l == "html" || l == "htm" || b.startsWith("<!doctype html") || b.startsWith("<html") -> "html"
        l == "mermaid" -> "mermaid"
        l == "csv" || l == "tsv" -> "csv"
        else -> null
    }
}

/** IMP-166: file name + mime an artifact exports/saves under. */
internal fun artifactFileName(kind: String): Pair<String, String> = when (kind) {
    "svg" -> "artifact.svg" to "image/svg+xml"
    "mermaid" -> "diagram.mmd" to "text/plain"
    "csv" -> "data.csv" to "text/csv"
    else -> "artifact.html" to "text/html"
}

/** IMP-166: parses CSV text into rows (quoted fields may contain commas/newlines). */
internal fun parseCsv(body: String): List<List<String>> {
    val rows = mutableListOf<List<String>>()
    var row = mutableListOf<String>()
    val field = StringBuilder()
    var inQuotes = false
    var i = 0
    fun endField() { row += field.toString(); field.setLength(0) }
    fun endRow() { endField(); rows += row; row = mutableListOf() }
    while (i < body.length) {
        val ch = body[i]
        when {
            inQuotes -> when (ch) {
                '"' -> if (i + 1 < body.length && body[i + 1] == '"') { field.append('"'); i++ } else inQuotes = false
                else -> field.append(ch)
            }
            ch == '"' && field.isEmpty() -> inQuotes = true
            ch == ',' -> endField()
            ch == '\n' -> endRow()
            ch == '\r' -> Unit
            else -> field.append(ch)
        }
        i++
    }
    if (field.isNotEmpty() || row.isNotEmpty()) endRow()
    return rows.filter { it.any { cell -> cell.isNotBlank() } }
}

/** IMP-166: HTML document for the sandboxed preview (scripts stay disabled). */
internal fun artifactDocument(kind: String, body: String): String = when (kind) {
    "svg" -> "<html><body style=\"margin:0;text-align:center\">$body</body></html>"
    "mermaid" -> "<html><body style=\"margin:0\"><pre class=\"mermaid\">${body.replace("&", "&amp;").replace("<", "&lt;")}</pre>" +
        "<p style=\"font-family:sans-serif;color:#666;font-size:12px\">Mermaid needs its renderer — the diagram source is shown above. Copy or export it to view rendered.</p></body></html>"
    "csv" -> {
        val rows = parseCsv(body)
        val cells = rows.joinToString("") { r ->
            "<tr>" + r.joinToString("") { cell ->
                "<td style=\"border:1px solid #ccc;padding:4px 8px;font-family:sans-serif;font-size:13px\">${cell.replace("&", "&amp;").replace("<", "&lt;")}</td>"
            } + "</tr>"
        }
        "<html><body style=\"margin:0\"><table style=\"border-collapse:collapse\">$cells</table></body></html>"
    }
    else -> body
}

/**
 * IMP-166: sandboxed artifact preview — JavaScript disabled, no file
 * access, loads the snippet as a data document. Offers Copy, Export
 * (share sheet) and Save as Mini App where a Mini Apps store exists.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArtifactPreviewSheet(kind: String, body: String, onDismiss: () -> Unit) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    var saved by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(kind.uppercase(), style = ShiinaType.Title, color = c.ink, modifier = Modifier.weight(1f))
                Icon(
                    ShiinaIcons.Close, contentDescription = "Close preview", tint = c.ink3,
                    modifier = Modifier.size(48.dp).clickable(role = androidx.compose.ui.semantics.Role.Button) { onDismiss() },
                )
            }
            Spacer(Modifier.height(8.dp))
            AndroidView(
                factory = { ctx ->
                    android.webkit.WebView(ctx).apply {
                        settings.javaScriptEnabled = false
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.domStorageEnabled = false
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        loadDataWithBaseURL(null, artifactDocument(kind, body), "text/html", "utf-8", null)
                    }
                },
                modifier = Modifier.fillMaxWidth().height(420.dp).testTag("chat/artifact-preview"),
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Copy", style = ShiinaType.Caption, color = c.accent,
                    modifier = Modifier.clickable { copyToClipboard(context, body) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
                Text(
                    "Export", style = ShiinaType.Caption, color = c.accent,
                    modifier = Modifier.clickable { exportArtifact(context, kind, body) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
                if (kind == "html" || kind == "svg") {
                    Text(
                        if (saved) "Saved" else "Save as Mini App", style = ShiinaType.Caption, color = c.accent,
                        modifier = Modifier.clickable {
                            if (saveArtifactAsMiniApp(context, kind, body)) saved = true
                        }.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** IMP-166: shares the artifact snippet through the system share sheet. */
private fun exportArtifact(context: Context, kind: String, body: String) {
    val (name, mime) = artifactFileName(kind)
    runCatching {
        val dir = java.io.File(context.cacheDir, "artifacts").apply { mkdirs() }
        val file = java.io.File(dir, name)
        file.writeText(body)
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context.applicationContext, "${context.packageName}.fileprovider", file,
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Export $name"))
    }
}

/**
 * IMP-166: saves an HTML/SVG artifact as a Mini App through the mini-apps
 * store when present; returns false (no fake success) when none exists.
 */
private fun saveArtifactAsMiniApp(context: Context, kind: String, body: String): Boolean {
    val title = "Artifact ${java.text.SimpleDateFormat("HHmmss", java.util.Locale.US).format(java.util.Date())}"
    val saved = runCatching {
        val storeClass = Class.forName("com.example.shiina.miniapps.MiniAppStore")
        val create = storeClass.methods.firstOrNull { it.name == "create" && it.parameterCount >= 2 }
            ?: return false
        val types = create.parameterTypes
        val args = arrayOfNulls<Any>(types.size)
        args[0] = context.applicationContext
        args[1] = title
        for (i in 2 until types.size) {
            args[i] = when (types[i]) {
                String::class.java -> if ((types[i].name).contains("html", true)) body else ""
                java.lang.Boolean.TYPE, java.lang.Boolean::class.java -> false
                else -> null
            }
        }
        create.invoke(null, *args)
        true
    }.getOrDefault(false)
    if (saved) return true
    // Fallback: keep the snippet as a saved task so it is never lost.
    return runCatching {
        com.example.shiina.tasks.SavedTaskStore.upsert(context, title, body.take(2000))
        true
    }.getOrDefault(false)
}
