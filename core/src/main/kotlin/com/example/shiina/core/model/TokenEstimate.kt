package com.example.shiina.core.model

import kotlin.math.ceil

/**
 * A rough estimate without a tokenizer: non-wide-script characters / 4 + wide-script characters x 0.75; images with known size by width x height / [PIXELS_PER_TOKEN], unknown size counts as 1000.
 * Used only to judge whether to compact, and to truncate by tokens inside the context budget.
 * CJK punctuation, fullwidth characters, kana, Hangul, and Han characters all count at 0.75, like other wide-script characters.
 */
object TokenEstimate {
    private const val IMAGE_TOKENS = 1000
    /** The usual provider accounting (about 28x28 pixels per token, varying slightly by provider). */
    const val PIXELS_PER_TOKEN = 750.0

    /** Roughly how many tokens one [width]x[height] image is; 1000 when the size is unknown. */
    fun image(width: Int, height: Int): Int = if (width > 0 && height > 0) ceil(width.toLong() * height / PIXELS_PER_TOKEN).toInt() else IMAGE_TOKENS

    fun of(messages: List<Message>): Int {
        var images = 0
        var text = 0.0
        for (m in messages) for (p in m.parts) when (p) {
            is Part.Image -> images += image(p.width, p.height)
            is Part.Text -> text += chars(p.text)
            is Part.Thinking -> text += chars(p.text)
            is Part.ToolCall -> text += chars(p.name) + chars(p.argsJson)
            is Part.ToolResult -> text += chars(p.content)
        }
        return images + ceil(text).toInt()
    }

    /**
     * Calibrate the rough estimate with real usage: returns the new "actual / estimated" ratio. When [previous] is null, take this ratio directly;
     * otherwise smooth-merge it with the previous one. The result is bounded to [MIN_SCALE]..[MAX_SCALE], so one abnormal usage reading cannot skew the estimate much.
     */
    fun calibrated(previous: Double?, estimated: Int, actual: Int): Double {
        if (estimated <= 0 || actual <= 0) return previous ?: 1.0
        val ratio = actual.toDouble() / estimated
        val next = if (previous == null) ratio else previous * (1 - SMOOTHING) + ratio * SMOOTHING
        return next.coerceIn(MIN_SCALE, MAX_SCALE)
    }

    const val MIN_SCALE = 0.5
    const val MAX_SCALE = 3.0
    private const val SMOOTHING = 0.3

    /** Estimate a piece of text in the same units, for fixed overhead outside messages (base prompt, tool definitions). */
    fun of(text: String): Int = ceil(chars(text)).toInt()

    /**
     * The same units as [of] but unrounded cost: accumulate per line and [ceil] afterwards, matching a whole-text [of].
     * For text that often changes by one line only (e.g. a summary folded from a trimmed history head), avoiding a full re-estimate every time.
     */
    internal fun cost(text: String): Double = chars(text)

    /** The longest prefix fitting within [maxTokens] tokens, with [hint] appended; used only by the context budget. */
    fun clip(text: String, maxTokens: Int, hint: String = "…"): String {
        if (maxTokens <= 0 || text.isEmpty()) return ""
        if (of(text) <= maxTokens) return text
        val room = maxTokens - of(hint)
        if (room <= 0) return hint
        var lo = 0
        var hi = text.length
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (of(text.substring(0, mid)) <= room) lo = mid else hi = mid - 1
        }
        // Never split a surrogate pair in half
        if (lo in 1 until text.length && text[lo - 1].isHighSurrogate() && text[lo].isLowSurrogate()) lo--
        return text.substring(0, lo) + hint
    }

    private val WIDE_SCRIPTS = setOf(
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL,
    )
    private val WIDE_BLOCKS = setOf(
        Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION, Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS,
    )

    private fun wide(cp: Int) = Character.UnicodeScript.of(cp) in WIDE_SCRIPTS || Character.UnicodeBlock.of(cp) in WIDE_BLOCKS

    private fun chars(s: String): Double {
        var han = 0
        var other = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (wide(cp)) han++ else other++
            i += Character.charCount(cp)
        }
        return han * 0.75 + other / 4.0
    }
}
