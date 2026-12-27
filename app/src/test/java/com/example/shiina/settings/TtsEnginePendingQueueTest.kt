package com.example.shiina.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * IMP-178 pure-logic tests: the held-utterance queue behind a starting TTS
 * engine (order + drop semantics). The Android engine itself is exercised
 * only on device; the ordering contract lives in [TtsEngine.drainPending]
 * via the same queue the engine holds.
 */
class TtsEnginePendingQueueTest {

    @Test
    fun heldSegmentsKeepCallOrderAndDrainOnce() {
        val held = TtsPendingQueue()
        held.offer("First sentence.")
        held.offer("Second sentence.")
        held.offer("Third.")
        assertEquals(3, held.size)
        // Every segment spoken once ready, in order — none overwritten.
        assertEquals(
            listOf("First sentence.", "Second sentence.", "Third."),
            held.drain(),
        )
        assertEquals(0, held.size)
        assertEquals(emptyList<String>(), held.drain())
    }

    @Test
    fun clearDropsEverythingForBargeIn() {
        val held = TtsPendingQueue()
        held.offer("Stale one.")
        held.offer("Stale two.")
        held.clear()
        assertEquals(0, held.size)
        assertEquals(emptyList<String>(), held.drain())
    }
}
