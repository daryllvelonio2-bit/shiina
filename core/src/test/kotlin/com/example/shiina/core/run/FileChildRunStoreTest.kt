package com.example.shiina.core.run

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** P28 core: 子 Run 文件账本重开不丢,进行中的变未知,已结束的按最近条数裁剪。 */
class FileChildRunStoreTest {
    private fun tempFile(): File = File(Files.createTempDirectory("child-store").toFile(), "children.json")

    private fun record(id: String, phase: ChildPhase = ChildPhase.Completed) =
        ChildRecord(id, "parent", phase, result = "res-$id", atMs = 42, goal = "goal-$id")

    @Test fun roundTripAndRunningBecomesUnknownOnReopen() {
        val file = tempFile()
        val store = FileChildRunStore(file)
        store.save(record("done"))
        store.save(record("busy", ChildPhase.Running))

        val reopened = FileChildRunStore(file)
        assertEquals(ChildPhase.Completed, reopened.get("done")!!.phase)
        assertEquals("res-done", reopened.get("done")!!.result)
        assertEquals("goal-done", reopened.get("done")!!.goal)
        // 进程没了时还在跑的子任务只能记为未知,绝不重跑;改写也落盘。
        assertEquals(ChildPhase.Unknown, reopened.get("busy")!!.phase)
        assertEquals(ChildPhase.Unknown, FileChildRunStore(file).get("busy")!!.phase)
    }

    @Test fun endedTrimmedKeepingRunningAndJustSaved() {
        val file = tempFile()
        val store = FileChildRunStore(file, maxEnded = 2)
        store.save(record("run1", ChildPhase.Running))
        listOf("e1", "e2", "e3").forEach { store.save(record(it)) }
        val reopened = FileChildRunStore(file)
        assertEquals(listOf("run1", "e2", "e3"), reopened.all().map { it.id })
        assertEquals(ChildPhase.Unknown, reopened.get("run1")!!.phase)
    }

    @Test fun corruptFileQuarantinedAndStartsEmpty() {
        val file = tempFile()
        file.parentFile.mkdirs()
        file.writeText("{not json")
        val store = FileChildRunStore(file)
        assertTrue(store.all().isEmpty())
        assertTrue(file.parentFile.listFiles()!!.any { it.name.contains("corrupt") })
        store.save(record("one"))
        assertEquals("one", FileChildRunStore(file).get("one")!!.id)
    }
}
