package com.example.mymikaapp.core

import org.junit.Assert.assertEquals
import org.junit.Test

class GreeterTest {
    @Test
    fun blankName_greetsWithoutName() {
        assertEquals("Hello.", Greeter.greet("  ").text)
    }

    @Test
    fun name_isTrimmed() {
        val greeting = Greeter.greet("  Mika  ")
        assertEquals("Hello, Mika.", greeting.text)
        assertEquals("Mika", greeting.name)
    }
}
