package com.example.shiina.core.learn.memory

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * IMP-184: one conflict pair — the same (scope, subject, predicate)
 * held twice with different values (the active incumbent and a pending
 * proposal, or two pending proposals). Surfaced side-by-side in the
 * Pending Inbox so the user keeps one or merges cleanly.
 */
data class MemoryConflict(
    val scope: RecordScope,
    val subject: String,
    val predicate: String,
    /** The active (or earliest pending) record. */
    val existing: MetaView,
    /** The colliding record (pending proposal with a different value). */
    val incoming: MetaView,
)

/** IMP-184: one row of the export document (JSON/Markdown round-trip shape). */
@Serializable
data class MemoryExportRow(
    val id: String,
    val scope: String,
    val subject: String,
    val predicate: String,
    val obj: String,
    val category: String = "fact",
    val folder: String = "",
    val pinned: Boolean = false,
    val tags: List<String> = emptyList(),
    val body: String = "",
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
)

/** IMP-184: export result — how many rows were written and the document text. */
data class MemoryExportResult(
    val rows: List<MemoryExportRow>,
    val jsonText: String,
    val markdownText: String,
)

/**
 * IMP-184 helpers over [MemoryStoreDb] (no schema change):
 *
 * - [findConflicts]: pending proposals whose (subject, predicate)
 *   already has an active record with a DIFFERENT value, in [scope].
 *   This is the exact moment the user must choose (keep old / keep new
 *   / merge) instead of silently superseding on approve.
 * - [resolveConflict]: keep existing (deny the pending row), keep
 *   incoming (approve, superseding the incumbent), or merge (the
 *   incoming value wins but the incumbent's tags/pin merge in, and the
 *   incumbent is kept in history via superseded_by).
 * - [exportJson]/[exportMarkdown]/[importJson]: full-scope dump and
 *   foreign-file import that goes through the normal [MemoryStoreDb.put]
 *   path (secret scan + supersede rules apply; undecodable rows are
 *   skipped and reported, never half-written silently).
 * - [nearDuplicatePairs]/[consolidateNearDuplicates]: same-scope pairs
 *   whose normalized values are near-identical (case/punctuation only,
 *   or a containment) — merged into the newer record; losers are
 *   soft-deleted (audit trail kept).
 */
object MemoryConsolidation {

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    /** Pending-vs-active conflicts in [scope], newest incoming first. */
    fun findConflicts(store: MemoryStoreDb, scope: RecordScope): List<MemoryConflict> {
        val active = store.forScope(scope)
        val byKey = active.groupBy { it.subject to it.predicate }
        return store.pendingFor(scope).mapNotNull { pending ->
            val incumbent = byKey[pending.subject to pending.predicate]?.firstOrNull() ?: return@mapNotNull null
            if (normalizedValue(incumbent.obj) == normalizedValue(pending.obj)) null
            else MemoryConflict(scope, pending.subject, pending.predicate, incumbent, pending)
        }.sortedByDescending { it.incoming.updatedAt }
    }

    /**
     * Resolve one conflict. [keepIncoming] true = the pending value
     * wins (approve); false = the active value wins (deny the pending
     * row). [merge] keeps the incoming value but carries the
     * incumbent's tags and pin onto it before approving.
     */
    fun resolveConflict(
        store: MemoryStoreDb,
        conflict: MemoryConflict,
        keepIncoming: Boolean,
        merge: Boolean = false,
    ) {
        if (!keepIncoming) {
            store.denyPending(conflict.scope, conflict.incoming.id)
            return
        }
        if (merge) {
            val record = store.readRecord(conflict.scope, conflict.incoming.id)
            if (record != null) {
                val mergedTags = (record.tags + conflict.existing.tags).distinct()
                store.put(
                    conflict.scope,
                    record.copy(
                        pinned = record.pinned || conflict.existing.pinned,
                        tags = mergedTags,
                        pending = true,
                    ),
                )
            }
        }
        store.approvePending(conflict.scope, conflict.incoming.id)
    }

