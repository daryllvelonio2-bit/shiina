package com.example.shiina.core.screen.uistate

import kotlin.math.hypot

/**
 * Features used to recognize "the same element" in a new UI. [context] is the nearest preceding named element in traversal order,
 * preventing a same-named button elsewhere from being mistaken for it after scrolling. [hint]: the name is an input box's hint/preset text (it rotates);
 * [inList]: the element is inside a list container (list items are reused, so the same position may hold a different entry).
 */
data class ElementLocator(
    val role: String,
    val name: String,
    val resourceId: String?,
    val centerX: Int,
    val centerY: Int,
    val context: String?,
    val hint: Boolean = false,
    val inList: Boolean = false,
)

sealed interface Relocation {
    /** [index] is the index in the new list. */
    data class Found(val index: Int) : Relocation
    /** Still there, but the context changed or it moved too far. */
    data object Moved : Relocation
    /** No name and no resource ID, or several identical ones. */
    data object Ambiguous : Relocation
    /** Gone from the new UI. */
    data object Gone : Relocation
}

/** Maximum center offset allowed when relocating: this fraction of the screen's short edge. */
const val RELOCATE_MAX_SHIFT = 0.15

/** Offset cap for "still in place": this fraction of the screen's short edge. */
const val SAME_SPOT_SHIFT = 0.02

/**
 * After a ref expires, find [previous]'s unique counterpart in [after]. It counts as found only when all hold: same type, name, and resource ID,
 * and it is the only such one in both the old list [before] and the new list; the context is the same; the center moved by no more than [RELOCATE_MAX_SHIFT] of the short edge.
 *
 * When the page as a whole has not moved (see [stationary]), relax two more points, for pages where only part changes, like carousels and countdowns:
 * - context changed but the element is still in place and not in a list container (list items are reused): still counts as found;
 * - name changed, but old and new share the same resource ID, the type is the same, it is still in place and the only one there, and the names differ only in digits and whitespace
 *   ("Skip 3" -> "Skip 2"), or the old name was a rotating input hint: also counts as found.
 *   "Follow" -> "Followed" and "Next" -> "Confirm payment" change meaning and do not count.
 */
fun relocate(previous: ElementLocator, before: List<ElementLocator>, after: List<ElementLocator>, shortSide: Int): Relocation {
    if (previous.name.isBlank() && previous.resourceId.isNullOrBlank()) return Relocation.Ambiguous
    val spot = shortSide * SAME_SPOT_SHIFT
    val still by lazy { stationary(before, after, spot) }
    fun same(e: ElementLocator) = e.role == previous.role && e.name == previous.name && e.resourceId == previous.resourceId
    val candidates = after.withIndex().filter { same(it.value) }
    if (candidates.isEmpty()) {
        if (previous.resourceId.isNullOrBlank() || !still) return Relocation.Gone
        val inPlace = after.withIndex().filter { (_, e) ->
            e.role == previous.role && e.resourceId == previous.resourceId && shift(e, previous) <= spot
        }
        val found = inPlace.singleOrNull() ?: return Relocation.Gone
        val renamedAlike = previous.hint || stripDigits(found.value.name) == stripDigits(previous.name)
        return if (renamedAlike) Relocation.Found(found.index) else Relocation.Gone
    }
    if (candidates.size > 1 || before.count(::same) > 1) return Relocation.Ambiguous
    val (index, found) = candidates.single()
    val moved = shift(found, previous)
    if (moved > shortSide * RELOCATE_MAX_SHIFT) return Relocation.Moved
    if (found.context != previous.context && !(still && moved <= spot && !previous.inList)) return Relocation.Moved
    return Relocation.Found(index)
}

private fun stripDigits(s: String) = s.filterNot { it.isDigit() || it.isWhitespace() }

private fun shift(a: ElementLocator, b: ElementLocator) =
    hypot((a.centerX - b.centerX).toDouble(), (a.centerY - b.centerY).toDouble())

/**
 * The page as a whole has not moved: at least 2 named elements appear uniquely in both before and after (splash screens have very few elements), and over 80% of them are still in place.
 * Scrolling a list or changing page moves or removes most elements, so this does not hold.
 */
