package com.example.shiina.core.model.usage

import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.Usage
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigDecimal
import java.time.Instant

/**
 * IMP-187 (remaining scope): the per-run COST budget soft wrap-up path.
 * [RunUsageTally.softCostReached] must fire at 80% of the cost cap (high
 * estimate end) and stay silent below it, with no cap, with no price
 * table, and on unpriced (partial) usage — mirroring the hard cap's
 * fail-open rule that uncounted usage never trips the cap.
 */
class Budget187CostSoftTest {
    private fun fakeTariff(): Tariff = object : Tariff {
        override val id = "t"
        override val currency = "CNY"
        override fun matches(baseUrl: String) = true
        override fun bucket(time: Instant) = 0
        override fun source(http: OkHttpClient) = PriceSource { null }
    }

    private fun table(): PriceTable {
        val rates = Rates(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE)
        return PriceTable { _, _ -> rates to rates }
    }

    private fun tallyWith(cost: RunCost, cap: String?): RunUsageTally =
        RunUsageTally(cost = cost, costBudget = cap)

    @Test fun softCostFiresAtEightyPercent() {
        val cost = RunCost()
        val tally = tallyWith(cost, "1")
        // 400k input + 400k output = 0.8 CNY at 1.0/million — exactly 80%.
        cost.add(fakeTariff(), "m", Instant.now(), Usage(400_000, 400_000), 1)
        assertTrue(tally.softCostReached(mapOf("t" to table())))
    }

    @Test fun softCostSilentBelowEighty() {
        val cost = RunCost()
        val tally = tallyWith(cost, "1")
        cost.add(fakeTariff(), "m", Instant.now(), Usage(399_999, 400_000), 1)
        assertFalse(tally.softCostReached(mapOf("t" to table())))
    }

    @Test fun softCostSilentWithoutCapOrTable() {
        val cost = RunCost()
        cost.add(fakeTariff(), "m", Instant.now(), Usage(900_000, 900_000), 1)
        assertFalse(tallyWith(cost, null).softCostReached(mapOf("t" to table())))
        assertFalse(tallyWith(cost, "1").softCostReached(emptyMap()))
        assertFalse(tallyWith(cost, "1").softCostReached(mapOf("t" to null)))
    }

    @Test fun softCostSilentOnUnpricedUsage() {
        val cost = RunCost()
        val tally = tallyWith(cost, "1")
        // No tariff -> partial, no estimate -> never trips (fail-open).
        cost.add(null, "m", Instant.now(), Usage(900_000, 900_000), 1)
        assertTrue(cost.isPartial())
        assertFalse(tally.softCostReached(mapOf("t" to table())))
    }

    @Test fun hardCostStillTripsAtFullCap() {
        val cost = RunCost()
        val tally = tallyWith(cost, "1")
        cost.add(fakeTariff(), "m", Instant.now(), Usage(500_000, 500_000), 1)
        try {
            tally.checkCost(mapOf("t" to table()))
            fail("hard cost cap must trip at 100%")
        } catch (e: ModelError.TaskCostBudgetExceeded) {
            assertEquals("1", e.limit)
            assertEquals("CNY", e.currency)
        }
    }

    // IMP-187 verify: the Settings cost field is denominated in CNY, so a
    // USD estimate over the raw number must never trip the cap (soft or
    // hard) — that would hard-abort a run for spending "1 CNY worth" of a
    // currency it never used.
    private fun usdTariff(): Tariff = object : Tariff {
        override val id = "u"
        override val currency = "USD"
        override fun matches(baseUrl: String) = true
        override fun bucket(time: Instant) = 0
        override fun source(http: OkHttpClient) = PriceSource { null }
    }

    @Test fun cnyCapIgnoresUsdEstimate() {
        val cost = RunCost()
        val tally = RunUsageTally(cost = cost, costBudget = "1", costBudgetCurrency = "CNY")
        cost.add(usdTariff(), "m", Instant.now(), Usage(900_000, 900_000), 1) // 1.8 USD
        assertFalse(tally.softCostReached(mapOf("u" to table())))
        try {
            tally.checkCost(mapOf("u" to table()))
        } catch (e: ModelError.TaskCostBudgetExceeded) {
            fail("CNY cap must not trip on a USD estimate")
        }
        // Same-currency cap still trips.
        val cnyTally = RunUsageTally(cost = cost, costBudget = "1", costBudgetCurrency = "USD")
        assertTrue(cnyTally.softCostReached(mapOf("u" to table())))
    }

    // IMP-187 verify: a partial estimate (any retry set partial=true) must
    // still trip the hard cap on its counted part. Gating the cap on
    // !isPartial() disabled it for the rest of the run after one retry.
    @Test fun hardCostTripsOnCountedPartWhenPartial() {
        val cost = RunCost()
        // httpAttempts=2 marks partial (one compatibility resend).
        cost.add(fakeTariff(), "m", Instant.now(), Usage(500_000, 500_000), 2)
        assertTrue(cost.isPartial())
        val tally = tallyWith(cost, "1")
        try {
            tally.checkCost(mapOf("t" to table()))
            fail("hard cost cap must trip on the counted part even when partial")
        } catch (e: ModelError.TaskCostBudgetExceeded) {
            assertEquals("1", e.limit)
        }
    }

    // IMP-187 verify: a failed price fetch (empty tables) must not poison
    // the estimate cache for the whole run — the next check with real
    // tables reprices and trips.
    @Test fun failedFetchDoesNotStick() {
        val cost = RunCost()
        cost.add(fakeTariff(), "m", Instant.now(), Usage(500_000, 500_000), 1)
        val tally = tallyWith(cost, "1")
        assertFalse(tally.softCostReached(emptyMap()))
        try {
            tally.checkCost(mapOf("t" to table()))
            fail("retried fetch must reprice and trip")
        } catch (e: ModelError.TaskCostBudgetExceeded) {
            assertEquals("1", e.limit)
        }
    }
}
