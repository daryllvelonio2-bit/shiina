package com.example.shiina.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Luna bridge prompt parsing: ACTION_PROMPT extras and shiina://prompt deep links. */
class LunaBridgeTest {

    @Test
    fun promptActionSendsByDefault() {
        val prompt = LunaBridge.parse(LunaBridge.ACTION_PROMPT, "do X", null, null, null)
        assertEquals(LunaBridge.Prompt("do X", send = true), prompt)
    }

    @Test
    fun promptActionFallsBackToExtraTextAndHonoursSendFalse() {
        assertEquals(
            LunaBridge.Prompt("do X", send = false),
            LunaBridge.parse(LunaBridge.ACTION_PROMPT, null, "do X", "false", null),
        )
        assertEquals(
            LunaBridge.Prompt("do X", send = false),
            LunaBridge.parse(LunaBridge.ACTION_PROMPT, "do X", null, "0", null),
        )
    }

    @Test
    fun blankPromptActionIsIgnored() {
        assertNull(LunaBridge.parse(LunaBridge.ACTION_PROMPT, "  ", null, null, null))
        assertNull(LunaBridge.parse(LunaBridge.ACTION_PROMPT, null, null, null, null))
        assertNull(LunaBridge.parse("android.intent.action.MAIN", "hi", null, null, null))
    }

    @Test
    fun deepLinkParsesTextAndSend() {
        assertEquals(
            LunaBridge.Prompt("do X now", send = true),
            LunaBridge.parseDeepLink("shiina://prompt?text=do%20X%20now"),
        )
        assertEquals(
            LunaBridge.Prompt("do X", send = false),
            LunaBridge.parseDeepLink("shiina://prompt?prompt=do+X&send=false"),
        )
    }

    @Test
    fun unrelatedDeepLinksAreIgnored() {
        assertNull(LunaBridge.parseDeepLink("shiina://settings/backup"))
        assertNull(LunaBridge.parseDeepLink("https://example.com/prompt?text=hi"))
        assertNull(LunaBridge.parseDeepLink("shiina://prompt?text="))
        assertNull(LunaBridge.parseDeepLink(null))
    }

    @Test
    fun longPromptsAreCapped() {
        val prompt = LunaBridge.parse(LunaBridge.ACTION_PROMPT, "x".repeat(5000), null, null, null)
        assertEquals(LunaBridge.MAX_PROMPT_CHARS, prompt?.text?.length)
        assertTrue(prompt?.text?.all { it == 'x' } == true)
    }
}
