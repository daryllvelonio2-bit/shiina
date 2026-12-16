package com.example.shiina.core.search

import com.example.shiina.core.model.ApiKeyText
import com.example.shiina.core.net.JsonHttp
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response

/**
 * The part shared by every search provider: send the request, turn common HTTP statuses into failures for the model, read JSON.
 * Provider-specific statuses are recognized first by [special]: either a failure (such as SearXNG's 403) or a result (such as Jina's zero-hit 422).
 */
internal object SearchHttp {
    /** Maximum snippet length: endpoints are untrusted, so whole pages must never be stuffed into the model context. */
    private const val MAX_SNIPPET_CHARS = 600

    fun json(body: JsonObject): RequestBody = JsonHttp.json(body)

    /**
     * When the key contains characters a request header cannot accept, give the model an auth failure directly: otherwise the exception OkHttp throws would carry the whole key.
     * Return null when valid.
     */
    fun unusableKey(key: String): WebSearchResult.Failure? =
        if (ApiKeyText.isHeaderLegal(key)) null
        else WebSearchResult.Failure("authentication_failed", "The configured API key contains unusable characters.")

    suspend fun call(
        client: OkHttpClient,
        request: Request,
        special: (Response) -> WebSearchResult? = { null },
        parse: (JsonObject) -> WebSearchResult,
    ): WebSearchResult = JsonHttp.call(
        client, request, "search", special = special,
        failure = { WebSearchResult.Failure(it.code, it.message, it.retryAfterSeconds) },
        parse = parse,
    )

    fun text(o: JsonObject, name: String): String = JsonHttp.text(o, name)

    /** Drop results with no URL; truncate snippets. */
    fun hit(title: String, url: String, snippet: String): WebSearchHit? =
        if (url.isBlank()) null else WebSearchHit(title, url, snippet.trim().let(::clip))

    /** Truncate by code point: snippets come from untrusted endpoints, and emoji surrogate pairs must not be split into half characters. */
    private fun clip(s: String): String =
        if (s.codePointCount(0, s.length) <= MAX_SNIPPET_CHARS) s
        else s.substring(0, s.offsetByCodePoints(0, MAX_SNIPPET_CHARS)) + "…"
}
