package com.example.shiina.core.safety.verify

/**
 * Code backstop: after the checker passes, one model-independent rule re-checks
 * the answer against the text evidence. Code only checks what it can check
 * accurately - whether something literally appears - not whether a value
 * belongs to what the answer claims (that is the checker model's job, see the
 * verifier prompt). In the answer body (before "Evidence:"):
 * - quoted original text ("...", '...', except text already in the task) must be
 *   found somewhere in the material;
 *   a quote using one letter for a number the answer itself wrote ("today +N"
 *   for "today +2,271" in the body) talks about the answer's own writing, not
 *   screen text;
 * - numbers with units, currency, percent or magnitude (k/M/B), decimals,
 *   integers of 3+ digits and codes embedded in letters must be found as whole
 *   words somewhere in the material;
 * - dates and times (10/23, 2026-10-23, 14:05) likewise.
 * In "Evidence:" only quotes are checked: every quote must be found in one
 * place in the material (a ... inside a quote splits it into pieces, each of
 * which must be found in the same place);
 * the rest of the evidence text (sources, URLs, read times, counts in prose)
 * is not a fact to check: matching helps locate, not matching does not veto.
 * Integers of at most 2 digits without units are never required, anywhere.
 * Numbers and original text from the task itself count as known.
 * Two more sources count as known, each proving only what it can: a relative
 * day written in the task or evidence ("tomorrow", "Tuesday"), converted by
 * the runtime clock; and the result of an arithmetic expression spelled out in
 * the answer (a op b = c, with a and b matched in evidence), and roundings
 * declared approximate (approx, ~).
 * Before comparing, both sides are normalized: full/half width (NFKC),
 * zero-width characters, ref citations and footnotes, thousands separators,
 * k/M/B magnitude conversion, punctuation and whitespace; both sides are
 * compared line by line, an answer line is never joined with the next line
 * (line-start list numbers are stripped per line), material is never joined
 * into one string; the "Current App:" line is not screen text.
 * Ref-citation boundaries use explicit lookarounds, not \b: Java's \b treats
 * letters as word characters, so the 46 in "@e46shown" would count as a
 * number in the answer.
 */
internal object Grounding {
    private val QUOTED = Regex("“([^”]*)”|\"([^\"]*)\"|‘([^’]*)’")
    private val EVIDENCE = Regex("(?i)(?:evidence|basis|grounding)\\**\\s*:")
    /**
     * A k/M/B suffix after a number is a magnitude (only whitespace may intervene,
     * apps often render "15 k followers"; punctuation in between breaks it).
     * Line-start and quote-start ordinals ("5 Spirited Away") are stripped by
     * [ORDINAL] first.
     */
    private val NUMBER = Regex("(?<!\\d)(?<!\\d[.,])\\d+(?:[.,]\\d+)*(?!\\d)([ \\t]*(?:[kKmMbB](?![A-Za-z0-9])))?")
    private val THOUSANDS = Regex("^\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?$")
    private val DIGITS = Regex("\\d+")
    /** Words directly after a number that mark it as a quantity (an ordinal is never followed by them): units and magnitudes. */
    private const val UNIT_WORDS = "kilometers?|kilometres?|km|centimeters?|centimetres?|cm|millimeters?|millimetres?|mm|kilograms?|kg|grams?|g|pounds?|tons?|t|yuan|dollars?|euros?|yen|hours?|hrs?|h|minutes?|mins?|min|seconds?|secs?|milliseconds?|ms|years?|months?|weeks?|days?|people|items?|times?|degrees?|[A-Za-z%℃°]"

