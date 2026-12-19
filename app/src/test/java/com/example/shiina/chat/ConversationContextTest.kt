package com.example.shiina.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConversationContextTest {
    @Test fun percentUsesGivenWindow() {
        assertEquals(25, contextPercent(250_000, 1_000_000))
        assertEquals(50, contextPercent(250_000, 500_000))
        assertEquals(0, contextPercent(0, 500_000))
        assertEquals(1, contextPercent(13_556, 1_048_576))
    }

    @Test fun percentIsNullForUnknownWindow() {
        assertNull(contextPercent(13_556, 0))
        assertNull(contextPercent(13_556, -1))
    }
}
