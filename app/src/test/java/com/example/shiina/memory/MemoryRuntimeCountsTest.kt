package com.example.shiina.memory

import com.example.shiina.core.learn.memory.MemoryItem
import com.example.shiina.core.learn.memory.MemoryKind
import com.example.shiina.core.learn.memory.MemorySource
import com.example.shiina.core.learn.memory.MemoryStatus
import com.example.shiina.skills.SkillImportRequest
import org.junit.Assert.assertEquals
import org.junit.Test

/** JVM tests for the pure P150 count/import derivation over the real memory item model. */
class MemoryRuntimeCountsTest {

    private fun item(
        id: String,
        kind: MemoryKind,
        status: MemoryStatus = MemoryStatus.active,
        pinned: Boolean = false,
    ) = MemoryItem(
        id = id,
        kind = kind,
        content = "content-$id",
        keywords = emptyList(),
        source = MemorySource(type = "manual", atMs = 0L),
        status = status,
        pinned = pinned,
        createdAt = 0L,
        updatedAt = 0L,
    )

    @Test
    fun countsDeriveFromRealItems() {
        val items = listOf(
            item("1", MemoryKind.fact),
            item("2", MemoryKind.preference, pinned = true),
            item("3", MemoryKind.procedure, status = MemoryStatus.pending),
            item("4", MemoryKind.procedure, status = MemoryStatus.pending, pinned = true),
        )
        val counts = memoryCountsOf(items)
        assertEquals(4, counts.total)
        assertEquals(2, counts.pending)
        assertEquals(2, counts.active)
        assertEquals(2, counts.pinned)
        assertEquals(
            mapOf(MemoryKind.fact to 1, MemoryKind.preference to 1, MemoryKind.procedure to 2),
            counts.byKind,
        )
    }

    @Test
    fun countsOfEmptyStoreAreZeroEverywhere() {
        val counts = memoryCountsOf(emptyList())
        assertEquals(0, counts.total)
        assertEquals(0, counts.pending)
        assertEquals(0, counts.active)
        assertEquals(0, counts.pinned)
        assertEquals(0, counts.byKind.values.sum())
    }

    @Test
    fun pendingImportCountOnlyCountsQueuedImports() {
        assertEquals(0, pendingImportRequestCount(null))
        assertEquals(0, pendingImportRequestCount(MemoryOpen()))
        assertEquals(0, pendingImportRequestCount(MemoryOpen(draftId = "draft-1")))
        assertEquals(1, pendingImportRequestCount(MemoryOpen(import = SkillImportRequest(text = "# skill"))))
        assertEquals(1, pendingImportRequestCount(MemoryOpen(draftId = "d", import = SkillImportRequest(fileName = "SKILL.md"))))
    }
}
