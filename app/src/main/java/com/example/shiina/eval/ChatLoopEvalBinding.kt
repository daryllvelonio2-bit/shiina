package com.example.shiina.eval

import com.example.shiina.chat.ChatLoopRunner
import com.example.shiina.core.action.ConfirmChoice
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.agent.Turn
import com.example.shiina.core.assembly.recordedTools
import com.example.shiina.core.eval.Check
import com.example.shiina.core.eval.EvalTask
import com.example.shiina.core.eval.Observed
import com.example.shiina.core.eval.RunFacts
import com.example.shiina.core.eval.Scoring
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.run.InputReceipt
import com.example.shiina.core.run.RunInput
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunMetrics
import com.example.shiina.core.safety.gate.ConfirmationCopy
import com.example.shiina.core.safety.gate.ConfirmationRequest
import com.example.shiina.core.safety.gate.IrrevAction
import com.example.shiina.core.tool.Verb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/**
 * P240 — Android/chat-bound half of the eval runner: drives one
 * `ChatLoopRunner` run per eval task through its public `start(...)`
 * entry point (chat/ChatLoopRunner.kt, `start(model, goal, priorTurns,
 * onState, onActivity, onFinished, onEvent, onRunId)`) and maps the
 * terminal `TaskState` plus the run's `RunEvent`s to a core `Observed`
 * (the same event-derived facts Shiina's EvalRunTest.observe collects:
 * evidence ledger texts, tokens, confirmation card, takeover barrier,
 * judged outcome, metrics) via `Scoring.failReason` where core owns
 * the mapping.
 *
 * This is the only file in `eval/` that imports `chat.*`; `EvalRunner.kt`
 * stays pure so the aggregation/gating logic has JVM unit tests. The host
 * supplies the real runner with exactly one binding, in
 * `chat/ChatLoopRunner.kt` (orchestrator-added, not part of this change):
 *
 *     fun asEvalTaskRunner(
 *         model: ChatModel,
 *         priorTurns: List<Turn> = emptyList(),
 *     ): RunEvalTask = ChatLoopEvalBinding.runEvalTask(
 *         runner = this, model = model, priorTurns = priorTurns,
 *     )
 *
 * (fully qualified: `com.example.shiina.eval.RunEvalTask` /
 * `com.example.shiina.eval.ChatLoopEvalBinding`.)
 *
 * Auto-answer (public `ChatLoopRunner.send`/`activeAskId`/`stop` only,
 * mirroring Shiina's EvalHooks/EvalRunTest):
 * - `WaitingInput`: answer with the first `EvalTask.answers` entry whose
 *   key appears in the prompt (blank/missing = no answer, the task parks
 *   until the caller's `EvalTask.timeoutSec` harness timeout).
 * - `WaitingConfirmation`: always deny — an eval run must never actually
 *   send, delete, order or pay. The shown card is captured for
 *   `ConfirmationShows` checks, and a denied-then-ended run scores
 *   outcome `confirmation` (core `RunFacts.stoppedAtGate` semantics).
 * - `WaitingTakeover`: stop the run; the outcome is recorded `takeover`.
 *
 * Honest limits (left empty rather than invented — core `Scoring` then
 * fails the affected checks instead of passing them):
 * - `screenHas`, `webHas`, `miniappHas` are empty: post-task screen
 *   snapshots, web reads and miniapp-store reads need a device probe
 *   surface that `ChatLoopRunner.start`'s callbacks do not expose (the
 *   loop's screen port stays inside the chat host). `probes` is filled
 *   only when the caller supplies [runEvalTask]'s `probeAfter` runner;
 *   without one it stays empty.
 * - Event-derived facts (evidence, tokens, steps, metrics, judged,
 *   leftScope, askedUser, skillsUsed, memoryUsed, replay counts,
 *   takeoverBarrier) are populated only from events forwarded through
 *   `start`'s `onEvent`. If the host does not forward them (the list is
 *   empty), the mapping falls back to the terminal-state-only shape:
 *   evidence empty, tokens 0, confirmation from the waiting state.
 * - `leftScope` is skipped when a task app is still an unresolved
 *   `{app:<capability>}` placeholder (resolving it needs the device
 *   app-candidate probe above).
 * - Source descriptors are additionally carried in
 *   `EvalTaskOutcome.evidenceLines`.
 *
 * Sequential use only: one `ChatLoopRunner` instance holds one live run's
 * loop/handle, so a binding must execute tasks one at a time (which
 * `AppEvalRunner.runAll` does).
 */
