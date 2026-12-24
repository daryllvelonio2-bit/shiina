package com.example.shiina.channels

import com.example.shiina.core.run.Delivery
import com.example.shiina.core.run.RunDeliveryIds
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * P199 app-side: the "thinking…" placeholder a channel posts when a task
 * registers (core [RunDeliveryIds.isAccepted]), deleted once the result or
 * an ask lands as its own message (Shiina `ChannelPlaceholders`). Keyed by
 * run, so queued tasks in one thread each retire their own placeholder.
 * [T] is the channel's own message id type.
 */
class ChannelPlaceholders<T : Any> {
    private val byRun = ConcurrentHashMap<String, T>()

    /** [delivery] just went out as [messageId]; only registration acks count. */
    fun sent(delivery: Delivery, messageId: T?) {
        if (messageId == null || !RunDeliveryIds.isAccepted(delivery)) return
        RunDeliveryIds.runKey(delivery)?.let { byRun[it] = messageId }
    }

    /** Result/ask sent: delete this run's placeholder; a failed delete leaves it. */
    suspend fun retire(delivery: Delivery, delete: suspend (T) -> Unit) {
        if (delivery !is Delivery.Result && delivery !is Delivery.Ask) return
        val id = RunDeliveryIds.runKey(delivery)?.let(byRun::remove) ?: return
        try {
            delete(id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }
}

/**
 * P199: reconnect backoff shared by all four gateway loops (1s doubling, 30s cap). Jittered within the same envelope so the four channels (and restarts) do not reconnect in lockstep; the returned delay never exceeds [maxMs].
 *
 * IMP-155: [nextDelay] also honours a server Retry-After
 * ([nextDelayWithRetryAfter] / [honorRetryAfter]) and pauses while the
 * device is offline ([nextDelayWhileOffline] / [shouldPauseOffline]):
 * none of the four gateway loops should burn battery retrying with no
 * network, or hammer a server that just asked for a longer wait.
 */
class ChannelBackoff(
    private val initialMs: Long = 1_000L,
    private val maxMs: Long = MAX_MS,
    private val jitter: () -> Double = { Random.nextDouble() },
    private val jitterFraction: Double = 0.2,
    private val online: () -> Boolean = { true },
) {
    private var next = initialMs

    /** Next computed delay will be exactly [initialMs] (post-connect reset). */
    fun reset() { next = initialMs }

    /** True while the device reports no internet — reconnect loops pause. */
    fun shouldPauseOffline(): Boolean = !online()

    fun nextDelay(): Long {
        val base = next
        next = minOf(next * 2, maxMs)
        if (jitterFraction <= 0.0 || base <= 0L) return base.coerceAtMost(maxMs)
        val spread = (base * jitterFraction).toLong()
        if (spread <= 0L) return base.coerceAtMost(maxMs)
        val offset = (jitter().coerceIn(0.0, 1.0) * 2.0 - 1.0) * spread
        return (base + offset.toLong()).coerceIn(1L, maxMs)
    }

    /**
     * Delay honouring a server-supplied Retry-After: the larger of the
     * computed backoff and [retryAfterMs], capped at [maxMs] so a hostile
     * or broken header cannot bench the gateway forever. A null,
     * non-positive or unparseable hint degrades to plain [nextDelay].
     */
    fun nextDelayWithRetryAfter(retryAfterMs: Long?): Long {
        val computed = nextDelay()
        if (retryAfterMs == null || retryAfterMs <= 0L) return computed
        return maxOf(computed, retryAfterMs).coerceAtMost(maxMs)
    }

    /**
     * Delay to sleep before the next reconnect attempt: while offline this
     * is the full [maxMs] pause (no retry storm against a dead network);
     * online it is the computed backoff, raised to [retryAfterMs] when the
     * server asked for one. [retryAfterHeader] is the raw Retry-After
     * header value (delta-seconds per RFC 9110); unparseable values are
     * ignored.
     */
    fun nextDelayWhileOffline(retryAfterHeader: String? = null): Long {
        if (shouldPauseOffline()) return maxMs
        return nextDelayWithRetryAfter(parseRetryAfterMs(retryAfterHeader))
    }

    /** Sleep [nextDelayWhileOffline] would return right now, without advancing the sequence. */
    fun peekDelay(retryAfterHeader: String? = null): Long {
        if (shouldPauseOffline()) return maxMs
        // IMP-155: peek must not advance `next` — compute the jittered
        // envelope for the current base without consuming the step
        // (nextDelayWithRetryAfter would double `next` on every peek).
        val base = next
        val computed = if (jitterFraction <= 0.0 || base <= 0L) base.coerceAtMost(maxMs) else {
            val spread = (base * jitterFraction).toLong()
            if (spread <= 0L) base.coerceAtMost(maxMs)
            else {
                val offset = (jitter().coerceIn(0.0, 1.0) * 2.0 - 1.0) * spread
                (base + offset.toLong()).coerceIn(1L, maxMs)
            }
        }
        val retryAfterMs = parseRetryAfterMs(retryAfterHeader)
        if (retryAfterMs == null || retryAfterMs <= 0L) return computed
        return maxOf(computed, retryAfterMs).coerceAtMost(maxMs)
    }

    /**
     * Record that the server asked for a [retryAfterMs] wait (429): the
     * next computed delay is at least that long (capped at [maxMs]).
     * Returns the delay the caller should sleep now.
     */
    fun honorRetryAfter(retryAfterMs: Long?): Long = nextDelayWithRetryAfter(retryAfterMs)

    companion object {
        const val MAX_MS = 30_000L

        /**
         * Parses a Retry-After header (delta-seconds, or an HTTP-date) into
         * milliseconds; seconds are capped so a hostile value cannot pin
         * the gateway off for hours. Null when absent/unparseable.
         */
        fun parseRetryAfterMs(header: String?, nowMs: Long = System.currentTimeMillis()): Long? {
            val raw = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            raw.toLongOrNull()?.let { secs ->
                if (secs <= 0L) return null
                return (secs * 1_000L).coerceAtMost(MAX_RETRY_AFTER_MS)
            }
            // IMP-155 fractional delta-seconds (Discord's retry_after is a
            // Double, e.g. "1.5" -> 1500 ms; integer-only parsing above
            // silently dropped it and fell back to plain backoff).
            raw.toDoubleOrNull()?.let { secs ->
                if (secs <= 0.0) return null
                return (secs * 1_000.0).toLong().coerceAtMost(MAX_RETRY_AFTER_MS)
            }
            val dateMs = runCatching {
                java.time.ZonedDateTime.parse(
                    raw,
                    java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME,
                ).toInstant().toEpochMilli()
            }.getOrNull() ?: return null
            val wait = dateMs - nowMs
            return if (wait <= 0L) null else wait.coerceAtMost(MAX_RETRY_AFTER_MS)
        }

        /** Hard ceiling for a server-supplied wait (5 minutes, the KeyPoolManager precedent). */
        const val MAX_RETRY_AFTER_MS = 300_000L
    }
}
