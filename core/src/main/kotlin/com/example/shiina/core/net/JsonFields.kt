package com.example.shiina.core.net

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Return the field if it is a JSON string; numbers, booleans, null, objects, and arrays count as absent. */
internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** Return the text of any JSON primitive value (numbers and booleans included, without checking whether it is a string); null, objects, and arrays count as absent. */
internal fun JsonObject.scalar(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

/** Parse into a JSON object using this [Json] configuration; return null for invalid JSON or a non-object top level. */
internal fun Json.jsonObjectOrNull(text: String): JsonObject? =
    try { parseToJsonElement(text) as? JsonObject } catch (e: Exception) { null }
