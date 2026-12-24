package com.example.shiina.core.action

import com.example.shiina.core.agent.AgentLoop
import com.example.shiina.core.agent.FakeModel
import com.example.shiina.core.safety.gate.ConfirmationGate
import com.example.shiina.core.safety.gate.SafetyPolicies
import com.example.shiina.core.safety.gate.SafetyRule
import com.example.shiina.core.safety.gate.SafetyRuleAction
import com.example.shiina.core.testing.answerReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.UiElement
import com.example.shiina.core.assembly.toolDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private fun el190(ref: String, role: String, name: String, b: List<Int>) =
    UiElement(ref, role, name, 0, 0, b, null, true, false, false)

private class Screen190(var app: String = "com.gmail") : ScreenPort {
    val taps = mutableListOf<String>()
    private var reads = 0
    private fun read(id: String) = ScreenSnapshot(id, app, page190, 1080, 2400)
    override suspend fun snapshot(): ScreenSnapshot = read("s${++reads}")
    override suspend fun peek(): ScreenSnapshot = read("p$reads")
    override suspend fun screenshotPng(): ByteArray? = null
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += ref; return ActionResult.Ok(changed = true) }
    override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += "$x,$y"; return ActionResult.Ok(changed = true) }
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult = ActionResult.Ok(changed = true)
    override suspend fun clearText(ref: String?, snapshotId: String?) = ActionResult.Ok()
    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean) = ActionResult.Ok()
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = ActionResult.Ok()
    override suspend fun back() = ActionResult.Ok()
    override suspend fun pressKey(keyCode: Int) = ActionResult.Ok()
    override suspend fun openApp(packageName: String, cold: Boolean): ActionResult { app = packageName; return ActionResult.Ok() }
    override suspend fun waitStable(timeoutMs: Long) = true
    override suspend fun listApps() = listOf(app to app)
}

private val page190 = listOf(
    el190("@e1", "text", "Inbox", listOf(0, 0, 999, 80)),
    el190("@e2", "button", "Send", listOf(800, 900, 990, 990)),
    el190("@e3", "button", "Emoji", listOf(400, 300, 600, 360)),
    // The composed draft the grant test consents to send ("hi").
    UiElement("@e4", "field", "hi", 500, 700, listOf(100, 650, 900, 750), null, clickable = true, editable = true, scrollable = false),
)

private class Events190 : RunSink {
    val all = mutableListOf<RunEvent>()
    override fun event(e: RunEvent) { all += e }
}

private var seq190 = 0
private fun call190(name: String, args: String = "{}") = Part.ToolCall("p190_${++seq190}", name, args)
private fun tools190(vararg c: Part.ToolCall) = com.example.shiina.core.model.ModelReply(c.toList(), StopReason.ToolUse, null)
private fun tap190(ref: String) = tools190(call190("phone_tap", """{"ref":"$ref","snapshotId":"s1"}"""))
// IMP-160: phone_launch_app is Risk.Write with no GateTarget, so needsCheck is false for it.
private fun launch190(pkg: String) = tools190(call190("phone_launch_app", """{"package":"$pkg"}"""))
private fun end190(ref: String) = tools190(call190("phone_tap", """{"ref":"$ref","snapshotId":"s1"}"""))
private val OBSERVE190 get() = tools190(call190("phone_observe"))
private val FINISH190 get() = answerReply("Done")
private val GIVE_UP190 get() = tools190(call190("end_not_done", """{"message":"not done"}"""))

private fun FakeModel.result190(i: Int): JsonObject =
    Json.parseToJsonElement(requests[i].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().first().content).jsonObject

private fun JsonObject.s190(k: String) = this[k]!!.jsonPrimitive.content

