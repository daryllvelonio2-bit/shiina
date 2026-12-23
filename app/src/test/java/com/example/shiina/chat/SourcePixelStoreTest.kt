package com.example.shiina.chat

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * JVM tests for the P62 pixel store (no Android needed): put/get by media
 * id (run-scoped, so the same id in two runs never collides), copy
 * isolation, oldest-first eviction at the entry cap, empty-frame
 * rejection, and the version tick composed callers re-read on.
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
        val before = SourcePixelStore.version.value
        SourcePixelStore.put(4, ByteArray(0))
        assertFalse(SourcePixelStore.has(4))
        assertEquals(before, SourcePixelStore.version.value)
    }

    @Test
    fun oldestFramesAreEvictedPastEntryCap() {
        for (id in 0 until 60) SourcePixelStore.put(id, byteArrayOf(id.toByte()))
        assertEquals(48, SourcePixelStore.size())
        assertFalse(SourcePixelStore.has(0))
        assertFalse(SourcePixelStore.has(11))
        assertTrue(SourcePixelStore.has(12))
        assertTrue(SourcePixelStore.has(59))
    }

    @Test
    fun rePutRefreshesRecency() {
        for (id in 0 until 48) SourcePixelStore.put(id, byteArrayOf(1))
        SourcePixelStore.put(0, byteArrayOf(2))
        SourcePixelStore.put(48, byteArrayOf(3))
        assertTrue(SourcePixelStore.has(0))
        assertFalse(SourcePixelStore.has(1))
        assertTrue(SourcePixelStore.has(48))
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
}
