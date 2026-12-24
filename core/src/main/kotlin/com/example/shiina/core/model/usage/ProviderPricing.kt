package com.example.shiina.core.model.usage

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.math.BigDecimal

/**
 * IMP-104: static USD list-price tables for the official endpoints of OpenAI, Anthropic, Gemini, xAI, and
 * OpenRouter. Only the official HTTPS host and default port match: relay and proxy addresses keep different
 * prices and are never priced from these tables. Unknown models return null from [PriceTable.rates], which
 * marks the task estimate partial instead of guessing a price.
 */
private class StaticPriceTable(private val ratesFor: (String) -> Rates?) : PriceTable {
    override fun rates(model: String, bucket: Int): Pair<Rates, Rates>? =
        ratesFor(model.trim().lowercase())?.let { it to it }
}

private fun officialHttps(baseUrl: String, host: String): Boolean {
    val url = baseUrl.trim().toHttpUrlOrNull() ?: return false
    return url.scheme == "https" && url.host.equals(host, ignoreCase = true) && url.port == 443
}

/** Per-million-token USD rates: cache-hit input, cache-miss input, output. */
private fun rates(hit: String, miss: String, output: String) =
    Rates(BigDecimal(hit), BigDecimal(miss), BigDecimal(output))

private fun openAiRates(model: String): Rates? {
    val m = model.substringAfterLast('/')
    return when {
        m.startsWith("gpt-5") || m.startsWith("gpt-6") -> when {
            "-nano" in m -> rates("0.005", "0.05", "0.40")
            "-mini" in m -> rates("0.025", "0.25", "2.00")
            "-pro" in m -> rates("1.50", "15.00", "120.00")
            else -> rates("0.125", "1.25", "10.00")
        }
        m.startsWith("gpt-4.1-nano") -> rates("0.025", "0.10", "0.40")
        m.startsWith("gpt-4.1-mini") -> rates("0.10", "0.40", "1.60")
        m.startsWith("gpt-4.1") -> rates("0.50", "2.00", "8.00")
        m.startsWith("gpt-4o-mini") -> rates("0.075", "0.15", "0.60")
        m.startsWith("gpt-4o") -> rates("1.25", "2.50", "10.00")
        m.startsWith("o4-mini") -> rates("0.275", "1.10", "4.40")
        m.startsWith("o3-mini") || m.startsWith("o1-mini") -> rates("0.55", "1.10", "4.40")
        m.startsWith("o3-pro") -> rates("5.00", "20.00", "80.00")
        m.startsWith("o3") -> rates("0.50", "2.00", "8.00")
        m.startsWith("o1") -> rates("7.50", "15.00", "60.00")
        else -> null
    }
}

private fun anthropicRates(model: String): Rates? {
    val m = model.substringAfterLast('/')
    return when {
        "haiku" in m -> rates("0.10", "1.00", "5.00")
        "opus" in m || "fable" in m -> rates("0.50", "5.00", "25.00")
        "sonnet" in m -> rates("0.30", "3.00", "15.00")
        else -> null
    }
}

private fun geminiRates(model: String): Rates? {
    val m = model.substringAfterLast('/')
    return when {
        m.startsWith("gemini-embedding") || m.startsWith("gemma-") -> null
        "flash-lite" in m || m.endsWith("-lite") -> rates("0.025", "0.10", "0.40")
        "flash" in m -> rates("0.075", "0.30", "2.50")
        "pro" in m || m.startsWith("gemini-4") -> rates("0.3125", "1.25", "10.00")
        else -> null
    }
}

private fun xaiRates(model: String): Rates? {
    val m = model.substringAfterLast('/')
    return when {
        m.startsWith("grok-imagine") || m.contains("image") || m.contains("video") -> null
        m.startsWith("grok-3-mini") -> rates("0.075", "0.30", "0.50")
        m.startsWith("grok-code") -> rates("0.02", "0.20", "1.50")
        m.startsWith("grok-4") || m.startsWith("grok-3") -> rates("0.75", "3.00", "15.00")
        else -> null
    }
}

private fun openRouterRates(model: String): Rates? {
    val m = model.trim().lowercase()
    if (m.endsWith(":free")) return Rates(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO)
    val id = m.removeSuffix(":nitro")
    val vendor = id.substringBefore('/', "")
    val inner = id.substringAfter('/')
    if (vendor.isEmpty()) return null
    return when (vendor) {
        "openai" -> openAiRates(inner)
        "anthropic" -> anthropicRates(inner)
        "google" -> geminiRates(inner)
        "x-ai", "xai" -> xaiRates(inner)
        else -> null
    }
}

/** OpenAI official list prices in USD, static (no network call). */
object OpenAiTariff : Tariff {
    override val id = "openai"
    override val currency = "USD"
    override fun matches(baseUrl: String) = officialHttps(baseUrl, "api.openai.com")
    override fun source(http: OkHttpClient): PriceSource = PriceSource { StaticPriceTable(::openAiRates) }
}

/** Anthropic official list prices in USD, static (no network call). */
object AnthropicTariff : Tariff {
    override val id = "anthropic"
    override val currency = "USD"
    override fun matches(baseUrl: String) = officialHttps(baseUrl, "api.anthropic.com")
    override fun source(http: OkHttpClient): PriceSource = PriceSource { StaticPriceTable(::anthropicRates) }
}

/** Gemini API official list prices in USD, static (no network call). */
object GeminiTariff : Tariff {
    override val id = "gemini"
    override val currency = "USD"
    override fun matches(baseUrl: String) = officialHttps(baseUrl, "generativelanguage.googleapis.com")
    override fun source(http: OkHttpClient): PriceSource = PriceSource { StaticPriceTable(::geminiRates) }
}

/** xAI official list prices in USD, static (no network call). */
object XaiTariff : Tariff {
    override val id = "xai"
    override val currency = "USD"
    override fun matches(baseUrl: String) = officialHttps(baseUrl, "api.x.ai")
    override fun source(http: OkHttpClient): PriceSource = PriceSource { StaticPriceTable(::xaiRates) }
}

/** OpenRouter official list prices in USD, mapped from the listed vendor/model to its vendor family. */
object OpenRouterTariff : Tariff {
    override val id = "openrouter"
    override val currency = "USD"
    override fun matches(baseUrl: String) = officialHttps(baseUrl, "openrouter.ai")
    override fun source(http: OkHttpClient): PriceSource = PriceSource { StaticPriceTable(::openRouterRates) }
}
