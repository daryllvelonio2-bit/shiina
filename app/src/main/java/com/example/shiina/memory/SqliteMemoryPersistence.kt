package com.example.shiina.memory

import com.example.shiina.core.learn.memory.MemoryItem
import com.example.shiina.core.learn.memory.MemoryKind
import com.example.shiina.core.learn.memory.MemoryPersistence
import com.example.shiina.core.learn.memory.MemoryRecord
import com.example.shiina.core.learn.memory.MemorySource
import com.example.shiina.core.learn.memory.MemoryStatus
import com.example.shiina.core.learn.memory.MemoryStoreDb
import com.example.shiina.core.learn.memory.ProfileEntry
import com.example.shiina.core.learn.memory.ProfileStatus
import com.example.shiina.core.learn.memory.RecordScope

/**
 * P2 backend: the existing `MemoryStore` API (whole-list semantics, undo
 * tokens, caps) persisted to the new SQLite store instead of the encrypted
 * blob. Global scope only here — scoped injection/tools land in P3/P4.
 * Disk is truth; `load()` reads bodies on demand, `save()` writes rows.
 */

class SqliteMemoryPersistence(
    private val db: MemoryStoreDb,
    private val clock: () -> Long = System::currentTimeMillis,
) : MemoryPersistence {

    /** Active global records (pending promoted, as the blob loader did). */
    override fun load(): List<MemoryItem> {
        ensureMigrated()
        return db.forScope(RecordScope.Global)
            .mapNotNull { meta -> db.readRecord(RecordScope.Global, meta.id)?.toItem(clock()) }
    }

    /** Rewrite the global scope to `items` (soft-delete rows not present). */
    override fun save(items: List<MemoryItem>) {
        val existing = db.forScope(RecordScope.Global).map { it.id }.toHashSet()
        val keep = items.map { it.id }.toHashSet()
        items.forEach { item -> db.put(RecordScope.Global, item.toRecord()) }
        existing.subtract(keep).forEach { id -> db.deleteRecord(RecordScope.Global, id) }
    }

    // ---- one-time migration from the legacy encrypted blobs ----

    internal var legacyMemoryItems: () -> List<MemoryItem> = { emptyList() }
    internal var legacyProfileLines: () -> List<String> = { emptyList() }

    @Volatile var lastMigration: MigrationResult? = null
    private var migrated = false

    fun ensureMigrated() {
        synchronized(this) {
            if (migrated) return
            migrated = true
            if (db.metaValue("migrated_from_blob") != null) return
            val legacyItems = runCatching { legacyMemoryItems() }.getOrDefault(emptyList())
            val legacyProfile = runCatching { legacyProfileLines() }.getOrDefault(emptyList())
            if (legacyItems.isEmpty() && legacyProfile.isEmpty()) {
                db.setMeta("migrated_from_blob", "empty")
                return
            }
            legacyItems.forEach { item ->
                runCatching { db.put(RecordScope.Global, item.toRecord()) }
            }
            if (legacyProfile.isNotEmpty()) {
                val current = db.identityBody()
                val merged = (listOf(current.trim(), legacyProfile.joinToString("\n")))
                    .filter { it.isNotBlank() }.joinToString("\n")
                db.setIdentity(merged)
            }
            db.setMeta("migrated_from_blob", "done")
            lastMigration = MigrationResult(legacyItems.size, legacyProfile.size, fromBlob = true)
        }
    }
}

data class MigrationResult(val items: Int, val identityLines: Int, val fromBlob: Boolean)

internal fun MemoryRecord.toItem(nowMs: Long): MemoryItem {
    val kind = when (category) {
        "user_profile", "preference" -> MemoryKind.preference
        "procedure" -> MemoryKind.procedure
        else -> MemoryKind.fact
    }
    val status = if (pending) MemoryStatus.pending else MemoryStatus.active
    val content = body.ifBlank {
        listOf(subject, predicate, obj).filter { it.isNotBlank() }.joinToString(" ")
    }
    return MemoryItem(
        id = id,
        kind = kind,
        content = content,
        keywords = tags,
        source = MemorySource(type = sourceType, quote = quote, conversationId = conversationId, atMs = createdAt),
        status = status,
        pinned = pinned,
        createdAt = createdAt,
        updatedAt = updatedAt,
        lastUsedAt = null,
        useCount = 0,
        replaces = replaces,
    )
}

internal fun MemoryItem.toRecord(): MemoryRecord {
    val category = when (kind) {
        MemoryKind.preference -> "user_profile"
        MemoryKind.procedure -> "procedure"
        MemoryKind.fact -> "fact"
    }
    val trimmed = content.trim()
    val subject = keywords.firstOrNull { it.startsWith("subject:") }?.removePrefix("subject:")
        ?: subjectOf(category)
    val predicate = keywords.firstOrNull { it.startsWith("predicate:") }?.removePrefix("predicate:")
        ?: predicateOf(trimmed)
    val obj = objOf(trimmed, subject, predicate)
    return MemoryRecord(
        id = id.ifBlank { deriveId(subject, predicate) },
        subject = subject,
        predicate = predicate,
        obj = obj,
        category = category,
        confidence = 1.0,
        pinned = pinned,
        sourceType = source.type,
        quote = source.quote,
        conversationId = source.conversationId,
        body = trimmed,
        createdAt = createdAt,
        updatedAt = updatedAt,
        isActive = status == MemoryStatus.active,
        pending = status == MemoryStatus.pending,
        replaces = replaces,
        tags = keywords.filterNot { it.startsWith("subject:") || it.startsWith("predicate:") },
    )
}

private fun deriveId(subject: String, predicate: String): String {
    fun slug(s: String): String =
        s.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { "x" }
    return "${slug(subject)}.${slug(predicate)}"
}

private fun subjectOf(category: String): String = when (category) {
    "procedure" -> "workflow"
    else -> "user"
}

private fun predicateOf(content: String): String {
    val words = content.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }
    return words.take(3).joinToString("_").ifBlank { "note" }
}

private fun objOf(content: String, subject: String, predicate: String): String {
    val sentence = content.trim()
    val obj = sentence.removePrefix("$subject $predicate").trim()
    return if (obj.isNotBlank()) obj else sentence
}

/** Legacy profile lines for the identity row (migration). */
internal fun profileLinesOf(entries: List<ProfileEntry>): List<String> =
    entries.filter { it.status == ProfileStatus.active }.map { "- ${it.text}" }
