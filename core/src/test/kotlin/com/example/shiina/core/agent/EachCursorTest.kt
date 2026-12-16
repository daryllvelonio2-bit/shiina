package com.example.shiina.core.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Q1 prototype verification: can a stable key (contentKey = role|name) "recognize the same item across snapshots and skip what is done"?
 *
 * Element structure follows real screen-read results (ref/role/name/center/bounds); only ref/role/name are read here -- center/bounds
 * belong to positioning at actual tap time and do not participate in the dedup key. "Ref reassignment" between snapshots simulates real behavior (refs are reassigned on every screen read).
 */
class EachCursorTest {

    private val cursor = EachCursor()

    private fun el(ref: String, role: String, name: String): JsonObject = buildJsonObject {
        put("ref", JsonPrimitive(ref))
        put("role", JsonPrimitive(role))
        put("name", JsonPrimitive(name))
    }

    /** The same list read twice: refs all reshuffled, but contentKey stays consistent across snapshots. */
    @Test
    fun refsChangeAcrossSnapshotsButContentKeysStayStable() {
        val first = cursor.match(
            listOf(el("@e1", "ViewGroup", "Java engineer"), el("@e2", "ViewGroup", "Product manager"), el("@e3", "ViewGroup", "Operations")),
            role = "ViewGroup", text = null,
        )
        val second = cursor.match(
            listOf(el("@e9", "ViewGroup", "Java engineer"), el("@e4", "ViewGroup", "Product manager"), el("@e7", "ViewGroup", "Operations")),
            role = "ViewGroup", text = null,
        )
        // refs changed (exactly why refs cannot be keys)
        assertEquals(listOf("@e1", "@e2", "@e3"), first.map { it.ref })
        assertEquals(listOf("@e9", "@e4", "@e7"), second.map { it.ref })
        // but the stable key is consistent across snapshots
        assertEquals(first.map { it.contentKey }, second.map { it.contentKey })
        assertEquals(listOf("ViewGroup|Java engineer", "ViewGroup|Product manager", "ViewGroup|Operations"), first.map { it.contentKey })
    }

    /** Same-named entries within one snapshot are distinguished by ordinal: no duplicates, none missed. */
    @Test
    fun identicalNamesGetOrdinalWithinSnapshot() {
        val items = cursor.match(
            listOf(el("@e1", "ViewGroup", "Operations"), el("@e2", "ViewGroup", "Operations"), el("@e3", "ViewGroup", "Product manager")),
            role = "ViewGroup", text = null,
        )
        // identical contentKeys (content is indistinguishable), so ordinal is the only way to tell them apart within one screen
        assertEquals(listOf("ViewGroup|Operations", "ViewGroup|Operations", "ViewGroup|Product manager"), items.map { it.contentKey })
        assertEquals(listOf(0, 1, 0), items.map { it.ordinal })
    }

    /** Filter entries by text: only match names containing the keyword, ignore the rest. */
    @Test
    fun matchFiltersByText() {
        val items = cursor.match(
            listOf(el("@e1", "Button", "Say hello"), el("@e2", "ViewGroup", "Java engineer · Say hello"), el("@e3", "Button", "Say hello")),
            role = "Button", text = "Say hello",
        )
        assertEquals(listOf("@e1", "@e3"), items.map { it.ref })
        assertEquals(listOf(0, 1), items.map { it.ordinal })
    }

    /** Taps must land on a clickable ancestor: actionRef wins over the element's own ref (when a non-clickable text node is hit, ref is that non-clickable one). */
    @Test
    fun actionRefPreferredOverOwnRef() {
        val items = cursor.match(
            listOf(buildJsonObject {
                put("ref", JsonPrimitive("@t1"))
                put("actionRef", JsonPrimitive("@e1"))
                put("role", JsonPrimitive("TextView"))
                put("name", JsonPrimitive("Say hello"))
            }),
            role = null, text = null,
        )
        assertEquals(listOf("@e1"), items.map { it.ref })
    }
}
