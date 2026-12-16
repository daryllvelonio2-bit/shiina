package com.example.shiina.notifications

import com.example.shiina.core.model.usage.ProactiveBudget
import com.example.shiina.core.proactive.NoticeInbox
import com.example.shiina.core.proactive.NoticeTriage
import com.example.shiina.core.proactive.ProactiveCall
import com.example.shiina.core.proactive.TargetedModel
import com.example.shiina.core.proactive.TriageConsent
import com.example.shiina.core.proactive.TriageCounts
import com.example.shiina.core.proactive.TriageGate
import com.example.shiina.core.proactive.TriageMark
import com.example.shiina.core.proactive.TriagePlan
import com.example.shiina.core.proactive.TriagePlanner
import com.example.shiina.core.proactive.TriageResult
import com.example.shiina.core.proactive.TriageTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * What the triage runner needs from the app, supplied as lambdas so nothing
 * is touched while proactive reading is off (Shiina `TriageHooks`): [target]
 * is the provider+model triage would use now (no model built);
 * [model] builds it together with its target from the same config read;
 * [busy] is "a task is running"; usage comes from the proactive ledger.
 *
 * Shiina note: there is no separate light-model role persisted yet
 * (SettingsPrefs has no light-model field — see AdvancedModelPage), so the
 * host build in [ProactiveRuntime] resolves the light model as Shiina does
 * when no light role exists: the main-model pick if it is the configured
 * one, else null (gate NoModel). Wiring a real light-role store is host work.
 */
class TriageHooks(
    val target: () -> TriageTarget?,
    val model: (ProactiveCall) -> TargetedModel?,
    val tokensToday: () -> Long,
    val callsToday: () -> Long,
    val usageVersion: StateFlow<Long>,
    val busy: StateFlow<Boolean>,
)

enum class TriageStatus {
    Off,
    /** On, but not watching (runtime not started): nothing happens. */
    Paused,
    NoModel,
    NeedsConsent,
    /** Model unreachable / unanswered: whole runner pauses a stretch, batch stays pending. */
    Unreachable,
    Locked,
    Busy,
    TokensUsedUp,
    CallsUsedUp,
    /** Pending items are gathering a batch, or cooling down. */
    Waiting,
    Sending,
    Idle,
}

/** UI-facing triage state: status, per-key marks, counts. Texts never ride here. */
data class TriageState(
    val status: TriageStatus = TriageStatus.Off,
    val marks: Map<String, TriageMark> = emptyMap(),
    val counts: TriageCounts = TriageCounts(),
)

/**
 * P191 app-side triage scheduler (Shiina `TriageRunner` without the LearnRunner
 * request slot — Shiina has no learn runner yet; the one-batch-in-flight
 * rule and every failure/backoff rule are Shiina's verbatim):
 *
 * - Runs only while [ProactiveRuntime.watch] is active, on that serial
 *   coroutine. No polling: inbox/locked/busy changes and [poke] re-evaluate;
 *   batch-window and cooldown timers run only while unlocked, and seeing a
 *   lock cancels the in-flight request (batch stays pending, not failed).
 * - One batch, one app, at a time. No automatic retry: a failed batch is
 *   marked failed with per-key backoff; "try again" ([retryFailed]) spends
 *   exactly one more attempt. Unreachable/unanswered pauses the whole
 *   runner ([TriagePlanner.failureHoldMs] stretches) because it is about
 *   the connection, not the batch content.
 * - Consent is re-checked against the built target before sending and
 *   again when applying the result; a changed switch/model drops the
 *   result (batch back to pending). Budget: triage share first, then the
 *   whole proactive budget when the request itself is refused.
 * - Log lines carry result class + counts only — never notification text.
 */
