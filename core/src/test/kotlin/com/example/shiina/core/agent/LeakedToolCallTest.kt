package com.example.shiina.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LeakedToolCallTest {
    // Like the real tool list, put tool names that are also common words such as wait and find first
    private val tools = listOf("wait", "find", "ask_user", "web_read_page", "phone_observe")

    /** A call written in XML form that the server did not parse and that ended up verbatim in the body text. */
    @Test fun xmlStyleCallIsFound() {
        val text = "<tool_call>\n<function=ask_user>\n<parameter=question>\nLet me confirm first: do you want to open an account, or learn about call auctions?\n</parameter>\n</function>\n</tool_call>"
        assertEquals("ask_user", LeakedToolCall.find(text, tools))
    }

    @Test fun jsonStyleCallIsFound() {
        val text = "<tool_call>\n{\"name\": \"web_read_page\", \"arguments\": {}}\n</tool_call>"
        assertEquals("web_read_page", LeakedToolCall.find(text, tools))
    }

    @Test fun otherMarkersAreFound() {
        assertEquals("phone_observe", LeakedToolCall.find("[TOOL_CALLS][{\"name\": \"phone_observe\", \"arguments\": {}}]", tools))
        assertEquals("phone_observe", LeakedToolCall.find("<|tool▁calls▁begin|><|tool▁call▁begin|>function<|tool▁sep|>phone_observe", tools))
    }

    /** The user is asking about exactly these formats: the answer mentions the markers but none of this call's tools, so it is a normal answer. */
    @Test fun markupWithoutAKnownToolIsNotALeak() {
        assertNull(LeakedToolCall.find("Some models wrap tool calls in `<tool_call>` wrapped, with `<function=name>` inside.", tools))
    }

    /** The answer mentions a tool name (e.g. describing what was done) but has no call marker: that does not count either. */
    @Test fun toolNameWithoutMarkupIsNotALeak() {
        assertNull(LeakedToolCall.find("I used phone_observe to look at the screen; the Android version is 14.", tools))
    }

    /** A common word matching a tool name (wait, find) appearing in text before the marker does not count: report the tool actually called after the marker. */
    @Test fun toolNameIsTakenAfterTheMarker() {
        val text = "Wait, let me find the page first.\n<tool_call>\n<function=web_read_page>\n</function>\n</tool_call>"
        assertEquals("web_read_page", LeakedToolCall.find(text, tools))
    }

    /** When a tool name is merely part of another word, that does not count as mentioning the tool. */
    @Test fun toolNameMustBeAWholeWord() {
        assertNull(LeakedToolCall.find("<tool_call>{\"name\": \"ask_user_later\"}</tool_call>", tools))
        assertNull(LeakedToolCall.find("<tool_call>{\"name\": \"my_ask_user\"}</tool_call>", tools))
    }
}
