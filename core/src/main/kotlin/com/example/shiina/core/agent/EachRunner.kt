package com.example.shiina.core.agent

import kotlinx.serialization.json.JsonObject

/**
 * Q3+Q4 prototype: the loop executor for `do_each` (unwired). Wraps [ScrollCursor]'s "locate/scroll/dedupe",
 * and adds the failure semantics for "do one item" (stop/skip) plus a compact summary. `read`/`scroll`/`doItem` are all callbacks - in the real implementation they
 * would be suspend functions via ActionExecutor; pure callbacks pin the semantics down here.
 *
 * Q3 finding: in-place looping (not opening the item, changing state/removing in place) and "open -> do -> back" make **no difference** to the executor -
 * the executor only cares whether "this item succeeded"; in-place removal shifts the list up but contentKey stays the same, so the cursor dedupes as usual.
 *
 * Q4 finding: failure semantics = stop when it cannot be done (Stop, the safe default, leaving it retryable) or skip and continue (Skip, common for delivery tasks,
 * where failures also count as done so the next round does not hit the same item again).
 */
internal class EachRunner(
    private val role: String?,
    private val text: String?,
    private val onError: OnError,
) {
    enum class OnError { Stop, Skip }

    data class Outcome(val contentKey: String, val ok: Boolean)

    /** Compact summary of one loop run - exactly what is handed back to the model when N turns compress into 1. */
    data class Summary(
        val done: Int,          // Items succeeded
        val failed: Int,        // Items failed
        val stoppedAt: String?, // Item stopped at in Stop mode (contentKey); null when finished
        val perItem: List<Outcome>,
    )

    /** [doItem] returns true = succeeded, false = failed. In Stop mode a failure stops immediately (that item is not counted done); in Skip mode a failure also counts done and continues. */
    suspend fun run(
        read: suspend () -> List<JsonObject>,
        scroll: suspend () -> Unit,
        doItem: suspend (EachCursor.Item) -> Boolean,
        maxItems: Int = MAX_ITEMS,
    ): Summary {
        val cursor = ScrollCursor(role, text)
        val outcomes = mutableListOf<Outcome>()
        var justScrolled = false
        while (outcomes.size < maxItems) {
            val elements = read()
            when (val s = cursor.advance(elements, justScrolled)) {
                is ScrollCursor.Step.DoNext -> {
                    val ok = doItem(s.item)
                    outcomes += Outcome(s.item.contentKey, ok)
                    if (ok || onError == OnError.Skip) {
                        cursor.finish(s.item)
                        justScrolled = false
                    } else {
                        return Summary(outcomes.count { it.ok }, outcomes.count { !it.ok }, s.item.contentKey, outcomes)
                    }
                }
                ScrollCursor.Step.Scroll -> { scroll(); justScrolled = true }
                ScrollCursor.Step.End -> return Summary(outcomes.count { it.ok }, outcomes.count { !it.ok }, null, outcomes)
            }
        }
        // Cap only by items attempted; scrolling uses no budget, and a stuck scroll ends via the cursor's End.
        return Summary(outcomes.count { it.ok }, outcomes.count { !it.ok }, "__guard__", outcomes)
    }

    companion object {
        private const val MAX_ITEMS = 100_000
    }
}
