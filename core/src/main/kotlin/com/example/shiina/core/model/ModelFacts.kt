package com.example.shiina.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Built-in model facts (generated from models.dev, see tools/models/refresh-catalog.py), keyed by preset provider address.
 * Only fills fields the provider's own model list did not give: context, vision, tool calling, thinking; fields the listing gave are used as listed.
 * The reply limit ([outputTokens]) is usually absent from listings and is looked up by provider address and model name when a model is built.
 * Unrecognized addresses or models are returned as-is.
 */
object ModelFacts {
    private data class Fact(val context: Int?, val vision: Boolean?, val tools: Boolean?, val reasoning: Boolean?, val output: Int?)

    private val byProvider: Map<String, Map<String, Fact>> by lazy {
        val text = ModelFacts::class.java.getResourceAsStream("/models/catalog.json")?.use { it.readBytes().decodeToString() }
            ?: return@lazy emptyMap()
        val providers = Json.parseToJsonElement(text).jsonObject["providers"]?.jsonObject ?: return@lazy emptyMap()
        providers.mapKeys { normalize(it.key) }.mapValues { (_, models) ->
            models.jsonObject.mapValues { (_, f) ->
                val o = f as JsonObject
                Fact(o["c"]?.jsonPrimitive?.intOrNull, o["v"]?.jsonPrimitive?.booleanOrNull,
                    o["t"]?.jsonPrimitive?.booleanOrNull, o["r"]?.jsonPrimitive?.booleanOrNull,
                    o["o"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 })
            }
        }
    }

    private fun normalize(url: String) = url.trim().trimEnd('/').lowercase()

    /** A model name in a provider listing may carry a vendor prefix (openai/gpt-x); try the original name first, then the prefix-stripped one. */
    private fun lookup(baseUrl: String, id: String): Fact? {
        val models = byProvider[normalize(baseUrl)] ?: return null
        val key = id.lowercase()
        return models[key] ?: models[key.substringAfterLast('/')]
    }

    /** The most tokens [id] from [baseUrl] can reply with at once; null when the facts do not have it. */
    fun outputTokens(baseUrl: String, id: String): Int? = lookup(baseUrl, id)?.output

    /**
     * Vision support of [id] strictly at [baseUrl] (no cross-provider consensus fallback).
     * Null when [baseUrl] or [id] is not listed in the built-in catalog.
     */
    fun visionOfExact(baseUrl: String, id: String): Boolean? = lookup(baseUrl, id)?.vision

    /**
     * Vision support of [id] at [baseUrl]: the address-keyed fact when present, else the
     * by-id consensus across providers ([visionOfId]). Null when unknown or disputed —
     * callers gating fallback chains on this must treat null as "not proven".
     */
    fun visionOf(baseUrl: String, id: String): Boolean? =
        lookup(baseUrl, id)?.vision ?: visionOfId(id)

    /** Tool-calling support of [id] at [baseUrl]; unknown/disputed is null (see [visionOf]). */
    fun toolsOf(baseUrl: String, id: String): Boolean? =
        lookup(baseUrl, id)?.tools ?: toolsOfId(id)

    /** Vision support by model id alone, across every catalogued provider; null when unlisted or disputed. */
    fun visionOfId(id: String): Boolean? = consensus(id) { it.vision }

    /** Tool-calling support by model id alone (see [visionOfId]). */
    fun toolsOfId(id: String): Boolean? = consensus(id) { it.tools }

    /** The one agreed [field] value over all providers listing [id] (exact id, else prefix-stripped); null when none agree. */
    private fun consensus(id: String, field: (Fact) -> Boolean?): Boolean? {
        fun matching(want: String) =
            byProvider.values.flatMap { models -> models.entries.filter { it.key.lowercase() == want }.map { it.value } }
        val key = id.lowercase()
        var matches = matching(key)
        if (matches.isEmpty()) matches = matching(key.substringAfterLast('/'))
        return matches.mapNotNull(field).distinct().singleOrNull()
    }

    /**
     * All of [baseUrl]'s models in the built-in facts, used as that provider's model list (when it offers no listing endpoint, or lists nothing);
     * null when the facts have no such address.
     */
    fun listed(baseUrl: String): List<ListedModel>? =
        byProvider[normalize(baseUrl)]?.map { (id, f) ->
            ListedModel(id, contextTokens = f.context, vision = f.vision, toolCalls = f.tools, reasoning = f.reasoning)
        }?.takeIf { it.isNotEmpty() }

    fun fill(baseUrl: String, m: ListedModel): ListedModel {
        val f = lookup(baseUrl, m.id) ?: return m
        return m.copy(
            contextTokens = m.contextTokens ?: f.context,
            vision = m.vision ?: f.vision,
            toolCalls = m.toolCalls ?: f.tools,
            reasoning = m.reasoning ?: f.reasoning,
        )
    }
}
