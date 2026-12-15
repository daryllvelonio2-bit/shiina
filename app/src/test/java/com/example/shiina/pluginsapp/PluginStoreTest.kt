package com.example.shiina.pluginsapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * JVM tests for the pure filesystem half of [PluginStore] (P206–P210):
 * [PluginStore.entryFor] manifest parsing over a real temp directory,
 * [PluginPrefs.isEnabled] default-on semantics, and the package-internal
 * name sanitisers.
 *
 * The Context halves (scan root creation, SAF tree/zip import with
 * ContentResolver, delete under filesDir) need Android and are
 * harness-only (see .verify/eval-harness.md).
 */
class PluginStoreTest {

    private fun tempDir(): File = Files.createTempDirectory("plugin-test").toFile()

    @Test
    fun entryForReadsManifestFieldsVerbatim() {
        val root = tempDir()
        try {
            val dir = File(root, "hello-plugin").apply { mkdirs() }
            File(dir, "manifest.json").writeText(
                """{"name":"Hello","version":"1.2.3","description":"Says hi","entry":"main.js"}""",
            )
            File(dir, "main.js").writeText("// hi")
            File(dir, "extra").apply { mkdirs() }
            File(dir, "extra/data.txt").writeText("data")

            val entry = PluginStore.entryFor(dir)
            assertEquals("hello-plugin", entry.dirName)
            assertEquals("Hello", entry.name)
            assertEquals("1.2.3", entry.version)
            assertEquals("Says hi", entry.description)
            assertEquals("main.js", entry.entry)
            assertTrue(entry.hasManifest)
            assertEquals(3, entry.fileCount)
            assertTrue(entry.manifestRaw!!.contains("Hello"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun entryForWithoutManifestFallsBackToDirName() {
        val root = tempDir()
        try {
            val dir = File(root, "bare-plugin").apply { mkdirs() }
            File(dir, "script.js").writeText("// x")
            val entry = PluginStore.entryFor(dir)
            assertEquals("bare-plugin", entry.name)
            assertEquals("", entry.version)
            assertEquals("", entry.description)
            assertEquals("", entry.entry)
            assertFalse(entry.hasManifest)
            assertEquals(null, entry.manifestRaw)
            assertEquals(1, entry.fileCount)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun entryForWithBlankManifestNameFallsBackToDirName() {
        val root = tempDir()
        try {
            val dir = File(root, "blanky").apply { mkdirs() }
            File(dir, "manifest.json").writeText("""{"name":"  ","version":"9"}""")
            val entry = PluginStore.entryFor(dir)
            assertEquals("blanky", entry.name)
            assertEquals("9", entry.version)
            assertTrue(entry.hasManifest)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun entryForWithCorruptManifestKeepsDirNameAndHonestCount() {
        val root = tempDir()
        try {
            val dir = File(root, "broken").apply { mkdirs() }
            File(dir, "manifest.json").writeText("not json")
            val entry = PluginStore.entryFor(dir)
            assertEquals("broken", entry.name)
            assertTrue(entry.hasManifest)
            assertEquals("not json", entry.manifestRaw)
            assertEquals(1, entry.fileCount)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun isEnabledDefaultsToTrueWhenAbsent() {
        assertTrue(PluginPrefs.isEnabled(emptyMap(), "anything"))
        assertTrue(PluginPrefs.isEnabled(mapOf("a" to true), "a"))
        assertFalse(PluginPrefs.isEnabled(mapOf("a" to false), "a"))
        // Opt-out model: an unrelated plugin's entry must not disable this one.
        assertTrue(PluginPrefs.isEnabled(mapOf("other" to false), "mine"))
    }

    @Test
    fun safeDirNameSanitisesAndCaps() {
        assertEquals("my-plugin", PluginStore.safeDirName("my-plugin"))
        assertEquals("a_b_c", PluginStore.safeDirName("a/b c"))
        assertEquals("plugin", PluginStore.safeDirName("..."))
        assertEquals("plugin", PluginStore.safeDirName("   "))
        assertEquals(80, PluginStore.safeDirName("x".repeat(120)).length)
    }

    @Test
    fun safeEntryNameTakesOnlyTheBaseName() {
        assertEquals("file.txt", PluginStore.safeEntryName("a/b/file.txt"))
        assertEquals("file.txt", PluginStore.safeEntryName("""a\b\file.txt"""))
        assertEquals("file", PluginStore.safeEntryName(""))
        assertEquals("file", PluginStore.safeEntryName("/"))
    }
}
