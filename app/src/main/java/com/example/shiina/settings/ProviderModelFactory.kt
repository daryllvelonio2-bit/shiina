package com.example.shiina.settings

import android.content.Context
import com.example.shiina.core.agent.GroupPool
import com.example.shiina.core.agent.GroupWeights
import com.example.shiina.core.agent.ModelHealthRegistry
import com.example.shiina.core.agent.PoolMember
import com.example.shiina.core.agent.StickyTable
import com.example.shiina.core.model.AnthropicModel
import com.example.shiina.core.model.Author
import com.example.shiina.core.model.BearerToken
import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.ClientHeaders
import com.example.shiina.core.model.GeminiModel
import com.example.shiina.core.model.KeyPoolManager
import com.example.shiina.core.model.ListedModel
import com.example.shiina.core.model.LocalChatModel
import com.example.shiina.core.model.ListFailure
import com.example.shiina.core.model.LocalLlmTransport
import com.example.shiina.core.model.MemberKey
import com.example.shiina.core.model.ModelCatalog
import com.example.shiina.core.model.ModelFacts
import com.example.shiina.core.model.ModelGroup
import com.example.shiina.core.model.ModelListResult
import com.example.shiina.core.model.ModelSession
import com.example.shiina.core.model.OpenAiCompatModel
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.ResponsesModel
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ZenFreeCatalog
import com.example.shiina.core.net.NetProxy
import com.example.shiina.files.sandbox.ZenFreeTransport
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Shiina's Phase-1 equivalent of Shiina's ProviderModelFactory: builds a real
 * core [ChatModel] from a persisted [StoredProvider]. Shiina's factory resolves
 * roles, fallbacks, metering and key pools on top of the same adapters; here
 * there is one provider + one model, picked by [resolve] (or a saved model
 * group as a core pool via [buildGroupPool], P4/P39), and the adapter
 * mapping is copied straight from Shiina's `adapter()`:
 *
 * - Anthropic vendor  -> [AnthropicModel]        (Messages API)
 * - Google/Gemini     -> [GeminiModel]           (generateContent)
 * - OpenAI official   -> [ResponsesModel]        (Responses API, BearerToken.fixed)
 * - NVIDIA NIM        -> [OpenAiCompatModel]     (integrate.api.nvidia.com, Bearer)
 * - Zen free tier     -> [ZenFreeModel]          (in-sandbox Bun forwarder, `public` token)
 * - everything else   -> [OpenAiCompatModel]     (Chat Completions compatible)
 *
 * Subscription-account sessions (P37, [AccountStore]: ChatGPT / xAI /
 * OpenRouter) build real chat models through [buildAccountModel] /
 * [resolveAccount]: ChatGPT and xAI ride the core `ResponsesModel` with the
 * refreshable core bearer tokens (`ChatGptTokens` / `AccountTokens`, saved
 * back sealed on refresh), OpenRouter rides its obtained API key like any
 * key provider. [resolve]/[resolvedForModel] resolve saved providers
 * first, then fall through to a signed-in account owning the wanted model
 * ([resolveAccountFallback], P37 consumption wired 2026-12-16).
 *
 * Wave 11E wiring: the client goes through [NetProxy.shared] (the persisted
 * network-proxy setting, P48), and every saved key — the primary plus any
 * pooled extras, comma/newline separated in the one key field — rotates
 * through the core [KeyPoolManager] (P41): a key the upstream rejects
 * (429/401/403) is cooled down or exhausted in the pool and the request
 * retries with the next key. One key keeps the old fixed-key behaviour.
 *
 * Capabilities come from Shiina's ProviderPresets defaults per kind, with the
 * output-token limit filled from [ModelFacts] by base URL + model, exactly as
 * Shiina's adapter() does when the config has none.
 */
object ProviderModelFactory {

    const val KIND_OPENAI_COMPAT = "OpenAiCompat"
    const val KIND_ANTHROPIC = "Anthropic"
    const val KIND_GEMINI = "Gemini"
    const val KIND_OPENAI_RESPONSES = "OpenAiResponses"
    const val KIND_NVIDIA_NIM = "NvidiaNim"

    /**
     * IMP-189: offline local LLM. No native GGUF/MediaPipe runtime ships
     * in this build, so "Local / On-device" is honestly two transport
     * seams:
     * - [LOCAL_TRANSPORT_LOOPBACK]: an Ollama/llama.cpp server already
     *   running on this device at 127.0.0.1:11434 (or a user URL) —
     *   real calls, no key, works offline once that server is up. Chat
     *   rides the core [LocalChatModel] over [LocalLlmTransport]
     *   (Ollama native streaming on the default address, OpenAI-compatible
     *   streaming elsewhere); calls that need tools use
     *   [OpenAiCompatModel] over the same base URL, below.
     * - [LOCAL_TRANSPORT_SANDBOX]: a GGUF runner inside the sandbox —
     *   the seam exists (settings + factory branch) but the runtime is
     *   not bundled, so building it fails honestly with
     *   [LocalRuntimeUnavailable] instead of pretending to chat.
     * Either way nothing is faked: a missing loopback server surfaces
     * as the transport's own plain network error.
     */
    const val KIND_LOCAL = "Local"

    /** Display name of the local provider everywhere in visuals. */
    const val LOCAL_PROVIDER_NAME = "Local / On-device"

    /** Default loopback endpoint for a local Ollama/llama.cpp server. */
    const val LOCAL_BASE_URL = "http://127.0.0.1:11434/v1"

    /** Transport seam: loopback HTTP server (Ollama/llama.cpp). */
    const val LOCAL_TRANSPORT_LOOPBACK = "loopback"

    /** Transport seam: bundled in-sandbox GGUF runner (not shipped in this build). */
    const val LOCAL_TRANSPORT_SANDBOX = "sandbox"

    /** Thrown when a local build needs the in-sandbox runtime, which this build does not bundle. */
    class LocalRuntimeUnavailable(val transport: String) :
        IllegalStateException("Local LLM transport '$transport' is not bundled in this build; use the loopback server transport.")