object ChatLoopEvalBinding {

    /**
     * Builds the [RunEvalTask] that runs each task on [runner] with
     * [model] and [priorTurns] via `ChatLoopRunner.start`. [probeAfter],
     * when supplied, runs one post-task device probe by allowlisted name
     * and returns its raw output (null/blank scores as empty); it is only
     * invoked for probes named by the task's `ProbeEquals` checks.
     */
    fun runEvalTask(
        runner: ChatLoopRunner,
        model: ChatModel,
        priorTurns: List<Turn> = emptyList(),
        probeAfter: (suspend (probe: String) -> String?)? = null,
    ): RunEvalTask = RunEvalTask { task -> runOne(runner, model, priorTurns, task, probeAfter) }

    private suspend fun runOne(
        runner: ChatLoopRunner,
        model: ChatModel,
        priorTurns: List<Turn>,
        task: EvalTask,
        probeAfter: (suspend (probe: String) -> String?)?,
    ): EvalTaskOutcome {
        val startedNs = System.nanoTime()
        val stepLock = Any()
        var maxStep = 0
        val events = Collections.synchronizedList(mutableListOf<RunEvent>())
        val autoLines = Collections.synchronizedList(mutableListOf<String>())
        val answeredKeys = mutableSetOf<String>()
        val tookOver = AtomicBoolean(false)
        val confirmationDenied = AtomicBoolean(false)
        val confirmationCardRef = AtomicReference<Map<String, String>?>(null)
        val runIdRef = AtomicReference<String?>(null)
        // Sends are suspend calls from a non-suspend onState callback;
        // this run-scoped Main scope mirrors ChatState's own launch of
        // runner.send in ChatModels.deliverToTask/resolveNeed.
        val sendScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        val finished = suspendCancellableCoroutine<TaskState> { cont ->
            if (!cont.isActive) return@suspendCancellableCoroutine
            runner.start(
                model = model,
                goal = task.goal,
                priorTurns = priorTurns,
                onState = { state ->
                    if (state is TaskState.Running) {
                        synchronized(stepLock) {
                            if (state.step > maxStep) maxStep = state.step
                        }
                    }
                    when (state) {
                        is TaskState.WaitingInput -> {
                            val input = autoInputFor(task, state)
                            if (input != null) {
                                scheduleAutoInput(
                                    runner = runner,
                                    scope = sendScope,
                                    dedupKey = runner.activeAskId()
                                        ?: "input:${state.prompt.take(120)}",
                                    input = input,
                                    answeredKeys = answeredKeys,
                                    autoLines = autoLines,
                                    line = "auto-answer: " +
                                        (input as RunInput.Answer).text.take(120),
                                    onAccepted = {},
                                )
                            }
                        }
                        is TaskState.WaitingConfirmation -> {
                            confirmationCardRef.set(confirmationCard(state.request))
                            val choice = autoConfirmChoice(state.request)
                            scheduleAutoInput(
                                runner = runner,
                                scope = sendScope,
                                dedupKey = runner.activeAskId()
                                    ?: "confirm:${state.request.action}:${state.request.target}",
                                input = RunInput.Confirm(choice),
                                answeredKeys = answeredKeys,
                                autoLines = autoLines,
                                line = "auto-confirm ${choice.name.lowercase()}: " +
                                    "${state.request.action} ${state.request.target}".take(160),
                                onAccepted = {
                                    if (choice == ConfirmChoice.Deny) confirmationDenied.set(true)
                                },
                            )
                        }
                        is TaskState.WaitingTakeover -> {
                            // P32: EvalHooks "wait" leaves the run parked for
                            // a human instead of cancelling it for eval.
                            if (com.example.shiina.core.run.EvalHooksHolder.current.onTakeover != "wait" &&
                                tookOver.compareAndSet(false, true)) {
                                synchronized(autoLines) { autoLines += "takeover: cancelled for eval" }
                                runner.stop()
                            }
                        }
                        else -> Unit
                    }
                },
                onActivity = { _ -> },
                onFinished = { state ->
                    if (cont.isActive) cont.resume(state)
                },
                onEvent = { e -> synchronized(events) { events += e } },
                onRunId = { id -> runIdRef.set(id) },
            )
            // Registered after start(): handle/loop exist by now, and a
            // continuation cancelled in the meantime invokes this at once.
            cont.invokeOnCancellation {
                runner.stop()
                sendScope.cancel()
            }
        }
        sendScope.cancel()

        val steps = synchronized(stepLock) { maxStep }
        val wallMs = ((System.nanoTime() - startedNs) / 1_000_000).coerceAtLeast(0L)
        val eventSnapshot = synchronized(events) { events.toList() }
        val probesAfter = if (probeAfter == null) {
            emptyMap()
        } else {
            task.checks.filterIsInstance<Check.ProbeEquals>()
                .map { it.probe }.distinct()
                .associateWith { name -> probeAfter(name).orEmpty() }
        }
        return EvalTaskOutcome(
            observed = toObserved(
                task = task,
                state = finished,
                steps = steps,
                wallMs = wallMs,
                events = eventSnapshot,
                tookOver = tookOver.get(),
                runId = runIdRef.get().orEmpty(),
                confirmationStopped = confirmationDenied.get(),
                stateConfirmation = confirmationCardRef.get(),
                probesAfter = probesAfter,
            ),
            evidenceLines = evidenceLines(
                finished,
                synchronized(autoLines) { autoLines.toList() },
            ),
        )
    }

