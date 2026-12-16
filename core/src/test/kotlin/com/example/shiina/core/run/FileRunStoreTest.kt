package com.example.shiina.core.run

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** P24 core: the run ledger survives reopening with every field intact, terminal states trimmed to the most recent count, bad files left in place. */
class FileRunStoreTest {
    private fun tempFile(): File = File(Files.createTempDirectory("run-store").toFile(), "runs.json")

    private fun run(id: String, phase: RunPhase = RunPhase.Running, reply: String? = null) = StoredRun(
        RunId(id), "c1", "goal-$id", phase, reply = reply, epoch = 7,
    )

    @Test fun roundTripPreservesAllFields() {
        val file = tempFile()
        val peer = ChannelPeer("telegram", "owner", "t1", group = "g1", replyReference = "m1")
        val store = FileRunStateStore(file)
        store.save(StoredRun(RunId("r1"), "c1", "goal", RunPhase.WaitingUser("ask-1"),
            reply = "ans", deliveryId = "d1", roundInProgress = true, triggerWindowKey = "t1:100",
            runSucceeded = false, channelPeer = peer, channelMessageId = "msg1",
            userText = "user words", followUpId = "f1", recordId = "rec1", epoch = 3))
        store.save(run("r2", RunPhase.Paused("waiting for you")))

        val reopened = FileRunStateStore(file)
        val one = reopened.get(RunId("r1"))!!
        assertEquals(RunPhase.WaitingUser("ask-1"), one.phase)
        assertEquals("ans", one.reply)
        assertEquals("d1", one.deliveryId)
        assertTrue(one.roundInProgress)
        assertEquals("t1:100", one.triggerWindowKey)
        assertEquals(false, one.runSucceeded)
        assertEquals(peer, one.channelPeer)
        assertEquals("msg1", one.channelMessageId)
        assertEquals("user words", one.userText)
        assertEquals("f1", one.followUpId)
        assertEquals("rec1", one.recordId)
        assertEquals(3L, one.epoch)
        assertEquals(RunPhase.Paused("waiting for you"), reopened.get(RunId("r2"))!!.phase)
    }

    @Test fun terminalRecordsTrimmedToRecentKeepingLiveAndJustSaved() {
        val file = tempFile()
        val store = FileRunStateStore(file, maxEnded = 2)
        listOf("e1", "e2", "e3", "e4").forEach { store.save(run(it, RunPhase.Ended)) }
        store.save(run("live", RunPhase.Running))
        val reopened = FileRunStateStore(file)
        assertEquals(listOf("e3", "e4", "live"), reopened.all().map { it.id.value })
    }

    @Test fun newScheduledRunTakesOverQueuedSlotInSameWrite() {
        val file = tempFile()
        val store = FileRunStateStore(file)
        store.save(StoredRun(RunId("old"), "c1", "g", RunPhase.Queued, triggerWindowKey = "t:1"))
        store.save(StoredRun(RunId("new"), "c1", "g", RunPhase.Preparing, triggerWindowKey = "t:1"))
        val reopened = FileRunStateStore(file)
        assertEquals(listOf("new"), reopened.all().map { it.id.value })
    }

    @Test fun corruptFileQuarantinedAndStartsEmpty() {
        val file = tempFile()
        file.parentFile.mkdirs()
        file.writeText("{not json")
        val store = FileRunStateStore(file)
        assertTrue(store.all().isEmpty())
        assertTrue(file.parentFile.listFiles()!!.any { it.name.contains("corrupt") })
        store.save(run("r1"))
        assertEquals("r1", FileRunStateStore(file).get(RunId("r1"))!!.id.value)
    }
}
