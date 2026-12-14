package com.example.shiina.chat

import android.content.Context
import com.example.shiina.core.agent.AgentLoop
import com.example.shiina.core.agent.FailKind
import com.example.shiina.core.agent.SystemPrompt
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.agent.Turn
import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.run.InputReceipt
import com.example.shiina.core.run.RunHandle
import com.example.shiina.core.run.RunId
import com.example.shiina.core.run.RunInput
import com.example.shiina.core.run.RunProvenance
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import com.example.shiina.core.run.start
import com.example.shiina.core.safety.gate.ConfirmationGate
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

/**
 * Phase-1-minimal wiring of the core AgentLoop into Shiina chat, mirroring
 * Mika's RunAgentStage/RunToolStage assembly with every capability off:
 *
 * - Model: built by ProviderModelFactory from the persisted provider.
 * - Tools: `toolDispatcher` with a [RunSpec] whose `capabilities` is empty,
 *   so the assembler opens no phone/web/sandbox (or any other) capability and
 *   every port is null. What remains offered to the model is only the core's
 *   always-available general tools that pass their own availability gates
 *   (wait, ask_user, end_not_done, request_confirmation, handle_obstacle,
 *   view_past_screens) — text chat with an ask-the-user path, no device tools.
 *   The [ScreenPort] handed to the assembler is never used (no capability
 *   opens); [NoOpScreenPort] just satisfies the signature.
 * - AgentLoop: Mika's product settings reduced to what text chat needs —
 *   knowledge/screenMaps/verifier null, confirmations gate present,
 *   reviewFinalAnswer off (Mika's own product path), streamed replies on so
 *   preview text reaches the UI, no step limit, 5-minute input/confirm
 *   timeouts matching the chat card copy.
 * - Run entry: [AgentLoop.start] (RunHandle) so steer/answer/confirm/cancel
 *   all go through the one RunInbox, like Mika.
 */
class ChatLoopRunner(
    private val scope: CoroutineScope,
    private val context: Context,
) {
    var loop: AgentLoop? = null
        private set
    var handle: RunHandle? = null
        private set

    private var subscription: AutoCloseable? = null

    /**
     * Starts a run for [goal]. [onState] receives every TaskState (the UI
     * reducer), [onActivity] receives tool-activity events for the card's
     * step list, and [onFinished] fires once with the terminal state.
     * Returns the job awaiting completion (cancelling it does not stop the
     * run by itself — call [stop] for that).
     */
    fun start(
        model: ChatModel,
        goal: String,
        priorTurns: List<Turn>,
        onState: (TaskState) -> Unit,
        onActivity: (RunEvent.Activity) -> Unit,
        onFinished: (TaskState) -> Unit,
    ): Job {
        val spec = RunSpec(
            id = RunId("shiina-${UUID.randomUUID()}"),
            goal = goal,
            threadId = "shiina-chat",
            priorTurns = priorTurns,
            provenance = RunProvenance(), // Ui + Present: ask_user stays available
            capabilities = emptySet(), // open no capability providers at all
        )
        val tools = toolDispatcher(NoOpScreenPort, runSpec = spec)
        val basePrompt = SystemPrompt.withLanguage(
            SystemPrompt.identity("Shiina"),
            Locale.getDefault().toLanguageTag(),
        )
        val agent = AgentLoop(
            model,
            tools,
            basePrompt,
            maxSteps = AgentLoop.UNLIMITED_STEPS,
            knowledge = null,
            screenMaps = null,
            verifier = null,
            confirmations = ConfirmationGate(),
            confirmTimeoutMs = INPUT_TIMEOUT_MS,
            inputTimeoutMs = INPUT_TIMEOUT_MS,
            selfPackage = context.packageName,
            streamReplies = true,
            reviewFinalAnswer = false,
        )
        loop = agent
        val runHandle = agent.start(scope, spec)
        handle = runHandle
        subscription?.close()
        subscription = agent.events.subscribe(object : RunSink {
            override fun event(e: RunEvent) {
                if (e is RunEvent.Activity) onActivity(e)
            }
        })
        return scope.launch {
            val collectJob = launch { agent.state.collect { onState(it) } }
            try {
                val terminal = runHandle.await()
                collectJob.cancel()
                closeSubscription()
                onFinished(terminal)
            } catch (e: CancellationException) {
                collectJob.cancel()
                closeSubscription()
                throw e
            } catch (e: Throwable) {
                collectJob.cancel()
                closeSubscription()
                onFinished(TaskState.Failed(e.message ?: "Model request failed.", FailKind.Model))
            }
        }
    }

    /** Stop button: cancel through the inbox, and the loop directly as a belt-and-braces. */
    fun stop() {
        handle?.cancel()
        loop?.cancel()
    }

    suspend fun send(input: RunInput): InputReceipt =
        handle?.send(input) ?: InputReceipt.Closed

    fun activeAskId(): String? = loop?.activeAsk?.askId

    fun currentState(): TaskState? = loop?.state?.value

    private fun closeSubscription() {
        runCatching { subscription?.close() }
        subscription = null
    }

    companion object {
        /** Matches the Needs-you card copy ("no answer within 5 min"). */
        const val INPUT_TIMEOUT_MS = 5 * 60_000L
    }
}

/**
 * Screen port that does nothing. Never called in Phase 1: the RunSpec opens
 * no capabilities, so no screen tool is ever registered. Kept honest —
 * actions report unsupported instead of pretending to work.
 */
private object NoOpScreenPort : ScreenPort {
    private val unsupported = ActionResult.Failed("unsupported")

    override suspend fun snapshot(): ScreenSnapshot =
        ScreenSnapshot("shiina-empty", null, emptyList(), 1080, 2400)

    override suspend fun screenshotPng(): ByteArray? = null
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult = unsupported
    override suspend fun tapXY(x: Int, y: Int): ActionResult = unsupported
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult = unsupported
    override suspend fun clearText(ref: String?, snapshotId: String?): ActionResult = unsupported
    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ActionResult = unsupported
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult = unsupported
    override suspend fun back(): ActionResult = unsupported
    override suspend fun pressKey(keyCode: Int): ActionResult = unsupported
    override suspend fun openApp(packageName: String, cold: Boolean): ActionResult = unsupported
    override suspend fun waitStable(timeoutMs: Long): Boolean = true
    override suspend fun listApps(): List<Pair<String, String>> = emptyList()
}