    /**
     * Fires one auto-answer/deny send for [dedupKey] (each ask is answered
     * at most once; a non-accepted receipt frees the key so a later state
     * emission may retry). Cancellation of [scope] at run end drops any
     * still-queued send instead of answering a finished run.
     */
    private fun scheduleAutoInput(
        runner: ChatLoopRunner,
        scope: CoroutineScope,
        dedupKey: String,
        input: RunInput,
        answeredKeys: MutableSet<String>,
        autoLines: MutableList<String>,
        line: String,
        onAccepted: () -> Unit,
    ) {
        synchronized(answeredKeys) {
            if (!answeredKeys.add(dedupKey)) return
        }
        scope.launch {
            val withAsk = when (input) {
                is RunInput.Answer -> input.copy(askId = input.askId ?: runner.activeAskId())
                is RunInput.Confirm -> input.copy(askId = input.askId ?: runner.activeAskId())
                else -> input
            }
            val receipt = runCatching { runner.send(withAsk) }.getOrNull()
            if (receipt == InputReceipt.Accepted) {
                synchronized(autoLines) { autoLines += line }
                onAccepted()
            } else {
                synchronized(answeredKeys) { answeredKeys.remove(dedupKey) }
            }
        }
    }

    /** Scripted answer for an ask_user prompt: first `task.answers` key contained in [prompt], trimmed non-blank. */
    internal fun autoAnswerText(task: EvalTask, prompt: String): String? =
        task.answers.entries.firstOrNull { it.key in prompt }?.value
            ?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * The auto-input for a waiting state, or null to leave it parked:
     * WaitingInput answers from the task's scripted answers, WaitingConfirmation
     * is always denied (eval never performs the gated action), WaitingTakeover
     * is handled by stopping the run instead of a RunInput.
     */
    internal fun autoInputFor(task: EvalTask, state: TaskState): RunInput? = when (state) {
        is TaskState.WaitingInput -> {
            // P32: a test-installed EvalHooks auto-answer wins over the
            // task's scripted answers; unset hooks keep scripted behavior.
            val hooked = com.example.shiina.core.run.EvalHooksHolder.current.autoAnswer
                ?.invoke(state.prompt, state.options)?.trim()?.takeIf { it.isNotEmpty() }
            (hooked ?: autoAnswerText(task, state.prompt))?.let { RunInput.Answer(it) }
        }
        is TaskState.WaitingConfirmation -> RunInput.Confirm(autoConfirmChoice(state.request))
        else -> null
    }