    /** Ordinals are not numbers to check: item/step N, the first N items, Top N, No. N, #N, and line-start list numbers (1. 2. 3.)). "Class of 2026" is a value, not an ordinal. */
    private val ORDINAL = Regex(
        "(?i:(?:item|step|page|place|name|row|section|chapter|round|question)[ \\t]*\\d+)|\\d+(?:st|nd|rd|th)[ \\t]*(?=(?:[A-Za-z]))|(?i:top)[ \\t]*\\d+|(?i:no)\\.[ \\t]*\\d+|#\\d+" +
            "|(?m)^[ \\t]*\\d+[ \\t]*[.](?!\\d)|(?m)^[ \\t]*\\(?\\d{1,3}\\)" +
            // A line-start or quote-start number followed by a space and then a name ("5 Spirited Away") is not a value
            "|(?m)(?:^|(?<=[“\"‘]))[ \\t]*\\d{1,3}[ \\t]*[.](?!\\d)|(?m)(?:^|(?<=[“\"‘]))[ \\t]*\\d{1,3}[ \\t]+(?=\\p{L})(?!$UNIT_WORDS)",
    )
    /** Dates and times; dot-separated forms only count as year.month.day triples, so 1561.5 is not mistaken for a date. */
    private val DATE = Regex(
        "(?<!\\d)(?:\\d{4}\\s*[-/]\\s*\\d{1,2}(?:\\s*[-/]\\s*\\d{1,2})?|\\d{4}\\.\\d{1,2}\\.\\d{1,2}" +
            "|\\d{1,2}\\s*[-/]\\s*\\d{1,2}|\\d{1,2}\\s*:\\s*\\d{2}(?:\\s*:\\s*\\d{2})?)(?!\\d)",
    )
    /** A unit right after a number marking it as a quantity value (counting words like "items" do not count: the answer counted those itself). */
    private val UNIT_AFTER = Regex(
        "(?i)^\\s*(?:%|‰|yuan|dollars?|euros?|yen|pounds?|℃|°|degrees?|kilometers?|kilometres?|km|meters?|metres?|m|centimeters?|centimetres?|cm|millimeters?|millimetres?|mm|kilograms?|kg|grams?|g|tons?|t|hours?|hrs?|h|minutes?|mins?|seconds?|secs?|milliseconds?|ms|years?|months?|weeks?|days?|" +
            "(?:km|cm|mm|kg|mAh|GB|MB|KB|TB|Hz|ms|[kKwWmgGM])(?![A-Za-z]))",
    )
    private val CURRENCY_BEFORE = Regex("[¥$€£]\\s*$")
    private val ZERO_WIDTH = Regex("[\\u200B\\u200C\\u200D\\uFEFF\\u2060]")
    /** Emphasis and code markers in the answer (**bold**, __bold__, ~~strike~~, `code`) are formatting, not content; a single * may be a multiply sign, left alone. */
    private val MARKUP = Regex("\\*\\*|__|~~|`")
    private val FRAGMENT_BREAK = Regex("[^\\p{L}]+")
    private val PIECE_BREAK = Regex("[^\\p{L}\\p{N}]+")
    /**
     * Citation forms from different models: element refs (@e16, @v2, possibly
     * parenthesized) and bracket footnotes ([1], [^2]).
     * Not answer content; removed before comparing. Boundaries use lookarounds:
     * "@e46shown" (letters right after) is still recognized.
     */
    private val REF_CITATION = Regex(
        "[(\\[]\\s*@[ev]\\d+(?:\\s*[,]\\s*@[ev]\\d+)*\\s*[)\\]]|(?<![A-Za-z0-9_])@[ev]\\d+(?!\\d)",
    )
    private val FOOTNOTE = Regex("\\[\\^?\\d{1,3}]")
    /** A ref glued straight after a number+magnitude ("15.61M@e47"): the letter before @ blocks the bare-ref lookbehind. */
    private val REF_AFTER_NUMBER = Regex("(?<=\\d[kKmMbB])@[ev]\\d+(?!\\d)")
    private val MAGNITUDE = mapOf("k" to 3, "K" to 3, "M" to 6, "B" to 9)
    const val APP_HEADER = "Current App:"
    /** Evidence text fragments shorter than this could coincidentally match any screen ("on screen", "Settings") and do not count. */
    private const val MIN_FRAGMENT = 4
    /** Minimum characters for a screen line appearing in the evidence to count. */
    private const val MIN_LINE_IN_BASIS = 2

    private data class Num(val value: String, val magnitude: String) {
        /** Value after magnitude conversion (5.3k equals 53000); null when not computable. */
        val scaled: String? = value.toBigDecimalOrNull()?.let { v ->
            (MAGNITUDE[magnitude]?.let { v.movePointRight(it) } ?: v).stripTrailingZeros().toPlainString()
        }
        fun matches(screen: Num) = (value == screen.value && magnitude == screen.magnitude) ||
            (scaled != null && scaled == screen.scaled)
    }

    /** [Token]: a code embedded in letters (G7541, a3f899c), compared as one whole word, not as a number. [Quote] includes evidence quotes. */
    enum class Kind { Quote, Number, Date, Token }

    /** One concrete fact from the answer. Numbers and dates are values that can be written as text; only a digit-free quote can exist only on screen (e.g. a selected radio state). */
    data class Claim(val kind: Kind, val text: String) {
        val visualOnly: Boolean get() = kind == Kind.Quote && text.none(Char::isDigit)
    }

    /**
     * The backstop result. [unmatched] are facts found in no evidence source;
     * [anchored] means at least one fact, or one place in the evidence, matched.
     * [found]: true when matched, false when not, null when the answer has
     * nothing checkable (or only numbers matched, with no quote or evidence anchor).
     * [items] is the number of evidence-backed items in the answer (used by the
     * evaluation's answer_grounded, see [check]).
     */
    class Result(
        val found: Boolean?, val claims: List<Claim>, val unmatched: List<Claim>, val anchored: Boolean, val located: Boolean = false, val items: Int = 0,
    )

    /** After NFKC, ... is already "...". */
    private const val CUT = "..."
    /** The text right before a "..." in the answer (at least a few characters to compare). */
    private val BEFORE_CUT = Regex("([^\\n.\"“”‘’]{2,20})\\.\\.\\.")

    private fun isCut(line: String) = line.trimEnd().endsWith(CUT)

