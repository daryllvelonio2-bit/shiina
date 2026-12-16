package com.example.shiina.core.screen.uistate

import kotlin.math.hypot

/**
 * Point at an element by description, without a ref: [text] is the text it displays or its accessibility name (when typing, it may also be the input box's hint), [role] is optional,
 * when [field] is true, only input boxes are searched (for typing).
 */
data class ElementQuery(val text: String, val role: String? = null, val field: Boolean = false)

sealed interface DescribedMatch {
    /** [exact]: the name (or hint) is exactly the description; otherwise it was found by prefix or containment, and the result must say clearly what actually matched. */
    data class Found(val element: UiElement, val exact: Boolean) : DescribedMatch
    /** More than one matches; [candidates] puts operable ones first, the rest in screen-read order. */
    data class Ambiguous(val candidates: List<UiElement>) : DescribedMatch
    data object None : DescribedMatch
}

/**
 * Find the unique element on a screen by description. Whitespace is stripped and case ignored before comparing. Search in layers from strict to loose, using the first layer that yields a result:
 * name (or hint) exactly equal -> name starts with the description -> name contains the description (this layer only accepts operable elements, so a body text that happens to contain these characters is not matched).
 * Within a layer, operable ones come first (for typing, whether it can be typed into; otherwise whether it can be tapped; disabled ones do not count): exactly one means it is that one;
 * several, or none operable but several matching, is [DescribedMatch.Ambiguous] -- do not guess. When [role] is given, only that role is considered.
 */
object DescribedTarget {
    fun match(elements: List<UiElement>, q: ElementQuery): DescribedMatch {
        val want = norm(q.text)
        if (want.isEmpty()) return DescribedMatch.None
        val pool = elements.filter { e ->
            (!q.field || e.editable) && (q.role == null || e.role.equals(q.role.trim(), ignoreCase = true))
        }
        val tiers: List<Pair<(String) -> Boolean, Boolean>> = listOf(
            { s: String -> s == want } to false, { s: String -> s.startsWith(want) } to false, { s: String -> want in s } to true,
        )
        for ((i, tier) in tiers.withIndex()) {
            val (test, actionableOnly) = tier
            val hits = pool.filter { e -> labels(e, q.field).any(test) && (!actionableOnly || usable(e, q.field)) }
            if (hits.isEmpty()) continue
            val usable = hits.filter { usable(it, q.field) }
            return when {
                usable.size == 1 -> DescribedMatch.Found(usable[0], exact = i == 0)
                usable.isEmpty() && hits.size == 1 -> DescribedMatch.Found(hits[0], exact = i == 0)
                else -> DescribedMatch.Ambiguous(usable + (hits - usable.toSet()))
            }
        }
        return DescribedMatch.None
    }

    /** Operable: for typing, whether it can be typed into; otherwise whether it can be tapped or typed into; ones the page marks disabled do not count. */
    fun usable(e: UiElement, field: Boolean): Boolean =
        UiStates.DISABLED !in e.states && (if (field) e.editable else e.clickable || e.editable)

    /** The nearest other named text to [e] (with a different name): used to tell same-named candidates apart. */
    fun neighbour(e: UiElement, elements: List<UiElement>): String? = elements
        .filter { it !== e && it.name.isNotBlank() && norm(it.name) != norm(e.name) }
        .minByOrNull { hypot((it.centerX - e.centerX).toDouble(), (it.centerY - e.centerY).toDouble()) }?.name

    /** Text an element can be described by: its name; an input box also has its own hint. */
    private fun labels(e: UiElement, field: Boolean): List<String> =
        listOfNotNull(e.name, e.placeholder.takeIf { field || e.editable }).map(::norm).filter { it.isNotEmpty() }

    private fun norm(s: String) = s.filterNot(Char::isWhitespace).lowercase()
}
