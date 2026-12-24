package com.example.shiina.core.cap.sandbox

import com.example.shiina.core.safety.guard.GuardCode
import com.example.shiina.core.safety.guard.Severity
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M38 — SandboxLoop is emitted by [SandboxGuard] from the enum (wire `sandbox_loop`); repeats warn
 * from the third failure and stop at the fifth; a success or a different command resets the count.
 */
class SandboxGuardTest {

    private val RunCommandName = "run_command"

    private fun fail(): JsonObject =
        buildJsonObject { put("ok", false); put("error", "boom") }

    @Test fun identicalFailuresWarnThenStopWithSandboxLoop() {
        val g = SandboxGuard()
        assertTrue(g.result(RunCommandName, JsonObject(emptyMap()), fail()).isEmpty())
        assertTrue(g.result(RunCommandName, JsonObject(emptyMap()), fail()).isEmpty())
        val warn = g.result(RunCommandName, JsonObject(emptyMap()), fail())
        assertEquals(listOf(GuardCode.SandboxLoop), warn.map { it.code })
        assertEquals(Severity.Warn, warn.single().severity)
        assertNull(g.stop)
        assertEquals(Severity.Warn, g.result(RunCommandName, JsonObject(emptyMap()), fail()).single().severity)
        val stop = g.result(RunCommandName, JsonObject(emptyMap()), fail())
        assertEquals(Severity.Stop, stop.single().severity)
        assertEquals(GuardCode.SandboxLoop, g.stop?.code)
        assertEquals("sandbox_loop", GuardCode.SandboxLoop.wire)
        assertEquals(GuardCode.SandboxLoop, GuardCode.of("sandbox_loop"))
    }

    @Test fun successResetsTheRepeatCount() {
        val g = SandboxGuard()
        repeat(2) { g.result(RunCommandName, JsonObject(emptyMap()), fail()) }
        assertTrue(g.result(RunCommandName, JsonObject(emptyMap()), buildJsonObject { put("ok", true) }).isEmpty())
        assertTrue(g.result(RunCommandName, JsonObject(emptyMap()), fail()).isEmpty())
        assertTrue(g.result(RunCommandName, JsonObject(emptyMap()), fail()).isEmpty())
        assertNull(g.stop)
    }

    @Test fun nonSandboxToolsAreIgnored() {
        val g = SandboxGuard()
        repeat(5) { assertTrue(g.result("phone_tap", JsonObject(emptyMap()), fail()).isEmpty()) }
        assertNull(g.stop)
    }

    @Test fun sandboxLoopHasFeedbackLead() {
        val lead = com.example.shiina.core.prompt.Feedback.format("guard.sandbox_loop", "count" to 3)
        assertTrue(lead.contains("3"))
    }
}
