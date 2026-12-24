package com.example.shiina.chat

import android.content.Context
import com.example.shiina.core.agent.Turn

/**
 * IMP-165 alternative-branches: the pure helpers behind the `< n/m >` switcher.
 *
 * A turn's alternatives never share a slot in the stored list —
 * regenerate/edit append a *sibling* turn and the visible one is
 * chosen here: each stored turn carries its siblings in [TurnAltStore]
 * keyed by its storage index. These functions stay pure (no Android, no
 * Compose) so the JVM tests can drive the exact switch policy the UI shows.
 *
 * IMP-009 (decompose slice): extracted verbatim from `ChatModels.kt` into
 * its own file (same package, no behaviour change) so the 5,000-line
 * state file stops carrying general-purpose helpers in its header block.
 * [TurnAltStore] below is the persisted half of the same feature.
 */
object AltBranches {
    /** Alternatives of turn [turnIndex]: index 0 is always the turn itself. */
    fun alternativesOf(all: List<Turn>, branchIndexByTurn: Map<Int, List<Int>>, turnIndex: Int): List<Int> {
        val siblings = branchIndexByTurn[turnIndex].orEmpty()
        if (siblings.isEmpty()) return listOf(turnIndex)
        return (listOf(turnIndex) + siblings).distinct()
    }

    /** Clamp a chosen alternative position into range (0-based). */
    fun clampPosition(position: Int, total: Int): Int =
        if (total <= 0) 0 else position.coerceIn(0, total - 1)

    /** Next alternative index, wrapping at the end (the `<` / `>` tap policy). */
    fun nextPosition(position: Int, total: Int, forward: Boolean): Int {
        if (total <= 1) return 0
        val p = (position + if (forward) 1 else -1) % total
        return if (p < 0) p + total else p
    }

    /** Label for the switcher chip, e.g. "< 1/2 >". */
    fun label(position: Int, total: Int): String = "< ${position + 1}/$total >"

    /** The outgoing turn keeps its words; the new version is appended. */
    fun withAlternative(turn: Turn, newOutcome: String, newUserText: String = turn.userText): Turn =
        turn.copy(userText = newUserText, outcome = newOutcome)

    /** Edit history kept with a turn after an in-place edit (oldest..newest, capped). */
    fun editHistoryOf(turn: Turn, keep: Int = 5): List<String> =
        (turn.editHistory + turn.userText).takeLast(keep.coerceAtLeast(1))

    /** True when turn [a] and [b] are the same ask (branch siblings share their user words). */
    fun sameAsk(a: Turn, b: Turn): Boolean = a.userText == b.userText

    /**
     * For [turnIndex], returns (group origin index, position in the group)
     * when the turn belongs to an alternative group (an origin or one of its
     * siblings), else null. The origin is the turn whose sibling list names
     * [turnIndex]; the position is its index in the full alternative list.
     * Used so a shown sibling bubble can draw the `< n/m >` switcher too,
     * not only the origin bubble.
     */
    fun groupOf(branchIndexByTurn: Map<Int, List<Int>>, turnIndex: Int): Pair<Int, Int>? {
        val own = branchIndexByTurn[turnIndex].orEmpty()
        if (own.isNotEmpty()) return turnIndex to 0
        for ((origin, siblings) in branchIndexByTurn) {
            val pos = siblings.indexOf(turnIndex)
            if (pos >= 0) return origin to pos + 1
        }
        return null
    }

    /**
     * The shown turns of [all] after applying the branch index: for each
     * group only the selected alternative stays (the origin when the
     * position is unset). Turns in no group always stay. Order preserved.
     * This is the one filter both the page paint and the model seeding use,
     * so the brain never sees a hidden alternative.
     */
    fun shownTurns(all: List<Turn>, branchIndexByTurn: Map<Int, List<Int>>, selections: Map<Int, Int>): List<Turn> {
        if (branchIndexByTurn.isEmpty()) return all
        val hidden = mutableSetOf<Int>()
        for ((origin, siblings) in branchIndexByTurn) {
            val group = (listOf(origin) + siblings).distinct().filter { it in all.indices }
            if (group.size <= 1) continue
            val shown = group.getOrElse(clampPosition(selections[origin] ?: 0, group.size)) { origin }
            for (i in group) if (i != shown) hidden += i
        }
        if (hidden.isEmpty()) return all
        return all.filterIndexed { i, _ -> i !in hidden }
    }
}

