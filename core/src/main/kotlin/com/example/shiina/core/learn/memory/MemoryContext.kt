package com.example.shiina.core.learn.memory

import com.example.shiina.core.model.TokenEstimate

/** [message] being null means there is no memory to include this time; [usedIds] are the entries actually listed in the block, in list order. */
data class MemoryBlock(val message: String?, val usedIds: List<String>)

/**
 * The memory block for each task: placed as a user message after the conversation context and before the original task text.
 *
 * Two ways to supply it:
 * - [Mode.Relevant]: pinned items plus above-threshold retrieval results (approved procedures listed separately with a cap), total length bounded by [MAX_TOKENS]. The old approach for large memories.
 * - [Mode.Full]: everything, nothing left out (procedures still bounded by [MAX_PROCEDURES]), total length bounded by [FULL_MAX_TOKENS].
 *
 * The product default is [Mode.Auto]: if the memory totals no more than [FULL_MAX_TOKENS], inject it all (procedures included); only fall back to retrieval when it exceeds that.
 * Memory is normally small (dozens of entries, a few thousand characters), while current model contexts run to hundreds of thousands of tokens; full injection misses nothing,
 * and the prefix stays fixed, so once it hits the context cache it is cheaper than "a different retrieval result every time".
 * But once memory grows to tens of thousands of characters, stuffing it all in would eat the whole context, so retrieval remains as the fallback.
 */
object MemoryContext {
    const val MAX_TOKENS = 800
    /** The overall cap for full injection; exceeding it means falling back to retrieval (see [Mode.Auto]). */
    const val FULL_MAX_TOKENS = 4_000
    /** With a larger context window full injection can hold more; at least [FULL_MAX_TOKENS], at most [FULL_CAP_TOKENS]. */
    const val FULL_CAP_TOKENS = 32_000

    /** The full-injection cap follows the main model window: 1/16 of the window, clamped between [FULL_MAX_TOKENS] and [FULL_CAP_TOKENS]; an unknown window (<=0) uses the minimum. */
    fun fullBudget(contextTokens: Int?): Int =
        ((contextTokens ?: 0) / 16).coerceIn(FULL_MAX_TOKENS, FULL_CAP_TOKENS)
    const val MAX_PINNED = 5
    const val MAX_RELEVANT = 8
    const val MAX_PROCEDURES = 3
    const val MIN_SCORE = 0.5

    /** [Relevant]: only pinned and retrieved items; [Full]: everything (dropping the oldest when over budget); [Auto]: full when possible, otherwise [Relevant]. */
    enum class Mode { Relevant, Full, Auto }

    private const val FACTS_HEADER = "Memories about the user (things the user told you; may be out of date; when they conflict with what the user says now, follow what they say now):"
    const val INFERRED = "inferred"
    private const val INFERRED_MARK = " (your own earlier inference, saved at the user's request; the user did not say this)"
    private const val PROCEDURES_HEADER = "Ways of doing things the user approved (when they conflict with what the user says now, follow what they say now):"

