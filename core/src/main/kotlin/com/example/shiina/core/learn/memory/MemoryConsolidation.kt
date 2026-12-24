package com.example.shiina.core.learn.memory

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * IMP-184: one conflict pair — the same (scope, subject, predicate)
 * held twice with different values (the active incumbent and a pending
 * proposal, or two pending proposals). Surfaced side-by-side in the
 * Pending Inbox so the user can keep one, merge, or delete both.
 */
data class MemoryConflict(
    val scope: RecordScope,
    val subject: String,
    val predicate: String,
    /** The active record, or the earliest pending proposal when [existingIsPending]. */
    val existing: MetaView,
    /** The colliding record (the later pending proposal, with a different value). */
    val incoming: MetaView,
    /** True when [existing] is itself an unapproved pending proposal (two-pending conflict). */
    val existingIsPending: Boolean = false,
)

/** IMP-184: how the user settled one [MemoryConflict]. */
enum class MemoryConflictResolution {
    /** Keep the current value; the incoming proposal is denied (30-day fingerprint). */
    KEEP_EXISTING,

    /** Keep the incoming value; it supersedes the incumbent (kept in history). */
    KEEP_INCOMING,

    /** Incoming value wins, but the incumbent tags, pin and body merge onto it first. */
    MERGE,

    /** Neither value is trusted: both are denied (fingerprinted) and removed. */
    DELETE_BOTH,
}

/** IMP-184: one row of the export document (JSON/Markdown round-trip shape). */
@Serializable
data class MemoryExportRow(
    val id: String = "",
    val scope: String = "",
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
    /** Pending inbox rows ride along so an export is a full-scope dump, not only actives. */
    val pending: Boolean = false,
    /** Provenance: who produced the fact (user_said, manual, inferred, imported). */
    val sourceType: String = "user_said",
    /** Provenance: the user's own words behind the fact, when stored. */
    val quote: String? = null,
    val confidence: Double = 1.0,
)

/** IMP-184: export result — how many rows were written and the document text. */
data class MemoryExportResult(
    val rows: List<MemoryExportRow>,
    val jsonText: String,
    val markdownText: String,
)

/**
 * IMP-184: import outcome. [skipped] counts blank, undecodable or
 * currently-denied rows; [secretSkipped] counts rows whose text
 * looked credential-shaped and was refused before any write.
 */
data class MemoryImportResult(
    val imported: Int,
    val skipped: Int,
    val secretSkipped: Int = 0,
)

/**
 * IMP-184 helpers over [MemoryStoreDb] (no schema change):
 *
 * - [findConflicts]: a pending proposal whose (subject, predicate)
 *   already has an active record with a DIFFERENT value, or two
 *   pending proposals for the same key with different values, in
 *   [scope]. This is the exact moment the user must choose (keep
 *   existing, keep incoming, merge, or delete both) instead of
 *   silently superseding on approve.
 * - [resolveConflict]: settles one conflict per [MemoryConflictResolution].
 *   Denials always fingerprint the rejected value for 30 days, so the
 *   saver does not re-propose it; superseded actives stay in history.
 * - [exportStore] / [exportAllScopes] / [importJson]: full dump (active
 *   plus pending rows, each row keeping its own scope and provenance)
 *   and foreign-file import that goes through the normal
 *   [MemoryStoreDb.put] path (secret scan, denied check and supersede
 *   rules apply; rows are put ACTIVE — pending rows must be re-decided
 *   in the Inbox, so an imported pending row lands active only when
 *   the caller exported it as such... see [importJson]).
 * - [nearDuplicatePairs] / [consolidateNearDuplicates]: same-scope,
 *   same-key pairs whose values are near-identical (normalized-equal,
 *   containment, or high token overlap) — merged into the newer
 *   record, preserving tags, pin, quote, timestamps and the
 *   provenance chain; losers are soft-deleted (audit trail kept),
 *   pending losers are hard-denied away.
 * - [shouldAutoConsolidate] / [autoConsolidateIfNeeded]: the
 *   no-tap path. Only near-identical pairs whose values ALSO clear
 *   [AUTO_CONSOLIDATE_SIMILARITY] (stricter than the surfacing
 *   threshold) merge without asking; metrically weaker pairs still
 *   wait for the confirm dialog, and real conflicts (different
 *   values) never auto-merge. Call in the Inbox load (see app) or
 *   from any save/import path; returns how many pairs merged away.
 */
