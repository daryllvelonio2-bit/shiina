package com.example.shiina.runrecords

import com.example.shiina.core.run.record.PlaybackMark
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunMetrics
import com.example.shiina.core.run.record.RunStats as CoreRunStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P238 JVM tests for the pure halves of [RunEventsStore] (events.jsonl
 * encoding round-trip through the playback parser, run.json folding in
 * Shiina's `RunSummary.with` order, frame path shape, prune selection) and
 * the metrics aggregate rows ([runMetricsStatRows]/[runMetricsSplitRows]
 * over core [CoreRunStats]). File-backed persist/load needs a Context and
 * is harness-only, like RunRecordStoreTest.
 */
class RunEventsStoreTest {

    private val events = listOf(
        RunEvent.TaskStarted(atMs = 1_000L, goal = "book a flight", model = "gpt-test"),
        RunEvent.ModelReply(
            atMs = 2_000L, step = 1, text = "searching", tool = "phone_tap",
            argsJson = "{}", inputTokens = 100, outputTokens = 20, cachedTokens = 40,
            latencyMs = 300L, repliedAtMs = 1_800L,
        ),
        RunEvent.TaskPlayback(
            atMs = 2_500L, step = 1, tool = "phone_tap", callId = "c1",
            beforeId = 1, afterId = 2,
            mark = PlaybackMark(kind = "tap", x = 500, y = 600),
        ),
        RunEvent.TaskEnded(atMs = 4_000L, outcome = "succeeded", answerOrReason = "done"),
    )

    @Test
    fun encodeEventsRoundTripsThroughThePlaybackParser() {
        val text = RunEventsStore.encodeEvents(events)
        assertEquals(events.size, text.lines().count { it.isNotBlank() })
        assertEquals(events, RunPlaybackStore.parseEvents(text))
    }

    @Test
    fun parseEventsSkipsBlankAndUnreadableLines() {
        val text = "\nnot json\n" + RunEventsStore.encodeEvents(events.take(1)) + "\n{\"type\":\"nope\"}\n"
        assertEquals(listOf(events[0]), RunPlaybackStore.parseEvents(text))
    }

    @Test
    fun foldSummaryAccumulatesEventsOverTheFallbackFields() {
        val summary = RunEventsStore.foldSummary(
            runId = "shiina-run-1",
            goal = "book a flight",
            model = "fallback-model",
            startedAtMs = 900L,
            outcome = "failed_model",
            events = events,
        )
        assertEquals("shiina-run-1", summary.id)
        assertEquals("book a flight", summary.goal)
        // TaskStarted in the stream wins over the fallback model.
        assertEquals("gpt-test", summary.model)
        assertEquals(900L, summary.startedAtMs)
        // TaskEnded in the stream wins over the fallback outcome/ended time.
        assertEquals(4_000L, summary.endedAtMs)
        assertEquals("succeeded", summary.outcome)
        assertEquals("done", summary.answerOrReason)
        assertEquals(1, summary.steps)
        assertEquals(100, summary.inputTokens)
        assertEquals(20, summary.outputTokens)
        assertEquals(40, summary.cachedTokens)
    }

    @Test
    fun foldSummaryWithoutEventsKeepsFallbacksAndNoEnd() {
        val summary = RunEventsStore.foldSummary(
            runId = "shiina-run-2", goal = "g", model = "m", startedAtMs = 5L,
            outcome = "cancelled", events = emptyList(),
        )
        assertEquals("cancelled", summary.outcome)
        assertEquals(null, summary.endedAtMs)
        assertEquals(0, summary.steps)
    }

    @Test
    fun screenPathMatchesShiinaFrameLayout() {
        assertEquals("screens/0001.jpg", RunEventsStore.screenPath(1))
        assertEquals("screens/0123.jpg", RunEventsStore.screenPath(123))
    }

    @Test
    fun evictableRunDirsKeepsNewestAndNeverTheCurrentRun() {
        val names = (1..10).map { "run-$it" }
        assertEquals(listOf("run-1", "run-2", "run-3"), RunEventsStore.evictableRunDirs(names, keep = 7, currentRunId = "run-10"))
        assertEquals(names.dropLast(1), RunEventsStore.evictableRunDirs(names, keep = 0, currentRunId = "run-10"))
        assertEquals(emptyList<String>(), RunEventsStore.evictableRunDirs(names, keep = 10, currentRunId = "run-1"))
        assertEquals(listOf("run-1"), RunEventsStore.evictableRunDirs(names, keep = 9, currentRunId = "run-10"))
    }

    @Test
    fun storeConstantsNameThePersistedFiles() {
        assertEquals("run.json", RunEventsStore.RUN_JSON)
        assertEquals("events.jsonl", RunEventsStore.EVENTS_FILE)
        assertEquals(RunPlaybackStore.EVENTS_FILE, RunEventsStore.EVENTS_FILE)
        assertEquals("runs", RunRecordStore.DIR_NAME)
        assertEquals(RunRecordStore.MAX_RECORDS, RunEventsStore.MAX_RUN_DIRS)
    }

    // ------------------------------------------------------------ metrics aggregate

    private fun metrics(runId: String, outcome: String, totalMs: Long) = RunMetrics(
        runId = runId,
        outcome = outcome,
        startedAtMs = 0L,
        totalMs = totalMs,
        ended = true,
        firstFeedbackMs = 500L,
        modelCalls = 4,
        inputTokens = 1_000L,
        outputTokens = 500L,
        modelMs = totalMs / 4,
        observeMs = totalMs / 4,
        actMs = totalMs / 4,
    )

    @Test
    fun aggregateRowsCountSuccessAndMedians() {
        val stats = CoreRunStats.of(
            listOf(
                metrics("a", "succeeded", 1_000L),
                metrics("b", "succeeded", 3_000L),
                metrics("c", "failed", 8_000L),
            ),
        )
        val rows = runMetricsStatRows(stats).toMap()
        assertEquals("3", rows.getValue("Counted runs"))
        assertEquals("67% (2/3)", rows.getValue("Success rate"))
        assertEquals("3.0 s", rows.getValue("Median total time"))
        assertEquals("500 ms", rows.getValue("Median first feedback"))
        assertEquals("4.0", rows.getValue("Avg model round trips"))
        assertEquals("1,500", rows.getValue("Avg tokens per run"))
    }

    @Test
    fun aggregateSplitRowsShareTotalTime() {
        val stats = CoreRunStats.of(listOf(metrics("a", "succeeded", 4_000L)))
        val rows = runMetricsSplitRows(stats).toMap()
        assertEquals("25%", rows.getValue("Model"))
        assertEquals("25%", rows.getValue("Observe"))
        assertEquals("25%", rows.getValue("Act"))
        assertEquals("25%", rows.getValue("Other"))
    }

    @Test
    fun aggregateOfEmptyIsHonestZeros() {
        val stats = CoreRunStats.of(emptyList())
        assertEquals(0, stats.runs)
        assertEquals("0% (0/0)", runMetricsStatRows(stats).toMap().getValue("Success rate"))
        assertTrue(runMetricsSplitRows(stats).all { it.second == "0%" })
    }
}
