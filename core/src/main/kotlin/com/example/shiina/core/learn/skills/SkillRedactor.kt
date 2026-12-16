package com.example.shiina.core.learn.skills

import com.example.shiina.core.learn.memory.NumberText
import com.example.shiina.core.miniapp.PageValues

/**
 * Remove this run's specific values when distilling a skill: quoted content in the goal and answer, digit runs of 2+, and amounts;
 * when drafting, the screen text quoted by verification and this run's typed text are also treated as specific values. Chinese personal names are not detected -- quotes and the user's review cover those.
 * All text is first normalised (NFKC; separated digits are merged into one run of ASCII digits), and comparison and replacement use the same basis.
 */
object SkillRedactor {
    const val PLACEHOLDER = "<parameter>"

    private val QUOTED = listOf("\u201c", "\u201d", "\u2018", "\u2019", "\"", "'", "\u00ab", "\u00bb")
        .chunked(2).map { (open, close) -> Regex(Regex.escape(open) + "([^" + Regex.escape(close) + "\\n]+)" + Regex.escape(close)) }
    private val AMOUNT = Regex("[¥$]\\s*\\d+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?\\s*(?:yuan|dollars?)")
    private val DIGITS = Regex("\\d{2,}")
    private val ONLY_DIGITS = Regex("\\d+")
    private val PIECE_SPLIT = Regex("[\\s,.:;!?]+")
    /** These header lines of a draft are identifiers and digits in them are not scanned (run id, package name); exempted only inside the header. */
    private val KEEP_LINES = Regex("^(?:name|apps|packages|domains|learned_from|source):")

    /**
     * The comparison key: in the original characters (miniapp page-value markers removed, see [PageValues]), so a quoted value and the copy the model carried away are recognised as the same.
     * Used only to compute keys; text returned by [redact] and [scrubNumbers] (drafting requests handed to the model) keeps markers, and page values are still wrapped as data at the exit.
     */
    fun norm(s: String): String = PageValues.plain(NumberText.collapse(s))

    fun literals(goal: String, criteria: List<String>): Set<String> {
        val out = LinkedHashSet<String>()
        fun quoted(t: String) = QUOTED.forEach { re -> re.findAll(t).forEach { out += it.groupValues[1].trim() } }
        val g = norm(goal)
        quoted(g)
        out += numbers(g)
        criteria.map(::norm).forEach(::quoted)
        return keep(out)
    }

    /**
     * Whole texts (screen text quoted by verification, typed text) together with the digits, amounts inside them, and the pieces obtained by splitting on whitespace and punctuation all count as specific values
     * (a name inside "Wang Xiaoming: see you tomorrow" must be replaced even when it appears alone).
     */
    fun textLiterals(texts: List<String>): Set<String> =
        keep(texts.map(::norm).flatMap { t -> listOf(t.trim()) + numbers(t) + t.split(PIECE_SPLIT) })

    /**
     * Longer ones are replaced first, so a short value does not break a long one apart; pure digits are only replaced as a whole run ("12" does not touch "12306").
     * Found in the original characters and replaced inside marked text ([PageValues.replace]): the placeholder is Shiina's own text, other page values stay marked.
     */
    fun redact(md: String, literals: Set<String>): String {
        var out = NumberText.collapse(md)
        for (lit in keep(literals.map(::norm)).sortedByDescending { it.length }) {
            val re = if (ONLY_DIGITS.matches(lit)) Regex("(?<!\\d)" + lit + "(?!\\d)") else Regex(Regex.escape(lit))
            out = PageValues.replace(out, re, ours = true) { PLACEHOLDER }
        }
        return out
    }

    /**
     * Scan the whole draft once more: any remaining amounts and digit runs of 2+ are replaced (order numbers, phone numbers and prices are mostly this run's values);
     * [keepDigits] are digits intrinsic to app names (in built-in skill names and aliases) and are kept.
     */
    fun scrubNumbers(md: String, keepDigits: Set<String>): String {
        // Recognise lines and find digits in the original characters, replaced inside marked text (see [redact])
        val lines = NumberText.collapse(md).lines()
        val words = lines.map(PageValues::plain)
        val frontEnd = if (words.firstOrNull()?.trimEnd() == "---") (1 until words.size).firstOrNull { words[it].trimEnd() == "---" } ?: -1 else -1
        return lines.mapIndexed { i, line ->
            if (i in 1 until frontEnd && KEEP_LINES.containsMatchIn(words[i])) line
            else PageValues.replace(PageValues.replace(line, AMOUNT, ours = true) { m -> if (m.value.filter(Char::isDigit) in keepDigits) m.value else PLACEHOLDER }, DIGITS, ours = true) { m ->
                if (m.value in keepDigits) m.value else PLACEHOLDER
            }
        }.joinToString("\n")
    }

    private fun numbers(t: String) = AMOUNT.findAll(t).map { it.value.trim() } + DIGITS.findAll(t).map { it.value }

    // Replacing a one-character value would scramble the body; pure digits are exempt
    private fun keep(values: Iterable<String>) =
        values.map { it.trim() }.filter { it.isNotEmpty() && (it.length >= 2 || ONLY_DIGITS.matches(it)) }.toSet()
}
