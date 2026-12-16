package com.example.shiina.core.model

import com.example.shiina.core.net.jsonObjectOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Reading the JSON a model was asked to return (verification verdicts, route matches, memory changes...). Models return it in different shapes: wrapped in code fences, with sentences around it,
 * thinking first and then the answer, an object followed by a braced explanation, keys in different cases or spellings. All of that is tolerated here;
 * when it still cannot be read, ask once more, explicitly JSON only ([completeParsed]).
 */
object ModelJson {
    private val lenient = Json { isLenient = true; ignoreUnknownKeys = true }

    /** The first balanced-brace fragment in the reply that reads as a JSON object (braces inside strings do not count); null when there is none. */
    fun firstObject(text: String): JsonObject? {
        var from = text.indexOf('{')
        while (from >= 0) {
            val end = balancedEnd(text, from)
            if (end > from) {
                val obj = lenient.jsonObjectOrNull(text.substring(from, end + 1))
                if (obj != null) return obj
            }
            from = text.indexOf('{', from + 1)
        }
        return null
    }

    /** From the { at [start], the position of its balancing }; -1 when unbalanced. */
    private fun balancedEnd(s: String, start: Int): Int {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until s.length) {
            val c = s[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> if (--depth == 0) return i
            }
        }
        return -1
    }

    /** Before comparing key names, drop case, underscores, hyphens, and spaces (verdict, Verdict, final_verdict and the like). */
    private fun key(k: String) = k.lowercase().filter { it.isLetterOrDigit() }

    /** Look up [names] in order (spelling differences count as the same); null when none is present. */
    fun JsonObject.field(vararg names: String): JsonElement? {
        for (n in names) {
            this[n]?.let { return it }
            val want = key(n)
            entries.firstOrNull { key(it.key) == want }?.let { return it.value }
        }
        return null
    }

    /** The follow-up sentence sent when the first reply could not be read. */
    const val JSON_ONLY = "The previous reply could not be read as JSON. Output only one JSON object, with no code fence markers and no other text, in the format given in the system prompt."

    /**
     * Call the model once and read the reply with [parse]; when unreadable, append that reply and [JSON_ONLY] and ask once more. Null when both attempts fail.
     * Model errors (exceptions) are thrown to the caller as usual.
     */
    suspend fun <T : Any> completeParsed(model: ChatModel, system: String, messages: List<Message>, parse: (String) -> T?): T? {
        val first = model.complete(system, messages, emptyList())
        val firstText = first.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
        parse(firstText)?.let { return it }
        val retry = messages + Message(Role.Assistant, listOf(Part.Text(firstText.ifBlank { "(empty)" })), Author.Shiina) +
            Message(Role.User, listOf(Part.Text(JSON_ONLY)), Author.Shiina)
        val second = model.complete(system, retry, emptyList())
        return parse(second.parts.filterIsInstance<Part.Text>().joinToString("") { it.text })
    }
}
