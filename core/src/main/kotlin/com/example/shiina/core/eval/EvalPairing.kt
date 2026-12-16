package com.example.shiina.core.eval

/** Grouping for parallel evaluation: tasks in the same group run at the same time. */
object EvalPairing {
    /**
     * Greedy by task order: each group starts from the first unassigned task and adds later tasks whose apps are disjoint from the group's until [n] tasks are reached.
     * The same app cannot be on two screens at once, so tasks sharing an app go in different groups; tasks without `apps` do not say what they will use, so each forms its own group.
     */
    fun groups(tasks: List<EvalTask>, n: Int): List<List<EvalTask>> {
        val left = tasks.toMutableList()
        val out = mutableListOf<List<EvalTask>>()
        while (left.isNotEmpty()) {
            val first = left.removeAt(0)
            val group = mutableListOf(first)
            if (first.apps.isNotEmpty()) {
                val used = first.apps.toMutableSet()
                val it = left.iterator()
                while (group.size < n && it.hasNext()) {
                    val t = it.next()
                    if (t.apps.isEmpty() || t.apps.any { a -> a in used }) continue
                    group += t
                    used += t.apps
                    it.remove()
                }
            }
            out += group
        }
        return out
    }
}
