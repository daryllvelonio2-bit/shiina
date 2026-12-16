package com.example.shiina.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cleaning and restoring when a model spits tool-call markup into the body text.
 * Samples follow actually-seen leaked output (double-bar DSML, the call name memory_write, a nonexistent tool).
 */
class LeakedToolMarkupTest {
    private val bars = "||"
    private val dsml = "<${bars}DSML${bars} calls>" +
        "<${bars}DSML${bars} invoke name=\"memory_write\">" +
        "<${bars}DSML${bars} parameter name=\"content\" string=\"true\">final price = KRW x 0.9160125 - 2681.25</${bars}DSML${bars} parameter>" +
        "<${bars}DSML${bars} parameter name=\"reason\" string=\"true\">the user asked for the formula to be written into memory</${bars}DSML${bars} parameter>" +
        "</${bars}DSML${bars} invoke></${bars}DSML${bars} calls>"

    @Test fun recoversDoubledPipeDsmCalls() {
        val scan = LeakedToolMarkup.scan(dsml)
        assertEquals(1, scan.calls.size)
        assertEquals("memory_write", scan.calls[0].name)
        assertEquals("", scan.text)
        val args = Json.parseToJsonElement(scan.calls[0].argsJson).jsonObject
        assertEquals("final price = KRW x 0.9160125 - 2681.25", args["content"]!!.jsonPrimitive.content)
        assertEquals("the user asked for the formula to be written into memory", args["reason"]!!.jsonPrimitive.content)
    }

    @Test fun recoversCanonicalSinglePipeAndJsonParameter() {
        val text = "<|DSML|invoke name=\"phone_tap\">" +
            "<|DSML|parameter name=\"ref\" string=\"true\">a1</|DSML|parameter>" +
            "<|DSML|parameter name=\"count\" string=\"false\">3</|DSML|parameter>" +
            "</|DSML|invoke>"
        val scan = LeakedToolMarkup.scan(text)
        assertEquals("phone_tap", scan.calls.single().name)
        val args = Json.parseToJsonElement(scan.calls.single().argsJson).jsonObject
        assertEquals("a1", args["ref"]!!.jsonPrimitive.content)
        assertEquals("3", args["count"]!!.jsonPrimitive.content)
    }

    @Test fun stripsWrapperOnlyMarkup() {
        val scan = LeakedToolMarkup.scan("<${bars}DSML${bars} calls>\n<${bars}DSML${bars} function_calls>\nthe weather is nice today")
        assertTrue(scan.calls.isEmpty())
        assertEquals("the weather is nice today", scan.text)
    }

    @Test fun keepsTextAroundTheMarkup() {
        val text = "first a word\n$dsml\nand then another sentence"
        val scan = LeakedToolMarkup.scan(text)
        assertEquals(1, scan.calls.size)
        assertTrue(scan.text.contains("first a word"))
        assertTrue(scan.text.contains("and then another sentence"))
        assertFalse(scan.text.contains("DSML"))
    }

    @Test fun recoversJsonToolCallBlock() {
        val text = "<tool_call>\n{\"name\":\"phone_tap\",\"arguments\":{\"ref\":\"a1\"}}\n</tool_call>"
        val scan = LeakedToolMarkup.scan(text)
        assertEquals("phone_tap", scan.calls.single().name)
        assertEquals("{\"ref\":\"a1\"}", scan.calls.single().argsJson)
        assertEquals("", scan.text)
    }

    @Test fun plainTextIsUntouched() {
        val text = "2 < 3, the weather is nice today, and a <b> tag is fine too"
        val scan = LeakedToolMarkup.scan(text)
        assertEquals(text, scan.text)
        assertTrue(scan.calls.isEmpty())
        assertEquals(text, LeakedToolMarkup.stripMarkup(text))
    }

    /** The body contains `<` and mentions the word DSML, but it is not markup: not a single character is stripped. */
    @Test fun textMentioningDsmlAfterALessThanIsUntouched() {
        val text = "when comparing a<b, also talk about this DSML style"
        assertEquals(text, LeakedToolMarkup.stripMarkup(text))
        assertEquals(text, LeakedToolMarkup.scan(text).text)
    }

    /** A half end-mark that cannot be completed is not shown either. */
    @Test fun partialClosingTagIsHiddenInPreview() {
        assertEquals("Let me check", LeakedToolMarkup.stripMarkup("Let me check</${bars}DSM"))
    }

    /** `<tool_call>` containing no valid JSON (e.g. XML style): left as-is for AgentLoop's leaked-call check, not stripped down to just the first sentence. */
    @Test fun unparsableToolCallBlockIsKept() {
        val text = "Let me check\n<tool_call>\n<function=phone_observe>\n</function>\n</tool_call>"
        val reply = ModelReply(listOf(Part.Text(text)), StopReason.EndTurn, null)
        assertEquals(reply, LeakedToolMarkup.repair(reply))
    }

    @Test fun repairTurnsLeakedMarkupIntoToolUse() {
        val reply = ModelReply(listOf(Part.Text(dsml)), StopReason.EndTurn, null)
        val fixed = LeakedToolMarkup.repair(reply)
        assertEquals(StopReason.ToolUse, fixed.stopReason)
        assertTrue(fixed.parts.none { it is Part.Text })
        val call = fixed.parts.filterIsInstance<Part.ToolCall>().single()
        assertEquals("memory_write", call.name)
        assertTrue(call.id.isNotEmpty())
    }

    @Test fun repairLeavesNormalReplyAlone() {
        val reply = ModelReply(listOf(Part.Text("OK, found it")), StopReason.EndTurn, null)
        assertEquals(reply, LeakedToolMarkup.repair(reply))
    }

    @Test fun repairKeepsThinkingAndTextAlongsideRecoveredCall() {
        val reply = ModelReply(
            listOf(Part.Thinking("thinking"), Part.Text("Let me check\n$dsml"), Part.Text("wait a moment")),
            StopReason.EndTurn, null,
        )
        val fixed = LeakedToolMarkup.repair(reply)
        assertEquals(StopReason.ToolUse, fixed.stopReason)
        assertTrue(fixed.parts.contains(Part.Thinking("thinking")))
        val text = fixed.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
        assertTrue(text.contains("Let me check"))
        assertTrue(text.contains("wait a moment"))
        assertFalse(text.contains("DSML"))
        assertEquals(1, fixed.parts.filterIsInstance<Part.ToolCall>().size)
    }

    @Test fun streamingPreviewNeverShowsMarkup() {
        // The streaming preview cleans frame by frame on cumulative text, and the frame before the markup lands must not leak garbled fragments
        val frames = listOf(
            "Let me check\n<${bars}DSML",
            "Let me check\n$dsml",
        )
        for (f in frames) assertFalse(LeakedToolMarkup.stripMarkup(f).contains("DSML"))
    }
}
