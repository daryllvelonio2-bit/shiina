package com.example.shiina.core.tool

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** When coordinates tolerate [a,b], a non-finite midpoint must error instead of silently becoming 0. */
class ArgsCoordTest {
    private fun args(v: JsonElement) = Args(
        ToolDef("t", "d", mapOf("x" to JsonObject(emptyMap())), emptyList()),
        JsonObject(mapOf("x" to v)),
    )

    @Test fun nonFinitePairsAreRejectedInsteadOfSilentlyBecomingZero() {
        for (pair in listOf(
            JsonArray(listOf(JsonPrimitive("NaN"), JsonPrimitive(10))),
            JsonArray(listOf(JsonPrimitive(10), JsonPrimitive("NaN"))),
            JsonArray(listOf(JsonPrimitive("1e999"), JsonPrimitive("-1e999"))),
        )) assertThrows(ArgError::class.java) { args(pair).coord("x") }
    }

    @Test fun finitePairsStillUseTheirMidpoint() {
        assertEquals(500, args(JsonArray(listOf(JsonPrimitive(400), JsonPrimitive(600)))).coord("x"))
        assertEquals(250, args(JsonPrimitive(250)).coord("x"))
        assertThrows(ArgError::class.java) { args(JsonPrimitive("NaN")).coord("x") }
    }
}
