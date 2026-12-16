package com.example.shiina.core.search

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** One web search result; the body is untrusted material, never an instruction. */
data class WebSearchHit(val title: String, val url: String, val snippet: String)

sealed interface WebSearchResult {
    data class Success(val hits: List<WebSearchHit>) : WebSearchResult
    data class Failure(val code: String, val message: String, val retryAfterSeconds: Long? = null) : WebSearchResult
}

/** Web search port. The implementation follows the provider the user selected (see [WebSearchProvider]); with no configuration configured, no search tool is provided. */
interface WebSearch {
    suspend fun search(query: String, count: Int): WebSearchResult

    companion object {
        /** How many to request at most in one call: providers cap differently, so unify on this, lest too much untrusted content enter the model context. */
        const val MAX_COUNT = 10

        /** Accept only HTTP(S), with no query, fragment or embedded credentials in the address, avoiding clashes with request parameters. */
        fun parseEndpoint(raw: String): HttpUrl? = raw.trim().toHttpUrlOrNull()?.takeIf {
            (it.scheme == "https" || it.scheme == "http") && it.query == null && it.fragment == null &&
                it.username.isEmpty() && it.password.isEmpty()
        }
    }
}
