package com.example.shiina.core.run.record

/**
 * How many tokens all turns of a conversation used in total, computed from each turn's run summary ([RunMetrics]), on the same basis as the line at the top of "view process"
 * ([RunMetrics.tokens]: input plus output reported by the main loop on each reply).
 *
 * [missing] counts turns that could not be fully counted: the summary is not written yet or was cleared as too old (only the latest [RunMetricsStore.DEFAULT_KEEP] are kept),
 * or some replies' providers did not report usage; in that case the UI shows "at least" and does not estimate.
 */
data class ConversationTokens(val tokens: Long, val turns: Int, val missing: Int) {
    val partial: Boolean get() = missing > 0

    companion object {
        /** Tokens for one turn; null when there is no summary or nothing was reported (all zero), and the UI does not show "0 Token". */
        fun turn(m: RunMetrics?, includeSideCalls: Boolean = false): Long? {
            m ?: return null
            val input = m.allInputTokens
            val output = m.allOutputTokens
            val tokens = if (includeSideCalls && input != null && output != null) input + output else m.tokens
            return tokens.takeIf { it > 0 }
        }

        /** [runIds] are the finished turns of this conversation (each counted once); null when there is no number at all, and the UI shows nothing. */
        fun of(runIds: List<String>, metrics: Map<String, RunMetrics>): ConversationTokens? {
            val ids = runIds.distinct()
            var sum = 0L
            var missing = 0
            for (id in ids) {
                val m = metrics[id]
                if (m == null) { missing++; continue }
                sum += m.tokens
                if (m.callsWithoutUsage > 0) missing++
            }
            if (sum <= 0) return null
            return ConversationTokens(sum, ids.size, missing)
        }
    }
}
