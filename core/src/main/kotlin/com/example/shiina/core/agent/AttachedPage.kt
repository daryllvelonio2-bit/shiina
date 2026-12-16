package com.example.shiina.core.agent

import com.example.shiina.core.model.takeWhole

/**
 * How a sentence is written when the user in Shiina's browser asks Shiina about the page being viewed: a leading fixed-English description says which page it is (the model understands at a glance;
 * the conversation page and cards recognise this segment), then a blank line, then what the user said this time (verbatim). For example
 * ```
 * [Web page I'm viewing in Shiina's browser. It is attached to this task as your current web tab.]
 * Title: Noise-cancelling headphones - Search results
 * URL: https://shop.example.com/s?k=noise-cancelling-headphones
 * Selected text:
 * | In-ear noise-cancelling headphones B2 Pro
 * [End of page]
 *
 * Pick one within 700 on this page
 * ```
 * This sentence is stored in the conversation and handed to the task verbatim, exactly as the model sees it; tasks starting from a browser page carry it, and steers carrying newly selected text carry it too.
 * Language hints, answer-language checks, and memory quotes only recognise what the user typed after the description ([words]).
 * Each selected-text line starts with "| ", keeping it separable from the description's other lines; page titles and selected text are both truncated.
 */
object AttachedPage {
    const val HEADER = "[Web page I'm viewing in Shiina's browser. It is attached to this task as your current web tab.]"
    const val END = "[End of page]"
    private const val TITLE = "Title: "
    private const val URL = "URL: "
    private const val SELECTED = "Selected text:"
    private const val SELECTED_LINE = "| "

    /** Maximum characters for a page title. */
    const val MAX_TITLE = 200

    /** At most this many characters of selected text go to the model; the rest is cut with "..." appended. */
    const val MAX_SELECTION = 2000

    /** Maximum URL length (extremely long tracking parameters are not all carried). */
    const val MAX_URL = 1000

    /** The page being viewed: [selection] is the text the user selected, null when none. */
    data class Page(val url: String, val title: String, val selection: String? = null)

    /** A split sentence: [page] is that page (null when absent), [words] is what the user said this time (the original words when absent). */
    data class Parsed(val page: Page?, val words: String)

    /** Description first, words after; description only when words are empty. */
    fun compose(page: Page, words: String): String {
        val lines = mutableListOf(HEADER)
        oneLine(page.title).takeWhole(MAX_TITLE).takeIf(String::isNotEmpty)?.let { lines += TITLE + it }
        lines += URL + oneLine(page.url).takeWhole(MAX_URL)
        clip(page.selection)?.let { sel ->
            lines += SELECTED
            sel.lines().forEach { lines += SELECTED_LINE + it }
        }
        lines += END
        val block = lines.joinToString("\n")
        val w = words.trim()
        return if (w.isEmpty()) block else "$block\n\n$w"
    }

    fun parse(text: String): Parsed {
        val lines = text.lines()
        if (lines.firstOrNull()?.trim() != HEADER) return Parsed(null, text)
        val end = lines.indexOfFirst { it.trim() == END }
        if (end < 0) return Parsed(null, text)
        var title = ""
        var url = ""
        val selected = mutableListOf<String>()
        var inSelection = false
        for (l in lines.subList(1, end)) {
            when {
                inSelection && l.startsWith(SELECTED_LINE.trimEnd()) -> selected += l.removePrefix(SELECTED_LINE.trimEnd()).removePrefix(" ")
                l.startsWith(TITLE) -> title = l.removePrefix(TITLE)
                l.startsWith(URL) -> url = l.removePrefix(URL)
                l.trim() == SELECTED -> inSelection = true
            }
        }
        val selection = selected.joinToString("\n").trim().ifEmpty { null }
        return Parsed(Page(url.trim(), title.trim(), selection), lines.drop(end + 1).joinToString("\n").trim())
    }

    /** Words with the page description removed; returned as-is when absent. */
    fun words(text: String): String = parse(text).words

    /** This sentence carries a page description. */
    fun has(text: String): Boolean = text.lineSequence().firstOrNull()?.trim() == HEADER

    /** Selected text: trim ends, strip trailing whitespace per line, truncate beyond [MAX_SELECTION] with "..." appended; empty becomes null. The description's closing line never appears inside it. */
    fun clip(selection: String?): String? {
        val t = selection?.lines()?.joinToString("\n") { it.trimEnd() }?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val cut = if (t.length <= MAX_SELECTION) t else t.takeWhole(MAX_SELECTION).trimEnd() + "…"
        return cut.replace(END, "[End]")
    }

    private fun oneLine(s: String) = s.replace(Regex("\\s+"), " ").trim()
}
