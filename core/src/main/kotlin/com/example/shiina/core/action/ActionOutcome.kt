package com.example.shiina.core.action

import com.example.shiina.core.prompt.Feedback
import com.example.shiina.core.safety.guard.GuardVerdict
import com.example.shiina.core.safety.gate.IrrevAction
import com.example.shiina.core.safety.gate.Irreversible
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.tool.ToolExecution
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The outcome of one action going through the execution entry point. */
sealed interface ActionOutcome {
    /** The guard verdict from before execution. */
    val before: List<GuardVerdict>

    /**
     * Not executed.[code]:guard_stopped / confirmation_required / confirmation_mismatch / confirmation_declined /
     * approval_unavailable / target_unresolved / own_app / policy_denied.
     * [content] is the result handed to this caller (script sub-steps and model single steps reply with it; batches and replays explain by [code] themselves).
     */
    data class Refused(
        val code: String, val content: JsonObject, override val before: List<GuardVerdict>, val hit: Irreversible? = null,
    ) : ActionOutcome

    /**
     * Executed. [exec] is the final result (a model single step may already have been replaced by the post-user-wait result or a review bounce-back); [after] is the guard verdict after execution
     * (page-script sub-step verdicts come first); [content] is the content handed to the model and also recorded in the run record.
     * [shotId], [picture]: screens left for the caller to store when [Frames.Caller]; [seen] is the one screen read after the action when recording route anchors (null if none was read).
     */
    data class Ran(
        val exec: ToolExecution, override val before: List<GuardVerdict>, val after: List<GuardVerdict>, val content: JsonObject,
        val durationMs: Long, val shotId: Int? = null, val picture: ByteArray? = null, val seen: ScreenSnapshot? = null,
    ) : ActionOutcome {
        val verdicts: List<GuardVerdict> get() = before + after
    }

    /** The task was cancelled while waiting for the user. */
    data class Cancelled(override val before: List<GuardVerdict>) : ActionOutcome
}

/** This call's result for its caller: the execution result if executed, otherwise the refusal explanation. */
fun ActionOutcome.execution(): ToolExecution = when (this) {
    is ActionOutcome.Ran -> exec
    is ActionOutcome.Refused -> ToolExecution(content)
    is ActionOutcome.Cancelled -> ToolExecution(buildJsonObject { put("ok", false); put("error", "cancelled"); put("executed", false) })
}

/** The explanation handed to the caller when blocked, written in the origin's wording. */
internal object Refusals {
    const val SINGLE_USE = "One approval lets through only the next matching action, and that action uses it up whether it succeeds or not."
    const val OWN_APP = "own_app"
    const val PAYMENT_TAKEOVER = "The user completes payment with their own hands; do not use request_confirmation: after opening the payment page, call hand_to_user(reason=payment), " +
        "with item as the product (variant, quantity), amount as the amount due shown on screen, and address as the delivery address."

    fun content(code: String, style: RefusalStyle, before: List<GuardVerdict>, hit: Irreversible?, reason: String?): JsonObject = when (style) {
        // When a model single step is stopped by the guard, the task ends here and the explanation is not needed
        RefusalStyle.Model -> if (code == "approval_unavailable") notRun(code,
            "This step spends money (or cannot be done for a task started from here), and this run cannot collect the user's approval: " +
                "payments are approved only on the phone. The action was not run. Do not retry it in this run; " +
                "tell the user this step is waiting for them to do it on the phone.") {
            hit?.let { put("action", it.action.name); put("matched", it.matched) }
            put("counts_as_failure", false)
        } else if (hit == null) notRun(code, if (code == OWN_APP) Feedback["own_app"] else code) else {
            val blocked = if (reason != null) mismatch(hit, reason) else required(hit)
            if (before.isEmpty()) blocked else JsonObject(blocked + ("guard" to JsonArray(before.map { it.toJson() })))
        }
        RefusalStyle.Script -> {
            val message = when (code) {
                "guard_stopped" -> "Shiina's operation guard stopped the task."
                "policy_denied" -> "a safety policy the user set forbids this step (${hit?.matched}); the action was not run"
                "confirmation_required" -> "this step spends money (${hit?.matched})"
                "confirmation_mismatch" -> "this payment step (${hit?.matched}) does not match what the user approved ($reason)"
                "approval_unavailable" -> "this step spends money (or cannot be done for a task started from here) and this run cannot get the user's approval; the action was not run"
                "target_unresolved" -> "that ref is not on the latest snapshot; call shiina.snapshot() again"
                OWN_APP -> Feedback["own_app"]
                else -> error("unknown refusal $code")
            }
            notRun(code, message) { hit?.let { put("action", it.action.name); put("matched", it.matched) } }
        }
        RefusalStyle.Code -> notRun(code, code)
    }

    /** A step needing the user's consent (not on screen, declared by the tool as must-ask: dialing, reset/clear) where this run could not reach a person. */
    fun unavailable(): JsonObject = buildJsonObject {
        put("ok", false); put("error", "approval_unavailable"); put("message", Feedback["approval.unavailable"])
        put("executed", false); put("recoverable", false); put("counts_as_failure", false)
    }

    /** IMP-190: a user DENY rule forbids the step; not recoverable by asking. */
    fun policyDenied(style: RefusalStyle, before: List<GuardVerdict>, hit: Irreversible): JsonObject = when (style) {
        RefusalStyle.Model -> notRun("policy_denied",
            "Your safety policy forbids this step in this app (action ${hit.action.name}, ${hit.matched}), so it was not run. " +
                "Do not retry it; tell the user it is blocked by the safety policy they set in Settings, or change the policy there.") {
            put("action", hit.action.name); put("matched", hit.matched)
            put("recoverable", false); put("counts_as_failure", false)
        }
        RefusalStyle.Script -> notRun("policy_denied",
            "a safety policy the user set forbids this step (${hit.matched}); the action was not run") {
            put("action", hit.action.name); put("matched", hit.matched)
        }
        RefusalStyle.Code -> notRun("policy_denied", "policy_denied") {
            put("action", hit.action.name); put("matched", hit.matched)
        }
    }

    private fun required(hit: Irreversible) = buildJsonObject {
        put("ok", false); put("error", "confirmation_required")
        put("action", hit.action.name); put("matched", hit.matched)
        put("message", if (hit.action == IrrevAction.pay) "This step is a payment, so it was not run. $PAYMENT_TAKEOVER"
            else "This step spends money (${hit.action.name}), so it was not run. First call request_confirmation saying where, what is bought and how much it costs, and do it after the user approves. $SINGLE_USE")
        put("recoverable", true); put("counts_as_failure", false)
    }

    private fun mismatch(hit: Irreversible, reason: String) = buildJsonObject {
        put("ok", false); put("error", "confirmation_mismatch")
        put("action", hit.action.name); put("matched", hit.matched); put("reason", reason)
        put("message", "This step does not match the action the user approved ($reason). That approval is void, and this step was not run. " +
            "If it still needs doing, call request_confirmation again describing this step truthfully, and do it right after the user approves.")
        put("recoverable", true); put("counts_as_failure", false)
    }

    private fun notRun(error: String, message: String, extra: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("ok", false); put("error", error); put("message", message); put("executed", false)
        extra()
    }
}
