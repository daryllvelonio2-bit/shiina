package com.example.shiina.core.safety.verify

import com.example.shiina.core.model.takeLastWhole
import com.example.shiina.core.model.takeWhole
import com.example.shiina.core.screen.observation.InputHints
import com.example.shiina.core.screen.observation.ObsKind
import com.example.shiina.core.screen.observation.Observation
import com.example.shiina.core.run.record.Redactor

/**
 * Everything the assistant actually read during a task (the evidence ledger): screen reads, web reads, command output and files read, facts from tool results.
 * Runtime checking and evaluation scoring use the same ledger and the same picking rules ([forAnswer]), so the two sides never see different material.
 *
 * - Before entry, mask API-Key-shaped strings ([Redactor.text]; verification codes and order numbers stay as-is, users often ask about exactly those); each entry is capped by source; identical original text keeps only the most recent copy (provenance updates along).
 *   Text typed by the user during takeover (not the assistant's, in a field read after takeover) is not recorded; lines of command output appearing verbatim in the command itself (echoes) are not recorded.
 * - Total size is capped ([capChars]): overflow drops the oldest first. This is an in-memory safety cap; normal tasks never reach it.
 * - Entries handed to checking ([forAnswer]): every entry containing some fact from the answer (none dropped), and for each app or URL the answer mentions, the most recent entry mentioning it
 *   ((which may contradict the answer), plus the most recent [RECENT] reads. Ordered by read time. Code checking looks at these entries in full;;
 *   the checker model sees only excerpts ([excerpt]: fact-matching lines plus a few lines of context, total characters capped), with provenance (step, source kind, app or URL, web page title).
 *   Picking only decides what is shown; checking rules ([Grounding]) do not change: something never read is not in the ledger, and no picking can prove it.
 * - Text the assistant typed into a field does not vouch for the answer: the field's text, and suggestion lines starting with that text while the field still has focus, are removed when picking;;
 *   a result title that happens to equal the search words stays. Unknown field text (old records) is removed when a whole line equals the typed text.
 */
class EvidenceLedger(private val capChars: Int = STORE_CHARS) {
    private val entries = ArrayDeque<Observation>()
    private val typed = mutableSetOf<String>()
    private var total = 0
    private var seq = 0
    private var afterTakeover = false

    val all: List<Observation> get() = entries.toList()
    val isEmpty: Boolean get() = entries.isEmpty()

    /**
     * Record one observation; nothing left after masking and capping is not recorded; returns the recorded entry (numbered, stepped and timed; [step] and [atMs] are now).
     * [Observation.inputs] are the field texts of that read; [Observation.authored] is what the assistant itself wrote (the command it ran): lines appearing verbatim inside it are echoes and are not recorded.
     */
    fun add(o: Observation, step: Int = o.step, atMs: Long = o.atMs): Observation? {
        val ins = o.inputs?.names?.map(::norm)?.filter { it.isNotEmpty() }
        var lines = Redactor.text(o.text).lines()
        // Text the user filled in during takeover (in a field, not typed by the assistant) is not kept
        if (afterTakeover && ins != null) lines = lines.filterNot { l -> norm(l).let { n -> n in ins && typed.none { it in n } } }
        o.authored?.let(::norm)?.takeIf { it.isNotEmpty() }?.let { a -> lines = lines.filterNot { l -> norm(l).let { it.isNotEmpty() && it in a } } }
        val t = clip(o.kind, lines.joinToString("\n"))
        if (t.isBlank()) return null
        val place = o.place?.let { it.copy(name = Redactor.text(it.name)) }
        // Echoes already removed; the recorded entry no longer carries what the assistant itself wrote
        return insert(o.copy(text = t, place = place, step = step, atMs = atMs, id = ++seq, authored = null,
            inputs = ins?.let { InputHints(it, o.inputs.focused?.let(::norm)?.takeIf { f -> f.isNotEmpty() }) },
            title = o.title?.let(Redactor::text)?.takeIf { it.isNotBlank() }))
    }

