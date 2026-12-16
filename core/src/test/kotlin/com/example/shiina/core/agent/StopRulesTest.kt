package com.example.shiina.core.agent

import com.example.shiina.core.safety.guard.GuardCode
import com.example.shiina.core.safety.guard.GuardVerdict
import com.example.shiina.core.safety.guard.Severity
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Outcome wording when injection fails on self-drawn / anti-automation UIs (WeChat, GitHub clients, etc.): tell the user "this app does not respond to automation",
 * instead of only describing the symptom "controls cannot be read".
 */
class StopRulesTest {
    @Test fun treeBlindNoProgressSaysAppUnresponsive() {
        val v = GuardVerdict(GuardCode.NoProgress, Severity.Stop, buildJsonObject { put("treeBlind", true) })
        assertTrue(StopRules.guard(v).reason.contains("not respond"))
    }

    @Test fun plainNoProgressKeepsGenericMessage() {
        val v = GuardVerdict(GuardCode.NoProgress, Severity.Stop, buildJsonObject { put("unchanged", 3) })
        assertTrue(StopRules.guard(v).reason.contains("screen never changed"))
    }
}
