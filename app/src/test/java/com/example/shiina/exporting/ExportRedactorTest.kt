package com.example.shiina.exporting

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipInputStream

/**
 * JVM tests for [ExportRedactor] (P222), [ExportPackage] zip bundling and
 * [buildExportManifest]/[exportMessageId] hashing. All are pure JVM
 * (org.json + java.util.zip + java.security), so they run without Android.
 */
class ExportRedactorTest {

    @Test
    fun literalSecretsAreMaskedLongestFirst() {
        val out = ExportRedactor.redact(
            "the token is sk-live-abcdefghij ok",
            secretValues = listOf("sk-live-abcdefghij"),
        )
        assertEquals("the token is *** ok", out)
    }

    @Test
    fun literalSecretsShorterThanFourCharsAreIgnored() {
        // The >=4 guard keeps short common words from being mangled everywhere.
        assertEquals("a cat sat", ExportRedactor.redact("a cat sat", secretValues = listOf("cat")))
    }

    @Test
    fun credentialShapesAreAlwaysMasked() {
        assertEquals(
            "Authorization: ***",
            ExportRedactor.redact("Authorization: abcdefghij"),
        )
        assertEquals("Bearer ***", ExportRedactor.redact("Bearer abcdefghij123"))
        assertEquals("api_key=***", ExportRedactor.redact("api_key=supersecretvalue"))
        assertEquals("password: ***", ExportRedactor.redact("password: hunter2value"))
        assertEquals("token=***", ExportRedactor.redact("token=abc12345"))
    }

    @Test
    fun knownKeyShapesAreMaskedWithoutHostSecrets() {
        assertFalse(ExportRedactor.redact("key sk-abcdefghij1234 end").contains("sk-abcdefghij1234"))
        assertFalse(
            ExportRedactor.redact("jwt eyJhYmNkZWZnaA.eyJhYmNkZWZnaA.signature1 end")
                .contains("eyJhYmNkZWZnaA"),
        )
        assertFalse(ExportRedactor.redact("gh ghp_abcdefghij1234").contains("ghp_abcdefghij1234"))
        assertFalse(ExportRedactor.redact("aws AKIAIOSFODNN7EXAMPLE end").contains("AKIAIOSFODNN7EXAMPLE"))
        // Slack shape needs >=8 chars after the prefix dash group.
        assertFalse(ExportRedactor.redact("slack xoxb-1234567890-abcd").contains("xoxb-"))
    }

    @Test
    fun innocuousTextSurvivesUntouched() {
        val text = "Call me maybe at the usual place, token of appreciation included"
        // "token of" has no :/= after the word, so the key-value rule must not fire.
        assertEquals(text, ExportRedactor.redact(text))
    }

    @Test
    fun piiIsMaskedOnlyWhenHidePiiIsOn() {
        val text = "mail ana@example.com or call +63 917 123 4567"
        assertEquals(text, ExportRedactor.redact(text, hidePii = false))
        val masked = ExportRedactor.redact(text, hidePii = true)
        assertFalse(masked.contains("ana@example.com"))
        assertFalse(masked.contains("917 123 4567"))
        assertEquals("mail *** or call ***", masked)

        val phLocal = ExportRedactor.redact("ring 09171234567 today", hidePii = true)
        assertEquals("ring *** today", phLocal)
        val dashed = ExportRedactor.redact("ring 555-123-4567 today", hidePii = true)
        assertEquals("ring *** today", dashed)
    }

    @Test
    fun redactMessagesCoversEveryTextField() {
        val messages = listOf(
            ExportMessage(
                role = "user",
                text = "my key is sk-abcdefghij1234",
                toolSteps = listOf("ran with token=abc12345"),
                attachmentNames = listOf("sk-abcdefghij1234.png"),
                screenshotNames = listOf("shot.png"),
                model = "sk-abcdefghij1234-model",
            ),
        )
        val redacted = ExportRedactor.redactMessages(messages, ExportOptions(hidePii = true))
        val only = redacted.single()
        assertFalse(only.text.contains("sk-"))
        assertFalse(only.toolSteps.single().contains("abc12345"))
        assertFalse(only.attachmentNames.single().contains("sk-"))
        assertEquals(listOf("shot.png"), only.screenshotNames)
        assertFalse(only.model!!.contains("sk-"))
        // Role is not a text-bearing field and must stay verbatim.
        assertEquals("user", only.role)
    }

    // -------------------------------------------------------------- manifest

