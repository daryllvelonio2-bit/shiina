package com.example.shiina.core.model

import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * OpenAI Chat Completions compatible endpoints (DeepSeek/Qwen/Kimi/GLM/OpenRouter/local services, etc.). Differences live only in [capabilities].
 *
 * Providers place thinking content differently: `reasoning_content`, `reasoning`, or `content` as a chunked array with thinking in `thinking` blocks.
 * Received thinking records which endpoint and position it came from ([ReasoningVia], stored in [Part.Thinking.opaque]), and a request with tools puts it back exactly there:
 * some providers require thinking around tool calls to be replayed and reject requests without it. Only thinking received from this endpoint is replayed; other providers' thinking is never sent
 * (a provider that does not recognize the field never receives it). [reasoningField] is the thinking field stated in the model listing (`reasoning_content` or
 * `reasoning`): when stated, thinking of unknown origin (history stored by an older version) is replayed by it too.
 * With a thinking level selected, `reasoning_effort` is also sent; when the provider states no levels in its listing, no value is received here.
 *
 * The reply limit sends `max_tokens` only when the model facts state a limit ([OutputLimit.known]); unstated means the server default. Providers differ in what they accept
 * (the o-series accept only `max_completion_tokens`, some providers have their own caps). When the caller runs only one tool call per turn ([SingleToolCall])
 * a request with tools sends `parallel_tool_calls: false`, which many unofficial providers do not accept. When the server replies 400 naming such an optional field ([OPTIONAL_FIELDS]),
 * it is dropped and the request resent, and this model never sends it again (see [withoutRejectedFields]), so optional fields never fail a request.
 */
