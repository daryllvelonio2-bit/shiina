package com.example.shiina.exporting

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * P222 — document writers for [ExportMessage] lists. Pure JVM logic
 * (org.json + java.util.zip only); redaction is the caller's job
 * ([ExportRedactor]) — these writers only honour [ExportOptions] inclusion
 * flags. No PDF writer exists: see [ExportFileFormat.Pdf].
 */
object ExportDocumentBuilder {

    fun bytes(format: ExportFileFormat, messages: List<ExportMessage>, options: ExportOptions): ByteArray =
        when (format) {
            ExportFileFormat.Markdown -> markdown(messages, options).toByteArray(StandardCharsets.UTF_8)
            ExportFileFormat.Json -> json(messages, options).toByteArray(StandardCharsets.UTF_8)
            ExportFileFormat.Html -> html(messages, options).toByteArray(StandardCharsets.UTF_8)
            ExportFileFormat.Docx -> docxBytes(messages, options)
            ExportFileFormat.Pdf -> throw IllegalArgumentException(ExportFileFormat.PDF_UNAVAILABLE_REASON)
        }

    /** Human-readable preview. For Docx this is the document's paragraph text (the .docx itself is binary). */
    fun previewText(format: ExportFileFormat, messages: List<ExportMessage>, options: ExportOptions): String =
        when (format) {
            ExportFileFormat.Markdown -> markdown(messages, options)
            ExportFileFormat.Json -> json(messages, options)
            ExportFileFormat.Html -> html(messages, options)
            ExportFileFormat.Docx -> plainLines(messages, options).joinToString("\n")
            ExportFileFormat.Pdf -> ExportFileFormat.PDF_UNAVAILABLE_REASON
        }

    /** Real .docx wrapping a single report text (P224). */
    fun reportDocxBytes(reportText: String): ByteArray =
        docxBytes(listOf(ExportMessage(role = "Report", text = reportText)), ExportOptions())

    fun fileName(baseName: String, format: ExportFileFormat): String = "$baseName.${format.extension}"

    // -- Markdown ------------------------------------------------------------

    fun markdown(messages: List<ExportMessage>, options: ExportOptions): String {
        val sb = StringBuilder()
        sb.append("# Conversation\n")
        for (msg in messages) {
            sb.append("\n## ").append(roleLabel(msg.role))
            metaSuffix(msg, options)?.let { sb.append(" — ").append(it) }
            sb.append("\n\n").append(msg.text.trim())
            appendExtras(sb, msg, options, markdown = true)
            sb.append("\n")
        }
        return sb.toString()
    }

    // -- JSON (org.json) ------------------------------------------------------

    fun json(messages: List<ExportMessage>, options: ExportOptions): String {
        val arr = JSONArray()
        for (msg in messages) {
            val obj = JSONObject()
            obj.put("role", msg.role)
            obj.put("text", msg.text)
            if (options.includeTimes) msg.epochMs?.let { obj.put("epochMs", it) }
            if (options.includeModels) msg.model?.let { obj.put("model", it) }
            if (options.includeToolSteps) obj.put("toolSteps", JSONArray(msg.toolSteps))
            if (options.includeAttachments) obj.put("attachments", JSONArray(msg.attachmentNames))
            if (options.includeScreenshots) obj.put("screenshots", JSONArray(msg.screenshotNames))
            arr.put(obj)
        }
        val root = JSONObject()
        root.put("format", "shiina-conversation-export-v1")
        root.put("messageCount", messages.size)
        root.put("messages", arr)
        return root.toString(2)
    }

    // -- HTML (escaped, self-contained) --------------------------------------

    fun html(messages: List<ExportMessage>, options: ExportOptions): String {
        val sb = StringBuilder()
        sb.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n")
        sb.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n")
        sb.append("<title>Conversation export</title>\n<style>")
        sb.append("body{font-family:-apple-system,'Segoe UI',Roboto,sans-serif;margin:24px auto;max-width:760px;padding:0 16px;color:#1c1c1e;line-height:1.55}")
        sb.append("h1{font-size:22px}h2{font-size:16px;margin:24px 0 8px;color:#3a3a3c}")
        sb.append(".meta{color:#8a8a8e;font-size:13px}pre{white-space:pre-wrap;font-family:inherit;margin:0}")
        sb.append(".tools,.files{color:#5f6068;font-size:13px}ul{margin:4px 0;padding-left:20px}</style>\n</head>\n<body>\n")
        sb.append("<h1>Conversation</h1>\n")
        for (msg in messages) {
            sb.append("<h2>").append(escapeHtml(roleLabel(msg.role))).append("</h2>\n")
            metaSuffix(msg, options)?.let {
                sb.append("<p class=\"meta\">").append(escapeHtml(it)).append("</p>\n")
            }
            sb.append("<pre>").append(escapeHtml(msg.text.trim())).append("</pre>\n")
            if (options.includeToolSteps && msg.toolSteps.isNotEmpty()) {
                sb.append("<div class=\"tools\"><strong>Tool steps</strong><ul>")
                msg.toolSteps.forEach { sb.append("<li>").append(escapeHtml(it)).append("</li>") }
                sb.append("</ul></div>\n")
            }
            if (options.includeAttachments && msg.attachmentNames.isNotEmpty()) {
                sb.append("<p class=\"files\">Attachments: ")
                    .append(escapeHtml(msg.attachmentNames.joinToString(", "))).append("</p>\n")
            }
            if (options.includeScreenshots && msg.screenshotNames.isNotEmpty()) {
                sb.append("<p class=\"files\">Screenshots: ")
                    .append(escapeHtml(msg.screenshotNames.joinToString(", "))).append("</p>\n")
            }
        }
        sb.append("</body>\n</html>\n")
        return sb.toString()
    }

