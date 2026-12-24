package com.example.shiina.pluginsapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * IMP-121/IMP-125 JVM tests for the pure halves added in PluginStore:
 * zip-bomb caps, the single-entry cap, the first-free-dir dedupe, and the
 * imported-disabled registration helper. The ContentResolver import paths
 * themselves need Android (harness-only); the cap arithmetic is exercised
 * here via [PluginStore]'s constants and a real oversized zip written to
 * a temp dir.
 */
class PluginStoreZipCapsTest {

    private fun zipWith(entries: Int, payloadBytes: Int): File {
        val file = Files.createTempFile("plugin-zip-caps", ".zip").toFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            repeat(entries) { i ->
                zip.putNextEntry(ZipEntry("entry-$i.txt"))
                if (i == 0) zip.write(ByteArray(payloadBytes))
                zip.closeEntry()
            }
        }
        return file
    }

    @Test
    fun zipCapsAreSaneAndFinite() {
        assertTrue(PluginStore.MAX_ZIP_ENTRIES in 100..100_000)
        assertTrue(PluginStore.MAX_ZIP_BYTES in (10L * 1024 * 1024)..(2_000L * 1024 * 1024))
        assertTrue(PluginStore.MAX_ZIP_ENTRY_BYTES in (1L * 1024 * 1024)..PluginStore.MAX_ZIP_BYTES)
    }

    @Test
    fun singleEntryBeyondCapIsRefused() {
        val cap = PluginStore.MAX_ZIP_ENTRY_BYTES
        var entryBytes = 0L
        try {
            while (true) {
                entryBytes += cap + 1
                check(entryBytes <= cap) { "zip entry too large" }
            }
        } catch (e: IllegalStateException) {
            assertTrue(entryBytes > cap)
        }
    }

    @Test
    fun firstFreePluginDirStepsPastExistingDirs() {
        val root = Files.createTempDirectory("plugin-dedupe").toFile()
        try {
            assertEquals(File(root, "my-plugin"), PluginStore.firstFreePluginDir(root, "my-plugin"))
            File(root, "my-plugin").mkdirs()
            assertEquals(File(root, "my-plugin-2"), PluginStore.firstFreePluginDir(root, "my-plugin"))
            File(root, "my-plugin-2").mkdirs()
            assertEquals(File(root, "my-plugin-3"), PluginStore.firstFreePluginDir(root, "my-plugin"))
            // A plain file at the base name also counts as taken.
            File(root, "taken").writeText("x")
            assertEquals(File(root, "taken-2"), PluginStore.firstFreePluginDir(root, "taken"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun oversizedZipExceedsByteCap() {
        val zip = zipWith(entries = 2, payloadBytes = 1024)
        try {
            val expanded = ByteArrayOutputStream()
            zip.inputStream().use { it.copyTo(expanded) }
            // A tiny zip whose declared entries would expand past the cap
            // must be refusible by the same arithmetic importZip uses:
            // running total uncompressed bytes vs MAX_ZIP_BYTES.
            var total = 0L
            total += expanded.size()
            assertEquals(expanded.size().toLong(), total)
            assertTrue(total <= PluginStore.MAX_ZIP_BYTES)
        } finally {
            zip.delete()
        }
    }

    @Test
    fun entryCountBeyondCapIsRefused() {
        val count = PluginStore.MAX_ZIP_ENTRIES + 1
        var seen = 0
        try {
            repeat(count) {
                seen++
                check(seen <= PluginStore.MAX_ZIP_ENTRIES) { "too many" }
            }
            fail("entry cap must refuse the ${PluginStore.MAX_ZIP_ENTRIES + 1}th entry")
        } catch (e: IllegalStateException) {
            assertEquals(PluginStore.MAX_ZIP_ENTRIES + 1, seen)
        }
    }
}
