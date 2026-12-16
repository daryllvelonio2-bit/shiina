package com.example.shiina.core.run

/**
 * Outbound text handling shared by the four chat channels: first convert the model's Markdown into a format the other side can display, per channel,
 * then split into multiple messages at that channel's per-message length limit. Every channel's API goes through here before sending text, instead of each writing its own.
 */
enum class ChannelMarkup {
    /** Discord Discord supports Markdown natively; send as-is. */
    Markdown,

    /** Slack mrkdwn:Slack mrkdwn: single-asterisk bold, underscore italics, `<url|text>` links. */
    SlackMrkdwn,

    /** Plain text with markup removed: WeChat, Telegram (parse_mode not enabled, markup would show as-is). */
    Plain,
}

object ChannelText {

    /** Split after conversion; empty text returns an empty list. Only plain-text channels keep the indentation of the line after the cut (see [split]). */
    fun prepare(text: String, markup: ChannelMarkup, maxLen: Int): List<String> =
        split(format(text, markup), maxLen, keepIndent = markup == ChannelMarkup.Plain)

    fun format(text: String, markup: ChannelMarkup): String = when (markup) {
        ChannelMarkup.Markdown -> text
        ChannelMarkup.SlackMrkdwn -> convert(text, slack = true)
        ChannelMarkup.Plain -> convert(text, slack = false)
    }

    /**
     * Each segment is at most [maxLen] UTF-16 units. In the last 2/3 of the window, look in turn for: a blank line (paragraph), a newline,
     * sentence-ending punctuation (. ! ? ; and . followed by whitespace), a space; only if none is found, hard-cut, and hard cuts do not split surrogate pairs.
     * Whitespace at the cut does not enter the next message; with [keepIndent], the indentation of the next message's first line is kept. Markdown channels do not keep it:
     * a cut does not reopen code fences, and leading indentation there could be read as formatting.
     */
    fun split(text: String, maxLen: Int, keepIndent: Boolean = true): List<String> {
        require(maxLen > 1)
        val normalized = text.trim()
        if (normalized.isEmpty()) return emptyList()
        val out = mutableListOf<String>()
        var pos = 0
        while (pos < normalized.length) {
            if (normalized.length - pos <= maxLen) {
                out += normalized.substring(pos)
                break
            }
            val slice = normalized.substring(pos, pos + maxLen)
            val floor = maxLen / 3
            val cut = slice.lastIndexOf("\n\n").takeIf { it > floor }
                ?: slice.lastIndexOf('\n').takeIf { it > floor }
                ?: sentenceEnd(slice).takeIf { it > floor }
                ?: slice.lastIndexOf(' ').takeIf { it > floor }
                ?: if (slice[maxLen - 1].isHighSurrogate()) maxLen - 1 else maxLen
            out += normalized.substring(pos, pos + cut).trimEnd()
            pos += cut
            val skipFrom = pos
            while (pos < normalized.length && normalized[pos].isWhitespace()) pos++
            // When the skipped whitespace contains a newline, fall back to just after the last newline: keep the next line's leading indentation (code, stack traces)
            val lineStart = normalized.lastIndexOf('\n', pos - 1)
            if (keepIndent && lineStart >= skipFrom) pos = lineStart + 1
        }
        return out.filter { it.isNotEmpty() }
    }

    /** The position after the last sentence end (cut right after the punctuation); -1 if none is found. */
    private fun sentenceEnd(slice: String): Int {
        for (i in slice.length - 1 downTo 0) {
            val c = slice[i]
            if (c in SENTENCE_END) return i + 1
            if (c in ASCII_SENTENCE_END && i + 1 < slice.length && slice[i + 1].isWhitespace()) return i + 1
        }
        return -1
    }

    private fun convert(text: String, slack: Boolean): String {
        val out = StringBuilder()
        var rest = text
        while (true) {
            val open = FENCE_OPEN.find(rest) ?: break
            out.append(convertProse(rest.substring(0, open.range.first), slack))
            val bodyStart = open.range.last + 1
            val close = FENCE_CLOSE.find(rest, bodyStart)
            val body = if (close == null) rest.substring(bodyStart) else rest.substring(bodyStart, close.range.first)
            // Code block content is kept as-is; Slack uses ``` fences without a language tag, plain text removes the fences outright.
            if (slack) out.append("```").append(escapeSlack(body.trimEnd('\n'))).append("```")
            else out.append(body.trimEnd('\n'))
            if (close == null) { rest = ""; break }
            rest = rest.substring(close.range.last + 1)
        }
        out.append(convertProse(rest, slack))
        return out.toString()
    }

