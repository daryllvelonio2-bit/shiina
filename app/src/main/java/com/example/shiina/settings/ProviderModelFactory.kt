package com.example.shiina.settings

import android.content.Context
import com.example.shiina.core.model.AnthropicModel
import com.example.shiina.core.model.BearerToken
import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.GeminiModel
import com.example.shiina.core.model.ListedModel
import com.example.shiina.core.model.ModelCatalog
import com.example.shiina.core.model.ModelFacts
import com.example.shiina.core.model.ModelListResult
import com.example.shiina.core.model.OpenAiCompatModel
import com.example.shiina.core.model.ResponsesModel
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Shiina's Phase-1 equivalent of Mika's ProviderModelFactory: builds a real
 * core [ChatModel] from a persisted [StoredProvider]. Mika's factory resolves
 * roles, fallbacks, metering and key pools on top of the same adapters; here
 * there is one provider + one model, picked by [resolve], and the adapter
 * mapping is copied straight from Mika's `adapter()`:
 *
 * - Anthropic vendor  -> [AnthropicModel]        (Messages API)
 * - Google/Gemini     -> [GeminiModel]           (generateContent)
 * - OpenAI official   -> [ResponsesModel]        (Responses API, BearerToken.fixed)
 * - NVIDIA NIM        -> [OpenAiCompatModel]     (integrate.api.nvidia.com, Bearer)
 * - everything else   -> [OpenAiCompatModel]     (Chat Completions compatible)
 *
 * ChatGPT-account and xAI-account logins from Mika are not supported (no OAuth
 * tokens in Phase 1); users connect those vendors with an API key instead.
 *
 * Capabilities come from Mika's ProviderPresets defaults per kind, with the
 * output-token limit filled from [ModelFacts] by base URL + model, exactly as
 * Mika's adapter() does when the config has none.
 */
object ProviderModelFactory {

    const val KIND_OPENAI_COMPAT = "OpenAiCompat"
    const val KIND_ANTHROPIC = "Anthropic"
    const val KIND_GEMINI = "Gemini"
    const val KIND_OPENAI_RESPONSES = "OpenAiResponses"
    const val KIND_NVIDIA_NIM = "NvidiaNim"

    const val NVIDIA_NIM_BASE_URL = "https://integrate.api.nvidia.com/v1"

    /** Starter ids saved when the user skips the fetch ("save anyway"); a successful fetch replaces these. */
    val NVIDIA_NIM_DEFAULT_MODELS = listOf(
        "meta/llama-3.3-70b-instruct",
        "nvidia/llama-3.3-nemotron-super-49b-v1.5",
        "nvidia/llama-3.1-nemotron-ultra-253b-v1",
        "deepseek-ai/deepseek-v3.2",
        "meta/llama-3.1-8b-instruct",
    )

    /** Mika's global default read timeout (DEFAULT_MODEL_READ_TIMEOUT_SECONDS). */
    private const val READ_TIMEOUT_SECONDS = 120L

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    data class Resolved(val provider: StoredProvider, val model: String, val chatModel: ChatModel)

    /**
     * Picks the provider + model for a chat send: the per-chat override wins,
     * then the persisted main model, then the first saved provider's first
     * model. Returns null when no provider has been saved yet.
     */
    fun resolve(context: Context, overrideModel: String?): Resolved? {
        val providers = ProviderStore.load(context)
        if (providers.isEmpty()) return null
        val wanted = overrideModel?.takeIf { it.isNotBlank() }
            ?: ProviderStore.loadMainModel(context)
        val provider = wanted?.let { w -> providers.firstOrNull { w in it.models } }
            ?: providers.first()
        val model = wanted?.takeIf { provider.models.contains(it) || providers.any { p -> it in p.models } }
            ?: wanted
            ?: provider.models.firstOrNull()
            ?: defaultModelFor(kindOf(provider))
        return Resolved(provider, model, build(provider, model))
    }

    fun kindOf(provider: StoredProvider): String = kindOf(provider.kind, provider.name, provider.baseUrl)

    /** Same resolution as [kindOf] for callers that hold the fields instead of a [StoredProvider]. */
    fun kindOf(kind: String, name: String, baseUrl: String): String =
        kind.takeIf { it.isNotBlank() } ?: inferKind(name, baseUrl)

