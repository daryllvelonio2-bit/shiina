package com.example.shiina.core.agent

import java.lang.Character.UnicodeScript

/**
 * Whether the final answer follows the user's language: count by the writing system (Unicode script) each letter belongs to, not by model or wordlist. Pure function.
 *
 * Scripts group into language families: Han characters and kana are counted together; if kana are plentiful (at least [KANA_SHARE] of the two combined) it counts as Japanese, otherwise as Chinese; Hangul is Korean;
 * Latin, Cyrillic, Arabic and other scripts each form their own family. Digits, punctuation, whitespace and markdown symbols are not letters.
 *
 * Fairness across scripts: Chinese and Japanese do not use spaces to split words, so one Han (kana) character is roughly one word and counts by characters; other scripts that split by spaces count by words
 * (letters of one script joined together count as one word), not by letters, or a single English word would outweigh several Han characters. Latin and Cyrillic words without a lowercase letter
 * (GB, OS, model-number abbreviations) are mostly units and abbreviations, so they do not count.
 *
 * Not counted in an answer: the contents of various quotes (corner-bracket, curly and straight quotes, book-title marks), parenthesized text, backtick code, URLs and angle-bracket tags.
 * These are mostly copied original text or quoted labels that should be kept anyway. Also, when a line (or a cell separated by | or ,) contains only one run of characters from a single language family,
 * and no more than [NAME_UNITS] units, treat it as a name or label (an app name in a list, a cell in a table) and do not count it either: an answer that only lists foreign names will not be judged as having switched language.
 *
 * Judging a language switch requires all of: the user's sentence has at least [MIN_USER_UNITS] units, the remaining answer body has at least [MIN_ANSWER_UNITS] units,
 * the largest family in the answer makes up at least [MISMATCH_SHARE] of it, and it is not the largest family in the user's sentence.
 */
internal object ReplyLanguage {
    const val MIN_USER_UNITS = 3
    const val MIN_ANSWER_UNITS = 20
    const val MISMATCH_SHARE = 0.6
    const val NAME_UNITS = 6
    const val KANA_SHARE = 0.1

    /** Language family; [display] is how it is described to the model. */
    data class Family(val display: String)

    val CHINESE = Family("Chinese")
    val JAPANESE = Family("Japanese")
    val KOREAN = Family("Korean")

    /** The family of the answer [answer] and of the user's sentence [user]. */
    data class Mismatch(val answer: Family, val user: Family)

    /** When the answer body is clearly not in the user's language, return both families; otherwise (or too little text to judge) null. */
    fun mismatch(user: String, answer: String): Mismatch? {
        val u = units(user, skipNames = false)
        val a = units(stripQuoted(answer), skipNames = true)
        val uTotal = u.values.sum()
        val aTotal = a.values.sum()
        if (uTotal < MIN_USER_UNITS || aTotal < MIN_ANSWER_UNITS) return null
        val userFamily = u.maxBy { it.value }.key
        val (answerFamily, count) = a.maxBy { it.value }
        if (count < aTotal * MISMATCH_SHARE || answerFamily == userFamily) return null
        return Mismatch(answerFamily, userFamily)
    }

    /** Units per family in [text] (see class doc); with [skipNames], lines or cells holding only one short run do not count. */
    fun units(text: String, skipNames: Boolean): Map<Family, Int> {
        val cells = text.split(CELL).map { cell -> runsOf(cell).filter { it.units > 0 } }
        val counted = (if (skipNames) cells.filterNot { it.size == 1 && it[0].units <= NAME_UNITS } else cells).flatten()
        val han = counted.filter { it.key == HAN }.sumOf { it.units }
        val kana = counted.filter { it.key == KANA }.sumOf { it.units }
        val cjk = if (kana > 0 && kana >= (han + kana) * KANA_SHARE) JAPANESE else CHINESE
        val out = LinkedHashMap<Family, Int>()
        for (r in counted) {
            val family = when (r.key) {
                HAN, KANA -> cjk
                UnicodeScript.HANGUL.name -> KOREAN
                else -> Family(r.key.lowercase().replaceFirstChar(Char::uppercaseChar) + " script")
            }
            out[family] = (out[family] ?: 0) + r.units
        }
        return out
    }

    /** Remove quoted, parenthesized and backtick-code content from the answer, plus URLs and tags (parentheses may nest; remove inside and out). */
    fun stripQuoted(text: String): String {
        var s = FENCE.replace(text, " ")
        for (r in listOf(INLINE_CODE, URL, TAG, QUOTES)) s = r.replace(s, " ")
        while (true) {
            val next = PARENS.replace(s, " ")
            if (next == s) return s
            s = next
        }
    }

    /** A run of consecutive characters of one script: [key] is the script (Han and kana recorded separately before merging), [units] the unit count. */
    private data class Run(val key: String, var units: Int)

    /**
     * Split a cell into runs: letters of one script separated only by spaces, hyphens, apostrophes, combining marks (or letters belonging to no script) count as one run.
     * Each Han or kana character is one unit; other scripts count one unit per word, and Latin or Cyrillic words without a lowercase letter do not count.
     */
    private fun runsOf(cell: String): List<Run> {
        val out = mutableListOf<Run>()
        var current: Run? = null
        val word = StringBuilder()
        fun endWord() {
            val r = current
            if (word.isNotEmpty() && r != null && countsAsWord(word)) r.units++
            word.clear()
        }
        var i = 0
        while (i < cell.length) {
            val cp = cell.codePointAt(i)
            i += Character.charCount(cp)
            val type = Character.getType(cp)
            if (type == Character.NON_SPACING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt()) continue
            // A letter belonging to no script (such as a long-vowel mark) follows its neighbours and does not count itself
            if (Character.isLetter(cp) && UnicodeScript.of(cp).let { it == UnicodeScript.COMMON || it == UnicodeScript.INHERITED }) continue
            if (Character.isLetter(cp)) {
                val key = keyOf(cp)
                if (current?.key != key) { endWord(); current = Run(key, 0).also { out += it } }
                if (key == HAN || key == KANA) current!!.units++ else word.appendCodePoint(cp)
            } else if (cp == ' '.code || cp == '-'.code || cp == '\''.code || cp == '’'.code) {
                endWord()
            } else {
                endWord()
                current = null
            }
        }
        endWord()
        return out
    }

    private fun countsAsWord(word: CharSequence): Boolean {
        val script = UnicodeScript.of(Character.codePointAt(word, 0))
        if (script != UnicodeScript.LATIN && script != UnicodeScript.CYRILLIC) return true
        return word.codePoints().anyMatch(Character::isLowerCase)
    }

    private fun keyOf(cp: Int): String = when (val s = UnicodeScript.of(cp)) {
        UnicodeScript.HAN -> HAN
        UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA -> KANA
        else -> s.name
    }

    private const val HAN = "HAN"
    private const val KANA = "KANA"

    /** A line, a table cell, or comma-separated parallel items each count as one cell. */
    private val CELL = Regex("[\n|,]")
    private val FENCE = Regex("```[\\s\\S]*?```")
    private val INLINE_CODE = Regex("`[^`\\n]*`")
    private val URL = Regex("(?i)\\b(?:https?://|www\\.)\\S+")
    private val TAG = Regex("<[^<>\\n]*>")
    private val QUOTES = Regex("“[^”\n]*”|\"[^\"\n]*\"")
    /** Match only the innermost parenthesis pair, repeatedly removing until none remain. */
    private val PARENS = Regex("[(][^()\n]*[)]")
}
