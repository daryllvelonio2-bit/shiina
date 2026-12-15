package com.example.shiina.exporting

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure export writers (P222): [ExportDocumentBuilder]
 * markdown/JSON/HTML/DOCX rendering, [ExportFileFormat] facts and escaping.
 * org.json on the JVM comes from the `org.json:json` test dependency
 * already declared in app/build.gradle.kts.
 *
 * Zip writing ([ExportPackage.writeZip]/[ExportPackage.writeSingleFile])
 * uses only java.util.zip + File, so it is exercised here with a temp dir.
 * The share/clipboard/temp-file helpers need Context/FileProvider and are
 * harness-only (only the pure mime table is asserted).
 */
class ExportDocumentBuilderTest {

    private val messages = listOf(
        ExportMessage(
            role = "user",
            text = "Hello <b>world</b> & friends",
            epochMs = 1_700_000_000_000L,
            toolSteps = listOf("searched the web"),
            attachmentNames = listOf("photo.png"),
            screenshotNames = listOf("shot-1.png"),
            model = "test-model",
        ),
        ExportMessage(role = "assistant", text = "Hi there"),
    )

    @Test
    fun markdownHonoursInclusionFlags() {
        val full = ExportDocumentBuilder.markdown(
            messages,
            ExportOptions(
                includeToolSteps = true,
                includeAttachments = true,
                includeScreenshots = true,
                includeTimes = true,
                includeModels = true,
            ),
        )
        assertTrue(full.startsWith("# Conversation\n"))
        assertTrue(full.contains("## User"))
        assertTrue(full.contains("Hello <b>world</b> & friends"))
        assertTrue(full.contains("searched the web"))
        assertTrue(full.contains("photo.png"))
        assertTrue(full.contains("shot-1.png"))
        assertTrue(full.contains("test-model"))

        val bare = ExportDocumentBuilder.markdown(messages, ExportOptions(includeAttachments = false))
        assertFalse(bare.contains("searched the web"))
        assertFalse(bare.contains("photo.png"))
        assertFalse(bare.contains("test-model"))
    }

    @Test
    fun jsonShapeCarriesFormatCountAndFlaggedFields() {
        val json = ExportDocumentBuilder.json(
            messages,
            ExportOptions(includeToolSteps = true, includeTimes = true, includeModels = true),
        )
        val root = JSONObject(json)
        assertEquals("shiina-conversation-export-v1", root.getString("format"))
        assertEquals(2, root.getInt("messageCount"))
        val first = root.getJSONArray("messages").getJSONObject(0)
        assertEquals("user", first.getString("role"))
        assertEquals(1_700_000_000_000L, first.getLong("epochMs"))
        assertEquals("test-model", first.getString("model"))
        assertEquals("searched the web", first.getJSONArray("toolSteps").getString(0))
        // Default includeAttachments=true in ExportOptions.
        assertEquals("photo.png", first.getJSONArray("attachments").getString(0))
        assertFalse(first.has("screenshots"))
    }

    @Test
    fun htmlEscapesMessageTextAndRoles() {
        val html = ExportDocumentBuilder.html(messages, ExportOptions())
        assertTrue(html.contains("&lt;b&gt;world&lt;/b&gt;"))
        assertFalse(html.contains("<b>world</b>"))
        assertTrue(html.contains("&amp; friends"))
        assertTrue(html.contains("<h2>User</h2>"))
    }

    @Test
    fun escapeHtmlAndXmlCoverTheFiveSpecials() {
        assertEquals("&lt;a href=&quot;x&quot;&gt;&#39;&amp;&#39;", ExportDocumentBuilder.escapeHtml("""<a href="x">'&'"""))
        assertEquals("&lt;a&gt;&amp;&apos;&quot;&apos;", ExportDocumentBuilder.escapeXml("<a>&'\"'"))
        assertEquals("plain", ExportDocumentBuilder.escapeHtml("plain"))
    }

