package com.example.shiina.core.agent

import com.example.shiina.core.model.takeWhole

/**
 * How words are written when the user quotes an earlier message: the first line states whose words are quoted (fixed English, obvious to the model; the conversation page recognises this line),
 * then each quoted line starts with "> ", a blank line, and then what the user said this time. For example
 * ```
 * > [Quoting your earlier reply]
 * > light rain tomorrow morning...
 *
 * should I bring an umbrella?
 * ```
 * This sentence is stored in the conversation and handed to the task verbatim (new tasks and steers alike), exactly as the model sees it; the conversation page draws the quoted content as a small pale block above the bubble.
 * The quoted segment: excluded from language hints and answer-language checks; memory/skill quotes count it only when quoting the user's own earlier words (see [UserWords]). Words in old conversations lack this line and display as-is.
 */
object QuoteMessage {
    /** Whose words are quoted: Shiina's answer, or words the user themselves said. */
    enum class From(val header: String) {
        Shiina("> [Quoting your earlier reply]"),
        You("> [Quoting my earlier message]"),
    }

    /** Quoted content given to the model is capped at this many characters; the rest is cut with "..." appended. */
    const val MAX_CHARS = 1000

    data class Quote(val from: From, val text: String)

    /** A split sentence: [quote] is the quoted message (null when none), [words] is what the user said this time (the original words when unquoted). */
    data class Parsed(val quote: Quote?, val words: String)

    /** Quoted content: trimmed, truncated beyond [max] with "..." appended. */
    fun clip(text: String, max: Int = MAX_CHARS): String {
        val t = text.trim()
        return if (t.length <= max) t else t.takeWhole(max).trimEnd() + "…"
    }

    /**
     * Quote first, words after; just the original words when there is no quote or the quoted content is empty. Quoted content is capped at [max] (a quote picked in the input box uses [MAX_CHARS];
     * when the foreground hands one task's full result to another, it is not capped).
     */
    fun compose(quote: Quote?, words: String, max: Int = MAX_CHARS): String {
        val body = quote?.let { clip(it.text, max) }?.takeIf { it.isNotEmpty() } ?: return words
        val block = (listOf(quote.from.header) + body.lines().map { if (it.isBlank()) ">" else "> $it" }).joinToString("\n")
        return if (words.isEmpty()) block else "$block\n\n$words"
    }

    fun parse(text: String): Parsed {
        val lines = text.lines()
        val from = From.entries.firstOrNull { it.header == lines.firstOrNull()?.trim() } ?: return Parsed(null, text)
        var i = 1
        val quoted = mutableListOf<String>()
        while (i < lines.size && lines[i].startsWith(">")) {
            quoted += lines[i].removePrefix(">").removePrefix(" ")
            i++
        }
        return Parsed(Quote(from, quoted.joinToString("\n").trim()), lines.drop(i).joinToString("\n").trim())
    }

    /** Words with the quote removed; returned as-is when unquoted. */
    fun words(text: String): String = parse(text).words
}
