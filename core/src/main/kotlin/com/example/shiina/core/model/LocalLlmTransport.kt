package com.example.shiina.core.model

import com.example.shiina.core.ShiinaJson
import com.example.shiina.core.net.readBoundedErrorString
import com.example.shiina.core.net.readBoundedString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * IMP-189: honest offline local LLM transport for a loopback (or LAN) HTTP
 * server — Ollama, the llama.cpp server, LM Studio, or any OpenAI-compatible
 * endpoint the user runs themselves. Nothing here needs a key, a cloud
 * account, or a new dependency: only the OkHttp client the app already has.
 *
 * The transport is deliberately narrower than [OpenAiCompatModel]:
 *
 * - Chat completions use the native streaming endpoint when the server
 *   offers one (Ollama `POST /api/chat`, llama.cpp server OpenAI-compatible
 *   `POST /v1/chat/completions` with `stream: true`), falling back to the
 *   non-streamed OpenAI-compatible request. Ollama's native `/api/chat`
 *   is preferred when the base URL is the default Ollama loopback port,
 *   because its reply shape (`message.content`, NDJSON stream) is stable
 *   across Ollama versions; every other base URL uses the OpenAI-compatible
 *   wire shape that llama.cpp and LM Studio both speak.
 * - [health] probes `GET /api/version` (Ollama) or `GET /v1/models`
 *   (llama.cpp / LM Studio / generic) and [listModels] reads the same
 *   listings. When nothing answers, the failure says so plainly — the
 *   transport never invents a reply, a model list, or a "connected"
 *   state that did not happen.
 *
 * This class does not bundle a GGUF or MediaPipe runtime. The
 * `sandbox` transport seam in `ProviderModelFactory` stays honest about
 * that; this transport only covers a server the user already runs.
 *
 * Tool calls and vision are not claimed: local servers disagree wildly
 * about both, so replies here are plain text. A caller that needs tools
 * keeps using the OpenAI-compatible adapter for that provider row.
 */
