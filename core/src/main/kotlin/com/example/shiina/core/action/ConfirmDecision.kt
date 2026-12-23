package com.example.shiina.core.action

import com.example.shiina.core.safety.gate.ConfirmationGate
import com.example.shiina.core.safety.gate.ConfirmationRequest
import com.example.shiina.core.safety.gate.IrrevAction
import com.example.shiina.core.safety.gate.Irreversible
import com.example.shiina.core.safety.gate.IrreversibleDetector
import com.example.shiina.core.safety.gate.Permit
import com.example.shiina.core.safety.gate.SafetyPolicies
import com.example.shiina.core.safety.gate.SafetyRuleAction
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.interfacesOrNull
import com.example.shiina.core.tool.ToolDispatcher
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.run.RunProvenance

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
    /** IMP-190: per-app / per-action safety overrides; ALWAYS_ASK forces asking, AUTO_ALLOW skips it (never for pay/irreversible). Null = global mode only. */
    private val policies: SafetyPolicies? = null,
) {
    /**
     * When the step just judged is an outward action (send, submit: after the judgment matches and it is allowed), the site or app it is on (see [OutwardPacing.siteOf]);
     * the execution entry uses this to space it from the previous outward action; null otherwise. Recognized also in autonomous mode (judged on the one screen the model holds, without re-reading), so the pacing never lapses because of it.
     */
    var outwardSite: String? = null
        private set

    /** Judgment happens after the lock-screen wait: judged on the screen re-read at this moment. */
    suspend fun judge(tool: String, args: JsonObject, origin: Origin): Decision {
        outwardSite = null
        if (autonomous || approvals.autonomous()) {
            val target = tools.gateTarget(tool)
            if (IrreversibleDetector.needsCheck(target, args)) {
                val aim = tools.interfacesOrNull?.actionTarget(tools.declared(tool), args)
                // IMP-160: self-protection runs before the autonomous fast
                // path — autonomous mode must never tap Shiina's own UI.
                if (aim != null && ownApp(tool, args, aim.aimed)) return Decision.OwnApp
                if (aim != null) outwardSite = outward(IrreversibleDetector.classify(target, aim.args, aim.aimed), aim.aimed)
            }
            return Decision.Clear
        }
        val policy = origin.policy
        val target = tools.gateTarget(tool)
        // Where this step lands is given by the UI side; for a tap on a @vN found by looking at the picture, the parameters have already been replaced with its registered coordinates and the text that was searched for
        val aim = tools.interfacesOrNull?.actionTarget(tools.declared(tool), args)
        val checked = aim?.args ?: args
        if (ownApp(tool, args, aim?.aimed)) return Decision.OwnApp
        tools.approvalRisk(tool, checked)?.let { declared ->
            return approve(tool, checked, origin, null, declared, null, null, null) ?: Decision.Clear
        }
        if (confirmations == null && !policy.judgeWithoutGate) return Decision.Clear
        val verb = tools.verb(tool)
        val typing = if (verb == Verb.TypeText) (args["text"] as? JsonPrimitive)?.contentOrNull else null
        // An action with no irreversible wording to judge (an ordinary change, a move between screens) costs nothing and needs no asking
        if (aim == null || !IrreversibleDetector.needsCheck(target, args)) return Decision.Clear
        val snap = aim.aimed
        val fresh = aim.now()
        if (ownApp(tool, args, fresh)) return Decision.OwnApp
        // The seen text confirmed by re-looking (only @vN has it): when the screen read has no text (a self-drawn UI), payment consent is checked against its object
        val seen = aim.seen
        val hit = IrreversibleDetector.classify(target, checked, snap, fresh)
        val risk = risks.assess(verb, hit) { fresh ?: snap }
        outwardSite = outward(hit, fresh ?: snap)
        // IMP-190: per-app/per-action overrides. ALWAYS_ASK forces the
        // approval path below; AUTO_ALLOW skips it, but never for a
        // payment or an irreversible hit (enforced in SafetyPolicies).
        val pkg = (fresh ?: snap)?.packageName
        val actionName = hit?.action?.name
        if (policies != null) {
            val irreversible = hit != null
            if (policies.autoAllows(pkg, actionName, risk.payment, irreversible)) return Decision.Clear
            if (policies.alwaysAsk(pkg, actionName) && hit == null && risk.ask == null) {
                // Force one ask for an otherwise-clear step in this app.
                val forced = Irreversible(IrrevAction.other, pkg ?: tool)
                return Decision.Required(forced, null)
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

    /** Judged per origin; when it spends money, check the user's one-time consent. Null when allowed. */
    private fun approve(
        tool: String, checked: JsonObject, origin: Origin, hit: Irreversible?, risk: Risk, screen: ScreenSnapshot?,
        typing: String?, seen: String?,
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
            Approval.Allow -> return null.also { audit("allowed") }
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
