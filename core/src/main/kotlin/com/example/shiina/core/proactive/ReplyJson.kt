package com.example.shiina.core.proactive

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Reads proactive (triage, digest) model replies: only the last JSON value in the reply counts, that is the model's conclusion.
 * Earlier content (reasoning, restated notifications) does not count even if it contains answer-like objects: notifications are third-party text, and a restated "answer" may be an injection.
 * Pure functions; standard JSON only: unquoted values may only be numbers, true, false, null (kotlinx does not check this when reading a tree, so it is checked here),
 * and text ending in `[n1, n2]` is not an array.
 */
internal object ReplyJson {
    /** Replies longer than this are not read (the whole batch fails). */
    const val MAX_CHARS = 32_000
    /** At most this many starting points are tried when locating the trailing value; more than that counts as unreadable. */
    const val MAX_STARTS = 200

    private val strict = Json

    sealed interface Ending {
        /** The reply ends with this JSON object or array (the outermost one). */
        data class Value(val element: JsonElement) : Ending
        /** The reply does not end with a JSON value (last character is not `}` / `]`, or the trailing stretch does not parse as one value). */
        data object None : Ending
        /** Too many starting points, tried incompletely: treat as unreadable. */
        data object GaveUp : Ending
    }

    /** Trims surrounding whitespace, a leading code-fence line (``` or ```json) and a trailing ```, then trims again. Each end is looked at separately (when reasoning precedes the fence, there is no opening fence). */
    fun normalise(raw: String): String {
        var s = raw.trim()
        if (s.startsWith(FENCE)) {
            val nl = s.indexOf('\n')
            val tag = (if (nl < 0) s else s.substring(0, nl)).substring(FENCE.length).trim()
            if (tag.isEmpty() || tag.equals("json", ignoreCase = true)) s = if (nl < 0) "" else s.substring(nl + 1)
        }
        s = s.trimEnd()
        if (s.endsWith(FENCE)) s = s.substring(0, s.length - FENCE.length)
        return s.trim()
    }

    /**
     * The JSON value [text] (already [normalise]d) ends with: ending in `}` finds the outermost object ending exactly at the end; ending in `]` finds the outermost array.
     * Tries each `{` / `[` from left to right; the first one whose span to the end is exactly such a value wins; at most [MAX_STARTS] tries.
     */
    fun ending(text: String): Ending {
        val open = when (text.lastOrNull()) {
            '}' -> '{'
            ']' -> '['
            else -> return Ending.None
        }
        var tried = 0
        var from = text.indexOf(open)
        while (from >= 0) {
            if (++tried > MAX_STARTS) return Ending.GaveUp
            val e = try { strict.parseToJsonElement(text.substring(from)) } catch (e: Exception) { null }
            if (e != null && (if (open == '{') e is JsonObject else e is JsonArray) && standard(e)) return Ending.Value(e)
            from = text.indexOf(open, from + 1)
        }
        return Ending.None
    }

    private const val FENCE = "```"

    private val NUMBER = Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")

    /** Unquoted values are all numbers, true, false, or null. Not recursive (deep nesting cannot overflow the stack). */
    private fun standard(root: JsonElement): Boolean {
        val stack = ArrayDeque<JsonElement>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            when (val e = stack.removeLast()) {
                is JsonObject -> e.values.forEach(stack::addLast)
                is JsonArray -> e.forEach(stack::addLast)
                is JsonPrimitive -> if (!e.isString && e.content != "true" && e.content != "false" && e.content != "null" &&
                    !NUMBER.matches(e.content)) return false
            }
        }
        return true
    }
}