    /**
     * Whether the answer is built on truncated text: the text right before a
     * "..." in the answer, and quoted originals (edge "..." removed), appear on
     * screen only in truncated lines, running right up to the cut. Truncated
     * text is only part of a value and cannot verify a whole value.
     * Only screen truncation counts: the answer itself eliding a quote's second
     * half with "..." while the screen line is complete is not truncation.
     */
    fun builtOnTruncated(answer: String, screens: List<String>): Boolean {
        val a = canon(answer)
        val raw = screens.flatMap { canon(it).lines() }.filter { it.isNotBlank() && !it.startsWith(APP_HEADER) }
        fun onlyOnCutLines(piece: String): Boolean {
            val p = norm(piece)
            if (p.length < 2) return false
            val hits = raw.filter { p in norm(it) }
            return hits.isNotEmpty() && hits.all { l -> isCut(l) && norm(l.trimEnd().removeSuffix(CUT)).endsWith(p) }
        }
        // A quote starting with ... (the screen line's first half was cut off): this text appears only in lines starting with ...
        fun onlyOnHeadCutLines(piece: String): Boolean {
            val p = norm(piece)
            if (p.length < 2) return false
            val hits = raw.filter { p in norm(it) }
            return hits.isNotEmpty() && hits.all { l -> l.trimStart().startsWith(CUT) && norm(l.trimStart().removePrefix(CUT)).startsWith(p) }
        }
        val quoted = quotes(a).map(String::trim)
        if (quoted.any { q -> q.endsWith(CUT) && onlyOnCutLines(q.removeSuffix(CUT)) }) return true
        if (quoted.any { q -> q.startsWith(CUT) && onlyOnHeadCutLines(q.removePrefix(CUT).removeSuffix(CUT)) }) return true
        if (quoted.any(::onlyOnCutLines)) return true
        // Text right before ... may be preceded by the answer's own words ("requires Kotlin + Jetpack..."): compare the longest tail that occurs on screen
        return BEFORE_CUT.findAll(a).any { m ->
            val cap = m.groupValues[1]
            val tail = cap.indices.map { cap.substring(it) }.firstOrNull { t -> norm(t).length >= 2 && raw.any { norm(t) in norm(it) } }
            tail != null && onlyOnCutLines(tail)
        }
    }

    /** Removes ref citations and footnotes (not answer content). */
    fun stripRefs(s: String): String = s.replace(REF_CITATION, " ").replace(REF_AFTER_NUMBER, " ").replace(FOOTNOTE, " ")

    /** Removes zero-width characters and markup (**bold**, `code` and the like), leaving what the reader sees. */
    fun plain(s: String): String = s.replace(ZERO_WIDTH, "").replace(MARKUP, "")