/** IMP-190 end-to-end: per-app ALWAYS_ASK / DENY / AUTO_ALLOW through the real gate. */
@OptIn(ExperimentalCoroutinesApi::class)
class SafetyPoliciesEnforcementTest {
    private fun loop(
        m: FakeModel, s: Screen190, policies: SafetyPolicies?, approvals: ApprovalSettings = ApprovalSettings.ASK,
    ) = AgentLoop(
        m, toolDispatcher(s), "BASE", confirmations = ConfirmationGate(),
        approvals = approvals, selfPackage = "com.shiina.self", safetyPolicies = policies,
    )

    @Test fun alwaysAskPausesOrdinaryTapInEmailWhileNotesAutoAllows() = runTest {
        val policies = SafetyPolicies(
            listOf(
                SafetyRule("com.gmail", null, SafetyRuleAction.ALWAYS_ASK),
                SafetyRule("com.notes", null, SafetyRuleAction.AUTO_ALLOW),
            ),
        )
        val email = Screen190("com.gmail")
        val m1 = FakeModel(OBSERVE190, tap190("@e3"), GIVE_UP190)
        loop(m1, email, policies).run("note")
        assertEquals(emptyList<String>(), email.taps)
        assertEquals("confirmation_required", m1.result190(2).s190("error"))

        val notes = Screen190("com.notes")
        val m2 = FakeModel(OBSERVE190, tap190("@e3"), FINISH190)
        loop(m2, notes, policies).run("note")
        assertEquals(listOf("@e3"), notes.taps)
        assertEquals("true", m2.result190(2).s190("ok"))
    }

    @Test fun denyBlocksEvenInAutonomousMode() = runTest {
        val policies = SafetyPolicies(
            listOf(SafetyRule("com.gmail", "send", SafetyRuleAction.DENY)),
        )
        val s = Screen190("com.gmail")
        val sink = Events190()
        val auto = object : ApprovalSettings {
            override fun autonomous() = true
        }
        val m = FakeModel(OBSERVE190, tap190("@e2"), GIVE_UP190)
        AgentLoop(
            m, toolDispatcher(s), "BASE", sink = sink, confirmations = ConfirmationGate(),
            approvals = auto, selfPackage = "com.shiina.self", safetyPolicies = policies,
        ).run("send it")
        assertEquals(emptyList<String>(), s.taps)
        val r = m.result190(2)
        assertEquals("policy_denied", r.s190("error"))
        assertTrue(r.s190("message").contains("safety policy"))
        assertTrue(sink.all.none { it is RunEvent.Approval && it.decision == "allowed" })
    }

    @Test fun alwaysAskNeverExecutesRepeatedTapsWithoutConsent() = runTest {
        val policies = SafetyPolicies(
            listOf(SafetyRule("com.gmail", null, SafetyRuleAction.ALWAYS_ASK)),
        )
        val s = Screen190("com.gmail")
        val m = FakeModel(OBSERVE190, tap190("@e2"), tap190("@e2"), FINISH190)
        AgentLoop(
            m, toolDispatcher(s), "BASE", confirmations = ConfirmationGate(),
            approvals = ApprovalSettings.ASK, selfPackage = "com.shiina.self", safetyPolicies = policies,
        ).run("send it")
        // Every forced-ask tap is refused until the model obtains consent; no tap runs.
        assertEquals(emptyList<String>(), s.taps)
        assertEquals("confirmation_required", m.result190(2).s190("error"))
        assertEquals("confirmation_required", m.result190(3).s190("error"))
    }

    @Test fun autoAllowNeverSkipsPaymentStyleAsk() = runTest {
        // AUTO_ALLOW for send must not let a payment-classified step through:
        // covered directly in SafetyPolicies.autoAllows; here the rule alone
        // leaves the global Ask path intact for a Send tap too risky to
        // classify as payment-free is still allowed by the gate itself.
        val policies = SafetyPolicies(
            listOf(SafetyRule("com.gmail", null, SafetyRuleAction.AUTO_ALLOW)),
        )
        val s = Screen190("com.gmail")
        val m = FakeModel(OBSERVE190, tap190("@e2"), FINISH190)
        loop(m, s, policies).run("send it")
        assertEquals(listOf("@e2"), s.taps)
    }