class OpenAiCompatModel(
    baseUrl: String,
    private val apiKey: String?,
    private val model: String,
    override val capabilities: Capabilities,
    private val http: OkHttpClient,
    reasoningField: String? = null,
    /** Headers sent with every request (client identity, the provider's session header, etc., see [ClientHeaders]); the adapter adds the Key header itself. */
    private val headers: Map<String, String> = emptyMap(),
    /** The thinking level the user selected (`reasoning_effort`); null sends nothing. */
    private val reasoningEffort: String? = null,
    private val keySupplier: (() -> String?)? = null,
    /** Each key's result is reported to the key pool for accounting: rejections (429/401/403) carry the HTTP status code, a success is reported too (see [KeyLedger]). */
    private val keyLedger: KeyLedger? = null,
    /**
     * False when this endpoint's streamed tool-call conversion drops arguments (NVIDIA NIM's
     * SGLang GLM parser streams object/array arguments through a lossy XML-to-JSON state machine):
     * tool calls then go non-streamed, whose whole-reply parse is complete. Text-only calls still
     * stream normally (see [completeStreaming]).
     */
    private val streamToolCalls: Boolean = true,
    /** Provider identity for rate-limit keying (IMP-159); empty keys by model name only. */
    private val providerNameValue: String = "",
) : StreamingChatModel {
    override val name: String get() = model
    override val providerName: String get() = providerNameValue
    private val endpoint = baseUrl.trimEnd('/') + "/chat/completions"
    private val declaredVia = ReasoningVia.ofField(reasoningField)
    private val json = ShiinaJson.lenientKeys
    private val maxTokens = OutputLimit.known(capabilities)
    /** Optional fields ([OPTIONAL_FIELDS]) the server rejected; never sent again. One model is built per task and may be used by several coroutines at once. */
    private val rejectedFields: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /**
     * This endpoint's non-streamed reply accepts "tool call intended" (`finishReason: tool_calls`) but cannot produce `tool_calls`
     * (the non-streamed channel conversion of compatible endpoints like AgentScope Platform is broken). Once set, all requests stream; the streamed channel is complete.
     */
    private val streamForToolCalls = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun resolveKey(): String? = keySupplier?.invoke()?.takeIf { it.isNotBlank() } ?: apiKey

    private companion object {
        val MARKABLE_ROLES = setOf("system", "user", "tool")
        val EPHEMERAL = buildJsonObject { put("type", "ephemeral") }
        /** The last SSE item: only receiving it counts as finished. */
        const val STREAM_DONE = "[DONE]"
        const val MAX_TOKENS = "max_tokens"
        const val PARALLEL_TOOL_CALLS = "parallel_tool_calls"
        /** Fields that are not needed to work and can be dropped when the server does not accept them. */
        val OPTIONAL_FIELDS = listOf(MAX_TOKENS, PARALLEL_TOOL_CALLS)
    }

    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
        // This endpoint accepts "tool call intended" but gives no tool_calls (see [streamForToolCalls]): the streamed channel is complete,
        // so resend streamed once and switch all later requests to streaming, wasting no more non-streamed requests.
        // Skipped when [streamToolCalls] is false: there the streamed channel is the broken one.
        if (streamToolCalls && streamForToolCalls.get()) return completeStreamingRequested(system, messages, tools) {}
        val reply = completeOnce(system, messages, tools)
        if (reply.stopReason == StopReason.ToolUse && reply.parts.none { it is Part.ToolCall }) {
            streamForToolCalls.set(true)
            return completeStreamingRequested(system, messages, tools) {}
        }
        return reply
    }

    /** One non-streamed request; when the reply is actually SSE, read it as a stream and reassemble. */
    private suspend fun completeOnce(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
        val single = SingleToolCall.active()
        val response = requestWithKeyRotation(::resolveKey, keyLedger, ::mapError) { key ->
            withoutRejectedFields(tools, single) { omit -> HttpSupport.execute(http, request(system, messages, tools, stream = false, omit = omit, single = single, key = key)) }
        }
        val (status, retryAfter, text) = response
        if (status !in 200..299) throw mapError(status, retryAfter, text)
        // Some compatible endpoints ignore OpenAI's defaults: they reply SSE even when streaming was not requested (common for self-hosted local/LAN services). Read as a stream and reassemble; never treat `data:` lines as bad JSON.
        if (!looksLikeEvents(text)) return parse(text)
        val stream = OpenAiStream({}, ::parseUsage, ::thinking)
        response.replay(eventsOf(text), stream::accept)
        return stream.finish()
    }

    override suspend fun completeStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
    ): ModelReply {
        // Tool calls go non-streamed where the streamed conversion loses arguments ([streamToolCalls]):
        // the whole reply arrives at once and is previewed in one piece. Only when the non-streamed
        // reply claims a tool call it cannot produce do we fall back to the streamed channel, once.
        if (!streamToolCalls && tools.isNotEmpty()) {
            val reply = completeOnce(system, messages, tools)
            reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
                .takeIf(String::isNotEmpty)?.let(onText)
            if (!(reply.stopReason == StopReason.ToolUse && reply.parts.none { it is Part.ToolCall })) return reply
            streamForToolCalls.set(true)
        }
        return completeStreamingRequested(system, messages, tools, onText)
    }

    /** One streamed request as asked for; the 400 fallback below may still switch a stream-capable endpoint to [complete]. */
    private suspend fun completeStreamingRequested(
        system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
    ): ModelReply {
        var stream = OpenAiStream(onText, ::parseUsage, ::thinking)
        val single = SingleToolCall.active()
        val response = requestWithKeyRotation(::resolveKey, keyLedger, ::mapError) { key ->
            withoutRejectedFields(tools, single) { omit ->
                stream = OpenAiStream(onText, ::parseUsage, ::thinking)
                var raw = HttpSupport.stream(http, request(system, messages, tools, stream = true, omit = omit, single = single, key = key), stream::accept)
                if (raw.status == 400 && raw.body.contains("stream_options")) {
                    // Some compatible endpoints can stream generation but have no usage option.
                    stream = OpenAiStream(onText, ::parseUsage, ::thinking)
                    raw = HttpSupport.stream(http, request(system, messages, tools, stream = true, includeUsage = false, omit = omit, single = single, key = key), stream::accept)
                }
                raw
            }
        }
        val (status, retryAfter, text) = response
        if (status !in 200..299) {
            // A compatible endpoint without streaming support can still complete tasks on the original path; but an endpoint already switched to streaming over missing non-streamed tool_calls
            // that fails on both paths reports the error directly -- never bounce between the two resending
            if (status == 400 && text.contains("stream", ignoreCase = true) && !streamForToolCalls.get()) {
                return complete(system, messages, tools).also {
                    it.parts.filterIsInstance<Part.Text>().joinToString("") { part -> part.text }.takeIf(String::isNotEmpty)?.let(onText)
                }
            }
            throw mapError(status, retryAfter, text)
        }
        if (text.isNotEmpty()) return parse(text).also { reply ->
            reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.takeIf(String::isNotEmpty)?.let(onText)
        }
        return stream.finish()
    }

    /**
     * Send once; when the server replies 400 naming an optional field carried this time ([OPTIONAL_FIELDS]) -- it does not accept the field, or a number exceeds this model's limit --
     * drop it and resend, never carrying it again and leaving the server default to apply. Each field is dropped at most once. [send] receives the fields to omit this time.
     */
    private suspend fun withoutRejectedFields(
        tools: List<ToolSpec>, single: Boolean, send: suspend (omit: Set<String>) -> RawResponse,
    ): RawResponse {
        val sent = OPTIONAL_FIELDS.filter { field ->
            when (field) {
                MAX_TOKENS -> maxTokens != null
                PARALLEL_TOOL_CALLS -> single && tools.isNotEmpty()
                else -> false
            }
        }
        while (true) {
            val omit = rejectedFields.toSet()
            val response = send(omit)
            if (response.status != 400) return response
            val named = sent.firstOrNull { it !in omit && response.body.contains(it) } ?: return response
            rejectedFields += named
        }
    }

    private suspend fun request(
        system: String, messages: List<Message>, tools: List<ToolSpec>, stream: Boolean, includeUsage: Boolean = true,
        omit: Set<String>, single: Boolean, key: String? = resolveKey(),
    ): Request {
        val payload = buildJsonObject {
            put("model", model)
            if (MAX_TOKENS !in omit) maxTokens?.let { put(MAX_TOKENS, it) }
            reasoningEffort?.let { put("reasoning_effort", it) }
            // Thinking is replayed only in requests with tools (thinking must continue step by step between tool calls); tool-free side calls do not need it
            val replayReasoning = tools.isNotEmpty()
            // Trailing uncached messages that change every time take no part in marking: the moving cache marker lands before them
            val stable = messages.size - messages.takeLastWhile { it.uncached }.size
            val wire = listOf(buildJsonObject { put("role", "system"); put("content", system) }) +
                messages.take(stable).flatMap { serialize(it, replayReasoning) }
            val tail = messages.drop(stable).flatMap { serialize(it, replayReasoning) }
            put("messages", JsonArray((if (capabilities.promptCaching == PromptCaching.Explicit) withCacheMarks(wire) else wire) + tail))
            if (tools.isNotEmpty()) putJsonArray("tools") { tools.forEach { add(toolJson(it)) } }
            if (single && tools.isNotEmpty() && PARALLEL_TOOL_CALLS !in omit) put(PARALLEL_TOOL_CALLS, false)
            if (stream) {
                put("stream", true)
                if (includeUsage) putJsonObject("stream_options") { put("include_usage", true) }
            } else {
                // State non-streaming explicitly: omitting it makes some compatible endpoints default to SSE replies
                put("stream", false)
            }
        }
        return Request.Builder().url(endpoint)
            .withHeaders(headers)
            .header("Accept", if (stream) "text/event-stream" else "application/json")
            .apply { if (!key.isNullOrEmpty()) headerOrReject("Authorization", "Bearer $key") }
            .postInference(InferenceProtocol.Chat, payload)
            .build()
    }

    /**
     * Explicit caching: mark the system prompt (identical every time), then the last markable message (caching the whole conversation up to here,
     * so the next request reuses the cache when its start matches). The server looks backward from the mark for a matching prefix, so earlier messages must never be rewritten.
     * String content is turned into a text block before marking; assistant messages (possibly tool calls only) are not marked.
     */
    private fun withCacheMarks(wire: List<JsonObject>): List<JsonObject> {
        val last = wire.indexOfLast { (it["role"] as? JsonPrimitive)?.contentOrNull in MARKABLE_ROLES && it["content"] !is JsonNull }
        return wire.mapIndexed { i, m -> if (i == 0 || i == last) marked(m) else m }
    }

    private fun marked(m: JsonObject): JsonObject {
        val blocks = when (val c = m["content"]) {
            is JsonPrimitive -> listOf(buildJsonObject { put("type", "text"); put("text", c.content) })
            is JsonArray -> c.map { it.jsonObject }
            else -> return m
        }
        if (blocks.isEmpty()) return m
        val withMark = blocks.dropLast(1) + JsonObject(blocks.last() + ("cache_control" to EPHEMERAL))
        return JsonObject(m + ("content" to JsonArray(withMark)))
    }

    private fun mapError(status: Int, retryAfter: String?, body: String): ModelError = ModelHttp.openAiError(status, retryAfter, body, model)

    private fun toolJson(t: ToolSpec): JsonObject = buildJsonObject {
        put("type", "function")
        putJsonObject("function") {
            put("name", t.name)
            put("description", t.description)
            put("parameters", try { json.parseToJsonElement(t.parametersJsonSchema) } catch (e: Exception) {
                throw IllegalArgumentException("The parameter schema of tool ${t.name} is not valid JSON", e)
            })
        }
    }

    /** One internal message may expand into several wire messages (each tool result gets its own; images can only go in user messages). */
    private fun serialize(m: Message, replayReasoning: Boolean): List<JsonObject> {
        if (m.role == Role.Assistant) return listOf(assistantJson(m, replayReasoning))
        val out = mutableListOf<JsonObject>()
        m.parts.filterIsInstance<Part.ToolResult>().forEach { r ->
            out += buildJsonObject {
                put("role", "tool"); put("tool_call_id", r.callId); put("content", r.content)
            }
        }
        val rest = m.parts.filter { it is Part.Text || it is Part.Image }
        if (rest.isNotEmpty()) {
            val role = if (m.role == Role.System) "system" else "user"
            val hasImage = rest.any { it is Part.Image }
            out += buildJsonObject {
                put("role", role)
                if (!hasImage) {
                    put("content", rest.joinToString("\n") { textOf(it) })
                } else {
                    putJsonArray("content") {
                        rest.forEach { p ->
                            add(buildJsonObject {
                                if (p is Part.Image) {
                                    put("type", "image_url")
                                    putJsonObject("image_url") { put("url", "data:${p.mime};base64,${p.pngBase64}") }
                                } else {
                                    put("type", "text"); put("text", textOf(p))
                                }
                            })
                        }
                    }
                }
            }
        }
        return out
    }

    private fun textOf(p: Part): String = when (p) {
        is Part.Text -> p.text
        is Part.Image -> ""
        else -> ""
    }

    /** A piece of received thinking: records this endpoint and the position it arrived in, so replay recognizes it. */
    private fun thinking(text: String, via: ReasoningVia) = Part.Thinking(text, via.tag(endpoint))

    /** The thinking in this assistant message that can be replayed to this endpoint, and where to put it back: received-here thinking by received position; unknown-origin thinking by the listing's stated field; null when neither. */
    private fun replayable(m: Message): Pair<String, ReasoningVia>? {
        val parts = m.parts.filterIsInstance<Part.Thinking>()
        val own = parts.mapNotNull { p -> ReasoningVia.of(p.opaque, endpoint)?.let { p.text to it } }
        if (own.isNotEmpty()) return own.joinToString("") { it.first } to own.first().second
        val declared = declaredVia ?: return null
        val untagged = parts.filter { it.opaque == null }.joinToString("") { it.text }
        return if (untagged.isEmpty()) null else untagged to declared
    }

    private fun assistantJson(m: Message, replayReasoning: Boolean): JsonObject {
        val text = m.parts.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
        val calls = m.parts.filterIsInstance<Part.ToolCall>()
        val replay = if (replayReasoning) replayable(m) else null
        return buildJsonObject {
            put("role", "assistant")
            when {
                // The chunked provider needs the whole message back verbatim: thinking blocks first, text blocks after
                replay?.second == ReasoningVia.ThinkingChunks -> putJsonArray("content") {
                    addJsonObject {
                        put("type", "thinking")
                        putJsonArray("thinking") { addJsonObject { put("type", "text"); put("text", replay.first) } }
                    }
                    if (text.isNotEmpty()) addJsonObject { put("type", "text"); put("text", text) }
                }
                text.isEmpty() && calls.isNotEmpty() -> put("content", JsonNull)
                else -> put("content", text)
            }
            replay?.second?.field?.let { put(it, replay.first) }
            if (calls.isNotEmpty()) putJsonArray("tool_calls") {
                calls.forEach { c ->
                    add(buildJsonObject {
                        put("id", c.id); put("type", "function")
                        putJsonObject("function") { put("name", c.name); put("arguments", ToolArgs.wire(c.argsJson)) }
                    })
                }
            }
        }
    }

    /** Whether the whole reply is SSE (item by item `data: ...`) or one JSON document. */
    private fun looksLikeEvents(body: String): Boolean {
        val head = body.trimStart()
        return head.startsWith("data:") || head.startsWith("event:")
    }

    /** Split a whole SSE reply into per-item events; content is already complete, so a missing end marker is synthesized and treated as a normal finish. */
    private fun eventsOf(body: String): List<String> {
        val out = mutableListOf<String>()
        val framer = SseFramer()
        body.lineSequence().forEach { line -> framer.feed(line)?.let { out += it } }
        framer.flush()?.let { out += it }
        if (out.lastOrNull() != STREAM_DONE) out += STREAM_DONE
        return out
    }

    private fun parse(text: String): ModelReply {
        try {
            val root = json.parseToJsonElement(text).jsonObject
            val choice = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: throw ModelError.BadResponse("Missing choices")
            val msg = choice["message"]?.jsonObject ?: throw ModelError.BadResponse("Missing message")
            val parts = mutableListOf<Part>()
            ReasoningVia.fields.firstNotNullOfOrNull { via ->
                (msg[via.field!!] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }?.let { it to via }
            }?.let { (t, via) -> parts += thinking(t, via) }
            // Some compatible endpoints (AgentScope Platform) use camelCase fields in non-streamed replies: the text is in `stringContent`,
            // and `content` is an empty string (not null), so take the first non-empty field
            val content = when (val c = msg["content"]) {
                is JsonPrimitive -> c.takeIf { !it.contentOrNull.isNullOrEmpty() } ?: msg["stringContent"]
                else -> c ?: msg["stringContent"]
            }
            when (content) {
                is JsonArray -> {
                    val chunks = ContentChunks.of(content)
                    if (chunks.thinking.isNotEmpty() && parts.isEmpty()) parts += thinking(chunks.thinking, ReasoningVia.ThinkingChunks)
                    if (chunks.text.isNotEmpty()) parts += Part.Text(chunks.text)
                }
                is JsonPrimitive -> content.contentOrNull?.takeIf { it.isNotEmpty() }?.let { parts += Part.Text(it) }
                else -> {}
            }
            ((msg["tool_calls"] ?: msg["toolCalls"]) as? JsonArray)?.forEach { el ->
                val c = el.jsonObject
                val fn = c["function"]!!.jsonObject
                parts += Part.ToolCall(
                    c["id"]!!.jsonPrimitive.content,
                    fn["name"]!!.jsonPrimitive.content,
                    // Some adapters give an empty string for a parameterless tool: treat it as `{}`, or the caller's JSON parsing fails
                    fn["arguments"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "{}",
                )
            }
            // Same as above: accept `finish_reason` and camelCase `finishReason`
            val finish = ((choice["finish_reason"] ?: choice["finishReason"]) as? JsonPrimitive)?.contentOrNull
            Refusal.check(finish == Refusal.CHAT_FINISH || !(msg["refusal"] as? JsonPrimitive)?.contentOrNull.isNullOrEmpty())
            val stop = when (finish) {
                "stop" -> StopReason.EndTurn
                "tool_calls", "function_call" -> StopReason.ToolUse
                "length" -> StopReason.MaxTokens
                else -> if (parts.any { it is Part.ToolCall }) StopReason.ToolUse else StopReason.Other
            }
            // Some models spit tool-call markup straight into the text: restore it to calls first, strip what cannot be restored, never hand markup garbage to the UI (see LeakedToolMarkup)
            return LeakedToolMarkup.repair(ModelReply(parts, stop, parseUsage(root["usage"])))
        } catch (e: ModelError) {
            throw e
        } catch (e: Exception) {
            throw ModelError.BadResponse(e.message.orEmpty().take(200), e)
        }
    }

    private fun parseUsage(el: JsonElement?): Usage? {
        val u = el as? JsonObject ?: return null
        // snake_case is OpenAI's spelling; camelCase (non-streamed replies like AgentScope Platform's) is accepted too
        fun int(o: JsonObject?, vararg keys: String): Int? =
            keys.firstNotNullOfOrNull { k -> (o?.get(k) as? JsonPrimitive)?.intOrNull }
        // Compatible APIs hit two field-name spellings; take whichever field is present
        val hit = int(u, "prompt_cache_hit_tokens")
        val miss = int(u, "prompt_cache_miss_tokens")
        val inT = int(u, "prompt_tokens", "promptTokens") ?: if (hit != null && miss != null) hit + miss else return null
        val outT = int(u, "completion_tokens", "completionTokens") ?: 0
        val detail = int(u["prompt_tokens_details"] as? JsonObject ?: u["promptTokensDetails"] as? JsonObject, "cached_tokens", "cachedTokens")
        val cached = maxOf(detail ?: 0, hit ?: 0).coerceAtMost(inT)
        // completion_tokens includes thinking; some providers report it separately in completion_tokens_details.reasoning_tokens
        val reasoning = (int(u["completion_tokens_details"] as? JsonObject ?: u["completionTokensDetails"] as? JsonObject, "reasoning_tokens", "reasoningTokens") ?: 0).coerceIn(0, outT)
        return Usage(inT, outT, cached, reasoning, cacheReported = detail != null || hit != null)
    }
}

