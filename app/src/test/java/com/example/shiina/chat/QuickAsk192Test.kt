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

    @Test fun pythonTracebackGetsExplainError() {
        val text = "Traceback (most recent call last):\n  File \"app.py\", line 10, in main\nValueError: bad input"
        assertTrue(QuickAsk.chips(text).any { it.label == "Explain error" })
    }

    @Test fun plainTextGetsSummarizeAndUrlGetsOpenLink() {
        assertTrue(QuickAsk.chips("hello world").any { it.label == "Summarize" })
        assertTrue(QuickAsk.chips("see https://example.com/page").any { it.label == "Open link" })
    }

    @Test fun blankTextGetsNoChips() {
        assertTrue(QuickAsk.chips("   ").isEmpty())
        assertTrue(QuickAsk.chips("").isEmpty())
    }

    @Test fun todoGetsDoTodo() {
        assertTrue(QuickAsk.chips("// TODO: wire this up").any { it.label == "Do TODO" })
        assertTrue(QuickAsk.chips("// todo: wire this up").any { it.label == "Do TODO" })
    }

    @Test fun longMultilineGetsContinueWriting() {
        val text = (1..8).joinToString("\n") { "Line $it with some real content here" }
        val labels = QuickAsk.chips(text).map { it.label }
        assertTrue(labels.contains("Continue writing"))
        assertTrue(QuickAsk.chips("please translate this now").any { it.label == "Translate" })
    }

    @Test fun chipCountIsCapped() {
        val text = "java.lang.Exception: boom\n\tat com.X.y(X.kt:1)\nsee https://example.com\n" +
            "TODO fix\n" + (1..8).joinToString("\n") { "extra line $it" }
        assertTrue(QuickAsk.chips(text).size <= 4)
    }

    @Test fun translateChipAlwaysOffered() {
        // IMP-192 expansion: "Translate" is a standing 1-tap action.
        assertTrue(QuickAsk.chips("hello world").any { it.label == "Translate" })
        assertTrue(QuickAsk.chips("see https://example.com").any { it.label == "Translate" })
    }

    @Test fun summarizeOfferedForMultiParagraph() {
        // IMP-192 expansion: "Summarize" is a standing 1-tap action,
        // also for multi-paragraph copies (blank lines between them).
        val text = "First paragraph of the copied text.\n\nSecond paragraph follows here."
        assertTrue(QuickAsk.chips(text).any { it.label == "Summarize" })
    }

    @Test fun previewSnippetsCollapseAndCap() {
        assertEquals("one two three", QuickAsk.preview("  one\n two\t three  "))
        assertEquals("", QuickAsk.preview("   "))
        val long = QuickAsk.preview("word ".repeat(100))
        assertTrue(long.length <= QuickAsk.PREVIEW_CHARS + 1)
        assertTrue(long.endsWith("…"))
    }

    @Test fun looksLikeSecretsIgnoresPlainText() {
        // Guard the filter itself: ordinary text and URLs must stay storable.
        assertEquals(false, ClipboardHistory.looksLikeSecret("Meeting notes for Tuesday"))
        assertEquals(false, ClipboardHistory.looksLikeSecret("see https://example.com/page?id=42"))
    }

    @Test fun looksLikeSecretsCatchesCommonCredentials() {
        assertEquals(true, ClipboardHistory.looksLikeSecret("AKIAIOSFODNN7EXAMPLE"))
        assertEquals(true, ClipboardHistory.looksLikeSecret("-----BEGIN OPENSSH PRIVATE KEY-----"))
        assertEquals(true, ClipboardHistory.looksLikeSecret("my password is hunter2-long"))
        assertEquals(true, ClipboardHistory.looksLikeSecret("Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.payloadpart"))
    }

    @Test fun mergeCapsDedupesAndDropsSecrets() {
        val merged = ClipboardHistory.merge(
            newest = "fresh copy",
            existing = listOf("fresh copy", "old one", "AKIAIOSFODNN7EXAMPLE", "  "),
        )
        assertEquals(listOf("fresh copy", "old one"), merged)
        val capped = ClipboardHistory.merge("n1", (1..12).map { "old $it" })
        assertEquals(8, capped.size)
        assertEquals("n1", capped.first())
    }
}
