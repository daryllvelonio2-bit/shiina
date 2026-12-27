package com.example.shiina.core.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the shared sentence splitter (M22, moved from app
 * `voice/SpeechSplit.kt` into core): pure String logic, no Android, so the
 * cutting rules that keep one request inside its length budget are pinned here.
 */
class SpeechSplitTest {

    // ------------------------------------------------------------ clean

    @Test
    fun cleanDropsMarkupAndCollapsesWhitespace() {
        assertEquals("bold and code", SentenceSplitter.clean("**bold**  and   `code`"))
        assertEquals("heading", SentenceSplitter.clean("# heading"))
        assertEquals("citation", SentenceSplitter.clean("citation[12]"))
        assertEquals("", SentenceSplitter.clean("***"))
        assertEquals("", SentenceSplitter.clean("   \n  "))
        assertEquals("a b", SentenceSplitter.clean("  a \n b "))
        // Digits and letters survive: only decoration is dropped.
        assertEquals("3.14 is pi", SentenceSplitter.clean("3.14 is pi"))
    }

    // ------------------------------------------------------------ streaming splitter

    @Test
    fun splitterCutsAtSentenceEndsAndFlushesTheRest() {
        val splitter = SentenceSplitter()
        assertEquals(listOf("One."), splitter.push("One. Two"))
        assertEquals(listOf("Two!"), splitter.push("! Three"))
        assertEquals("Three", splitter.flush())
        assertEquals(null, splitter.flush())
    }

    @Test
    fun splitterCutsAFullStopAtTokenBoundaryImmediately() {
        // IMP-178: a sentence whose final "." is the last char of a streamed
        // delta is spoken at once instead of waiting for the next token.
        val splitter = SentenceSplitter()
        assertEquals(listOf("Done."), splitter.push("Done."))
        assertEquals(emptyList<String>(), splitter.push(" Next"))
        assertEquals("Next", splitter.flush())
        // A trailing stop after a digit never cuts: the decimal may continue.
        val decimal = SentenceSplitter()
        assertEquals(emptyList<String>(), decimal.push("Pi is 3."))
        assertEquals(emptyList<String>(), decimal.push("14"))
        assertEquals("Pi is 3.14", decimal.flush())
    }

    @Test
    fun splitterDoesNotCutAFullStopInsideANumberOrUrl() {
        val splitter = SentenceSplitter()
        assertEquals(emptyList<String>(), splitter.push("Version 3.14 of example.com/api"))
        assertEquals("Version 3.14 of example.com/api", splitter.flush())
        // A full stop followed by whitespace does cut.
        val spaced = SentenceSplitter()
        assertEquals(listOf("Done."), spaced.push("Done. Next"))
    }

    @Test
    fun splitterCutsLongPiecesAndCommasPastTheMinimumClause() {
        val splitter = SentenceSplitter(minClause = 8, maxPiece = 20)
        val first = splitter.push("short, then a really long run of words without any punctuation at all")
        assertTrue(first.isNotEmpty())
        assertTrue(first.all { it.length <= 20 })
        val flushed = splitter.flush()
        assertTrue(flushed == null || flushed.isNotEmpty())
        // Markup-only text never becomes a piece of its own.
        val markup = SentenceSplitter()
        assertEquals(emptyList<String>(), markup.push("***"))
        assertEquals(null, markup.flush())
    }

    // ------------------------------------------------------------ whole-reply splitter

    @Test
    fun shortRepliesStayInOneSegment() {
        assertEquals(listOf("A short reply."), splitForSpeech("A short reply."))
        assertEquals(listOf(""), splitForSpeech(""))
    }

    @Test
    fun longRepliesAreCutIntoRequestSizedSegments() {
        val text = (1..400).joinToString(" ") { "word$it" }
        val parts = splitForSpeech(text)
        assertTrue("expected several segments, got ${parts.size}", parts.size > 1)
        // Nothing is lost and nothing is duplicated: the segments cover the text.
        assertEquals(text, parts.joinToString(""))
        assertTrue(parts.all { it.isNotBlank() })
        // Every segment stays inside the per-request budget (all-ASCII text weighs one per character).
        assertTrue(parts.all { it.length <= 228 })
    }

    @Test
    fun paragraphsArePreferredOverMidSentenceCuts() {
        val paragraph = "a".repeat(160) + "\n\n" + "b".repeat(140)
        val parts = splitForSpeech(paragraph)
        assertTrue(parts.size >= 2)
        assertEquals(paragraph, parts.joinToString(""))
        assertTrue(parts.first().trimEnd().endsWith("a"))
    }

}
