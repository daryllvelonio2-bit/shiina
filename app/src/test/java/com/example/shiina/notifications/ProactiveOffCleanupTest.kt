package com.example.shiina.notifications

import com.example.shiina.core.proactive.NoticeInbox
import kotlinx.coroutines.async
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P193 off-state cleanup (wave 11J): [TriageRunner.clear] — the exact call
 * ProactiveRuntime.setEnabled(false) makes — must drop marks/counts and
 * never let a later poke resurrect sending while off. The runtime's other
 * halves (inbox/dedup/hints/live clears) are StateFlow clears covered by
 * their core tests; this pins the runner half on the JVM.
 *
 * No Context is touched: hooks are lambdas, the model builder refuses
 * (null target, gate NoModel would be reached only if poked while on —
 * off short-circuits first, which is the point).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProactiveOffCleanupTest {

    private fun runner(
        inbox: NoticeInbox = NoticeInbox(),
        on: () -> Boolean,
        logs: MutableList<String> = mutableListOf(),
    ): TriageRunner = TriageRunner(
        inbox = inbox,
        hooks = TriageHooks(
            target = { null },
            model = { null },
            tokensToday = { 0L },
            callsToday = { 0L },
            usageVersion = MutableStateFlow(0L),
            busy = MutableStateFlow(false),
        ),
        on = on,
        consent = { null },
        budgetLimit = { 0L },
        language = { "en" },
        log = { logs.add(it) },
    )

    @Test
    fun clearWhileOffPublishesOffAndPokeStaysOff() = runTest {
        var enabled = true
        val runner = runner(on = { enabled })
        runner.poke()
        // On but unwatched: paused, nothing sent (no host scope).
        assertEquals(TriageStatus.Paused, runner.state.value.status)

        enabled = false
        runner.clear()
        assertEquals(TriageStatus.Off, runner.state.value.status)
        assertTrue(runner.state.value.marks.isEmpty())
        assertEquals(0, runner.state.value.counts.pending)

        runner.poke()
        assertEquals(TriageStatus.Off, runner.state.value.status)
        runner.retryFailed()
        assertEquals(TriageStatus.Off, runner.state.value.status)
    }

    @Test
    fun watchPublishesOffWhenSwitchedOffMidWatch() = runTest {
        var enabled = true
        val logs = mutableListOf<String>()
        val runner = runner(on = { enabled }, logs = logs)
        val job = async {
            runner.watch(MutableStateFlow(false)) { false }
        }
        runCurrent()
        // Unlocked + on + no model -> NoModel gate publishes.
        advanceTimeBy(1)
        runCurrent()
        assertEquals(TriageStatus.NoModel, runner.state.value.status)

        enabled = false
        runner.poke()
        assertEquals(TriageStatus.Off, runner.state.value.status)

        job.cancel()
        runCurrent()
        assertEquals(TriageStatus.Off, runner.state.value.status)
    }
}
