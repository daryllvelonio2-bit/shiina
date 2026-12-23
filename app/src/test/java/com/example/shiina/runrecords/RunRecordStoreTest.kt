package com.example.shiina.runrecords

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * JVM tests for the pure halves of the run-records package (P238):
 * [RunRecord.durationMs] clamping, [RunRecordStore.toJson]/[RunRecordStore.fromJson]
 * round-trip with defensive defaults, [computeRunStats] aggregation and
 * [formatRunDuration] rendering.
 *
 * The file-backed store ([RunRecordStore.load]/recordRun) needs a Context
 * for filesDir; its normalisation rules (trim/drop blanks/distinct tools,
 * blank status -> failed, cap at MAX_RECORDS) live inside recordRun and are
 * harness-only. The same rules that ARE pure live in fromJson and are
 * asserted here. [recordRunKeepsNewestFirstStrictOrderPastTheCap] runs the
 * real store under Robolectric (IMP-132).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class RunRecordStoreTest {

    private fun record(
        id: String = "run-1",
        conversationId: String = "conv-1",
        startedAtMs: Long = 1_000L,
        endedAtMs: Long = 2_500L,
        status: String = RunRecordStatus.SUCCEEDED,
        toolNames: List<String> = listOf("search"),
        modelId: String? = "gpt-test",
    ) = RunRecord(id, conversationId, startedAtMs, endedAtMs, status, toolNames, modelId)

    @Test
    fun durationMsIsDerivedAndClampedAtZero() {
        assertEquals(1_500L, record().durationMs)
        assertEquals(0L, record(startedAtMs = 5_000L, endedAtMs = 4_000L).durationMs)
        assertEquals(0L, record(startedAtMs = 5_000L, endedAtMs = 5_000L).durationMs)
    }

    @Test
    fun statusConstantsAreStableLabels() {
        assertEquals("succeeded", RunRecordStatus.SUCCEEDED)
        assertEquals("failed", RunRecordStatus.FAILED)
        assertEquals("cancelled", RunRecordStatus.CANCELLED)
    }

    @Test
    fun jsonRoundTripPreservesEveryField() {
        val original = record(toolNames = listOf("search", "fetch"))
        assertEquals(original, RunRecordStore.fromJson(RunRecordStore.toJson(original)))
    }

    @Test
    fun jsonRoundTripKeepsNullModelIdNull() {
        val original = record(modelId = null)
        val parsed = RunRecordStore.fromJson(RunRecordStore.toJson(original))
        assertEquals(original, parsed)
        assertNull(parsed.modelId)
        assertFalseHasModelKey(original)
    }

    private fun assertFalseHasModelKey(original: RunRecord) {
        assertTrue(!RunRecordStore.toJson(original).has("modelId"))
    }

    @Test
    fun fromJsonDefaultsMissingFieldsAndBlankStatus() {
        val parsed = RunRecordStore.fromJson(JSONObject("{}"))
        assertEquals("", parsed.id)
        assertEquals("", parsed.conversationId)
        assertEquals(0L, parsed.startedAtMs)
        assertEquals(0L, parsed.endedAtMs)
        assertEquals(RunRecordStatus.FAILED, parsed.status)
        assertTrue(parsed.toolNames.isEmpty())
        assertNull(parsed.modelId)
    }

    @Test
    fun fromJsonTrimsToolsDropsBlanksAndTrimsModelId() {
        val raw = JSONObject()
            .put("id", "run-9")
            .put("status", "failed_model")
            .put("toolNames", JSONArray().put(" search ").put("").put("fetch").put("  "))
            .put("modelId", "  deepseek-x  ")
        val parsed = RunRecordStore.fromJson(raw)
        assertEquals(listOf("search", "fetch"), parsed.toolNames)
        assertEquals("deepseek-x", parsed.modelId)
        assertEquals("failed_model", parsed.status)
    }

    @Test
    fun fromJsonTreatsBlankStoredModelIdAsNull() {
        val raw = JSONObject().put("modelId", "   ")
        assertNull(RunRecordStore.fromJson(raw).modelId)
    }

    // ------------------------------------------------------------------ stats

    @Test
    fun computeRunStatsOfEmptyIsTheHonestEmptyState() {
        val stats = computeRunStats(emptyList())
        assertEquals(0, stats.total)
        assertTrue(stats.byStatus.isEmpty())
        assertEquals(0L, stats.averageDurationMs)
        assertNull(stats.averageSucceededDurationMs)
    }

    @Test
    fun computeRunStatsCountsAndAverages() {
        val stats = computeRunStats(
            listOf(
                record(id = "a", startedAtMs = 0L, endedAtMs = 1_000L, status = RunRecordStatus.SUCCEEDED),
                record(id = "b", startedAtMs = 0L, endedAtMs = 3_000L, status = RunRecordStatus.SUCCEEDED),
                record(id = "c", startedAtMs = 0L, endedAtMs = 5_000L, status = RunRecordStatus.FAILED),
            ),
        )
        assertEquals(3, stats.total)
        assertEquals(2, stats.byStatus[RunRecordStatus.SUCCEEDED])
        assertEquals(1, stats.byStatus[RunRecordStatus.FAILED])
        assertEquals(3_000L, stats.averageDurationMs)
        assertEquals(2_000L, stats.averageSucceededDurationMs)
    }

    @Test
    fun computeRunStatsSucceededAverageIsNullWhenNoneSucceeded() {
        val stats = computeRunStats(
            listOf(record(startedAtMs = 0L, endedAtMs = 900L, status = RunRecordStatus.CANCELLED)),
        )
        assertEquals(900L, stats.averageDurationMs)
        assertNull(stats.averageSucceededDurationMs)
    }

    @Test
    fun computeRunStatsKeepsFirstSeenStatusOrder() {
        val stats = computeRunStats(
            listOf(
                record(id = "a", status = RunRecordStatus.FAILED),
                record(id = "b", status = RunRecordStatus.SUCCEEDED),
                record(id = "c", status = RunRecordStatus.FAILED),
            ),
        )
        assertEquals(
            listOf(RunRecordStatus.FAILED, RunRecordStatus.SUCCEEDED),
            stats.byStatus.keys.toList(),
        )
    }

    @Test
    fun storeConstantsNameTheRunsFileAndCap() {
        assertEquals("runs", RunRecordStore.DIR_NAME)
        assertEquals("records.json", RunRecordStore.FILE_NAME)
        assertEquals(200, RunRecordStore.MAX_RECORDS)
    }

    // IMP-132: the real file-backed store, 205 runs through recordRun.
    @Test
    fun recordRunKeepsNewestFirstStrictOrderPastTheCap() {
        val context: Context = RuntimeEnvironment.getApplication()
        // Fresh file for this test (Robolectric sandboxes filesDir per test
        // class run, but clear defensively).
        RunRecordStore.file(context).delete()
        for (i in 1..205) {
            RunRecordStore.recordRun(
                context = context,
                id = "R$i",
                conversationId = "conv-1",
                startedAtMs = i.toLong(),
                endedAtMs = i.toLong() + 1L,
                status = RunRecordStatus.SUCCEEDED,
            )
        }
        val loaded = RunRecordStore.load(context)
        assertEquals(200, loaded.size)
        assertEquals(listOf("R205", "R204", "R203"), loaded.take(3).map { it.id })
        assertEquals("R6", loaded.last().id)
        assertEquals((205 downTo 6).map { "R$it" }, loaded.map { it.id })
        assertEquals((6..205).map { "R$it" }, RunRecordStore.loadOldestFirst(context).map { it.id })
    }

    // --------------------------------------------------------------- duration

    @Test
    fun formatRunDurationCoversMsSecondsAndMinutes() {
        assertEquals("0 ms", formatRunDuration(0))
        assertEquals("840 ms", formatRunDuration(840))
        assertEquals("999 ms", formatRunDuration(999))
        assertEquals("1.0 s", formatRunDuration(1_000))
        assertEquals("1.2 s", formatRunDuration(1_234))
        assertEquals("59.9 s", formatRunDuration(59_999))
        assertEquals("1 min 00 s", formatRunDuration(60_000))
        assertEquals("2 min 05 s", formatRunDuration(125_000))
        assertEquals("61 min 01 s", formatRunDuration(3_661_000))
    }

    @Test
    fun formatRunDurationClampsNegativesToZero() {
        assertEquals("0 ms", formatRunDuration(-500))
    }

    // ------------------------------------------------------------ OTLP audit (P238)

    @Test
    fun otlpExportIsHonestlyBlockedWithNamedPieces() {
        // Producer wired (ChatLoopRunner starts TraceStore per recorded
        // run) and export wired (P238: :app protobuf-lite dep + DevOptions
        // traces endpoint/header fields + runrecords/OtlpSender). No
        // missing pieces remain, so the blocked APIs report the wired
        // state instead of a count; playback stays blocked separately.
        assertEquals(0, OtlpExport.BLOCKED_REASONS.size)
        assertEquals("", OtlpExport.blockedReason())
        assertEquals("OTLP export available", OtlpExport.blockedLabel())
        assertEquals("traces", OtlpExport.TRACE_DIR)
        // Core TraceDisk run-id shape ([a-zA-Z0-9_-]{1,80}): Shiina run ids
        // (shiina-<uuid>) and Shiina timestamp ids both match; path-bearing
        // or empty ids never do (no context/filesDir touched here).
        assertTrue(OtlpExport.TRACE_ID.matches("20261215-143022-abc123"))
        assertTrue(OtlpExport.TRACE_ID.matches("shiina-123e4567-e89b-12d3-a456-426614174000"))
        assertTrue(!OtlpExport.TRACE_ID.matches("../traces"))
        assertTrue(!OtlpExport.TRACE_ID.matches(""))
    }
}
