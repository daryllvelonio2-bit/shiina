package com.example.shiina.core.agent

import com.example.shiina.core.model.Author
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.TokenEstimate
import com.example.shiina.core.prompt.Feedback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 11B wiring-readiness checks for the P5 context seams
 * (docs/shiina-parity-todo.md P5). ContextBuilder/ContextCompressor/
 * ContextLimits/ContextRecovery/HistoryPruner/CompactionPolicy/
 * TokenEstimate already existed and were already chained inside
 * ModelCaller.attemptMember; this file pins the cross-class invariants
 * (limits ordering, recovery-over-compression, prune-before-fold) that
 * single-class tests do not assert together. Pure JVM, no I/O.
 */
class ContextWiringTest {

    @Test
    fun limitsAlwaysOrderWindowAboveTriggerAboveTarget() {
        // Invariant ContextCompressor relies on: usable = window - output
        // reserve; trigger in [floor, usable]; target < trigger by >= margin;
        // margin satisfies the hysteresis the compressor adds after a fold.
        for (window in listOf(0, 1, 100, 4_096, 32_000, 128_000, 1_000_000)) {
            val limits = ContextLimits.of(window)
            assertEquals("window $window", window.coerceAtLeast(0), limits.window)
            assertTrue("window $window: usable<=window", limits.usable <= limits.window)
            assertTrue("window $window: trigger<=usable", limits.trigger <= limits.usable)
            assertTrue("window $window: target<trigger or both 0", limits.target <= limits.trigger)
            assertTrue("window $window: target<=usable", limits.target <= limits.usable)
            assertTrue("window $window: floor<=usable", limits.minTrigger <= limits.usable)
            if (limits.usable > 0) {
                assertTrue("window $window: trigger>=floor", limits.trigger >= limits.minTrigger)
                assertTrue("window $window: target<=trigger-margin", limits.target <= limits.trigger - limits.margin)
            }
        }
    }

    @Test
    fun triggerOverrideIsClampedIntoTheUsableBand() {
        val small = ContextLimits.of(32_000, triggerOverride = 1)
        assertTrue(small.trigger >= small.minTrigger)
        val huge = ContextLimits.of(32_000, triggerOverride = Int.MAX_VALUE)
        assertEquals(huge.usable, huge.trigger)
        val mid = ContextLimits.of(128_000, triggerOverride = 100_000)
        // 128k window reserves 32k for output, so usable is 96k and 100k clamps down to it.
        assertEquals(96_000, mid.trigger)
    }

    @Test
    fun recoveryRestoresUserWordsAndPinnedRulesAfterAGlossyFold() {
        // Even if a compression step dropped them, ContextRecovery.ensure
        // must put user wording and pinned context (memory/knowledge
        // envelopes) back at their original positions — never appended blindly.
        val userWords = Message(Role.User, listOf(Part.Text("book the cheaper train please")), Author.User)
        val memory = Message(Role.User, listOf(Part.Text(ContextBuilder.envelope(ContextKind.Memory, "memory", "user prefers window seats"))), Author.Shiina)
        val full = listOf(userWords, memory, Message(Role.Assistant, listOf(Part.Text("working on it")), Author.Shiina))
        val glossed = listOf(Message(Role.Assistant, listOf(Part.Text("summary of earlier steps")), Author.Shiina))

        val restored = ContextRecovery.ensure(full, glossed)
        val texts = restored.flatMap { it.parts }.filterIsInstance<Part.Text>().map { it.text }
        assertTrue(texts.any { it == "book the cheaper train please" })
        assertTrue(texts.any { it.contains("user prefers window seats") })
        // User wording keeps its place ahead of the memory envelope.
        assertTrue(texts.indexOf("book the cheaper train please") < texts.indexOfFirst { it.contains("user prefers window seats") })
    }

    @Test
    fun recoveryIsIdentityWhenNothingWasLost() {
        val full = listOf(
            Message(Role.User, listOf(Part.Text("first ask")), Author.User),
            Message(Role.Assistant, listOf(Part.Text("done")), Author.Shiina),
        )
        assertEquals(full, ContextRecovery.ensure(full, full))
    }

    @Test
    fun prunerShrinksOnlyBeforeTheCutAndKeepsCallResultPairing() {
        // HistoryPruner contract used by ContextCompressor's ladder: rounds
        // before the cut shrink, the kept window and anchors stay verbatim,
        // and every ToolCall still has its ToolResult (providers reject orphans).
        val tools = com.example.shiina.core.testing.TOOLS
        val big = """{"ok":true,"currentApp":"com.x","snapshotId":"s1","elements":[{"ref":"@e1","name":"${"x".repeat(500)}"}]}"""
        fun round(id: String, result: String) = listOf(
            Message(Role.Assistant, listOf(Part.ToolCall(id, "phone_observe", "{}")), Author.Shiina),
            Message(Role.Tool, listOf(Part.ToolResult(id, result, isError = false)), Author.Shiina),
        )
        val history = mutableListOf(Message(Role.User, listOf(Part.Text("look around")), Author.User))
        repeat(4) { history += round("c$it", big) }

        val pruned = HistoryPruner.prune(history, tools, HistoryPruner.Cut(window = 2))
        assertEquals(history.size, pruned.size)
        val callIds = pruned.flatMap { it.parts }.filterIsInstance<Part.ToolCall>().map { it.id }.toSet()
        val resultIds = pruned.flatMap { it.parts }.filterIsInstance<Part.ToolResult>().map { it.callId }.toSet()
        assertEquals(callIds, resultIds)
        // User wording is never shrunk.
        assertEquals("look around", (pruned.first().parts.single() as Part.Text).text)
        // The most recent rounds survive verbatim; at least one earlier round shrank.
        val results = pruned.flatMap { it.parts }.filterIsInstance<Part.ToolResult>()
        assertEquals(big, results.last().content)
        assertTrue(results.dropLast(2).any { it.content.length < big.length })
    }