class LocalLlmTransport(
    private val http: OkHttpClient,
    /** Base URL as stored, for example `http://127.0.0.1:11434/v1` or `http://127.0.0.1:11434`. */
    val baseUrl: String,
    /** Display name used only in error text and rate-limit keying. */
    val providerName: String = "Local / On-device",
) {
    /** Outcome of one [health] probe. [detail] is human-readable and honest either way. */
    sealed interface Health {
        /** The server answered; [flavour] says which listing answered (`ollama`, `openai-compat`, or a version string). */
        data class Up(val flavour: String) : Health

        /** Nothing usable answered; [detail] says what was tried and the plain reason. */
        data class Down(val detail: String) : Health
    }

    /** One model the server itself listed. */
    data class LocalModel(val id: String, val sizeBytes: Long? = null)

    private val base = baseUrl.trim().trimEnd('/')

    /** True when [base] is the default Ollama loopback address (native api paths preferred). */
    val prefersOllamaNative: Boolean get() = OLLAMA_HOSTS.any { it in base.lowercase() }

    /** Server root without a trailing `/v1`, for native Ollama paths. */
    private val root: String get() = base.removeSuffix("/v1").trimEnd('/')

    /**
     * Probe the server: Ollama `GET /api/version` first, then the
     * OpenAI-compatible `GET /v1/models`. Either answering means the
     * server is up; both failing is reported as [Health.Down] with the
     * plain underlying reason (connection refused, timeout, bad JSON,
     * HTTP status) — never a guess.
     */
    suspend fun health(): Health = withContext(Dispatchers.IO) {
        val ollama = probeOllamaVersion()
        if (ollama != null) return@withContext Health.Up(ollama)
        val compat = probeCompatModels()
        if (compat) return@withContext Health.Up("openai-compat")
        Health.Down(
            "No local LLM server answered at $base. " +
                "Start Ollama (`ollama serve`), llama.cpp (`llama-server`), or LM Studio on this device, " +
                "or point this provider at the address where your server runs.",
        )
    }

    private suspend fun probeOllamaVersion(): String? = runCatching {
        val response = get("$root/api/version") ?: return null
        if (response.first !in 200..299) return null
        val text = response.second.trim()
        if (text.isEmpty()) return null
        runCatching {
            val obj = ShiinaJson.lenientKeys.parseToJsonElement(text).jsonObject
            obj["version"]?.let { runCatching { it.toString().trim('"') }.getOrNull() }
                ?: obj.toString().take(80)
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: text.take(80)
    }.getOrNull()

    private suspend fun probeCompatModels(): Boolean = runCatching {
        val response = get("$base/models") ?: return false
        response.first in 200..299 && parseModelIds(response.second).isNotEmpty()
    }.getOrDefault(false)

    /**
     * Models the server itself lists, in server order, deduped. Ollama's
     * native `GET /api/tags` is tried first on the default Ollama address;
     * the OpenAI-compatible `GET /v1/models` is the fallback everywhere
     * (llama.cpp server and LM Studio both serve it, Ollama serves it too
     * under `/v1`). An empty or unreachable server yields an empty list —
     * the caller decides whether that is fatal; nothing is invented here.
     */
    suspend fun listModels(): List<LocalModel> = withContext(Dispatchers.IO) {
        val native = if (prefersOllamaNative) runCatching { ollamaTags() }.getOrNull() else null
        if (!native.isNullOrEmpty()) return@withContext native
        val compat = runCatching { compatModels() }.getOrNull()
        compat.orEmpty()
    }

    private suspend fun ollamaTags(): List<LocalModel> {
        val (status, text) = get("$root/api/tags") ?: return emptyList()
        if (status !in 200..299) return emptyList()
        val models = runCatching {
            ShiinaJson.lenientKeys.parseToJsonElement(text).jsonObject["models"] as? JsonArray
        }.getOrNull() ?: return emptyList()
        return models.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull ?: (obj["model"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val size = runCatching { obj["size"]?.toString()?.toLongOrNull() }.getOrNull()
            LocalModel(name.trim(), size)
        }.filter { it.id.isNotBlank() }.distinctBy { it.id }
    }

    private suspend fun compatModels(): List<LocalModel> {
        val (status, text) = get("$base/models") ?: return emptyList()
        if (status !in 200..299) return emptyList()
        return parseModelIds(text).map { LocalModel(it) }
    }

    /** Ids from an OpenAI-compatible `GET /models` body (`data[]` or `models[]`, each with `id`). Pure. */
    fun parseModelIds(body: String): List<String> = runCatching {
        val obj = ShiinaJson.lenientKeys.parseToJsonElement(body).jsonObject
        val arr = (obj["data"] ?: obj["models"]) as? JsonArray ?: return emptyList()
        arr.mapNotNull { ((it as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { id -> id.isNotBlank() } }
            .distinct()
    }.getOrDefault(emptyList())

    /**
     * One chat completion against the local server, streamed when the
     * server supports it. [system] and [messages] carry the same shapes
     * the core adapters use; the reply is accumulated text — tool calls
     * and reasoning channels are intentionally not interpreted here (see
     * the class note). [onText] receives the full visible text so far,
     * matching [StreamingChatModel.completeStreaming].
     *
     * Throws [LocalTransportException] with a plain reason when nothing
     * answers, the server errors, or the reply cannot be read. Callers
     * surface that text; nothing is retried silently forever (#189: a
     * missing server must look missing).
     */
    suspend fun completeChat(
        system: String,
        messages: List<Message>,
        model: String,
        onText: (String) -> Unit = {},
    ): String = withContext(Dispatchers.IO) {
        val modelId = model.trim()
        if (modelId.isEmpty()) throw LocalTransportException("No local model was named. Pick a model the local server lists, or type one.")
        val wire = wireMessages(system, messages)
        if (prefersOllamaNative) {
            runCatching { ollamaChat(modelId, wire, onText) }.getOrElse { nativeError ->
                // Ollama also serves the OpenAI-compatible shape; a native
                // failure (for example an older Ollama build) falls back
                // once to /v1 before giving up — the error stays honest if
                // that fails too.
                runCatching { compatChat(modelId, wire, onText) }
                    .getOrElse { throw nativeError }
            }
        } else {
            compatChat(modelId, wire, onText)
        }
    }

    /** Plain-text messages in wire order: system first (when non-blank), then each history message's text. */
    fun wireMessages(system: String, messages: List<Message>): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        if (system.isNotBlank()) out += "system" to system
        for (m in messages) {
            val text = m.parts.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
            if (text.isNotBlank()) out += m.role.name.lowercase() to text
        }
        return out
    }

    private suspend fun ollamaChat(
        model: String,
        wire: List<Pair<String, String>>,
        onText: (String) -> Unit,
    ): String {
        val body = buildString {
            append("{\"model\":"); append(quoted(model))
            append(",\"stream\":true,\"messages\":[")
            wire.forEachIndexed { i, (role, text) ->
                if (i > 0) append(',')
                append("{\"role\":"); append(quoted(role)); append(",\"content\":"); append(quoted(text)); append('}')
            }
            append("]}")
        }
        val (status, text) = post("$root/api/chat", body) { req -> req }
            ?: throw LocalTransportException(unreachableText("$root/api/chat"))
        if (status !in 200..299) throw LocalTransportException(httpErrorText(status, text))
        // NDJSON: one JSON object per line; the cumulative text is the
        // concatenation of every line's message.content.
        val acc = StringBuilder()
        for (line in text.lineSequence()) {
            val t = line.trim()
            if (t.isEmpty()) continue
            val chunk = runCatching {
                val obj = ShiinaJson.lenientKeys.parseToJsonElement(t).jsonObject
                ((obj["message"] as? JsonObject)?.get("content") as? JsonPrimitive)?.contentOrNull
            }.getOrNull().orEmpty()
            if (chunk.isNotEmpty()) {
                acc.append(chunk)
                onText(acc.toString())
            }
        }
        val done = acc.toString()
        if (done.isBlank()) {
            // Some Ollama builds answer non-streamed despite stream:true in
            // odd proxy setups; accept a single-object reply shape too.
            val single = runCatching {
                val obj = ShiinaJson.lenientKeys.parseToJsonElement(text).jsonObject
                ((obj["message"] as? JsonObject)?.get("content") as? JsonPrimitive)?.contentOrNull
            }.getOrNull()
            if (!single.isNullOrBlank()) {
                onText(single)
                return single
            }
            throw LocalTransportException("The local server answered with no text. Check that model '$model' is installed there.")
        }
        return done
    }

    private suspend fun compatChat(
        model: String,
        wire: List<Pair<String, String>>,
        onText: (String) -> Unit,
    ): String {
        val body = buildString {
            append("{\"model\":"); append(quoted(model))
            append(",\"stream\":true,\"messages\":[")
            wire.forEachIndexed { i, (role, text) ->
                if (i > 0) append(',')
                append("{\"role\":"); append(quoted(role)); append(",\"content\":"); append(quoted(text)); append('}')
            }
            append("]}")
        }
        val (status, text) = post("$base/chat/completions", body) { req -> req }
            ?: throw LocalTransportException(unreachableText("$base/chat/completions"))
        if (status !in 200..299) throw LocalTransportException(httpErrorText(status, text))
        val acc = StringBuilder()
        var sawStream = false
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim().removePrefix("data:").trim()
            if (line.isEmpty() || line == "[DONE]") continue
            sawStream = true
            val chunk = runCatching {
                val obj = ShiinaJson.lenientKeys.parseToJsonElement(line).jsonObject
                val choices = obj["choices"] as? JsonArray
                val first = choices?.firstOrNull() as? JsonObject
                val delta = first?.get("delta") as? JsonObject
                (delta?.get("content") as? JsonPrimitive)?.contentOrNull
                    ?: ((first?.get("message") as? JsonObject)?.get("content") as? JsonPrimitive)?.contentOrNull
            }.getOrNull().orEmpty()
            if (chunk.isNotEmpty()) {
                acc.append(chunk)
                onText(acc.toString())
            }
        }
        if (!sawStream) {
            // One-shot JSON reply ({choices:[{message:{content}}]}).
            val single = runCatching {
                val obj = ShiinaJson.lenientKeys.parseToJsonElement(text).jsonObject
                val choices = obj["choices"] as? JsonArray
                val first = choices?.firstOrNull() as? JsonObject
                ((first?.get("message") as? JsonObject)?.get("content") as? JsonPrimitive)?.contentOrNull
                    ?: (first?.get("text") as? JsonPrimitive)?.contentOrNull
            }.getOrNull()
            if (!single.isNullOrBlank()) {
                onText(single)
                return single
            }
        }
        val done = acc.toString()
        if (done.isBlank()) {
            throw LocalTransportException("The local server answered with no text. Check that model '$model' is installed there.")
        }
        return done
    }

    // -- minimal HTTP helpers (OkHttp already on the classpath) -------------

    private suspend fun get(url: String): Pair<Int, String>? = runCatching {
        val request = Request.Builder().url(url).get().build()
        http.newCall(request).execute().use { resp ->
            // IMP-014: capped reads — success at 4 MB, error bodies at 64 KB; never an unbounded body.string().
            resp.code to (if (resp.code in 200..299) resp.body.readBoundedString().orEmpty() else resp.body.readBoundedErrorString())
        }
    }.getOrNull()

    private suspend fun post(
        url: String,
        jsonBody: String,
        configure: (Request.Builder) -> Request.Builder,
    ): Pair<Int, String>? = runCatching {
        val media = "application/json; charset=utf-8".toMediaType()
        val request = configure(Request.Builder().url(url).post(jsonBody.toRequestBody(media))).build()
        http.newCall(request).execute().use { resp ->
            // IMP-014: capped reads — success at 4 MB, error bodies at 64 KB; never an unbounded body.string().
            resp.code to (if (resp.code in 200..299) resp.body.readBoundedString().orEmpty() else resp.body.readBoundedErrorString())
        }
    }.getOrNull()

    private fun quoted(value: String): String = buildString {
        append('"')
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '' -> append("\\f")
                else -> if (ch.code < 0x20) append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
        append('"')
    }

    private fun httpErrorText(status: Int, body: String): String {
        val hint = body.trim().take(240).ifBlank { "no detail from the server" }
        return when (status) {
            404 -> "The local server has no such model or path (HTTP 404): $hint. Pull the model there first (for example `ollama pull <model>`), or fix the base URL."
            401, 403 -> "The local server refused the request (HTTP $status): $hint. A local server behind a password must be reachable without one here, or use a provider row with a key."
            else -> "The local server answered HTTP $status: $hint"
        }
    }

    private fun unreachableText(url: String): String =
        "Could not reach the local server at $url. Nothing answered there — start Ollama, llama.cpp, or LM Studio on this device, or fix the base URL. ($providerName)"

    companion object {
        /** Default Ollama loopback hosts whose native `/api` paths this transport prefers. */
        val OLLAMA_HOSTS = listOf("127.0.0.1:11434", "localhost:11434")

        /** Default base URL for a local Ollama server (OpenAI-compatible surface). */
        const val DEFAULT_BASE_URL = "http://127.0.0.1:11434/v1"

        /** Short connect/read patience for probes: a loopback server either answers fast or is not there. */
        fun probeClient(base: OkHttpClient): OkHttpClient =
            base.newBuilder()
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .callTimeout(8, TimeUnit.SECONDS)
                .build()

        /** True for failures that plainly mean "nothing is listening there". Pure. */
        fun isUnreachable(e: Throwable): Boolean = when (e) {
            is ConnectException, is UnknownHostException, is SocketTimeoutException -> true
            else -> e.cause?.let { isUnreachable(it) } ?: false
        }
    }

    /** A local-transport failure with a plain, surfaceable reason. */
    class LocalTransportException(message: String) : Exception(message)
}
