package com.example.shiina.channels

import com.example.shiina.core.run.Delivery
import com.example.shiina.core.run.RunDeliveryIds
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap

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

/** P199: reconnect backoff shared by all four gateway loops (1s doubling, 30s cap). */
class ChannelBackoff(private val initialMs: Long = 1_000L, private val maxMs: Long = MAX_MS) {
    private var next = initialMs
    fun reset() { next = initialMs }
    fun nextDelay(): Long = next.also { next = minOf(next * 2, maxMs) }

    companion object {
        const val MAX_MS = 30_000L
    }
}
