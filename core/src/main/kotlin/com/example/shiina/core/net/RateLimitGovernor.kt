package com.example.shiina.core.net

import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap

/**
 * Process-wide shared "rate-limit cooldown": zero overhead normally; only an HTTP 429 makes later requests wait out the cooldown window, and a success restores full speed immediately.
 * Upgrades "per-request backoff, give up after a few tries" to "all tasks and subagents uniformly wait out the rate-limit window".
 *
 * Each key stores an absolute deadline on the monotonic clock. When a task is cancelled the deadline still expires naturally, so later tasks do not inherit an already-expired cooldown duration.
 * Multiple tasks each waiting for the same deadline approximates shared cooldown, avoiding concurrent tasks collectively overwhelming the provider.
 *
 * Keys are (provider, model) pairs (IMP-159): the model callers pass
 * [com.example.shiina.core.model.ChatModel.rateLimitKey], so two providers
 * serving the same model name (for example "gpt-4o" on gateway A and
 * gateway B) carry independent cooldowns and a 429 on A never makes B
 * wait. A key without a provider part falls back to the bare model name.
 * Callers that hold only a model name keep working unchanged.
 */
internal object RateLimitGovernor {
    private class State {
        @Volatile var cooldownUntilMs = 0L
        @Volatile var consecutive429 = 0
    }

    private val states = ConcurrentHashMap<String, State>()
    private val systemMonotonicMs: () -> Long = { System.nanoTime() / 1_000_000L }
    @Volatile private var nowMs: () -> Long = systemMonotonicMs

    /** Composes a (provider, model) governor key; a blank provider yields the bare model name. */
    fun key(provider: String?, model: String): String =
        if (provider.isNullOrBlank()) model else "$provider\u0000$model"

    /** Call before sending a request: wait only until the current absolute deadline, clear it once expired; return immediately when not cooling down (zero overhead). */
    suspend fun awaitClear(providerKey: String) {
        val s = states[providerKey] ?: return
        while (true) {
            val until = s.cooldownUntilMs
            val wait = until - nowMs()
            if (wait <= 0) {
                s.cooldownUntilMs = 0
                return
            }
            delay(wait)
            // A normal delay waits until the deadline. Only clear it when the cooldown was not extended concurrently, to avoid overwriting a later deadline another coroutine just wrote.
            if (s.cooldownUntilMs == until) {
                s.cooldownUntilMs = 0
                return
            }
        }
    }

    /** Milliseconds of cooldown remaining for this key; 0 when not cooling down. */
    fun remainingMs(providerKey: String): Long =
        states[providerKey]?.let { (it.cooldownUntilMs - nowMs()).coerceAtLeast(0) } ?: 0L

    /** Hit a 429: record the absolute cooldown deadline and return this wait (ms). With Retry-After, follow it (capped at [RETRY_AFTER_CAP], resetting the backoff chain); without it, use exponential backoff over consecutive 429s. */
    fun reportRateLimited(providerKey: String, retryAfterMs: Long?): Long {
        val s = states.computeIfAbsent(providerKey) { State() }
        val wait = if (retryAfterMs != null) {
            s.consecutive429 = 0
            retryAfterMs.coerceIn(MIN_RETRY_AFTER_MS, RETRY_AFTER_CAP)
        } else {
            val n = s.consecutive429 + 1
            s.consecutive429 = n
            backoff(n)
        }
        s.cooldownUntilMs = nowMs() + wait
        return wait
    }

    /** Success (2xx): clear the cooldown, reset the consecutive-429 count, and return to full speed. */
    fun reportSuccess(providerKey: String) {
        states[providerKey]?.let {
            it.cooldownUntilMs = 0
            it.consecutive429 = 0
        }
    }

    /** For tests: clear all cooldown state, and optionally inject a monotonic clock. */
    internal fun reset(clock: () -> Long = systemMonotonicMs) {
        states.clear()
        nowMs = clock
    }

    /** Backoff without Retry-After: 1s->2s->4s->8s->16s->32s, capped above by [MAX_BACKOFF_MS]. */
    private fun backoff(n: Int): Long {
        var ms = BASE_BACKOFF_MS
        repeat(minOf(n - 1, 6)) { ms *= 2 }
        return minOf(ms, MAX_BACKOFF_MS)
    }

    private const val MIN_RETRY_AFTER_MS = 1_000L
    private const val RETRY_AFTER_CAP = 30_000L
    private const val BASE_BACKOFF_MS = 1_000L
    private const val MAX_BACKOFF_MS = 60_000L
}
