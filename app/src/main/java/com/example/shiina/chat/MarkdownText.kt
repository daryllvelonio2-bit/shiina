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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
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
    // P72 selectable text: the whole rendered answer is selectable (long-press
    // drag handles), not only plain Text bubbles.
    SelectionContainer {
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
                is MdBlock.Paragraph -> ClickableText(
                    text = inlineAnnotated(block.text, base, c.accent),
                    style = ShiinaType.Body.copy(color = base),
                    modifier = Modifier.padding(vertical = 3.dp),
                    onClick = { offset ->
                        linkAt(block.text, offset)?.let { url -> openLink(context, url) }
                    },
                )
                is MdBlock.Code -> {
                    var previewOpen by remember { mutableStateOf(false) }
                    Surface(color = c.fill, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Column {
                            Text(
                                block.text, style = ShiinaType.Hint.copy(fontFamily = FontFamily.Monospace, color = c.ink2),
                                modifier = Modifier.horizontalScroll(rememberScrollState()).padding(10.dp),
                            )
                            // IMP-166: HTML/SVG artifacts preview in a
                            // sandboxed WebView sheet (scripts disabled).
                            if (artifactKind(block.lang, block.text) != null) {
                                Text(
                                    "Preview", style = ShiinaType.Caption, color = c.accent,
                                    modifier = Modifier.clickable { previewOpen = true }
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                )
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
                    ClickableText(
                        text = inlineAnnotated(block.text, base, c.accent),
                        style = ShiinaType.Body.copy(color = base),
                        onClick = { offset -> linkAt(block.text, offset)?.let { openLink(context, it) } },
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

private fun linkAt(text: String, offset: Int): String? {
    val m = Regex("""\[([^\]]+)\]\((https?://[^)\s]+)\)""").findAll(text).firstOrNull { offset in it.range }
        ?: Regex("""(https?://[^\s)]+)""").findAll(text).firstOrNull { offset in it.range }
    return m?.groupValues?.getOrNull(2) ?: m?.value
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
        else -> null
    }
}

/** IMP-166: sandboxed artifact preview — JavaScript disabled, no file
 *  access, loads the snippet as a data document. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArtifactPreviewSheet(kind: String, body: String, onDismiss: () -> Unit) {
    val c = LocalShiinaColors.current
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(kind.uppercase(), style = ShiinaType.Title, color = c.ink, modifier = Modifier.weight(1f))
                Icon(
                    Icons.Filled.Close, contentDescription = "Close preview", tint = c.ink3,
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
                        val doc = if (kind == "svg") {
                            "<html><body style=\"margin:0\">$body</body></html>"
                        } else body
                        loadDataWithBaseURL(null, doc, "text/html", "utf-8", null)
                    }
                },
                modifier = Modifier.fillMaxWidth().height(420.dp).testTag("chat/artifact-preview"),
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}
