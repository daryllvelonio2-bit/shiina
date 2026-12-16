package com.example.shiina.core.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** P30 core: durable trigger ledger survives a reopen; a corrupt file is quarantined, never half-read. */
class FileTriggerStoreTest {
    private fun tempFile(): File = File(Files.createTempDirectory("trigger-store").toFile(), "plans.json")

    private fun recurring() = TriggerDefinition(id = "t1", threadId = "c1", goal = "check prices",
        nextAtMs = 1_000, intervalMs = 10_000)

    private fun oneShot() = TriggerDefinition(id = "once", threadId = "c1", goal = "remind me",
        nextAtMs = 5_000)

    @Test fun claimAdvancesAndPersistsAcrossReopen() {
        val file = tempFile()
        val store = FileTriggerStore(file)
        store.upsert(recurring())
        store.upsert(oneShot())

        val claimed = store.claimDue(nowMs = 1_500)
        assertEquals(listOf("t1"), claimed.map { it.triggerId })
        assertEquals(1_000L, claimed.single().dueAtMs)
        // the recurring plan moved to its next slot in the same write
        assertEquals(11_000L, store.get("t1")!!.nextAtMs)

        val reopened = FileTriggerStore(file)
        assertEquals(11_000L, reopened.get("t1")!!.nextAtMs)
        assertEquals(listOf("t1"), reopened.windows().map { it.triggerId })
        // not due again at the same instant
        assertTrue(reopened.claimDue(nowMs = 1_500).isEmpty())
    }

    @Test fun markDeliveredRetiresOneShotAndPersists() {
        val file = tempFile()
        val store = FileTriggerStore(file)
        store.upsert(oneShot())
        val window = store.claimDue(nowMs = 5_000).single()
        assertTrue(store.mark(window.key, TriggerWindowState.Delivered))
        store.retireDeliveredOneShots()
        assertEquals(null, store.get("once"))

        val reopened = FileTriggerStore(file)
        assertEquals(null, reopened.get("once"))
        assertTrue(reopened.windows().isEmpty())
    }

    @Test fun claimNowDoesNotMoveSchedule() {
        val file = tempFile()
        val store = FileTriggerStore(file)
        store.upsert(recurring())
        val window = store.claimNow("t1", nowMs = 500)!!
        assertEquals(1_000L, store.get("t1")!!.nextAtMs)
        assertFalse(store.mark("bogus:key", TriggerWindowState.Delivered))
        assertEquals(window.key, FileTriggerStore(file).windows().single().key)
    }

    @Test fun editPersistsAndRemovePersists() {
        val file = tempFile()
        val store = FileTriggerStore(file)
        store.upsert(recurring())
        assertTrue(store.edit(recurring().copy(goal = "edited goal")))
        assertEquals("edited goal", FileTriggerStore(file).get("t1")!!.goal)
        assertFalse(store.edit(recurring().copy(id = "missing")))
        store.remove("t1")
        assertEquals(null, FileTriggerStore(file).get("t1"))
    }

    @Test fun corruptFileQuarantinedAndStartsEmpty() {
        val file = tempFile()
        file.parentFile.mkdirs()
        file.writeText("{not json")
        val store = FileTriggerStore(file)
        assertTrue(store.all().isEmpty())
        assertTrue(file.parentFile.listFiles()!!.any { it.name.contains("corrupt") })
        // and the store is usable afterwards
        store.upsert(oneShot())
        assertEquals("once", FileTriggerStore(file).get("once")!!.id)
    }
}
