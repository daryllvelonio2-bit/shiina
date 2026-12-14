package com.example.shiina.settings

import android.content.Context
import com.example.shiina.core.model.AnthropicModel
import com.example.shiina.core.model.BearerToken
import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.GeminiModel
import com.example.shiina.core.model.ModelFacts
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

    fun kindOf(provider: StoredProvider): String =
        provider.kind.takeIf { it.isNotBlank() } ?: inferKind(provider.name, provider.baseUrl)

    /** Vendor-name-first inference (the settings form defaults its Base URL field to OpenAI's). */
    fun inferKind(name: String, baseUrl: String): String {
        val n = name.lowercase()
        val u = baseUrl.lowercase()
        return when {
            "anthropic" in n || "anthropic" in u -> KIND_ANTHROPIC
            "google" in n || "gemini" in n || "generativelanguage" in u -> KIND_GEMINI
            "openai" in n || "api.openai.com" in u -> KIND_OPENAI_RESPONSES
            else -> KIND_OPENAI_COMPAT
        }
    }

    fun defaultModelFor(kind: String): String = when (kind) {
        KIND_ANTHROPIC -> "claude-sonnet-4-5"
        KIND_GEMINI -> "gemini-2.5-flash"
        KIND_OPENAI_RESPONSES -> "gpt-5-mini"
        else -> "gpt-5-mini"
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
            url.isBlank() -> defaultBaseUrl(kind)
            kind == KIND_ANTHROPIC && "api.openai.com" in url -> defaultBaseUrl(kind)
            kind == KIND_GEMINI && "api.openai.com" in url -> defaultBaseUrl(kind)
            kind == KIND_OPENAI_RESPONSES && "api.anthropic.com" in url -> defaultBaseUrl(kind)
            else -> url
        }
    }

    private fun defaultBaseUrl(kind: String): String = when (kind) {
        KIND_ANTHROPIC -> "https://api.anthropic.com"
        KIND_GEMINI -> "https://generativelanguage.googleapis.com"
        KIND_OPENAI_RESPONSES -> "https://api.openai.com/v1"
        else -> "https://api.openai.com/v1"
    }

    /** Mika ProviderPresets.caps() defaults per kind (vision/context), plus ModelFacts output limit. */
    private fun capabilitiesFor(kind: String, baseUrl: String, model: String): Capabilities {
        val (vision, context) = when (kind) {
            KIND_ANTHROPIC -> true to 200_000
            KIND_GEMINI -> true to 128_000
            KIND_OPENAI_RESPONSES -> true to 400_000
            else -> false to 128_000
        }
        return Capabilities(
            toolCalls = true,
            vision = vision,
            contextTokens = context,
            reasoning = false,
            maxOutputTokens = ModelFacts.outputTokens(baseUrl, model),
        )
    }
}
