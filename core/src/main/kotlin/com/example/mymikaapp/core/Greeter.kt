package com.example.mymikaapp.core

import kotlinx.serialization.Serializable

@Serializable
data class Greeting(val text: String, val name: String)

/** Pure-Kotlin logic for the starter screen. Lives in :core so it is unit-testable on the JVM, like Mika's core. */
object Greeter {
    fun greet(rawName: String): Greeting {
        val name = rawName.trim()
        val text = if (name.isEmpty()) "Hello." else "Hello, $name."
        return Greeting(text = text, name = name)
    }
}
