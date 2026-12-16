package com.example.shiina.core.action

import com.example.shiina.core.safety.gate.IrreversibleDetector
import com.example.shiina.core.safety.gate.classify
import com.example.shiina.core.safety.gate.IrrevAction
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.UiElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What an element does is judged only by its own context (name, same line), not by the whole screen's text. */
class ElementContextRiskTest {
    private fun screen(vararg e: UiElement) = ScreenSnapshot("s1", "com.any", e.toList(), 1080, 2400)

    @Test fun aSearchPlaceholderNextToASendButtonIsStillASendBox() {
        val field = UiElement("@e1", "EditText", "Hello", 400, 0, listOf(0, 2200, 799, 2300), null, true, true, false, focused = true, placeholder = "Search or ask")
        val send = UiElement("@e2", "Button", "Send", 900, 0, listOf(800, 2200, 999, 2300), null, true, false, false)
        val enter = Json.parseToJsonElement("""{"text":"Hello","pressEnter":true}""").jsonObject
        assertEquals(IrrevAction.send, IrreversibleDetector.classify("phone_type_text", enter, screen(field, send))?.action)
        assertNull(IrreversibleDetector.classify("phone_type_text", enter, screen(field)))
    }
}