    @Test
    fun exportMessageIdIsStableContentDerivedAndTextFree() {
        val msg = ExportMessage(role = "user", text = "hello", epochMs = 42L)
        val id = exportMessageId(0, msg)
        assertEquals(id, exportMessageId(0, msg))
        assertEquals(64, id.length)
        assertFalse(id.contains("hello"))
        // Index and content both feed the hash.
        assertFalse(id == exportMessageId(1, msg))
        assertFalse(id == exportMessageId(0, msg.copy(text = "goodbye")))
    }

    @Test
    fun manifestJsonCarriesCountsFilesAndOptions() {
        val messages = listOf(ExportMessage(role = "user", text = "hi"))
        val manifest = buildExportManifest(
            messages = messages,
            options = ExportOptions(includeTimes = true),
            files = listOf(
                ExportFileEntry("conversation.md", "md", 10L, "abc123"),
                ExportFileEntry("conversation.json", "json", 20L, "def456"),
                ExportFileEntry("conversation.md", "md", 10L, "abc123"),
            ),
            generatedAtEpochMs = 999L,
        )
        assertEquals(1, manifest.messageCount)
        assertEquals(listOf("md", "json"), manifest.formats)
        val root = JSONObject(manifest.toJson())
        assertEquals("Shiina", root.getString("app"))
        assertEquals(999L, root.getLong("generatedAtEpochMs"))
        assertEquals(1, root.getInt("messageCount"))
        assertEquals(3, root.getJSONArray("files").length())
        assertTrue(root.getJSONObject("options").getBoolean("includeTimes"))
        assertFalse(root.getJSONObject("options").getBoolean("hidePii"))
        assertEquals(64, root.getJSONArray("messageIds").getString(0).length)
    }

    // ---------------------------------------------------------------- package

    @Test
    fun entriesForSkipsPdfAndDedupesFormats() {
        val entries = ExportPackage.entriesFor(
            messages = listOf(ExportMessage(role = "user", text = "hi")),
            options = ExportOptions(),
            formats = listOf(
                ExportFileFormat.Markdown,
                ExportFileFormat.Pdf,
                ExportFileFormat.Markdown,
                ExportFileFormat.Json,
            ),
            baseName = "chat",
        )
        assertEquals(listOf("chat.md", "chat.json"), entries.map { it.first })
    }

    @Test
    fun writeZipProducesEntriesPlusManifestWithHashes() {
        val dir = Files.createTempDirectory("export-pkg-test").toFile()
        try {
            val target = File(dir, "bundle.zip")
            val written = ExportPackage.writeZip(
                target = target,
                messages = listOf(ExportMessage(role = "user", text = "hi")),
                options = ExportOptions(),
                formats = listOf(ExportFileFormat.Markdown, ExportFileFormat.Pdf),
                baseName = "chat",
                generatedAtEpochMs = 7L,
            )
            assertEquals(target, written)
            val names = mutableListOf<String>()
            var manifestText = ""
            ZipInputStream(target.inputStream()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    names += entry.name
                    if (entry.name == ExportPackage.MANIFEST_NAME) {
                        manifestText = zip.readBytes().toString(Charsets.UTF_8)
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
            assertEquals(listOf("chat.md", "manifest.json"), names)
            val manifest = JSONObject(manifestText)
            val fileEntry = manifest.getJSONArray("files").getJSONObject(0)
            assertEquals("chat.md", fileEntry.getString("name"))
            assertEquals("md", fileEntry.getString("format"))
            assertTrue(fileEntry.getLong("sizeBytes") > 0)
            assertEquals(64, fileEntry.getString("sha256").length)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun writeSingleFileRefusesPdfAndWritesAvailableFormats() {
        val dir = Files.createTempDirectory("export-single-test").toFile()
        try {
            try {
                ExportPackage.writeSingleFile(
                    dir = dir,
                    baseName = "chat",
                    format = ExportFileFormat.Pdf,
                    messages = listOf(ExportMessage(role = "user", text = "hi")),
                    options = ExportOptions(),
                )
                org.junit.Assert.fail("PDF single-file export must refuse")
            } catch (expected: IllegalArgumentException) {
                assertEquals(ExportFileFormat.PDF_UNAVAILABLE_REASON, expected.message)
            }
            val file = ExportPackage.writeSingleFile(
                dir = dir,
                baseName = "chat",
                format = ExportFileFormat.Markdown,
                messages = listOf(ExportMessage(role = "user", text = "hi")),
                options = ExportOptions(),
            )
            assertEquals(File(dir, "chat.md"), file)
            assertTrue(file.readText().contains("hi"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
