package com.example.shiina.core.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemPromptLanguageTest {

    @Test
    fun testLanguageDirectiveEnglish() {
        val directive = SystemPrompt.languageDirective("en")
        assertTrue(directive.contains("Communication & Reasoning Language"))
        assertTrue(directive.contains("formulate all progress notes, tool call reasons, and final replies in English"))
        assertFalse(directive.contains("Always mirror the language"))
    }

    @Test
    fun testLanguageDirectiveSystemOrEmpty() {
        val dirNull = SystemPrompt.languageDirective(null)
        val dirBlank = SystemPrompt.languageDirective("  ")
        val dirSystem = SystemPrompt.languageDirective("system")
        assertTrue(dirNull.contains("Always mirror the language of the user's prompt"))
        assertTrue(dirBlank.contains("Always mirror the language of the user's prompt"))
        assertTrue(dirSystem.contains("Always mirror the language of the user's prompt"))
    }

    @Test
    fun allLocalesUseTheirDirectiveAndUnsupportedOnesMirrorThePrompt() {
        val expected = mapOf(
            "en" to "final replies in English",
            "ko" to "한국어",
            "es" to "español",
            "pt" to "português",
            "ru" to "русском",
            "ar" to "العربية",
            "fa" to "فارسی",
            "id" to "bahasa Indonesia",
            "tr" to "Türkçe",
        )
        for ((tag, text) in expected) assertTrue(tag, SystemPrompt.languageDirective(tag).contains(text))
        for (tag in listOf("vi", "und", "not-a-language")) {
            assertTrue(tag, SystemPrompt.languageDirective(tag).contains("Always mirror the language of the user's prompt"))
        }
    }

    @Test
    fun testWithLanguageAppendsToPrompt() {
        val base = "You are Shiina."
        val withEn = SystemPrompt.withLanguage(base, "en")
        assertTrue(withEn.startsWith("You are Shiina."))
        assertTrue(withEn.contains("Communication & Reasoning Language"))
    }
}