object MemoryConsolidation {

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    /** Token-overlap at or above which two values count as near-duplicates. */
    const val NEAR_DUPLICATE_SIMILARITY: Double = 0.8

    /**
     * Token-overlap at or above which a near-duplicate pair merges
     * WITHOUT asking (normalized-equal and containment pairs always
     * qualify; see [shouldAutoConsolidate]). Deliberately stricter
     * than [NEAR_DUPLICATE_SIMILARITY]: pairs that only just clear
     * the surfacing threshold still wait for the Inbox confirm.
     */
    const val AUTO_CONSOLIDATE_SIMILARITY: Double = 0.9

    /**
     * Conflicts in [scope], newest incoming first. Each pending row
     * with a different value than the active incumbent for its key is
     * one conflict; when no active exists, a later pending row that
     * disagrees with the earliest pending row for its key is one too
     * ([MemoryConflict.existingIsPending] true).
     */
    fun findConflicts(store: MemoryStoreDb, scope: RecordScope): List<MemoryConflict> {
        val byKey = store.forScope(scope).groupBy { it.subject to it.predicate }
        val pendings = store.pendingFor(scope).sortedBy { it.updatedAt }
        val earliestPendingByKey = mutableMapOf<Pair<String, String>, MetaView>()
        val out = mutableListOf<MemoryConflict>()
        for (pending in pendings) {
            val key = pending.subject to pending.predicate
            val incumbent = byKey[key]?.firstOrNull()
            if (incumbent != null) {
                if (normalizedValue(incumbent.obj) != normalizedValue(pending.obj)) {
                    out += MemoryConflict(scope, pending.subject, pending.predicate, incumbent, pending)
                }
            } else {
                val earliest = earliestPendingByKey[key]
                if (earliest == null) {
                    earliestPendingByKey[key] = pending
                } else if (
                    earliest.id != pending.id &&
                    normalizedValue(earliest.obj) != normalizedValue(pending.obj)
                ) {
                    out += MemoryConflict(
                        scope, pending.subject, pending.predicate, earliest, pending,
                        existingIsPending = true,
                    )
                }
            }
        }
        return out.sortedByDescending { it.incoming.updatedAt }
    }

    /**
     * Resolve one conflict. [MemoryConflictResolution.KEEP_EXISTING]
     * denies the incoming proposal (and, for a two-pending conflict,
     * approves the kept proposal so "keep" leaves an active value);
     * [MemoryConflictResolution.KEEP_INCOMING]
     * approves it (superseding the active incumbent, if any);
     * [MemoryConflictResolution.MERGE] carries the incumbent tags,
     * pin, folder, quote and body onto the incoming record before
     * approving it; [MemoryConflictResolution.DELETE_BOTH] removes
     * and fingerprints both sides.
     */
    fun resolveConflict(
        store: MemoryStoreDb,
        conflict: MemoryConflict,
        resolution: MemoryConflictResolution,
    ) {
        val scope = conflict.scope
        when (resolution) {
            MemoryConflictResolution.KEEP_EXISTING -> {
                store.deny(scope, conflict.incoming.subject, conflict.incoming.predicate, conflict.incoming.obj)
                denyOrDelete(store, scope, conflict.incoming)
                // Two-pending: the kept side is still only a proposal, so
                // approve it — "keep existing" must leave an active value,
                // not a row still waiting for a second decision.
                if (conflict.existingIsPending) {
                    store.approvePending(scope, conflict.existing.id)
                }
            }

            MemoryConflictResolution.KEEP_INCOMING -> {
                if (conflict.existingIsPending) {
                    store.deny(scope, conflict.existing.subject, conflict.existing.predicate, conflict.existing.obj)
                    denyOrDelete(store, scope, conflict.existing)
                }
                store.approvePending(scope, conflict.incoming.id)
            }

            MemoryConflictResolution.MERGE -> {
                val record = store.readRecord(scope, conflict.incoming.id) ?: return
                val existingRecord = store.readRecord(scope, conflict.existing.id)
                val merged = mergedRecord(record, existingRecord, appendLoserBody = true)
                // re-save as pending first so put() does not supersede
                // anything yet; approvePending below settles the key.
                store.put(scope, merged.copy(pending = true))
                if (conflict.existingIsPending) {
                    store.deny(scope, conflict.existing.subject, conflict.existing.predicate, conflict.existing.obj)
                    denyOrDelete(store, scope, conflict.existing)
                }
                store.approvePending(scope, conflict.incoming.id)
            }

            MemoryConflictResolution.DELETE_BOTH -> {
                store.deny(scope, conflict.existing.subject, conflict.existing.predicate, conflict.existing.obj)
                store.deny(scope, conflict.incoming.subject, conflict.incoming.predicate, conflict.incoming.obj)
                denyOrDelete(store, scope, conflict.incoming)
                denyOrDelete(store, scope, conflict.existing)
            }
        }
    }

