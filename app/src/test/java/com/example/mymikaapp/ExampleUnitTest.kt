package com.example.mymikaapp

import com.example.mymikaapp.core.Greeter
import org.junit.Assert.assertEquals
import org.junit.Test

class ExampleUnitTest {
    @Test
    fun coreGreeting_isAvailableToApp() {
        assertEquals("Hello, Mika.", Greeter.greet("Mika").text)
    }
}
