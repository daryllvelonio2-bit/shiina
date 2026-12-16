package com.example.shiina.core.agent

import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink

/**
 * The run record is written in causal order: observations read during a call and entered into the evidence ledger ([observed]) are held first and written right after that call's tool result;
 * Reads without a tool result (the screen read at handback, the look after a batch finishes) are written before the next other event. Nothing is inserted between a model reply and its tool result.
 */
internal class RecordOrder(private val sink: RunSink) : RunSink {
    private val pending = mutableListOf<RunEvent.Observed>()

    fun observed(e: RunEvent.Observed) {
        synchronized(pending) { pending += e }
    }

    override fun event(e: RunEvent) {
        if (e !is RunEvent.ModelReply && e !is RunEvent.ToolResult) flush()
        sink.event(e)
        if (e is RunEvent.ToolResult) flush()
    }

    override fun media(runId: String?, mediaId: Int, png: ByteArray) = sink.media(runId, mediaId, png)

    private fun flush() {
        val out = synchronized(pending) { pending.toList().also { pending.clear() } }
        out.forEach(sink::event)
    }
}
