package com.example.shiina.core.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Q1+Q2 prototype: the stable key for "locate an item + find the next, skipping done ones" in the `do_each` loop, and "scroll to find more".
 *
 * Findings (Q1 verified, Q2 ongoing):
 * - `ref` is rearranged on every screen read and cannot identify "the same item" across snapshots;
 * - `resourceId` exists in the real a11y tree, but list items are isomorphic (same widget type, identical resourceId), so items 1 and 2 cannot be distinguished;
 * - Identity stable across snapshots and scrolls is `contentKey = role|name` (content);
 * - Same-named items are distinguished by `ordinal` (the index among same-named items in this snapshot) **within one screen only**; ordinal depends on position, breaks after scrolling, and cannot be used across screens.
 *
 * This is an unwired prototype, only to validate the stable key and scrolling scheme; settle it when implementing `do_each` for real.
 */
internal class EachCursor {

    /** One matched item: the model-visible element + locating information. */
    data class Item(
        val contentKey: String, // role|name -- identity stable across snapshots and scrolls
        val ordinal: Int,       // Index of this same-named item in this snapshot (0, 1, ...); only distinguishes same names within this snapshot, never across screens
        val role: String,
        val name: String,
        val ref: String,        // Ref used for this turn's tap (the clickable ancestor's actionRef, falling back to its own ref; valid within this snapshot)
    )

    /** Match [elements] by pattern (role? / text?) and compute contentKey and ordinal for each. */
    fun match(elements: List<JsonObject>, role: String?, text: String?): List<Item> {
        val count = mutableMapOf<String, Int>()
        val out = mutableListOf<Item>()
        for (e in elements) {
            val r = (e["role"] as? JsonPrimitive)?.contentOrNull ?: ""
            val n = (e["name"] as? JsonPrimitive)?.contentOrNull ?: ""
            // Taps must land on the clickable ancestor: in find results actionRef is the clickable ancestor and ref is the matched node itself.
            val ref = (e["actionRef"] as? JsonPrimitive)?.contentOrNull
                ?: (e["ref"] as? JsonPrimitive)?.contentOrNull ?: ""
            val roleOk = role == null || r == role
            val textOk = text == null || n.contains(text)
            if (!roleOk || !textOk) continue
            val ck = "$r|$n"
            val o = count.getOrDefault(ck, 0)
            count[ck] = o + 1
            out += Item(ck, o, r, n, ref)
        }
        return out
    }
}

/**
 * Q2 prototype: a scroll cursor that, across many screen reads and scrolls, does each contentKey exactly once and stops at the bottom.
 *
 * Usage (the caller drives scrolling; the cursor only decides):
 * ```
 * var justScrolled = false
 * while (true) {
 *     val elements = readScreen()
 *     when (val s = cursor.advance(elements, justScrolled)) {
 *         is DoNext -> { doItem(s.item); cursor.finish(s.item); justScrolled = false }
 *         Scroll    -> { scrollDown(); justScrolled = true }
 *         End       -> break
 *     }
 * }
 * ```
 *
 * Stop condition: just scrolled once, and this screen read produced no new contentKey (bottom reached).
 * Known limit: same-named items (identical contentKey) converge to "do once" - the element's own information cannot distinguish two same-named items across scrolls,
 * and the fix is finer item matching (making contentKey unique), not the key.
 */
internal class ScrollCursor(
    private val role: String?,
    private val text: String?,
) {
    private val each = EachCursor()
    val seen = mutableSetOf<String>()   // contentKeys seen (across scrolls)
    val done = mutableSetOf<String>()   // contentKeys already processed

    sealed class Step {
        data class DoNext(val item: EachCursor.Item) : Step()
        object Scroll : Step()
        object End : Step()
    }

    /** Given [elements] read on the current screen and whether [justScrolled] just happened, return the next step. */
    fun advance(elements: List<JsonObject>, justScrolled: Boolean): Step {
        val items = each.match(elements, role, text)
        val newContent = items.filter { it.contentKey !in seen }.map { it.contentKey }
        seen += items.map { it.contentKey }
        val next = items.firstOrNull { it.contentKey !in done }
        if (next != null) return Step.DoNext(next)
        return if (justScrolled && newContent.isEmpty()) Step.End else Step.Scroll
    }

    /** After processing [item], mark its contentKey done. */
    fun finish(item: EachCursor.Item) {
        done += item.contentKey
    }
}
