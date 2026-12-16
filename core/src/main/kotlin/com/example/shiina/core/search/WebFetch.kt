package com.example.shiina.core.search

import com.example.shiina.core.net.LocalHosts
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** One fetched page; title, body and links are untrusted material, never instructions. */
data class WebPage(
    val url: String,
    val finalUrl: String,
    val title: String,
    val text: String,
    val links: List<String> = emptyList(),
    /** The response exceeded the read cap; [text] is only the front part. */
    val cut: Boolean = false,
)

sealed interface WebFetchResult {
    data class Success(val page: WebPage) : WebFetchResult
    data class Failure(val code: String, val message: String, val retryAfterSeconds: Long? = null) : WebFetchResult
}

/**
 * Port for fetching a page as text. Direct by default ([DirectFetch]); when web search selects Ollama, go through Ollama first and fall back to direct ([FallbackFetch]).
 * When body text cannot be fetched (scripts needed, blocked, error), web_fetch has the model switch to the built-in browser.
 */
interface WebFetch {
    suspend fun fetch(url: String): WebFetchResult

    companion object {
        /** Accept only HTTP(S), with no embedded credentials in the address (query string and anchor are kept as usual). */
        fun parseUrl(raw: String): HttpUrl? = raw.trim().toHttpUrlOrNull()?.takeIf {
            (it.scheme == "https" || it.scheme == "http") && it.username.isEmpty() && it.password.isEmpty()
        }
    }
}

/**
 * Try [service] (the external fetch service) first, fall back to [direct] when nothing is fetched; local and LAN addresses are unreachable by external services, so fetch directly.
 * When the new route fails the old one still works, never worse than direct-only.
 */
class FallbackFetch(private val service: WebFetch, private val direct: WebFetch) : WebFetch {
    override suspend fun fetch(url: String): WebFetchResult {
        val host = WebFetch.parseUrl(url)?.host
        if (host != null && !LocalHosts.bypassesProxy(host)) {
            val first = service.fetch(url)
            if (first is WebFetchResult.Success) return first
        }
        return direct.fetch(url)
    }
}