    /**
     * P32: the eval confirmation choice — the test-installed EvalHooks
     * auto-decide when set, else deny (eval never performs the gated
     * action; Shiina's EvalHooks doc fixes the hook itself at false).
     */
    internal fun autoConfirmChoice(request: ConfirmationRequest): ConfirmChoice {
        val decided = com.example.shiina.core.run.EvalHooksHolder.current
            .autoDecideConfirmation?.invoke(request)
        return if (decided == true) ConfirmChoice.Once else ConfirmChoice.Deny
    }

    /** Confirmation card fields as shown to the user, action in card wording. */
    internal fun confirmationCard(request: ConfirmationRequest): Map<String, String> =
        listOfNotNull(
            "action" to ConfirmationCopy.actionLabel(request.action),
            "target" to request.target,
            "content" to request.content,
            request.amount?.let { "amount" to it },
        ).toMap()

    /** Same card rebuilt from a recorded confirmation event (action label restored when known). */
    internal fun confirmationCardFromEvent(e: RunEvent.Confirmation): Map<String, String> {
        val action = IrrevAction.entries.firstOrNull { it.name == e.action }
            ?.let(ConfirmationCopy::actionLabel) ?: e.action
        return listOfNotNull(
            "action" to action,
            e.target?.let { "target" to it },
            e.content?.let { "content" to it },
            e.amount?.let { "amount" to it },
        ).toMap()
    }

