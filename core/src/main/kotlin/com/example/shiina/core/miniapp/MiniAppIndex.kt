package com.example.shiina.core.miniapp

import com.example.shiina.core.model.TokenEstimate
import com.example.shiina.core.prompt.Feedback
import com.example.shiina.core.screen.observation.Untrusted
import java.util.concurrent.ConcurrentHashMap

/**
 * The miniapp index in the opening context (design doc section 10.2): one line per miniapp, `id . name . forShiina (truncated to 60 chars) . table rowcount, table rowcount`,
 * so the model knows which miniapps exist without calling a tool; actions and parameters are not listed -- use miniapp_open when needed.
 *
 * Sorting: miniapps mentioned by name in this message first -> those used in the last 7 days (most recent first) -> the rest (most recently updated first), by id within the same tier.
 * Someone else's (imported) miniapps form a separate section headed as reference only, the whole section wrapped in the untrusted marking. The whole thing is at most [BUDGET_TOKENS]:
 * lines are added in that order and stop when they no longer fit, with a trailing note of how many were not listed. The budget is computed as sent (with the caller's wrapper),
 * so with this section present a request grows by at most the budget.
 */
object MiniAppIndex {
    const val BUDGET_TOKENS = 600

    /** Budget for the front-desk copy: it is redrawn before every reply, so recognizing names and uses is enough. */
    const val DESK_BUDGET_TOKENS = 300
    const val FOR_SHIINA_CHARS = 60
    private const val RECENT_MS = 7L * 24 * 3600 * 1000
    private val SPACES = Regex("\\s+")

    /**
     * Null when there are no miniapps. [bound] is the miniapp bound to this conversation: the App side appends its card after the index, not handled here
     * (the parameter stays, matching the interface in design doc section 10.2). [wrap] is the wrapper this text gets when sent to the model (the opening context's tag layer),
     * and the budget counts the wrapper too; the opening uses `ContextBuilder.miniAppIndex`, already wrapped.
     */
    fun render(
        apps: List<IndexApp>,
        task: String,
        nowMs: Long,
        budgetTokens: Int = BUDGET_TOKENS,
        @Suppress("UNUSED_PARAMETER") bound: String? = null,
        wrap: (String) -> String = { it },
    ): String? {
        return fit(apps, task, nowMs, budgetTokens, wrap) { kept, dropped -> text(kept, dropped, ::line, "miniapp.index_more") }
    }

    /**
     * The copy for the front desk (which only talks and does not call miniapp tools): one line per miniapp, `name . forShiina`, without id or row counts; sorting, someone else's in a separate section,
     * and "how many more were not listed" all match [render], except miniapp_open is not mentioned. Null when there are no miniapps.
     */
    fun desk(apps: List<IndexApp>, said: String, nowMs: Long, budgetTokens: Int = DESK_BUDGET_TOKENS): String? =
        fit(apps, said, nowMs, budgetTokens, { it }) { kept, dropped -> text(kept, dropped, ::deskLine, "miniapp.desk_index_more") }

    private fun fit(apps: List<IndexApp>, task: String, nowMs: Long, budgetTokens: Int, wrap: (String) -> String,
        text: (List<IndexApp>, Int) -> String): String? {
        if (apps.isEmpty()) return null
        val ordered = apps.sortedWith(order(task, nowMs))
        val kept = mutableListOf<IndexApp>()
        // Over budget: add no more rows (do not skip ahead looking for shorter ones): what is in is always the top-ranked few
        for (app in ordered) {
            val trial = kept + app
            if (TokenEstimate.of(wrap(text(trial, ordered.size - trial.size))) > budgetTokens) break
            kept += app
        }
        return text(kept, ordered.size - kept.size)
    }

    private fun order(said: String, nowMs: Long): Comparator<IndexApp> {
        val task = PageValues.plain(said)
        fun rank(a: IndexApp) = when {
            a.name.isNotBlank() && task.contains(a.name.trim(), ignoreCase = true) -> 0
            a.usedMs > 0 && nowMs - a.usedMs <= RECENT_MS -> 1
            else -> 2
        }
        // Order within a tier: used ones by use time, the rest by update time, newest first; among those mentioned in the message, time is not compared
        fun recency(a: IndexApp) = when (rank(a)) {
            1 -> -a.usedMs
            2 -> -a.updatedMs
            else -> 0L
        }
        return compareBy<IndexApp>({ rank(it) }, { recency(it) }, { it.id })
    }

    /** One's own first; someone else's in a separate section; [dropped] is the total not included across both sections. */
    private fun text(kept: List<IndexApp>, dropped: Int, line: (IndexApp) -> String, moreKey: String): String {
        val foreign = kept.filter { it.foreign }.map(line)
        return buildList {
            addAll(kept.filterNot { it.foreign }.map(line))
            if (foreign.isNotEmpty()) {
                add(Feedback["miniapp.index_foreign"])
                add(Untrusted.wrap(foreign.joinToString("\n")))
            }
            if (dropped > 0) add(Feedback.format(moreKey, "count" to dropped))
        }.joinToString("\n")
    }

    /** One line for a miniapp: newlines in the name and forShiina merge into spaces; empty segments are not written. */
    private fun line(app: IndexApp): String {
        val tables = app.tables.entries.joinToString(", ") { (t, n) -> "$t $n" }
        return listOf(app.id, flat(app.name), clip(flat(app.forShiina)), tables).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    /** One line of the front-desk copy: name and truncated forShiina. */
    private fun deskLine(app: IndexApp): String =
        listOf(flat(app.name), clip(flat(app.forShiina))).filter { it.isNotEmpty() }.joinToString(" · ")

    private fun flat(s: String) = s.replace(SPACES, " ").trim()

    /** Truncates to [FOR_SHIINA_CHARS] characters (code points), appending an ellipsis when truncated; surrogate pairs are not split. */
    private fun clip(s: String): String {
        if (s.codePointCount(0, s.length) <= FOR_SHIINA_CHARS) return s
        return s.substring(0, s.offsetByCodePoints(0, FOR_SHIINA_CHARS)) + "…"
    }
}

/**
 * The miniapp list the front desk fetches before every model call ([MiniAppIndex.desk]) comes from here: every registration change is read, so create/rename/delete/version changes are visible next time;
 * each miniapp's forShiina is remembered by "id + current version" -- a stored version directory never changes, so the same version need not re-read the manifest every time.
 * Unreadable ones are not remembered and are retried next time; ones no longer in the registry are forgotten as well.
 */
class DeskApps(private val store: MiniAppStore) {
    private val forShiina = ConcurrentHashMap<Pair<String, Int>, String>()

    fun list(): List<IndexApp> {
        val entries = store.list()
        forShiina.keys.retainAll(entries.mapTo(HashSet()) { it.id to it.version })
        return entries.map { e ->
            val key = e.id to e.version
            val note = forShiina[key]
                ?: runCatching { store.manifest(e.id, e.version).forShiina }.getOrNull()?.also { forShiina[key] = it }
            IndexApp(e.id, e.name, note.orEmpty(), emptyMap(), e.usedMs, e.updatedMs, foreign = e.origin != AppOrigin.Own)
        }
    }
}
