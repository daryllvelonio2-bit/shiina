package com.example.shiina.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class StorageQuotaTest {

    @Test
    fun overQuotaMath() {
        val c = StorageBreakdown.Category("runs", "Run frames", null, quotaMb = 1, bytes = 2L * 1024 * 1024)
        assertTrue(c.overQuota)
        assertEquals(200, c.pct)
        val ok = StorageBreakdown.Category("runs", "Run frames", null, quotaMb = 100, bytes = 1024)
        assertTrue(!ok.overQuota)
    }

    @Test
    fun zeroQuotaMeansUnlimited() {
        val c = StorageBreakdown.Category("sandbox", "Sandbox", null, quotaMb = 0, bytes = Long.MAX_VALUE / 2)
        assertTrue(!c.overQuota)
    }

    @Test
    fun evictionPicksOldestFirstAndOnlyRegenerable() {
        val root = Files.createTempDirectory("quota").toFile()
        try {
            val runs = File(root, "runs").apply { mkdirs() }
            val old = File(runs, "old.bin").apply { writeBytes(ByteArray(100)); setLastModified(1_000L) }
            val mid = File(runs, "mid.bin").apply { writeBytes(ByteArray(100)); setLastModified(2_000L) }
            val cat = StorageBreakdown.Category("runs", "Run frames", runs, quotaMb = 1, bytes = 200)
            val picks = StorageBreakdown.evictionCandidates(cat, targetBytes = 150)
            assertEquals(listOf(old, mid), picks)
            // Sandbox (user data) is never eviction-listed.
            val sb = StorageBreakdown.Category("sandbox", "Sandbox", runs, quotaMb = 1, bytes = 200)
            assertTrue(StorageBreakdown.evictionCandidates(sb, 150).isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun humanBytesUnits() {
        assertEquals("512 B", StorageBreakdown.humanBytes(512))
        assertEquals("2 KB", StorageBreakdown.humanBytes(2048))
        assertEquals("2 MB", StorageBreakdown.humanBytes(2L * 1024 * 1024))
        assertEquals("2 GB", StorageBreakdown.humanBytes(2L * 1024 * 1024 * 1024))
    }

    @Test
    fun clearableKeysAreRegenerableOnly() {
        assertTrue(StorageBreakdown.Category("runs", "Run recordings", null, 1, 1).clearable)
        assertTrue(StorageBreakdown.Category("source-pixels", "Source pixels", null, 1, 1).clearable)
        assertTrue(StorageBreakdown.Category("browser-cache", "Browser cache", null, 1, 1).clearable)
        assertTrue(StorageBreakdown.Category("cached-apks", "Cached APKs", null, 1, 1).clearable)
        assertTrue(!StorageBreakdown.Category("sandbox", "Sandbox rootfs", null, 1, 1).clearable)
        assertTrue(!StorageBreakdown.Category("voice-packs", "Voice packs", null, 1, 1).clearable)
    }

    @Test
    fun clearContentsDeletesOnlyContentsAndSparesDir() {
        val root = Files.createTempDirectory("quota-clear").toFile()
        try {
            val cache = File(root, "cache").apply { mkdirs() }
            val updates = File(cache, "updates").apply { mkdirs() }
            File(updates, "ready.apk").writeBytes(ByteArray(50))
            File(cache, "junk.tmp").writeBytes(ByteArray(30))
            val sub = File(cache, "web").apply { mkdirs() }
            File(sub, "page.html").writeBytes(ByteArray(20))

            // Browser-cache clear spares cacheDir/updates/ (ready APK survives).
            val freed = StorageBreakdown.clearContents(cache, root = root, spareDir = updates)
            assertEquals(50L, freed)
            assertTrue(cache.exists())
            assertTrue(File(updates, "ready.apk").exists())
            assertTrue(!File(cache, "junk.tmp").exists())
            assertTrue(!File(sub, "page.html").exists())

            // Out-of-root dirs are refused.
            val outside = Files.createTempDirectory("quota-outside").toFile()
            try {
                File(outside, "keep.bin").writeBytes(ByteArray(10))
                assertEquals(0L, StorageBreakdown.clearContents(outside, root = root))
                assertTrue(File(outside, "keep.bin").exists())
            } finally {
                outside.deleteRecursively()
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
