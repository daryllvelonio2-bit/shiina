package com.example.shiina.core.chat

import java.util.Calendar
import java.util.Locale

/**
 * The names and times the drawer shows: the title a conversation earns from
 * its first user message, and the relative stamp of its last change. Pure and
 * JVM-testable ([nowMs] is injectable, the same rule as
 * `ChatLogic.formatTimeMark`).
 */
object ChatTitles {
    /** Shiina's cap for a title taken from a message (the drawer row is one line). */
    const val MAX_TITLE = 40

    /** The title of a conversation no user message has named yet. */
    const val NEW_TITLE = "New chat"

    /** A one-line title from the first user message; "" when there is nothing to name it after. */
    fun autoTitle(text: String, max: Int = MAX_TITLE): String {
        val flat = text.trim().replace(WHITESPACE, " ")
        if (flat.isEmpty() || max <= 0) return ""
        if (flat.length <= max) return flat
        val head = flat.take(max)
        val cut = head.lastIndexOf(' ')
        // Break on a word boundary, but never one that throws away half the title.
        val body = if (cut >= max / 2) head.substring(0, cut) else head
        return body.trimEnd() + "…"
    }

    /**
     * The drawer's time column for a conversation last changed at [atMs]:
     * "Today 12:33", "Yesterday", the weekday within the week ("Mon"), a
     * day+month inside this year ("3 Mar"), or the full date from another year.
     */
    fun relativeTime(atMs: Long, nowMs: Long = atMs): String {
        val at = calendar(atMs)
        val now = calendar(nowMs)
        // Midnight-to-midnight, rounded: a DST day is 23 or 25 hours long.
        val days = (midnight(now) - midnight(at) + DAY_MS / 2) / DAY_MS
        return when {
            days <= 0L -> "Today ${clock(at)}"
            days == 1L -> "Yesterday"
            days < 7L -> weekday(at)
            at.get(Calendar.YEAR) == now.get(Calendar.YEAR) -> "${at.get(Calendar.DAY_OF_MONTH)} ${month(at)}"
            else -> "${at.get(Calendar.DAY_OF_MONTH)} ${month(at)} ${at.get(Calendar.YEAR)}"
        }
    }

    private fun weekday(at: Calendar): String =
        at.getDisplayName(Calendar.DAY_OF_WEEK, Calendar.SHORT, Locale.US)
            ?: "${at.get(Calendar.DAY_OF_MONTH)} ${month(at)}"

    private fun month(at: Calendar): String =
        at.getDisplayName(Calendar.MONTH, Calendar.SHORT, Locale.US).orEmpty()

    private fun clock(at: Calendar): String =
        "%02d:%02d".format(at.get(Calendar.HOUR_OF_DAY), at.get(Calendar.MINUTE))

    private fun midnight(c: Calendar): Long = (c.clone() as Calendar).apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun calendar(ms: Long): Calendar = Calendar.getInstance().apply { timeInMillis = ms }

    private const val DAY_MS = 86_400_000L
    private val WHITESPACE = Regex("\\s+")
}
