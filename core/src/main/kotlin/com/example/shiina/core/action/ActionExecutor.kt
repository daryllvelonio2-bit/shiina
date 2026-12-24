package com.example.shiina.core.action

import com.example.shiina.core.tool.StepTimer
import com.example.shiina.core.run.record.StepTiming
import com.example.shiina.core.tool.Risk
import com.example.shiina.core.safety.gate.ConfirmationGate
import com.example.shiina.core.safety.gate.Irreversible
import com.example.shiina.core.safety.gate.TargetAppRestoreFailed
import com.example.shiina.core.safety.guard.GuardCode
import com.example.shiina.core.safety.guard.GuardVerdict
import com.example.shiina.core.safety.guard.OperationGuards
import com.example.shiina.core.safety.guard.PAGE_READ_VERBS
import com.example.shiina.core.safety.guard.GuardScope
import com.example.shiina.core.safety.guard.elementsHash
import com.example.shiina.core.safety.guard.resultFingerprint
import com.example.shiina.core.model.Part
import com.example.shiina.core.run.record.Redactor
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.learn.replay.Anchors
import com.example.shiina.core.learn.replay.effectiveWrite
import com.example.shiina.core.screen.uistate.Described
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.interfacesOrNull
import com.example.shiina.core.tool.ActionPass
import com.example.shiina.core.tool.ToolDispatcher
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.tool.parseArgs
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.example.shiina.core.tool.SubActions
import com.example.shiina.core.safety.guard.OffScreenGuard
import com.example.shiina.core.run.RunProvenance
import com.example.shiina.core.run.SKIPPED_FOR_NEW_MESSAGE
import com.example.shiina.core.run.waitOrSteer
import com.example.shiina.core.tool.failCode
import com.example.shiina.core.capability.Paced

/**
 * The sole execution entry point for all actions that change the outside world: [ToolDispatcher.execute] takes an [ActionPass]; only here.
 * Every origin follows the same order: operation guard → lock-screen / taken-away gates (for write operations) → irreversible judgment and consent check (against the current screen after passing the gates) →
 * execution → guard check (failure circuit-breaker, screen change, re-read) → run record. Intentional differences between origins are written only in [OriginPolicy].
 */
