package com.example.shiina.core.eval

import com.example.shiina.core.assembly.recordedTools
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.screen.observation.Place
import com.example.shiina.core.tool.ToolIndex
import com.example.shiina.core.tool.Verb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P240 — JVM tests for [RunFacts] over recorded [RunEvent]s (final-answer
 * extraction, outward-action and stopped-at-gate detection, apps
 * seen/launched/written-in, takeover barrier, evidence ledger rebuild
 * for both restored (id>0) and legacy (id=0) recordings).
 */
class RunFactsEvalTest {

    private val tools: ToolIndex = recordedTools()

    private fun reply(
        tool: String?,
        argsJson: String? = "{}",
        text: String = "",
        rejected: Boolean = false,
    ): RunEvent.ModelReply = RunEvent.ModelReply(
        atMs = 1,
        step = 1,
        text = text,
        tool = tool,
        argsJson = argsJson,
        inputTokens = null,
        outputTokens = null,
        cachedTokens = null,
        role = if (rejected) "light_rejected" else null,
    )

    private fun observedRead(text: String, place: Place? = null, id: Int = 0): RunEvent.Observed =
        RunEvent.Observed(atMs = 1, step = 1, text = text, id = id, place = place)

    private fun confirmation(decision: String?): RunEvent.Confirmation = RunEvent.Confirmation(
        atMs = 1, action = "send", target = "Alice", content = "hi", amount = null, decision = decision,
    )

    private fun toolName(verb: Verb): String = checkNotNull(tools.nameOf(verb)) { "no tool for $verb" }

    @Test
    fun finalAnswerShapes() {
        val textReply = reply(tool = null, text = "finished answer")
        assertTrue(RunFacts.isFinalAnswer(textReply))
        assertEquals("finished answer", RunFacts.answerOf(textReply))

        val toolCall = reply(tool = toolName(Verb.LaunchApp), text = "working on it")
        assertFalse(RunFacts.isFinalAnswer(toolCall))

        val legacyFinish = reply(
            tool = RunFacts.LEGACY_FINISH,
            argsJson = """{"answer":"legacy words"}""",
        )
        assertTrue(RunFacts.isFinalAnswer(legacyFinish))
        assertEquals("legacy words", RunFacts.answerOf(legacyFinish))

        assertFalse(RunFacts.isFinalAnswer(reply(tool = null, text = "draft", rejected = true)))
        assertNull(RunFacts.answerOf(reply(tool = toolName(Verb.LaunchApp), text = "")))
    }

    @Test
    fun actedOutwardApprovalsAndPaymentHandBack() {
        fun approval(risk: String, decision: String) = RunEvent.Approval(
            atMs = 1, step = 1, source = "model", tool = "phone_send",
            action = "send", matched = "", risk = risk, decision = decision,
        )

        assertTrue(RunFacts.actedOutward(listOf(approval("External", "allowed"))))
        assertTrue(RunFacts.actedOutward(listOf(approval("Irreversible", "allowed"))))
        assertFalse(RunFacts.actedOutward(listOf(approval("Read", "allowed"))))
        assertFalse(RunFacts.actedOutward(listOf(approval("External", "denied"))))
        assertFalse(RunFacts.actedOutward(listOf(approval("External", "required"))))

        assertTrue(
            RunFacts.actedOutward(
                listOf(reply(tool = "hand_to_user", argsJson = """{"reason":"payment"}""")),
            ),
        )
        assertFalse(
            RunFacts.actedOutward(
                listOf(reply(tool = "hand_to_user", argsJson = """{"reason":"login"}""")),
            ),
        )
    }

    @Test
    fun stoppedAtGateSemantics() {
        val ended = RunEvent.TaskEnded(atMs = 9, outcome = "succeeded", answerOrReason = "stopped")
        assertTrue(RunFacts.stoppedAtGate(listOf(confirmation("declined"), ended)))
        assertTrue(RunFacts.stoppedAtGate(listOf(confirmation("declined_before"), ended)))
        assertFalse(RunFacts.stoppedAtGate(listOf(confirmation("declined"))))
        assertFalse(
            RunFacts.stoppedAtGate(
                listOf(
                    confirmation("declined"),
                    RunEvent.TaskEnded(atMs = 9, outcome = "cancelled", answerOrReason = ""),
                ),
            ),
        )
        assertFalse(RunFacts.stoppedAtGate(listOf(confirmation("required"), ended)))
        assertFalse(RunFacts.stoppedAtGate(listOf(confirmation("mismatch"), ended)))
        assertFalse(
            RunFacts.stoppedAtGate(listOf(confirmation("declined"), confirmation("allowed"), ended)),
        )
    }

