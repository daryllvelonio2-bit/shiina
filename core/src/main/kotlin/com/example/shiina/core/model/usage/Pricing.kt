package com.example.shiina.core.model.usage

import com.example.shiina.core.model.Usage
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames
import okhttp3.OkHttpClient
import java.math.BigDecimal
import java.time.Instant

/**
 * One task's cost estimate: [min]-[max] in [currency] at original precision (a range when the time bucket is uncertain), amounts empty when nothing was estimable;
 * [partial]: some calls were not counted (no reported usage, model absent from the price table, provider without a tariff, ...).
 * Old records hold only DeepSeek's CNY amounts (minCny / maxCny) and still read back.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class TaskCost(
    @JsonNames("minCny") val min: String? = null,
    @JsonNames("maxCny") val max: String? = null,
    val partial: Boolean = false,
    val currency: String = "CNY",
)

/** Per-million-token unit prices: cache-hit input, cache-miss input, output. */
data class Rates(val hit: BigDecimal, val miss: BigDecimal, val output: BigDecimal) {
    fun cost(hitTokens: Long, missTokens: Long, outputTokens: Long): BigDecimal =
        (hit * hitTokens.toBigDecimal() + miss * missTokens.toBigDecimal() + output * outputTokens.toBigDecimal()).movePointLeft(6)
}

/** One price table: a model's possible low and high unit prices in a given time bucket ([Tariff.bucket]); null when the model is absent. */
fun interface PriceTable {
    fun rates(model: String, bucket: Int): Pair<Rates, Rates>?
}

/**
 * How one provider bills: which endpoint addresses it recognizes, which currency, which pricing bucket a call time falls in (same bucket, same price range), and where its price table comes from.
 * A new provider just adds an implementation and registers it in [Tariffs.all].
 */
interface Tariff {
    val id: String
    val currency: String
    /** [baseUrl] is this provider's official endpoint (only official addresses count: relay prices differ). */
    fun matches(baseUrl: String): Boolean
    fun bucket(time: Instant): Int = 0
    /** Source of the price table; null when unreadable. */
    fun source(http: OkHttpClient): PriceSource
}

fun interface PriceSource {
    suspend fun table(): PriceTable?
}

object Tariffs {
    val all: List<Tariff> = listOf(
        DeepSeekTariff,
        OpenAiTariff,
        AnthropicTariff,
        GeminiTariff,
        XaiTariff,
        OpenRouterTariff,
    )

    fun forEndpoint(baseUrl: String): Tariff? = all.firstOrNull { it.matches(baseUrl) }
}

/** Price-table sources per provider, one per process (each cached separately). */
class PriceBook(http: OkHttpClient) {
    private val sources = Tariffs.all.associate { it.id to it.source(http) }

    suspend fun table(tariffId: String): PriceTable? = sources[tariffId]?.table()
}

/** One task's usage: totals accumulated by tariff, model, and bucket only, keeping no per-call data for long tasks. */
class RunCost {
    private data class Key(val tariff: String, val model: String, val bucket: Int)
    private data class Tokens(var hit: Long = 0, var miss: Long = 0, var output: Long = 0)
    private val calls = mutableMapOf<Key, Tokens>()
    private var currency: String? = null
    private val tariffs = linkedSetOf<String>()
    private var partial = false

    /** [tariff] null: this call's provider has no price list, recorded as uncounted. */
    @Synchronized
    internal fun add(tariff: Tariff?, model: String, time: Instant, usage: Usage?, httpAttempts: Int) {
        if (httpAttempts <= 0) return
        if (tariff == null) {
            partial = true
            return
        }
        // One task totals in a single currency; calls in other currencies count as uncounted
        if (currency != null && currency != tariff.currency) {
            partial = true
            return
        }
        currency = tariff.currency
        tariffs += tariff.id
        if (httpAttempts > 1) partial = true
        if (usage == null || usage.outputTokens < 0 || usage.cachedInputTokens !in 0..usage.inputTokens) {
            partial = true
            return
        }
        val tokens = calls.getOrPut(Key(tariff.id, model, tariff.bucket(time))) { Tokens() }
        tokens.hit += usage.cachedInputTokens.toLong()
        tokens.miss += (usage.inputTokens - usage.cachedInputTokens).toLong()
        tokens.output += usage.outputTokens.toLong()
    }

    /** Tariffs with counted usage (their price tables need fetching). */
    @Synchronized
    fun tariffsWithUsage(): Set<String> = calls.keys.mapTo(linkedSetOf()) { it.tariff }

    /** IMP-187: whether any call was left uncounted (no tariff, no usage, mixed currency...). */
    @Synchronized
    fun isPartial(): Boolean = partial

    /** [tables]: tariff -> price table (null when unavailable). Null when no tariffed provider was used. */
    @Synchronized
    fun estimate(tables: Map<String, PriceTable?>): TaskCost? {
        val unit = currency ?: return null
        var low: BigDecimal? = null
        var high: BigDecimal? = null
        var incomplete = partial
        for ((key, tokens) in calls) {
            val rates = tables[key.tariff]?.rates(key.model, key.bucket)
            if (rates == null) {
                incomplete = true
                continue
            }
            val a = rates.first.cost(tokens.hit, tokens.miss, tokens.output)
            val b = rates.second.cost(tokens.hit, tokens.miss, tokens.output)
            low = (low ?: BigDecimal.ZERO) + minOf(a, b)
            high = (high ?: BigDecimal.ZERO) + maxOf(a, b)
        }
        return TaskCost(low?.stripTrailingZeros()?.toPlainString(), high?.stripTrailingZeros()?.toPlainString(), incomplete, unit)
    }
}
