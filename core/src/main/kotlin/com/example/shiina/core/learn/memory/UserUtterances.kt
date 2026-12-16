package com.example.shiina.core.learn.memory

import java.text.Normalizer

/**
 * What the user personally said: their own words in this task's opening message, interjections and answers to follow-up questions (the attached screen, browser page descriptions, quoted Shiina replies and attachment lines do not count,
 * quotations of what the user themselves said earlier do count), plus notes handed back on takeover; and the user's own words from earlier turns of the same conversation ([addEarlier]).
 * A memory or skill `quote` and its specific values must come from these (compared after unifying fullwidth/halfwidth forms and trimming) -- words from the screen, web pages and tool results do not count.
 */
class UserUtterances {
    private val texts = mutableListOf<String>()
    /** The user's own words from earlier turns of the same conversation: quotable for "remember that address from before"; not in [all], so automatic extraction and task summaries do not collect them again. */
    private val earlier = mutableListOf<String>()
    /** The only quotable cross-turn original: the previous turn in which the user explicitly affirmed the assistant's suggestion/question from the turn before that. */
    private var previousConfirmation: String? = null

    @Synchronized fun add(text: String) {
        if (text.isNotBlank()) texts += text
    }

    @Synchronized fun addEarlier(text: String) {
        if (text.isNotBlank()) earlier += text
    }

    private fun said(): List<String> = texts + earlier

    /** What the user said this turn; automatic extraction also uses only this, so earlier turns and the previous confirmation are not counted as said again this turn. */
    val all: List<String> @Synchronized get() = texts.toList()

    /**
     * Register the only cross-turn exception. [confirmation] is the user's own previous-turn words, [proposal] is the assistant's reply in the turn immediately before it.
     * Both the suggestion/question and the explicit affirmation must be visible in the original text (see [MemoryConfirmations] for the phrasings in each UI language); negations, corrections, plain statements and earlier turns are never registered.
     */
    @Synchronized fun addPreviousConfirmation(confirmation: String, proposal: String, proposalStatus: String) {
        previousConfirmation = null
        if (proposalStatus != "succeeded" && proposalStatus != "unverified") return
        if (!MemoryConfirmations.isProposal(proposal)) return
        val text = confirmation.trim()
        if (text.isEmpty() || MemoryConfirmations.negates(text) || !MemoryConfirmations.confirms(text)) return
        previousConfirmation = text
    }

    /** Cleared at the start of every task: what was said in the previous task does not count for this one, and a cross-turn confirmation must be re-registered from this task's context. */
    @Synchronized fun clear() {
        texts.clear()
        earlier.clear()
        previousConfirmation = null
    }

    /**
     * The specific values in [content] that appear in neither [quote] nor what the user said this turn: values copied from the screen when the model rephrased.
     * A specific value is: quoted content, digits (separated digits are first collapsed into one run of ASCII digits), identifier-like tokens
     * (carrying a digit, an underscore/@, a camelCase join or an all-caps code) and capitalised proper names, and place-like phrases (capitalised
     * words ending in a place suffix such as Street, Road, Park or District, e.g. "Zhangjiang Road" or "Tangchen Garden"). Ordinary lowercase
     * English words are not specifics: third-person rephrasing ("like" -> "likes") must not read as copied values.
     * Only the place phrase itself is taken, so a model adding one more district name does not cause a false rejection.
     * Place names without a recognised suffix are not detected on their own (the documented limitation below).
     * Both sides have "the user('s)" / "my" stripped before comparison, so third-person rephrasing itself does not cause a false rejection.
     *
     * Limitation: unquoted personal names and place names without a recognised suffix are not detected; those rely on the prompt and on the user reviewing the result card.
     */
    @Synchronized fun unsupportedSpecifics(content: String, quote: String): List<String> =
        unsupportedSpecifics(content, quote, said())

    /**
     * Used when editing a memory: as [unsupportedSpecifics], plus values already in [known] (that entry's previous content and keywords) also count --
     * specific values carried over unchanged are not newly added. When told "make that entry more concise" the user will not repeat the address or digits inside it.
     */
    @Synchronized fun unsupportedEditSpecifics(content: String, quote: String, known: List<String>): List<String> =
        unsupportedSpecifics(content, quote, said() + known)

    /** For memory_save, only when the quote itself comes from a registered previous confirmation does that text take part in the specific-value check; otherwise what the user said is used. */
    @Synchronized fun unsupportedMemorySpecifics(content: String, quote: String): List<String> {
        val base = said()
        val sources = if (matches(quote, base)) base else base + listOfNotNull(previousConfirmation)
        return unsupportedSpecifics(content, quote, sources)
    }

    private fun unsupportedSpecifics(content: String, quote: String, sources: List<String>): List<String> {
        val c = comparable(content)
        val said = (sources + quote).map(::comparable)
        val places = PLACE.findAll(c).toList()
        val specifics = QUOTED.findAll(c).map { it.groupValues[1] } + DIGITS.findAll(c).map { it.value } +
            places.map { it.value } + identifierSpecifics(c, places)
        return specifics.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            .filter { v -> said.none { it.contains(v, ignoreCase = true) } }.toList()
    }

