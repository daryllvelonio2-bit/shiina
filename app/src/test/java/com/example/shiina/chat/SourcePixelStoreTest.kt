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
 * id, copy isolation, oldest-first eviction at the entry cap, empty-frame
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
        SourcePixelStore.media(11, byteArrayOf(5))
        assertTrue(SourcePixelStore.has(11))
        assertArrayEquals(byteArrayOf(5), SourcePixelStore.firstFor(listOf(99, 11)))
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
