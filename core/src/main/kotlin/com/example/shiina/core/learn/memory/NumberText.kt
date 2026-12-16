package com.example.shiina.core.learn.memory

import com.example.shiina.core.miniapp.PageValues
import java.text.Normalizer

/**
 * One shared written form for numbers, used by memory verification and skill
 * redaction: fullwidth forms become halfwidth, spaces, hyphens, dots and commas
 * between digits are dropped ("138 0013 8000" and "1,234" both become one run
 * of digits). Decimal digits in any language are first normalized to ASCII, so
 * Arabic-script, Persian-script and Latin digits count as the same value.
 */
internal object NumberText {
    private val SEPARATED = Regex("\\d(?:[\\s\\-.,]*\\d)+")
    private const val MIN_SEPARATED = 3

    /**
     * Miniapp page-value markers (see [PageValues]) do not block numbers: matched on
     * the original characters and replaced inside the marked text, so values handed
     * to the model afterwards stay marked (NFKC leaves those two format chars alone).
     */
    fun collapse(s: String): String {
        val t = asciiDigits(Normalizer.normalize(s, Normalizer.Form.NFKC))
        return PageValues.replace(t, SEPARATED) { m ->
            val digits = m.value.filter(Char::isDigit)
            if (digits.length >= MIN_SEPARATED) digits else m.value
        }
    }

    /** NFKC only handles fullwidth; other decimal digits (Nd, e.g. Arabic-Indic, Persian) must also land on ASCII, or [SEPARATED]'s \d will not recognize them. */
    private fun asciiDigits(s: String): String = buildString(s.length) {
        for (c in s) {
            append(if (Character.getType(c) == Character.DECIMAL_DIGIT_NUMBER.toInt()) '0' + Character.digit(c, 10) else c)
        }
    }
}