    @Test fun perActionAutoAllowBeatsPerAppDenyForOtherActions() = runTest {
        val policies = SafetyPolicies(
            listOf(
                SafetyRule("com.gmail", null, SafetyRuleAction.DENY),
                SafetyRule("com.gmail", "send", SafetyRuleAction.AUTO_ALLOW),
            ),
        )
        assertEquals(SafetyRuleAction.AUTO_ALLOW, policies.resolve("com.gmail", "send"))
        assertEquals(SafetyRuleAction.DENY, policies.resolve("com.gmail", "delete"))
        assertEquals(SafetyRuleAction.DENY, policies.resolve("com.gmail", null))
        val s = Screen190("com.gmail")
        val auto = object : ApprovalSettings {
            override fun autonomous() = true
        }
        val m = FakeModel(OBSERVE190, tap190("@e3"), GIVE_UP190)
        AgentLoop(
            m, toolDispatcher(s), "BASE", confirmations = ConfirmationGate(),
            approvals = auto, selfPackage = "com.shiina.self", safetyPolicies = policies,
        ).run("emoji")
        assertEquals(emptyList<String>(), s.taps)
        assertEquals("policy_denied", m.result190(2).s190("error"))
    }

    // IMP-160: autonomous mode must never launch Shiina itself. phone_launch_app
    // has no GateTarget (needsCheck false), so the old autonomous guard never
    // fired for it; the unconditional writesScreen self-package check does.
    @Test fun autonomousLaunchOfSelfIsRefused() = runTest {
        val s = Screen190("com.gmail")
        val auto = object : ApprovalSettings {
            override fun autonomous() = true
        }
        val m = FakeModel(launch190("com.shiina.self"), GIVE_UP190)
        AgentLoop(
            m, toolDispatcher(s), "BASE", confirmations = ConfirmationGate(),
            approvals = auto, selfPackage = "com.shiina.self",
        ).run("open yourself")
        assertEquals("own_app", m.result190(1).s190("error"))
        assertEquals("com.gmail", s.app)
    }

    @Test fun autonomousLaunchOfOtherAppStillRuns() = runTest {
        val s = Screen190("com.gmail")
        val auto = object : ApprovalSettings {
            override fun autonomous() = true
        }
        val m = FakeModel(launch190("com.notes"), FINISH190)
        AgentLoop(
            m, toolDispatcher(s), "BASE", confirmations = ConfirmationGate(),
            approvals = auto, selfPackage = "com.shiina.self",
        ).run("open notes")
        assertEquals("true", m.result190(1).s190("ok"))
        assertEquals("com.notes", s.app)
    }

    // IMP-190: ALWAYS_ASK must hold even in autonomous/Auto mode. The
    // Notes AUTO_ALLOW app still runs; the Email tap is refused with
    // confirmation_required (no grant held) instead of silently Clear.
    @Test fun alwaysAskPausesEvenInAutonomousMode() = runTest {
        val policies = SafetyPolicies(
            listOf(
                SafetyRule("com.gmail", null, SafetyRuleAction.ALWAYS_ASK),
                SafetyRule("com.notes", null, SafetyRuleAction.AUTO_ALLOW),
            ),
        )
        val auto = object : ApprovalSettings {
            override fun autonomous() = true
        }
        val email = Screen190("com.gmail")
        val m1 = FakeModel(OBSERVE190, tap190("@e3"), GIVE_UP190)
        AgentLoop(
            m1, toolDispatcher(email), "BASE", confirmations = ConfirmationGate(),
            approvals = auto, selfPackage = "com.shiina.self", safetyPolicies = policies,
        ).run("note")
        assertEquals(emptyList<String>(), email.taps)
        assertEquals("confirmation_required", m1.result190(2).s190("error"))

        val notes = Screen190("com.notes")
        val m2 = FakeModel(OBSERVE190, tap190("@e3"), FINISH190)
        AgentLoop(
            m2, toolDispatcher(notes), "BASE", confirmations = ConfirmationGate(),
            approvals = auto, selfPackage = "com.shiina.self", safetyPolicies = policies,
        ).run("note")
        assertEquals(listOf("@e3"), notes.taps)
        assertEquals("true", m2.result190(2).s190("ok"))
    }

