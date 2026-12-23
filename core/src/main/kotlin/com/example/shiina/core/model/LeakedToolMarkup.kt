package com.example.shiina.core.model

import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Some models spit tool-call markup that belongs on the `tool_calls` channel straight into the text:
 * DeepSeek V3.2 / V4 DSML (`<fullwidth-bar DSML fullwidth-bar invoke name="...">...`), and Qwen-style `<tool_call>{...}</tool_call>`.
 * Shown as-is in the UI it is a mess of `<DSML calls>` garbage, and it would be recorded into history as text.
 *
 * Two things happen here, restore first, then strip:
 * 1. Anything restorable becomes a tool call (parameters converted to strings or JSON values by the `string` flag) and runs through the tool engine as usual;
 * 2. Unrestorable DSML keeps only the text outside the markup, with the markup stripped; unrestorable `<tool_call>` blocks are left as-is,
 *    for AgentLoop's leaked-call check (LeakedToolCall) to bounce once, instead of handing them out as the answer.
 *
 * Nothing changes unless markup really appears in the text; a normal answer is not touched by a single character (see the changed check in [repair]).
 * A paired `<tool_call>` block in an answer whose content is valid call JSON is treated as a call -- a deliberate trade-off:
 * showing markup garbage to the user costs more; calling a nonexistent tool still gets the usual error from the tool engine.
 */
object LeakedToolMarkup {
    data class Invocation(val name: String, val argsJson: String)

    /** [text] is the text left after stripping markup; [calls] are the tool calls restored from the markup (possibly empty). */
    data class Scan(val text: String, val calls: List<Invocation>)

    /** The bar comes in two forms: fullwidth (U+FF5C, written as an escape here) and halfwidth `|`, and leaks write one or two of them. */
    private const val B = "[\uFF5C|]"

    private fun bars(prefix: String) = prefix + B + "{1,2}\\s*DSML\\s*" + B + "{1,2}"