    // -- DOCX (real zip: [Content_Types].xml, _rels/.rels, word/document.xml) --

    fun docxBytes(messages: List<ExportMessage>, options: ExportOptions): ByteArray {
        val documentXml = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n")
            append("<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>")
            paragraph("Conversation", bold = true, sizeHalfPoints = 36)
            for (line in plainLines(messages, options)) {
                val isHeading = line.startsWith("## ")
                paragraph(
                    text = if (isHeading) line.removePrefix("## ") else line,
                    bold = isHeading,
                    sizeHalfPoints = if (isHeading) 28 else 22,
                )
            }
            append("<w:sectPr/></w:body></w:document>")
        }
        val contentTypes = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n" +
            "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
            "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
            "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
            "<Override PartName=\"/word/document.xml\" " +
            "ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>"
        val rels = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n" +
            "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" " +
            "Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" " +
            "Target=\"word/document.xml\"/></Relationships>"
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { zip ->
            zip.putNextEntry(ZipEntry("[Content_Types].xml"))
            zip.write(contentTypes.toByteArray(StandardCharsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("_rels/.rels"))
            zip.write(rels.toByteArray(StandardCharsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.write(documentXml.toByteArray(StandardCharsets.UTF_8))
            zip.closeEntry()
        }
        return buffer.toByteArray()
    }

    // -- shared helpers --------------------------------------------------------

    /** Paragraph lines for the Docx body / preview: "## Role — meta" headings plus body lines. */
    fun plainLines(messages: List<ExportMessage>, options: ExportOptions): List<String> {
        val lines = mutableListOf<String>()
        for (msg in messages) {
            val heading = StringBuilder("## ").append(roleLabel(msg.role))
            metaSuffix(msg, options)?.let { heading.append(" — ").append(it) }
            lines += heading.toString()
            lines += msg.text.trim().split("\n")
            if (options.includeToolSteps) msg.toolSteps.forEach { lines += "• $it" }
            if (options.includeAttachments && msg.attachmentNames.isNotEmpty()) {
                lines += "Attachments: ${msg.attachmentNames.joinToString(", ")}"
            }
            if (options.includeScreenshots && msg.screenshotNames.isNotEmpty()) {
                lines += "Screenshots: ${msg.screenshotNames.joinToString(", ")}"
            }
        }
        return lines
    }

    private fun appendExtras(sb: StringBuilder, msg: ExportMessage, options: ExportOptions, markdown: Boolean) {
        if (options.includeToolSteps && msg.toolSteps.isNotEmpty()) {
            sb.append("\n\n_Tool steps_\n")
            msg.toolSteps.forEach { sb.append(if (markdown) "- " else "").append(it).append("\n") }
        }
        if (options.includeAttachments && msg.attachmentNames.isNotEmpty()) {
            sb.append("\nAttachments: ").append(msg.attachmentNames.joinToString(", "))
        }
        if (options.includeScreenshots && msg.screenshotNames.isNotEmpty()) {
            sb.append("\nScreenshots: ").append(msg.screenshotNames.joinToString(", "))
        }
    }

    private fun metaSuffix(msg: ExportMessage, options: ExportOptions): String? {
        val parts = mutableListOf<String>()
        if (options.includeTimes) msg.epochMs?.let { parts += formatTime(it) }
        if (options.includeModels) msg.model?.takeIf { it.isNotBlank() }?.let { parts += it }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    private fun formatTime(epochMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(epochMs))

    private fun roleLabel(role: String): String =
        role.trim().replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }

    private fun StringBuilder.paragraph(text: String, bold: Boolean, sizeHalfPoints: Int) {
        append("<w:p><w:pPr><w:rPr><w:sz w:val=\"").append(sizeHalfPoints).append("\"/></w:rPr></w:pPr><w:r>")
        if (bold) append("<w:rPr><w:b/></w:rPr>")
        append("<w:t xml:space=\"preserve\">").append(escapeXml(text)).append("</w:t></w:r></w:p>")
    }

    fun escapeHtml(text: String): String = buildString(text.length) {
        for (ch in text) when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&#39;")
            else -> append(ch)
        }
    }

    fun escapeXml(text: String): String = buildString(text.length) {
        for (ch in text) when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&apos;")
            else -> append(ch)
        }
    }
}
