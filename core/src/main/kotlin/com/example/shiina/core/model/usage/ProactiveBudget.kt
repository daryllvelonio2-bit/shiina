package com.example.shiina.core.model.usage

import com.example.shiina.core.model.ModelError

/**
 * Proactive features' daily token budget (cheap background calls made on their own, e.g. notification triage): combined across providers, by local calendar day,
 * unrelated to providers' daily budgets -- proactive usage does not count toward a provider's, and a provider's does not block proactive calls.
 * There is no "unlimited": unset or invalid values fall back to [DEFAULT_DAILY_LIMIT]. When used up, callers stop quietly without bothering the user.
 *
 * A second cap by request count ([callLimit], following the token limit): some providers report no usage, and failed requests have none either,
 * so token counts stay at 0 and a token-only cap would mean no cap at all; background calls run unwatched and must have a cap.
 *
 * Triage (notification sorting) uses only [TRIAGE_SHARE_PERCENT]% of each cap and stops itself first ([triageExhausted]), leaving the rest for
 * other low-frequency proactive purposes; the hard cap no purpose may cross is the whole of [check].
 */
object ProactiveBudget {
    // On device (a local model without thinking), one triage batch including its prompt measured 470-700 tokens; thinking models cost several times more.
    // 20,000 tokens covers only thirty to forty batches.
    const val DEFAULT_DAILY_LIMIT = 200_000L

    /** Floor for the daily request-count cap: at least this many however small the token limit is set. */
    const val CALL_LIMIT_FLOOR = 200L

    /**
     * Daily request cap = token limit / this number. One measured triage batch is about 500 tokens, so dividing by 250 gives twofold headroom:
     * usage-reporting providers always hit the token cap first; this cap only covers providers that report nothing (token count stuck at 0).
     */
    const val TOKENS_PER_CALL_ALLOWANCE = 250L

    /** Triage's share (percent), applied to both tokens and request counts; the rest is left for other proactive purposes. */
    const val TRIAGE_SHARE_PERCENT = 80L

    /** Which cap was used up. */
    enum class Limit { Tokens, Calls }

    /** Most requests actually sent per day (including retries), combined across providers: follows the token limit [tokenLimit], never below [CALL_LIMIT_FLOOR]. */
    fun callLimit(tokenLimit: Long): Long = maxOf(CALL_LIMIT_FLOOR, tokenLimit / TOKENS_PER_CALL_ALLOWANCE)

    /** Triage's share of one cap [limit]. */
    fun triageShare(limit: Long): Long = limit * TRIAGE_SHARE_PERCENT / 100

    /**
     * Given [tokensToday] tokens used and [callsToday] requests sent today, against the whole token limit [tokenLimit]: which cap is used up; null when neither is.
     * Other purposes use this whole-share check; triage uses [triageExhausted].
     */
    fun exhausted(tokensToday: Long, callsToday: Long, tokenLimit: Long): Limit? = when {
        !allowed(tokensToday, tokenLimit) -> Limit.Tokens
        !allowed(callsToday, callLimit(tokenLimit)) -> Limit.Calls
        else -> null
    }

    /** Like [exhausted], but counting only triage's share ([TRIAGE_SHARE_PERCENT]%): triage stops itself here. */
    fun triageExhausted(tokensToday: Long, callsToday: Long, tokenLimit: Long): Limit? = when {
        !allowed(tokensToday, triageShare(tokenLimit)) -> Limit.Tokens
        !allowed(callsToday, triageShare(callLimit(tokenLimit))) -> Limit.Calls
        else -> null
    }

    /** The value stored in settings; anything outside [TokenBudgetLimits] (including unset) counts as the default. */
    fun limitOf(stored: Long?): Long = stored?.takeIf(TokenBudgetLimits::valid) ?: DEFAULT_DAILY_LIMIT

    /** Given [usedToday] already used today, whether one more request may go out; stops at the cap, same accounting as providers' daily budgets. */
    fun allowed(usedToday: Long, limit: Long): Boolean = usedToday < limit

    /**
     * Throws [ModelError.ProactiveBudgetExceeded] when no more requests may go out; called before every actual request -- once at a call's start, and again before an adapter resends within the same call
     * (compatibility retry, resend after a token refresh; see [metered]'s beforeRetry).
     * [callsToday] counts requests already sent today (including ones this call already sent but has not booked yet), and sending stops at [callLimit] too (then [ModelError.ProactiveBudgetExceeded.byCalls] is true in the error).
     * This is the whole-share hard cap, shared by every purpose.
     */
    fun check(usedToday: Long, limit: Long, callsToday: Long = 0) {
        if (!allowed(usedToday, limit)) throw ModelError.ProactiveBudgetExceeded(limit, usedToday)
        val calls = callLimit(limit)
        if (!allowed(callsToday, calls)) throw ModelError.ProactiveBudgetExceeded(calls, callsToday, byCalls = true)
    }
}
