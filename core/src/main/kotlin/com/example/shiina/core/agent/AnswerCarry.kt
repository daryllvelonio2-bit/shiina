package com.example.shiina.core.agent

/**
 * Text written alongside a tool call is shown on the UI only as one step's progress note and replaced at the next step. Sometimes the model puts the whole answer (tables, lists) here,
 * while the closing sentence only says "listed in the table above...": the user, answer review, and the channel's received answer all lack the body.
 * When text written alongside a call is a structured body ([isBody]: at least two table rows or list items), note it first;
 * when delivering the final answer, if its content is not in the answer ([merge]), prepend it and deliver together.
 * Only structure is recognised, not line count or length: two or three lines of progress text alongside a call ("Settings opened. Now checking the result.") are common and are not part of the answer.
 */
internal object AnswerCarry {
    /** A body needs at least this many table rows or list items. */
    private const val MIN_ROWS = 2
    /** A Markdown table row, or an unordered / ordered list item. */
    private val ROW = Regex("^\\s*(\\|.*\\||[-*•]\\s+\\S|\\d+(\\.\\s+|[)]\\s*)\\S)")
    /** When checking whether the answer contains that body, a line needs at least this many characters to be compared (too-short lines appear everywhere). */
    private const val MIN_LINE = 6
    private val NON_TEXT = Regex("[^\\p{L}\\p{N}]+")

    fun isBody(text: String?): Boolean = text.orEmpty().lines().count { ROW.containsMatchIn(it) } >= MIN_ROWS

    /** [carried] is the most recent body written alongside a call; when the answer already contains over half of its content lines, deliver [answer] as-is. */
    fun merge(carried: String?, answer: String): String {
        val body = carried?.trim()?.takeIf { isBody(it) } ?: return answer
        val lines = body.lines().map { it.replace(NON_TEXT, "") }.filter { it.length >= MIN_LINE }
        val plain = answer.replace(NON_TEXT, "")
        if (lines.isEmpty() || lines.count { it in plain } * 2 >= lines.size) return answer
        return body + "\n\n" + answer.trim()
    }
}