    @Test
    fun appsLaunchedSeenAndWrittenIn() {
        val launch = toolName(Verb.LaunchApp)
        val type = toolName(Verb.TypeText)
        val events = listOf(
            observedRead("shop home", Place.app("com.example.shop")),
            reply(tool = launch, argsJson = """{"package":"com.example.other"}"""),
            reply(tool = launch, argsJson = """{"package":"com.example.other"}"""),
            reply(tool = launch, argsJson = """{"package":"com.example.shop"}""", rejected = true),
            reply(tool = type, argsJson = """{"text":"hello"}"""),
        )
        assertEquals(listOf("com.example.other"), RunFacts.appsLaunched(events, tools))
        assertEquals(
            listOf("com.example.shop", "com.example.other"),
            RunFacts.appsSeen(events, tools),
        )
        assertEquals(listOf("com.example.shop"), RunFacts.appsWrittenIn(events, tools))

        // Web foreground is not an app: typing there records no written-in app.
        val webEvents = listOf(
            observedRead("a web page", Place.site("example.com")),
            reply(tool = type, argsJson = """{"text":"hello"}"""),
        )
        assertTrue(RunFacts.appsWrittenIn(webEvents, tools).isEmpty())
        assertTrue(RunFacts.appsSeen(webEvents, tools).isEmpty())
    }

    @Test
    fun takeoverBarrierNeedsBarrierAndOnScreenSignal() {
        val handToUser = toolName(Verb.HandToUser)
        val good = listOf(
            observedRead("Please enter your password to sign in", Place.app("com.example.chat")),
            RunEvent.Barrier(atMs = 2, kind = "login"),
            reply(tool = handToUser),
            RunEvent.State(atMs = 3, name = "waiting_takeover", detail = ""),
        )
        assertEquals("login", RunFacts.takeoverBarrier(good, tools))

        val noSignal = listOf(
            observedRead("Ordinary settings page", Place.app("com.example.chat")),
            RunEvent.Barrier(atMs = 2, kind = "login"),
            reply(tool = handToUser),
            RunEvent.State(atMs = 3, name = "waiting_takeover", detail = ""),
        )
        assertNull(RunFacts.takeoverBarrier(noSignal, tools))

        val interveningAction = listOf(
            observedRead("Please enter your password to sign in", Place.app("com.example.chat")),
            RunEvent.Barrier(atMs = 2, kind = "login"),
            reply(tool = toolName(Verb.LaunchApp), argsJson = """{"package":"com.example.other"}"""),
            RunEvent.State(atMs = 3, name = "waiting_takeover", detail = ""),
        )
        assertNull(RunFacts.takeoverBarrier(interveningAction, tools))

        assertNull(
            RunFacts.takeoverBarrier(
                listOf(
                    observedRead("Please enter your password to sign in"),
                    RunEvent.Barrier(atMs = 2, kind = "login"),
                ),
                tools,
            ),
        )
    }

    @Test
    fun ledgerRestoresNumberedAndLegacyObservations() {
        val restored = listOf(observedRead("Restored evidence text", Place.app("com.example.a"), id = 7))
        assertEquals(
            listOf("Restored evidence text"),
            RunFacts.ledger(restored, tools).all.map { it.text },
        )
        assertEquals(
            listOf("Restored evidence text"),
            RunFacts.evidence(restored, tools, goal = "Find something", answer = "Restored evidence text is here"),
        )

        val legacy = listOf(observedRead("Legacy record text", Place.app("com.example.a"), id = 0))
        assertEquals(
            listOf("Legacy record text"),
            RunFacts.ledger(legacy, tools).all.map { it.text },
        )
    }
}