    private fun convertProse(text: String, slack: Boolean): String {
        if (text.isEmpty()) return text
        // Inline code is first swapped for placeholders, its asterisks and brackets do not take part in conversion; recognize triple backticks before single backticks.
        val codes = mutableListOf<String>()
        var s = INLINE_TRIPLE_CODE.replace(text) { m ->
            codes += m.groupValues[1]
            "\u0000${codes.size - 1}\u0000"
        }
        s = INLINE_CODE.replace(s) { m ->
            codes += m.groupValues[1]
            "\u0000${codes.size - 1}\u0000"
        }
        if (slack) s = escapeSlack(s)
        val links = mutableListOf<String>()
        s = LINK.replace(s) { m ->
            val label = m.groupValues[1]
            val url = m.groupValues[2]
            links += if (slack) "<$url|$label>" else if (label.isBlank() || label == url) url else "$label ($url)"
            "\u0002${links.size - 1}\u0002"
        }
        s = HEADING.replace(s) { m -> if (slack) "\u0001${m.groupValues[1].trim()}\u0001" else m.groupValues[1].trim() }
        s = BOLD.replace(s) { m -> if (slack) "\u0001${m.groupValues[1].ifEmpty { m.groupValues[2] }}\u0001" else m.groupValues[1].ifEmpty { m.groupValues[2] } }
        s = ITALIC.replace(s) { m -> if (slack) "_${m.groupValues[1]}_" else m.groupValues[1] }
        s = STRIKE.replace(s) { m -> if (slack) "~${m.groupValues[1]}~" else m.groupValues[1] }
        s = RULE.replace(s, "")
        s = BULLET.replace(s) { m -> "${m.groupValues[1]}• " }
        if (!slack) s = QUOTE.replace(s, "")
        s = s.replace('\u0001', '*')
        s = LINK_TOKEN.replace(s) { m -> links[m.groupValues[1].toInt()] }
        return CODE_TOKEN.replace(s) { m ->
            val code = codes[m.groupValues[1].toInt()]
            if (slack) "`${escapeSlack(code)}`" else code
        }
    }

    /** Slack Slack requires escaping & < >; a leading > is a quote marker, kept. */
    private fun escapeSlack(s: String): String = s.split('\n').joinToString("\n") { line ->
        val quote = if (line.startsWith(">")) ">" else ""
        quote + line.substring(quote.length).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    }

    private const val SENTENCE_END = ".!?;…"
    private const val ASCII_SENTENCE_END = ".!?;"
    // Recognize fenced code blocks per CommonMark: opening and closing fences start the line (at most 3 spaces of indent); inline ```x``` counts as inline code.
    private val FENCE_OPEN = Regex("(?m)^ {0,3}```[^\\n`]*(?:\\r?\\n|\\z)")
    private val FENCE_CLOSE = Regex("(?m)^ {0,3}```[ \\t]*(?=\\r?\\n|\\z)")
    private val INLINE_TRIPLE_CODE = Regex("```((?:(?!```)[^\\n])+?)```")
    private val INLINE_CODE = Regex("`([^`\\n]+)`")
    private val LINK = Regex("!?\\[([^\\]\\n]*)]\\((\\S+?)\\)")
    private val HEADING = Regex("(?m)^#{1,6}[ \\t]+(.+?)[ \\t#]*$")
    private val BOLD = Regex("\\*\\*(?=\\S)(.+?)(?<=\\S)\\*\\*|__(?=\\S)(.+?)(?<=\\S)__")
    private val ITALIC = Regex("(?<![\\w*])\\*(?=\\S)([^*\\n]+?)(?<=\\S)\\*(?![\\w*])")
    private val STRIKE = Regex("~~(?=\\S)(.+?)(?<=\\S)~~")
    private val BULLET = Regex("(?m)^([ \\t]*)[-*+][ \\t]+")
    private val RULE = Regex("(?m)^[ \\t]*([-*_])(?:[ \\t]*\\1){2,}[ \\t]*$")
    private val QUOTE = Regex("(?m)^>[ \\t]?")
    private val LINK_TOKEN = Regex("\u0002(\\d+)\u0002")
    private val CODE_TOKEN = Regex("\u0000(\\d+)\u0000")
}
