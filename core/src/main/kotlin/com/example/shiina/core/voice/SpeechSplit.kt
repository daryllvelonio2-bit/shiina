package com.example.shiina.core.voice

/*
 * Cuts text into speakable pieces: a live reply is cut as it arrives
 * ([SentenceSplitter]) and a whole reply is cut by length ([splitForSpeech]).
 * The two cut differently (one to start speaking early, one to stay inside a
 * single request), so the sentence and clause punctuation live here once.
 * M22: this file lives in core (pure Kotlin, JVM-testable); the app-side
 * voice package keeps only a thin re-export shim for existing callers.
 * A full stop "." only ends a sentence when whitespace follows it, so
 * "3.14" and URLs are not cut apart. Ported from upstream
 * `voice/SpeechSplit.kt` (replacing the old cascade splitter).
 */

/** Sentence-ending punctuation (newlines, and a "." followed by whitespace, count too). */
private const val SENTENCE_END = "\u3002\uFF01\uFF1F!?\u2026"

/** Clause punctuation. */
private const val CLAUSE_END = "\uFF0C,\u3001\uFF1A:"

/** Semicolons count as clause breaks when reading a whole reply. */
private const val READ_CLAUSE_END = CLAUSE_END + "\uFF1B;"

/**
 * Turns streaming reply text into speakable pieces: cut at sentence marks, and
 * at commas once a piece is long enough, so synthesis can start before the
 * whole reply is written. Markdown decoration is dropped.
 */
class SentenceSplitter(private val minClause: Int = 8, private val maxPiece: Int = 120) {
    private val buffer = StringBuilder()

    fun push(delta: String): List<String> {
        buffer.append(delta)
        val out = mutableListOf<String>()
        while (true) {
            val cut = cutIndex() ?: break
            emit(buffer.substring(0, cut + 1))?.let(out::add)
            buffer.delete(0, cut + 1)
        }
        return out
    }

    /** What is left once the reply is complete. */
    fun flush(): String? {
        val rest = emit(buffer.toString())
        buffer.clear()
        return rest
    }

    private fun cutIndex(): Int? {
        for (i in buffer.indices) {
            val c = buffer[i]
            // A full stop at the very end of the buffer after a letter is a
            // sentence end too (IMP-178): the next token may not arrive for
            // a beat, and holding the finished sentence stalls low-latency
            // playback. A stop after a digit ("3.") is left alone — the
            // decimal may continue in the next delta.
            val trailingPeriod = c == '.' && i == buffer.length - 1 && i > 0 && buffer[i - 1].isLetter()
            val strong = c in STRONG || trailingPeriod ||
                (c == '.' && i + 1 < buffer.length && buffer[i + 1].isWhitespace())
            if (strong && clean(buffer.substring(0, i + 1)).isNotEmpty()) return i
            if (c in WEAK && clean(buffer.substring(0, i + 1)).length >= minClause) return i
        }
        if (buffer.length > maxPiece) {
            val space = buffer.lastIndexOf(" ", maxPiece).takeIf { it > maxPiece / 2 }
            return space ?: (maxPiece - 1)
        }
        return null
    }

    private fun emit(text: String): String? = clean(text).takeIf { it.isNotEmpty() }

    companion object {
        /** While cutting a live stream, semicolons end a sentence too: a call starts speaking sooner. */
        private const val STRONG = SENTENCE_END + "\uFF1B;\n"
        private const val WEAK = CLAUSE_END
        private val DECORATION = Regex("""[*#`_~>|]+|\[(\d+)]""")
        private val SPACES = Regex("""\s+""")

        /** Removes markup a voice should not read out. */
        fun clean(text: String): String = text.replace(DECORATION, " ").replace(SPACES, " ").trim()
            .takeIf { it.any(Char::isLetterOrDigit) }.orEmpty()
    }
}

private val GRAPHEME = Regex("\\X")
private val PARAGRAPH_BREAK = Regex("(?:\\r?\\n[ \t]*){2,}")

// Budget for roughly 76 CJK characters or 228 Latin letters, with room for pauses.
private const val SPEECH_CHUNK_BUDGET = 228
private const val MIN_PARAGRAPH_WEIGHT = SPEECH_CHUNK_BUDGET * 2 / 3
private val CJK_SCRIPTS = setOf(
    Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
    Character.UnicodeScript.HANGUL, Character.UnicodeScript.BOPOMOFO,
)

private fun speechWeight(grapheme: String): Int {
    val codePoint = grapheme.codePointAt(0)
    val block = Character.UnicodeBlock.of(codePoint)
    val wide = Character.UnicodeScript.of(codePoint) in CJK_SCRIPTS ||
        block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION ||
        block == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS
    return if (wide) 3 else 1
}

/**
 * Reads a whole reply: cut into several segments when it would exceed one
 * request, preferring paragraph breaks, then sentence ends, then clause breaks.
 * Prefer complete sentences and list lines when a request would be too long.
 */
fun splitForSpeech(text: String): List<String> {
    val graphemes = GRAPHEME.findAll(text).toList()
    val weights = graphemes.map { speechWeight(it.value) }
    if (weights.sum() <= SPEECH_CHUNK_BUDGET) return listOf(text)
    val paragraphEnds = PARAGRAPH_BREAK.findAll(text).map { it.range.last }.toSet()
    val parts = mutableListOf<String>()
    var start = 0
    while (start < graphemes.size) {
        var end = start
        var weight = 0
        var paragraphEnd = 0
        var sentenceEnd = 0
        var hasSpeech = false
        var clauseEnd = 0
        var wordEnd = 0
        while (end < graphemes.size) {
            val grapheme = graphemes[end].value
            weight += weights[end]
            if (weight > SPEECH_CHUNK_BUDGET) break
            hasSpeech = hasSpeech || grapheme.isNotBlank()
            end++
            if (hasSpeech && weight >= MIN_PARAGRAPH_WEIGHT && graphemes[end - 1].range.last in paragraphEnds) {
                paragraphEnd = end
            }
            // A boundary far from the budget can leave most of the request unused.
            if (weight < SPEECH_CHUNK_BUDGET / 2) continue
            when {
                grapheme.contains('\n') || grapheme.contains('\r') -> sentenceEnd = end
                grapheme in SENTENCE_END -> sentenceEnd = end
                grapheme == "." && graphemes.getOrNull(end)?.value?.isBlank() == true -> sentenceEnd = end
                grapheme in READ_CLAUSE_END -> clauseEnd = end
                grapheme.isBlank() -> wordEnd = end
            }
        }
        val boundary = when {
            // Keep a short closing paragraph in the same request when it fits.
            end == graphemes.size -> end
            paragraphEnd != 0 -> paragraphEnd
            sentenceEnd > start -> sentenceEnd
            clauseEnd > start -> clauseEnd
            wordEnd > start -> wordEnd
            else -> end
        }
        val part = text.substring(graphemes[start].range.first, graphemes[boundary - 1].range.last + 1)
        if (part.isNotBlank()) parts += part
        start = boundary
    }
    return parts
}
