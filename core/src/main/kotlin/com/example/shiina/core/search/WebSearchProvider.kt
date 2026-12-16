package com.example.shiina.core.search

/**
 * Which provider supplies web search. Requests and response formats differ per provider with no common convention, so each is implemented separately and no "custom endpoint" is offered:
 * to use another search, self-host SearXNG (it can itself aggregate dozens of engines), or connect an MCP server that provides a search tool.
 * Hosted providers have fixed addresses and need only a key; SearXNG takes an instance address and no key. [wire] is stored in settings and may only be appended to, never renamed or deleted.
 */
enum class WebSearchProvider(val wire: String) {
    /** Google Search grounding via Gemini API (`tools: [{googleSearch: {}}]`). */
    Google("google"),
    /** You.com: no key uses the free endpoint (100/day), a key uses the paid endpoint. */
    You("you"),
    /** Jina search (s.jina.ai): a key is required. */
    Jina("jina"),
    /** Exa search (api.exa.ai): a key is required. */
    Exa("exa"),
    /** DeepSeek search (api.deepseek.com/v1/tools/search): a key is required, the same DeepSeek API key used for chat. */
    DeepSeek("deepseek"),
    /** A self-hosted SearXNG instance: enter the instance address, no key; the instance must enable JSON output. */
    SearXNG("searxng"),
    /** Ollama web search (ollama.com/api/web_search): a key is required; when selected, web_fetch also reads pages via Ollama first. */
    Ollama("ollama");

    /** The user must enter an address: the SearXNG instance address. */
    val needsEndpoint: Boolean get() = this == SearXNG

    /** Has a key field. */
    val takesKey: Boolean get() = this != SearXNG && this != Google

    /** Cannot be used, nor saved, without a key. */
    val keyRequired: Boolean get() = this == Jina || this == Exa || this == DeepSeek || this == Ollama

    /** Whether this provider is usable per [endpoint], [apiKey] and [groundingAvailable]; null when usable. */
    fun problem(endpoint: String, apiKey: String, groundingAvailable: Boolean = true): Problem? = when {
        this == Google && !groundingAvailable -> Problem.UnsupportedProvider
        needsEndpoint && WebSearch.parseEndpoint(endpoint) == null -> Problem.Endpoint
        keyRequired && apiKey.isBlank() -> Problem.Key
        else -> null
    }

    enum class Problem { Endpoint, Key, UnsupportedProvider }

    companion object {
        /** The value stored in settings; null when unrecognized. */
        fun of(wire: String?): WebSearchProvider? = entries.firstOrNull { it.wire == wire }
    }
}
