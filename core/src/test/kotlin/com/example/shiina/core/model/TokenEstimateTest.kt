package com.example.shiina.core.model

import com.example.shiina.core.model.Author
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import org.junit.Assert.assertEquals
import org.junit.Test

class TokenEstimateTest {
    @Test fun hanAndLatin() {
        // 8 non-Han characters / 4 = 2; 4 Han characters x 0.75 = 3
        assertEquals(5, TokenEstimate.of(listOf(Message(Role.User, listOf(Part.Text("abcdefgh\u6253\u5F00\u8BBE\u7F6E")), Author.Shiina))))
        // Tool call name and arguments, and tool results, all count
        val call = Part.ToolCall("c1", "tap", "{}")
        val result = Part.ToolResult("c1", "12345678", isError = false)
        assertEquals(4, TokenEstimate.of(listOf(Message(Role.Assistant, listOf(call), Author.Shiina), Message(Role.Tool, listOf(result), Author.Shiina))))
        assertEquals(0, TokenEstimate.of(emptyList()))
    }

    @Test fun imagesCountFixed() {
        val big = "A".repeat(400_000)
        assertEquals(1000, TokenEstimate.of(listOf(Message(Role.User, listOf(Part.Image(big)), Author.Shiina))))
        assertEquals(2001, TokenEstimate.of(listOf(Message(Role.User, listOf(Part.Image("x"), Part.Text("abcd"), Part.Image("y")), Author.Shiina))))
    }

    @Test fun cjkPunctuationFullWidthKanaHangulCountAsWide() {
        // CJK punctuation, fullwidth, kana and Hangul each count 0.75: 8 chars -> 6
        assertEquals(6, TokenEstimate.of("\u3002\uFF0C\uFF21\u3042\u30A2\u30AB\uD55C\uAE00"))
        assertEquals(1, TokenEstimate.of("abcd"))
    }

    @Test fun imagesWithSizeCountByPixels() {
        // Original resolution 1224x2700 vs after compression 580x1280 (long edge 1280)
        val (w, h) = com.example.shiina.core.screen.vision.ModelImage.scaled(1224, 2700)
        assertEquals(580 to 1280, w to h)
        assertEquals(4407, TokenEstimate.of(listOf(Message(Role.User, listOf(Part.Image("x", width = 1224, height = 2700)), Author.Shiina))))
        assertEquals(990, TokenEstimate.of(listOf(Message(Role.User, listOf(Part.Image("x", width = w, height = h)), Author.Shiina))))
    }
}