    /**
     * [rewrite]: old tool names mentioned in procedures are replaced with current ones (see LegacyNames.rewrite); unchanged by default.
     * [mode] keeps the old retrieval behaviour by default; the product path (AgentLoop) passes [Mode.Auto] explicitly.
     */
    fun build(
        items: List<MemoryItem>,
        goal: String,
        lastUserTurn: String?,
        rewrite: (String) -> String = { it },
        mode: Mode = Mode.Relevant,
        /** Main model context window (tokens); determines the full-injection cap, see [fullBudget]. */
        contextTokens: Int? = null,
    ): MemoryBlock {
        val fullMax = fullBudget(contextTokens)
        val active = items.filter { it.status == MemoryStatus.active }
        if (active.isEmpty()) return MemoryBlock(null, emptyList())
        if (mode == Mode.Full) full(active, rewrite, fullMax)?.let { return it }
        // Auto: if it all fits, include everything; if not (memory is already large), fall back to retrieval instead of forcing tens of thousands of characters into the context
        if (mode == Mode.Auto) fullIfFits(active, rewrite, fullMax)?.let { return it }

        val query = listOfNotNull(goal, lastUserTurn).joinToString("\n")
        val ranked = MemoryIndex(active).search(query, limit = active.size)
        val score = ranked.associate { it.first.id to it.second }

        // The procedure cap includes pinned items
        var procedures = 0
        fun procedureFits(m: MemoryItem) = m.kind != MemoryKind.procedure || procedures < MAX_PROCEDURES

        val pinned = mutableListOf<MemoryItem>()
        for (m in active.filter { it.pinned }
            .sortedWith(compareByDescending<MemoryItem> { score[it.id] ?: 0.0 }.thenByDescending { it.updatedAt })) {
            if (pinned.size == MAX_PINNED) break
            if (!procedureFits(m)) continue
            if (m.kind == MemoryKind.procedure) procedures++
            pinned += m
        }
        val relevant = mutableListOf<MemoryItem>()
        for ((item, s) in ranked) {
            if (s < MIN_SCORE || relevant.size == MAX_RELEVANT) break
            if (item.pinned || !procedureFits(item)) continue
            if (item.kind == MemoryKind.procedure) procedures++
            relevant += item
        }

        // Keep in priority order from high to low: pinned (by score) first, related (by score) after; drop from the end when too long
        val keep = (pinned + relevant).toMutableList()
        while (keep.isNotEmpty()) {
            val (message, ids) = render(keep, rewrite)
            if (TokenEstimate.of(message) <= MAX_TOKENS) return MemoryBlock(message, ids)
            keep.removeAt(keep.lastIndex)
        }
        return MemoryBlock(null, emptyList())
    }

    /**
     * Full: pinned items first, the rest by most recently updated; at most [MAX_PROCEDURES] procedures.
     * Over [FULL_MAX_TOKENS], first drop the oldest ordinary entries, then procedures; if still over after dropping everything, return null (hand over to retrieval).
     */
    private fun full(active: List<MemoryItem>, rewrite: (String) -> String, max: Int): MemoryBlock? {
        val (allFacts, allProcedures) = ordered(active)
        val facts = allFacts.toMutableList()
        val procedures = allProcedures.toMutableList()
        while (facts.isNotEmpty() || procedures.isNotEmpty()) {
            val (message, ids) = render(facts + procedures, rewrite)
            if (TokenEstimate.of(message) <= max) return MemoryBlock(message, ids)
            if (facts.isNotEmpty()) facts.removeAt(facts.lastIndex) else procedures.removeAt(procedures.lastIndex)
        }
        return null
    }

    /**
     * Full injection only when it fits; otherwise null, and the caller falls back to retrieval.
     * Procedures are also included in full: truncating to the first few by update time would drop the one relevant to this task (truncation by relevance happens only in retrieval).
     */
    private fun fullIfFits(active: List<MemoryItem>, rewrite: (String) -> String, max: Int): MemoryBlock? {
        val (facts, procedures) = ordered(active, maxProcedures = Int.MAX_VALUE)
        val (message, ids) = render(facts + procedures, rewrite)
        return if (TokenEstimate.of(message) <= max) MemoryBlock(message, ids) else null
    }

    private fun ordered(active: List<MemoryItem>, maxProcedures: Int = MAX_PROCEDURES): Pair<List<MemoryItem>, List<MemoryItem>> {
        val sorted = active.sortedWith(compareByDescending<MemoryItem> { it.pinned }.thenByDescending { it.updatedAt })
        return sorted.filter { it.kind != MemoryKind.procedure } to
            sorted.filter { it.kind == MemoryKind.procedure }.take(maxProcedures)
    }

    private fun render(items: List<MemoryItem>, rewrite: (String) -> String): Pair<String, List<String>> {
        val (procedures, facts) = items.partition { it.kind == MemoryKind.procedure }
        val sections = listOf(FACTS_HEADER to facts, PROCEDURES_HEADER to procedures).filter { it.second.isNotEmpty() }
        val message = sections.joinToString("\n\n") { (header, list) ->
            header + "\n" + list.withIndex().joinToString("\n") { (i, m) ->
                "${i + 1}. ${if (m.kind == MemoryKind.procedure) rewrite(m.content) else m.content}" +
                    // The entries Shiina summarised itself were not said by the user: this section is titled "told to you by the user", so mark each one
                    if (m.source.type == INFERRED) INFERRED_MARK else ""
            }
        }
        return message to (facts + procedures).map { it.id }
    }
}
