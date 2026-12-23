package com.example.shiina.task

import android.content.Context
import com.example.shiina.core.action.ConfirmChoice
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.run.InputReceipt
import com.example.shiina.core.run.RunInput
import com.example.shiina.core.run.RunPhase
import com.example.shiina.core.run.TaskCenter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * P24 — lifecycle control for one [TaskRun], adapted from Shiina's
 * TaskRunControl onto Shiina's public ChatLoopRunner API
 * (`start`/`stop`/`send`/`handle`/`currentState`/`activeAskId` in
 * chat/ChatLoopRunner.kt) plus the core TaskCenter marks
 * (`markRunning` here; result/end marks are the service's, in TaskService).
 *
 * Cancellation honesty: [cancel] goes through the runner itself —
 * `runner.handle?.cancel()` plus `runner.stop()` (which cancels the inbox
 * handle and the loop). State flags alone never cancel anything. Queued
 * runs have no runner yet; the service cancels those through
 * `TaskCenter.cancelIfQueued` before ever reaching this class.
 */
class TaskRunControl(
    private val run: TaskRun,
    private val center: () -> TaskCenter<TaskRun>,
    private val onStateChanged: (TaskRun, TaskState) -> Unit,
    private val onFinished: (TaskRun, TaskState) -> Unit,
    /**
     * P31: scope for the post-start handle poll that publishes this run's
     * [com.example.shiina.core.run.SteerCoordinator]; null (unwrapped/test
     * constructions) simply never publishes one. TaskService passes its
     * serviceScope.
     */
    private val scope: CoroutineScope? = null,
    /** P31: the service's follow-up glue, read at [begin] time; null keeps steers coordinator-less. */
    private val followUpGlue: () -> FollowUpHostGlue? = { null },
) {
    /**
     * Creates the runner (through the host port) and starts it.
     * Returns false — starting nothing — when the host supplies no runner
     * or no configured model; the caller then ends the registration
     * through the TaskCenter instead of leaving a phantom run.
     * `markRunning` fires just before `runner.start(...)`: that is the
     * moment core considers the persisted follow-up consumed.
     */
    fun begin(context: Context, host: TaskHostPort): Boolean {
        if (run.runner != null) return true
        val runner = host.createRunner(context, run.conversationId) ?: return false
        val model = host.modelFor(context) ?: return false
        run.runner = runner
        center().markRunning(run)
        run.job = runner.start(
            model = model,
            goal = run.goal,
            priorTurns = host.priorTurnsFor(run.conversationId),
            onState = { state ->
                run.lastState = state
                onStateChanged(run, state)
            },
            onActivity = { _ -> },
            onFinished = { state -> finish(state) },
            onRunId = { runId -> run.runnerRunId = runId },
        )
        // P31: publish this run's SteerCoordinator once the runner's handle
        // exists. ChatLoopRunner assigns `handle` inside its IO start
        // coroutine (IMP-031: awaited on its handleFlow instead of polling
        // every 100ms; the isFinished guard is re-checked after publish).
        // The coordinator works on the handle's own inbox (a fresh inbox
        // would accept steers that go nowhere); unconsumed steers are
        // handed off in finish() below. There is deliberately no
        // ACTION_STEER entry point in TaskService yet — handoff-on-finish
        // is correct regardless of who feeds the inbox.
        val glue = followUpGlue()
        val publishScope = scope
        if (glue != null && publishScope != null) {
            publishScope.launch {
                val handle = runner.awaitHandle()
                if (run.isFinished) return@launch
                val inbox = handle.inbox
                run.steerCoordinator = glue.steerCoordinatorFor(
                    inbox = inbox,
                    conversationId = run.conversationId,
                    stopPressed = { run.isFinished },
                    loopState = { runner.currentState() },
                )
            }
        }
        return true
    }

    /** Terminal callback from the runner; fires [onFinished] exactly once. */
    fun finish(state: TaskState) {
        if (!run.finishedOnce.compareAndSet(false, true)) return
        // P31: unconsumed steers land in the persistent follow-up queue as
        // the next task (or are discarded when the run was cancelled)
        // instead of vanishing with the inbox. Before onFinished so the
        // service's drain-on-resume/promotion sees them either way.
        run.steerCoordinator?.handoffUnconsumed(cancelled = state is TaskState.Cancelled)
        onFinished(run, state)
    }

    /** Real cancellation through the runner (handle cancel + stop). False when never begun. */
    fun cancel(): Boolean {
        val runner = run.runner ?: return false
        runner.handle?.cancel()
        runner.stop()
        return true
    }

    suspend fun send(input: RunInput): InputReceipt =
        run.runner?.send(input) ?: InputReceipt.Closed

    /** Steer into the running task. The receipt tells the caller whether to defer as a follow-up. */
    suspend fun steer(messageId: String, text: String): InputReceipt =
        send(RunInput.Steer(messageId, text))

    /**
     * P31: steer through the run's published [SteerCoordinator] when one
     * exists (notes tracked, unconsumed steers handed off at [finish]);
     * before publication — or when the service has no follow-up glue —
     * falls back to the runner handle's inbox directly. False only when
     * there is no live run/handle to take the steer.
     */
    fun steerCoordinated(text: String): Boolean {
        val coordinator = run.steerCoordinator
        if (coordinator != null) {
            coordinator.steer(text)
            return true
        }
        val inbox = run.runner?.handle?.inbox ?: return false
        return inbox.steer("steer-${System.nanoTime()}", text) == InputReceipt.Accepted
    }

    /** Answer a WaitingInput ask, with the ask id read from the runner (ChatModels pattern).
     *  When [expectedAskId] is given (notification reply taps, IMP-129), a reply
     *  stamped for a superseded ask is dropped instead of answering the live one. */
    suspend fun answer(text: String, expectedAskId: String? = null): Boolean {
        val runner = run.runner ?: return false
        if (run.lastState !is TaskState.WaitingInput) return false
        if (!ConfirmationNotifier.askMatches(expectedAskId, runner.activeAskId())) return false
        return runner.send(RunInput.Answer(text, runner.activeAskId())) == InputReceipt.Accepted
    }

    /** Confirm/deny a WaitingConfirmation ask, with the ask id read from the runner.
     *  When [expectedKey] is given (notification taps), a tap stamped for a
     *  superseded request — a different WaitingConfirmation instance than the
     *  live one — is dropped (Shiina stale-tap guard). When [expectedAskId]
     *  is given (IMP-129), the stamped runner askId is sent verbatim and a
     *  mismatch with the live ask drops the tap before anything is sent. */
    suspend fun confirm(choice: ConfirmChoice, expectedKey: Int? = null, expectedAskId: String? = null): Boolean {
        val runner = run.runner ?: return false
        val waiting = run.lastState as? TaskState.WaitingConfirmation ?: return false
        if (expectedKey != null && ConfirmationNotifier.requestKey(waiting) != expectedKey) return false
        if (!ConfirmationNotifier.askMatches(expectedAskId, runner.activeAskId())) return false
        return runner.send(RunInput.Confirm(choice, expectedAskId ?: runner.activeAskId())) == InputReceipt.Accepted
    }

    /**
     * Phase label for the snapshot/notification, derived from real state
     * only: ended flag, TaskCenter queued-ness, `runner.handle.phase`,
     * then `runner.currentState()` / last reported TaskState.
     * "Preparing" covers the window where begin() has called
     * `runner.start(...)` but the runner's IO coroutine has not published
     * its handle yet (its own pre-handle phase is Preparing in core).
     */
    fun phaseString(queued: Boolean): String {
        if (run.isFinished) return "Ended"
        if (queued) return "Queued"
        val phase = run.runner?.handle?.phase?.value
        if (phase != null) return renderPhase(phase)
        val state = run.runner?.currentState() ?: run.lastState
        if (state != null) return state.javaClass.simpleName
        return "Preparing"
    }

    private fun renderPhase(phase: RunPhase): String = when (phase) {
        RunPhase.Queued -> "Queued"
        RunPhase.Preparing -> "Preparing"
        RunPhase.Running -> "Running"
        is RunPhase.WaitingUser -> "WaitingUser"
        is RunPhase.Parked -> "Parked"
        is RunPhase.Paused -> "Paused"
        RunPhase.Finishing -> "Finishing"
        RunPhase.Aftercare -> "Aftercare"
        RunPhase.Ended -> "Ended"
        RunPhase.Interrupted -> "Interrupted"
    }
}
