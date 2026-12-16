package com.example.shiina.core.run

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** P31 core: durable FIFO claim/remove semantics and result+image receipts (uncertain image never resent). */
class FollowUpQueueResultDeliveryTest {
    private fun item(id: String, conv: String = "c1", text: String = "do $id") =
        QueuedFollowUp(id, conv, text)

    @Test fun claimOncePerConversationAndRemove() {
        val q = FollowUpQueue()
        q.add(item("1")); q.add(item("2")); q.add(item("3", conv = "c2"))
        val picked = q.claimNext(isFree = { true })
        assertEquals(listOf("1", "3"), picked.map { it.id })
        // claimed items are not handed out again; the next unclaimed item
        // in c1 is handed out when that conversation is focused/free.
        assertEquals(listOf("2"), q.claimNext(isFree = { true }, onlyConversation = "c1").map { it.id })
        assertNull(q.cancel("1")) // claimed cannot be cancelled
        assertNull(q.cancel("2"))
        assertTrue(q.remove("1"))
        val again = q.claimNext(isFree = { true }, onlyConversation = "c1")
        assertEquals(emptyList<QueuedFollowUp>(), again)
        assertEquals(listOf("2"), q.changes.value.filter { it.conversationId == "c1" }.map { it.id })
    }

    @Test fun busyConversationSkippedAndAlreadyStartedDeduped() {
        val q = FollowUpQueue()
        q.add(item("1")); q.add(item("2", conv = "c2"))
        val picked = q.claimNext(isFree = { it == "c2" })
        assertEquals(listOf("2"), picked.map { it.id })
        val q2 = FollowUpQueue()
        q2.add(item("1"))
        assertEquals(emptyList<QueuedFollowUp>(), q2.claimNext(isFree = { true }, alreadyStarted = { true }))
        assertEquals(listOf("1"), q2.pendingFor("c1").map { it.id })
    }

    @Test fun clearAndDropConversation() {
        val q = FollowUpQueue()
        q.add(item("1")); q.add(item("2", conv = "c2"))
        q.dropConversation("c2")
        assertEquals(listOf("1"), q.changes.value.map { it.id })
        assertEquals(listOf("1"), q.clear().map { it.id })
        assertTrue(q.changes.value.isEmpty())
        assertEquals(emptyList<QueuedFollowUp>(), q.clear())
    }

    @Test fun fileStoreRoundTripAndCorruptQuarantine() {
        val dir = Files.createTempDirectory("followup").toFile()
        val file = File(dir, "queue.json")
        val store = FileFollowUpQueueStore(file)
        val peer = ChannelPeer("telegram", "owner", "t1", replyReference = "msg-1")
        store.save(listOf(QueuedFollowUp("1", "c1", "hello", createdAt = 42,
            provenance = RunProvenance(RunOrigin.Channel, Attendance.Reachable), channelPeer = peer, channelMessageId = "m1")))
        val loaded = store.load().single()
        assertEquals("hello", loaded.text)
        assertEquals(42L, loaded.createdAt)
        assertEquals(RunOrigin.Channel, loaded.provenance.origin)
        assertEquals(peer, loaded.channelPeer)
        assertEquals("m1", loaded.channelMessageId)
        assertEquals(false, loaded.claimed)
        file.writeText("{not json")
        assertEquals(emptyList<QueuedFollowUp>(), store.load())
        assertTrue(dir.listFiles()!!.any { it.name.contains("corrupt") })
    }

    private class FakeChannel(override val id: String, results: Map<String, SendOutcome>,
        override val supportsImages: Boolean = true) : Channel {
        override val confirms: Boolean = true
        private val results = results.toMutableMap()
        val sent = mutableListOf<Delivery>()
        override fun start(sink: ChannelInputSink): AutoCloseable = AutoCloseable { }
        override fun isAlive(peer: ChannelPeer) = true
        override suspend fun send(peer: ChannelPeer, delivery: Delivery): SendOutcome {
            sent += delivery
            return results[delivery.id] ?: SendOutcome.Delivered
        }
    }

    @Test fun resultAndImagesDeliveredOnce() = runTest {
        val peer = ChannelPeer("telegram", "owner", "t1")
        val channel = FakeChannel("telegram", emptyMap())
        val outbox = Outbox()
        val result = Delivery.Result("r1", "t1", "done")
        ResultDelivery.prepare(outbox, channel, peer, result, listOf(
            ExportedImage("u1", "a.png", 10), ExportedImage("u2", "b.txt", 10), ExportedImage("u1", "a.png", 10)))
        assertEquals(DeliveryState.Delivered, ResultDelivery.send(outbox, channel, peer, result))
        // text + one deduped image (the .txt is not an image)
        assertEquals(listOf("r1", "r1:image:0"), channel.sent.map { it.id })
        // second send is a no-op receipt read, nothing resent
        assertEquals(DeliveryState.Delivered, ResultDelivery.send(outbox, channel, peer, result))
        assertEquals(2, channel.sent.size)
    }

    @Test fun uncertainImageIsNotResentAndNoticeSent() = runTest {
        val peer = ChannelPeer("telegram", "owner", "t1")
        val channel = FakeChannel("telegram", mapOf("r1:image:0" to SendOutcome.Uncertain))
        val outbox = Outbox()
        val result = Delivery.Result("r1", "t1", "done")
        ResultDelivery.prepare(outbox, channel, peer, result, listOf(ExportedImage("u1", "a.png", 10)))
        assertEquals(DeliveryState.Uncertain, ResultDelivery.send(outbox, channel, peer, result))
        val before = channel.sent.size
        assertEquals(DeliveryState.Uncertain, ResultDelivery.send(outbox, channel, peer, result))
        // only the explanation notice may be new; the image itself is never sent twice
        assertEquals(0, channel.sent.drop(before).count { it is Delivery.Image })
        assertTrue(channel.sent.any { it is Delivery.Notice })
    }
}
