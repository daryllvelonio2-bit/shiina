package com.example.shiina.core.screen.user

import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.UiElement
import com.example.shiina.core.screen.uistate.VisibleTextLine
import com.example.shiina.core.screen.uistate.normalize

/**
 * A stretch of text in the UI the default digital assistant receives (Android hands the foreground app's UI structure to the assistant, flattened into stretches of text):
 * [left]..[bottom] is its pixel position on screen; [secret] covers password boxes and the like and is not collected.
 */
data class AssistText(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int, val secret: Boolean = false)

/**
 * Turn the assistant's UI structure into on-screen text: the same set as capsule screenshots ([UserScreenText.lines]), except the text source is the UI structure the system hands the assistant instead of the accessibility tree.
 * A centre point falling off-screen (scrolled-out list items, other pages) does not count; [ocr] is text recognised when the structure has none (0-999), supplying only what the structure lacks, as with screenshots.
 */
object AssistScreenText {
    fun lines(texts: List<AssistText>, width: Int, height: Int, ocr: List<VisibleTextLine>? = null): Pair<List<ScreenLine>, Boolean> {
        val elements = texts.mapIndexedNotNull { i, t ->
            val name = t.text.trim()
            val cx = (t.left + t.right) / 2
            val cy = (t.top + t.bottom) / 2
            if (name.isEmpty() || cx !in 0 until width || cy !in 0 until height) return@mapIndexedNotNull null
            UiElement(
                ref = "@a$i", role = "text", name = name, centerX = cx, centerY = cy,
                bounds = listOf(normalize(t.left, width), normalize(t.top, height), normalize(t.right, width), normalize(t.bottom, height)),
                resourceId = null, clickable = false, editable = false, scrollable = false, secret = t.secret,
            )
        }
        return UserScreenText.lines(ScreenSnapshot("assist", null, elements, width, height), ocr)
    }
}