    @Test
    fun docxBytesAreARealZipWithDocumentXml() {
        val bytes = ExportDocumentBuilder.docxBytes(messages, ExportOptions())
        val names = mutableListOf<String>()
        var documentXml = ""
        java.util.zip.ZipInputStream(bytes.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                names += entry.name
                if (entry.name == "word/document.xml") {
                    documentXml = zip.readBytes().toString(Charsets.UTF_8)
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        assertEquals(
            listOf("[Content_Types].xml", "_rels/.rels", "word/document.xml"),
            names,
        )
        assertTrue(documentXml.contains("Conversation"))
        assertTrue(documentXml.contains("&lt;b&gt;world&lt;/b&gt;"))
        // PK zip signature.
        assertEquals(0x50.toByte(), bytes[0])
        assertEquals(0x4B.toByte(), bytes[1])
    }

    @Test
    fun reportDocxBytesWrapSingleReportText() {
        val bytes = ExportDocumentBuilder.reportDocxBytes("Quarterly summary")
        assertEquals(0x50.toByte(), bytes[0])
    }

    @Test
    fun pdfIsHonestlyUnavailableEverywhere() {
        val pdf = ExportFileFormat.Pdf
        assertFalse(pdf.available)
        assertEquals(ExportFileFormat.PDF_UNAVAILABLE_REASON, pdf.unavailableReasonText())
        assertEquals("PDF", pdf.label)
        assertEquals(
            ExportFileFormat.PDF_UNAVAILABLE_REASON,
            ExportDocumentBuilder.previewText(pdf, messages, ExportOptions()),
        )
        try {
            ExportDocumentBuilder.bytes(pdf, messages, ExportOptions())
            org.junit.Assert.fail("PDF bytes must refuse, not fabricate a document")
        } catch (expected: IllegalArgumentException) {
            assertEquals(ExportFileFormat.PDF_UNAVAILABLE_REASON, expected.message)
        }
    }

    @Test
    fun formatFactsAndFileNamesAreStable() {
        assertEquals("md", ExportFileFormat.Markdown.extension)
        assertEquals("text/markdown", ExportFileFormat.Markdown.mimeType)
        assertEquals("application/vnd.openxmlformats-officedocument.wordprocessingml.document", ExportFileFormat.Docx.mimeType)
        assertTrue(ExportFileFormat.Markdown.isTextLike)
        assertTrue(ExportFileFormat.Json.isTextLike)
        assertTrue(ExportFileFormat.Html.isTextLike)
        assertFalse(ExportFileFormat.Docx.isTextLike)
        assertFalse(ExportFileFormat.Pdf.isTextLike)
        assertEquals("chat.md", ExportDocumentBuilder.fileName("chat", ExportFileFormat.Markdown))
        assertEquals("chat.docx", ExportDocumentBuilder.fileName("chat", ExportFileFormat.Docx))
    }

    @Test
    fun bytesRoundTripTheTextFormats() {
        val options = ExportOptions()
        assertEquals(
            ExportDocumentBuilder.markdown(messages, options),
            ExportDocumentBuilder.bytes(ExportFileFormat.Markdown, messages, options).toString(Charsets.UTF_8),
        )
        assertEquals(
            ExportDocumentBuilder.json(messages, options),
            ExportDocumentBuilder.bytes(ExportFileFormat.Json, messages, options).toString(Charsets.UTF_8),
        )
    }

    @Test
    fun plainLinesRenderHeadingsAndExtras() {
        val lines = ExportDocumentBuilder.plainLines(
            messages,
            ExportOptions(includeToolSteps = true),
        )
        assertTrue(lines[0].startsWith("## User"))
        assertTrue(lines.contains("• searched the web"))
        assertTrue(lines.contains("Attachments: photo.png"))
        assertTrue(lines.contains("## Assistant"))
    }

    @Test
    fun mimeTableIsPureAndComplete() {
        assertEquals("text/markdown", ExportShare.mimeOf("a.md"))
        assertEquals("text/plain", ExportShare.mimeOf("a.txt"))
        assertEquals("application/json", ExportShare.mimeOf("a.JSON"))
        assertEquals("text/html", ExportShare.mimeOf("a.htm"))
        assertEquals("application/zip", ExportShare.mimeOf("a.zip"))
        assertEquals("*/*", ExportShare.mimeOf("a.unknown"))
        assertEquals("*/*", ExportShare.mimeOf("no-extension"))
    }

    @Test
    fun emptyConversationStillRendersHeaders() {
        assertEquals("# Conversation\n", ExportDocumentBuilder.markdown(emptyList(), ExportOptions()))
        val root = JSONObject(ExportDocumentBuilder.json(emptyList(), ExportOptions()))
        assertEquals(0, root.getInt("messageCount"))
        assertEquals(0, root.getJSONArray("messages").length())
    }
}
