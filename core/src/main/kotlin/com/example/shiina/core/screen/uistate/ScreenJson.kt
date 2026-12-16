package com.example.shiina.core.screen.uistate

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object ScreenJson {
    /**
     * The element array for observe; center is converted to the same 0-999 grid as tap coordinates (pixels are used only inside the port); bounds becomes size=[width,height] (same grid, saving two redundant corner coordinates); returns the array and how many elements were truncated.
     * State bits (states, editable, scrollable, focused, secret) normally ride along with the window tree ([UiTreeJson]); when a snapshot has no window tree (web), they are written on the elements,
     * otherwise the model cannot tell what is checked, what is tappable, or what scrolls. Link targets (href) exist only on the web and are always written.
     * Long-press-only rows (#1242 onwards also get entries, carrying refs in the window tree) stay in the table themselves, so refs in the tree all line up;
     * they have no name and are not tappable, and [UiElement.meaningful] does not count them (element counts for effect and quality judgments are unchanged).
     */
    fun elements(s: ScreenSnapshot, maxElements: Int): Pair<JsonArray, Int> {
        val all = s.elements.filter { it.meaningful || it.longClickable }
        val ownStates = s.windows.isEmpty()
        val arr = buildJsonArray {
            for (e in all.take(maxElements)) add(buildJsonObject {
                put("ref", e.ref)
                put("role", e.role)
                put("name", e.name)
                put("center", buildJsonObject { put("x", normalize(e.centerX, s.width)); put("y", normalize(e.centerY, s.height)) })
                if (e.bounds.size == 4) put("size", JsonArray(listOf(JsonPrimitive(e.bounds[2] - e.bounds[0]), JsonPrimitive(e.bounds[3] - e.bounds[1]))))
                e.resourceId?.let { put("resourceId", it) }
                if (e.hint) put("hint", true)
                if (ownStates) {
                    val states = UiStates.ALL.filter { it in e.states }
                    if (states.isNotEmpty()) put("states", JsonArray(states.map(::JsonPrimitive)))
                    if (e.editable) put("editable", true)
                    if (e.scrollable) put("scrollable", true)
                    if (e.longClickable) put("longClickable", true)
                    if (e.focused) put("focused", true)
                    if (e.secret) put("secret", true)
                }
                e.href?.let { put("href", it) }
            })
        }
        return arr to (all.size - arr.size).coerceAtLeast(0)
    }
}
