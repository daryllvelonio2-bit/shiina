package com.example.shiina.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickAsk192Test {
    @Test fun stackTraceGetsExplainError() {
        val text = "java.lang.NullPointerException\n\tat com.example.Foo.bar(Foo.kt:42)"
        val chips = QuickAsk.chips(text)
        assertTrue(chips.any { it.label == "Explain error" })
        assertEquals("Explain error", chips.first().label)
        assertTrue(chips.first().instruction.contains("error"))
    }

    @

[tool argument clipped when replayed: middle omitted]

   assertTrue(QuickAsk.chips("hello world").any { it.label == "Summarize" })
        assertTrue(QuickAsk.chips("see https://example.com/page").any { it.label == "Open link" })
    }
}
