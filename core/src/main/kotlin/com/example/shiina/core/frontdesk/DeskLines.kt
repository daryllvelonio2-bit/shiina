package com.example.shiina.core.frontdesk

import com.example.shiina.core.model.takeWhole

/** Maximum length of one front-desk progress line; truncate beyond it; understandable at a glance / by ear, details should not appear here anyway. */
const val DESK_LINE_MAX_CHARS = 40

/** Cap on task-result text handed to the front desk: when returning to the realtime model, protocol frames limit total tool-result length, leaving room for outer wrapping. */
const val DESK_RESULT_MAX_CHARS = 1_800

/**
 * Task result handed to the front-desk model: passed through verbatim when within [max]; when longer, truncated with a trailing note of the truncation and full length, plus, when [taskId] is not null,
 * where to continue reading with [DeskTools.READ_RESULT] (offset = truncation point). The truncated text plus marker stays within [max].
 */
fun clipForDesk(text: String, max: Int, taskId: String?): String {
    if (text.length <= max) return text
    val shown = text.takeWhole((max - truncatedMark(max, text.length, taskId).length).coerceAtLeast(0))
    return shown + truncatedMark(shown.length, text.length, taskId)
}

private fun truncatedMark(shown: Int, total: Int, taskId: String?): String =
    if (taskId == null) "\n[truncated: showing $shown of $total chars]"
    else "\n[truncated: showing $shown of $total chars; call ${DeskTools.READ_RESULT} with task_id $taskId and offset $shown to read the rest]"

/**
 * When padding history, the most recent Shiina message (usually the full result just written into the conversation) carries at most this many characters: when the user reads the full text and asks "what is item 8?",
 * the replying model must see it too, otherwise it looks like Shiina forgot what it just said. Older messages are truncated per [DESK_RESULT_MAX_CHARS].
 */
const val DESK_SEED_LATEST_MAX_CHARS = 12_000

/** Coordinate forms: common [x,y] and (x,y) in UI trees / tap positions; bounds is two adjacent pairs, stripped pair by pair. */
private val COORDINATE_PATTERN = Regex("""[\[\(]\s*\d+\s*[,]\s*\d+\s*[\]\)]""")

/**
 * A quoted span: details like calendar titles, contact names, and message contents are usually quoted; strip the whole span. (Square-bracket spans in non-numeric form are also stripped as quoted spans.)
 * A half-width single quote is also an apostrophe in English (don't, it's): it only counts as a quote when neither neighbor is a letter or digit; apostrophes inside words are left alone.
 */
private val QUOTED_PATTERN = Regex(
    """"[^"]*"|“[^”]*”|‘[^’]*’|(?<![\p{L}\p{N}])'[^']*'(?![\p{L}\p{N}])""",
)

private val WHITESPACE_RUN = Regex("""\s+""")

/** Strip coordinates and quoted details such as titles, and collapse the whitespace left behind. */
fun stripDetails(text: String): String =
    WHITESPACE_RUN.replace(COORDINATE_PATTERN.replace(QUOTED_PATTERN.replace(text, ""), ""), " ").trim()

/** Turn one progress sentence into one front-desk line: strip details, truncate to [DESK_LINE_MAX_CHARS] characters; null when nothing remains after stripping. */
fun deskLine(narration: String?): String? =
    narration?.let { stripDetails(it).take(DESK_LINE_MAX_CHARS) }?.ifBlank { null }
