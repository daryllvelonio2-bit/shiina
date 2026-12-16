package com.example.shiina.core.agent

/**
 * One model's compaction bookkeeping: whether this task has switched to aggressive compaction (the model reported too-long), and how many steps the last send folded at what strength.
 * One copy per model; the lightweight model's compaction does not drag in the main model.
 */
internal data class CompactionState(val aggressive: Boolean = false, val lastFolded: Int = 0, val lastAggressive: Boolean = false)

/** Compaction timing: when to record a compaction event, and whether to compact harder and resend when context is too long. Pure function. */
internal object CompactionPolicy {
    /** This send folded [folded] steps. Returns the bookkeeping afterwards, and whether to record a compaction event (only when folded steps or strength changed). */
    fun sent(s: CompactionState, folded: Int): Pair<CompactionState, Boolean> {
        val report = folded > 0 && (folded != s.lastFolded || s.aggressive != s.lastAggressive)
        return s.copy(lastFolded = folded, lastAggressive = s.aggressive) to report
    }

    /**
     * The model reported context too long. Resend only once per too-long report: when [retried] is true (this call already resent for too-long), do not send again;
     * otherwise [shrinks] recompresses aggressively from the full history once, resending only if smaller than what was just sent (history growing again since the last aggressive compaction counts too). Aggressive compaction from then on.
     */
    fun overflow(s: CompactionState, retried: Boolean, shrinks: () -> Boolean): Pair<CompactionState, Boolean> =
        s.copy(aggressive = true) to (!retried && shrinks())
}
