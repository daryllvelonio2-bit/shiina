package com.example.shiina.voice

import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
/**
 * JVM tests for the segmented read-aloud schedule (M19): the pure
 * [synthesizeWithLookahead] loop that both the provider read path and the
 * reader view use. It is the part of "the next segment is synthesised while the
 * current one plays" that can be pinned without Android, so the ordering is
 * asserted event by event with a fake synthesiser.
 */
class ReadAloudLookaheadTest {

    @Test
    fun nextSegmentSynthesisesWhileTheCurrentOnePlays() = runTest(UnconfinedTestDispatcher()) {
        val events = mutableListOf<String>()
        synthesizeWithLookahead(
            count = 3,
            synthesize = { index -> events += "synth $index"; index },
            playSegment = { index, _ -> events += "play $index" },
        )
        // Segment n+1 is already synthesised by the time segment n starts playing,
        // and the first segment is synthesised inline so its failure reports at once.
        assertEquals(listOf("synth 0", "synth 1", "play 0", "synth 2", "play 1", "play 2"), events)
    }

    @Test
    fun everySegmentPlaysItsOwnAudioAndTheLastOneIsNotPrefetched() = runTest(UnconfinedTestDispatcher()) {
        val played = mutableListOf<Pair<Int, String>>()
        synthesizeWithLookahead(
            count = 2,
            synthesize = { index -> "audio-$index" },
            playSegment = { index, audio -> played += index to audio },
        )
        assertEquals(listOf(0 to "audio-0", 1 to "audio-1"), played)
    }

    @Test
    fun aFailedPrefetchIsReportedOnceTheRunningSegmentFinished() = runTest(UnconfinedTestDispatcher()) {
        val events = mutableListOf<String>()
        val failure = runCatching {
            synthesizeWithLookahead<Int>(
                count = 2,
                synthesize = { index ->
                    if (index == 1) error("no audio")
                    events += "synth $index"
                    index
                },
                playSegment = { index, _ -> events += "play $index" },
            )
        }.exceptionOrNull()
        assertEquals("no audio", failure?.message)
        // The failure surfaces after the segment that was already playing, not before it.
        assertEquals(listOf("synth 0", "play 0"), events)
    }

    @Test
    fun aSingleSegmentOrNoSegmentAtAllIsHandled() = runTest(UnconfinedTestDispatcher()) {
        val events = mutableListOf<String>()
        synthesizeWithLookahead(0, { index -> events += "synth $index"; index }, { index, _ -> events += "play $index" })
        assertEquals(emptyList<String>(), events.toList())
        synthesizeWithLookahead(1, { index -> events += "synth $index"; index }, { index, _ -> events += "play $index" })
        assertEquals(listOf("synth 0", "play 0"), events)
    }
}
