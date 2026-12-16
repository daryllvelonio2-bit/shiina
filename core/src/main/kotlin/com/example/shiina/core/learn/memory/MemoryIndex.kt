package com.example.shiina.core.learn.memory

import java.util.Locale
import kotlin.math.ln
import kotlin.math.max

/**
 * Local lexical tokenisation: Han characters contribute adjacent bigrams (a lone Han character stays a single-char token), other scripts (Latin, Cyrillic, Arabic, Korean,
 * scripts with combining marks, etc.) and numbers are tokenised by word and lowercased. Han characters do not go through the word branch, so in mixed text they are not merged into a neighbouring word either.
 * [withUnigrams] additionally yields each Han character on its own (for queries, so a single-character search term like "spicy" can match).
 */
object Tokenize {
    // Han characters are handled by the han branch above; Han is excluded here so mixed text like "use DiDi for a ride" is not taken as one whole word
    private val WORD = Regex("[\\p{L}\\p{M}\\p{N}&&[^\\p{IsHan}]]+")

    fun terms(text: String, withUnigrams: Boolean = false): List<String> {
        val out = mutableListOf<String>()
        val han = StringBuilder()
        fun flushHan() {
            if (han.length == 1) out += han.toString()
            else {
                for (i in 0 until han.length - 1) out += han.substring(i, i + 2)
                if (withUnigrams) han.forEach { out += it.toString() }
            }
            han.clear()
        }
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (isHan(c)) {
                han.append(c); i++; continue
            }
            flushHan()
            val m = WORD.matchAt(text, i)
            if (m != null) { out += m.value.lowercase(Locale.ROOT); i = m.range.last + 1 } else i++
        }
        flushHan()
        return out
    }

    internal fun isHan(c: Char) = Character.UnicodeScript.of(c.code) == Character.UnicodeScript.HAN

    internal fun isUnigram(term: String) = term.length == 1 && isHan(term[0])
}

/**
 * content + keywords build an inverted index, scored with BM25 (k1=1.2, b=0.75; query-term tf counts double).
 * When there are few memories, IDF is smoothed as if there were at least [MIN_CORPUS] entries, otherwise with one or two memories nothing would pass the threshold.
 * [search] returns only "relevant" entries: a keyword matched, or at least two distinct query terms (bigrams/words) hit,
 * or the single term that hit exists only in this entry and is one of its keywords.
 * Single characters only take part in scoring; they do not count towards these three relevance rules.
 * [lookup] is a user-initiated find: anything whose content or keywords contain the query counts, even if the same term appears in several entries.
 */
class MemoryIndex(private val items: List<MemoryItem>) {
    private val docs: List<Map<String, Int>> = items.map { item ->
        val counts = HashMap<String, Int>()
        Tokenize.terms(item.content).forEach { counts.merge(it, 1, Int::plus) }
        // A single-character keyword ("spicy") is itself tokenised into single characters; multi-character keywords are not split further, so single-character noise does not drown out bigram hits
        item.keywords.flatMap { Tokenize.terms(it) }.forEach { counts.merge(it, KEYWORD_TF, Int::plus) }
        counts
    }
    private val lengths = docs.map { d -> d.values.sum() }
    private val keywordTerms: List<Set<String>> = items.map { it.keywords.flatMap { k -> Tokenize.terms(k.lowercase(Locale.ROOT)) }.toSet() }

    /** By score, high to low. */
    fun search(query: String, limit: Int, includePending: Boolean = false): List<Pair<MemoryItem, Double>> =
        rank(query, limit, includePending, literal = false)

    /**
     * User-initiated lookup (the settings-page search box, finding the entry to edit or delete from the user's own words): on top of [search],
     * also return entries whose content or keywords contain the query -- it does not matter if the same term appears in several entries, or this entry does not list it as a keyword.
     * The query is split on whitespace, and every word must match somewhere in the content or in some keyword.
     * Order is by score, high to low; matches that are only textual containment (such as English word-form variants) score 0 and sort last.
     */
    fun lookup(query: String, limit: Int, includePending: Boolean = false): List<Pair<MemoryItem, Double>> =
        rank(query, limit, includePending, literal = true)

    private fun rank(query: String, limit: Int, includePending: Boolean, literal: Boolean): List<Pair<MemoryItem, Double>> {
        val eligible = items.indices.filter { includePending || items[it].status == MemoryStatus.active }
        if (eligible.isEmpty() || limit <= 0) return emptyList()
        val q = query.lowercase(Locale.ROOT)
        val words = if (literal) q.split(SPACE).filter { it.isNotEmpty() }.distinct() else emptyList()
        val terms = Tokenize.terms(q, withUnigrams = true).distinct().filter { it !in STOP_TERMS }
        if (words.isEmpty() && terms.isEmpty()) return emptyList()
        val termSet = terms.toSet()
        val corpus = max(eligible.size, MIN_CORPUS).toDouble()
        val avgLen = eligible.sumOf { lengths[it] }.toDouble() / eligible.size
        val df = terms.associateWith { t -> eligible.count { t in docs[it] } }
        val idf = df.mapValues { (_, n) -> ln(1 + (corpus - n + 0.5) / (n + 0.5)) }

        return eligible.mapNotNull { i ->
            val item = items[i]
            val doc = docs[i]
            val matched = terms.filter { it in doc }
            val multi = matched.filterNot(Tokenize::isUnigram)
            val keywordHit = item.keywords.any { kw ->
                val k = kw.lowercase(Locale.ROOT)
                val kt = Tokenize.terms(k)
                q.contains(k) || (kt.isNotEmpty() && kt.all { it in termSet })
            }
            // Only one term hit: that term must exist in this entry alone and be one of its keywords (a common filler word hitting does not count)
            val relevant = keywordHit || multi.size >= 2 ||
                (multi.size == 1 && df.getValue(multi.single()) == 1 && multi.single() in keywordTerms[i])
            // For an initiated lookup, also list entries whose content or keywords contain the searched term, whether or not it is rare or a keyword
            val contains = words.isNotEmpty() && words.all { w ->
                item.content.contains(w, ignoreCase = true) || item.keywords.any { it.contains(w, ignoreCase = true) }
            }
            if (!contains && !(matched.isNotEmpty() && relevant)) return@mapNotNull null
            val norm = K1 * (1 - B + B * lengths[i] / avgLen.coerceAtLeast(1.0))
            val score = matched.sumOf { t ->
                val tf = doc.getValue(t)
                idf.getValue(t) * tf * (K1 + 1) / (tf + norm)
            }
            item to score
        }.sortedByDescending { it.second }.take(limit)
    }

    private companion object {
        const val K1 = 1.2
        const val B = 0.75
        const val KEYWORD_TF = 2
        const val MIN_CORPUS = 50
        // The query is split on whitespace: a fullwidth space from a CJK input method and a pasted NBSP also count as separators
        val SPACE = Regex("[\\s\\u3000\\u00A0]+")
        // Applies only to query terms: spoken filler bigrams appear in almost every sentence and cannot establish relevance on their own
        val STOP_TERMS = setOf(
            "help", "me", "please", "my", "not", "this", "that", "can", "one", "user",
            "today", "now", "what", "how", "we", "some", "look",
        )
    }
}
