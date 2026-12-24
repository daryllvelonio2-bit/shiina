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
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import com.example.shiina.ui.theme.ShiinaIcons
import android.content.Context
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.pointer.pointerInput

/**
 * P72: minimal Markdown renderer with no new dependencies.
 * Supports headings, bold/italic, inline code, fenced code blocks, clickable
 * links, simple pipe tables, blockquotes and lists. Plain paragraphs fall
 * back to normal Text rendering with inline spans applied.
 *
 * IMP-010: all patterns are hoisted constants (compiled once) instead of
 * per-block `Regex(...)` calls in the parse/inline hot paths, and block
 * parsing is `remember(text)` — streaming re-parse only re-runs when the
 * text actually changes.
 */
private val MD_ORDERED_LIST = Regex("^\\d+[.)]\\s+.*")
private val MD_ORDERED_PREFIX = Regex("^\\d+[.)]\\s+")
private val MD_BOLD = Regex("""\*\*([^*]+)\*\*""")
private val MD_ITALIC = Regex("""(?<!\*)\*([^*\n]+)\*(?!\*)""")
private val MD_CODE_SPAN = Regex("""`([^`]+)`""")
private val MD_LINK = Regex("""\[([^\]]+)\]\((https?://[^)\s]+)\)""")
private val MD_BARE_URL = Regex("""https?://[^\s)]+""")
/**
 * IMP-080: link surface that does NOT consume the down event. The stock
 * clickable text wraps a tap detector (Initial pass) which consumes the
 * down and wins its timeout race, so the ancestor MessageLongPress
 * combined-clickable long-press never starts on a paragraph. This renders
 * via BasicText (no gesture detector of its own) and observes taps in the
 * Final pass: on a short tap it opens the URL string annotation at the
 * tapped offset; a long-press, scroll, or second finger cancels the tap
 * and never consumes, so the ancestor long-press (or scroll) still sees
 * the gesture. Offsets come from TextLayoutResult, i.e. positions in the
 * rendered string, matching the annotations built by buildAnnotated.
 */
@Composable
private fun MarkdownLinkText(
    annotated: AnnotatedString,
    style: androidx.compose.ui.text.TextStyle,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    BasicText(
        text = annotated,
        style = style,
        modifier = modifier.pointerInput(annotated) {
            detectTapGestures(onTap = { offset ->
                val result = layout ?: return@detectTapGestures
                val at = result.getOffsetForPosition(offset)
                annotated.getStringAnnotations("URL", at, at)
                    .firstOrNull()?.item?.let { openLink(context, it) }
            })
        },
        onTextLayout = { layout = it },
    )
}