    /** Export every active record in [scope] (plus pending inbox rows flagged by [MemoryExportRow] callers via category). */
    fun exportStore(store: MemoryStoreDb, scope: RecordScope): MemoryExportResult {
        val rows = store.forScope(scope).map { meta ->
            val full = store.readRecord(scope, meta.id)
            MemoryExportRow(
                id = meta.id,
                scope = meta.scope.wire,
                subject = meta.subject,
                predicate = meta.predicate,
                obj = meta.obj,
                category = meta.category,
                folder = meta.folder,
                pinned = meta.pinned,
                tags = meta.tags,
                body = full?.body.orEmpty(),
                createdAt = full?.createdAt ?: 0,
                updatedAt = meta.updatedAt,
            )
        }.sortedBy { it.id }
        val jsonText = json.encodeToString(rows)
        val markdownText = buildString {
            append("# Shiina memories — ${scope.wire}\n\n")
            append("_${rows.size} record(s). Re-import with Memory > Import JSON._\n\n")
            for (row in rows) {
                append("## ${row.subject} · ${row.predicate}\n\n")
                append("${row.obj}\n\n")
                if (row.body.isNotBlank() && row.body != row.obj) append("${row.body}\n\n")
                append("- id: `${row.id}`\n")
                if (row.folder.isNotBlank()) append("- folder: `${row.folder}`\n")
                if (row.tags.isNotEmpty()) append("- tags: ${row.tags.joinToString(", ")}\n")
                if (row.pinned) append("- pinned: yes\n")
                append("\n")
            }
        }
        return MemoryExportResult(rows, jsonText, markdownText)
    }

    /**
     * Import a JSON export (the [exportJson] shape above). Rows go
     * through [MemoryStoreDb.put], so the secret scan, supersede rule,
     * and id de-duplication all apply; rows that fail validation are
     * skipped and counted. Returns (imported, skipped).
     */
    fun importJson(store: MemoryStoreDb, scope: RecordScope, jsonText: String): Pair<Int, Int> {
        val rows = runCatching {
            json.decodeFromString<List<MemoryExportRow>>(jsonText)
        }.getOrElse { return 0 to 1 }
        var imported = 0
        var skipped = 0
        for (row in rows) {
            val record = MemoryRecord(
                id = row.id.ifBlank { "import-${row.subject}-${row.predicate}".hashCode().toString() },
                subject = row.subject,
                predicate = row.predicate,
                obj = row.obj,
                category = row.category.ifBlank { "fact" },
                pinned = row.pinned,
                body = row.body,
                createdAt = row.createdAt,
                updatedAt = row.updatedAt,
                folder = row.folder,
                tags = row.tags,
            )
            val ok = runCatching {
                if (record.subject.isBlank() || record.predicate.isBlank() || record.obj.isBlank()) {
                    skipped++
                } else {
                    val cleaned = store.put(scope, record)
                    if (cleaned.id.isBlank()) skipped++ else imported++
                }
            }.isSuccess
            if (!ok) skipped++
        }
        return imported to skipped
    }

    /** Same-scope active pairs whose values are near-identical (normalized-equal or containment). */
    fun nearDuplicatePairs(store: MemoryStoreDb, scope: RecordScope): List<Pair<MetaView, MetaView>> {
        val actives = store.forScope(scope)
        val out = mutableListOf<Pair<MetaView, MetaView>>()
        for (i in actives.indices) {
            for (j in i + 1 until actives.size) {
                val a = actives[i]
                val b = actives[j]
                if (a.subject != b.subject || a.predicate != b.predicate) continue
                val na = normalizedValue(a.obj)
                val nb = normalizedValue(b.obj)
                if (na.isBlank() || nb.isBlank()) continue
                if (na == nb || na in nb || nb in na) out += a to b
            }
        }
        return out
    }

    /**
     * Merge each near-duplicate pair in [scope]: the newer record wins,
     * the older is soft-deleted (history kept), tags/pin merge onto the
     * winner. Returns how many records were consolidated away.
     */
    fun consolidateNearDuplicates(store: MemoryStoreDb, scope: RecordScope): Int {
        var merged = 0
        for ((a, b) in nearDuplicatePairs(store, scope)) {
            val winner = if (a.updatedAt >= b.updatedAt) a else b
            val loser = if (winner == a) b else a
            val winnerRecord = store.readRecord(scope, winner.id) ?: continue
            val mergedTags = (winnerRecord.tags + loser.tags).distinct()
            store.put(
                scope,
                winnerRecord.copy(
                    pinned = winnerRecord.pinned || store.readRecord(scope, loser.id)?.pinned == true,
                    tags = mergedTags,
                ),
            )
            store.deleteRecord(scope, loser.id)
            merged++
        }
        return merged
    }

    /** Case/punctuation-insensitive value key for conflict/duplicate comparison. */
    fun normalizedValue(value: String): String =
        value.trim().lowercase().trimEnd('.', '!', '?', ',').replace(Regex("\\s+"), " ")
}

/** IMP-184: JSON pretty-printer shape shared with the download helpers. */
fun memoryExportJson(rows: List<MemoryExportRow>): String =
    Json { prettyPrint = true }.encodeToString(rows)