    @Test
    fun tokenEstimateIsMonotonicAndClipRespectsBudget() {
        // The estimator every P5 trigger shares: more text never estimates
        // less, and clip() guarantees the budget it is handed.
        val base = "the quick brown fox jumps over the lazy dog "
        var previous = -1
        for (n in 1..6) {
            val est = TokenEstimate.of(base.repeat(n))
            assertTrue("estimate must grow with input (n=$n)", est > previous)
            previous = est
        }
        val clipped = TokenEstimate.clip(base.repeat(200), maxTokens = 100)
        assertTrue(TokenEstimate.of(clipped) <= 100)
        assertTrue(clipped.endsWith("…"))
        // Empty/zero budgets stay empty rather than going negative.
        assertEquals("", TokenEstimate.clip("anything", maxTokens = 0))
        assertEquals("", TokenEstimate.clip("", maxTokens = 10))
    }

    @Test
    fun compactionOverflowFiresOnceAndOnlyWhenSmaller() {
        // CompactionPolicy.overflow (ModelCaller retry-once rule): the first
        // ContextTooLong may re-fold harder and resend exactly once; a second
        // overflow in the same call must surface the error instead of looping.
        val state = CompactionState()
        val (firstState, firstAgain) = CompactionPolicy.overflow(state, retried = false) { true }
        assertTrue(firstState.aggressive)
        assertTrue(firstAgain)
        val (_, secondAgain) = CompactionPolicy.overflow(firstState, retried = true) { true }
        assertFalse(secondAgain)
        // If the harder fold does not actually shrink, do not resend.
        val (_, noShrink) = CompactionPolicy.overflow(state, retried = false) { false }
        assertFalse(noShrink)
    }

    @Test
    fun turnPolicyCloseoutStopsOfferingOperationTools() {
        // P2/P1 seam: after a closeout the final turn must offer only the
        // give-up verb (TurnPolicy.finalTools/FINAL_VERBS), for every reason.
        val specs = listOf("end_not_done", "phone_tap", "ask_user").map {
            com.example.shiina.core.model.ToolSpec(it, "", "{}")
        }
        val verbs = mapOf(
            "end_not_done" to com.example.shiina.core.tool.Verb.EndNotDone,
            "phone_tap" to com.example.shiina.core.tool.Verb.Tap,
            "ask_user" to com.example.shiina.core.tool.Verb.AskUser,
        )
        assertEquals(listOf("end_not_done"), TurnPolicy.finalTools(specs, verbs::get).map { it.name })
        for (reason in Closeout.entries) {
            val notice = TurnPolicy.closeout(reason)
            if (reason == Closeout.StepLimit) {
                assertEquals("out of steps", notice.source)
            } else {
                assertEquals(Feedback["closeout_source"], notice.source)
            }
            assertTrue(notice.text.isNotBlank())
        }
        // Unknown verbs never leak into the final offer.
        assertEquals(emptyList<String>(), TurnPolicy.finalTools(specs) { null }.map { it.name })
    }

    @Test
    fun limitsTargetLeavesRoomForOneMoreMarginOfGrowth() {
        // Hysteresis: after folding to target, history may grow a full margin
        // before the next fold — the compressor must not fold every step.
        val limits = ContextLimits.of(128_000)
        assertTrue(limits.margin > 0)
        assertTrue(limits.target + limits.margin <= limits.trigger)
        assertTrue(limits.trigger + limits.margin <= limits.usable)
    }

    @Test
    fun envelopeRoundTripsKindSourceAndBody() {
        // ContextRecovery/ContextBuilder depend on kindOf/sourceOf/bodyOf
        // parsing back exactly what envelope() wrote (pinned-rule identity).
        val body = "reference facts\nsecond line"
        val text = ContextBuilder.envelope(ContextKind.AppKnowledge, "Example · com.example", body)
        val message = Message(Role.User, listOf(Part.Text(text)), Author.Shiina)
        assertEquals(ContextKind.AppKnowledge, ContextBuilder.kindOf(message))
        assertEquals(ContextKind.AppKnowledge, ContextBuilder.kindOf(text))
        assertEquals("Example · com.example", ContextBuilder.sourceOf(message))
        assertEquals(body, ContextBuilder.bodyOf(message))
        assertNull(ContextBuilder.kindOf(Message(Role.User, listOf(Part.Text("plain user words")), Author.User)))
    }

}
