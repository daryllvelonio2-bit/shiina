package com.example.shiina.core.proactive

/**
 * When the user taps a reminder to open it, the message Shiina writes into the conversation: listing the notifications judged worth reminding about. Pure function, no model calls; the fixed phrases ([Copy]) are supplied by the app in the UI language.
 *
 * This message is displayed as Markdown (both on the conversation page and in the overlay). Text inside notifications was written by other people: always clean and truncate it first ([NoticeFilter.clean]),
 * then escape the characters that are meaningful in Markdown ([plain]), and place it inside quotes, not at line start: links, images, headings, and lists written in a notification are just text,
 * not clickable and not laid out. How the model treats it when handed over is not managed here (see [com.example.shiina.core.agent.NoticeTurn]).
 */
object NoticeTalk {
    /** At most this many items listed in one message (newest first); extras are only counted. */
    const val ITEMS_MAX = 6
    const val APP_MAX = 40
    const val TITLE_MAX = 60
    const val TEXT_MAX = 200
    const val REASON_MAX = 80

    /**
     * [app] is the app name read from the system by package name, [time] is the app-formatted time; [title] (the conversation name) and [text] (the message, with who said it in groups)
     * come from the notification; [reason] is the model-written reason.
     */
    data class Item(val app: String, val time: String, val title: String, val text: String, val reason: String)

    /** The fixed phrases: opening ([intro], parameter is the number listed), the reason line ([reason], parameter is the reason), unlisted extras ([more], parameter is the count), closing. */
    class Copy(val intro: (Int) -> String, val reason: (String) -> String, val more: (Int) -> String, val outro: String)

    /**
     * The composed message and how many items it really listed ([shown]: the first few of those handed in). Only listed ones may be recorded as seen:
     * unlisted ones must be kept and listed next time it is opened. The count is given by the composing side here, not recomputed by the user.
     */
    class Composed(val text: String, val shown: Int)

    /** [items] newest first, listing the first [ITEMS_MAX]; returns null when empty (nothing to say). */
    fun compose(items: List<Item>, copy: Copy): Composed? {
        if (items.isEmpty()) return null
        val shown = items.take(ITEMS_MAX)
        val text = buildString {
            append(copy.intro(shown.size))
            shown.forEachIndexed { i, it ->
                append("\n\n")
                // First line: which app, which conversation (the notification's title: person, group, or "payment received" notice and the like), what time
                val title = field(it.title, TITLE_MAX)
                append("**").append(i + 1).append(". ").append(field(it.app, APP_MAX))
                if (title.isNotEmpty()) append(" · ").append(title)
                if (it.time.isNotBlank()) append(" · ").append(field(it.time, APP_MAX))
                append("**")
                // Second line: the message (in groups, with who said it)
                val text = field(it.text, TEXT_MAX)
                if (text.isNotEmpty()) append('\n').append('"').append(text).append('"')
                val reason = field(it.reason, REASON_MAX)
                if (reason.isNotEmpty()) append('\n').append(copy.reason(reason))
            }
            if (items.size > shown.size) append("\n\n").append(copy.more(items.size - shown.size))
            append("\n\n").append(copy.outro)
        }
        return Composed(text, shown.size)
    }

    private fun field(s: String, max: Int): String = plain(NoticeFilter.clean(s, max))

    // Characters that act in Markdown (CommonMark plus tables and strikethrough): prefixing with a backslash makes them plain text.
    private const val SPECIAL = "\\`*_[]<>&~#|"

    /** Escapes the Markdown-meaningful characters in [s]; [s] should already be one line (cleaned). */
    fun plain(s: String): String = buildString(s.length + 8) {
        for (ch in s) {
            if (ch in SPECIAL) append('\\')
            append(ch)
        }
    }
}