class ActionExecutor(
    private val tools: ToolDispatcher,
    private val guards: OperationGuards,
    confirmations: ConfirmationGate?,
    private val gate: suspend () -> Unit,
    val recorder: ActionRecorder,
    /** The guard for tools that do not touch the screen; null when there is none. */
    private val offScreen: OffScreenGuard? = null,
    approvals: ApprovalSettings = ApprovalSettings.ASK,
    provenance: RunProvenance = RunProvenance(),
    selfPackage: String? = null,
    autonomous: Boolean = false,
    /** The gap between two outward actions (send, submit) done in a row on the same site or app (see [OutwardPacing]); no wait by default. */
    private val pacing: OutwardPacing = OutwardPacing.Off,
    private val onScreenAction: ((Verb?, JsonObject, ToolExecution) -> Unit)? = null,
    /** IMP-190: per-app / per-action safety overrides (see ConfirmDecision). */
    private val policies: com.example.shiina.core.safety.gate.SafetyPolicies? = null,
) {
    private val decision = ConfirmDecision(tools, confirmations, approvals, recorder = recorder, provenance = provenance, selfPackage = selfPackage, autonomous = autonomous, policies = policies)
    private val pass = ActionPass()

    /** A confirmation gate is configured (payment can proceed with the user's consent). */
    val confirms: Boolean = confirmations != null

    /** The stop verdict of the guard for tools that do not touch the screen; null if it did not stop anything. */
    val offScreenStop: GuardVerdict? get() = offScreen?.stop

    suspend fun run(call: Part.ToolCall, origin: Origin, followUp: FollowUp = FollowUp.NONE): ActionOutcome =
        run(call, origin, followUp, reads = null)

    /** [reads]: the scope within which reads in one page-script call are counted separately (when the origin requires isolation); actions there are still counted per task. */
    private suspend fun run(call: Part.ToolCall, origin: Origin, followUp: FollowUp, reads: GuardScope?): ActionOutcome {
        val control = tools.manualControl ?: return runAutomatic(call, origin, followUp, reads)
        return try { control.plan(tools) { runAutomatic(call, origin, followUp, reads) } }
        catch (e: com.example.shiina.core.run.ManualControl.Interrupted) {
            val content = buildJsonObject {
                put("ok", false); put("error", com.example.shiina.core.run.ManualControl.CHANGED)
                put("message", e.message); put("executed", false)
            }
            if (origin.policy.recordsRefusal) followUp.refused(content)
            recorder.result(origin.step, call.name, tools.verb(call.name), content, content, null, null, 0, origin.policy.source, call.id)
            ActionOutcome.Refused(com.example.shiina.core.run.ManualControl.CHANGED, content, emptyList())
        }
    }

    private suspend fun runAutomatic(call: Part.ToolCall, origin: Origin, followUp: FollowUp, reads: GuardScope?): ActionOutcome {
        val args = parseArgs(call.argsJson)
        // Tools that do not touch the screen (such as sandbox tools): they skip the screen guard and are handled by their own guards instead
        val offScreen = tools.offScreen(call.name)
        val verb = tools.verb(call.name)
        // Used a ref belonging to another screen: do not judge or act, do not record it as operating on some screen; hand it straight to the dispatcher to explain which tool to use
        if (tools.misaimed(call.name, args) != null) {
            return ran(Step(call, args, origin, emptyList(), writing = false, offScreen, verb, null, followUp, reads))
        }
        // Later gates and judgments all use the screen of this call (until this call ends)
        tools.aim(call.name, args)
        try {
            return aimed(call, origin, followUp, reads, args, offScreen, verb)
        } catch (e: com.example.shiina.core.device.access.AppAccessDenied) {
            val content = buildJsonObject {
                put("ok", false); put("error", e.code); put("message", e.message); put("retryable", false)
                e.packageName?.let { put("package", it) }
            }
            // Single step: hand it to the model as the result of this tool call, so it can change route or explain to the user; batches and scripts handle Refused themselves
            if (origin.policy.recordsRefusal) followUp.refused(content)
            recorder.result(origin.step, call.name, verb, content, content, null, null, 0, origin.policy.source, call.id)
            return ActionOutcome.Refused(e.code, content, emptyList())
        } finally {
            // Success or failure is recorded by the dispatcher; here we only finish this layer
            tools.release(false)
        }
    }

    private suspend fun aimed(
        given: Part.ToolCall, origin: Origin, followUp: FollowUp, reads: GuardScope?, givenArgs: JsonObject, offScreen: Boolean, verb: Verb?,
    ): ActionOutcome {
        // First convert the target named by description into a ref on the current screen: later judgment, approval and execution are then exactly as for a ref; if it cannot be found or is not unique, do nothing
        var call = given
        var args = givenArgs
        var note: JsonObject? = null
        tools.interfacesOrNull?.checkAppAccess(tools.declared(call.name))
        when (val d = tools.interfacesOrNull?.described(tools.declared(call.name), args)) {
            is Described.Failed -> return ran(Step(call, args, origin, emptyList(), writing = false, offScreen, verb, null, followUp, reads, preset = d.result))
            is Described.Resolved -> { args = d.args; call = call.copy(argsJson = d.args.toString()); note = d.note }
            null -> Unit
        }
        val policy = origin.policy
        // No guard verdict before execution (repeating an action is not stagnation by itself, see OperationGuards):
        // only a guard that already stopped skips the action.
        val before = emptyList<GuardVerdict>()
        if (guards.stop != null) return refuse("guard_stopped", origin, before)
        val writing = tools.writesScreen(call.name)
        if (writing && !policy.gatedByCaller) try {
            gate()
        } catch (_: com.example.shiina.core.safety.gate.ScreenRecoveryRequired) {
            // The screen was locked while waiting at the gate: this step was based on the pre-lock screen, so do nothing; let the model re-read the current screen and decide again
            val notice = ToolExecution(buildJsonObject {
                put("ok", false); put("error", "screen_changed_during_lock"); put("executed", false)
                put("message", "The phone locked and was unlocked while the task was running. This pending action was not executed. Read the current screen and verify whether the previous action already completed before taking another action.")
            })
            return ran(Step(call, args, origin, before, writing = false, offScreen, verb, null, followUp, reads, preset = notice))
        } catch (e: TargetAppRestoreFailed) {
            val failure = ToolExecution(buildJsonObject {
                put("ok", false); put("error", TargetAppRestoreFailed.CODE); put("message", e.message)
                put("package", e.packageName); put("executed", false); put("recoverable", true); put("counts_as_failure", false)
            })
            return ran(Step(call, args, origin, before, writing = false, offScreen, verb, null, followUp, reads, preset = failure))
        }
        // With no usable consent, do not execute and do not count it toward the failure circuit-breaker
        var d = decision.judge(call.name, args, origin)
        // A step that is not on screen and that the tool declares must be asked about (dialing, reset/clear): if the caller can reach a person, ask on the spot; if consent is given, judge again against that consent;
        // if no person can be reached (this run cannot ask, or the caller is not a model single step), do nothing and record it as blocked
        val declared = if (d is Decision.Required || d is Decision.Denied) tools.approvalRisk(call.name, args) else null
        val ask = declared?.ask
        if (ask != null) {
            val hit = Irreversible(ask.action, ask.content)
            val answer = (if (d is Decision.Required) followUp.approve(ask, declared.taskWide) else null)
                ?: return declined(call, args, origin, before, hit, ToolExecution(Refusals.unavailable()), followUp, "approval_unavailable")
            if (answer.content["ok"] != JsonPrimitive(true)) return declined(call, args, origin, before, hit, answer, followUp,
                if (answer.content["error"] == JsonPrimitive("approval_unavailable")) "approval_unavailable" else "confirmation_declined")
            d = decision.judge(call.name, args, origin)
        }
        when (d) {
            is Decision.Required -> return blocked(call, args, origin, before, d.hit, null, followUp)
            is Decision.Mismatch -> return blocked(call, args, origin, before, d.hit, d.reason, followUp)
            is Decision.Denied -> return approvalUnavailable(call, args, origin, before, d.hit, followUp)
            is Decision.DeniedByPolicy -> return policyDenied(call, args, origin, before, d.hit, followUp)
            Decision.Unresolved -> return refuse("target_unresolved", origin, before)
            Decision.OwnApp -> return ownApp(call, args, origin, before, followUp)
            else -> Unit
        }
        // Outward action: space it out from the previous one on the same site or app (the task can still be cancelled while waiting; the action has not started yet)
        val site = decision.outwardSite
        val paced = site?.let { pacing.waitBefore(it, recorder.now()) }?.takeIf { it > 0 } ?: 0L
        // The user interjected while waiting out the gap: skip this one and let the model read that message first. The gap is measured from when the previous action finished; next time, the remainder is still waited out
        if (paced > 0 && waitOrSteer { delay(paced) } == null) {
            return ran(Step(call, args, origin, before, writing = false, offScreen, verb, null, followUp, reads, preset = failCode(SKIPPED_FOR_NEW_MESSAGE)))
        }
        // Screen-changing actions: pause briefly at the pace of this screen's capability first (see AppDwell for apps); single steps and every step of a batch pause here;
        // composite actions (scripts) do not pause themselves; each step inside pauses here on its own. If the screen-count limit is reached, or the user interjects during the pause, do nothing
        val screenPaced = writing && !offScreen && !tools.composite(call.name)
        val dwelt = if (screenPaced) tools.beforeWrite(call.name, outward = site != null) else Paced.NONE
        dwelt.stop?.let { stop ->
            return ran(Step(call, args, origin, before, writing = false, offScreen, verb, null, followUp, reads, preset = stop, pacedMs = paced + dwelt.waitMs))
        }
        if (writing) guards.noteAction()
        val step = Step(call, args, origin, before, writing, offScreen, verb, (d as? Decision.Traced)?.detail, followUp, reads, note = note,
            pacedMs = paced + dwelt.waitMs, idleScrolls = dwelt.idleScrolls, outward = site != null)
        // Once an action has started, finish it and record it: a script timeout or task cancellation must not cut it off halfway or lose the record
        // Tell this screen's capability about the outward action (the page-count limit for web only governs browsing; see PageDwell)
        site?.let(tools::outwardStart)
        var done = false
        try {
            val outcome = if (!policy.finishOnceStarted) ran(step) else {
                // First acquire execution rights in the cancellable region, then protect the script action and its record; never wait for a human handover inside NonCancellable.
                suspend fun finishAction() = withContext(NonCancellable) { ran(step) }
                tools.withScreenControl(call.name, successful = {
                    it is ActionOutcome.Ran && it.exec.content["ok"] != JsonPrimitive(false)
                }) { finishAction() }
            }
            if (screenPaced && outcome is ActionOutcome.Ran) tools.afterWrite(call.name, outcome.exec.content)
            if (site != null && outcome is ActionOutcome.Ran && outcome.exec.content["ok"] != JsonPrimitive(false)) {
                done = true
                pacing.noteDone(site, recorder.now())
            }
            return outcome
        } finally {
            site?.let { tools.outwardEnd(it, done) }
        }
    }

    private class Step(
        val call: Part.ToolCall, val args: JsonObject, val origin: Origin, val before: List<GuardVerdict>, val writing: Boolean,
        val offScreen: Boolean, val verb: Verb?, val traced: String?, val followUp: FollowUp, val reads: GuardScope?,
        /** The result produced without handing anything to a tool (target not found by description). */
        val preset: ToolExecution? = null,
        /** The note attached to the result (what the description matched). */
        val note: JsonObject? = null,
        /** How long was waited before execution for outward-action spacing and this screen's pace; counts toward this call's waiting. */
        val pacedMs: Long = 0,
        /** A few gentle scrolls during the pre-execution pause; recorded only in the run record. */
        val idleScrolls: Int = 0,
        /** The irreversible judgment recognized an outward action (send, submit); recorded in this activity. */
        val outward: Boolean = false,
    )

    private suspend fun ran(s: Step): ActionOutcome {
        val call = s.call
        val policy = s.origin.policy
        val n = s.origin.step
        // Every action in a page script comes back through here and goes through the whole entry point the same way; reads in a script are counted only within this one call
        val subVerdicts = mutableListOf<GuardVerdict>()
        val sub = if (tools.composite(call.name)) {
            val script = Origin.Script(n)
            val window = if (script.policy.isolatedReads) GuardScope(canStop = false) else null
            SubActions { c ->
                val o = run(c, script, FollowUp.NONE, window)
                subVerdicts += o.before
                if (o is ActionOutcome.Ran) subVerdicts += o.after
                o.execution()
            }
        } else null
        val started = recorder.now()
        // State-changing actions: note the ledger position before execution; whether anything was re-read afterwards (including the screen this result brought with it) is decided by the pre-answer check
        val changes = tools.declaredRisk(call.name) != Risk.Read && (s.offScreen || ClassifiedRisk.changesState(s.verb))
        val mark = tools.ledgerMark()
        // How long this step spent waiting for the UI, typing, reading the screen, taking screenshots, recognizing text, and on the action itself (the port records these; script sub-steps each carry their own, with no double counting)
        val timer = StepTimer()
        val raw = (s.preset ?: offScreen?.exhausted(call.name)?.let { ToolExecution(it) } ?: withContext(timer) { execute(s, sub) })
            .let { r -> s.note?.let { r.with(content = JsonObject(r.content + it)) } ?: r }
            .let { r -> if (s.pacedMs > 0) r.with(waitMs = r.waitMs + s.pacedMs) else r }
            .let { r -> if (s.idleScrolls > 0) r.with(record = JsonObject(r.record + ("idleScrolls" to JsonPrimitive(s.idleScrolls)))) else r }
        // An action that reported failure and did not say the UI changed changed nothing: no need to re-read for it before answering
        val failed = raw.content["ok"] == JsonPrimitive(false) && raw.changed != true
        if (changes && s.preset == null && !failed) recorder.noteChange(mark)
        val durationMs = recorder.now() - started
        val resolved = s.followUp.resolve(raw) ?: return ActionOutcome.Cancelled(s.before)
        tools.interfacesOrNull?.checkAppAccess(tools.declared(call.name), after = true)

        val after = subVerdicts.toMutableList()
        after += if (s.offScreen) offScreen?.result(call.name, s.args, resolved.content).orEmpty() else guards.result(call.name, resolved.content)
        // Record the action's reported actual effect first (no effect, moved elsewhere); the following screen is then not recorded again by fingerprint
        (resolved.content["effect"] as? JsonObject)?.takeIf { !s.offScreen }?.let { effect ->
            val kind = (effect["kind"] as? JsonPrimitive)?.content ?: return@let
            after += guards.effect(kind, (effect["treeBlind"] as? JsonPrimitive)?.booleanOrNull == true)
        }
        val elements = resolved.screenElements ?: resolved.content["elements"] as? JsonArray
        val beforeFrameProgress = guards.progressVersion
        elementsHash(elements)?.let { after += guards.frame("$n:${call.id}", it) }
        if (guards.progressVersion != beforeFrameProgress) after.removeAll { it.code == GuardCode.NoProgress }
        if (!s.offScreen) {
            if (s.verb in PAGE_READ_VERBS) {
                // Reading content not seen since the screen last changed (a new screen, the whole page starting over, a script giving a new result) does not count as a re-read
                val fp = elementsHash(elements) ?: resultFingerprint(resolved.content)
                val beforeReadProgress = guards.progressVersion
                after += if (s.reads != null) guards.read(call.name, guards.firstSeen(fp, s.reads), s.reads, fp)
                else guards.read(call.name, guards.firstSeen(fp), fingerprint = fp)
                if (guards.progressVersion != beforeReadProgress) after.removeAll { it.code == GuardCode.NoProgress }
            } else if (s.writing && resolved.changed != false && resolved.content["ok"] == JsonPrimitive(true)) {
                guards.pageChanged()
            }
        }
        val (exec, content) = s.followUp.present(resolved, s.before + after)

        if (!s.offScreen) onScreenAction?.invoke(s.verb, s.args, exec)

        // Screens: model single steps are handed to the caller to store in its own order; sub-step screens are stored on the spot only if the UI changed; replays do not store
        val picture = if (policy.frames == Frames.Caller && s.verb != Verb.ViewPastScreens && !s.offScreen) exec.image ?: exec.frame else null
        val shotId = when (policy.frames) {
            Frames.Caller -> picture?.let { recorder.nextShot() }
            Frames.WhenChanged -> (exec.image ?: exec.frame)?.takeIf { exec.changed != false }?.let(recorder::saveFrame)
            Frames.None -> null
        }
        recorder.result(n, call.name, s.verb, content, exec.record, exec.changed, shotId, durationMs, policy.source, call.id, exec.waitMs,
            timing = StepTiming(
                settleMs = timer.settleMs, typeMs = timer.typeMs, paceMs = exec.waitMs,
                readMs = timer.ms(StepTimer.Part.Read), shotMs = timer.ms(StepTimer.Part.Shot),
                ocrMs = timer.ms(StepTimer.Part.Ocr), gestureMs = timer.ms(StepTimer.Part.Gesture),
            ))
        if (recorder.savesScreens) exec.playback?.let { capture ->
            val beforeId = capture.before?.let(recorder::saveFrame)
            val afterId = capture.after?.let(recorder::saveFrame)
            recorder.event(RunEvent.TaskPlayback(recorder.now(), n, call.name, call.id, beforeId, afterId,
                capture.mark, exec.content["ok"] == JsonPrimitive(true), policy.source))
        }
        ActivityRecord.of(tools, call.name, s.args, exec, n, policy.source, call.id, recorder.now(), s.outward)?.let(recorder::event)
        if (policy.frames == Frames.WhenChanged && shotId != null) recorder.event(RunEvent.Media(recorder.now(), shotId, n, RunEvent.placeLabel(exec.place)))
        val seen = if (policy.routeTargets) routeTarget(call, s.verb, s.origin, exec) else null
        s.traced?.let { recorder.event(RunEvent.State(recorder.now(), "gate_unresolved", "${call.name} $it")) }
        return ActionOutcome.Ran(exec, s.before, after, content, durationMs, shotId.takeIf { picture != null }, picture, seen)
    }

    private suspend fun execute(s: Step, sub: SubActions?): ToolExecution {
        val call = if (s.offScreen && offScreen != null) offScreen.capTimeout(s.call, s.args) else s.call
        val cap = s.origin.policy.actionCapMs
        // Every single-step action has a total time limit (see [OriginPolicy.actionCapMs]); actions inside a container each have their own limit and the outer layer adds none (see [AgentTool.boundedInside])
        if (tools.boundedInside(call.name)) return tools.execute(call, pass, s.origin.step, sub)
        return withTimeoutOrNull(cap) { tools.execute(call, pass, s.origin.step, sub) } ?: ToolExecution(buildJsonObject {
            put("ok", false); put("error", "action_timeout"); put("message", "the action did not finish within ${cap / 1000} s; read the screen before going on")
        })
    }

    /**
     * When replay recording is on, note the target element the route needs and the before/after anchors (read one extra screen after the action and return it).
     * Target not obtained but the action took effect: the route must not skip a step; mark it incomplete and do not record the whole route.
     */
    private suspend fun routeTarget(call: Part.ToolCall, verb: Verb?, origin: Origin, exec: ToolExecution): ScreenSnapshot? {
        if (!tools.captureTargets || tools.index[call.name]?.routable != true) return null
        // Record the original text only if the port explicitly says "not a password field"
        val secret = (exec.content["secret"] as? JsonPrimitive)?.booleanOrNull != false
        val args = Redactor.args(verb, call.argsJson, secret)
        val effective = effectiveWrite(verb, exec.content)
        val source = origin.policy.source
        val none = Anchors(null, emptyList())
        val ui = tools.interfacesOrNull ?: return null
        val captured = ui.lastActionTarget()
        if (captured == null) {
            if (effective) recorder.event(RunEvent.ActionTarget(recorder.now(), origin.step, call.name, args, null, none, none, true,
                callId = call.id, source = source, incomplete = true))
            return null
        }
        val seen = if (effective) ui.peek() else null
        val after = seen?.let(ui::anchorsAfter) ?: none
        recorder.event(RunEvent.ActionTarget(recorder.now(), origin.step, call.name, args, captured.first, captured.second, after, effective,
            callId = call.id, protected = ui.lastActionProtected(), source = source))
        return seen
    }

    /** Targets Shiina itself: do nothing; a model single step still receives the explanation and it is recorded in the run record. */
    private fun ownApp(call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, followUp: FollowUp): ActionOutcome {
        val content = Refusals.content(Refusals.OWN_APP, origin.policy.refusals, before, null, null)
        if (origin.policy.recordsRefusal) {
            followUp.refused(content)
            recorder.result(origin.step, call.name, tools.verb(call.name), content, tools.portRecord(call.name, args), null, null, 0, origin.policy.source, call.id)
        }
        return ActionOutcome.Refused(Refusals.OWN_APP, content, before)
    }

    private fun refuse(code: String, origin: Origin, before: List<GuardVerdict>) =
        ActionOutcome.Refused(code, Refusals.content(code, origin.policy.refusals, before, null, null), before)

    private fun approvalUnavailable(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, hit: Irreversible, followUp: FollowUp,
    ): ActionOutcome {
        val code = "approval_unavailable"
        val content = Refusals.content(code, origin.policy.refusals, before, hit, null)
        if (origin.policy.recordsRefusal) {
            followUp.refused(content)
            recorder.result(origin.step, call.name, tools.verb(call.name), content, tools.portRecord(call.name, args), null, null, 0, origin.policy.source, call.id)
        }
        return ActionOutcome.Refused(code, content, before, hit)
    }

    /** A step that must be asked about has no consent (the user did not consent, or no person could be reached): [answer] is the result, recorded as for a blocked action. */
    private fun declined(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, hit: Irreversible, answer: ToolExecution, followUp: FollowUp,
        code: String,
    ): ActionOutcome {
        recorder.confirmation(hit, if (code == "confirmation_declined") "declined" else "denied")
        if (origin.policy.recordsRefusal) {
            followUp.refused(answer.content)
            recorder.result(origin.step, call.name, tools.verb(call.name), answer.content, tools.portRecord(call.name, args), null, null, 0, origin.policy.source, call.id)
        }
        return ActionOutcome.Refused(code, answer.content, before, hit)
    }

    private fun blocked(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, hit: Irreversible, reason: String?, followUp: FollowUp,
    ): ActionOutcome {
        recorder.confirmation(hit, if (reason != null) "mismatch" else "required")
        val code = if (reason != null) "confirmation_mismatch" else "confirmation_required"
        val content = Refusals.content(code, origin.policy.refusals, before, hit, reason)
        if (origin.policy.recordsRefusal) {
            followUp.refused(content)
            recorder.result(origin.step, call.name, tools.verb(call.name), content, tools.portRecord(call.name, args), null, null, 0, origin.policy.source, call.id)
        }
        return ActionOutcome.Refused(code, content, before, hit)
    }

    /** IMP-190: a user per-app/per-action DENY rule forbids this step in every mode; never asks, never retries via consent. */
    private fun policyDenied(
        call: Part.ToolCall, args: JsonObject, origin: Origin, before: List<GuardVerdict>, hit: Irreversible, followUp: FollowUp,
    ): ActionOutcome {
        val code = "policy_denied"
        val content = Refusals.policyDenied(origin.policy.refusals, before, hit)
        recorder.confirmation(hit, "denied")
        if (origin.policy.recordsRefusal) {
            followUp.refused(content)
            recorder.result(origin.step, call.name, tools.verb(call.name), content, tools.portRecord(call.name, args), null, null, 0, origin.policy.source, call.id)
        }
        return ActionOutcome.Refused(code, content, before, hit)
    }
}
