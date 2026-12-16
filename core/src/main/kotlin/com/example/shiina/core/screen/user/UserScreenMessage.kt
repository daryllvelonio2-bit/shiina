package com.example.shiina.core.screen.user

/**
 * How to write a user sentence that carries their current screen: a line of its own, `[[screen:<id>]]`, the remaining lines being the accompanying words (which may be absent).
 * The sentence is stored into the conversation as usual, handed to the task, and used as an interjection or answer; the conversation page and cards render it as a screenshot bubble from this, and for the model it is replaced by a description from this (see [UserScreenPrompt]).
 */
object UserScreenMessage {
    private val LINE = Regex("^\\[\\[screen:([A-Za-z0-9_-]{1,64})]]$")

    /** Split one sentence: [screens] are the screen ids it carries (in order of appearance), [words] are the accompanying words (trimmed, empty string when absent). */
    data class Parsed(val screens: List<String>, val words: String) {
        val hasScreen: Boolean get() = screens.isNotEmpty()
    }

    fun line(id: String): String {
        require(LINE.matches("[[screen:$id]]")) { "bad screen id" }
        return "[[screen:$id]]"
    }

    /** The screen line first, accompanying words after; only that line when there are no accompanying words. */
    fun compose(id: String, words: String): String = listOf(line(id), words.trim()).filter(String::isNotEmpty).joinToString("\n")

    fun parse(text: String): Parsed {
        val screens = mutableListOf<String>()
        val rest = mutableListOf<String>()
        for (l in text.lines()) {
            val m = LINE.matchEntire(l.trim())
            if (m != null) screens += m.groupValues[1] else rest += l
        }
        return Parsed(screens, if (screens.isEmpty()) text.trim() else rest.joinToString("\n").trim())
    }

    fun has(text: String): Boolean = text.lineSequence().any { LINE.matches(it.trim()) }
}