    private val INVOKE = Regex(
        bars("<") + "\\s*invoke\\s+name\\s*=\\s*\"([^\"]*)\"\\s*>(.*?)</" + B + "{1,2}\\s*DSML\\s*" + B + "{1,2}\\s*invoke\\s*>",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val PARAM = Regex(
        bars("<") + "\\s*parameter\\s+name\\s*=\\s*\"([^\"]*)\"(?:\\s+string\\s*=\\s*\"(true|false)\")?\\s*>(.*?)</" +
            B + "{1,2}\\s*DSML\\s*" + B + "{1,2}\\s*parameter\\s*>",
        RegexOption.DOT_MATCHES_ALL,
    )

    /** Any remaining paired or stray markup (outer `calls`, `function_calls`, and the like) is removed wholesale. */
    private val TAG = Regex("</?" + B + "{1,2}\\s*DSML\\s*" + B + "{1,2}[^>]*>")

    /** Qwen-style: `<tool_call>{"name":...,"arguments":...}</tool_call>`. */
    private val TOOL_CALL_BLOCK = Regex(
        "<tool_call>\\s*(.*?)\\s*</tool_call>",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val PIPE_TOOL_CALL_BLOCK = Regex(
        "<" + B + "{1,2}tool_call" + B + "{1,2}\\s*>(.*?)</" + B + "{1,2}tool_call" + B + "{1,2}\\s*>",
        RegexOption.DOT_MATCHES_ALL,
    )

    private val json = ShiinaJson.lenientKeys

    /**
     * Common mid-stream: markup that only just started (`<` + bar, `<` + bars + `DSML`, and so on).
     * Only a half-markup starting with a bar followed by the first letters of DSML counts; ordinary text does not match (a passage like `a<b talking about DSML` is not markup).
     */
    private val PARTIAL_TAIL = Regex("^/?" + B + "{1,2}\\s*(?:D(?:S(?:M(?:L.*)?)?)?)?$", RegexOption.DOT_MATCHES_ALL)

    /** For streamed previews: strip whatever partial markup has arrived with each frame, so the user never watches garbage flash past. */
    fun stripMarkup(text: String): String = scan(text).text

    /** Scan a piece of text: strip markup, restore calls. With no markup, returns it as-is and no calls. */
    fun scan(text: String): Scan {
        if (text.isEmpty()) return Scan(text, emptyList())
        var rest = text
        val calls = mutableListOf<Invocation>()

        // 1. DSML: extract whole invoke blocks first, parameters by parameter
        if (rest.contains("DSML", ignoreCase = true)) {
            for (m in INVOKE.findAll(rest)) {
                val name = m.groupValues[1].trim()
                if (name.isEmpty()) continue
                calls += Invocation(name, paramsJson(m.groupValues[2]))
            }
            if (calls.isNotEmpty()) rest = rest.replace(INVOKE, " ")
            rest = TAG.replace(rest, " ")
        }

        // 2. <tool_call>{...}</tool_call> (the content is JSON, one object or a group)
        rest = extractJsonBlocks(rest, TOOL_CALL_BLOCK, calls)
        rest = extractJsonBlocks(rest, PIPE_TOOL_CALL_BLOCK, calls)

        // Streamed preview: also hide a trailing half-markup that has not fully arrived (bar + bars + DSML..., etc.)
        val lt = rest.lastIndexOf('<')
        if (lt >= 0) {
            val tail = rest.substring(lt + 1)
            if (!tail.contains('>') && PARTIAL_TAIL.matches(tail)) {
                rest = rest.substring(0, lt)
            }
        }
        if (calls.isEmpty() && rest == text) return Scan(text, emptyList())
        // Tidy up blank lines left behind by stripped markup; newlines inside the text itself are untouched
        rest = rest.lines().joinToString("\n") { it.trimEnd() }.replace(Regex("\n{3,}"), "\n\n").trim()
        return Scan(rest, calls)
    }

    /** Clean the text of a reply; when calls are restored, add [Part.ToolCall] and mark the ending as ToolUse. */
    fun repair(reply: ModelReply): ModelReply {
        if (reply.parts.none { it is Part.Text || it is Part.Thinking }) return reply
        val out = mutableListOf<Part>()
        val calls = mutableListOf<Part.ToolCall>()
        var changed = false
        for (p in reply.parts) {
            if (p is Part.Thinking) {
                // Markup leaked into thinking content is only stripped, never treated as a call: calls are only recognized in the text
                val cleaned = stripMarkup(p.text)
                if (cleaned != p.text) changed = true
                if (cleaned.isNotEmpty()) out += Part.Thinking(cleaned)
                continue
            }
            if (p !is Part.Text) {
                out += p
                continue
            }
            val scan = scan(p.text)
            if (scan.text != p.text || scan.calls.isNotEmpty()) changed = true
            if (scan.text.isNotEmpty()) out += Part.Text(scan.text)
            scan.calls.forEach { c -> calls += Part.ToolCall(callId(c, calls.size), c.name, c.argsJson) }
        }
        if (!changed) return reply
        out += calls
        return ModelReply(out, if (calls.isEmpty()) reply.stopReason else StopReason.ToolUse, reply.usage)
    }

    /** Parameter block -> tool-argument JSON. `string="false"` values are taken as JSON values, the rest as strings. */
    private fun paramsJson(block: String): String {
        if (PARAM.find(block) == null) return "{}"
        return buildJsonObject {
            for (m in PARAM.findAll(block)) {
                val name = m.groupValues[1].trim()
                if (name.isEmpty()) continue
                val raw = m.groupValues[3]
                val isString = m.groupValues[2] != "false"
                put(name, if (isString) JsonPrimitive(raw) else jsonValue(raw))
            }
        }.toString()
    }

    private fun jsonValue(raw: String) = try {
        json.parseToJsonElement(raw)
    } catch (e: Exception) {
        JsonPrimitive(raw)
    }

    /** A stable call id from name + arguments (disambiguated by index within one message), with no randomness, so tests are deterministic. */
    private fun callId(c: Invocation, index: Int): String =
        "leaked_" + Integer.toHexString((c.name + "\u0000" + c.argsJson).hashCode()) + "_" + index

    private fun extractJsonBlocks(text: String, block: Regex, calls: MutableList<Invocation>): String {
        // Only strip blocks that restore to calls; unrestorable ones stay as-is for AgentLoop's leaked-call check (LeakedToolCall) to bounce,
        // so stripping cannot leave only a lead-in sentence like "let me check" to be handed out as the final answer
        return block.replace(text) { m ->
            val found = invocationsOf(m.groupValues[1])
            if (found.isEmpty()) m.value else " ".also { calls += found }
        }
    }

    private fun invocationsOf(body: String): List<Invocation> {
        val element = try {
            json.parseToJsonElement(body)
        } catch (e: Exception) {
            return emptyList()
        }
        val items = when (element) {
            is JsonArray -> element.toList()
            is JsonObject -> listOf(element)
            else -> return emptyList()
        }
        return items.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (name.isEmpty()) return@mapNotNull null
            val args = obj["arguments"] ?: obj["parameters"]
            Invocation(name, when (args) {
                null -> "{}"
                is JsonPrimitive -> (args as JsonPrimitive).contentOrNull ?: "{}"
                else -> args.toString()
            })
        }
    }
}