    /** Pending rows are hard-denied away; anything active is soft-deleted (audit kept). */
    private fun denyOrDelete(store: MemoryStoreDb, scope: RecordScope, row: MetaView) {
        if (row.pending) {
            store.denyPending(scope, row.id)
        } else {
            store.deleteRecord(scope, row.id)
        }
    }

    /**
     * Merge [loser] provenance onto [winner]: tags and pin union,
     * quote and source fall back to the loser when the winner lacks
     * them, the earlier creation time and confidence floor survive,
     * and the winner records the loser in its replaces chain. With
     * [appendLoserBody] the loser body text is appended as a second
     * paragraph (explicit merge); otherwise the winner body wins and
     * the loser body only fills a blank (near-duplicate consolidation,
     * where the bodies are meant to say the same thing).
     */
    private fun mergedRecord(
        winner: MemoryRecord,
        loser: MemoryRecord?,
        appendLoserBody: Boolean,
    ): MemoryRecord {
        if (loser == null || loser.id == winner.id) return winner
        val created = listOf(winner.createdAt, loser.createdAt)
            .filter { it > 0L }.minOrNull() ?: winner.createdAt
        val bodies = if (appendLoserBody) {
            listOf(winner.body.trim(), loser.body.trim())
                .filter { it.isNotEmpty() }
                .distinctBy { normalizedValue(it) }
        } else {
            listOf(winner.body.ifBlank { loser.body }.trim()).filter { it.isNotEmpty() }
        }
        return winner.copy(
            folder = winner.folder.ifBlank { loser.folder },
            pinned = winner.pinned || loser.pinned,
            tags = (winner.tags + loser.tags).distinct(),
            quote = winner.quote ?: loser.quote,
            sourceType = winner.sourceType.ifBlank { loser.sourceType },
            body = bodies.joinToString("\n\n"),
            createdAt = created,
            confidence = maxOf(winner.confidence, loser.confidence),
            replaces = winner.replaces ?: loser.id,
        )
    }

    /** Export one scope: every active record plus its pending inbox rows. */
    fun exportStore(store: MemoryStoreDb, scope: RecordScope): MemoryExportResult =
        exportRows(store, listOf(scope), scope.wire)

    /** Export several scopes at once; each row keeps its own scope wire value. */
    fun exportAllScopes(store: MemoryStoreDb, scopes: List<RecordScope>): MemoryExportResult =
        exportRows(store, scopes.distinct(), "all scopes")