    /**
     * Restore verbatim an observation recorded at runtime (observed in run records, already masked, capped and echo-stripped, with its then-current number):):
     * no further filtering; only the entry-age dedup and the total cap apply, same as at entry. For offline ledger rebuilds, identical to the runtime ledger.
     */
    fun restore(o: Observation): Observation {
        seq = maxOf(seq, o.id)
        return insert(o)
    }

    private fun insert(stored: Observation): Observation {
        entries.indexOfFirst { it.text == stored.text && it.place == stored.place }.takeIf { it >= 0 }?.let { total -= entries.removeAt(it).text.length }
        entries.addLast(stored)
        total += stored.text.length
        while (total > capChars && entries.size > 1) total -= entries.removeFirst().text.length
        return stored
    }

    /** This original text (processed and capped as at entry) is already in the ledger. */
    fun has(kind: ObsKind, text: String): Boolean = clip(kind, Redactor.text(text)).let { t -> entries.any { it.text == t } }

    /** Text typed with type_text by the assistant; only non-password fields are recorded. */
    fun noteTyped(text: String) {
        norm(text).takeIf { it.isNotEmpty() }?.let { typed += it }
    }

    /** Handed over to the user at some point: afterwards, field text in screen reads that the assistant did not type no longer enters the ledger. */
    fun noteTakeover() {
        afterTakeover = true
    }

    /** A copy of the same ledger (used when the runtime hands the ledger to the checker; later reads do not affect this copy). */
    fun copy(): EvidenceLedger = EvidenceLedger(capChars).also { c ->
        c.entries.addAll(entries); c.typed.addAll(typed); c.total = total; c.seq = seq; c.afterTakeover = afterTakeover
    }

    /** Entries handed to checking: see the class doc. Field echoes removed from each; entries left empty by that are not picked. */
    fun forAnswer(goal: String, answer: String): List<Observation> {
        val cands = entries.mapNotNull(::withoutEcho)
        val holds = cands.indices.filter { i -> Grounding.check(goal, answer, listOf(cands[i].text)).let { it.claims.size > it.unmatched.size } }
        val said = (goal + "\n" + answer).lowercase()
        val places = holds.mapNotNull { cands[it].where } + cands.mapNotNull { it.where }.filter { w -> placeNames(w).any { it in said } }
        val latest = places.distinct().map { w -> cands.indexOfLast { it.where == w } }
        val recent = (cands.size - RECENT until cands.size).filter { it >= 0 }
        return (holds + latest + recent).distinct().sorted().map { cands[it] }
    }

    /** Number of the most recently entered entry (0 when none yet); with [readSince], judges whether anything was re-read after a moment in time. */
    val lastId: Int get() = seq

    /** Something (screen read, web page, command output or file; tool-reported facts do not count as reading) was read after entry [id]. */
    fun readSince(id: Int): Boolean = entries.any { it.id > id && it.kind != ObsKind.Fact }

    /** Entries in which answer facts match (field echoes removed, in read order); empty when the answer has no checkable fact. Answer provenance is found through these. */
    fun supporting(goal: String, answer: String): List<Observation> =
        entries.mapNotNull(::withoutEcho).filter { e -> Grounding.check(goal, answer, listOf(e.text)).let { it.claims.size > it.unmatched.size } }

    private fun withoutEcho(e: Observation): Observation? {
        if (typed.isEmpty() || e.kind != ObsKind.Read) return e
        val lines = e.text.lines()
        val ins = e.inputs?.names
        val kept = if (ins == null) lines.filterNot { norm(it) in typed } else {
            // Fields holding typed text: one line removed from each (result titles with the same text stay).)
            val left = ins.filter { n -> typed.any { it in n } }.groupingBy { it }.eachCount().toMutableMap()
            // A focused field holds typed text: longer lines starting with that text are suggestions.
            val suggesting = e.inputs?.focused?.let { f -> typed.filter { it in f } }.orEmpty()
            lines.filterNot { l ->
                val n = norm(l)
                val k = left[n] ?: 0
                if (k > 0) { left[n] = k - 1; true } else n !in ins && suggesting.any { n.startsWith(it) && n.length > it.length }
            }
        }
        return if (kept.size == lines.size) e else kept.joinToString("\n").takeIf { it.isNotBlank() }?.let { e.copy(text = it) }
    }