/**
 * IMP-165 — persisted alternative-branch index for one conversation: maps a
 * stored turn index to the sibling turn indices holding its other versions
 * (regenerations / edited re-sends), plus the currently shown position per
 * turn. Lives in SharedPreferences `shiina_alt_branches` as JSON
 * `{"<convId>":{"sel":{turnIdx:pos},"alts":{turnIdx:[sibIdx,...]}}}`.
 * Display state only: the stored turns themselves are never rewritten here —
 * regenerate/edit append real turns, this only says which one the page shows.
 */
object TurnAltStore {
    private const val PREFS = "shiina_alt_branches"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Sibling turn indices per turn index (turn index itself excluded). */
    fun alternatives(context: Context, conversationId: String): Map<Int, List<Int>> {
        val raw = prefs(context).getString(conversationId, null) ?: return emptyMap()
        return runCatching {
            val doc = org.json.JSONObject(raw)
            val alts = doc.optJSONObject("alts") ?: return emptyMap()
            alts.keys().asSequence().mapNotNull { ks ->
                val k = ks.toIntOrNull() ?: return@mapNotNull null
                val arr = alts.optJSONArray(ks) ?: org.json.JSONArray()
                k to (0 until arr.length()).map { arr.optInt(it, -1) }.filter { it >= 0 }
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    /** Currently shown alternative position (0-based) per turn index. */
    fun selections(context: Context, conversationId: String): Map<Int, Int> {
        val raw = prefs(context).getString(conversationId, null) ?: return emptyMap()
        return runCatching {
            val doc = org.json.JSONObject(raw)
            val sel = doc.optJSONObject("sel") ?: return emptyMap()
            sel.keys().asSequence().mapNotNull { ks -> ks.toIntOrNull()?.let { it to sel.optInt(ks, 0) } }.toMap()
        }.getOrDefault(emptyMap())
    }

    /** Record that turn [turnIndex] gained sibling [siblingIndex] and show it. */
    fun recordAlternative(context: Context, conversationId: String, turnIndex: Int, siblingIndex: Int) {
        if (conversationId.isBlank() || turnIndex < 0 || siblingIndex < 0 || siblingIndex == turnIndex) return
        val doc = runCatching {
            org.json.JSONObject(prefs(context).getString(conversationId, null) ?: "{}")
        }.getOrDefault(org.json.JSONObject())
        val alts = doc.optJSONObject("alts") ?: org.json.JSONObject().also { doc.put("alts", it) }
        val arr = alts.optJSONArray(turnIndex.toString()) ?: org.json.JSONArray().also { alts.put(turnIndex.toString(), it) }
        if ((0 until arr.length()).none { arr.optInt(it) == siblingIndex }) arr.put(siblingIndex)
        val sel = doc.optJSONObject("sel") ?: org.json.JSONObject().also { doc.put("sel", it) }
        // Show the newest alternative right away (position = its index in the full list).
        sel.put(turnIndex.toString(), arr.length())
        prefs(context).edit().putString(conversationId, doc.toString()).apply()
    }

    /** Persist the shown position for one turn (the `<` / `>` tap). */
    fun setSelection(context: Context, conversationId: String, turnIndex: Int, position: Int) {
        if (conversationId.isBlank() || turnIndex < 0) return
        val doc = runCatching {
            org.json.JSONObject(prefs(context).getString(conversationId, null) ?: "{}")
        }.getOrDefault(org.json.JSONObject())
        val sel = doc.optJSONObject("sel") ?: org.json.JSONObject().also { doc.put("sel", it) }
        sel.put(turnIndex.toString(), position.coerceAtLeast(0))
        prefs(context).edit().putString(conversationId, doc.toString()).apply()
    }

    /** Drop a conversation's entry (its turn indices no longer mean anything). */
    fun forget(context: Context, conversationId: String) {
        if (conversationId.isBlank()) return
        prefs(context).edit().remove(conversationId).apply()
    }
}