@Composable
fun MarkdownText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color? = null,
    // IMP-164: when set, every case-insensitive occurrence of this query in
    // the rendered text gets the accent-soft highlight span (the in-chat
    // search's "highlights" — the row wash alone was not enough).
    highlightQuery: String? = null,
) {
    val c = LocalShiinaColors.current
    val base = color ?: c.body
    val context = LocalContext.current
    val blocks = remember(text) { parseBlocks(text) }
    // IMP-080: no unconditional SelectionContainer here — it consumed the
    // long-press that MessageLongPress needs for Copy/Quote/Branch.
    // "Select text" in that menu wraps the bubble in SelectionContainer.
    // Link taps resolve through MarkdownLinkText (rendered-string offsets),
    // never raw-markdown offsets, so links after bold still hit.
    Column(modifier) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Heading -> MarkdownLinkText(
                    annotated = highlighted(inlineAnnotated(block.text, base, c.accent), highlightQuery, c.accentSoft),
                    style = when (block.level) {
                        1 -> ShiinaType.Title.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold, color = base)
                        2 -> ShiinaType.Title.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = base)
                        else -> ShiinaType.BodyStrong.copy(fontWeight = FontWeight.Bold, color = base)
                    },
                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                )
                is MdBlock.Paragraph -> {
                    // IMP-080: BasicText + Final-pass tap (see MarkdownLinkText):
                    // the down event stays unconsumed so the ancestor
                    // MessageLongPress long-press still fires; a short tap
                    // resolves the rendered-string URL annotation.
                    MarkdownLinkText(
                        annotated = highlighted(inlineAnnotated(block.text, base, c.accent), highlightQuery, c.accentSoft),
                        style = ShiinaType.Body.copy(color = base),
                        modifier = Modifier.padding(vertical = 3.dp),
                    )
                }
                is MdBlock.Code -> {
                    var previewOpen by remember { mutableStateOf(false) }
                    var copied by remember { mutableStateOf(false) }
                    val kind = artifactKind(block.lang, block.text)
                    Surface(color = c.fill, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Column {
                            // IMP-046: header bar on every fenced block —
                            // language tag (left) + Copy (right). Copy reuses
                            // chat/MessageActions.kt copyToClipboard (same
                            // package, ClipboardManager.setPrimaryClip).
                            // IMP-166 Preview keeps its bottom-row slot below
                            // for artifact kinds; this header does not replace it.
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    block.lang.ifBlank { kind ?: "code" },
                                    style = ShiinaType.Caption.copy(fontWeight = FontWeight.Bold), color = c.ink3,
                                    modifier = Modifier.weight(1f).padding(start = 10.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                                )
                                Text(
                                    if (copied) "Copied" else "Copy", style = ShiinaType.Caption, color = c.accent,
                                    modifier = Modifier.clickable { copyToClipboard(context, block.text); copied = true }
                                        .padding(horizontal = 10.dp, vertical = 6.dp).testTag("chat/code-copy"),
                                )
                            }
                            Text(
                                highlightedText(block.text, highlightQuery, c.accentSoft),
                                style = ShiinaType.Hint.copy(fontFamily = FontFamily.Monospace, color = c.ink2),
                                modifier = Modifier.horizontalScroll(rememberScrollState()).padding(10.dp),
                                maxLines = if (kind != null) 6 else Int.MAX_VALUE,
                            )
                            // IMP-166: artifacts also get Preview (Copy now
                            // lives in the header bar above).
                            if (kind != null) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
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
                            kind = kind ?: "html",
                            body = block.text,
                            onDismiss = { previewOpen = false },
                        )
                    }
                }
                is MdBlock.Quote -> Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(vertical = 4.dp)) {
                    Box(Modifier.width(3.dp).fillMaxHeight().background(c.accent, RoundedCornerShape(2.dp)))
                    Spacer(Modifier.width(8.dp))
                    MarkdownLinkText(
                        annotated = highlighted(inlineAnnotated(block.text, base, c.accent), highlightQuery, c.accentSoft),
                        style = ShiinaType.Caption.copy(color = c.ink2, fontStyle = FontStyle.Italic),
                    )
                }
                is MdBlock.ListItem -> Row(Modifier.padding(start = 6.dp, top = 2.dp, bottom = 2.dp)) {
                    Text(if (block.ordered) "${block.index}." else "•", style = ShiinaType.Body.copy(color = c.ink3), modifier = Modifier.width(20.dp))
                    MarkdownLinkText(
                        annotated = highlighted(inlineAnnotated(block.text, base, c.accent), highlightQuery, c.accentSoft),
                        style = ShiinaType.Body.copy(color = base),
                    )
                }
                is MdBlock.Table -> Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).horizontalScroll(rememberScrollState())) {
                    block.rows.forEachIndexed { r, row ->
                        Row(Modifier.background(if (r == 0) c.fill else Color.Transparent).padding(vertical = 4.dp)) {
                            row.forEach { cell ->
                                // IMP-046: no weight() inside horizontalScroll
                                // (it collapsed columns); bounded cell width +
                                // inline formatting, like other blocks.
                                MarkdownLinkText(annotated = highlighted(inlineAnnotated(cell, base, c.accent), highlightQuery, c.accentSoft), style = ShiinaType.Caption.copy(color = if (r == 0) c.ink else c.ink2, fontWeight = if (r == 0) FontWeight.Bold else FontWeight.Normal), modifier = Modifier.widthIn(88.dp, 220.dp).padding(horizontal = 4.dp))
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
            MD_ORDERED_LIST.matches(trimmed) -> {
                orderedIndex++
                out += MdBlock.ListItem(trimmed.replaceFirst(MD_ORDERED_PREFIX, ""), ordered = true, index = orderedIndex)
                i++
            }
            else -> {
                val para = StringBuilder(trimmed)
                i++
                while (i < lines.size) {
                    val next = lines[i].trim()
                    if (next.isEmpty() || next.startsWith("#") || next.startsWith("```") || next.startsWith(">") ||
                        next.startsWith("- ") || next.startsWith("* ") || MD_ORDERED_LIST.matches(next)) break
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
    // IMP-010: memoize per (text, colors) so a streaming recomposition that
    // re-runs this composable doesn't rebuild spans for unchanged text.
    // IMP-046: code fill rides along so inline code stays themed in dark mode.
    val codeFill = LocalShiinaColors.current.fill
    return remember(text, base, linkColor, codeFill) { buildAnnotated(text, base, linkColor, codeFill) }
}

/**
 * IMP-164: overlays the in-chat search highlight (accent-soft background)
 * on every case-insensitive occurrence of [query] in [annotated]'s rendered
 * text. A blank query returns the input untouched, so the no-search path
 * keeps the exact spans it had before.
 */
private fun highlighted(annotated: AnnotatedString, query: String?, fill: Color): AnnotatedString {
    val ranges = ChatPins.matchRanges(annotated.text, query.orEmpty())
    if (ranges.isEmpty()) return annotated
    return buildAnnotatedString {
        append(annotated.text)
        for (range in ranges) {
            addStyle(SpanStyle(background = fill), range.first, range.last + 1)
        }
        for (annotation in annotated.getStringAnnotations(0, annotated.length)) {
            addStringAnnotation(annotation.tag, annotation.item, annotation.start, annotation.end)
        }
    }
}

/** IMP-164: plain-text twin of [highlighted] for fenced code blocks. */
private fun highlightedText(text: String, query: String?, fill: Color): AnnotatedString {
    val ranges = ChatPins.matchRanges(text, query.orEmpty())
    if (ranges.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        for (range in ranges) {
            addStyle(SpanStyle(background = fill), range.first, range.last + 1)
        }
    }
}

private fun buildAnnotated(text: String, base: Color, linkColor: Color, codeFill: Color): AnnotatedString {
    // Build spans for **bold**, *italic*, `code`, [label](url) and bare URLs.
    return buildAnnotatedString {
        var rest = text
        var guard = 0
        while (rest.isNotEmpty() && guard++ < 200) {
            val bold = MD_BOLD.find(rest)
            val italic = MD_ITALIC.find(rest)
            val code = MD_CODE_SPAN.find(rest)
            val link = MD_LINK.find(rest)
            val bare = MD_BARE_URL.find(rest)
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
                "code" -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeFill)) { append(match.groupValues[1]) }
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

/**
 * IMP-166: previewable artifact kinds from a fenced block's language/body.
 *
 * Detection never fires on plain text or ordinary code: an unlabelled block
 * only counts when its body actually opens like that artifact, and a CSV
 * body needs at least two non-blank lines sharing a comma (or a tab for
 * TSV), so a stray comma in prose cannot turn into a table. HTML bodies
 * that are bare fragments (no doctype or html tag) are still previewable
 * under an explicit html label and get wrapped in a minimal document.
 */
internal fun artifactKind(lang: String, body: String): String? {
    val l = lang.lowercase().trim()
    val b = body.trimStart().lowercase()
    return when {
        l == "svg" -> "svg"
        l == "html" || l == "htm" || l == "xhtml" -> "html"
        l == "mermaid" || l == "mmd" -> "mermaid"
        l == "csv" || l == "tsv" -> "csv"
        // A known other language is never sniffed into an artifact.
        l.isNotEmpty() -> null
        b.startsWith("<svg") || (b.startsWith("<?xml") && b.contains("<svg")) -> "svg"
        b.startsWith("<!doctype html") || b.startsWith("<html") -> "html"
        b.startsWith("graph ") || b.startsWith("flowchart") ||
            b.startsWith("sequencediagram") || b.startsWith("classdiagram") ||
            b.startsWith("statediagram") || b.startsWith("erdiagram") ||
            b.startsWith("gantt") || b.startsWith("journey") ||
            b.startsWith("pie") || b.startsWith("gitgraph") -> "mermaid"
        looksLikeDelimited(body) -> "csv"
        else -> null
    }
}

private fun looksLikeDelimited(body: String): Boolean {
    // Count fields through parseCsv so quoted commas/newlines do not
    // inflate a row's separator count (IMP-166 verify: raw counting
    // rejected "a,b",c / 1,2 whose quoted comma made counts 2 vs 1).
    val lines = body.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    if (lines.size < 2) return false
    fun shaped(sep: Char): Boolean {
        val widths = lines.map { parseCsv(it, sep).firstOrNull()?.size ?: 0 }
        return widths.all { it >= 2 } && widths.distinct().size == 1
    }
    return shaped(',') || shaped('\t')
}

/** IMP-166: file name + mime an artifact exports/saves under. */
internal fun artifactFileName(kind: String): Pair<String, String> = when (kind.lowercase()) {
    "svg" -> "artifact.svg" to "image/svg+xml"
    "mermaid" -> "diagram.mmd" to "text/plain"
    "csv" -> "data.csv" to "text/csv"
    "html" -> "artifact.html" to "text/html"
    else -> "artifact.txt" to "text/plain"
}

private fun escapeHtml(text: String): String =
    text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

/** IMP-166: parses CSV text into rows (quoted fields may contain commas/newlines). */
internal fun parseCsv(body: String, delimiter: Char = ','): List<List<String>> {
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
            ch == delimiter -> endField()
            ch == '\n' -> endRow()
            ch == '\r' -> Unit
            else -> field.append(ch)
        }
        i++
    }
    if (field.isNotEmpty() || row.isNotEmpty()) endRow()
    return rows.filter { it.any { cell -> cell.isNotBlank() } }
}

/**
 * IMP-166: HTML document for the sandboxed preview (scripts stay disabled).
 * HTML fragments get a minimal themed shell so they render standalone;
 * CSV/TSV become a native-looking table so the preview reads as data, not
 * a web page; Mermaid shows its source with an explicit offline note
 * (no renderer is bundled and no dependency is added for it).
 */
internal fun artifactDocument(kind: String, body: String): String = when (kind) {
    "svg" -> "<!doctype html><html><head><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"></head>" +
        "<body style=\"margin:0;text-align:center\">$body</body></html>"
    "mermaid" -> "<!doctype html><html><head><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"></head>" +
        "<body style=\"margin:12px\"><pre style=\"font-family:monospace;font-size:13px;white-space:pre-wrap\">${escapeHtml(body)}</pre>" +
        "<p style=\"font-family:sans-serif;color:#666;font-size:12px;line-height:1.4\">Mermaid diagram source. No offline Mermaid renderer is bundled, so this preview shows the source instead of a rendered diagram. Use Copy or Export to view it in a Mermaid-capable tool.</p></body></html>"
    "csv" -> {
        val delimiter = if (body.lineSequence().firstOrNull().orEmpty().contains('\t')) '\t' else ','
        val rows = parseCsv(body, delimiter)
        val cells = rows.joinToString("") { r ->
            "<tr>" + r.joinToString("") { cell ->
                "<td style=\"border:1px solid #ccc;padding:4px 8px;font-family:sans-serif;font-size:13px;color:#222;background:#fff\">${escapeHtml(cell)}</td>"
            } + "</tr>"
        }
        "<!doctype html><html><head><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"></head>" +
            "<body style=\"margin:0\"><div style=\"overflow:auto\"><table style=\"border-collapse:collapse\">$cells</table></div></body></html>"
    }
    else -> if (body.trimStart().lowercase().startsWith("<!doctype html") || body.trimStart().lowercase().startsWith("<html")) body
        else "<!doctype html><html><head><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"></head><body>$body</body></html>"
}

/**
 * IMP-166: sandboxed artifact preview — JavaScript disabled, no file or
 * content access, loads the snippet as a data document, and destroys the
 * WebView on release. A Source toggle swaps the rendered preview for the
 * raw snippet. Actions: Copy, Export (share sheet), Open in browser
 * (HTML/SVG temp file handed to the system browser), and Save as Mini App
 * where a Mini Apps store exists.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArtifactPreviewSheet(kind: String, body: String, onDismiss: () -> Unit) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saved by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    var showSource by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = c.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    kind.uppercase(), style = ShiinaType.Title, color = c.ink,
                    modifier = Modifier.weight(1f).testTag("chat/artifact-preview-title"),
                )
                Icon(
                    ShiinaIcons.Close, contentDescription = "Close preview", tint = c.ink3,
                    modifier = Modifier.size(48.dp)
                        .clickable(role = androidx.compose.ui.semantics.Role.Button) { onDismiss() }
                        .testTag("chat/artifact-preview-close"),
                )
            }
            Spacer(Modifier.height(8.dp))
            if (showSource) {
                Text(
                    body, style = ShiinaType.Hint.copy(fontFamily = FontFamily.Monospace, color = c.ink2),
                    modifier = Modifier.fillMaxWidth().height(420.dp)
                        .background(c.fill, RoundedCornerShape(10.dp))
                        .horizontalScroll(rememberScrollState())
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp)
                        .testTag("chat/artifact-source"),
                )
            } else {
                AndroidView(
                    factory = { ctx ->
                        android.webkit.WebView(ctx).apply {
                            settings.javaScriptEnabled = false
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            @Suppress("DEPRECATION")
                            settings.allowFileAccessFromFileURLs = false
                            @Suppress("DEPRECATION")
                            settings.allowUniversalAccessFromFileURLs = false
                            settings.domStorageEnabled = false
                            // IMP-166 verify: keep navigation inside the
                            // sandboxed preview — a tapped link must not
                            // turn the sheet into a general browser.
                            webViewClient = object : android.webkit.WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: android.webkit.WebView,
                                    request: android.webkit.WebResourceRequest,
                                ): Boolean = true
                            }
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            setBackgroundColor(android.graphics.Color.TRANSPARENT)
                            loadDataWithBaseURL(null, artifactDocument(kind, body), "text/html", "utf-8", null)
                        }
                    },
                    onRelease = { it.destroy() },
                    modifier = Modifier.fillMaxWidth().height(420.dp).testTag("chat/artifact-preview"),
                )
            }
            Spacer(Modifier.height(8.dp))
            // IMP-166: actions wrap/scroll instead of clipping off a
            // 360dp screen (html/svg shows five labels here; a plain Row
            // pushed the last ones out of reach).
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.horizontalScroll(rememberScrollState()).fillMaxWidth(),
            ) {
                Text(
                    if (showSource) "Preview" else "Source", style = ShiinaType.Caption, color = c.accent,
                    modifier = Modifier.clickable { showSource = !showSource }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .testTag("chat/artifact-source-toggle"),
                )
                Text(
                    if (copied) "Copied" else "Copy", style = ShiinaType.Caption, color = c.accent,
                    modifier = Modifier.clickable { copyToClipboard(context, body); copied = true }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
                Text(
                    "Export", style = ShiinaType.Caption, color = c.accent,
                    modifier = Modifier.clickable { exportArtifact(context, kind, body) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
                if (kind == "html" || kind == "svg") {
                    Text(
                        "Open in browser", style = ShiinaType.Caption, color = c.accent,
                        modifier = Modifier.clickable { openArtifactInBrowser(context, kind, body) }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                    Text(
                        if (saved) "Saved" else "Save as Mini App", style = ShiinaType.Caption, color = c.accent,
                        modifier = Modifier.clickable {
                            // IMP-166: store write + db init belong off the
                            // main thread; state flips when the IO save returns.
                            if (!saved) scope.launch {
                                val ok = withContext(Dispatchers.IO) {
                                    saveArtifactAsMiniApp(context, kind, body)
                                }
                                if (ok) saved = true
                            }
                        }.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** IMP-166: opens an HTML/SVG artifact temp file in the system browser. */
private fun openArtifactInBrowser(context: Context, kind: String, body: String) {
    val (name, _) = artifactFileName(kind)
    runCatching {
        val dir = java.io.File(context.cacheDir, "artifacts").apply { mkdirs() }
        val file = java.io.File(dir, name)
        file.writeText(if (kind == "svg") artifactDocument(kind, body) else body)
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context.applicationContext, "${context.packageName}.fileprovider", file,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, if (kind == "svg") "image/svg+xml" else "text/html")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Open in browser"))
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
 * IMP-166: saves an HTML/SVG artifact as a Mini App through the real
 * core store (filesDir/miniapps, the same root MiniAppsRuntime uses):
 * manifest plus ui/index.html holding the snippet, origin Own. Runs on
 * the caller (UI) thread only for tiny snippets; the store writes are
 * small files. Returns false (no fake success) when the store is absent
 * or refuses, and the caller then falls back to a saved task so the
 * snippet is never lost.
 *
 * IMP-166 (this pass): go through the process-wide [MiniAppsRuntime]
 * singleton instead of a second hand-built [MiniAppStore] over the same
 * root. A second store instance keeps its own db cache/lock and never
 * fires the singleton's `onChange`, so a saved artifact would not show
 * up in the open Mini Apps list until restart. The singleton's store
 * also gets the normal runtime refresh. Must run off the main thread
 * (disk write + db init); the sheet's click handler launches it on IO.
 */
private suspend fun saveArtifactAsMiniApp(context: Context, kind: String, body: String): Boolean {
    val title = "Artifact ${java.text.SimpleDateFormat("HHmmss", java.util.Locale.US).format(java.util.Date())}"
    val saved = runCatching {
        val page = if (kind == "svg") artifactDocument(kind, body) else body
        val manifest = com.example.shiina.core.miniapp.MiniAppManifest(
            name = title,
            description = "Saved from a chat artifact preview",
            forShiina = "A mini app saved from a chat code-block preview ($kind).",
            ui = "ui/index.html",
        )
        com.example.shiina.miniapps.MiniAppsRuntime.get(context).store.create(
            manifest,
            mapOf("ui/index.html" to page.toByteArray(Charsets.UTF_8)),
            com.example.shiina.core.miniapp.AppOrigin.Own,
            null,
            "Saved from chat preview",
        )
        true
    }.getOrDefault(false)
    if (saved) return true
    // Fallback: keep the snippet as a saved task so it is never lost.
    return runCatching {
        com.example.shiina.tasks.SavedTaskStore.upsert(context, title, body.take(2000))
        true
    }.getOrDefault(false)
}