    private fun exportRows(
        store: MemoryStoreDb,
        scopes: List<RecordScope>,
        title: String,
    ): MemoryExportResult {
        val rows = scopes.flatMap { scope ->
            (store.forScope(scope) + store.pendingFor(scope)).map { meta ->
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
                    pending = meta.pending,
                    sourceType = full?.sourceType?.ifBlank { meta.sourceType } ?: meta.sourceType,
                    quote = full?.quote,
                    confidence = meta.confidence,
                )
            }
        }.sortedWith(compareBy<MemoryExportRow>({ it.scope }, { it.subject }, { it.predicate }, { it.id }))
        val jsonText = json.encodeToString(rows)
        val markdownText = buildString {
            append("# Shiina memories — $title\n\n")
            append("_${rows.size} record(s). Re-import with Memory > Import JSON._\n\n")
            for (row in rows) {
                append("## ${row.subject} · ${row.predicate}\n\n")
                append("${row.obj}\n\n")
                if (row.body.isNotBlank() && row.body != row.obj) append("${row.body}\n\n")
                append("- id: `${row.id}`\n")
                append("- scope: `${row.scope}`\n")
                if (row.folder.isNotBlank()) append("- folder: `${row.folder}`\n")
                if (row.tags.isNotEmpty()) append("- tags: ${row.tags.joinToString(", ")}\n")
                if (row.pinned) append("- pinned: yes\n")
                if (row.pending) append("- pending: yes\n")
                row.quote?.takeIf { it.isNotBlank() }?.let { append("- quote: $it\n") }
                append("\n")
            }
        }
        return MemoryExportResult(rows, jsonText, markdownText)
    }

    /**
     * Import a JSON export (the [exportStore] shape: a bare array of
     * rows, or an object wrapping one under a memories, records or
     * rows key). Each row lands in its OWN scope when the row names
     * one; [scope] is only the fallback for rows with a blank or
     * session-less scope. Rows go through [MemoryStoreDb.put], so the
     * supersede rule applies. Rows land ACTIVE even when their export
     * row was pending: importing is an explicit user choice (pick or
     * paste a file), and this helper is also the backup-restore path,
     * where pending rows must come back live. The exported
     * [MemoryExportRow.pending] flag stays in the document so a
     * stricter importer can honour it later. Secret-shaped rows
     * and currently-denied rows are counted, never written. Returns
     * the counts; an undecodable document counts as one skipped row.
     */
    fun importJson(store: MemoryStoreDb, scope: RecordScope, jsonText: String): MemoryImportResult {
        val rows = decodeRows(jsonText) ?: return MemoryImportResult(0, 1, 0)
        return writeImportedRows(store, scope, rows)
    }

    /**
     * Import a Markdown export (the [exportRows] shape: one `## subject ·
     * predicate` section per row, the value on the first line after the
     * heading, an optional body paragraph, then `- key: value` bullets
     * for id/scope/folder/tags/pinned/pending/quote). Row rules are the
     * same as [importJson] via [writeImportedRows]; sections without a
     * parseable heading count as one skipped row. An undecodable
     * document (no sections at all) counts as one skipped row.
     */
    fun importMarkdown(store: MemoryStoreDb, scope: RecordScope, markdownText: String): MemoryImportResult {
        val rows = decodeMarkdownRows(markdownText) ?: return MemoryImportResult(0, 1, 0)
        return writeImportedRows(store, scope, rows)
    }

    /** Shared row-write loop for [importJson]/[importMarkdown]: secret scan, blank and denied checks, then put ACTIVE in the row scope. */
    private fun writeImportedRows(store: MemoryStoreDb, scope: RecordScope, rows: List<MemoryExportRow>): MemoryImportResult {
        var imported = 0
        var skipped = 0
        var secretSkipped = 0
        for (row in rows) {
            val destScope = destScopeOf(row.scope, scope)
            val texts = listOf(row.subject, row.predicate, row.obj, row.body, row.quote.orEmpty())
            if (texts.any { SecretScan.isSecret(it) }) {
                secretSkipped++
                continue
            }
            if (row.subject.isBlank() || row.predicate.isBlank() || row.obj.isBlank()) {
                skipped++
                continue
            }
            if (store.isDenied(destScope, row.subject, row.predicate, row.obj)) {
                skipped++
                continue
            }
            val record = MemoryRecord(
                id = row.id.ifBlank {
                    "import-${row.subject}-${row.predicate}".hashCode().toString()
                },
                subject = row.subject,
                predicate = row.predicate,
                obj = row.obj,
                category = row.category.ifBlank { "fact" },
                confidence = row.confidence.coerceIn(0.0, 1.0),
                pinned = row.pinned,
                sourceType = row.sourceType.ifBlank { "imported" },
                quote = row.quote,
                body = row.body.ifBlank {
                    listOf(row.subject, row.predicate, row.obj).joinToString(" ")
                },
                createdAt = row.createdAt,
                updatedAt = row.updatedAt,
                folder = row.folder,
                tags = row.tags,
                scope = destScope.wire,
                pending = false,
            )
            val ok = runCatching { store.put(destScope, record) }
                .map { it.id.isNotBlank() }
                .getOrDefault(false)
            if (ok) imported++ else skipped++
        }
        return MemoryImportResult(imported, skipped, secretSkipped)
    }

    /** The row's own scope when usable, else the caller fallback. */
    private fun destScopeOf(rowScope: String, fallback: RecordScope): RecordScope {
        val clean = rowScope.trim()
        if (clean.isBlank()) return fallback
        val parsed = RecordScope.parse(clean)
        return when (parsed) {
            RecordScope.Global -> RecordScope.Global
            is RecordScope.Session ->
                if (parsed.conversationId.isBlank()) fallback else parsed
        }
    }

    /** Bare arrays and the memories/records/rows wrapper objects both decode. */
    private fun decodeRows(jsonText: String): List<MemoryExportRow>? {
        val root = runCatching { json.parseToJsonElement(jsonText) }.getOrNull() ?: return null
        val array: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> listOf("memories", "records", "rows")
                .firstNotNullOfOrNull { (root[it] as? JsonArray)?.takeIf { a -> a.isNotEmpty() } }
                ?: return null
            else -> return null
        }
        return runCatching {
            json.decodeFromString<List<MemoryExportRow>>(array.toString())
        }.getOrNull()
    }

    /**
     * Parse the [exportRows] Markdown shape back into rows. Sections are
     * split on `## ` headings ("subject · predicate"); the first
     * non-blank line after a heading is the value and a second paragraph
     * line before the bullets is the body (only when it differs from the
     * value, matching the exporter's suppression). Bullets are
     * "- id: `x`", "- scope: `x`", "- folder: `x`", "- tags: a, b",
     * "- pinned: yes", "- pending: yes", "- quote: ...". Returns null
     * when the document has no `## ` sections at all.
     */
    private fun decodeMarkdownRows(markdownText: String): List<MemoryExportRow>? {
        val sections = mutableListOf<List<String>>()
        var current: MutableList<String>? = null
        for (line in markdownText.lineSequence()) {
            if (line.startsWith("## ")) {
                val section = mutableListOf(line.removePrefix("## ").trim())
                sections += section
                current = section
            } else {
                current?.add(line)
            }
        }
        if (sections.isEmpty()) return null
        return sections.map { lines ->
            val heading = lines.first()
            val subject = heading.substringBefore(" \u00b7 ").trim()
            val predicate = heading.substringAfter(" \u00b7 ", "").trim()
            var obj = ""
            var body = ""
            var id = ""
            var rowScope = ""
            var folder = ""
            var tags: List<String> = emptyList()
            var pinned = false
            var pending = false
            var quote: String? = null
            for (line in lines.drop(1)) {
                val trimmed = line.trim()
                when {
                    trimmed.startsWith("- id:") -> id = trimmed.removePrefix("- id:").trim().trim('`')
                    trimmed.startsWith("- scope:") -> rowScope = trimmed.removePrefix("- scope:").trim().trim('`')
                    trimmed.startsWith("- folder:") -> folder = trimmed.removePrefix("- folder:").trim().trim('`')
                    trimmed.startsWith("- tags:") -> tags = trimmed.removePrefix("- tags:")
                        .trim().split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    trimmed.startsWith("- pinned:") -> pinned = trimmed.removePrefix("- pinned:").trim() == "yes"
                    trimmed.startsWith("- pending:") -> pending = trimmed.removePrefix("- pending:").trim() == "yes"
                    trimmed.startsWith("- quote:") -> quote = trimmed.removePrefix("- quote:").trim().ifBlank { null }
                    obj.isBlank() && trimmed.isNotBlank() -> obj = trimmed
                    body.isBlank() && obj.isNotBlank() && trimmed.isNotBlank() && trimmed != obj -> body = trimmed
                }
            }
            MemoryExportRow(
                id = id, scope = rowScope, subject = subject, predicate = predicate,
                obj = obj, folder = folder, pinned = pinned, tags = tags,
                body = body, pending = pending, quote = quote,
            )
        }
    }

    /**
     * Same-scope, same-key near-duplicate pairs among active and
     * pending rows: values normalized-equal, one contained in the
     * other, or token overlap at or above [NEAR_DUPLICATE_SIMILARITY].
     * Newest pairs first.
     */
    fun nearDuplicatePairs(store: MemoryStoreDb, scope: RecordScope): List<Pair<MetaView, MetaView>> {
        val all = store.forScope(scope) + store.pendingFor(scope)
        val out = mutableListOf<Pair<MetaView, MetaView>>()
        for ((_, group) in all.groupBy { it.subject to it.predicate }) {
            for (i in group.indices) {
                for (j in i + 1 until group.size) {
                    val a = group[i]
                    val b = group[j]
                    if (a.id == b.id) continue
                    if (isNearDuplicateValue(a.obj, b.obj)) out += a to b
                }
            }
        }
        return out.sortedByDescending { maxOf(it.first.updatedAt, it.second.updatedAt) }
    }

    /** True when two values say near the same thing (see [nearDuplicatePairs]). */
    fun isNearDuplicateValue(a: String, b: String): Boolean {
        val na = normalizedValue(a)
        val nb = normalizedValue(b)
        if (na.isBlank() || nb.isBlank()) return false
        if (na == nb) return true
        val shorter = if (na.length <= nb.length) na else nb
        val longer = if (na.length <= nb.length) nb else na
        if (shorter.length >= 3 && shorter in longer) return true
        return valueSimilarity(a, b) >= NEAR_DUPLICATE_SIMILARITY
    }

    /** Word-set Jaccard overlap of two values (1.0 when both tokenize empty). */
    fun valueSimilarity(a: String, b: String): Double {
        val ta = valueTokens(a)
        val tb = valueTokens(b)
        if (ta.isEmpty() && tb.isEmpty()) return 1.0
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        val union = ta union tb
        return (ta intersect tb).size.toDouble() / union.size.toDouble()
    }

    /** Lowercase alphanumeric word tokens of a value. */
    fun valueTokens(value: String): Set<String> =
        value.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()

    /**
     * Merge each near-duplicate pair in [scope] whose values clear
     * [shouldAutoConsolidate]; the rest stay for the Inbox confirm.
     * Runs the same [consolidateNearDuplicates] merge (newer wins,
     * provenance unions, loser soft-deleted or hard-denied), so an
     * auto-merge is invisible except for the vanished duplicate.
     * Returns how many records were consolidated away.
     */
    fun autoConsolidateIfNeeded(store: MemoryStoreDb, scope: RecordScope): Int {
        val pairs = nearDuplicatePairs(store, scope)
            .filter { (a, b) -> shouldAutoConsolidate(a.obj, b.obj) }
        if (pairs.isEmpty()) return 0
        var merged = 0
        for ((a, b) in pairs) {
            val fullA = store.readRecord(scope, a.id) ?: continue
            val fullB = store.readRecord(scope, b.id) ?: continue
            if (!fullA.isActive || !fullB.isActive) continue
            if (!shouldAutoConsolidate(fullA.obj, fullB.obj)) continue
            val winner = pickWinner(fullA, fullB)
            val loser = if (winner.id == fullA.id) fullB else fullA
            val winnerPending = winner.pending && loser.pending
            store.put(scope, mergedRecord(winner, loser, appendLoserBody = false).copy(pending = winnerPending))
            if (loser.pending) {
                store.denyPending(scope, loser.id)
            } else {
                store.deleteRecord(scope, loser.id)
            }
            val loserAfter = store.readRecord(scope, loser.id)
            if (loserAfter == null || !loserAfter.isActive) merged++
        }
        return merged
    }

    /**
     * Auto-consolidate several scopes; returns the total merged away.
     * Pairs below [AUTO_CONSOLIDATE_SIMILARITY] (and not
     * normalized-equal/contained) are left for the confirm dialog.
     */
    fun autoConsolidateAllScopes(store: MemoryStoreDb, scopes: List<RecordScope>): Int =
        scopes.distinct().sumOf { autoConsolidateIfNeeded(store, it) }

    /**
     * True when two values are near-identical enough to merge
     * without asking: normalized-equal, containment, or token
     * overlap at or above [AUTO_CONSOLIDATE_SIMILARITY].
     */
    fun shouldAutoConsolidate(a: String, b: String): Boolean {
        if (!isNearDuplicateValue(a, b)) return false
        val na = normalizedValue(a)
        val nb = normalizedValue(b)
        if (na == nb) return true
        // Containment alone ("...echo" vs "...delta") is a weaker pair:
        // it surfaces for confirm but never auto-merges — only pairs at
        // AUTO_CONSOLIDATE_SIMILARITY similarity (stricter than the 0.8
        // surfacing bar) merge without asking.
        return valueSimilarity(a, b) >= AUTO_CONSOLIDATE_SIMILARITY
    }

    /**
     * Merge each near-duplicate pair in [scope]. The newer record
     * wins (ties: pinned, then active over pending); tags, pin,
     * quote, earlier creation time and the replaces chain merge onto
     * the winner (see mergedRecord). An active loser is soft-deleted
     * (history kept); a pending loser is denied away. A pending
     * winner facing an active loser is put active, so consolidation
     * never leaves a scope holding only an unapproved duplicate.
     * Returns how many records were consolidated away.
     */
    fun consolidateNearDuplicates(store: MemoryStoreDb, scope: RecordScope): Int {
        var merged = 0
        for ((a, b) in nearDuplicatePairs(store, scope)) {
            val fullA = store.readRecord(scope, a.id) ?: continue
            val fullB = store.readRecord(scope, b.id) ?: continue
            if (!fullA.isActive || !fullB.isActive) continue
            val winner = pickWinner(fullA, fullB)
            val loser = if (winner.id == fullA.id) fullB else fullA
            val winnerPending = winner.pending && loser.pending
            store.put(scope, mergedRecord(winner, loser, appendLoserBody = false).copy(pending = winnerPending))
            if (loser.pending) {
                store.denyPending(scope, loser.id)
            } else {
                store.deleteRecord(scope, loser.id)
            }
            val loserAfter = store.readRecord(scope, loser.id)
            if (loserAfter == null || !loserAfter.isActive) merged++
        }
        return merged
    }

    /** Consolidate several scopes; returns the total merged away. */
    fun consolidateAllScopes(store: MemoryStoreDb, scopes: List<RecordScope>): Int =
        scopes.distinct().sumOf { consolidateNearDuplicates(store, it) }

    /** Newer wins; ties break to pinned, then active over pending, then the first argument. */
    private fun pickWinner(a: MemoryRecord, b: MemoryRecord): MemoryRecord = when {
        a.updatedAt != b.updatedAt -> if (a.updatedAt > b.updatedAt) a else b
        a.pinned != b.pinned -> if (a.pinned) a else b
        a.pending != b.pending -> if (!a.pending) a else b
        else -> a
    }

    /** Case/punctuation-insensitive value key for conflict/duplicate comparison. */
    fun normalizedValue(value: String): String =
        value.trim().lowercase().trimEnd('.', '!', '?', ',').replace(Regex("\\s+"), " ")
}

/** IMP-184: JSON pretty-printer shape shared with the download helpers. */
fun memoryExportJson(rows: List<MemoryExportRow>): String =
    Json { prettyPrint = true }.encodeToString(rows)
