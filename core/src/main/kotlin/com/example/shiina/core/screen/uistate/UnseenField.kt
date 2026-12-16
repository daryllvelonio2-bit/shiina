package com.example.shiina.core.screen.uistate

import com.example.shiina.core.prompt.Feedback

/**
 * Type into an input box invisible in the tree (the app draws its own UI, with no input box in the tree, though it may hold focus):
 * text is pasted in via the clipboard, the box's contents cannot be read back, and only on-screen text read before and after typing (OCR) can be compared.
 * No IME needs to be showing: select-all and paste keys go to this screen's focused window, and the focused box pastes even without an IME.
 */
object UnseenField {
    private const val NO_FOCUS = "no_focus"
    /** Typing at a point, with no change at all after pasting: that point is not a typeable box. */
    const val POINT_NOT_TYPED = "point_not_typed"

    /**
     * What to report after pasting. [keyboardUp]: an IME was showing on this screen before pasting (focus really was in some box).
     * No IME showing and the on-screen text completely unchanged (MISMATCH): focus was probably not in a box -- report no_focus and ask the model to tap a box first, instead of blindly re-pasting;
     * with an IME showing, hand over the verification result as usual (whether it got typed is reported by the typing tool).
     * [atPoint]: the model-given point was tapped first and then pasted; completely unchanged means that point did not receive the text (whether or not an IME was showing) -- report [POINT_NOT_TYPED] and ask the model to find the box again, with no automatic retry.
     */
    fun typed(
        text: String, before: List<VisibleTextLine>?, after: List<VisibleTextLine>?, changed: Boolean, keyboardUp: Boolean, atPoint: Boolean = false,
    ): ActionResult {
        val v = verify(text, before, after, changed)
        if (v == Verification.MISMATCH && atPoint) return ActionResult.Failed(POINT_NOT_TYPED, Feedback["type.point_not_typed"])
        if (v == Verification.MISMATCH && !keyboardUp) return ActionResult.Failed(NO_FOCUS, Feedback["type.unseen_not_focused"])
        return ActionResult.Ok(changed = changed, verification = v, hint = Feedback["type.unseen_pasted"])
    }

    /** What to report after select-all plus the delete key: with no IME showing and the UI completely unchanged, as in [typed], ask the model to tap a box first; otherwise handed over as-is, with the clearing method attached. [atPoint] is as in [typed]. */
    fun cleared(r: ActionResult, keyboardUp: Boolean, atPoint: Boolean = false): ActionResult = when {
        r !is ActionResult.Ok -> r
        r.changed == false && atPoint -> ActionResult.Failed(POINT_NOT_TYPED, Feedback["clear.point_not_cleared"])
        r.changed == false && !keyboardUp -> ActionResult.Failed(NO_FOCUS, Feedback["clear.unseen_not_focused"])
        else -> r.copy(hint = Feedback["clear.unseen_cleared"])
    }

    /** Tapping that point switched to [pkg] (a link or button was hit): nothing was typed; ask the model to go back and find the box again. */
    fun tapSwitched(pkg: String): ActionResult = ActionResult.Failed(POINT_NOT_TYPED, Feedback.format("type.point_switched", "pkg" to pkg))

    /** When the text to verify (whitespace and punctuation removed) exceeds this length, only the first and last [PROBE] characters are checked: OCR often misreads the middle of long sentences. */
    private const val LONG = 16
    private const val PROBE = 6

    /**
     * Verification result: the typed text appearing one more time on screen after typing than before is [Verification.MATCH]; text read both times, identical, with the UI and screen also unmoved, is MISMATCH (nothing was typed);
     * everything else (one read missed the text, changed but the text cannot be found) is UNKNOWN -- do not guess. [changed]: the UI or screen changed around typing.
     */
    fun verify(typed: String, before: List<VisibleTextLine>?, after: List<VisibleTextLine>?, changed: Boolean): Verification {
        val want = key(typed)
        if (after != null && before != null && want.isNotEmpty()) {
            val probes = if (want.length <= LONG) listOf(want) else listOf(want.take(PROBE), want.takeLast(PROBE))
            val a = joined(after); val b = joined(before)
            if (probes.all { count(a, it) > count(b, it) }) return Verification.MATCH
        }
        if (!changed && after != null && before != null && joined(after) == joined(before)) return Verification.MISMATCH
        return Verification.UNKNOWN
    }

    /** Drop lines whose centre falls inside [box] (a [l,t,r,b] in 0-999, such as an IME window): keyboard text and candidates do not count as text inside a box. */
    fun outside(lines: List<VisibleTextLine>, box: List<Int>?): List<VisibleTextLine> {
        if (box == null || box.size != 4) return lines
        return lines.filterNot { l ->
            l.bounds.size == 4 && (l.bounds[0] + l.bounds[2]) / 2 in box[0]..box[2] && (l.bounds[1] + l.bounds[3]) / 2 in box[1]..box[3]
        }
    }

    /** Join top-to-bottom, left-to-right; OCR may split one sentence into several lines and misread punctuation and spaces, so only letters, digits and Han characters are compared. */
    private fun joined(lines: List<VisibleTextLine>): String =
        lines.sortedWith(compareBy({ it.bounds.getOrElse(1) { 0 } }, { it.bounds.getOrElse(0) { 0 } })).joinToString("") { key(it.text) }

    private fun key(s: String) = s.lowercase().filter(Char::isLetterOrDigit)

    private fun count(hay: String, needle: String): Int {
        var n = 0; var i = hay.indexOf(needle)
        while (i >= 0) { n++; i = hay.indexOf(needle, i + needle.length) }
        return n
    }
}
