package com.example.shiina.core.action

import com.example.shiina.core.safety.gate.ConfirmationGate
import com.example.shiina.core.safety.gate.ConfirmationRequest
import com.example.shiina.core.safety.gate.IrrevAction
import com.example.shiina.core.safety.gate.Irreversible
import com.example.shiina.core.safety.gate.IrreversibleDetector
import com.example.shiina.core.safety.gate.Permit
import com.example.shiina.core.safety.gate.SafetyPolicies
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.interfacesOrNull
import com.example.shiina.core.tool.ToolDispatcher
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.run.RunProvenance

private val SCHEME_PKG = Regex("^([a-z][a-z0-9_.]*):")

/** The approval verdict before one action executes. */
sealed interface Decision {
    /** No judgment needed, or judged and allowed (including when the user's consent matched for a payment). */
    data object Clear : Decision
    /** Allowed, but no element could be found to tap: leave a trace in the run record. */
    data class Traced(val detail: String) : Decision
    /** No element could be found to tap; this origin does not tap blindly. */
    data object Unresolved : Decision
    /**
     * This step needs the user's consent this time (it spends money, or [ask] is non-null for a tool-declared must-ask step not on screen), and none is available.
     * When there is an [ask], if the caller can reach a person it asks on the spot (see [FollowUp.approve]).
     */
    data class Required(val hit: Irreversible, val ask: ConfirmationRequest? = null) : Decision
    /** Consent exists but does not match this step; that consent is now void. */
    data class Mismatch(val hit: Irreversible, val reason: String) : Decision
    /** It spends money, but this run cannot reach the user at the phone: refuse outright. */
    data class Denied(val hit: Irreversible) : Decision
    /**
     * IMP-190: a per-app / per-action user rule (DENY) forbids this step.
     * Unlike [Denied] it is never routed through the on-the-spot ask, and
     * unlike [Required] it is not recoverable by granting consent.
     */
    data class DeniedByPolicy(val hit: Irreversible) : Decision
    /** Targets Shiina itself: do nothing. */
    data object OwnApp : Decision
}

/**
 * Irreversible judgment, approval and consent checking. This is the only place in the codebase that calls [IrreversibleDetector]'s judgment and [ConfirmationGate.permits]
 * (guarded by tests); each origin writes only how it differs in [OriginPolicy]; whether to ask is decided by [ApprovalPolicy.decide] (payment and tool-declared must-ask dialing/reset-clear are asked about).
 */
