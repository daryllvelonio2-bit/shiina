package com.example.shiina.settings

import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.OpenAiCompatModel
import com.example.shiina.core.model.StreamingChatModel
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.model.ZenEnv
import com.example.shiina.core.model.ZenFreeErrors
import com.example.shiina.core.model.ZenFreePrompt
import com.example.shiina.core.model.ZenFreeTools
import com.example.shiina.core.model.ZenSessionIds
import com.example.shiina.files.sandbox.ZenFreeTransport
import com.example.shiina.files.sandbox.ZenFreeUnavailable
import okhttp3.OkHttpClient
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * A Zen free-tier chat model over the in-sandbox Bun forwarder — the app-side half of
 * Luna's proven free-direct method.
 *
 * Each call: ensure the forwarder is running ([ZenFreeTransport]), then delegate to a
 * core [OpenAiCompatModel] pointed at the loopback forwarder with the anonymous `public`
 * token, the official-client headers (fresh request id per call, one stable session id
 * per model instance), the generated system prompt (core [ZenFreePrompt] with this
 * sandbox's real, freshly generated env values), and the caller's tools plus any missing
 * Zen placeholder tools. The delegate is rebuilt per call so every attempt carries a
 * fresh `x-opencode-request`; it is a light object and keeps no cross-call state we need
 * (its rejected-field memory simply resets, at worst re-sending a field Zen then drops).
 *
 * Failures map through [ZenFreeErrors]: Zen's free-limit shape (a 429 whose stated reset
 * is hours out, or a body naming the free limit) becomes [ModelError.QuotaExceeded] —
 * non-retryable, instead of the core loop re-sending the identical request into a quota
 * that cannot reset for hours. A missing/unready transport surfaces as a 503
 * [ModelError.Server] carrying the plain reason (install opencode in the sandbox, turn
 * sandbox networking on, …).
 */
class ZenFreeModel(
    private val model: String,
    private val caps: Capabilities,
    private val http: OkHttpClient,
    private val reasoningEffort: String? = null,
    /** Factory/session headers from the caller; Zen's own headers win on conflicts. */
    private val callerHeaders: Map<String, String> = emptyMap(),
) : StreamingChatModel {

    override val capabilities: Capabilities get() = caps

    override val name: String get() = model
    override val providerName: String get() = "Free"

    /** One stable Zen session id for this model's lifetime (one run), minted in v2 shape. */
    private val sessionId: String = ZenSessionIds.newSessionId()

    private suspend fun delegate(): OpenAiCompatModel {
        val baseUrl = try {
            ZenFreeTransport.ensureStarted()
        } catch (e: ZenFreeUnavailable) {
            throw ModelError.Server(503, e.message)
        }
        val headers = callerHeaders + zenHeaders()
        return OpenAiCompatModel(
            baseUrl = baseUrl,
            apiKey = FREE_TOKEN,
            model = model,
            capabilities = caps,
            http = http,
            headers = headers,
            reasoningEffort = reasoningEffort,
        )
    }

    private fun zenHeaders(): Map<String, String> = mapOf(
        "User-Agent" to USER_AGENT,
        "x-opencode-client" to "cli",
        "x-opencode-project" to PROJECT_HASH,
        "x-opencode-session" to sessionId,
        "x-opencode-session-id" to sessionId,
        "x-session-affinity" to sessionId,
        "x-session-id" to sessionId,
        "x-opencode-request" to ZenSessionIds.newRequestId(),
    ).let { base ->
        // IMP-122: authenticate to the loopback forwarder with its
        // per-launch secret. ensureStarted() above (delegate()) has just
        // minted/returned the live forwarder, so activeSecret is set here.
        val secret = ZenFreeTransport.activeSecret
        if (secret.isNullOrBlank()) base else base + (ZenFreeTransport.SECRET_HEADER to secret)
    }

    /** Fresh env values per call: today's date, the sandbox workspace, its git state. */
    private fun currentEnv(): ZenEnv = ZenFreePrompt.gateSafe(
        ZenEnv(
            date = LocalDate.now().format(DATE_FORMAT),
            cwd = SANDBOX_CWD,
            workspaceRoot = SANDBOX_CWD,
            isGitRepo = ZenFreeTransport.isGitRepo(),
            platform = "linux",
        )
    )

    private fun shapedTools(tools: List<ToolSpec>): List<ToolSpec> = ZenFreeTools.withPlaceholders(tools)

    private fun shapedSystem(system: String): String =
        ZenFreePrompt.transformSystem(system, model, currentEnv())

    override suspend fun complete(
        system: String,
        messages: List<Message>,
        tools: List<ToolSpec>,
    ): ModelReply = try {
        delegate().complete(shapedSystem(system), messages, shapedTools(tools))
    } catch (e: ModelError) {
        throw ZenFreeErrors.map(e)
    }

    override suspend fun completeStreaming(
        system: String,
        messages: List<Message>,
        tools: List<ToolSpec>,
        onText: (String) -> Unit,
    ): ModelReply = try {
        delegate().completeStreaming(shapedSystem(system), messages, shapedTools(tools), onText)
    } catch (e: ModelError) {
        throw ZenFreeErrors.map(e)
    }

    companion object {
        /** The keyless token Zen's free tier answers to. Never a user's account key. */
        const val FREE_TOKEN = "public"

        /** The official client's identity on the wire. */
        const val USER_AGENT = "opencode/latest/2.5.0/cli"

        /**
         * Project affinity hash the proven Luna route sends. Zen's gate tolerates it
         * independent of the env block's working directory (probed), and matching Luna's
         * working value keeps the request fingerprint identical to the proven one.
         */
        const val PROJECT_HASH = "cdaf74b581a9027e75a6c79fccdc4e53911e0318"

        /** The sandbox workspace the transport (and therefore the env block) lives in. */
        const val SANDBOX_CWD = "/workspace"

        private val DATE_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("EEE MMM d yyyy", Locale.US)
    }
}
