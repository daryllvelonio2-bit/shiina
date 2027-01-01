package com.example.shiina.chat

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * JVM tests for the P62 pixel store (no Android needed): put/get by media
 * id (run-scoped, so the same id in two runs never collides), copy
 * isolation, oldest-first eviction at the entry cap, empty-frame
 * rejection, and the version tick composed callers re-read on.
 *
 * IMP-136 additions: disk-layer LRU-on-read (a viewed frame is evicted
 * last), clear() dropping queued async persists (no resurrection), and
 * the run-scoped default resolver used by SourceScreen/SourceList.
 */
class SourcePixelStoreTest {

    @Before fun setUp() { SourcePixelStore.clear() }
    @After fun tearDown() { SourcePixelStore.clear() }

    @Test
    fun putThenGetRoundTripsByMediaId() {
        val png = byteArrayOf(1, 2, 3)
        SourcePixelStore.put(7, png)
        assertTrue(SourcePixelStore.has(7))
        assertArrayEquals(png, SourcePixelStore.get(7))
        assertEquals(listOf(7), SourcePixelStore.mediaIds())
        assertEquals(1, SourcePixelStore.size())
    }

    @Test
    fun storedAndReturnedBytesAreCopies() {
        val png = byteArrayOf(9, 9, 9)
        SourcePixelStore.put(3, png)
        png[0] = 0
        assertArrayEquals(byteArrayOf(9, 9, 9), SourcePixelStore.get(3))
        val out = SourcePixelStore.get(3)!!
        out[0] = 0
        assertArrayEquals(byteArrayOf(9, 9, 9), SourcePixelStore.get(3))
    }

    @Test
    fun mediaChannelStoresLikePut() {
        SourcePixelStore.media("run-a", 11, byteArrayOf(5))
        assertTrue(SourcePixelStore.has("run-a", 11))
        assertFalse(SourcePixelStore.has(11))
        assertArrayEquals(byteArrayOf(5), SourcePixelStore.firstFor("run-a", listOf(99, 11)))
    }

    @Test
    fun sameMediaIdInDifferentRunsDoesNotCollide() {
        // Core media ids restart at 1 per run; the run id is part of the key.
        SourcePixelStore.put("run-a", 1, byteArrayOf(1))
        SourcePixelStore.put("run-b", 1, byteArrayOf(2))
        SourcePixelStore.put(1, byteArrayOf(3))
        assertArrayEquals(byteArrayOf(1), SourcePixelStore.get("run-a", 1))
        assertArrayEquals(byteArrayOf(2), SourcePixelStore.get("run-b", 1))
        assertArrayEquals(byteArrayOf(3), SourcePixelStore.get(1))
        assertEquals(3, SourcePixelStore.size())
    }

    @Test
    fun diskFramesAreKeyedByRunAndRunIdIsSanitized() {
        val dir = java.nio.file.Files.createTempDirectory("source-pixels-test").toFile()
        SourcePixelStore.bindDisk(dir)
        SourcePixelStore.put("run-a", 1, byteArrayOf(1))
        SourcePixelStore.put("run-b", 1, byteArrayOf(2))
        SourcePixelStore.put(1, byteArrayOf(3))
        // Disk writes are async (diskWriter executor): poll briefly.
        val deadline = System.currentTimeMillis() + 5_000
        fun awaitFile(f: java.io.File) {
            while (!f.isFile && System.currentTimeMillis() < deadline) Thread.sleep(25)
        }
        awaitFile(java.io.File(dir, "run-a_1.png"))
        awaitFile(java.io.File(dir, "run-b_1.png"))
        awaitFile(java.io.File(dir, "1.png"))
        assertArrayEquals(byteArrayOf(1), java.io.File(dir, "run-a_1.png").readBytes())
        assertArrayEquals(byteArrayOf(2), java.io.File(dir, "run-b_1.png").readBytes())
        assertArrayEquals(byteArrayOf(3), java.io.File(dir, "1.png").readBytes())
        // A run id with path separators cannot escape the frame dir: unsafe chars become _
        SourcePixelStore.put("../evil", 3, byteArrayOf(4))
        awaitFile(java.io.File(dir, "___evil_3.png"))
        assertTrue(java.io.File(dir, "___evil_3.png").isFile)
        assertFalse(java.io.File(dir.parentFile, "evil_3.png").exists())
    }

    @Test
    fun emptyFrameIsRejected() {
        // `has` is disk-aware and the disk dir is process-global (bound by
        // diskFramesAreKeyedByRunAndRunIdIsSanitized), so an id persisted by
        // an earlier test would still resolve if reused here. Clear both
        // layers and use an id no other test writes, so the assertion pins
        // empty-frame rejection itself (memory + version), not disk state.
        SourcePixelStore.clear()
        val before = SourcePixelStore.version.value
        SourcePixelStore.put(999, ByteArray(0))
        assertFalse(SourcePixelStore.has(999))
        assertEquals(before, SourcePixelStore.version.value)
    }

    @Test
    fun oldestFramesAreEvictedPastEntryCap() {
        for (id in 0 until 60) SourcePixelStore.put(id, byteArrayOf(id.toByte()))
        assertEquals(48, SourcePixelStore.size())
        // Memory view only: evicted frames may still resolve from disk
        // (has() is disk-aware), so pin eviction via the in-memory ids.
        val held = SourcePixelStore.mediaIds()
        assertFalse(0 in held)
        assertFalse(11 in held)
        assertTrue(12 in held)
        assertTrue(59 in held)
    }

