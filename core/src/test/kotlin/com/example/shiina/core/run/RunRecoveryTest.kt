package com.example.shiina.core.run

import com.example.shiina.core.agent.Turn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** P24/P31 core: interrupted runs are told exactly once; an uncertain result is never resent. */
class RunRecoveryTest {
    private class RecordingChannel(
        override val id: String,
        private val outcomes: Map<String, SendOutcome> = emptyMap(),
    ) : Channel {
        override val confirms: Boolean = true
        val sent = mutableListOf<Delivery>()
        override fun start(sink: ChannelInputSink): AutoCloseable = AutoCloseable { }
        override suspend fun send(peer: ChannelPeer, delivery: Delivery): SendOutcome {
            sent += delivery
            return outcomes[delivery.id] ?: SendOutcome.Delivered
        }
    }

    private class FakeTriggers : TriggerOutcomes {
        val interrupted = mutableListOf<Pair<String, String>>()
        val delivered = mutableListOf<String>()
        val actionFailed = mutableListOf<Pair<String, String>>()
        override fun interrupted(key: String, reason: String) { interrupted += key to reason }
        override fun delivered(key: String) { delivered += key }
        override fun actionFailed(key: String, reason: String) { actionFailed += key to reason }
    }

    private class FakeTurns {
        val appended = mutableListOf<Triple<String, Turn, Long>>()
    }

    private fun recovery(
        store: RunStore, outbox: Outbox, channels: Map<String, RecordingChannel>,
        triggers: FakeTriggers, turns: FakeTurns,
    ) = RunRecovery(
        store = store, outbox = outbox,
        channels = { channels[it] },
        triggers = triggers,
        scope = CoroutineScope(Dispatchers.Unconfined),
        hasTurn = { threadId, runId -> turns.appended.any { it.first == threadId && it.second.runId == runId } },
        appendTurn = { threadId, turn, epoch -> turns.appended += Triple(threadId, turn, epoch) },
    )

    private fun stored(id: String, phase: RunPhase = RunPhase.Running) =
        StoredRun(id = RunId(id), threadId = "c1", goal = "the goal", phase = phase)

    @Test fun interruptedWithoutReplyAppendsTurnOnceAndNoticesOnce() = runBlocking {
        val store = MemoryRunStore()
        store.save(stored("k1").copy(userText = "user words", epoch = 7))
        val channel = RecordingChannel("local")
        val outbox = Outbox(MemoryOutboxStore())
        val turns = FakeTurns()
        val recovery = recovery(store, outbox, mapOf("local" to channel), FakeTriggers(), turns)

        assertEquals(listOf("k1"), recovery.recover().map { it.id.value })
        assertEquals(1, turns.appended.size)
        val (threadId, turn, epoch) = turns.appended.single()
        assertEquals("c1", threadId)
        assertEquals("user words", turn.userText)
        assertEquals("failed", turn.status)
        assertEquals("interrupted:k1", turn.runId)
        assertTrue(turn.outcome.contains("interrupted"))
        assertEquals(7L, epoch)
        assertEquals(listOf("interrupted:k1"), channel.sent.filterIsInstance<Delivery.Notice>().map { it.id })

        // Second cleanup pass: the ledger already has the notice, so nothing more is written or sent
        recovery.settleInterrupted()
        assertEquals(1, turns.appended.size)
        assertEquals(1, channel.sent.size)
    }

    @Test fun interruptedWithReplyDeliversRestoredResultAndEndsRun() = runBlocking {
        val store = MemoryRunStore()
        store.save(stored("k2").copy(
            reply = "done text", deliveryId = "result:k2",
            channelPeer = ChannelPeer("telegram", "owner", "c1"),
            triggerWindowKey = "w1", runSucceeded = true,
        ))
        val channel = RecordingChannel("telegram")
        val outbox = Outbox(MemoryOutboxStore())
        val triggers = FakeTriggers()
        val recovery = recovery(store, outbox, mapOf("telegram" to channel), triggers, FakeTurns())

        recovery.recover()
        assertEquals(RunPhase.Ended, store.get(RunId("k2"))!!.phase)
        val result = channel.sent.filterIsInstance<Delivery.Result>().single()
        assertEquals("result:k2", result.id)
        assertEquals("done text", result.text)
        assertTrue(result.restored)
        assertEquals(listOf("w1"), triggers.delivered)
        assertEquals(listOf("w1"), triggers.interrupted.map { it.first })
    }

    @Test fun uncertainResultIsNeverResent() = runBlocking {
        val store = MemoryRunStore()
        store.save(stored("k3").copy(
            reply = "done text", deliveryId = "result:k3",
            channelPeer = ChannelPeer("telegram", "owner", "c1"),
        ))
        val channel = RecordingChannel("telegram", mapOf("result:k3" to SendOutcome.Uncertain))
        val outbox = Outbox(MemoryOutboxStore())
        val recovery = recovery(store, outbox, mapOf("telegram" to channel), FakeTriggers(), FakeTurns())

        recovery.recover()
        assertEquals(RunPhase.Interrupted, store.get(RunId("k3"))!!.phase)
        assertTrue(outbox.get("uncertain:result:k3") != null)
        val sentAfterFirst = channel.sent.size

        recovery.settleInterrupted()
        assertEquals(sentAfterFirst, channel.sent.size)
    }

    @Test fun failedResultDeliveryNoticeUsesFailedId() = runBlocking {
        val peer = ChannelPeer("telegram", "owner", "t1")
        val channel = RecordingChannel("telegram", mapOf("r1" to SendOutcome.Failed))
        val outbox = Outbox(MemoryOutboxStore())
        val result = Delivery.Result("r1", "t1", "done")
        ResultDelivery.prepare(outbox, channel, peer, result, emptyList())
        assertEquals(DeliveryState.Failed, ResultDelivery.send(outbox, channel, peer, result))
        assertTrue(outbox.get("failed:r1") != null)
        assertEquals(listOf("r1", "failed:r1"), outbox.records().map { it.delivery.id })
    }

    @Test fun receiptsToKeepSkipsEndedRuns() {
        val ended = stored("e1", RunPhase.Ended)
        val open = stored("k4", RunPhase.Interrupted)
        val kept = RunRecovery.receiptsToKeep(listOf(ended, open))
        assertTrue("interrupted:k4" in kept)
        assertTrue("result:k4" in kept)
        assertTrue(kept.none { it.contains("e1") })
    }
}
