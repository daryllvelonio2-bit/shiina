package com.example.shiina.core

import org.junit.Assert.assertEquals
import org.junit.Test

class GreeterTest {
    @Test
    fun blankName_greetsWithoutName() {
        assertEquals("Hello.", Greeter.greet("  ").text)
    }

    @Test
    fun name_isTrimmed() {
        val greeting = Greeter.greet("  Shiina  ")
        assertEquals("Hello, Shiina.", greeting.text)
        assertEquals("Shiina", greeting.name)
    }
}