    @Test
    fun rePutRefreshesRecency() {
        for (id in 0 until 48) SourcePixelStore.put(id, byteArrayOf(1))
        SourcePixelStore.put(0, byteArrayOf(2))
        SourcePixelStore.put(48, byteArrayOf(3))
        // Memory view (see oldestFramesAreEvictedPastEntryCap): has() is
        // disk-aware and must not resurrect evicted frames here.
        val held = SourcePixelStore.mediaIds()
        assertTrue(0 in held)
        assertFalse(1 in held)
        assertTrue(48 in held)
    }

    @Test
    fun versionTicksOnPutAndClear() {
        val v0 = SourcePixelStore.version.value
        SourcePixelStore.put(1, byteArrayOf(1))
        assertEquals(v0 + 1, SourcePixelStore.version.value)
        SourcePixelStore.clear()
        assertEquals(v0 + 2, SourcePixelStore.version.value)
        assertEquals(0, SourcePixelStore.size())
    }

    // --- IMP-136 -------------------------------------------------------

    @Test
    fun diskReadTouchesLruSoViewedFrameSurvivesEviction() {
        // Disk cap is 500 files: seed 500 small unscoped frames directly
        // (plus bindDisk's seed scan), "view" the oldest via get() (a disk
        // hit after the memory cap evicted it), then persist one more —
        // the viewed frame must survive and the next-oldest must go.
        val dir = java.nio.file.Files.createTempDirectory("source-pixels-lru").toFile()
        for (id in 0 until 500) java.io.File(dir, "$id.png").writeBytes(byteArrayOf(1))
        SourcePixelStore.bindDisk(dir)
        // Memory-only put below also queues a persist; the read touches
        // 0.png on disk (memory miss -> disk hit) regardless.
        assertArrayEquals(byteArrayOf(1), SourcePixelStore.get(0))
        SourcePixelStore.put(999, byteArrayOf(9))
        // Poll for the async persist + eviction to land.
        val deadline = System.currentTimeMillis() + 10_000
        var settled = false
        while (!settled && System.currentTimeMillis() < deadline) {
            Thread.sleep(25)
            settled = java.io.File(dir, "999.png").isFile &&
                dir.listFiles()?.count { it.name.endsWith(".png") || it.name.endsWith(".jpg") } == 500
        }
        assertTrue("persist+eviction did not settle", settled)
        assertTrue("viewed frame 0.png must survive eviction", java.io.File(dir, "0.png").isFile)
        assertFalse("next-oldest frame 1.png must be evicted first", java.io.File(dir, "1.png").isFile)
        assertTrue(java.io.File(dir, "999.png").isFile)
    }

    @Test
    fun clearDropsQueuedDiskPersistsSoFramesDoNotResurrect() {
        val dir = java.nio.file.Files.createTempDirectory("source-pixels-clear").toFile()
        SourcePixelStore.bindDisk(dir)
        SourcePixelStore.put("run-a", 1, byteArrayOf(1))
        SourcePixelStore.put(2, byteArrayOf(2))
        // Clear immediately: queued persists carry the pre-clear generation
        // and must drop; the queued wipe removes anything already landed.
        SourcePixelStore.clear()
        // A post-clear put persists (new generation) and lands after the wipe.
        SourcePixelStore.put("run-b", 3, byteArrayOf(3))
        val allowed = setOf("run-a_1.png", "2.png")
        val deadline = System.currentTimeMillis() + 10_000
        var settled = false
        while (!settled && System.currentTimeMillis() < deadline) {
            Thread.sleep(25)
            val present = dir.listFiles()?.map { it.name }?.toSet().orEmpty()
            settled = java.io.File(dir, "run-b_3.png").isFile && present.none { it in allowed }
        }
        assertTrue("post-clear persist did not land", java.io.File(dir, "run-b_3.png").isFile)
        assertTrue("pre-clear frames resurrected after clear()", settled)
        assertFalse(SourcePixelStore.has("run-a", 1))
        assertFalse(SourcePixelStore.has(2))
        assertTrue(SourcePixelStore.has("run-b", 3))
    }

    @Test
    fun scopedDefaultResolverNeverFallsBackToAnotherRun() {
        SourcePixelStore.put("run-a", 1, byteArrayOf(1))
        SourcePixelStore.put("run-b", 1, byteArrayOf(2))
        SourcePixelStore.put(1, byteArrayOf(3))
        val resolveA = scopedSourceResolver("run-a") { rid, id -> SourcePixelStore.get(rid, id) }
        val resolveB = scopedSourceResolver("run-b") { rid, id -> SourcePixelStore.get(rid, id) }
        val resolveLegacy = scopedSourceResolver(null) { rid, id -> SourcePixelStore.get(rid, id) }
        assertArrayEquals(byteArrayOf(1), resolveA(1))
        assertArrayEquals(byteArrayOf(2), resolveB(1))
        assertArrayEquals(byteArrayOf(3), resolveLegacy(1))
        // An unknown run resolves nothing — never another run's frame #1.
        val resolveUnknown = scopedSourceResolver("run-unknown") { rid, id -> SourcePixelStore.get(rid, id) }
        assertNull(resolveUnknown(1))
    }
}