    /** Vendor-name-first inference (the settings form defaults its Base URL field to OpenAI's). */
    fun inferKind(name: String, baseUrl: String): String {
        val n = name.lowercase()
        val u = baseUrl.lowercase()
        return when {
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
        KIND_NVIDIA_NIM -> NVIDIA_NIM_DEFAULT_MODELS.first()
        KIND_OPENAI_RESPONSES -> "gpt-5-mini"
        else -> "gpt-5-mini"
    }

    /** Official base URL per kind, used to preset the form and as the blank-URL fallback. */
    fun defaultBaseUrlForKind(kind: String): String = when (kind) {
        KIND_ANTHROPIC -> "https://api.anthropic.com"
        KIND_GEMINI -> "https://generativelanguage.googleapis.com"
        KIND_NVIDIA_NIM -> NVIDIA_NIM_BASE_URL
        KIND_OPENAI_RESPONSES -> "https://api.openai.com/v1"
        else -> "https://api.openai.com/v1"
    }

    /** Models saved without a fetch ("Don't test, save anyway"), per kind. */
    fun defaultModelsForKind(kind: String): List<String> = when (kind) {
        KIND_ANTHROPIC -> listOf("claude-sonnet-4-5")
        KIND_GEMINI -> listOf("gemini-2.5-flash", "gemini-2.5-pro")
        KIND_NVIDIA_NIM -> NVIDIA_NIM_DEFAULT_MODELS
        KIND_OPENAI_RESPONSES -> listOf("gpt-5-mini", "gpt-5")
        else -> listOf("gpt-5-mini")
    }

    /** Ids worth offering from a fetched list: usable, not explicitly non-chat, deduped in server order. */
    fun usableChatModels(models: List<ListedModel>): List<String> =
        models.filter { it.usable && it.chat != false }.map { it.id }.distinct()

    /**
     * True when this kind's preset defaults include vision, the same value
     * [capabilitiesFor] hands to the built [ChatModel]. Single source for both.
     */
    fun supportsVision(kind: String): Boolean = when (kind) {
        KIND_ANTHROPIC, KIND_GEMINI, KIND_OPENAI_RESPONSES -> true
        else -> false
    }

    /**
     * The "Can do: …" line the settings list shows for a connected provider,
     * derived from [kind] instead of a fixed string. Chat is always available;
     * vision-capable kinds also advertise images.
     */
    fun canDoFor(kind: String): String = if (supportsVision(kind)) "Chat · Images" else "Chat"

    /** Fetches the provider's live model list through the core [ModelCatalog] (GET {base}/models for NIM). */
    suspend fun fetchModels(baseUrl: String, apiKey: String, kind: String): ModelListResult {
        val catalog = ModelCatalog(http)
        val url = baseUrlFor(kind, baseUrl)
        return when (kind) {
            KIND_ANTHROPIC -> catalog.anthropic(url, apiKey)
            KIND_GEMINI -> catalog.gemini(url, apiKey)
            else -> catalog.openAiCompat(url, apiKey.trim().ifBlank { null })
        }
    }

    fun build(provider: StoredProvider, model: String): ChatModel {
        val kind = kindOf(provider)
        val baseUrl = baseUrlFor(kind, provider.baseUrl)
        val caps = capabilitiesFor(kind, baseUrl, model)
        val key = provider.apiKey.trim()
        return when (kind) {
            KIND_ANTHROPIC -> AnthropicModel(baseUrl, key, model, caps, http)
            KIND_GEMINI -> GeminiModel(baseUrl, key, model, caps, http)
            KIND_OPENAI_RESPONSES -> ResponsesModel(baseUrl, BearerToken.fixed(key.ifBlank { null }), model, caps, http)
            // NVIDIA NIM (and generic OpenAI-compatible endpoints) speak Chat Completions with a Bearer key.
            else -> OpenAiCompatModel(baseUrl, key.ifBlank { null }, model, caps, http)
        }
    }

    /**
     * Guards against the settings form's OpenAI default URL leaking into an
     * Anthropic/Gemini provider: if the URL host clearly belongs to another
     * vendor's official API, fall back to this kind's official base URL.
     */
    private fun baseUrlFor(kind: String, saved: String): String {
        val url = saved.trim().trimEnd('/')
        return when {
            url.isBlank() -> defaultBaseUrlForKind(kind)
            kind == KIND_ANTHROPIC && "api.openai.com" in url -> defaultBaseUrlForKind(kind)
            kind == KIND_GEMINI && "api.openai.com" in url -> defaultBaseUrlForKind(kind)
            kind == KIND_NVIDIA_NIM && "api.openai.com" in url -> defaultBaseUrlForKind(kind)
            kind == KIND_OPENAI_RESPONSES && "api.anthropic.com" in url -> defaultBaseUrlForKind(kind)
            else -> url
        }
    }

    /** Mika ProviderPresets.caps() defaults per kind (vision/context), plus ModelFacts output limit. */
    private fun capabilitiesFor(kind: String, baseUrl: String, model: String): Capabilities {
        val context = when (kind) {
            KIND_ANTHROPIC -> 200_000
            KIND_GEMINI -> 128_000
            KIND_OPENAI_RESPONSES -> 400_000
            else -> 128_000
        }
        return Capabilities(
            toolCalls = true,
            vision = supportsVision(kind),
            contextTokens = context,
            reasoning = false,
            maxOutputTokens = ModelFacts.outputTokens(baseUrl, model),
        )
    }
}
