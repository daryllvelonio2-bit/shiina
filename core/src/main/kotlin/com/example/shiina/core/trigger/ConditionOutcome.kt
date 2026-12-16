package com.example.shiina.core.trigger

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** Machine result of a condition check; unparseable and failed checks must never count as the condition being unmet. */
sealed interface ConditionOutcome {
    /** [value] is the key value to compare against next time (e.g. "at least ¥620"); null when the check gave none. */
    data class Checked(val met: Boolean, val evidence: String?, val value: String? = null) : ConditionOutcome
    data class Error(val reason: String) : ConditionOutcome

    companion object {
        const val VALUE_MAX = 80
        private const val EVIDENCE_MAX = 500

        fun parse(answer: String): ConditionOutcome {
            val raw = answer.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
            val body = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                ?: return Error("the condition check returned nothing readable")
            val met = (body["met"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
                ?: return Error("the condition check result is missing the met status")
            val evidence = text(body["evidence"])?.let { cut(it, EVIDENCE_MAX) }
            val value = text(body["value"])?.let(::normalize)?.ifEmpty { null }
            return Checked(met, evidence, value)
        }

        /** Strings, numbers and booleans are taken as-is; JSON null, objects and arrays count as absent. */
        private fun text(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content

        private val FORMAT = Regex("\\p{Cf}")
        // Android regex (ICU) does not accept inline flags like (?U); \p{Z} catches fullwidth spaces, no-break spaces and line/paragraph separators
        private val BLANK = Regex("[\\s\\p{Cc}\\p{Z}]+")

        /** Observed values reach the plans page and the next check instruction: format characters are removed, whitespace and control characters collapse into one space, and the text is cut by code point to [VALUE_MAX]. */
        private fun normalize(raw: String): String {
            val flat = raw.replace(FORMAT, "").replace(BLANK, " ").trim()
            return cut(flat, VALUE_MAX).trimEnd()
        }

        /** Cuts by code point to [max]; surrogate pairs such as emoji are never split in half. */
        private fun cut(s: String, max: Int): String =
            if (s.codePointCount(0, s.length) <= max) s else s.substring(0, s.offsetByCodePoints(0, max))
    }
}