internal class TriageRunner(
    private val inbox: NoticeInbox,
    private val hooks: TriageHooks,
    private val on: () -> Boolean,
    private val consent: () -> TriageConsent?,
    private val budgetLimit: () -> Long,
    private val language: () -> String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val planner: TriagePlanner = TriagePlanner(),
    private val log: (String) -> Unit = {},
) {
    private val mutable = MutableStateFlow(TriageState())
    val state: StateFlow<TriageState> = mutable.asStateFlow()

    private var host: CoroutineScope? = null
    private var readLocked: () -> Boolean = { true }
    private var timer: Job? = null
    private var inFlight: Job? = null

    private var unreachable = 0
    private var unreachableUntilMs = 0L
    private var unreachableTarget: TriageConsent? = null

    private fun reachableAgain() {
        unreachable = 0
        unreachableUntilMs = 0L
        unreachableTarget = null
    }

    internal val timerActive: Boolean get() = timer?.isActive == true
    internal val requestActive: Boolean get() = inFlight?.isActive == true

    /** Runs for the whole watch period; lock never cancels the watcher itself. */
    suspend fun watch(locked: StateFlow<Boolean>, readLocked: () -> Boolean) {
        var mine: CoroutineScope? = null
        try {
            coroutineScope {
                mine = this
                timer?.cancel()
                timer = null
                inFlight?.cancel()
                inFlight = null
                planner.abort()
                reachableAgain()
                host = this
                this@TriageRunner.readLocked = readLocked
                launch { inbox.state.collect { evaluate() } }
                launch { locked.collect { evaluate() } }
                launch { hooks.busy.collect { evaluate() } }
                awaitCancellation()
            }
        } finally {
            if (host === mine) {
                host = null
                timer = null
                inFlight = null
                planner.abort()
                publish(if (on()) TriageStatus.Paused else TriageStatus.Off)
            }
        }
    }

    /** Switch/consent/budget changed: look again. Call on the serial coroutine. */
    fun poke() {
        if (host != null) evaluate() else publish(if (on()) TriageStatus.Paused else TriageStatus.Off)
    }

    /** An app just stopped being read/blocked: cancel its in-flight batch. Call after inbox purge. */
    fun dropApps(keep: (String) -> Boolean) {
        val pkg = planner.inFlightApp ?: return
        if (keep(pkg)) return
        stopRequest()
        poke()
    }

    fun retryFailed() {
        planner.retryFailed(clock())
        reachableAgain()
        poke()
    }

    fun budgetChanged() {
        planner.clearBudgetLatch()
        poke()
    }

    /** Proactive switched off: results die with the inbox. */
    fun clear() {
        stopRequest()
        timer?.cancel()
        timer = null
        planner.clear()
        publish(if (on()) TriageStatus.Paused else TriageStatus.Off)
    }

    private fun evaluate() {
        try {
            evaluateOrThrow()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("triage evaluate failed: ${e.javaClass.simpleName}")
            if (inFlight == null && planner.inFlightNow) planner.fail(clock())
            val unlocked = try { !readLocked() } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
            if (inFlight != null && unlocked) publish(TriageStatus.Sending) else stopAndPublish(TriageStatus.Idle)
        }
    }

    private fun evaluateOrThrow() {
        val scope = host ?: return
        timer?.cancel()
        timer = null
        val now = clock()
        planner.sync(inbox.state.value, now)
        if (!on()) return stopAndPublish(TriageStatus.Off)
        if (readLocked()) return stopAndPublish(TriageStatus.Locked)
        when (TriageGate.of(true, consent(), hooks.target())) {
            TriageGate.NoModel -> return stopAndPublish(TriageStatus.NoModel)
            TriageGate.NeedsConsent -> return stopAndPublish(TriageStatus.NeedsConsent)
            else -> {}
        }
        if (unreachable > 0 && unreachableTarget?.isFor(hooks.target()) != true) reachableAgain()
        val offlineFor = unreachableUntilMs - now
        if (unreachable > 0 && offlineFor > 0 && offlineFor <= TriagePlanner.BACKOFF_MS.last()) {
            timer = scope.launch {
                delay(offlineFor)
                timer = null
                evaluate()
            }
            return publish(TriageStatus.Unreachable)
        }
        when (val plan = planner.plan(unlocked = true, busy = hooks.busy.value, budgetLeft = budgetLeft(), nowMs = now)) {
            is TriagePlan.Send -> send(scope, plan.packageName)
            is TriagePlan.WaitUntil -> {
                timer = scope.launch {
                    delay((plan.atMs - now).coerceAtLeast(0))
                    timer = null
                    evaluate()
                }
                publish(TriageStatus.Waiting)
            }
            is TriagePlan.Idle -> publish(when (plan.why) {
                TriagePlan.Why.Locked -> TriageStatus.Locked
                TriagePlan.Why.Nothing -> TriageStatus.Idle
                TriagePlan.Why.BudgetUsedUp -> budgetStatus()
                TriagePlan.Why.Busy -> TriageStatus.Busy
                TriagePlan.Why.InFlight -> TriageStatus.Sending
            })
        }
    }

    private fun send(scope: CoroutineScope, packageName: String) {
        val items = planner.begin(packageName)
        if (items.isEmpty()) return publish(TriageStatus.Idle)
        val consented = consent()
        val built = try {
            hooks.model(ProactiveCall.Triage)
        } catch (e: Exception) {
            planner.fail(clock())
            log("triage model unavailable: ${e.javaClass.simpleName}")
            return publish(TriageStatus.Idle)
        }
        if (built == null || consented == null) {
            planner.abort()
            return publish(TriageStatus.NoModel)
        }
        if (!consented.covers(built.target)) {
            planner.abort()
            log("triage not sent: target is not the consented one")
            return publish(TriageStatus.NeedsConsent)
        }
        val model = built.model
        val lang = language()
        publish(TriageStatus.Sending)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val result = try {
                NoticeTriage(model, lang).triage(items)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("triage request failed: ${e.javaClass.simpleName}")
                TriageResult.Failed()
            }
            if (inFlight !== currentCoroutineContext()[Job]) return@launch
            inFlight = null
            try {
                val now = clock()
                planner.sync(inbox.state.value, now)
                val stillConsented = runCatching { on() && consent() == consented && consented.covers(hooks.target()) }.getOrDefault(false)
                if (!stillConsented) {
                    planner.abort()
                    log("triage result dropped: consent or switch changed")
                } else when (result) {
                    is TriageResult.Judged -> {
                        planner.finish(result.verdicts, now)
                        reachableAgain()
                    }
                    is TriageResult.Failed -> {
                        if (result.unreachable) planner.abort() else planner.fail(now)
                        if (result.unreachable || result.unanswered) {
                            unreachable++
                            unreachableUntilMs = now + TriagePlanner.failureHoldMs(unreachable)
                            unreachableTarget = TriageConsent.of(built.target)
                        }
                    }
                    TriageResult.BudgetExhausted -> planner.budgetExhausted(now)
                }
                val why = (result as? TriageResult.Failed)
                    ?.let { if (it.unreachable) " unreachable" else if (it.unanswered) " unanswered" else if (it.unreadable) " unreadable" else "" }.orEmpty()
                log("triage batch: ${result.javaClass.simpleName}$why, ${items.size} items")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("triage apply failed: ${e.javaClass.simpleName}")
                if (planner.inFlightNow) planner.fail(clock())
            }
            evaluate()
        }
        inFlight = job
        job.start()
    }

    private fun budgetLeft(): Boolean = triageExhausted() == null

    private fun triageExhausted(): ProactiveBudget.Limit? =
        ProactiveBudget.triageExhausted(hooks.tokensToday(), hooks.callsToday(), budgetLimit())

    private fun budgetStatus(): TriageStatus {
        val limit = triageExhausted()
            ?: ProactiveBudget.exhausted(hooks.tokensToday(), hooks.callsToday(), budgetLimit())
            ?: ProactiveBudget.Limit.Tokens
        return if (limit == ProactiveBudget.Limit.Calls) TriageStatus.CallsUsedUp else TriageStatus.TokensUsedUp
    }

    private fun stopRequest() {
        val job = inFlight ?: return
        inFlight = null
        job.cancel()
        planner.abort()
        log("triage request cancelled")
    }

    private fun stopAndPublish(status: TriageStatus) {
        stopRequest()
        publish(status)
    }

    private fun publish(status: TriageStatus) {
        mutable.value = TriageState(status, planner.marks(), planner.counts())
    }
}
