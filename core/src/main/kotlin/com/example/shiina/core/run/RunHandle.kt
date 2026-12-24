package com.example.shiina.core.run

import com.example.shiina.core.agent.AgentLoop
import com.example.shiina.core.agent.TaskState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Control plane for a submitted run; cancellation can be sent directly, user text enters through the Inbox. */
class RunHandle internal constructor(
    val spec: RunSpec,
    val inbox: RunInbox,
    val events: RunEventBus,
    private val phaseState: MutableStateFlow<RunPhase>,
    private val completion: CompletableDeferred<TaskState>,
) {
    val id: RunId get() = spec.id
    val phase: StateFlow<RunPhase> get() = phaseState

    /** IMP-158: the job running this run. The app layer attaches a
     *  [ChildAgentRunner] to it so cancelling the parent job interrupts
     *  live children even when the cancel bypasses the stop button.
     *  Public getter: `:app`'s attachToParent reads it across the module
     *  boundary (internal does not cross modules). */
    var job: Job? = null

    suspend fun send(input: RunInput): InputReceipt = inbox.send(input)
    fun cancel(): InputReceipt = inbox.cancel()
    suspend fun await(): TaskState = completion.await()
    fun nextTaskMessages(): List<RunInbox.UserSteer> = inbox.nextTaskMessages()
}

/** S1's direct run entry point. S3's TaskCenter will decide when to start it. */
fun AgentLoop.start(scope: CoroutineScope, spec: RunSpec): RunHandle {
    val inbox = RunInbox()
    val phase = MutableStateFlow<RunPhase>(RunPhase.Queued)
    val done = CompletableDeferred<TaskState>()
    val handle = RunHandle(spec, inbox, events, phase, done)
    handle.job = scope.launch {
        phase.value = RunPhase.Preparing
        val watch: Job = launch {
            state.collect { current ->
                phase.value = when (current) {
                    TaskState.Idle -> RunPhase.Preparing
                    is TaskState.Running -> RunPhase.Running
                    is TaskState.WaitingInput, is TaskState.WaitingConfirmation, is TaskState.WaitingTakeover -> RunPhase.WaitingUser(activeAsk?.askId)
                    is TaskState.Held -> RunPhase.Paused(current.reason.code)
                    is TaskState.Succeeded, is TaskState.Failed, TaskState.Cancelled -> RunPhase.Finishing
                }
            }
        }
        try {
            phase.value = RunPhase.Running
            done.complete(run(spec, inbox))
            phase.value = RunPhase.Finishing
        } catch (e: CancellationException) {
            if (inbox.wasCancelled) {
                done.complete(TaskState.Cancelled)
                phase.value = RunPhase.Finishing
            } else {
                done.completeExceptionally(e)
                phase.value = RunPhase.Interrupted
            }
        } catch (e: Throwable) {
            done.completeExceptionally(e)
            phase.value = RunPhase.Interrupted
        } finally {
            watch.cancel()
            if (phase.value != RunPhase.Interrupted) phase.value = RunPhase.Ended
        }
    }
    return handle
}