internal fun stationary(before: List<ElementLocator>, after: List<ElementLocator>, spot: Double): Boolean {
    fun key(e: ElementLocator) = Triple(e.role, e.name, e.resourceId)
    val afterByKey = after.filter { it.name.isNotBlank() }.groupBy(::key)
    var shared = 0
    var inPlace = 0
    for ((k, list) in before.filter { it.name.isNotBlank() }.groupBy(::key)) {
        val a = afterByKey[k]?.singleOrNull() ?: continue
        if (list.size != 1) continue
        shared++
        if (shift(list[0], a) <= spot) inPlace++
    }
    return shared >= 2 && inPlace >= shared * 0.8
}

/** Input box read/write. [read] returns the actually visible text (empty string when a hint is showing), and null when unreadable (password box, node gone). */
interface TextField {
    fun read(): String?
    fun write(text: String): Boolean
    /** Retry through another channel when the read-back after the first write disagrees; fields with no other channel rewrite the same way by default. */
    fun retry(text: String): Boolean = write(text)
}

/** Strip all whitespace before comparing: input boxes may auto-group numbers with spaces. */
private fun normText(s: String) = s.filterNot { it.isWhitespace() }

/**
 * Whether the read-back has the ambiguous form "original hint + whitespace + target text".
 * It may be the control joining label and body together, or the user's text may simply start with the label; do not strip a prefix or call it a match -- the caller should stop retrying and report UNKNOWN.
 */
fun ambiguousFieldReadback(shown: String, placeholder: String?, typing: String?): Boolean {
    val label = placeholder?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val wanted = typing?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val value = shown.trim()
    if (!value.startsWith(label) || !value.endsWith(wanted)) return false
    val separatorLength = value.length - label.length - wanted.length
    if (separatorLength <= 0) return false
    return value.substring(label.length, label.length + separatorLength).all { it.isWhitespace() }
}

/**
 * Write [text] and read back to verify, retrying on mismatch up to [attempts] times; [settle] waits for the input box to update after each write.
 * Only "text read after writing is exactly the target" counts; if it already equals the target before writing, clear it first, and if it cannot be cleared there is no way to tell whether the write landed, so return UNKNOWN.
 * An empty string means clear; reading back empty is a MATCH.
 * Some input boxes always report the same text to accessibility (such as the hint), so the read-back never matches: every read-back is the same as before the write,
 * and at least one write succeeded while [reacted] says new text containing what was typed appeared after input (suggestions etc.),
 * the app did in fact receive the input, so return UNKNOWN rather than MISMATCH.
 * [secret] (password box) writes only once, with no retry and no read-back: a password box never reads back its plaintext, and retrying would only type the same text into the box again.
 */
suspend fun typeAndVerify(
    field: TextField,
    text: String,
    attempts: Int = 2,
    settle: suspend () -> Unit = {},
    reacted: () -> Boolean = { false },
    secret: Boolean = false,
): Verification {
    if (secret) {
        return if (field.write(text)) Verification.UNKNOWN else Verification.MISMATCH
    }
    val want = normText(text)
    var baseline = field.read() ?: run {
        // If it cannot be read, still write once as usual, but it cannot be verified; a write that is itself rejected must not be reported as unknown
        return if (field.write(text)) Verification.UNKNOWN else Verification.MISMATCH
    }
    if (want.isNotEmpty() && normText(baseline) == want) {
        val cleared = field.write("")
        settle()
        baseline = field.read() ?: return if (cleared) Verification.UNKNOWN else Verification.MISMATCH
        if (normText(baseline) == want) {
            return if (field.write(text)) Verification.UNKNOWN else Verification.MISMATCH
        }
    }
    var stuck = true
    var wrote = false
    repeat(attempts) { attempt ->
        val accepted = if (attempt == 0) field.write(text) else field.retry(text)
        if (!accepted) return@repeat
        wrote = true
        settle()
        val actual = field.read() ?: return Verification.UNKNOWN
        if (normText(actual) == want) return Verification.MATCH
        if (actual != baseline) stuck = false
    }
    return if (wrote && stuck && reacted()) Verification.UNKNOWN else Verification.MISMATCH
}
