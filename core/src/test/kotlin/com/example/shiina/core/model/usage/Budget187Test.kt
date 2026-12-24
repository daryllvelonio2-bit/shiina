package com.example.shiina.core.model.usage

import com.example.shiina.core.model.Usage
import com.example.shiina.core.model.usage.RunCost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

class Budget187Test {
    @Test fun softThresholdAtEightyPercent() {
        val tally = RunUsageTally(tokenBudget = 100)
        assertFalse(tally.softBudgetReached())
        tally.add(Usage(79, 0), httpAttempts = 1)
        assertFalse(tally.softBudgetReached())
        tally.add(Usage(1, 0), httpAttempts = 1)
        assertTrue(tally.softBudgetReached())
        assertEquals(80, RunUsageTally.SOFT_PERCENT)
    }

    @Test fun monthlyCheckUsesSeedPlusRunTokens() {
        val tally = RunUsageTally(monthlyTokensBefore = 50, monthlyTokenBudget = 100)
        tally.checkMonthly()
        tally.add(Usage(49, 0), httpAttempts = 1)
        tally.checkMonthly()
        tally.add(Usage(1, 0), httpAttempts = 1)
        try {
            tally.checkMonthly()
            fail("monthly cap must reject once seed + run reach it")
        } catch (e: com.example.shiina.core.model.ModelError.MonthlyBudgetExceeded) {
            assertEquals(100L, e.limit)
            assertEquals(100L, e.used)
        }
    }

    @Test fun costCapTripsOnHighEstimateUnpricedSkipped() {
        val rates = Rates(java.math.BigDecimal.ONE, java.math.BigDecimal.ONE, java.math.BigDecimal.ONE)
        val table = PriceTable { _, _ -> rates to rates }
        val cost = RunCost()
        val tally = tallyWithCost(cost)
        tally.checkCost(mapOf("t" to table))
        cost.add(fakeTariff(), "m", java.time.Instant.now(), Usage(500_000, 500_000), 1)
        try {
            tally.checkCost(mapOf("t" to table))
            fail("cost cap must trip at 1.0 CNY")
        } catch (e: com.example.shiina.core.model.ModelError.TaskCostBudgetExceeded) {
            assertEquals("1", e.limit)
            assertEquals("CNY", e.currency)
        }
    }

    private fun fakeTariff(): Tariff = object : Tariff {
        override val id = "t"
        override val currency = "CNY"
        override fun matches(baseUrl: String) = true
        override fun bucket(time: java.time.Instant) = 0
        override fun source(http: okhttp3.OkHttpClient) = PriceSource { null }
    }
    private fun tallyWithCost(cost: RunCost): RunUsageTally = RunUsageTally(cost = cost, costBudget = "1")

    @Test fun monthlyTokensSumCurrentMonthOnly() {
        val dir = Files.createTempDirectory("usage187").toFile()
        var now = 1_700_000_000_000L // Nov 2023
        val ledger = UsageLedger(File(dir, "ledger.json"), now = { now })
        ledger.record(UsageSource("p", "P", "m", UsagePurpose.Main), Usage(10, 5))
        assertEquals(15L, ledger.tokensThisMonth())
        assertFalse(ledger.monthlyExhausted(null))
        assertTrue(ledger.monthlyExhausted(15))
        assertFalse(ledger.monthlyExhausted(16))
        now += 40L * 24 * 3_600_000L // next month
        ledger.record(UsageSource("p", "P", "m", UsagePurpose.Main), Usage(1, 1))
        assertEquals(2L, ledger.tokensThisMonth())
    }
}
