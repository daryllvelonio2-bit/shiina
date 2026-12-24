package com.example.shiina.settings

import com.example.shiina.core.model.Author
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.StreamingChatModel
import com.example.shiina.core.model.Usage
import com.example.shiina.core.model.usage.PriceTable
import com.example.shiina.core.model.usage.Tariff
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.time.Instant

/**
 * IMP-193 real TTFT probe over one saved provider/model. Uses streaming
 * when the adapter supports it (first visible text = TTFT); otherwise
 * times complete(). Failures carry ProviderModelFactory.probeReason,
 * never invented numbers. Nothing is saved by probing.
 *
 * Cost is measured, not guessed: when [tariff] prices this provider, the
 * probe call's real reported usage is costed through that tariff's own
 * price table. Free and loopback-local routes are an explicit zero. Any
 * other provider reports unknown cost (null), and a tariffed provider
 * whose adapter reports no usage also stays unknown.
 */
object LatencyBenchmark {

    /** Per-candidate probe budget, so one hung endpoint cannot stall the whole test. */
    const val PROBE_TIMEOUT_MS: Long = 30_000L

    suspend fun measure(
        provider: StoredProvider,
        model: String,
        build: (StoredProvider, String) -> ChatModel =
            { p, m -> ProviderModelFactory.build(p, m) },
        nowMs: () -> Long = { System.currentTimeMillis() },
        timeoutMs: Long = PROBE_TIMEOUT_MS,
        tariff: Tariff? = null,
        priceTable: PriceTable? = null,
        nowInstant: () -> Instant = { Instant.now() },
    ): FallbackChainBuilder.Measured {
        val m = model.trim()
        if (m.isBlank()) return FallbackChainBuilder.Measured(provider, model, error = "blank model")
        return try {
            val chat = build(provider, m)
            val messages = listOf(Message(Role.User, listOf(Part.Text("Reply with ok.")), Author.User))
            val started = nowMs()
            var firstAt: Long? = null
            val reply = withTimeout(timeoutMs) {
                if (chat is StreamingChatModel) {
                    chat.completeStreaming("Reply with the single word ok.", messages, emptyList()) { text ->
                        if (firstAt == null && text.isNotBlank()) firstAt = nowMs()
                    }
                } else {
                    chat.complete("Reply with the single word ok.", messages, emptyList()).also {
                        if (firstAt == null) firstAt = nowMs()
                    }
                }
            }
            val usage = reply.usage
            val (cost, currency) = probeCost(provider, m, tariff, priceTable, usage, nowInstant)
            FallbackChainBuilder.Measured(
                provider = provider,
                model = m,
                ttftMs = ((firstAt ?: nowMs()) - started).coerceAtLeast(0L),
                usageInputTokens = usage?.inputTokens?.toLong(),
                usageOutputTokens = usage?.outputTokens?.toLong(),
                costEstimate = cost,
                costCurrency = currency,
            )
        } catch (e: TimeoutCancellationException) {
            FallbackChainBuilder.Measured(
                provider, m,
                error = "No answer within ${timeoutMs / 1_000} s.",
                timedOut = true,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            FallbackChainBuilder.Measured(provider, m, error = ProviderModelFactory.probeReason(e))
        }
    }

    /**
     * The probe call's own cost. Zero for the free/local routes; priced
     * from the tariff's table when usage was reported; otherwise unknown.
     */
    private fun probeCost(
        provider: StoredProvider,
        model: String,
        tariff: Tariff?,
        priceTable: PriceTable?,
        usage: Usage?,
        nowInstant: () -> Instant,
    ): Pair<Double?, String?> {
        if (FallbackChainBuilder.isZeroCostRoute(provider)) return 0.0 to tariff?.currency
        if (tariff == null || priceTable == null || usage == null) return null to null
        if (usage.outputTokens < 0 || usage.cachedInputTokens !in 0..usage.inputTokens) return null to null
        val bucket = tariff.bucket(nowInstant())
        val rates = priceTable.rates(model, bucket) ?: return null to null
        val miss = (usage.inputTokens - usage.cachedInputTokens).toLong()
        val low = rates.first.cost(usage.cachedInputTokens.toLong(), miss, usage.outputTokens.toLong()).toDouble()
        val high = rates.second.cost(usage.cachedInputTokens.toLong(), miss, usage.outputTokens.toLong()).toDouble()
        return minOf(low, high) to tariff.currency
    }

    suspend fun measureAll(
        picks: List<Pair<StoredProvider, String>>,
        build: (StoredProvider, String) -> ChatModel =
            { p, m -> ProviderModelFactory.build(p, m) },
        timeoutMs: Long = PROBE_TIMEOUT_MS,
        tariffs: Map<String, Tariff> = emptyMap(),
        priceTables: Map<String, PriceTable?> = emptyMap(),
        nowMs: () -> Long = { System.currentTimeMillis() },
        nowInstant: () -> Instant = { Instant.now() },
    ): List<FallbackChainBuilder.Measured> = picks.map { (p, m) ->
        val tariff = tariffs[p.name]
        measure(
            provider = p,
            model = m,
            build = build,
            nowMs = nowMs,
            timeoutMs = timeoutMs,
            tariff = tariff,
            priceTable = tariff?.let { priceTables[it.id] },
            nowInstant = nowInstant,
        )
    }

    /**
     * One tariff price table per distinct provider in [picks], fetched
     * through the same lazy source the run price book uses. Providers
     * without a registered tariff (and the free/local routes) need no
     * fetch. A fetch failure leaves that provider's cost unknown.
     */
    suspend fun priceTablesFor(
        picks: List<Pair<StoredProvider, String>>,
        tariffs: Map<String, Tariff>,
        fetch: suspend (Tariff) -> PriceTable?,
    ): Map<String, PriceTable?> {
        val needed = picks.mapNotNull { (p, _) -> tariffs[p.name] }.distinctBy { it.id }
        return needed.associate { it.id to runCatching { fetch(it) }.getOrNull() }
    }
}
