package com.example.shiina.chat

import com.example.shiina.core.action.ConfirmChoice
import com.example.shiina.core.model.decision.DecisionModel
import com.example.shiina.core.model.decision.DecisionPolicy
import com.example.shiina.core.safety.gate.ConfirmationRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Auto-mode confirmation verdict (Models › Decision model › Auto): the
 * decision model chooses allow/deny for one gated step from the task goal
 * and the exact confirmation request. Only a confident verdict
 * ([DecisionPolicy.MIN_PROBABILITY]) is returned — anything else (no
 * model, low confidence, timeout, failure, unknown choice) is null, which
 * the loop falls back to Ask (the user) for that step. Payments never
 * reach this helper: the core gate refuses them before the Auto seam.
 * Allow is [ConfirmChoice.Once] only — Auto never grants task-wide.
 */
internal suspend fun decideConfirmation(
    decision: DecisionModel,
    goal: String,
    request: ConfirmationRequest,
): ConfirmChoice? {
    val picked = try {
        withTimeoutOrNull(10_000L) {
            decision.choose(
                buildJsonObject {
                    put("goal", goal)
                    put("action", request.action.name)
                    put("target", request.target)
                    put("content", request.content)
                    request.amount?.let { put("amount", it) }
                    put("app", request.app)
                },
                INSTRUCTIONS,
                OPTIONS,
                null,
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    } ?: return null
    if (!picked.probability.isFinite() || picked.probability !in DecisionPolicy.MIN_PROBABILITY..1.0) return null
    return when (picked.choice) {
        "allow" -> ConfirmChoice.Once
        "deny" -> ConfirmChoice.Deny
        else -> null
    }
}

private const val INSTRUCTIONS =
    "A task step needs approval before it runs. Decide whether allowing this exact step is " +
        "safe and matches the goal the user asked for. Choose deny when the step spends money " +
        "unexpectedly, targets a different person, app or object than the goal, sends content " +
        "the goal did not ask for, or is irreversible without clear support in the goal. " +
        "Choose allow only when the step is exactly what the goal requires."

private val OPTIONS = mapOf(
    "allow" to "Allow this exact step to run now.",
    "deny" to "Refuse this exact step; the task must stop or find another way.",
)