    /**
     * Identifier-like and proper-name tokens in [c]: tokens carrying a digit, an underscore/@, a camelCase
     * join or an all-caps code, plus capitalised names. Ordinary lowercase English words are never specifics:
     * third-person rephrasing ("like" -> "likes") and added common words are normal retelling, not copied
     * values. Tokens inside a [PLACE] phrase are covered by that phrase. A capitalised token opening a
     * sentence counts as an ordinary word, unless it is the whole string (e.g. a lone keyword).
     */
    private fun identifierSpecifics(c: String, places: List<MatchResult>): List<String> {
        val tokens = TOKEN.findAll(c).toList()
        return tokens.filterNot { m -> places.any { m.range.first >= it.range.first && m.range.last <= it.range.last } }
            .filter { m ->
                val t = m.value
                val letters = t.filter { it.isLetter() }
                if (letters.isEmpty()) return@filter false
                val camel = t.zipWithNext().any { (a, b) -> a.isLowerCase() && b.isUpperCase() }
                val allCaps = letters.length >= 2 && letters.all { it.isUpperCase() }
                val identifier = (t.any { it.isDigit() }) || camel || allCaps || '_' in t || '@' in t ||
                    ('.' in t && t.any { it.isDigit() || it.isUpperCase() })
                if (identifier) return@filter true
                if (!t.first().isUpperCase() || t.length < 2) return@filter false
                val before = c.substring(0, m.range.first).trim()
                (before.isEmpty() && tokens.size == 1) || (before.isNotEmpty() && before.last() !in ".!?")
            }.map { it.value }
    }

    private fun comparable(s: String) = PERSON.replace(NumberText.collapse(s), "")


    /** A quote shorter than 2 characters does not count: one or two characters can be found in any sentence. Ordinary writes only recognise this turn. */
    @Synchronized fun contains(quote: String): Boolean = matches(quote, said())

    /** When editing/deleting a memory, check the quote's context in the full original wording, e.g. a negation before the quote. */
    @Synchronized internal fun matchingCurrentMessages(quote: String): List<String> =
        matchingMessages(quote, texts).toList()

    /**
     * Which of this turn's sentences the quote falls in, and which of their clauses it covers (split on clause punctuation): one group per sentence; empty when no sentence this turn contains the quote.
     * In "do not remember my address, remember that I like tea", quoting "do not remember my address" covers only the first half -- the "remember" in the second half cannot be lent to it.
     */
    @Synchronized internal fun quotedClauses(quote: String): List<List<String>> {
        val q = norm(quote)
        if (q.length < MIN_QUOTE) return emptyList()
        return said().map(::norm).mapNotNull { m ->
            val hits = generateSequence(m.indexOf(q)) { at -> m.indexOf(q, at + 1) }.takeWhile { it >= 0 }.toList()
            if (hits.isEmpty()) null
            else clauses(m).filter { c -> hits.any { at -> c.first < at + q.length && at <= c.last } }.map { m.substring(it.first, it.last + 1) }
        }
    }

    private fun clauses(m: String): List<IntRange> {
        val out = mutableListOf<IntRange>()
        var start = 0
        for (end in CLAUSE_END.findAll(m)) {
            if (end.range.first > start) out += start until end.range.first
            start = end.range.last + 1
        }
        if (start < m.length) out += start until m.length
        return out
    }

    /** memory_save also recognises a registered previous explicit confirmation; the assistant's own suggestion is never quotable user wording. */
    @Synchronized fun containsMemoryQuote(quote: String): Boolean =
        matches(quote, said() + listOfNotNull(previousConfirmation))

    private fun matches(quote: String, sources: List<String>): Boolean = matchingMessages(quote, sources).any()

    private fun matchingMessages(quote: String, sources: List<String>): Sequence<String> {
        val q = norm(quote)
        if (q.length < MIN_QUOTE) return emptySequence()
        return sources.asSequence().map(::norm).filter { it.contains(q) }
    }

    private fun norm(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC).trim()

    private companion object {
        const val MIN_QUOTE = 2
        // Clause punctuation (including the Arabic comma and question mark); an English full stop only counts when followed by whitespace or the end (the dot in 3.5 or example.com does not)
        val CLAUSE_END = Regex("[,،\u3001\u3002;\uFF1B!?\uFF01\uFF1F؟\n]|\\.(?=\\s|$)")
        val QUOTED = Regex("[\"\']([^\"\'\n]+)[\"\']")
        val DIGITS = Regex("\\d+")
        val TOKEN = Regex("[A-Za-z0-9]+(?:[._@\\-][A-Za-z0-9]+)*")
        val PLACE = Regex("[A-Z][A-Za-z]*(?: [A-Z][A-Za-z]*)* (?:Street|St|Avenue|Ave|Road|Rd|Lane|Alley|Square|Plaza|Park|Gardens|Garden|Building|Tower|Unit|Village|Town|City|County|District|Province|Harbor|Bay)")
        val PERSON = Regex("the user's|the user|user's|user|my|mine", RegexOption.IGNORE_CASE)
    }
}
