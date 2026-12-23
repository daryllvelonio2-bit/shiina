package com.example.shiina.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for IMP-012 pure cache-key / miss-set logic (no Android decode). */
class SourceThumbCacheTest {

    @Test
    fun thumbKeyIsStableAcrossCalls() {
        val a = SourceThumbKey("run-1", 7, 512)
        val b = SourceThumbKey("run-1", 7, 512)
        assertEquals(a, b)
        assertEquals(7, a.mediaId)
        assertEquals("run-1", a.runId)
        assertEquals(512, a.targetPx)
    }

    @Test
    fun thumbKeyStringJoinsRunMediaTarget() {
        assertEquals("run-1|7|512", sourceThumbKeyString("run-1", 7, 512))
        assertEquals("|7|512", sourceThumbKeyString(null, 7, 512))
        assertEquals("run-1|7|240", sourceThumbKeyString("run-1", 7, 240))
    }

    @Test
    fun recordMissIsBoundedAndDeduped() {
        val base = SourceThumbKey("run-miss", 0, 512)
        repeat(600) { i ->
            SourceThumbCache.recordMiss(SourceThumbKey("run-miss", i, 512))
        }
        // Re-recording an existing key must not grow the set.
        val sizeBefore = SourceThumbCache.misses.size
        SourceThumbCache.recordMiss(SourceThumbKey("run-miss", 599, 512))
        assertEquals(sizeBefore, SourceThumbCache.misses.size)
        assertTrue(SourceThumbCache.misses.size <= 512)
        assertTrue(base.mediaId == 0)
        assertFalse(SourceThumbCache.misses.contains(SourceThumbKey("run-miss", 0, 512)))
    }
}