    /** Whether [transport] runs without a bundled native runtime in this build. */
    fun localTransportAvailable(transport: String): Boolean = transport == LOCAL_TRANSPORT_LOOPBACK

    /**
     * Zen's anonymous free tier ("Free (in sandbox)"): [ZenFreeModel] over the
     * in-sandbox Bun forwarder ([ZenFreeTransport]). The stored base URL is only the
     * form preset / kind inference signal — calls go to the loopback forwarder, and the
     * stored key is ignored (the route always sends the keyless `public` token).
     * Display name is [FREE_PROVIDER_NAME] ("Free"); picker tags read "From sandbox"
     * (see [FreeProvider]). No name/key form: picking Free saves directly.
     */
    const val KIND_ZEN_FREE = "ZenFree"

    /** Display name of the free provider everywhere in visuals. */
    const val FREE_PROVIDER_NAME = "Free"

    /** Picker tag for free models (every model picker). */
    const val FREE_TAG = "From sandbox"

    const val NVIDIA_NIM_BASE_URL = "https://integrate.api.nvidia.com/v1"

    /** Zen's inference endpoint the forwarder targets; also the preset's form URL. */
    const val ZEN_FREE_BASE_URL = "https://opencode.ai/inference/openai/v1"

    /** Starter ids saved when the user skips the fetch ("save anyway"); a successful fetch replaces these. */
    val NVIDIA_NIM_DEFAULT_MODELS = listOf(
        "meta/llama-3.3-70b-instruct",
        "nvidia/llama-3.3-nemotron-super-49b-v1.5",
        "nvidia/llama-3.1-nemotron-ultra-253b-v1",
        "deepseek-ai/deepseek-v3.2",
        "meta/llama-3.1-8b-instruct",
    )

    /** Shiina's global default read timeout (DEFAULT_MODEL_READ_TIMEOUT_SECONDS). */
    private const val READ_TIMEOUT_SECONDS = 120L