class ConfirmDecision(
    private val tools: ToolDispatcher,
    private val confirmations: ConfirmationGate?,
    private val approvals: ApprovalSettings = ApprovalSettings.ASK,
    private val risks: RiskJudge = ClassifiedRisk,
    private val recorder: ActionRecorder? = null,
    private val provenance: RunProvenance = RunProvenance(),
    /** Starts in autonomous execution (no confirmation gate): payment is not asked about either, and UI-target guessing does not block actions; for switching to autonomous mid-task, see [ApprovalSettings.autonomous]. */
    private val autonomous: Boolean = false,
    /** Shiina's own package name: write operations targeting it are never done (it does not tap consent or change settings for itself). */
    private val selfPackage: String? = null,
    /** IMP-190: per-app / per-action safety overrides; ALWAYS_ASK forces asking, AUTO_ALLOW skips it (never for pay/irreversible), DENY refuses outright. Null = global mode only. */
    private val policies: SafetyPolicies? = null,
) {
    /**
     * When the step just judged is an outward action (send, submit: after the judgment matches and it is allowed), the site or app it is on (see [OutwardPacing.siteOf]);
     * the execution entry uses this to space it from the previous outward action; null otherwise. Recognized also in autonomous mode (judged on the one screen the model holds, without re-reading), so the pacing never lapses because of it.
     */
    var outwardSite: String? = null
        private set

    /**
     * IMP-190 verify: the package a policy rule matches against. A launch
     * tool names its target in "package"; an open-link tool names it in
     * "package" or in the uri scheme (https links carry no package, so a
     * per-app rule cannot match them until the foreground screen is read —
     * the aimed screen package covers taps once the link has landed).
     */
    private fun policyPkg(
        declaredApp: String?, aimedPkg: String?, args: JsonObject,
    ): String? = declaredApp ?: aimedPkg
        ?: (args["package"] as? JsonPrimitive)?.contentOrNull
        ?: (args["uri"] as? JsonPrimitive)?.contentOrNull?.let { SCHEME_PKG.find(it)?.groupValues?.get(1) }

    /** Judgment happens after the lock-screen wait: judged on the screen re-read at this moment. */
    suspend fun judge(tool: String, args: JsonObject, origin: Origin): Decision {
        outwardSite = null
        // Target arguments for policy matching: a tool-declared ask names
        // its app and action; an on-screen step names them from the read.
        val target = tools.gateTarget(tool)
        val aim = tools.interfacesOrNull?.actionTarget(tools.declared(tool), args)
        val checkedEarly = aim?.args ?: args
        val phoneDeclared = tools.approvalRisk(tool, checkedEarly)
        // IMP-190 DENY runs before the autonomous fast path, the
        // declared-risk branch and the gate-exists shortcut: a user rule
        // that says never do this in this app must hold in every mode.
        policies?.let { p ->
            val pkg = policyPkg(phoneDeclared?.ask?.app, aim?.aimed?.packageName, args)
            val hitEarly = if (phoneDeclared?.ask != null) null
                else if (aim != null && IrreversibleDetector.needsCheck(target, args))
                    IrreversibleDetector.classify(target, checkedEarly, aim.aimed) else null
            val actionName = phoneDeclared?.ask?.action?.name ?: hitEarly?.action?.name
            if (p.deny(pkg, actionName)) {
                val hit = phoneDeclared?.ask?.let { Irreversible(it.action, it.content) }
                    ?: hitEarly ?: Irreversible(IrrevAction.other, pkg ?: tool)
                return Decision.DeniedByPolicy(hit)
            }
        }
        if (autonomous || approvals.autonomous()) {
            // IMP-160: self-protection runs before the autonomous fast
            // path — autonomous mode must never write to Shiina's own UI.
            // This is not limited to irreversible-checked steps: a write
            // tool with no GateTarget (or aim == null when no screen is
            // attached) can still aim at Shiina via its package/uri args.
            if (ownApp(tool, args, aim?.aimed)) return Decision.OwnApp
            // IMP-190: ALWAYS_ASK holds even in autonomous/Auto mode — the
            // editor promises "pause even in Auto" — but only a grant the
            // gate already holds can satisfy it here: with no grant the
            // step is Required (ActionExecutor turns it into
            // approval_unavailable where the origin cannot ask), never
            // silently Clear. DENY already returned above; AUTO_ALLOW is
            // a no-op in this fast path.
            policies?.let { p ->
                if (tools.writesScreen(tool)) {
                    val pkg = policyPkg(phoneDeclared?.ask?.app, aim?.aimed?.packageName, args)
                    val hitAuto = if (phoneDeclared?.ask != null) null
                        else if (aim != null && IrreversibleDetector.needsCheck(target, args))
                            IrreversibleDetector.classify(target, checkedEarly, aim.aimed) else null
                    val actionName = phoneDeclared?.ask?.action?.name ?: hitAuto?.action?.name
                    if (p.alwaysAsk(pkg, actionName)) {
                        val risk = phoneDeclared ?: Risk(ActionRisk.Unknown)
                        // approve() == null means allowed (grant matched / task-wide):
                        // fall through to Clear below, never Required.
                        approve(tool, checkedEarly, origin, hitAuto, risk, aim?.aimed, null, aim?.seen, forceAsk = true)
                            ?.let { return it }
                        if (IrreversibleDetector.needsCheck(target, args) && aim != null) {
                            outwardSite = outward(IrreversibleDetector.classify(target, aim.args, aim.aimed), aim.aimed)
                        }
                        return Decision.Clear
                    }
                }
            }
            if (IrreversibleDetector.needsCheck(target, args)) {
                if (aim != null) outwardSite = outward(IrreversibleDetector.classify(target, aim.args, aim.aimed), aim.aimed)
            }
            return Decision.Clear
        }
        val policy = origin.policy
        // Reuse the early target lookup above (same call, same screen):
        // calling actionTarget again would re-resolve the same snapshot.
        val checked = checkedEarly
        if (ownApp(tool, args, aim?.aimed)) return Decision.OwnApp
        tools.approvalRisk(tool, checked)?.let { declared ->
            // IMP-190: a DENY rule matching this declared ask already
            // returned above; ALWAYS_ASK makes the ask mandatory even
            // where the global policy would allow it outright.
            val askPkg = declared.ask?.app
            val askAction = declared.ask?.action?.name
            val forcedAsk = policies != null && policies.alwaysAsk(askPkg, askAction) &&
                ApprovalPolicy.decide(declared, provenance) == Approval.Allow
            return approve(tool, checked, origin, null, declared, null, null, null, forceAsk = forcedAsk) ?: Decision.Clear
        }
        if (confirmations == null && !policy.judgeWithoutGate) {
            // IMP-190: ALWAYS_ASK still needs an answer with no gate
            // configured (batch/script/MCP origins); forcedRequired below
            // resolves it to Denied instead of letting the step through.
            val pkg0 = policyPkg(null, aim?.aimed?.packageName, args)
            val hit0 = if (aim != null && IrreversibleDetector.needsCheck(target, args))
                IrreversibleDetector.classify(target, checked, aim.aimed) else null
            val forcedRequired = policies != null && hit0 == null &&
                policies.alwaysAsk(pkg0, null) && tools.writesScreen(tool)
            if (!forcedRequired) return Decision.Clear
            // approve() == null is an allow; only a non-null verdict blocks.
            return approve(tool, checked, origin, null, Risk(ActionRisk.Unknown), aim?.aimed, null, null, forceAsk = true)
                ?: Decision.Clear
        }
        val verb = tools.verb(tool)
        val typing = if (verb == Verb.TypeText) (args["text"] as? JsonPrimitive)?.contentOrNull else null
        // IMP-190: ALWAYS_ASK on a step with no irreversible wording still
        // asks, but only for a write on screen; reads never need consent.
        if (aim == null || !IrreversibleDetector.needsCheck(target, args)) {
            val pkg0 = policyPkg(null, aim?.aimed?.packageName, args)
            if (policies != null && aim != null && tools.writesScreen(tool) && policies.alwaysAsk(pkg0, null)) {
                // approve() == null is an allow; only a non-null verdict blocks.
                return approve(tool, checked, origin, null, Risk(ActionRisk.Unknown), aim.aimed, null, null, forceAsk = true)
                    ?: Decision.Clear
            }
            return Decision.Clear
        }
        val snap = aim.aimed
        val fresh = aim.now()
        if (ownApp(tool, args, fresh)) return Decision.OwnApp
        // The seen text confirmed by re-looking (only @vN has it): when the screen read has no text (a self-drawn UI), payment consent is checked against its object
        val seen = aim.seen
        val hit = IrreversibleDetector.classify(target, checked, snap, fresh)
        val risk = risks.assess(verb, hit) { fresh ?: snap }
        outwardSite = outward(hit, fresh ?: snap)
        // IMP-190: per-app/per-action overrides. ALWAYS_ASK forces the
        // approval path below even where the global policy would allow
        // an owner-task irreversible step outright; AUTO_ALLOW skips it,
        // but never for a payment or an irreversible hit (SafetyPolicies).
        // Forced asks go through approve(), which consumes a matching
        // one-time grant, so a granted step never loops.
        val pkg = (fresh ?: snap)?.packageName
        val actionName = hit?.action?.name
        if (policies != null) {
            val irreversible = hit != null
            if (policies.autoAllows(pkg, actionName, risk.payment, irreversible)) return Decision.Clear
            val askRule = policies.alwaysAsk(pkg, actionName)
            val forced = askRule && ((hit == null && risk.ask == null) ||
                ApprovalPolicy.decide(risk, provenance) == Approval.Allow)
            if (forced) {
                // approve() == null is an allow (matching grant consumed); fall
                // through to the normal Clear below, never Required.
                approve(tool, checked, origin, hit, risk, fresh ?: snap, typing, seen, forceAsk = true)?.let { return it }
            }
        }
        approve(tool, checked, origin, hit, risk, fresh ?: snap, typing, seen)?.let { return it }
        if (hit != null || !IrreversibleDetector.unresolved(target, checked, snap, fresh)) return Decision.Clear
        return if (policy.refuseUnresolved) Decision.Unresolved else Decision.Traced(unresolvedDetail(args, aim.readAgeMs, fresh != null))
    }

    /** On a send/submit match, the site or app of this screen. */
    private fun outward(hit: Irreversible?, screen: ScreenSnapshot?): String? =
        if (hit?.action == IrrevAction.send || hit?.action == IrrevAction.submit) OutwardPacing.siteOf(screen?.packageName, screen?.web != null) else null

    /** A write operation targeting Shiina itself: Shiina is on screen, or it would open Shiina (including its app-details page). */
    private fun ownApp(tool: String, args: JsonObject, screen: ScreenSnapshot?): Boolean {
        val self = selfPackage ?: return false
        if (!tools.writesScreen(tool)) return false
        if (screen?.packageName == self) return true
        return listOf("package", "uri").any { k -> (args[k] as? JsonPrimitive)?.contentOrNull?.let { self in it } == true }
    }

    /**
     * Judged per origin; when it spends money, check the user's one-time consent. Null when allowed.
     * [forceAsk] (IMP-190 ALWAYS_ASK) turns an outright Allow into an
     * ask, so a per-app rule holds even for owner-task irreversible
     * steps the global policy would wave through.
     */
    private fun approve(
        tool: String, checked: JsonObject, origin: Origin, hit: Irreversible?, risk: Risk, screen: ScreenSnapshot?,
        typing: String?, seen: String?, forceAsk: Boolean = false,
    ): Decision? {
        val policy = origin.policy
        // Did not match the irreversible judgment (risk declared by the tool itself): record the declared risk if there is one, otherwise record it as "other" based on the element the action landed on
        val asked = hit ?: risk.ask?.let { Irreversible(it.action, it.content) } ?: Irreversible(IrrevAction.other,
            screen?.let { ClassifiedRisk.target(tools.verb(tool), checked, it) }?.name?.trim()?.takeIf { it.isNotEmpty() } ?: tool)
        // Record outward, money-spending and not-allowed actions; on-screen changes are not recorded
        fun audit(decision: String) {
            if (decision != "allowed" || risk.level.outward || risk.payment) recorder?.approval(origin, tool, asked, risk, decision)
        }
        when (ApprovalPolicy.decide(risk, provenance)) {
            Approval.Allow -> if (!forceAsk) return null.also { audit("allowed") }
            Approval.Deny -> return Decision.Denied(asked).also { audit("denied") }
            Approval.Ask -> Unit
        }
        val required = Decision.Required(asked, risk.ask)
        val gate = confirmations?.takeIf { policy.usesGrant } ?: return required.also { audit("required") }
        // The kind the user chose "allow the same kind" for in this task (only Risk.taskWide kinds can have one): do not ask again
        if (risk.taskWide && risk.ask?.let(gate::allowsForTask) == true) return null.also { audit("allowed") }
        val permit = risk.ask?.let { gate.permitsExactly(it, origin.step) } ?: gate.permits(asked, screen, origin.step, typing, listOfNotNull(seen))
        return when (val p = permit) {
            Permit.Allowed -> null.also { audit("allowed") }
            Permit.NoGrant -> required.also { audit("required") }
            is Permit.Mismatch -> Decision.Mismatch(asked, p.reason).also { audit("mismatch") }
        }
    }

    /** Trace: which ref was tapped, how long ago that screen read was, or the tapped coordinates. */
    private fun unresolvedDetail(args: JsonObject, readAgeMs: Long?, freshRead: Boolean): String {
        fun arg(k: String) = args[k]?.let { (it as? JsonPrimitive)?.contentOrNull ?: it.toString() }
        val ref = arg("ref")
        return if (ref != null) {
            val sid = arg("snapshotId")
            "ref=$ref snapshotId=$sid age=${readAgeMs?.let { "${it}ms" } ?: "unknown"}"
        } else "x=${arg("x")},y=${arg("y")} freshRead=$freshRead"
    }

    companion object {
        /**
         * Pre-judgment without reading the screen (for splitting work between large and small models): based on the last screen read, this step may be irreversible, or what is being tapped is unknown (derived from looking at the picture, no element found);
         * such a step is handed to the main model.
         */
        fun mayBeIrreversible(tools: ToolDispatcher, tool: String, args: JsonObject): Boolean {
            val target = tools.gateTarget(tool)
            if (!IrreversibleDetector.needsCheck(target, args)) return false
            val aim = tools.interfacesOrNull?.actionTarget(tools.declared(tool), args) ?: return false
            val checked = aim.args
            val snap = aim.aimed
            return aim.bySight || IrreversibleDetector.classify(target, checked, snap) != null ||
                IrreversibleDetector.unresolved(target, checked, snap)
        }
    }
}
