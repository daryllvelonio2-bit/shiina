package com.example.shiina.task

import com.example.shiina.core.run.Channel
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.Delivery
import com.example.shiina.core.run.FileFollowUpQueueStore
import com.example.shiina.core.run.Outbox
import com.example.shiina.core.run.RunInbox
import com.example.shiina.core.run.SendOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * P31 host glue — JVM tests over a real [com.example.shiina.core.run.FollowUpQueue]
 * file ledger and core [com.example.shiina.core.run.ResultDelivery] round-trips
 * (fake channel only at the Channel seam, same shape as the core tests).
 * Core queue/delivery semantics themselves are covered in :core
 * FollowUpQueueResultDeliveryTest; these pin the app-side glue contract:
 * defer/claim/remove/clear/drop, steer handoff into the queue, and
 * deliverResult reporting true only on a core Delivered state.
 */
class FollowUpHostGlueTest {

    private fun tempStore(): Pair<File, FileFollowUpQueueStore> {
        val dir = Files.createTempDirectory("followup-glue").toFile()
        val file = File(dir, "queue.json")
        return file to FileFollowUpQueueStore(file)
    }

    private fun glue(
        store: FileFollowUpQueueStore,
        channel: Channel? = null,
        outbox: Outbox = Outbox(),
    ): FollowUpHostGlue =
        FollowUpHostGlue(store, outbox, TaskResultChannelPort { if (channel?.isAlive(it) == true) channel else null })

    private class FakeChannel(
        override val id: String = "telegram",
        results: Map<String, SendOutcome> = emptyMap(),
        override val supportsImages: Boolean = true,
    ) : Channel {
        override val confirms: Boolean = true
        private val results = results.toMutableMap()
        val sent = mutableListOf<Delivery>()
        override fun start(sink: com.example.shiina.core.run.ChannelInputSink): AutoCloseable = AutoCloseable { }
        override suspend fun send(peer: ChannelPeer, delivery: Delivery): SendOutcome {
            sent += delivery
            return results[delivery.id] ?: SendOutcome.Delivered
        }
    }

    private val peer = ChannelPeer("telegram", "owner", "t1")

    @Test fun deferPersistsAndBlankIsRefused() {
        val (file, store) = tempStore()
        val glue = glue(store)
        assertFalse(glue.defer("   ", "c1"))
        assertTrue(glue.defer("do it next", "c1", id = "m1"))
        // A fresh store over the same file reloads the durable item.
        val reloaded = FileFollowUpQueueStore(file).load()
        assertEquals(listOf("m1"), reloaded.map { it.id })
        assertEquals("do it next", reloaded.single().text)
        assertEquals(listOf("m1"), glue.pendingFor("c1").map { it.id })
    }

    @Test fun claimNextOncePerConversationThenRemoveAndCancelRules() {
        val (_, store) = tempStore()
        val glue = glue(store)
        glue.defer("one", "c1", id = "1")
        glue.defer("two", "c1", id = "2")
        glue.defer("other chat", "c2", id = "3")
        assertEquals(listOf("1", "3"), glue.claimNext(isFree = { true }).map { it.id })
        assertNull(glue.cancel("1")) // claimed cannot be cancelled
        assertTrue(glue.remove("1"))
        assertEquals(listOf("2"), glue.pendingFor("c1").map { it.id })
        val cancelled = glue.cancel("2")
        assertEquals("2", cancelled?.id)
        assertTrue(glue.pendingFor("c1").isEmpty())
    }

    @Test fun clearAndDropConversationPersist() {
        val (file, store) = tempStore()
        val glue = glue(store)
        glue.defer("one", "c1", id = "1")
        glue.defer("two", "c2", id = "2")
        glue.dropConversation("c2")
        assertEquals(listOf("1"), FileFollowUpQueueStore(file).load().map { it.id })
        assertEquals(listOf("1"), glue.clear().map { it.id })
        assertTrue(FileFollowUpQueueStore(file).load().isEmpty())
    }

    @Test fun steerHandoffDefersUnconsumedIntoQueueAndCancelledDiscards() {
        val (_, store) = tempStore()
        val glue = glue(store)
        val inbox = RunInbox()
        val coordinator = glue.steerCoordinatorFor(inbox = inbox, conversationId = "c1")
        coordinator.steer("later please", "m1")
        coordinator.handoffUnconsumed(cancelled = false)
        assertEquals(listOf("m1"), glue.pendingFor("c1").map { it.id })
        assertEquals("later please", glue.pendingFor("c1").single().text)

        val (_, store2) = tempStore()
        val glue2 = glue(store2)
        val coordinator2 = glue2.steerCoordinatorFor(inbox = RunInbox(), conversationId = "c1")
        coordinator2.steer("never mind", "m2")
        coordinator2.handoffUnconsumed(cancelled = true)
        assertTrue(glue2.pendingFor("c1").isEmpty())
    }

    @Test fun deliverResultTrueOnlyOnCoreDelivered() = runBlocking {
        val (_, store) = tempStore()
        val channel = FakeChannel()
        val glue = glue(store, channel)
        val result = Delivery.Result("r1", "t1", "done")
        assertTrue(glue.deliverResult(peer, result))
        assertEquals(listOf("r1"), channel.sent.map { it.id })
        // Second call: core receipt says Delivered without resending.
        assertTrue(glue.deliverResult(peer, result))
        assertEquals(1, channel.sent.size)
    }

    @Test fun deliverResultFalseOnFailedUncertainAndMissingChannel() = runBlocking {
        val (_, store) = tempStore()
        val failing = FakeChannel(results = mapOf("r2" to SendOutcome.Failed))
        val glueFail = glue(store, failing)
        val failedResult = Delivery.Result("r2", "t1", "done")
        assertFalse(glueFail.deliverResult(peer, failedResult))
        assertTrue(failing.sent.any { it is Delivery.Notice })

        val uncertain = FakeChannel(results = mapOf("r3:image:0" to SendOutcome.Uncertain))
        val glueUncertain = glue(FileFollowUpQueueStore(Files.createTempDirectory("fq2").toFile().resolve("q.json")), uncertain)
        val uncertainResult = Delivery.Result("r3", "t1", "done")
        assertFalse(
            glueUncertain.deliverResult(
                peer, uncertainResult,
                files = listOf(com.example.shiina.core.run.ExportedImage("u1", "a.png", 10)),
            ),
        )

        val (_, store3) = tempStore()
        val glueNone = glue(store3, channel = null)
        val noChannelResult = Delivery.Result("r4", "t1", "done")
        assertFalse(glueNone.prepareResult(peer, noChannelResult))
        assertNull(glueNone.sendResult(peer, noChannelResult))
        assertFalse(glueNone.deliverResult(peer, noChannelResult))
    }
}
