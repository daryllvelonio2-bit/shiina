package com.example.shiina.core.learn.memory

import com.example.shiina.core.run.record.Redactor
import java.text.Normalizer
import java.time.DateTimeException
import java.time.LocalDate

/**
 * The sensitive-information gate for memory and skill drafts: a hit means do not store.
 * Phone numbers, addresses, birthdays and family appellations are not covered here -- they are facts commonly needed to get things done.
 */
object SensitiveFilter {
    private const val KEYWORDS =
        "(?<![A-Za-z])(?:payment password|password|passcode|passwd|cvv|cvc|verification code|check code|dynamic code|security code|security question|one-time code)(?![A-Za-z])" +
            ""
    // These two short words are common in ordinary English (pinned, hotpot), so they only count when followed by digits
    private const val DIGIT_KEYWORDS = "(?<![A-Za-z])(?:pin|otp)(?![A-Za-z])"
    private const val GAP = "[\\s:=,]{0,4}(?:(?:is|was|are|for|called)\\s+)?"
    private const val OWNER = "\\s*(?:is|was|are)(?:\\s+(?:mine|my|the user's|the user))?\\s*"
    // Quotes wrapped around the gap between a keyword and the secret
    private const val OPEN_QUOTE = "[\"'`]"
    private const val CLOSE_QUOTE = "[\"'`]"
    // Symbols in a password: printable ASCII characters other than letters, digits and quotes (an apostrophe is part of English contractions like don't / can't, so it does not count)
    private const val SYMBOL = "[!#-&(-/:-@\\[-`{-~]"
    /**
     * A run containing symbols that looks like a password: starts with a letter or digit, contains symbols, at least 4 letters/digits in total and at least 1 letter (P@ssw0rd, Abc@1234, my_pass123).
     * Ones not starting with a letter or digit do not count (`$DB_PASSWORD`, `<your-password>` are variables and placeholders); ones with no letter do not count ("password is 12-32 digits").
     * Each requirement uses a lookahead; the body only recognises that first letter or digit.
     */
    private const val SYMBOL_SECRET =
        "(?=(?:$SYMBOL*[A-Za-z0-9]){4})(?=[A-Za-z0-9$SYMBOL]*[A-Za-z])[A-Za-z0-9](?=[A-Za-z0-9]*$SYMBOL)"

    // Between a keyword and a digit/letter run of 4+ there may only be a very short connector (" is ", ":"), so digits in an ordinary sentence are not misjudged
    private val KEYWORD_RULES = listOf(
        Regex("(?:$KEYWORDS)$GAP[A-Za-z0-9]{4,}", RegexOption.IGNORE_CASE),
        Regex("(?<![A-Za-z0-9])[A-Za-z0-9]{4,}$OWNER(?:$KEYWORDS)", RegexOption.IGNORE_CASE),
        Regex("$DIGIT_KEYWORDS$GAP[0-9]{4,}", RegexOption.IGNORE_CASE),
        Regex("(?<![A-Za-z0-9])[0-9]{4,}$OWNER$DIGIT_KEYWORDS", RegexOption.IGNORE_CASE),
        // Passwords with symbols wrapped in quotes: the two rules above only recognise a continuous alphanumeric run tight against the keyword, and these forms slipped through
        Regex("(?:$KEYWORDS)$GAP$OPEN_QUOTE[A-Za-z0-9]{4,}", RegexOption.IGNORE_CASE),
        Regex("(?<![A-Za-z0-9])[A-Za-z0-9]{4,}$CLOSE_QUOTE$OWNER(?:$KEYWORDS)", RegexOption.IGNORE_CASE),
        Regex("(?:$KEYWORDS)$GAP$OPEN_QUOTE?$SYMBOL_SECRET", RegexOption.IGNORE_CASE),
        Regex("(?<![A-Za-z0-9])(?=(?:$SYMBOL*[A-Za-z0-9]){4})(?=[A-Za-z0-9$SYMBOL]*[A-Za-z])[A-Za-z0-9](?:[A-Za-z0-9]*$SYMBOL)+[A-Za-z0-9$SYMBOL]*$CLOSE_QUOTE?$OWNER(?:$KEYWORDS)", RegexOption.IGNORE_CASE),
    )
    private val ID_NUMBER = Regex("(?<![0-9])[1-9][0-9]{16}[0-9Xx](?![0-9A-Za-z])")
    // A single space or hyphen is allowed between digits (card numbers are commonly written in groups)
    private val CARD_LIKE = Regex("(?<![0-9])[0-9](?:[ -]?[0-9]){12,18}(?![0-9])")
    private val SPACES = Regex("\\s+")
    private val ID_WEIGHTS = intArrayOf(7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2)
    private const val ID_CHECK = "10X98765432"

    /** The matched category name (`api_key` | `id_number` | `card_number` | `password`); null when no hit. */
    fun hit(text: String): String? {
        // Fullwidth digits and letters and compatibility characters are normalised first; the keyword rules then also run on the whitespace-stripped text ("verification code 1 2 3 4")
        val t = Normalizer.normalize(text, Normalizer.Form.NFKC)
        val compact = SPACES.replace(t, "")
        return when {
            Redactor.text(t) != t -> "api_key"
            ID_NUMBER.findAll(t).any { validId(it.value) } -> "id_number"
            CARD_LIKE.findAll(t).any { luhn(it.value.filter(Char::isDigit)) } -> "card_number"
            // A keyword followed only by ordinary words (no secret value attached) is discussion, not a secret: "the password policy meeting" must not hit. Plain-letter runs after a keyword need a digit or a symbol to count as a value.
            KEYWORD_RULES.any { rule -> rule.findAll(t).any { m -> secretLike(m.value, t, m.range) } } -> "password"
            compact != t && KEYWORD_RULES.any { rule -> rule.findAll(compact).any { m -> secretLike(m.value, compact, m.range) } } -> "password"
            else -> null
        }
    }

    /**
     * Whether a keyword-rule match [value] at [range] in [text] carries an attached secret value.
     * A value made only of letters is an ordinary word after the keyword ("password policy"), not a secret;
     * digit- or symbol-bearing runs ("hunter2", "P@ssw0rd") count. Keyword-first matches whose value run
     * is followed by more ordinary words are likewise discussion unless the run itself is secret-like.
     */
    private fun secretLike(value: String, text: String, range: IntRange): Boolean {
        if (value.any { it.isDigit() }) return true
        if (value.any { !it.isLetterOrDigit() && !it.isWhitespace() && it !in ":=" }) return true
        return false
    }

    /** The birth-date segment is a real date, and the final digit satisfies ISO 7064 MOD 11-2. */
    private fun validId(id: String): Boolean {
        val birth = try {
            LocalDate.of(id.substring(6, 10).toInt(), id.substring(10, 12).toInt(), id.substring(12, 14).toInt())
        } catch (e: DateTimeException) {
            return false
        }
        if (birth.year < 1900) return false
        val sum = (0 until 17).sumOf { (id[it] - '0') * ID_WEIGHTS[it] }
        return ID_CHECK[sum % 11] == id[17].uppercaseChar()
    }

    private fun luhn(digits: String): Boolean {
        if (digits.length !in 13..19) return false
        var sum = 0
        digits.reversed().forEachIndexed { i, c ->
            var d = c - '0'
            if (i % 2 == 1) { d *= 2; if (d > 9) d -= 9 }
            sum += d
        }
        return sum % 10 == 0
    }
}
