package com.example.shiina.core.run

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelTextTest {

    @Test fun splitPrefersParagraphThenSentenceAndStaysWithinLimit() {
        val p1 = "a".repeat(120)
        val p2 = "b".repeat(120)
        assertEquals(listOf(p1, p2), ChannelText.split("$p1\n\n$p2", maxLen = 200))

        // With no newlines, cut after sentence-ending punctuation instead of hard-cutting mid-sentence.
        val text = "First sentence done!".repeat(20) + "Last sentence"
        val chunks = ChannelText.split(text, maxLen = 50)
        assertTrue(chunks.all { it.length <= 50 })
        assertTrue(chunks.dropLast(1).all { it.endsWith("!") })
        assertEquals(text, chunks.joinToString(""))

        val english = "This is one sentence. ".repeat(10).trim()
        assertTrue(ChannelText.split(english, maxLen = 60).dropLast(1).all { it.endsWith(".") })
    }

    @Test fun hardCutKeepsSurrogatePairTogether() {
        val text = "a".repeat(1999) + "😀" + "b"
        assertEquals(listOf("a".repeat(1999), "😀b"), ChannelText.split(text, maxLen = 2000))
        assertEquals(emptyList<String>(), ChannelText.split("  ", maxLen = 2000))
    }

    /** When cutting at a line break, the next line's indent (code, stack traces) at the chunk head stays; blank lines in between are removed as before. */
    @Test fun splitAtLineBreakKeepsNextLineIndent() {
        assertEquals(listOf("x".repeat(40), "    y = 1"), ChannelText.split("x".repeat(40) + "\n    y = 1", maxLen = 45))
        assertEquals(listOf("x".repeat(40), "  y = 1"), ChannelText.split("x".repeat(40) + "\n\n  \n  y = 1", maxLen = 45))
        // When cutting at a space (no newline), lead spaces of the next chunk are removed as before
        assertEquals(listOf("a".repeat(40), "b".repeat(10)), ChannelText.split("a".repeat(40) + "   " + "b".repeat(10), maxLen = 45))
    }

    /** Only plain-text channels keep indent; Markdown channels do not re-open fences at cuts, and line-start indent there may be read as formatting, so it is removed as before. */
    @Test fun prepareKeepsIndentOnlyForPlainText() {
        val text = "x".repeat(40) + "\n    y = 1"
        assertEquals(listOf("x".repeat(40), "    y = 1"), ChannelText.prepare(text, ChannelMarkup.Plain, 45))
        assertEquals(listOf("x".repeat(40), "y = 1"), ChannelText.prepare(text, ChannelMarkup.Markdown, 45))
        assertEquals(listOf("x".repeat(40), "y = 1"), ChannelText.prepare(text, ChannelMarkup.SlackMrkdwn, 45))
    }

    @Test fun markdownIsConvertedPerChannel() {
        val md = "## Title\n**Bold** and *italic*,~~deleted~~,see [docs](https://x.dev/a?b=1&c=2)\n- First item\n> Quote\n`a*b*c`\n```kotlin\nval x = 1 < 2\n```"

        assertEquals(md, ChannelText.format(md, ChannelMarkup.Markdown))

        assertEquals(
            "*Title*\n*Bold* and _italic_,~deleted~,see <https://x.dev/a?b=1&amp;c=2|docs>\n• First item\n> Quote\n`a*b*c`\n```val x = 1 &lt; 2```",
            ChannelText.format(md, ChannelMarkup.SlackMrkdwn),
        )

        assertEquals(
            "Title\nBold and italic,deleted,see docs (https://x.dev/a?b=1&c=2)\n• First item\nQuote\na*b*c\nval x = 1 < 2",
            ChannelText.format(md, ChannelMarkup.Plain),
        )
    }

    @Test fun snakeCaseAndBareAsterisksAreLeftAlone() {
        val text = "run my_tool_name with 2 * 3 * 4"
        assertEquals(text, ChannelText.format(text, ChannelMarkup.Plain))
        assertEquals(text, ChannelText.format(text, ChannelMarkup.SlackMrkdwn))
    }

    /** Paired triple backticks inline are inline code, not a code fence; the words inside must not be dropped as a language tag. */
    @Test fun inlineTripleBackticksKeepTheirContent() {
        val mid = "Run ```npm install``` first, then refresh"
        assertEquals("Run npm install first, then refresh", ChannelText.format(mid, ChannelMarkup.Plain))
        assertEquals("Run `npm install` first, then refresh", ChannelText.format(mid, ChannelMarkup.SlackMrkdwn))
        assertEquals(mid, ChannelText.format(mid, ChannelMarkup.Markdown))

        val lead = "```npm test``` is the test command"
        assertEquals("npm test is the test command", ChannelText.format(lead, ChannelMarkup.Plain))
        assertEquals("`npm test` is the test command", ChannelText.format(lead, ChannelMarkup.SlackMrkdwn))

        val withStars = "run ```a*b*c``` and ```1 < 2```"
        assertEquals("run a*b*c and 1 < 2", ChannelText.format(withStars, ChannelMarkup.Plain))
        assertEquals("run `a*b*c` and `1 &lt; 2`", ChannelText.format(withStars, ChannelMarkup.SlackMrkdwn))

        // In CommonMark, triple backticks wrap code containing single backticks
        val nested = "write ```a`b``` here"
        assertEquals("write a`b here", ChannelText.format(nested, ChannelMarkup.Plain))
    }

    /** Unpaired inline triple backticks are not a fence; the following text passes through unchanged. */
    @Test fun unpairedInlineTripleBackticksDoNotSwallowText() {
        val text = "Use ``` to mark code\nNext paragraph"
        assertEquals(text, ChannelText.format(text, ChannelMarkup.Plain))
        assertEquals(text, ChannelText.format(text, ChannelMarkup.SlackMrkdwn))
    }

    /** A line-start code fence as before: language tag removed, content kept verbatim, paragraphs before and after not glued together, ``` mid-block does not close early. */
    @Test fun fencedCodeBlockFollowedByParagraphStillWorks() {
        val md = "Previous paragraph\n```kotlin\nval x = 1\n```\nNext paragraph"
        assertEquals("Previous paragraph\nval x = 1\nNext paragraph", ChannelText.format(md, ChannelMarkup.Plain))
        assertEquals("Previous paragraph\n```val x = 1```\nNext paragraph", ChannelText.format(md, ChannelMarkup.SlackMrkdwn))

        val inside = "```markdown\nuse ```x``` here\n```"
        assertEquals("use ```x``` here", ChannelText.format(inside, ChannelMarkup.Plain))
    }
}
