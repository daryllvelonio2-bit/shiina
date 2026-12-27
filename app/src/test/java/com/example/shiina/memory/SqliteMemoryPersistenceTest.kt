package com.example.shiina.memory

import com.example.shiina.core.learn.memory.MemoryItem
import com.example.shiina.core.learn.memory.MemoryKind
import com.example.shiina.core.learn.memory.MemoryPersistence
import com.example.shiina.core.learn.memory.MemorySource
import com.example.shiina.core.learn.memory.MemoryStatus
import com.example.shiina.core.learn.memory.MemoryStoreDb
import com.example.shiina.core.learn.memory.RecordScope
import com.example.shiina.core.learn.memory.memoryStoreDb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** JVM tests for the P2 SQLite persistence backend + legacy migration. */
class SqliteMemoryPersistenceTest {

    private fun item(
        id: String = "user-name",
        content: String = "The user's name is Daryll",
        kind: MemoryKind = MemoryKind.fact,
        keywords: List<String> = listOf("category:about_you"),
    ) = MemoryItem(
        id = id,
        kind = kind,
        content = content,
        keywords = keywords,
        source = MemorySource(type = "user_said", quote = "my name is Daryll", atMs = 100L),
        status = MemoryStatus.active,
        pinned = false,
        createdAt = 100L,
        updatedAt = 100L,
    )

    @Test
    fun saveThenLoadRoundTripsThroughSqlite() {
        val root = Files.createTempDirectory("shiina-p2").toFile()
        val db = memoryStoreDb(root)
        val persistence = SqliteMemoryPersistence(db)
        val store = com.example.shiina.core.learn.memory.MemoryStore(persistence, { 200L }, { "id-1" })

        val added = store.add(
            kind = MemoryKind.fact, content = "Lives in Cebu",
            keywords = listOf("category:about_you"),
            source = MemorySource(type = "manual", atMs = 200L), userAsked = true,
        )
        assertTrue(added.isSuccess)
        // Reopen the DB file: the row must be there (disk is truth).
        db.close()
        val reopened = memoryStoreDb(root)
        val items = SqliteMemoryPersistence(reopened).load()
        assertEquals(1, items.size)
        assertEquals("Lives in Cebu", items.single().content)
        reopened.close()
    }

    @Test
    fun migrationImportsLegacyItemsAndProfileOnce() {
        val root = Files.createTempDirectory("shiina-p2-mig").toFile()
        val db = memoryStoreDb(root)
        val persistence = SqliteMemoryPersistence(db)
        persistence.legacyMemoryItems = { listOf(item()) }
        persistence.legacyProfileLines = { listOf("- Prefers terse replies") }

        val loaded = persistence.load()
        assertEquals(1, loaded.size)
        assertEquals("The user's name is Daryll", loaded.single().content)
        assertTrue(db.identityBody().contains("Prefers terse replies"))

        // Second load does not re-import.
        persistence.legacyMemoryItems = { listOf(item(id = "user-other", content = "Should not appear")) }
        persistence.load()
        assertEquals(1, persistence.load().size)
        assertTrue(persistence.lastMigration != null)
        db.close()
    }

    @Test
    fun deletesVanishFromLoad() {
        val root = Files.createTempDirectory("shiina-p2-del").toFile()
        val db = memoryStoreDb(root)
        val persistence = SqliteMemoryPersistence(db)
        persistence.save(listOf(item()))
        assertEquals(1, persistence.load().size)
        persistence.save(emptyList())
        assertEquals(0, persistence.load().size)
        db.close()
    }

    // IMP-103: the Memory page's Pin/Unpin on a main-list row goes
    // through MemoryStore.setPinned; the flag must survive the SQLite
    // round-trip (item -> record -> item) or the row would read unpinned
    // after every reload.
    @Test
    fun pinSurvivesSqliteRoundTrip() {
        val root = Files.createTempDirectory("shiina-p2-pin").toFile()
        val db = memoryStoreDb(root)
        val persistence = SqliteMemoryPersistence(db)
        persistence.save(listOf(item()))
        assertEquals(false, persistence.load().single().pinned)

        val pinned = item().copy(pinned = true)
        persistence.save(listOf(pinned))
        assertEquals(true, persistence.load().single().pinned)

        persistence.save(listOf(item()))
        assertEquals(false, persistence.load().single().pinned)
        db.close()
    }
}
