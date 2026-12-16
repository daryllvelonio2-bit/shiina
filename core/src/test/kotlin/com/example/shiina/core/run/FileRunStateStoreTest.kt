package com.example.shiina.core.run

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** P24 core: durable run ledger survives a reopen; retention keeps open runs; corrupt file quarantined. */
class FileRunStateStoreTest {
    private fun tempFile(): File = File(Files.createTempDirectory("run-store").toFile(), "runs.json")

    private fun run(id: String, phase: RunPhase = RunPhase.Running) = StoredRun(
        id = RunId(id), threadId = "c1", goal = "goal-$id", phase = phase)

    @Test fun roundTripAcrossReopenKeepsEveryField() {
        val file = tempFile()
        val record = StoredRun(
            id = RunId("k1"), threadId = "c9", goal = "check it", phase = RunPhase.Aftercare,
            reply = "the reply", deliveryId = "result:k1", roundInProgress = true,
            triggerWindowKey = "w1", runSucceeded = false,
            channelPeer = ChannelPeer("telegram", "owner", "c9", group = "g1", replyReference = "m7"),
            channelMessageId = "m7", userText = "condition text", followUpId = "f1",
            recordId = "rec-1", epoch = 3,
        )
        FileRunStateStore(file).save(record)
        assertEquals(record, FileRunStateStore(file).get(RunId("k1")))
    }

    @Test fun retentionKeepsRecentTerminalAndEveryOpenRun() {
        val file = tempFile()
        val store = FileRunStateStore(file, maxEnded = 2)
        listOf("e1", "e2", "e3", "e4").forEach { store.save(run(it, RunPhase.Ended)) }
        store.save(run("open"))
        assertEquals(listOf("e3", "e4", "open"), store.all().map { it.id.value })
        assertEquals(listOf("e3", "e4", "open"), FileRunStateStore(file, maxEnded = 2).all().map { it.id.value })
    }

    @Test fun justSavedTerminalSurvivesRetention() {
        val file = tempFile()
        val store = FileRunStateStore(file, maxEnded = 0)
        store.save(run("old", RunPhase.Ended))
        store.save(run("new", RunPhase.Ended))
        assertEquals(listOf("new"), store.all().map { it.id.value })
    }

    @Test fun newScheduledRunTakesOverNeverStartedQueuedOne() {
        val file = tempFile()
        val store = FileRunStateStore(file)
        store.save(run("a", RunPhase.Queued).copy(triggerWindowKey = "w1"))
        store.save(run("b", RunPhase.Preparing).copy(triggerWindowKey = "w1"))
        assertNull(store.get(RunId("a")))
        assertEquals(listOf("b"), store.all().map { it.id.value })
        assertEquals(listOf("b"), FileRunStateStore(file).all().map { it.id.value })
    }

    @Test fun phasesRoundTrip() {
        val file = tempFile()
        val store = FileRunStateStore(file)
        val phases: List<Pair<RunPhase, RunPhase>> = listOf(
            RunPhase.Queued to RunPhase.Queued,
            RunPhase.Preparing to RunPhase.Preparing,
            RunPhase.Running to RunPhase.Running,
            RunPhase.WaitingUser("ask9") to RunPhase.WaitingUser("ask9"),
            RunPhase.Parked("ask9") to RunPhase.Parked("ask9"),
            RunPhase.Paused("why") to RunPhase.Paused("why"),
            RunPhase.Finishing to RunPhase.Finishing,
            RunPhase.Aftercare to RunPhase.Aftercare,
            RunPhase.Ended to RunPhase.Ended,
            RunPhase.Interrupted to RunPhase.Interrupted,
        )
        phases.forEachIndexed { i, (saved, _) -> store.save(run("p$i", saved)) }
        val reopened = FileRunStateStore(file)
        phases.forEachIndexed { i, (_, expected) ->
            assertEquals("phase p$i", expected, reopened.get(RunId("p$i"))!!.phase)
        }
    }

    @Test fun corruptFileIsQuarantinedAndReadAsEmpty() {
        val dir = Files.createTempDirectory("run-store-corrupt").toFile()
        val file = File(dir, "runs.json")
        file.writeText("{not json")
        assertTrue(FileRunStateStore(file).all().isEmpty())
        assertTrue(dir.listFiles()!!.any { it.name.contains("corrupt") })
    }
}
