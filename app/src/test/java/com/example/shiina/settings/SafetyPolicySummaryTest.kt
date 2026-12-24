package com.example.shiina.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class SafetyPolicySummaryTest {
    @Test fun hubSummaryCountsRules() {
        assertEquals("Global mode", safetyPolicySummary(0))
        assertEquals("1 rule", safetyPolicySummary(1))
        assertEquals("3 rules", safetyPolicySummary(3))
    }
}
