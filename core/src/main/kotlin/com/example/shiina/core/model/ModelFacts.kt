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
 *
 * IMP-104: a refreshed `catalog.json` (same `{"providers": ...}` shape) can replace the bundled snapshot with
 * [installCatalog] (see [ModelFactsCatalogRefresh] for the cached remote fetch), and cross-provider lookups use a
 * prebuilt id index instead of scanning every provider/model on each call.
 */
object ModelFacts {
    private data class Fact(val context: Int?, val vision: Boolean?, val tools: Boolean?, val reasoning: Boolean?, val output: Int?)

    private class Snapshot(val byProvider: Map<String, Map<String, Fact>>) {
        /** Lowercase model id -> every provider's fact for that exact id (O(1) consensus lookup). */
        val byId: Map<String, List<Fact>> = linkedMapOf<String, MutableList<Fact>>().also { index ->
            for (models in byProvider.values) {
                for ((id, fact) in models) index.getOrPut(id.lowercase()) { mutableListOf() }.add(fact)
            }
        }
    }

    @Volatile private var installed: Snapshot? = null

    private val bundled: Snapshot by lazy {
        val text = ModelFacts::class.java.getResourceAsStream("/models/catalog.json")?.use { it.readBytes().decodeToString() }
        Snapshot(text?.let(::parseProviders).orEmpty())
    }

    private fun current(): Snapshot = installed ?: bundled

    private val providers: Map<String, Map<String, Fact>> get() = current().byProvider

    private fun parseProviders(text: String): Map<String, Map<String, Fact>>? = try {
        val providers = Json.parseToJsonElement(text).jsonObject["providers"]?.jsonObject ?: return null
        providers.mapKeys { normalize(it.key) }.mapValues { (_, models) ->
            models.jsonObject.mapNotNull { (id, f) ->
                val o = f as? JsonObject ?: return@mapNotNull null
                id to Fact(
                    o["c"]?.jsonPrimitive?.intOrNull, o["v"]?.jsonPrimitive?.booleanOrNull,
                    o["t"]?.jsonPrimitive?.booleanOrNull, o["r"]?.jsonPrimitive?.booleanOrNull,
                    o["o"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 },
                )
            }.toMap()
        }
    } catch (_: Exception) {
        null
    }

    private fun normalize(url: String) = url.trim().trimEnd('/').lowercase()

    /**
     * Installs a refreshed catalog JSON (the same shape as the bundled catalog). Invalid or empty content returns
     * false and keeps the current facts. A valid catalog atomically replaces the addresses/models it lists.
     */
    fun installCatalog(text: String): Boolean {
        val parsed = parseProviders(text) ?: return false
        if (parsed.isEmpty()) return false
        installed = Snapshot(parsed)
        return true
    }

    /** Drops any [installCatalog] refresh so the bundled catalog applies again. */
    fun clearInstalledCatalog() {
        installed = null
    }

    /** Whether facts currently come from an [installCatalog] refresh instead of the bundled catalog. */
    val usingInstalledCatalog: Boolean get() = installed != null

    /** A model name in a provider listing may carry a vendor prefix (openai/gpt-x); try the original name first, then the prefix-stripped one. */
    private fun lookup(baseUrl: String, id: String): Fact? {
        val models = providers[normalize(baseUrl)] ?: return null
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
        val index = current().byId
        val key = id.lowercase()
        val matches = index[key] ?: index[key.substringAfterLast('/')] ?: emptyList()
        return matches.mapNotNull(field).distinct().singleOrNull()
    }

    /**
     * All of [baseUrl]'s models in the built-in facts, used as that provider's model list (when it offers no listing endpoint, or lists nothing);
     * null when the facts have no such address.
     */
    fun listed(baseUrl: String): List<ListedModel>? =
        providers[normalize(baseUrl)]?.map { (id, f) ->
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
