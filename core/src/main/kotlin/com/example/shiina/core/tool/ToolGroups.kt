package com.example.shiina.core.tool

import com.example.shiina.core.model.ToolSpec

/**
 * Tools go to the model in two layers: the always-present ones (the core general tools, and capabilities that do not collapse), and a few
 * groups split by capability (while collapsed, only an entry tool with a short description; the first use expands the whole group and swaps
 * back the full text, and it stays expanded for the rest of the task). The general tools offered only while the screen-bearing groups are
 * expanded (takeover, report a blocker, look back at the screen, multi-step in one call) count as the [SCREENS] group: expanding any one
 * screen group expands it too.
 *
 * The order is fixed: always-present → [SCREENS] → each capability's group (in registration order). Expanding a group changes only the part
 * from that group on; the earlier bytes are unchanged, so a request prefix is invalidated by an expansion at most once.
 */
internal object ToolGroups {
    /** The one group shared by the screen-bearing groups. */
    const val SCREENS = "screens"

    /** One tool as frozen: the full definition, the entry definition while collapsed (null when it is not an entry), and its group (null when always present). */
    class Slot(val full: ToolSpec, val entry: ToolSpec?, val group: String?)

    /**
     * The tools sent to the model right now: [expanded] is the set of expanded groups (including [SCREENS]); [extra] is definitions the loop
     * itself adds, belonging to some group (multi-step belongs to [SCREENS]); they are appended at the end of that group and given only
     * while that group is expanded.
     */
    fun layout(slots: List<Slot>, expanded: Set<String>, extra: Map<String, List<ToolSpec>> = emptyMap()): List<ToolSpec> =
        order(slots).flatMap { g ->
            val members = slots.filter { it.group == g }
            if (g == null || g in expanded) members.map { it.full } + extra[g].orEmpty()
            else members.mapNotNull { it.entry }
        }

    /** The order of the groups: the always-present ones, [SCREENS], then each capability in first-appearance order. */
    fun order(slots: List<Slot>): List<String?> = listOf(null, SCREENS) + slots.mapNotNull { it.group }.filter { it != SCREENS }.distinct()
}
