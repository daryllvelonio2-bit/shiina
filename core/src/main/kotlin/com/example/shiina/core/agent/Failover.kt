package com.example.shiina.core.agent

import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.ModelErrors

/**
 * Failover decision for the main-model chain (project 3): after the main model fails this step, whether to switch to the next in the chain, and which one. Pure function, unit-testable.
 * Principle: errors caused by this model or account (Key, quota, model name, not enabled, tools unsupported, plan eligibility) will not help on retry - switch immediately;
 * transient failures (rate limit, 5xx, network, stream break or bad content in-stream, proxy unreachable) are first retried on the same model by [RetryPolicy],
 * and after [ModelCaller.complete] gives up, likewise switch to the next. When this task's budget is exhausted switching helps nobody, so do not switch.
 * Content refusals, unparseable whole replies, and rejected thinking effort do not switch
 * (another model would mostly meet the same; context-too-long has its own compaction handling), deliver as-is with failure wording matching the no-fallback case.
 */
internal object Failover {
    /**
     * [e] is the failure error of chain model [fromIndex]. Returns the next index to try, null for no switch.
     */
    fun nextIndex(e: ModelError, fromIndex: Int, chainSize: Int): Int? = when (e) {
        is ModelError.TaskBudgetExceeded, is ModelError.MonthlyBudgetExceeded,
        is ModelError.TaskCostBudgetExceeded -> null
        is ModelError.QuotaExceeded, is ModelError.Auth, is ModelError.IllegalHeader, is ModelError.ModelNotFound, is ModelError.ModelNotAvailable,
        is ModelError.ToolsUnsupported, is ModelError.ImageUnsupported, is ModelError.SignInExpired, is ModelError.AccountPlanNotAllowed,
        is ModelError.ChatGptLimitReached, is ModelError.ChatGptNotEligible,
        is ModelError.RateLimited, is ModelError.Network, is ModelError.StreamCut,
        // Group currently has nobody available/exhausted: already cannot switch within the group, so let the chain move to the next
        is ModelError.GroupUnavailable, is ModelError.GroupExhausted,
        is ModelError.Server, is ModelError.Proxy ->
            (fromIndex + 1).takeIf { it < chainSize }
        // Unreadable mid-stream content is the same class as a stream break (see ModelErrors.streamFault); a whole-reply format mismatch does not switch
        is ModelError.BadResponse -> if (ModelErrors.streamFault(e)) (fromIndex + 1).takeIf { it < chainSize } else null
        else -> null
    }
}
