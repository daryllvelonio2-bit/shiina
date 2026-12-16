package com.example.shiina.core.learn.memory

import com.example.shiina.core.miniapp.PageValues

/** Retrieval over cross-session task summaries: filter by keyword, app package name and time range, and return the most relevant few (newest first). */
class TaskMemoryIndex(private val items: List<TaskMemory>) {

    /** One entry in an index layer: title, time, the apps/sites used, a one-sentence conclusion and the step count, without step raw text. */
    data class Hit(
        val id: String,
        val goal: String,
        val conclusion: String,
        val apps: List<String>,
        val sites: List<String>,
        val createdAt: Long,
        val steps: Int,
    )

    /** [query] searches the goal, conclusion and step labels (empty = no filter); [app] filters by package name; [since] keeps only at-or-after. */
    fun search(query: String, app: String?, since: Long?, limit: Int): List<TaskMemory> {
        val q = PageValues.plain(query).trim()
        val appKey = app?.trim()?.takeIf { it.isNotEmpty() }
        return items.asSequence()
            .filter { since == null || it.createdAt >= since }
            .filter { appKey == null || it.apps.contains(appKey) }
            .filter {
                q.isEmpty() || PageValues.plain(it.goal).contains(q, ignoreCase = true) ||
                    it.conclusion.contains(q, ignoreCase = true) ||
                    it.steps.any { s -> s.label.contains(q, ignoreCase = true) }
            }
            .sortedByDescending { it.createdAt }
            .take(limit)
            .toList()
    }

    companion object {
        fun hit(m: TaskMemory): Hit =
            Hit(m.id, m.goal, m.conclusion, m.apps, m.sites, m.createdAt, m.steps.size)
    }
}