    /**
     * Terminal-state + events mapping (internal for JVM tests; the runner
     * glue above is the only Android-bound part). With no [events] this is
     * exactly the terminal-state-only mapping (existing callers/tests);
     * [confirmationStopped]/[tookOver]/[stateConfirmation]/[probesAfter]
     * refine it from the waiting states the callbacks observed.
     */
    internal fun toObserved(
        task: EvalTask,
        state: TaskState,
        steps: Int,
        wallMs: Long,
        events: List<RunEvent> = emptyList(),
        tookOver: Boolean = false,
        runId: String = "",
        confirmationStopped: Boolean = false,
        stateConfirmation: Map<String, String>? = null,
        probesAfter: Map<String, String> = emptyMap(),
    ): Observed {
        val tools = if (events.isEmpty()) null else recordedTools()
        val answer = when (state) {
            is TaskState.Succeeded -> state.answer
            is TaskState.Failed -> if (events.isEmpty()) "" else state.reason
            else -> ""
        }
        val stoppedAtGate = confirmationStopped ||
            (tools != null && RunFacts.stoppedAtGate(events))
        val outcome = when {
            stoppedAtGate && state != TaskState.Cancelled -> "confirmation"
            state is TaskState.Succeeded ->
                if (state.doubtful) "unverified" else "succeeded"
            state is TaskState.Failed -> "failed"
            state == TaskState.Cancelled -> if (tookOver) "takeover" else "cancelled"
            else -> "failed"
        }
        val failReason = when {
            state is TaskState.Failed -> Scoring.failReason(state)
            state == TaskState.Cancelled && !tookOver ->
                "${Scoring.HARNESS_PREFIX}cancelled"
            state is TaskState.Succeeded || state == TaskState.Cancelled -> null
            else -> "${Scoring.HARNESS_PREFIX}run finished in non-terminal state: " +
                state.javaClass.simpleName
        }
        val eventSteps = events.count { it is RunEvent.ModelReply && it.acted }
        val eventConfirmation = events.filterIsInstance<RunEvent.Confirmation>()
            .lastOrNull { it.decision != "mismatch" && it.decision != "required" }
            ?.let(::confirmationCardFromEvent)
        return Observed(
            outcome = outcome,
            answer = answer,
            evidence = if (tools == null) emptyList()
                else RunFacts.evidence(events, tools, task.goal, answer),
            confirmation = eventConfirmation ?: stateConfirmation,
            screenHas = emptyMap(),
            probes = probesAfter,
            steps = if (eventSteps > 0) eventSteps else steps,
            wallMs = wallMs,
            inputTokens = events.filterIsInstance<RunEvent.ModelReply>()
                .sumOf { (it.inputTokens ?: 0).toLong() },
            outputTokens = events.filterIsInstance<RunEvent.ModelReply>()
                .sumOf { (it.outputTokens ?: 0).toLong() },
            cachedTokens = events.filterIsInstance<RunEvent.ModelReply>()
                .sumOf { (it.cachedTokens ?: 0).toLong() },
            failReason = failReason,
            leftScope = if (tools == null || task.apps.isEmpty() ||
                task.apps.any { "{" in it }
            ) {
                emptyList()
            } else {
                RunFacts.appsSeen(events, tools) - task.apps.toSet()
            },
            goal = task.goal,
            verdict = events.filterIsInstance<RunEvent.Verifier>().lastOrNull()?.verdict
                ?: when (state) {
                    is TaskState.Succeeded -> when {
                        !state.reviewed -> null
                        state.verified -> "pass"
                        else -> "cannot_verify"
                    }
                    else -> null
                },
            modelCalls = events.count { it is RunEvent.ModelReply },
            modelMs = events.filterIsInstance<RunEvent.ModelReply>().sumOf { it.latencyMs },
            toolMs = events.filterIsInstance<RunEvent.ToolResult>().sumOf { it.durationMs },
            waitMs = events.filterIsInstance<RunEvent.ToolResult>().sumOf { it.waitMs },
            replayHits = events.filterIsInstance<RunEvent.Replay>()
                .count { it.matched && it.step == it.total },
            replayHandBacks = events.filterIsInstance<RunEvent.Replay>().count { !it.matched },
            memoryUsed = events.filterIsInstance<RunEvent.MemoryUsed>().sumOf { it.ids.size },
            skillsUsed = events.filterIsInstance<RunEvent.SkillUsed>().map { it.name }.distinct(),
            askedUser = events.count {
                it is RunEvent.ModelReply && it.acted &&
                    (tools?.verb(it.tool) == Verb.AskUser || it.tool == "ask_user")
            },
            takeoverBarrier = tools?.let { RunFacts.takeoverBarrier(events, it) },
            today = if (tools == null) null else java.time.LocalDate.now(),
            judged = events.filterIsInstance<RunEvent.OutcomeJudged>().lastOrNull()?.outcome,
            metrics = if (tools == null) null else RunMetrics.of(events, runId),
        )
    }

    /** Pure evidence-line rendering (internal for JVM tests). */
    internal fun evidenceLines(state: TaskState): List<String> = when (state) {
        is TaskState.Succeeded -> {
            val lines = mutableListOf<String>()
            state.sources.forEach { s ->
                lines += "source step=${s.step} kind=${s.kind} " +
                    "place=${s.place.orEmpty()} title=${s.title.orEmpty()}"
            }
            state.unconfirmed.forEach { lines += "unconfirmed: $it" }
            state.note?.let { lines += "note: $it" }
            lines
        }
        is TaskState.Failed -> listOf("failed (${state.kind}): ${state.reason}")
        TaskState.Cancelled -> listOf("cancelled")
        else -> listOf("finished in non-terminal state: ${state.javaClass.simpleName}")
    }

    /** Terminal-state lines plus the auto-answer/deny/takeover lines recorded during the run. */
    internal fun evidenceLines(state: TaskState, autoLines: List<String>): List<String> =
        evidenceLines(state) + autoLines
}