    /**
     * The one app HTTP client: the shared proxy-aware client (P48) with Shiina's
     * model timeouts. Built off [NetProxy.shared] so the persisted proxy
     * setting actually routes model/catalogue traffic; an unset proxy is a
     * plain direct connection.
     */
    private val http: OkHttpClient by lazy {
        NetProxy.shared.client(
            NetProxy.shared.base().newBuilder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS),
        )
    }

    /**
     * Process-wide core pool state (P4/P39): member health/cooldown is keyed
     * by (provider, model) and shared across runs and groups, sticky
     * conversation→member pins survive run rebuilds, and weighted-group
     * rotation state is per group id. All three are in-memory only (core
     * clears them on process restart), exactly as core documents.
     */
    private val groupHealth = ModelHealthRegistry()
    private val groupSticky = StickyTable()
    private val groupWeights = GroupWeights()

    /**
     * The shared proxy-aware client, for core clients built outside this
     * factory (account sign-in, decision models, web search — P37/P38/P49),
     * so every app HTTP path goes through the same [NetProxy.shared] source.
     */
    fun httpClient(): OkHttpClient = http

    /** User-Agent every factory-built model carries when a [ModelSession] is supplied (see [headersFor]). */
    const val USER_AGENT = "Shiina"

    /**
     * The [ModelSession] for one conversation run (core `ModelSession.of`):
     * stable per conversation id and opaque (the raw id is never sent). A
     * null/blank id is a no-conversation call (connection test, catalogue)
     * and gets a fresh session, exactly as core documents.
     */
    fun sessionFor(conversationId: String?): ModelSession =
        if (conversationId.isNullOrBlank()) ModelSession.fresh() else ModelSession.of(conversationId)

    /**
     * Per-request headers for [session] via core [ClientHeaders] (User-Agent
     * plus [sessionHeader] when the provider declares one). A null session
     * gives an empty map — the exact pre-session behaviour of every factory
     * build, so existing callers are unchanged until they pass a session.
     */
    fun headersFor(
        session: ModelSession?,
        sessionHeader: String?,
        userAgent: String = USER_AGENT,
    ): Map<String, String> = session?.let { ClientHeaders.of(userAgent, sessionHeader, it) } ?: emptyMap()

    data class Resolved(val provider: StoredProvider, val model: String, val chatModel: ChatModel)

    /**
     * Picks the provider + model for a chat send: the per-chat override wins,
     * then the persisted main model, then the first saved provider's first
     * model. Returns null when no provider has been saved yet.
     */
    fun resolve(context: Context, overrideModel: String?): Resolved? {
        ZenFreeTransport.bind(context)
        val providers = ProviderStore.load(context)
        val wanted = overrideModel?.takeIf { it.isNotBlank() }
            ?: ProviderStore.loadMainModel(context)
        // P37 consumption: a wanted model no saved provider lists may belong
        // to a signed-in account (ChatGPT/xAI/OpenRouter) — those models are
        // never in ProviderStore lists, so resolve them here before the
        // first-provider substitution below can mask the pick.
        if (wanted != null && providers.none { wanted in it.models }) {
            resolveAccountFallback(context, wanted)?.let { return it }
        }
        // P37: no saved provider at all — a signed-in account's saved pick
        // (blank wanted falls back to it in resolveAccount) is the only
        // honest model left; never a guess.
        if (providers.isEmpty()) return resolveAccountFallback(context, wanted)
        val provider = wanted?.let { w -> providers.firstOrNull { w in it.models } }
            ?: providers.first()
        val model = wanted?.takeIf { provider.models.contains(it) || providers.any { p -> it in p.models } }
            ?: wanted
            ?: provider.models.firstOrNull()
            ?: defaultModelFor(kindOf(provider))
        return Resolved(provider, model, build(provider, model))
    }

    /** P58: like [resolve] but the built model carries [reasoningEffort] (null = no field sent) and [headers]. */
    fun resolve(
        context: Context,
        overrideModel: String?,
        reasoningEffort: String?,
        headers: Map<String, String> = emptyMap(),
    ): Resolved? {
        ZenFreeTransport.bind(context)
        val providers = ProviderStore.load(context)
        val wanted = overrideModel?.takeIf { it.isNotBlank() }
            ?: ProviderStore.loadMainModel(context)
        // P37 consumption (see the two-arg resolve): signed-in account
        // fallthrough before any saved-provider substitution.
        if (wanted != null && providers.none { wanted in it.models }) {
            resolveAccountFallback(context, wanted, reasoningEffort, headers)?.let { return it }
        }
        // P37: no saved provider at all — the signed-in account pick path
        // (see the two-arg resolve).
        if (providers.isEmpty()) return resolveAccountFallback(context, wanted, reasoningEffort, headers)
        val provider = wanted?.let { w -> providers.firstOrNull { w in it.models } }
            ?: providers.first()
        val model = wanted?.takeIf { provider.models.contains(it) || providers.any { p -> it in p.models } }
            ?: wanted
            ?: provider.models.firstOrNull()
            ?: defaultModelFor(kindOf(provider))
        return Resolved(provider, model, build(provider, model, reasoningEffort, headers))
    }

    /**
     * P4: the built model for one saved model id (the provider listing it
     * wins), or null when no saved provider lists it — never a guess.
     */
    fun resolvedForModel(
        context: Context,
        modelId: String?,
        reasoningEffort: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): Resolved? {
        ZenFreeTransport.bind(context)
        // P37: no saved provider lists it — a signed-in account may own it.
        val wanted = modelFor(ProviderStore.load(context), modelId)
            ?: return resolveAccountFallback(context, modelId, reasoningEffort, headers)
        val provider = ProviderStore.providerForModel(context, wanted) ?: return null
        return Resolved(provider, wanted, build(provider, wanted, reasoningEffort, headers))
    }

    /** Capabilities a built model for [provider]/[model] would carry (group gates). */
    fun capabilitiesForModel(provider: StoredProvider, model: String): Capabilities {
        // IMP-189: a provider saved with the sandbox transport seam refuses
        // honestly (no bundled GGUF runtime) instead of falling through to a
        // network adapter that would mislabel the failure.
        if (provider.kind == LOCAL_TRANSPORT_SANDBOX) throw LocalRuntimeUnavailable(LOCAL_TRANSPORT_SANDBOX)
        val kind = kindOf(provider)
        val caps = capabilitiesFor(kind, baseUrlFor(kind, provider.baseUrl), model)
        // IMP-189: the plain-text local model actually built for this row
        // carries no tools/vision (see [localCapabilities]); the group gate
        // must see that same answer, or a local member passes the main-role
        // tool gate and then never calls a tool. (A reasoning-effort build
        // rides the compat adapter instead, but this gate has no effort.)
        return if (kind == KIND_LOCAL && localTransportOf(provider) == LOCAL_TRANSPORT_LOOPBACK) {
            localCapabilities(caps)
        } else {
            caps
        }
    }

    /**
     * P4/P39: the core [GroupPool] for a saved [group] over already-resolved
     * [picks] — the ModelPool consumption point for group-backed roles.
     * Each pick becomes a pool member (stable `MemberKey(provider, model)`,
     * the member's priority/weight/costRank, its own reasoning effort via
     * [buildModel]); picks whose model cannot be built are skipped. Returns
     * null when no pick builds. [stickyKey] pins a sticky group to one
     * member per conversation (`"<groupId>/<conversationId>"`); null = a new
     * member may be chosen per call sequence. Health/sticky/weighted state
     * is the process-wide state above, shared across runs.
     *
     * The pool is a real [ChatModel]: `ModelCaller`/`ModelRouter` consume it
     * through `asPool()` (per-need member filtering, strategy ordering,
     * health cooldowns, failover), and bypass calls (judge, stage planner,
     * route matching) call it directly with core's own member failover.
     * Session headers ([headersFor]) reach pool members through a custom
     * [buildModel] that calls [build] with them; the default builder sends
     * none, as before.
     */
    fun buildGroupPool(
        group: ModelGroup,
        picks: List<RolePick>,
        stickyKey: String?,
        buildModel: (RolePick) -> ChatModel = { build(it.provider, it.model, it.reasoningEffort) },
    ): GroupPool? {
        val members = picks.mapNotNull { pick ->
            runCatching {
                PoolMember(
                    key = MemberKey(pick.provider.name, pick.model),
                    model = buildModel(pick),
                    priority = pick.priority,
                    weight = pick.weight,
                    costRank = pick.costRank,
                    providerName = pick.provider.name,
                )
            }.getOrNull()
        }
        if (members.isEmpty()) return null
        return GroupPool(group, members, groupHealth, groupSticky, stickyKey, groupWeights.forGroup(group.id))
    }

    /** [buildGroupPool] resolving [group] against [providers] first (`RoleChoices.resolveGroup`). */
    fun buildGroupPool(
        group: ModelGroup,
        providers: List<StoredProvider>,
        stickyKey: String?,
        roleEffort: String? = null,
        buildModel: (RolePick) -> ChatModel = { build(it.provider, it.model, it.reasoningEffort) },
    ): GroupPool? = buildGroupPool(
        group, RoleChoices.resolveGroup(group, providers, roleEffort), stickyKey, buildModel,
    )

    fun kindOf(provider: StoredProvider): String = kindOf(provider.kind, provider.name, provider.baseUrl)

    /**
     * P58 + P41: build the model for [provider]/[model] with [reasoningEffort]
     * (null sends no effort field) AND the saved key pool — every adapter
     * accepts both parameters, so the effort path rotates keys exactly like
     * the default path instead of silently pinning the primary key.
     * [headers] (from [headersFor]/[sessionFor]) ride every request exactly
     * as core's adapters document; empty (the default) sends nothing extra.
     */
    fun build(
        provider: StoredProvider,
        model: String,
        reasoningEffort: String?,
        headers: Map<String, String> = emptyMap(),
    ): ChatModel {
        // IMP-189: the sandbox transport seam refuses honestly before any
        // kind inference can relabel it (a provider saved with kind="sandbox"
        // must never fall through to the loopback OpenAI-compat adapter).
        if (localTransportOf(provider) == LOCAL_TRANSPORT_SANDBOX) throw LocalRuntimeUnavailable(LOCAL_TRANSPORT_SANDBOX)
        val kind = kindOf(provider)
        val baseUrl = baseUrlFor(kind, provider.baseUrl)
        val caps = capabilitiesFor(kind, baseUrl, model)
        val key = provider.apiKey.trim()
        val poolKeys = keyPoolKeys(provider)
        return when (kind) {
            // IMP-189: local / on-device. The loopback seam speaks to a
            // server on this device with no key: plain chat rides the
            // core LocalChatModel (Ollama native / OpenAI-compatible
            // streaming, honest errors when nothing answers); the
            // sandbox seam has no bundled runtime and refuses honestly.
            KIND_LOCAL -> {
                val transport = localTransportOf(provider)
                if (!localTransportAvailable(transport)) throw LocalRuntimeUnavailable(transport)
                localChatModel(provider, model, caps, reasoningEffort, headers)
            }
            // Zen free tier: the in-sandbox Bun forwarder ([ZenFreeModel]) — the stored
            // key and base URL are ignored; the route always sends `public` to Zen's
            // inference endpoint through the forwarder's loopback port.
            KIND_ZEN_FREE -> ZenFreeModel(
                model = model,
                caps = caps,
                http = http,
                reasoningEffort = reasoningEffort,
                callerHeaders = headers,
            )
            KIND_ANTHROPIC -> AnthropicModel(
                baseUrl, key, model, caps, http,
                headers = headers,
                reasoningEffort = reasoningEffort,
                keySupplier = poolSupplier(provider.name, poolKeys),
                keyLedger = poolLedger(provider.name, poolKeys),
                providerNameValue = provider.name,
            )
            KIND_GEMINI -> GeminiModel(
                baseUrl, key, model, caps, http,
                headers = headers,
                reasoningEffort = reasoningEffort,
                keySupplier = poolSupplier(provider.name, poolKeys),
                keyLedger = poolLedger(provider.name, poolKeys),
                providerNameValue = provider.name,
            )
            KIND_OPENAI_RESPONSES -> ResponsesModel(
                baseUrl, BearerToken.fixed(key.ifBlank { null }), model, caps, http,
                headers = headers,
                reasoningEffort = reasoningEffort,
                keySupplier = poolSupplier(provider.name, poolKeys),
                keyLedger = poolLedger(provider.name, poolKeys),
                providerNameValue = provider.name,
            )
            // NVIDIA NIM (and generic OpenAI-compatible endpoints) speak Chat Completions with a Bearer key.
            else -> OpenAiCompatModel(
                baseUrl, key.ifBlank { null }, model, caps, http,
                headers = headers,
                reasoningEffort = reasoningEffort,
                keySupplier = poolSupplier(provider.name, poolKeys),
                keyLedger = poolLedger(provider.name, poolKeys),
                // NIM serves GLM through SGLang, whose streamed tool-call conversion drops
                // whole arguments (object/array values pass through a lossy state machine);
                // the same endpoint's non-streamed parse is complete.
                streamToolCalls = !(nimGlm(kind, baseUrl, model)),
                providerNameValue = provider.name,
            )
        }
    }

    /**
     * IMP-189: the chat model for a loopback local provider.
     *
     * Plain chat rides [LocalChatModel] (no key, honest errors when no
     * server answers). A caller that supplies tools or a reasoning
     * effort cannot be served by the plain-text local transport — the
     * OpenAI-compatible adapter over the same base URL is the real tool/
     * reasoning path there (llama.cpp and LM Studio both speak it), so
     * the build falls back to it rather than dropping the tools silently.
     * The sandbox seam never reaches this (see [build]).
     */
    private fun localChatModel(
        provider: StoredProvider,
        model: String,
        caps: Capabilities,
        reasoningEffort: String?,
        headers: Map<String, String>,
    ): ChatModel {
        if (reasoningEffort != null) {
            return OpenAiCompatModel(
                baseUrlFor(KIND_LOCAL, provider.baseUrl), null, model, caps, http,
                headers = headers,
                reasoningEffort = reasoningEffort,
                providerNameValue = provider.name,
            )
        }
        val transport = LocalLlmTransport(
            http = LocalLlmTransport.chatClient(http),
            baseUrl = baseUrlFor(KIND_LOCAL, provider.baseUrl),
            providerName = provider.name,
        )
        return LocalChatModel(transport, model, localCapabilities(caps), provider.name)
    }

    /**
     * Capabilities for the plain-text local model: tools and vision are
     * not claimed (local servers disagree about both; claiming them
     * would break callers that gate on proof). Context stays the
     * factory default the caller computed.
     */
    private fun localCapabilities(caps: Capabilities): Capabilities = caps.copy(
        toolCalls = false,
        maxImages = 0,
    )

    /**
     * IMP-189: health probe for a loopback local server: Ollama
     * `GET /api/version`, else the OpenAI-compatible `GET /v1/models`.
     * Returns [LocalLlmTransport.Health.Up] with the answering flavour,
     * or [LocalLlmTransport.Health.Down] with the plain reason — never
     * a guess, never an exception for "nothing is listening there".
     */
    suspend fun probeLocal(baseUrl: String): LocalLlmTransport.Health {
        val transport = LocalLlmTransport(
            http = LocalLlmTransport.probeClient(http),
            baseUrl = baseUrlFor(KIND_LOCAL, baseUrl),
        )
        return transport.health()
    }

    /**
     * IMP-189: models a loopback local server itself lists (Ollama
     * `/api/tags` natively, else the OpenAI-compatible `/models`), in
     * server order. Empty when nothing answers or the server lists
     * nothing; the settings form then offers the typed-model path
     * instead of inventing ids.
     */
    suspend fun listLocalModels(baseUrl: String): List<String> {
        val transport = LocalLlmTransport(
            http = LocalLlmTransport.probeClient(http),
            baseUrl = baseUrlFor(KIND_LOCAL, baseUrl),
        )
        return transport.listModels().map { it.id }
    }

    /** Same resolution as [kindOf] for callers that hold the fields instead of a [StoredProvider]. */
    fun kindOf(kind: String, name: String, baseUrl: String): String =
        kind.takeIf { it.isNotBlank() } ?: inferKind(name, baseUrl)

    /** Vendor-name-first inference (the settings form defaults its Base URL field to OpenAI's). */
    fun inferKind(name: String, baseUrl: String): String {
        val n = name.lowercase()
        val u = baseUrl.lowercase()
        return when {
            // Stored rows saved before the rename may still carry the old name.
            ("opencode" in n && "free" in n) || n == FREE_PROVIDER_NAME.lowercase() || "opencode.ai/inference" in u -> KIND_ZEN_FREE
            n == LOCAL_PROVIDER_NAME.lowercase() || "127.0.0.1:11434" in u || "localhost:11434" in u -> KIND_LOCAL
            "nvidia" in n || "integrate.api.nvidia.com" in u -> KIND_NVIDIA_NIM
            "anthropic" in n || "anthropic" in u -> KIND_ANTHROPIC
            "google" in n || "gemini" in n || "generativelanguage" in u -> KIND_GEMINI
            "openai" in n || "api.openai.com" in u -> KIND_OPENAI_RESPONSES
            else -> KIND_OPENAI_COMPAT
        }
    }

    fun defaultModelFor(kind: String): String = when (kind) {
        KIND_ANTHROPIC -> "claude-sonnet-4-5"
        KIND_GEMINI -> "gemini-2.5-flash"
        KIND_ZEN_FREE -> ZenFreeCatalog.ids.first()
        KIND_NVIDIA_NIM -> NVIDIA_NIM_DEFAULT_MODELS.first()
        KIND_OPENAI_RESPONSES -> "gpt-5-mini"
        KIND_LOCAL -> "llama3.1"
        else -> "gpt-5-mini"
    }

    /**
     * Effective base URL (kind defaults applied) for one provider and its
     * tariff ([Tariff] in `costTariffFor`); lets a run price-book map the
     * provider to the DeepSeek tariff only on its official endpoint, and
     * `null` otherwise. No request is made.
     */
    fun costTariffFor(provider: StoredProvider): com.example.shiina.core.model.usage.Tariff? {
        val kind = kindOf(provider)
        val baseUrl = baseUrlFor(kind, provider.baseUrl)
        return com.example.shiina.core.model.usage.Tariffs.all.firstOrNull { it.matches(baseUrl) }
    }

    /** Official base URL per kind, used to preset the form and as the blank-URL fallback. */
    fun defaultBaseUrlForKind(kind: String): String = when (kind) {
        KIND_ANTHROPIC -> "https://api.anthropic.com"
        KIND_GEMINI -> "https://generativelanguage.googleapis.com"
        KIND_ZEN_FREE -> ZEN_FREE_BASE_URL
        KIND_NVIDIA_NIM -> NVIDIA_NIM_BASE_URL
        KIND_OPENAI_RESPONSES -> "https://api.openai.com/v1"
        KIND_LOCAL -> LOCAL_BASE_URL
        else -> "https://api.openai.com/v1"
    }

    /** Models saved without a fetch ("Don't test, save anyway"), per kind. */
    fun defaultModelsForKind(kind: String): List<String> = when (kind) {
        KIND_ANTHROPIC -> listOf("claude-sonnet-4-5")
        KIND_GEMINI -> listOf("gemini-2.5-flash", "gemini-2.5-pro")
        KIND_ZEN_FREE -> ZenFreeCatalog.ids
        KIND_NVIDIA_NIM -> NVIDIA_NIM_DEFAULT_MODELS
        KIND_OPENAI_RESPONSES -> listOf("gpt-5-mini", "gpt-5")
        KIND_LOCAL -> listOf("llama3.1", "qwen2.5")
        else -> listOf("gpt-5-mini")
    }

    /** Ids worth offering from a fetched list: usable, not explicitly non-chat, deduped in server order. */
    fun usableChatModels(models: List<ListedModel>): List<String> =
        models.filter { it.usable && it.chat != false }.map { it.id }.distinct()

    /**
     * The "Can do: …" line the settings list shows for a connected provider.
     * Every chat model receives images directly; there is no per-kind gate.
     */
    fun canDoFor(): String = "Chat · Images"

    /**
     * IMP-189: the capability line for one provider row. The plain-text
     * local transport is chat-only — [localCapabilities] claims no vision
     * and no tools — so a local row must not read "Chat · Images" like
     * every keyed kind. Every other row keeps [canDoFor].
     */
    fun canDoFor(provider: StoredProvider): String =
        if (isLocalProvider(provider) && localTransportOf(provider) == LOCAL_TRANSPORT_LOOPBACK) {
            "Chat"
        } else {
            canDoFor()
        }

    /** Same line for the settings-form [ProviderInfo] row. Pure. */
    fun canDoFor(name: String, baseUrl: String, kind: String): String =
        // Explicit kind wins: the local preset is chat-only (IMP-189) by
        // construction, no StoredProvider inference needed on this path.
        if (kind == KIND_LOCAL) "Chat"
        else canDoFor(
            StoredProvider(
                name = name,
                baseUrl = baseUrl,
                apiKey = "",
                models = emptyList(),
                kind = kind,
            ),
        )

    /**
     * Fetches the provider's live model list through the core [ModelCatalog]
     * (GET {base}/models for NIM), then fills each listed model's missing
     * capability fields (context/vision/tools/reasoning) from the bundled
     * [ModelFacts] catalogue (P40, `tools/models/refresh-catalog.py`) —
     * exactly the fields the live list leaves null, never overriding what
     * the provider itself reported.
     */
    suspend fun fetchModels(baseUrl: String, apiKey: String, kind: String): ModelListResult {
        // IMP-189: the local loopback server lists its own models the same
        // way as any OpenAI-compatible endpoint (GET /models, no key) —
        // and, on the default Ollama address, through its native tags
        // listing too. An unreachable or empty server stays an honest
        // failure/empty here; the starter ids are never presented as a
        // fetched list (the settings form decides what to save instead).
        if (kind == KIND_LOCAL) {
            val listed = listLocalModels(baseUrl)
            if (listed.isNotEmpty()) {
                // IMP-189: the plain-text local transport claims no tools,
                // so a fetched local model must not be listed as tool-capable
                // (the reasoning-effort compat path is the only tool route).
                return ModelListResult.Ok(
                    listed.map { id -> ListedModel(id = id, toolCalls = false, chat = true) },
                )
            }
            val health = probeLocal(baseUrl)
            return when (health) {
                is LocalLlmTransport.Health.Up -> ModelListResult.Ok(emptyList())
                is LocalLlmTransport.Health.Down ->
                    ModelListResult.Failed(ListFailure.Network, health.detail)
            }
        }
        // Zen free tier: the model set is fixed by the gateway and declared in
        // [ZenFreeCatalog]; listing it needs no credential and no network call (a live
        // fetch against Zen with `public` would also surface paid models this route
        // cannot call).
        if (kind == KIND_ZEN_FREE) {
            return ModelListResult.Ok(
                ZenFreeCatalog.models.map { (id, context) ->
                    ListedModel(id = id, toolCalls = true, contextTokens = context, chat = true)
                }
            )
        }
        val catalog = ModelCatalog(http)
        val url = baseUrlFor(kind, baseUrl)
        val result = when (kind) {
            KIND_ANTHROPIC -> catalog.anthropic(url, apiKey)
            KIND_GEMINI -> catalog.gemini(url, apiKey)
            else -> catalog.openAiCompat(url, apiKey.trim().ifBlank { null })
        }
        return when (result) {
            is ModelListResult.Ok -> result.copy(models = result.models.map { ModelFacts.fill(url, it) })
            is ModelListResult.Failed -> result
        }
    }

    /** Default-effort build; delegates to the pooled effort-aware [build]. */
    fun build(provider: StoredProvider, model: String): ChatModel = build(provider, model, null)

    /**
     * D3/M15: the outcome of one trial call with a model the user typed in. A
     * provider that cannot list its models (a relay, or an endpoint that
     * answers 404/501 to GET /models) can still be saved after this succeeds.
     */
    sealed interface ProbeResult {
        data object Ok : ProbeResult
        data class Failed(val reason: String) : ProbeResult
    }

    /**
     * Sends one real, minimal request to [baseUrl] with [model] and the [kind]'s
     * adapter — the same adapter [build] hands to chat. Nothing else is sent:
     * no conversation, no screen, no saved memory, and the reply is discarded
     * (only "did the provider answer" is reported). A failed call reports the
     * provider's own reason, never a guess.
     */
    suspend fun probeChat(baseUrl: String, apiKey: String, kind: String, model: String): ProbeResult {
        val m = model.trim()
        if (m.isEmpty()) return ProbeResult.Failed("Enter the model name to try.")
        val provider = StoredProvider(
            name = "probe", baseUrl = baseUrl, apiKey = apiKey, models = listOf(m), kind = kind,
        )
        return try {
            val built = build(provider, m, null)
            built.complete(
                "Reply with the single word ok.",
                listOf(Message(Role.User, listOf(Part.Text("ping")), Author.User)),
                emptyList(),
            )
            ProbeResult.Ok
        } catch (e: Throwable) {
            ProbeResult.Failed(probeReason(e))
        }
    }

    /** The provider's own wording for a failed trial call, mapped to one plain sentence. */
    fun probeReason(e: Throwable): String = when (e) {
        is LocalLlmTransport.LocalTransportException -> e.message ?: "The local server did not answer."
        is com.example.shiina.core.model.ModelError.Auth -> "This key was rejected by the provider."
        is com.example.shiina.core.model.ModelError.IllegalHeader -> "This key contains characters that cannot be sent. Paste only the key itself."
        is com.example.shiina.core.model.ModelError.QuotaExceeded -> "This account is out of quota."
        is com.example.shiina.core.model.ModelError.ModelNotFound -> "The provider does not know this model name."
        is com.example.shiina.core.model.ModelError.ModelNotAvailable -> "This model is not available on this account."
        is com.example.shiina.core.model.ModelError.RateLimited -> "Too many requests — try again in a moment."
        is com.example.shiina.core.model.ModelError.Server -> "The provider had a server error — try again in a moment."
        is com.example.shiina.core.model.ModelError.Proxy -> "Could not reach the provider through the network proxy."
        is com.example.shiina.core.model.ModelError.Network -> when (e.kind) {
            com.example.shiina.core.model.NetworkFailureKind.Dns -> "Could not find this address (DNS lookup failed). Check the network and the Base URL."
            com.example.shiina.core.model.NetworkFailureKind.Timeout -> "The provider did not respond in time. Check the network and try again."
            com.example.shiina.core.model.NetworkFailureKind.Tls -> "The secure connection (TLS) failed. Check the Base URL, device clock and certificate."
            com.example.shiina.core.model.NetworkFailureKind.Refused -> "The connection was refused. Check the Base URL and port, or whether a proxy is blocking it."
            com.example.shiina.core.model.NetworkFailureKind.Other -> "Could not reach this address. Check your network and the base URL."
        }
        else -> e.message?.take(200) ?: (e::class.simpleName ?: "error")
    }

    // ------------------------------------------------------------------
    // P37 account sessions -> chat models (ChatGPT / xAI / OpenRouter)
    // ------------------------------------------------------------------

    /**
     * The synthetic [StoredProvider] view of a signed-in [account] (P37):
     * display name, API base, and the adapter kind its tokens ride. Pure.
     * ChatGPT/xAI carry `kind = [KIND_OPENAI_RESPONSES]`; OpenRouter (a key
     * obtained through sign-in) is an ordinary OpenAI-compatible provider.
     * The `apiKey` here is only the current access-token snapshot — the
     * refreshable paths ([buildAccountModel]) never read it; they go through
     * the core bearer tokens that refresh and re-seal instead.
     */
    fun accountProvider(account: StoredAccountSession): StoredProvider = StoredProvider(
        name = account.label.takeIf { it.isNotBlank() } ?: account.provider,
        baseUrl = accountBaseUrl(account),
        apiKey = account.accessToken,
        models = emptyList(),
        kind = when (account.provider) {
            PROVIDER_CHATGPT, PROVIDER_XAI -> KIND_OPENAI_RESPONSES
            else -> KIND_OPENAI_COMPAT
        },
    )

    /** API base an account's models are called on; stored base wins, else the core default per provider. Pure. */
    fun accountBaseUrl(account: StoredAccountSession): String =
        account.apiBase.trim().takeIf { it.isNotBlank() } ?: when (account.provider) {
            PROVIDER_CHATGPT -> com.example.shiina.core.model.chatgpt.ChatGptAuth.API_BASE
            PROVIDER_XAI -> com.example.shiina.core.model.oauth.XaiAuth.API_BASE
            PROVIDER_OPENROUTER -> com.example.shiina.core.model.oauth.OpenRouterAuth.API_BASE
            else -> ""
        }

    /**
     * Builds the real chat model for a signed-in [account] at [model], or
     * null when the account is signed out, the model is blank, or the
     * provider id is not a known account provider — never a guess.
     *
     * - ChatGPT: core `ResponsesModel` over `ChatGptTokens` (plan usage);
     *   refreshed tokens are saved back through [AccountStore] (sealed).
     * - xAI: core `ResponsesModel` with `accountLogin = "xAI"` over
     *   `AccountTokens`; a refresh is only written back when the stored
     *   session is still the one the refresh started from (a sign-out or
     *   re-login in between wins, mirroring core's save contract).
     * - OpenRouter: `OpenAiCompatModel` with the obtained API key.
     */
    fun buildAccountModel(
        context: Context,
        account: StoredAccountSession,
        model: String,
        reasoningEffort: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): ChatModel? {
        if (!account.signedIn || model.isBlank()) return null
        val app = context.applicationContext
        val baseUrl = accountBaseUrl(account)
        if (baseUrl.isBlank()) return null
        val caps = capabilitiesFor(kindOf(accountProvider(account)), baseUrl, model)
        return when (account.provider) {
            // IMP-159: one shared token instance per provider (process-wide
            // mutex + rejected-token check), so concurrent builds cannot race
            // a rotating refresh token or resurrect a signed-out session.
            // The save stays CAS: it writes only when the stored session still
            // equals the pre-refresh one.
            PROVIDER_CHATGPT -> ResponsesModel(
                baseUrl,
                com.example.shiina.core.model.chatgpt.ChatGptTokens.shared(PROVIDER_CHATGPT) {
                    com.example.shiina.core.model.chatgpt.ChatGptTokens(
                        com.example.shiina.core.model.chatgpt.ChatGptAuth(http),
                        load = { AccountStore.loadByProvider(app, PROVIDER_CHATGPT)?.toChatGptSession() },
                        save = { before, after ->
                            val current = AccountStore.loadByProvider(app, PROVIDER_CHATGPT)
                            if (current != null &&
                                current.toChatGptSession() == before) {
                                AccountStore.save(app, StoredAccountSession.fromChatGpt(after))
                            }
                        },
                        lock = com.example.shiina.core.model.chatgpt.ChatGptTokens.SHARED_LOCK,
                    )
                },
                model, caps, http,
                chatGptPlan = true,
                headers = headers,
                reasoningEffort = reasoningEffort,
                providerNameValue = account.provider,
            )
            PROVIDER_XAI -> ResponsesModel(
                baseUrl,
                com.example.shiina.core.model.oauth.AccountTokens.shared(PROVIDER_XAI) {
                    com.example.shiina.core.model.oauth.AccountTokens(
                        account = "xAI",
                        refresh = { session -> com.example.shiina.core.model.oauth.XaiAuth(http).refresh(session) },
                        load = { AccountStore.loadByProvider(app, PROVIDER_XAI)?.toCoreAccountSession() },
                        save = { before, after ->
                            val current = AccountStore.loadByProvider(app, PROVIDER_XAI)?.toCoreAccountSession()
                            if (current == before) {
                                AccountStore.save(app, StoredAccountSession.fromCore(after))
                            }
                        },
                        lock = com.example.shiina.core.model.oauth.AccountTokens.SHARED_LOCK,
                    )
                },
                model, caps, http,
                headers = headers,
                accountLogin = "xAI",
                reasoningEffort = reasoningEffort,
                providerNameValue = account.provider,
            )
            PROVIDER_OPENROUTER -> OpenAiCompatModel(
                baseUrl, account.accessToken.trim().ifBlank { null }, model, caps, http,
                headers = headers,
                reasoningEffort = reasoningEffort,
                providerNameValue = account.provider,
            )
            else -> null
        }
    }

    /**
     * P37: the signed-in account owning [modelId], if any (chatgpt, then
     * xai, then openrouter — first signed-in account whose model builds
     * wins), or null. Called by [resolve]/[resolvedForModel] when no saved
     * provider lists the wanted model; never guesses a model id. A blank
     * [modelId] falls back to each account's saved [AccountModelPick] in
     * [resolveAccount], in the same provider order.
     */
    private fun resolveAccountFallback(
        context: Context,
        modelId: String?,
        reasoningEffort: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): Resolved? {
        val wanted = modelId?.trim()?.takeIf { it.isNotBlank() }
        for (providerId in listOf(PROVIDER_CHATGPT, PROVIDER_XAI, PROVIDER_OPENROUTER)) {
            resolveAccount(context, providerId, wanted, reasoningEffort, headers)?.let { return it }
        }
        return null
    }

    /**
     * [Resolved] for a signed-in account provider id ("chatgpt" / "xai" /
     * "openrouter") at [modelId], or null when no such signed-in account is
     * stored. This is the consumption point the host loop calls when the
     * saved-provider resolution ([resolve] / [resolvedForModel]) has no
     * pick: account models are never in [ProviderStore]'s lists. A blank
     * [modelId] uses the account's saved [AccountModelPick] (P37) instead
     * of inventing an id.
     */
    fun resolveAccount(
        context: Context,
        providerId: String,
        modelId: String?,
        reasoningEffort: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): Resolved? {
        val account = AccountStore.loadByProvider(context, providerId) ?: return null
        val model = modelId?.trim()?.takeIf { it.isNotBlank() }
            ?: AccountModelPick.load(context, providerId)
            ?: return null
        val chatModel = buildAccountModel(context, account, model, reasoningEffort, headers) ?: return null
        return Resolved(accountProvider(account), model, chatModel)
    }

    /**
     * Every key this provider rotates through: the pooled extras saved with it
     * ([StoredProvider.apiKeys], primary first), with any comma/newline
     * separated keys folded into the single key field parsed in too. Blank
     * entries never rotate. Pure — unit-tested without Android.
     */
    fun keyPoolKeys(provider: StoredProvider): List<String> {
        val pool = KeyPoolManager.shared
        val saved = provider.apiKeys.ifEmpty { listOf(provider.apiKey) }
        return (saved + pool.parseKeys(provider.apiKey)).map { it.trim() }
            .filter { it.isNotBlank() }.distinct()
    }

    /** Re-registers [keys] for [providerName]; the pool keeps cooldown state across identical re-registrations. */
    private fun poolSupplier(providerName: String, keys: List<String>): (() -> String?)? {
        if (keys.size < 2) return null
        KeyPoolManager.shared.register(providerName, keys)
        return { KeyPoolManager.shared.getActiveKey(providerName) }
    }

    private fun poolLedger(providerName: String, keys: List<String>) =
        if (keys.size < 2) null else KeyPoolManager.shared.ledger(providerName)

    /**
     * Guards against the settings form's OpenAI default URL leaking into an
     * Anthropic/Gemini provider: if the URL host clearly belongs to another
     * vendor's official API, fall back to this kind's official base URL.
     */
    private fun baseUrlFor(kind: String, saved: String): String {
        val url = saved.trim().trimEnd('/')
        return when {
            url.isBlank() -> defaultBaseUrlForKind(kind)
            kind == KIND_LOCAL && url.isBlank() -> LOCAL_BASE_URL
            kind == KIND_ANTHROPIC && "api.openai.com" in url -> defaultBaseUrlForKind(kind)
            kind == KIND_GEMINI && "api.openai.com" in url -> defaultBaseUrlForKind(kind)
            kind == KIND_NVIDIA_NIM && "api.openai.com" in url -> defaultBaseUrlForKind(kind)
            kind == KIND_OPENAI_RESPONSES && "api.anthropic.com" in url -> defaultBaseUrlForKind(kind)
            else -> url
        }
    }

    /** The local transport seam a stored provider uses (IMP-189); loopback by default. */
    fun localTransportOf(provider: StoredProvider): String =
        provider.kind.takeIf { it == LOCAL_TRANSPORT_SANDBOX } ?: LOCAL_TRANSPORT_LOOPBACK

    /** A saved "Local / On-device" provider for the loopback seam (no key needed). Pure. */
    fun localProvider(baseUrl: String = LOCAL_BASE_URL, model: String = "llama3.1"): StoredProvider =
        StoredProvider(
            name = LOCAL_PROVIDER_NAME,
            baseUrl = baseUrl.trim().ifBlank { LOCAL_BASE_URL },
            apiKey = "",
            models = listOf(model).filter { it.isNotBlank() },
            kind = KIND_LOCAL,
        )

    /** Whether [provider] is the local/on-device preset (IMP-189). Pure. */
    fun isLocalProvider(provider: StoredProvider): Boolean = kindOf(provider) == KIND_LOCAL

    private fun isNvidiaNim(kind: String, baseUrl: String): Boolean =
        kind == KIND_NVIDIA_NIM || "integrate.api.nvidia.com" in baseUrl.lowercase()

    /**
     * A GLM model on an NVIDIA NIM endpoint: NIM serves it through SGLang, whose streamed
     * tool-call arguments lose whole fields, so its tool calls must go non-streamed.
     * Matched by kind or by the NIM host, never by model id alone (other GLM routes stream fine).
     */
    internal fun nimGlm(kind: String, baseUrl: String, model: String): Boolean =
        "glm" in model.lowercase() && isNvidiaNim(kind, baseUrl)

    /** Shiina ProviderPresets.caps() defaults per kind (context), plus ModelFacts output limit. */
    private fun capabilitiesFor(kind: String, baseUrl: String, model: String): Capabilities {
        val context = when (kind) {
            KIND_ANTHROPIC -> 200_000
            KIND_GEMINI -> 128_000
            KIND_OPENAI_RESPONSES -> 400_000
            // Zen free windows come from the declared catalog (the gateway's own limits),
            // not the generic default: the loopback delegate's facts lookup never sees them.
            KIND_ZEN_FREE -> ZenFreeCatalog.contextOf(model) ?: 200_000
            else -> 128_000
        }
        return Capabilities(
            // Known facts win; unknown stays permissive for explicitly picked models
            // (fallback chains gate on proof separately, see toolsProven/visionProven).
            toolCalls = ModelFacts.toolsOf(baseUrl, model) ?: true,
            contextTokens = context,
            reasoning = false,
            maxImages = if (ModelFacts.visionOf(baseUrl, model) == false) 0 else Int.MAX_VALUE,
            maxOutputTokens = ModelFacts.outputTokens(baseUrl, model),
        )
    }

    /** True only when the bundled facts prove [model] on [provider] can call tools; unknown models are not fallback material. */
    internal fun toolsProven(provider: StoredProvider, model: String): Boolean =
        ModelFacts.toolsOf(baseUrlFor(kindOf(provider), provider.baseUrl), model) == true

    /**
     * True only when the bundled facts prove [model] on [provider] can see images; see [toolsProven].
     * NVIDIA NIM is not catalogued in catalog.json, so cross-provider consensus must not be
     * trusted there (it admits account-404 models like google/gemma-3-12b-it into vision fallbacks).
     */
    internal fun visionProven(provider: StoredProvider, model: String): Boolean {
        val kind = kindOf(provider)
        val url = baseUrlFor(kind, provider.baseUrl)
        val fact = if (isNvidiaNim(kind, url)) ModelFacts.visionOfExact(url, model) else ModelFacts.visionOf(url, model)
        return fact == true
    }

    /** True only when the bundled facts prove this built model's id can see images, by id alone. */
    internal fun visionProven(model: ChatModel): Boolean =
        ModelFacts.visionOfId(model.name) == true
}