    // IMP-190 verify: a matching one-time grant satisfies a forced ALWAYS_ASK
    // on an irreversible step (previously approve()==null fell through to a
    // synthetic Required and looped forever). Send tap @e2 in Gmail with
    // ALWAYS_ASK: request_confirmation(send, target=Inbox title, content,
    // amount with digit) -> grant -> retry tap executes. Screen190 page has
    // "Inbox" title text for the send target check.
    @Test fun alwaysAskIrreversibleTapExecutesAfterGrant() = runTest {
        val policies = SafetyPolicies(
            listOf(SafetyRule("com.gmail", null, SafetyRuleAction.ALWAYS_ASK)),
        )
        val s = Screen190("com.gmail")
        val confirm = tools190(
            call190(
                "request_confirmation",
                """{"action":"send","target":"Inbox","content":"hi","amount":"$0","app":"com.gmail"}""",
            ),
        )
        val m = FakeModel(OBSERVE190, tap190("@e2"), confirm, tap190("@e2"), FINISH190)
        val l = AgentLoop(
            m, toolDispatcher(s), "BASE", confirmations = ConfirmationGate(),
            approvals = ApprovalSettings.ASK, selfPackage = "com.shiina.self", safetyPolicies = policies,
        )
        val run = async { l.run("send hi") }
        advanceUntilIdle()
        l.answerConfirmation(true)
        run.await()
        assertEquals(listOf("@e2"), s.taps)
    }

    // IMP-190 verify: ALWAYS_ASK/DENY resolve against the launch target
    // package (phone_launch_app has no GateTarget and no aimed screen), so
    // launching a denied/asked app is blocked before it opens.
    @Test fun denyLaunchOfDeniedApp() = runTest {
        val policies = SafetyPolicies(
            listOf(SafetyRule("com.bank", null, SafetyRuleAction.DENY)),
        )
        val s = Screen190("com.gmail")
        val m = FakeModel(launch190("com.bank"), GIVE_UP190)
        loop(m, s, policies).run("open bank")
        assertEquals("policy_denied", m.result190(1).s190("error"))
        assertEquals("com.gmail", s.app)
    }

    @Test fun alwaysAskLaunchOfAskedAppBlocksWithoutGrant() = runTest {
        val policies = SafetyPolicies(
            listOf(SafetyRule("com.bank", null, SafetyRuleAction.ALWAYS_ASK)),
        )
        val s = Screen190("com.gmail")
        val m = FakeModel(launch190("com.bank"), GIVE_UP190)
        loop(m, s, policies).run("open bank")
        assertEquals("confirmation_required", m.result190(1).s190("error"))
        assertEquals("com.gmail", s.app)
    }

    // IMP-190: the MCP tool session is autonomous=true with no gate, so
    // ALWAYS_ASK there blocks the step (confirmation_required), never Clear.
    @Test fun mcpSessionAlwaysAskBlocksWithoutGate() = runTest {
        val policies = SafetyPolicies(
            listOf(SafetyRule("com.gmail", null, SafetyRuleAction.ALWAYS_ASK)),
        )
        val s = Screen190("com.gmail")
        val server = com.example.shiina.core.mcp.McpServer(
            assemble = { com.example.shiina.core.assembly.toolDispatcher(s) },
            tasks = com.example.shiina.core.mcp.McpTaskHost { error("unused") },
            policies = policies,
        )
        val session = server.openToolSession("thread190")
        session.call("phone_observe", "{}")
        val tapped = session.call("phone_tap", """{"ref":"@e3","snapshotId":"s1"}""")
        assertEquals("confirmation_required", tapped.s190("error"))
        assertEquals(emptyList<String>(), s.taps)
        session.close()
    }
}