    /** Normalizes both sides before comparing: full/half width (NFKC), zero-width characters, markup, ref citations and footnotes. */
    private fun canon(s: String): String = stripRefs(plain(java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC)))

    private fun norm(s: String) = s.filter { it.isLetterOrDigit() }

    // Empty quotes ("" in JSON) have no checkable original text: skip them so the whole task is not derailed
    private fun quotes(s: String) = QUOTED.findAll(s).mapNotNull { m -> m.groupValues.drop(1).firstOrNull { it.isNotEmpty() } }.toList()

    private fun num(m: MatchResult): Num {
        val raw = m.value.substring(0, m.value.length - m.groupValues[1].length)
        return Num(if (THOUSANDS.matches(raw)) raw.replace(",", "") else raw, m.groupValues[1].trim())
    }

    private fun numbers(s: String): List<Num> = NUMBER.findAll(s).map(::num).toList()

    /**
     * Numbers in [s] that count as facts: those with a magnitude, unit or
     * currency symbol, decimals, and integers of 3+ digits.
     * Unit-less integers of at most 2 digits are counts, ordinals and ranks; they do not count.
     */
    private fun valueNumbers(s: String, known: Set<String>): List<Num> = NUMBER.findAll(s).mapNotNull { m ->
        val n = num(m)
        if (n.scaled != null && n.scaled in known) return@mapNotNull null
        val after = s.substring(m.range.last + 1, minOf(s.length, m.range.last + 9))
        val unit = n.magnitude.isNotEmpty() || UNIT_AFTER.containsMatchIn(after) || CURRENCY_BEFORE.containsMatchIn(s.substring(0, m.range.first))
        val decimal = '.' in n.value
        val long = n.value.substringBefore('.').substringBefore(',').length >= 3
        n.takeIf { unit || decimal || long }
    }.toList()

    private fun components(s: String) = DIGITS.findAll(s).map { it.value.trimStart('0').ifEmpty { "0" } }.toList()

    private fun Char.isAsciiLetter() = this in 'a'..'z' || this in 'A'..'Z'
    private fun Char.isAsciiAlnum() = isAsciiLetter() || this in '0'..'9'

    /**
     * Whether the number in screen text [s] from [start] to [end] (exclusive) is
     * a whole word: the preceding char must not be a letter or digit; when
     * letters follow immediately, they must be one letter run ending there (a
     * unit, e.g. 128GB), never followed by more digits. Digits inside hashes, URL
     * codes and ids like a3f899c are not screen numbers.
     * Decimal points and thousands separators inside the number do not matter.
     */
    private fun wholeToken(s: String, start: Int, end: Int): Boolean {
        if (s.getOrNull(start - 1)?.isAsciiAlnum() == true) return false
        var i = end
        while (i < s.length && s[i].isAsciiLetter()) i++
        return i == end || i == s.length || s[i] !in '0'..'9'
    }

    /**
     * Which lines of [text] (by line number) matched facts from the answer:
     * when showing excerpts to the checker model these lines are always kept
     * ([EvidenceLedger.excerpt]). Not a checking rule.
     */
    fun hitLines(goal: String, answer: String, text: String, today: java.time.LocalDate? = null): Set<Int> {
        val r = check(goal, answer, listOf(text), today)
        val ok = r.claims.filter { it !in r.unmatched }
        if (ok.isEmpty()) return emptySet()
        val pieces = ok.filter { it.kind == Kind.Quote }.flatMap { q -> q.text.split(CUT).flatMap { it.split(PIECE_BREAK) } }.map(::norm).filter { it.length >= 2 }
        val raw = canon(text).lines()
        return raw.indices.filter { i ->
            val l = raw[i]
            if (l.isBlank() || l.startsWith(APP_HEADER)) return@filter false
            val line = lines(listOf(l)).single()
            pieces.any { it in line.text } || ok.any { c ->
                when (c.kind) {
                    Kind.Quote -> false
                    Kind.Number -> numbers(c.text).firstOrNull()?.let { n -> line.nums.any(n::matches) } == true
                    Kind.Date -> components(c.text).let { v -> v.isNotEmpty() && line.digits.windowed(v.size).any { it == v } } ||
                        components(c.text).drop(1).let { v -> v.size == 2 && line.digits.windowed(2).any { it == v } }
                    Kind.Token -> c.text.lowercase() in line.tokens
                }
            }
        }.toSet()
    }

    /** Whole numbers in a screen line (see [wholeToken]). */
    private fun screenNumbers(s: String): List<Num> = NUMBER.findAll(s).mapNotNull { m ->
        val n = num(m)
        n.takeIf { wholeToken(s, m.range.first, m.range.first + m.value.length - m.groupValues[1].length) }
    }.toList()

    /** Whole digit runs in a screen line (for dates). */
    private fun screenComponents(s: String) = DIGITS.findAll(s).filter { wholeToken(s, it.range.first, it.range.last + 1) }
        .map { it.value.trimStart('0').ifEmpty { "0" } }.toList()

    private class Line(val text: String, val nums: List<Num>, val digits: List<String>, val tokens: Set<String>)

    private val ALNUM_RUN = Regex("[A-Za-z0-9]+")

    /** Letter-digit runs in a line (for code comparison, case-insensitive). */
    private fun alnumRuns(s: String) = ALNUM_RUN.findAll(s).map { it.value.lowercase() }.toSet()

    /**
     * Codes embedded in letters in [s] (numbers that are not whole words, see
     * [wholeToken]), and the text with them blanked to equal-length spaces:
     * a code is checked as one whole value; digits inside it no longer count as numbers.
     */
    private fun idTokens(s: String): Pair<List<String>, String> {
        val ids = NUMBER.findAll(s).filterNot { m -> wholeToken(s, m.range.first, m.range.first + m.value.length - m.groupValues[1].length) }
            .mapNotNull { m ->
                var a = m.range.first
                var b = m.range.last + 1
                while (a > 0 && s[a - 1].isAsciiAlnum()) a--
                while (b < s.length && s[b].isAsciiAlnum()) b++
                a until b
            }.distinct().toList()
        var t = s
        ids.forEach { r -> t = t.replaceRange(r, " ".repeat(r.last - r.first + 1)) }
        return ids.map { s.substring(it) } to t
    }

    private fun lines(screens: List<String>) = screens.flatMap { canon(it).lines() }
        .filter { it.isNotBlank() && !it.startsWith(APP_HEADER) }.map { Line(norm(it), screenNumbers(it), screenComponents(it), alnumRuns(it)) }

    /** At least one line of the quote (possibly spanning lines) is found in some screen line. */
    fun quoteInReads(quote: String, screens: List<String>): Boolean {
        val ls = lines(screens)
        return canon(quote).lines().map(::norm).filter { it.length >= 2 }.any { q -> ls.any { q in it.text } }
    }

    /** True when matched, false when not, null when the answer has nothing checkable. */
    fun found(goal: String, answer: String, screens: List<String>): Boolean? = check(goal, answer, screens).found

    /** Relative days: today, tomorrow, yesterday, and weekday names (Mon, Tuesday, ...). */
    private val RELATIVE_DAY = Regex("today|tomorrow|yesterday|monday|tuesday|wednesday|thursday|friday|saturday|sunday|\\bmon\\b|\\btue\\b|\\bwed\\b|\\bthu\\b|\\bfri\\b|\\bsat\\b|\\bsun\\b", RegexOption.IGNORE_CASE)
    /** Range when converting a weekday name to concrete dates: yesterday through a week ahead. */
    private const val WEEK_AHEAD = 7L

    /** Dates [word] converts to under [today] (a weekday name can match two days yesterday-to-next-week). */
    private fun resolve(word: MatchResult, today: java.time.LocalDate): List<java.time.LocalDate> = when (word.value.lowercase()) {
        "today" -> listOf(today)
        "tomorrow" -> listOf(today.plusDays(1))
        "yesterday" -> listOf(today.minusDays(1))
        else -> {
            val dowNum = mapOf("mon" to 1, "tue" to 2, "wed" to 3, "thu" to 4, "fri" to 5, "sat" to 6, "sun" to 7)[word.value.lowercase().take(3)]
                ?: return emptyList()
            val dow = java.time.DayOfWeek.of(dowNum)
            (-1L..WEEK_AHEAD).map(today::plusDays).filter { it.dayOfWeek == dow }
        }
    }

    /** Year, month and day of a date form; null for year-month only, or a time. */
    private fun dateParts(d: String): Triple<Int?, Int, Int>? {
        if (':' in d) return null
        val c = DIGITS.findAll(d).map { it.value.toInt() }.toList()
        return when {
            c.size == 3 && c[0] >= 1000 -> Triple(c[0], c[1], c[2])
            c.size == 2 && !Regex("^\\d{4}").containsMatchIn(d.trim()) -> Triple(null, c[0], c[1])
            else -> null
        }
    }

    /**
     * Dates the runtime clock can vouch for: when the task or a line of evidence
     * says "tomorrow"/"Tuesday" and the like, the day that converts to under
     * [today]; a concrete date in the answer body (outside quotes and
     * "Evidence:") is vouched for by the clock. A relative phrase appearing only
     * in the answer proves nothing; times, dates in quotes, and dates in the
     * evidence (which the answer says were read from the page) are never
     * vouched for by the clock.
     */
    private fun clockDates(body: String, basis: String, said: List<String>, today: java.time.LocalDate?): Set<String> {
        today ?: return emptySet()
        val meant = said.flatMap { t -> RELATIVE_DAY.findAll(t).flatMap { resolve(it, today) }.toList() }.toSet()
        if (meant.isEmpty()) return emptySet()
        val plain = QUOTED.replace(body) { " ".repeat(it.value.length) }
        val quotedOrRead = quotes(body).joinToString("\n") + "\n" + basis
        return plain.lines().flatMap { DATE.findAll(it).toList() }.mapNotNull { m ->
            val text = m.value.trim()
            val (y, mo, d) = dateParts(text) ?: return@mapNotNull null
            if (DATE.findAll(quotedOrRead).any { it.value.trim() == text }) return@mapNotNull null
            text.takeIf { meant.any { it.monthValue == mo && it.dayOfMonth == d && (y == null || it.year == y) } }
        }.toSet()
    }

    private const val NUM_TOKEN = "(\\d+(?:,\\d{3})*(?:\\.\\d+)?)"
    /** One operand: optional currency symbol, a following unit (letters, ℃, °, %), and a parenthesized source ("399 (product page)"). */
    private const val OPERAND = "([¥$€£]?)\\s*$NUM_TOKEN\\s*([\\p{L}℃°%]{0,4})\\s*(?:[(][^()\\n]{1,20}[)])?\\s*"
    /**
     * A one-step calculation spelled out in the answer: a op b = c (or ≈ c, = approx c);
     * operators are + - − × * ÷ /. With % after c, ÷ and / results compare as percents.
     */
    private val EXPRESSION = Regex(
        OPERAND + "([+\\-−×*÷/])\\s*" + OPERAND + "(=|≈)\\s*(approx\\.?|about|around|~|≈)?\\s*([¥$€£]?)\\s*$NUM_TOKEN(\\s*%)?\\s*([\\p{L}℃°]{0,4})",
    )

    /** A standard unit: its dimension and factor to the base unit. */
    private class Unit(val dimension: String, val factor: java.math.BigDecimal)

    /**
     * Standard-unit synonyms and conversions (a closed table, no other guessing):
     * kilometers/km, meters/m, yuan/cny/rmb/¥, grams/g, kilograms/kg,
     * hours/h, minutes/min, percent/%. Longest forms are matched first.
     */
    private val UNITS: List<Pair<String, Unit>> = listOf(
        "kilometers" to Unit("length", java.math.BigDecimal(1000)), "kilometer" to Unit("length", java.math.BigDecimal(1000)), "km" to Unit("length", java.math.BigDecimal(1000)),
        "meters" to Unit("length", java.math.BigDecimal.ONE), "meter" to Unit("length", java.math.BigDecimal.ONE), "m" to Unit("length", java.math.BigDecimal.ONE),
        "yuan" to Unit("cny", java.math.BigDecimal.ONE), "cny" to Unit("cny", java.math.BigDecimal.ONE), "rmb" to Unit("cny", java.math.BigDecimal.ONE), "¥" to Unit("cny", java.math.BigDecimal.ONE),
        "kilograms" to Unit("mass", java.math.BigDecimal(1000)), "kilogram" to Unit("mass", java.math.BigDecimal(1000)), "kg" to Unit("mass", java.math.BigDecimal(1000)),
        "grams" to Unit("mass", java.math.BigDecimal.ONE), "gram" to Unit("mass", java.math.BigDecimal.ONE), "g" to Unit("mass", java.math.BigDecimal.ONE),
        "hours" to Unit("time", java.math.BigDecimal(3600)), "hour" to Unit("time", java.math.BigDecimal(3600)), "h" to Unit("time", java.math.BigDecimal(3600)),
        "minutes" to Unit("time", java.math.BigDecimal(60)), "minute" to Unit("time", java.math.BigDecimal(60)), "min" to Unit("time", java.math.BigDecimal(60)),
        "percent" to Unit("percent", java.math.BigDecimal.ONE), "%" to Unit("percent", java.math.BigDecimal.ONE),
    ).sortedByDescending { it.first.length }

    /** Standard unit recognized from the currency symbol and the text after a number; null when unrecognized (counts as no unit written). */
    private fun unitOf(before: String, after: String): Unit? =
        UNITS.firstOrNull { (k, _) -> before == k }?.second ?: UNITS.firstOrNull { (k, _) -> after.startsWith(k, ignoreCase = k.all { it.isAsciiLetter() }) && !after.drop(k.length).take(1).any { it.isAsciiLetter() } }?.second

    /** An arithmetic operand's unit: table entries use standard units; units not in the table (dollar sign, miles, ...) each form their own dimension, comparable only with themselves. */
    private fun operandUnit(before: String, after: String): Unit? =
        unitOf(before, after) ?: (before + after.trim()).takeIf { it.isNotBlank() }?.let { Unit("other:" + it.lowercase(), java.math.BigDecimal.ONE) }
    /** A marker right before a number declaring it approximate. */
    private val APPROX_BEFORE = Regex("(?:approx\\.?|about|around|~|≈)\\s*[¥$€£]?\\s*$", RegexOption.IGNORE_CASE)

    /**
     * [x] is [d] rounded: when not approximate, only rounding at the last written
     * digit of [x] counts (integers must be equal, decimals by their places);
     * when declared approximate (approx, ~), trailing zeros also count as
     * precision (900 rounded to the hundreds), and relative error must not
     * exceed [MAX_ROUND_ERROR].
     */
    private fun roundsTo(x: java.math.BigDecimal, d: java.math.BigDecimal, approx: Boolean): Boolean {
        val diff = (x - d).abs()
        if (diff.signum() == 0) return true
        val power = when {
            x.scale() > 0 -> -x.scale()
            approx -> minOf(-x.stripTrailingZeros().scale(), MAX_ROUND_POWER).coerceAtLeast(0)
            else -> 0
        }
        val half = java.math.BigDecimal.ONE.scaleByPowerOfTen(power).divide(java.math.BigDecimal(2))
        if (diff > half) return false
        return !approx || (d.signum() != 0 && diff.divide(d.abs(), java.math.MathContext.DECIMAL64) <= MAX_ROUND_ERROR)
    }

    private const val MAX_ROUND_POWER = 6
    private val MAX_ROUND_ERROR = java.math.BigDecimal("0.05")
    private val HUNDRED = java.math.BigDecimal(100)

    private fun plainValue(s: String) = s.replace(",", "").toBigDecimalOrNull()

    /**
     * The result, as written, of an expression spelled out in the answer whose
     * two operands both match in the evidence ("6363−5464=899").
     * [grounded] judges whether a number matches in the evidence (excluding
     * numbers from the task itself).
     */
    private fun computed(body: String, grounded: (String) -> Boolean): Set<String> = body.lines().flatMap { EXPRESSION.findAll(it).toList() }.mapNotNull { m ->
        val g = m.groupValues
        val (aCur, aRaw, aUnit, op) = listOf(g[1], g[2], g[3], g[4])
        val (bCur, bRaw, bUnit, eq) = listOf(g[5], g[6], g[7], g[8])
        val (approxWord, cCur, cRaw, pct) = listOf(g[9], g[10], g[11], g[12])
        val cUnitText = g[13]
        if (!grounded(aRaw) || !grounded(bRaw)) return@mapNotNull null
        var a = plainValue(aRaw) ?: return@mapNotNull null
        var b = plainValue(bRaw) ?: return@mapNotNull null
        var c = plainValue(cRaw) ?: return@mapNotNull null
        val mc = java.math.MathContext.DECIMAL64
        // Addition/subtraction need one dimension: written units convert by standard units (kilometers and km are one thing; kilometers and meters differ 1000x); mixed-dimension expressions do not count
        if (op in setOf("+", "-", "−")) {
            val ua = operandUnit(aCur, aUnit)
            val ub = operandUnit(bCur, bUnit)
            val uc = unitOf(cCur, if (pct.isNotBlank()) "%" else cUnitText)
            val units = listOfNotNull(ua, ub, uc)
            if (units.map { it.dimension }.distinct().size > 1) return@mapNotNull null
            val base = ua ?: ub ?: uc
            if (base != null) {
                a = a * (ua ?: base).factor; b = b * (ub ?: base).factor
                c = c * (uc ?: ua ?: base).factor
            }
        }
        val r = when (op) {
            "+" -> a + b
            "-", "−" -> a - b
            "×", "*" -> a * b
            else -> if (b.signum() == 0) return@mapNotNull null else a.divide(b, mc)
        }
        val result = if (pct.isNotBlank() && (op == "÷" || op == "/")) r * HUNDRED else r
        val approx = eq == "≈" || approxWord.isNotEmpty()
        cRaw.replace(",", "").takeIf { roundsTo(c, result, approx) }
    }.toSet()

    /** One letter in a quote standing for a number (the N in "today +N"). */
    private val PLACEHOLDER = Regex("(?<![A-Za-z])[A-Za-z](?![A-Za-z])")

    /**
     * Quote [q] talks about the answer's own writing: it has a letter standing
     * for a number, and with the letter replaced by a number it is exactly a
     * passage written in the answer body (outside quotes) ("today +N" for "today +2,271").
     */
    private fun template(q: String, plain: String): Boolean {
        if (!PLACEHOLDER.containsMatchIn(q)) return false
        val pattern = q.trim().split(Regex("\\s+")).joinToString("\\s*") { w ->
            PLACEHOLDER.split(w).joinToString("\\d+(?:[.,]\\d+)*") { Regex.escape(it) }
        }
        return Regex(pattern).containsMatchIn(plain)
    }

    private val EMPHASIS = Regex("\\*\\*|__|`")
    /** Line-start list marks (1. 2. 3) (1) circled-number - * bullet). */
    private val LIST_MARK = Regex("^[ \\t]*(?:\\(?\\d{1,3}[.):]|\\(\\d{1,3}\\)|[①-⑳①-⑳]|[-*•·])[ \\t]*")
    /** The value of a "label: value" list item. */
    private val LABEL_VALUE = Regex("^[^:]{1,12}:\\s*(.+)$")
    /** Minimum characters for an item (single words and punctuation occur on every screen and cannot pad the count). */
    private const val MIN_ITEM = 2

    fun check(goal: String, answer: String, screens: List<String>, today: java.time.LocalDate? = null): Result {
        val a = canon(answer)
        val entries = screens.map { lines(listOf(it)) }
        val ls = entries.flatten()
        val g = canon(goal)
        val goalNums = numbers(g).map { it.value }.toSet()
        // Task numbers are compared by value (1000.0 and 1000 are the same number)
        val goalValues = numbers(g).mapNotNull { it.scaled }.toSet()
        val goalText = norm(g)
        val at = EVIDENCE.find(a)
        val basis = at?.let { a.substring(it.range.last + 1) }.orEmpty()
        val body = at?.let { a.substring(0, it.range.first) } ?: a

        fun numOnScreen(n: Num) = ls.any { l -> l.nums.any(n::matches) }
        /** [q] in these [where] lines: the whole text on one line, or each punctuation/whitespace-separated piece on some line (numbers inside compared as whole numbers). */
        fun textIn(q: String, where: List<Line>): Boolean {
            // Case-insensitive here only: English screen text and quotes differ in sentence case ("Reads 53,000" vs "53,000 reads"); goal-text exclusion elsewhere stays case-sensitive
            val t = norm(q).lowercase(java.util.Locale.ROOT)
            if (t.isEmpty() || where.any { t in it.text.lowercase(java.util.Locale.ROOT) }) return true
            val pieces = q.split(PIECE_BREAK).map { norm(it).lowercase(java.util.Locale.ROOT) }.filter(String::isNotEmpty)
            // Line-start ordinals ("5 Spirited Away") and digits embedded in letters (AQ3A) are not numbers; they are not compared
            return pieces.size > 1 && pieces.all { p -> where.any { p in it.text.lowercase(java.util.Locale.ROOT) } } &&
                screenNumbers(ORDINAL.replace(q.trim(), " ")).all { n -> where.any { l -> l.nums.any(n::matches) } }
        }
        /** The quote in one place in the material: the pieces split by ... each match, in the same place. */
        fun quoteFound(q: String): Boolean {
            val parts = q.split(CUT).filter { norm(it).isNotEmpty() }.ifEmpty { listOf(q) }
            return entries.any { e -> parts.all { textIn(it, e) } }
        }
        fun dateOnScreen(d: String): Boolean {
            val c = components(d)
            val variants = listOfNotNull(c, c.takeIf { it.size == 3 && it[0].length == 4 }?.drop(1))
            return variants.any { v -> ls.any { l -> l.digits.windowed(v.size).any { it == v } } }
        }

        // Values are taken line by line: an answer line is never joined with the next, and line-start list numbers are stripped per line
        fun values(line: String): List<Claim> {
            val dates = DATE.findAll(line).map { it.value }.filter { d -> components(d).any { it !in goalNums } }.toList()
            val (ids, plain) = idTokens(ORDINAL.replace(DATE.replace(line, " "), " "))
            return dates.map { Claim(Kind.Date, it.trim()) } + ids.filter { norm(it) !in goalText }.map { Claim(Kind.Token, it) } +
                valueNumbers(plain, goalValues).map { Claim(Kind.Number, it.value + it.magnitude.takeIf { m -> m in MAGNITUDE }.orEmpty()) }
        }
        val plainBody = QUOTED.replace(body, " ")
        val bodyQuotes = quotes(body).filter { norm(it).length >= 2 && norm(it) !in goalText && !template(it, plainBody) }
        val basisQuotes = quotes(basis).filter { norm(it).length >= 2 }
        val bodyLines = body.lines().map { it.replace(EMPHASIS, "") }
        val lineClaims = bodyLines.map(::values)
        val claims = (bodyQuotes.map { Claim(Kind.Quote, it) } + lineClaims.flatten() + basisQuotes.map { Claim(Kind.Quote, it) }).distinct()

        // Every line of the task and evidence that says "tomorrow"/"Tuesday"-style relative days
        val byClock = clockDates(body, basis, listOf(g) + ls.map { it.text }, today)
        fun matched(c: Claim) = when (c.kind) {
            Kind.Quote -> quoteFound(c.text)
            Kind.Number -> numbers(c.text).firstOrNull()?.let(::numOnScreen) ?: false
            Kind.Date -> dateOnScreen(c.text) || c.text in byClock
            Kind.Token -> ls.any { c.text.lowercase() in it.tokens }
        }
        // Numbers matched in the evidence (task numbers excluded: a result computed from task numbers must still be read on screen)
        fun grounded(n: Num) = (n.scaled == null || n.scaled !in goalValues) && numOnScreen(n)
        fun groundedRaw(raw: String) = numbers(raw).firstOrNull()?.let(::grounded) == true
        val known = a.lines().flatMap { numbers(ORDINAL.replace(DATE.replace(it, " "), " ")) }.filter(::grounded).mapNotNull { it.scaled?.toBigDecimalOrNull() }
        // Results of spelled-out expressions, and declared-approximate numbers that round (at the written precision) to a matched number
        val derivedNums = computed(body, ::groundedRaw) + body.lines().flatMap { line ->
            NUMBER.findAll(line).mapNotNull { m ->
                val n = num(m)
                val x = n.scaled?.toBigDecimalOrNull() ?: return@mapNotNull null
                if (!APPROX_BEFORE.containsMatchIn(line.substring(0, m.range.first))) return@mapNotNull null
                (n.value + n.magnitude).takeIf { known.any { roundsTo(x, it, approx = true) } }
            }.toList()
        }
        val unmatched = claims.filterNot { matched(it) || (it.kind == Kind.Number && it.text in derivedNums) }

        // Evidence text outside quotes only helps locate (one match suffices); no match does not veto
        val basisNorm = norm(basis)
        val fragments = QUOTED.replace(basis, " ").split(FRAGMENT_BREAK).map(::norm).filter { it.length >= MIN_FRAGMENT }
        val located = (basisQuotes.isNotEmpty() && basisQuotes.all(::quoteFound)) || fragments.any { f -> ls.any { f.lowercase(java.util.Locale.ROOT) in it.text.lowercase(java.util.Locale.ROOT) } } ||
            ls.any { it.text.length >= MIN_LINE_IN_BASIS && it.text.lowercase(java.util.Locale.ROOT) in basisNorm.lowercase(java.util.Locale.ROOT) }

        val quoteMatched = claims.any { it.kind == Kind.Quote && it !in unmatched }
        val found = when {
            unmatched.isNotEmpty() -> false
            quoteMatched || located -> true
            // No quote matched and no evidence anchor: only numbers matched, and numbers can coincide on screen, so that alone does not count as matched
            else -> null
        }

        // Evidence-backed items: lines of the answer with a matched fact (identical lines count once), plus value-less list items whose whole text is on one line;
        // take the larger of that and the distinct matched-fact count
        val okClaims = claims.filter { it !in unmatched }.toSet()
        val rows = mutableSetOf<String>()
        val bare = mutableSetOf<String>()
        bodyLines.forEachIndexed { i, raw ->
            val key = norm(raw)
            if (key.isEmpty()) return@forEachIndexed
            val inLine = lineClaims[i] + quotes(raw).map { Claim(Kind.Quote, it) }
            if (inLine.any { it in okClaims }) { rows += key; return@forEachIndexed }
            if (inLine.isNotEmpty() || !LIST_MARK.containsMatchIn(raw)) return@forEachIndexed
            val item = raw.replace(LIST_MARK, "").trim().let { t -> LABEL_VALUE.find(t)?.groupValues?.get(1) ?: t }
            if (norm(item).length >= MIN_ITEM && norm(item) !in goalText && textIn(item, ls)) bare += norm(item)
        }
        val okInBody = (bodyQuotes.map { Claim(Kind.Quote, it) } + lineClaims.flatten()).filter { it in okClaims }.toSet()
        val items = maxOf(rows.size, okInBody.size) + bare.size
        return Result(found, claims, unmatched, anchored = located || claims.size > unmatched.size, located = located, items = items)
    }
}