/** A Chat Completions delta may split one tool's name and arguments across several frames. */
private class OpenAiStream(
    private val onText: (String) -> Unit,
    private val usageOf: (JsonElement?) -> Usage?,
    private val thinkingOf: (String, ReasoningVia) -> Part.Thinking,
) {
    private data class Call(val id: StringBuilder = StringBuilder(), val name: StringBuilder = StringBuilder(),
        val args: StringBuilder = StringBuilder())

    private val json = ShiinaJson.lenientKeys
    private val visible = StringBuilder()
    private val thinking = StringBuilder()
    private var thinkingVia: ReasoningVia? = null
    private val calls = sortedMapOf<Int, Call>()
    private var usage: Usage? = null
    private var reason: String? = null
    private var done = false
    private var chunks = 0
    private var refused = false

    fun accept(data: String): Boolean {
        if (data == "[DONE]") { done = true; return true }
        val root = try { json.parseToJsonElement(data).jsonObject }
        catch (e: Exception) { throw ModelError.BadResponse("Streamed response is not valid JSON", e, inStream = true) }
        // Some services reply 200 to a streamed request that fails right at the start; those must also join retries and failover by error type
        ModelHttp.streamError(root)?.let { throw it }
        chunks++
        usageOf(root["usage"])?.let { usage = it }
        val choice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return false
        (choice["finish_reason"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotEmpty)?.let { reason = it }
        val delta = choice["delta"] as? JsonObject ?: return false
        if (!(delta["refusal"] as? JsonPrimitive)?.contentOrNull.isNullOrEmpty()) refused = true
        ReasoningVia.fields.forEach { via ->
            (delta[via.field!!] as? JsonPrimitive)?.contentOrNull?.let { appendThinking(it, via) }
        }
        when (val content = delta["content"]) {
            is JsonArray -> {
                val chunks = ContentChunks.of(content)
                if (chunks.thinking.isNotEmpty()) appendThinking(chunks.thinking, ReasoningVia.ThinkingChunks)
                appendVisible(chunks.text)
            }
            is JsonPrimitive -> content.contentOrNull?.let(::appendVisible)
            else -> {}
        }
        (delta["tool_calls"] as? JsonArray)?.forEachIndexed { position, item ->
            val obj = item as? JsonObject ?: return@forEachIndexed
            // Some relays omit `index` on continuation chunks; the array position is the call's slot
            val index = (obj["index"] as? JsonPrimitive)?.intOrNull ?: position
            val call = calls.getOrPut(index, ::Call)
            (obj["id"] as? JsonPrimitive)?.contentOrNull?.let { appendFragment(call.id, it) }
            val fn = obj["function"] as? JsonObject
            (fn?.get("name") as? JsonPrimitive)?.contentOrNull?.let { appendFragment(call.name, it) }
            when (val arguments = fn?.get("arguments")) {
                is JsonPrimitive -> arguments.contentOrNull?.let { appendFragment(call.args, it) }
                // Some relays send the arguments object itself instead of its JSON string
                else -> arguments?.let { appendFragment(call.args, it.toString()) }
            }
        }
        return done
    }

    /**
     * Append one streamed fragment of a call's id, name or arguments. Sequential fragments append
     * as usual, but a fragment that repeats what is already accumulated -- or sends all of it again
     * plus more, as some gateways do in the final chunk -- replaces it instead of doubling it.
     */
    private fun appendFragment(accumulated: StringBuilder, fragment: String) {
        if (fragment.isEmpty()) return
        val current = accumulated.toString()
        when {
            current.isEmpty() -> accumulated.append(fragment)
            fragment == current -> Unit
            fragment.startsWith(current) -> { accumulated.clear(); accumulated.append(fragment) }
            else -> accumulated.append(fragment)
        }
    }

    /** Within one reply, thinking is recorded only at the first position it arrives in (one provider never moves it; when both fields are given, only one copy is kept). */
    private fun appendThinking(t: String, via: ReasoningVia) {
        if (t.isEmpty()) return
        if (thinkingVia == null) thinkingVia = via
        if (via == thinkingVia) thinking.append(t)
    }

    private fun appendVisible(t: String) {
        if (t.isEmpty()) return
        visible.append(t)
        // Previews are stripped too: when the model spits tool-call markup into the text, the user must not watch garbage stream past
        onText(LeakedToolMarkup.stripMarkup(visible.toString()))
    }

    fun finish(): ModelReply {
        // Receiving finish_reason completes the reply: some compatible endpoints never send [DONE]. Neither means the connection dropped midway
        if (!done && reason == null) throw ModelError.StreamCut()
        if (chunks == 0) throw ModelError.BadResponse("Streamed response has no content", inStream = true)
        Refusal.check(refused || reason == Refusal.CHAT_FINISH)
        val parts = buildList<Part> {
            thinkingVia?.takeIf { thinking.isNotEmpty() }?.let { add(thinkingOf(thinking.toString(), it)) }
            if (visible.isNotEmpty()) add(Part.Text(visible.toString()))
            calls.values.forEach { c ->
                if (c.name.isEmpty() || c.id.isEmpty()) throw ModelError.BadResponse("Tool call stream is missing a name or id", inStream = true)
                add(Part.ToolCall(c.id.toString(), c.name.toString(), c.args.toString().ifEmpty { "{}" }))
            }
        }
        val stop = when (reason) {
            "stop" -> StopReason.EndTurn
            "tool_calls", "function_call" -> StopReason.ToolUse
            "length" -> StopReason.MaxTokens
            else -> if (calls.isNotEmpty()) StopReason.ToolUse else StopReason.Other
        }
        return LeakedToolMarkup.repair(ModelReply(parts, stop, usage))
    }
}

/**
 * Where a compatible API puts thinking: [field] is the field name on the assistant message; [ThinkingChunks] means `content` is a chunked array with thinking in `thinking` blocks.
 * Stored in [Part.Thinking.opaque] as `{"endpoint":...,"via":...}`.
 */
internal enum class ReasoningVia(val wire: String, val field: String?) {
    ReasoningContent("reasoning_content", "reasoning_content"),
    Reasoning("reasoning", "reasoning"),
    ThinkingChunks("thinking_chunks", null);

    fun tag(endpoint: String): String = buildJsonObject { put("endpoint", endpoint); put("via", wire) }.toString()

    companion object {
        /** The message-field placements, recognized in this order (when both are given, `reasoning_content` wins). */
        val fields = listOf(ReasoningContent, Reasoning)

        fun ofField(name: String?): ReasoningVia? = fields.firstOrNull { it.field == name }

        /** When [opaque] is thinking received from [endpoint], gives its position; null for thinking from elsewhere or unrecognized. */
        fun of(opaque: String?, endpoint: String): ReasoningVia? {
            val o = opaque?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return null
            if ((o["endpoint"] as? JsonPrimitive)?.contentOrNull != endpoint) return null
            val via = (o["via"] as? JsonPrimitive)?.contentOrNull
            return entries.firstOrNull { it.wire == via }
        }
    }
}

/** When `content` is a chunked array: `text` blocks join into the reply, `thinking` blocks (containing `text` blocks) join into thinking. Other blocks are ignored. */
private class ContentChunks(val text: String, val thinking: String) {
    companion object {
        fun of(content: JsonArray): ContentChunks {
            val text = StringBuilder()
            val thinking = StringBuilder()
            content.forEach { el ->
                val c = el as? JsonObject ?: return@forEach
                when ((c["type"] as? JsonPrimitive)?.contentOrNull) {
                    "text" -> (c["text"] as? JsonPrimitive)?.contentOrNull?.let(text::append)
                    "thinking" -> when (val t = c["thinking"]) {
                        is JsonArray -> t.forEach { inner ->
                            ((inner as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull?.let(thinking::append)
                        }
                        is JsonPrimitive -> t.contentOrNull?.let(thinking::append)
                        else -> {}
                    }
                }
            }
            return ContentChunks(text.toString(), thinking.toString())
        }
    }
}
