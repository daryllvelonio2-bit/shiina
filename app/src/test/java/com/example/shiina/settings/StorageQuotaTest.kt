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
}