    companion object {
        /** Safety cap on total ledger characters. */
        const val STORE_CHARS = 400_000
        /** Target cap on total excerpt characters for the checker model (entries holding answer facts are never dropped; when they do not fit, each shortens further). */
        const val EXCERPT_CHARS = 6_000
        /** Context lines kept on each side of a fact-matching line in excerpts (stepped down to 0 when they do not fit). */
        const val EXCERPT_CONTEXT = 2
        /** Entries with no matching fact (the most recent mention, recent reads) show only this many head characters. */
        const val HEAD_CHARS = 600
        /** Minimum characters kept per excerpt when things do not fit. */
        const val MIN_EXCERPT = 300
        /** Most recent entries handed to checking. */
        const val RECENT = 1
        /** Per-entry character cap for screen reads, web pages and other AIs' answers. */
        const val READ_CHARS = 6_000
        /** Per-entry character cap for command output, file contents and tool facts (head-and-tail truncation). */
        const val OUTPUT_CHARS = 4_000

        private val WS = Regex("\\s+")
        private fun norm(s: String) = s.replace(WS, "")
        private val PLACE_SPLIT = Regex("[^\\p{L}\\p{N}]+")
        private val PLACE_NOISE = setOf("com", "cn", "net", "org", "www", "http", "https", "android", "app", "html", "m")

        /** App Words from app or URL names that can be mentioned in task or answer (package segments, domain parts; too-short and too-common ones excluded). */
        private fun placeNames(where: String): List<String> =
            where.lowercase().split(PLACE_SPLIT).filter { it.length >= 3 && it !in PLACE_NOISE }

        /**
         * Excerpt for the checker model: the [hits] lines of [text] plus [context] lines on each side; skipped stretches are marked with an "[N lines omitted]" line; when nothing matches
         * ((or with [withHead]), the first [HEAD_CHARS] characters are also given.
         * [cap] [cap] is this entry's character limit (truncation per line, truncated lines marked the same way).
         */
        fun excerpt(text: String, hits: Set<Int>, context: Int, cap: Int = Int.MAX_VALUE, withHead: Boolean = false): String {
            val ls = text.lines()
            var size = 0
            val head = ls.indices.takeWhile { i -> (size < HEAD_CHARS).also { size += ls[i].length + 1 } }.toSet()
            val near = hits.flatMap { h -> (h - context)..(h + context) }.filter { it in ls.indices }.toSet()
            val keep = if (hits.isEmpty() || withHead) head + near else near
            val out = StringBuilder()
            var skipped = 0
            fun flush() { if (skipped > 0) { out.append("[... $skipped lines omitted]\n"); skipped = 0 } }
            var room = cap
            for (i in ls.indices) {
                if (i !in keep || room <= 0) { skipped++; continue }
                flush()
                val l = ls[i]
                if (l.length <= room) { out.append(l).append('\n'); room -= l.length + 1 }
                else { out.append(l.take(room)).append("[... ${l.length - room} more characters in this line omitted]\n"); room = 0 }
            }
            flush()
            return out.toString().trimEnd()
        }

        private fun clip(kind: ObsKind, t: String): String = when (kind) {
            ObsKind.Read, ObsKind.Reply, ObsKind.UserSaid, ObsKind.Attachment -> t.take(READ_CHARS)
            ObsKind.Output, ObsKind.Fact ->
                if (t.length <= OUTPUT_CHARS) t else t.takeWhole(OUTPUT_CHARS * 3 / 4) + "\n…(middle omitted)…\n" + t.takeLastWhole(OUTPUT_CHARS / 4)
        }
    }
}
