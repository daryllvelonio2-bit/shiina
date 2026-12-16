package com.example.shiina.core.agent

import com.example.shiina.core.model.Part
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Quoting an earlier message: the model-facing form written into the words, truncation, splitting back apart, old words as-is; stored turns carry the quote. */
class QuoteMessageTest {
    private val shiina = QuoteMessage.Quote(QuoteMessage.From.Shiina, "Rain tomorrow morning\nafternoon turns clear")

    @Test fun theModelSeesWhoIsQuotedAndWhat() {
        assertEquals(
            "> [Quoting your earlier reply]\n> Rain tomorrow morning\n> afternoon turns clear\n\nShould I bring an umbrella?",
            QuoteMessage.compose(shiina, "Should I bring an umbrella?"),
        )
        assertEquals(
            "> [Quoting my earlier message]\n> Check tomorrow's weather for me\n\nChange it to the day after tomorrow",
            QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.You, "Check tomorrow's weather for me"), "Change it to the day after tomorrow"),
        )
        // Blank lines inside the quote become a lone ">", keeping the whole block connected
        assertEquals(
            "> [Quoting your earlier reply]\n> First paragraph\n>\n> Second paragraph\n\nContinue",
            QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Shiina, "First paragraph\n\nSecond paragraph"), "Continue"),
        )
    }

    @Test fun noQuoteLeavesTheWordsAlone() {
        assertEquals("Check the weather", QuoteMessage.compose(null, "Check the weather"))
        assertEquals("Check the weather", QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Shiina, "  "), "Check the weather"))
    }

    @Test fun longQuotesAreClipped() {
        val long = "a".repeat(QuoteMessage.MAX_CHARS + 50)
        val clipped = QuoteMessage.clip(long)
        assertEquals(QuoteMessage.MAX_CHARS + 1, clipped.length)
        assertTrue(clipped.endsWith("…"))
        assertEquals("Short one", QuoteMessage.clip("  Short one \n"))
        val sent = QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Shiina, long), "This passage is too long")
        assertEquals(clipped, QuoteMessage.parse(sent).quote?.text)
    }

    /** Quotes are clipped to MAX_CHARS units: when the cut lands mid-emoji, back off one unit and never end on a lone surrogate; an emoji wholly within the limit is kept as-is. */
    @Test fun aQuoteIsNotCutInsideAnEmoji() {
        val long = "a".repeat(QuoteMessage.MAX_CHARS - 1) + "🎉ed"
        assertEquals("a".repeat(QuoteMessage.MAX_CHARS - 1) + "…", QuoteMessage.clip(long))
        val fits = "a".repeat(QuoteMessage.MAX_CHARS - 2) + "🎉"
        assertEquals(fits, QuoteMessage.clip(fits))
    }

    @Test fun parsesBackWhatWasComposed() {
        val p = QuoteMessage.parse(QuoteMessage.compose(shiina, "Should I bring an umbrella?"))
        assertEquals(shiina, p.quote)
        assertEquals("Should I bring an umbrella?", p.words)
        val blank = QuoteMessage.parse(QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.You, "a\n\nb"), "c"))
        assertEquals("a\n\nb", blank.quote?.text)
        assertEquals("c", blank.words)
    }

    // Words from old conversations have no quote line: shown as-is; ordinary words starting with ">" are not treated as quotes either.
    @Test fun oldMessagesHaveNoQuote() {
        assertNull(QuoteMessage.parse("Check the weather").quote)
        assertEquals("Check the weather", QuoteMessage.parse("Check the weather").words)
        assertNull(QuoteMessage.parse("> I wrote this line myself\nthe rest").quote)
        assertEquals("> I wrote this line myself\nthe rest", QuoteMessage.words("> I wrote this line myself\nthe rest"))
    }

    // Stored turns carry the quote verbatim; the context given to the model also shows what was quoted.
    @Test fun storedTurnsKeepTheQuote() {
        val goal = QuoteMessage.compose(shiina, "Should I bring an umbrella?")
        val context = (Conversation.context(listOf(Turn(goal, "Yes, bring one", "succeeded")))!!.parts.single() as Part.Text).text
        assertTrue(context.contains("[Quoting your earlier reply]"))
        assertTrue(context.contains("Rain tomorrow morning"))
    }
}
