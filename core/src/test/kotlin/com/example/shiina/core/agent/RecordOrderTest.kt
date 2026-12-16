package com.example.shiina.core.agent

import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import org.junit.Assert.assertEquals
import org.junit.Test

/** Causal order of run records: observed content follows this call's tool result, and nothing is inserted between the model reply and the tool result. */
class RecordOrderTest {
    private class Sink : RunSink {
        val events = mutableListOf<RunEvent>()
        val media = mutableListOf<Pair<String?, Int>>()
        override fun event(e: RunEvent) { events += e }
        override fun media(runId: String?, mediaId: Int, png: ByteArray) { media += runId to mediaId }
    }

    private fun reply(step: Int) = RunEvent.ModelReply(0L, step, "m", null, null, null, null, null)
    private fun result(step: Int) = RunEvent.ToolResult(0L, step, "t", "{}", null, null)
    private fun observed(id: Int) = RunEvent.Observed(0L, 0, "o$id", id)
    private fun other() = RunEvent.TaskStarted(0L, "goal", "model")
    private fun label(e: RunEvent) = when (e) {
        is RunEvent.ModelReply -> "ModelReply"
        is RunEvent.ToolResult -> "ToolResult"
        is RunEvent.Observed -> "Observed"
        is RunEvent.TaskStarted -> "TaskStarted"
        else -> "other"
    }
    private fun Sink.types() = events.map(::label)

    @Test fun observationsFollowTheToolResultInOrder() {
        val sink = Sink()
        val order = RecordOrder(sink)
        order.observed(observed(1))
        order.observed(observed(2))
        order.event(reply(1))
        assertEquals("nothing is inserted before the tool result", listOf("ModelReply"), sink.types())
        order.event(result(1))
        assertEquals(listOf("ModelReply", "ToolResult", "Observed", "Observed"), sink.types())
        assertEquals(listOf(1, 2), sink.events.filterIsInstance<RunEvent.Observed>().map { it.id })
    }

    @Test fun aReadWithoutAToolResultIsFlushedBeforeTheNextOtherEvent() {
        val sink = Sink()
        val order = RecordOrder(sink)
        order.observed(observed(7))
        order.event(other())
        assertEquals(listOf("Observed", "TaskStarted"), sink.types())
    }

    @Test fun pendingObservationsAreFlushedOnlyOnce() {
        val sink = Sink()
        val order = RecordOrder(sink)
        order.observed(observed(1))
        order.event(result(1))
        order.event(other())
        order.event(result(2))
        assertEquals(1, sink.events.filterIsInstance<RunEvent.Observed>().size)
        assertEquals(listOf("ToolResult", "Observed", "TaskStarted", "ToolResult"), sink.types())
    }

    @Test fun severalToolResultsKeepTheirOwnObservations() {
        val sink = Sink()
        val order = RecordOrder(sink)
        order.observed(observed(1))
        order.event(result(1))
        order.observed(observed(2))
        order.event(reply(2))
        order.event(result(2))
        assertEquals(listOf(1, 2), sink.events.filterIsInstance<RunEvent.Observed>().map { it.id })
        assertEquals(
            listOf("ToolResult", "Observed", "ModelReply", "ToolResult", "Observed"),
            sink.types(),
        )
    }

    @Test fun mediaIsForwardedUntouched() {
        val sink = Sink()
        val order = RecordOrder(sink)
        order.media("run-x", 3, byteArrayOf(1, 2))
        order.media(null, 4, byteArrayOf())
        assertEquals(listOf("run-x" to 3, null to 4), sink.media)
        assertEquals(emptyList<RunEvent>(), sink.events)
    }
}
