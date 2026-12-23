package com.example.shiina.core.model.usage

import com.example.shiina.core.model.Usage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
