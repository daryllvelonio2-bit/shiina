package com.example.shiina.core.model.usage

import com.example.shiina.core.model.HttpSupport
import com.example.shiina.core.model.ModelError
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** Pricing for DeepSeek's official endpoint: CNY; Beijing-time weekday peak hours may bill at peak rates, recorded as [PEAK]. */
object DeepSeekTariff : Tariff {
    override val id = "deepseek"
    override val currency = "CNY"
    const val OFF_PEAK = 0
    const val PEAK = 1
    private val china = ZoneId.of("Asia/Shanghai")
    private val peakWindows = listOf(LocalTime.of(9, 0) to LocalTime.of(12, 0), LocalTime.of(14, 0) to LocalTime.of(18, 0))

    override fun matches(baseUrl: String) = DeepSeekPriceTable.isOfficialEndpoint(baseUrl)

    override fun bucket(time: Instant): Int {
        val local = time.atZone(china)
        // A nominal weekday peak may be a statutory holiday, so the range is computed at both rates.
        val peak = local.dayOfWeek.value <= 5 && peakWindows.any { (from, to) -> local.toLocalTime() >= from && local.toLocalTime() < to }
        return if (peak) PEAK else OFF_PEAK
    }

    override fun source(http: OkHttpClient): PriceSource = DeepSeekPriceCache(http).let { cache -> PriceSource { cache.prices() } }
}

class DeepSeekPriceTable private constructor(private val models: Map<String, Pair<Rates, Rates>>) : PriceTable {
    /** Off-peak has only the off-peak rate; a possible peak lies between the off-peak and peak rates. */
    override fun rates(model: String, bucket: Int): Pair<Rates, Rates>? = models[model]?.let { (offPeak, peak) ->
        if (bucket == DeepSeekTariff.PEAK) offPeak to peak else offPeak to offPeak
    }

    companion object {
        private val directUrls = setOf("https://api.deepseek.com", "https://api.deepseek.com/v1", "https://api.deepseek.com/anthropic")
        private val modelId = Regex("(deepseek-[a-z0-9-]+)(?:\\([0-9]+\\))?")
        private val yuan = Regex("¥?\\s*([0-9]{1,7}(?:\\.[0-9]{1,8})?)\\s*(?:yuan|rmb|cny)?", RegexOption.IGNORE_CASE)
        private val peakPolicy = Regex("(?i)beijing.*monday.*friday.*9:00.*12:00.*14:00.*18:00.*peak")

        fun isOfficialEndpoint(baseUrl: String): Boolean = baseUrl.trim().toHttpUrlOrNull()?.toString()?.trimEnd('/') in directUrls

        internal fun parse(markdown: String): DeepSeekPriceTable? {
            val compact = markdown.filterNot(Char::isWhitespace)
            if (!peakPolicy.containsMatchIn(compact)) return null
            val rows = markdown.lineSequence().filter { it.trimStart().startsWith('|') }.map { row ->
                row.trim().removePrefix("|").removeSuffix("|").split('|').map { it.trim().trim('`') }
            }.toList()
            val header = rows.firstOrNull { it.size >= 4 && it.take(3).all { cell -> cell.equals("model", ignoreCase = true) } } ?: return null
            val ids = header.drop(3).map { modelId.matchEntire(it)?.groupValues?.get(1) ?: return null }
            if (ids.distinct().size != ids.size) return null
            val prices = mutableMapOf<Pair<Boolean, Int>, List<BigDecimal>>()
            for (row in rows.filter { it.firstOrNull()?.startsWith("price", ignoreCase = true) == true }) {
                if (row.size != header.size) return null
                val category = row[1].lowercase().filterNot(Char::isWhitespace)
                val meter = when {
                    "input" in category && ("cachemiss" in category || "cacheunhit" in category || "uncached" in category || "notcached" in category) -> 1
                    "input" in category && ("cachehit" in category || "cached" in category) -> 0
                    "output" in category -> 2
                    else -> return null
                }
                val period = row[2].lowercase()
                val peak = when {
                    "off" in period || "idle" in period || "non-peak" in period || "nonpeak" in period -> false
                    "peak" in period -> true
                    else -> return null
                }
                val amounts = row.drop(3).map { yuan.matchEntire(it)?.groupValues?.get(1)?.toBigDecimalOrNull() ?: return null }
                if (prices.put(peak to meter, amounts) != null) return null
            }
            if (prices.size != 6) return null
            val rates = ids.mapIndexed { i, id ->
                fun at(peak: Boolean) = Rates(
                    prices.getValue(peak to 0)[i], prices.getValue(peak to 1)[i], prices.getValue(peak to 2)[i],
                )
                id to (at(false) to at(true))
            }.toMap().toMutableMap()
            rates["deepseek-flash"]?.let { flash ->
                if (Regex("(?i)flash.*pric").containsMatchIn(compact)) {
                    for (alias in listOf("deepseek-v4-flash", "deepseek-v4-flash-vision-exp")) {
                        if ("`$alias`" in markdown) rates.putIfAbsent(alias, flash)
                    }
                }
            }
            return DeepSeekPriceTable(rates)
        }
    }
}

/** The price table is published on the official site. When a single fetch fails, keep using the last verified table briefly. */
class DeepSeekPriceCache(http: OkHttpClient, private val now: () -> Instant = Instant::now) {
    private val http = http.newBuilder().followRedirects(false).callTimeout(1500, TimeUnit.MILLISECONDS).build()
    private val mutex = Mutex()
    private var attemptedAt: Instant? = null
    private var snapshot: Pair<Instant, DeepSeekPriceTable>? = null

    suspend fun prices(): DeepSeekPriceTable? = mutex.withLock {
        val time = now()
        fun recent(at: Instant, maxAge: Duration): Boolean = !time.isBefore(at) && time.isBefore(at.plus(maxAge))
        snapshot?.takeIf { recent(it.first, Duration.ofHours(1)) }?.let { return@withLock it.second }
        if (attemptedAt?.let { recent(it, Duration.ofMinutes(1)) } != true) {
            attemptedAt = time
            val response = try {
                HttpSupport.execute(http, Request.Builder().url(PRICE_URL).build())
            } catch (_: ModelError) {
                null
            }
            if (response?.status == 200) {
                DeepSeekPriceTable.parse(response.body)?.let { snapshot = time to it }
            }
        }
        snapshot?.takeIf { recent(it.first, Duration.ofHours(24)) }?.second
    }

    companion object {
        private const val PRICE_URL = "https://api-docs.deepseek.com/zh-cn/quick_start/pricing.md"
    }
}
