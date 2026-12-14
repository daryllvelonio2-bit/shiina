package com.example.shiina

import com.example.shiina.core.ChatLogic
import org.junit.Assert.assertEquals
import org.junit.Test

class ExampleUnitTest {
    @Test
    fun coreChatLogic_isAvailableToApp() {
        assertEquals("Good morning", ChatLogic.greetingForHour(7))
        assertEquals("Just say it, and Shiina gets it done", ChatLogic.VALUE_LINE)
    }
}
