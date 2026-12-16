package com.example.shiina.core.model

import java.net.SocketTimeoutException

/**
 * The read timeout for streamed replies counts data, covering a stall the socket read timeout cannot see (see [HttpSupport.stream]).
 * The socket read timeout only watches whether bytes arrive: a server (or a gateway along the way) waiting on upstream sends SSE comment keep-alives on a timer, bytes keep coming, and it never fires.
 * Here the time of the most recent content-bearing `data:` line is recorded; when later lines arrive (comments, blank lines, event / id / retry, blank-data events) it is compared,
 * and past [limitMs] the same exception as a socket read timeout is reported for the caller to handle as a network timeout (retry, fail over).
 * [limitMs] is twice the read timeout, not once: gateways also keep-alive while the model thinks (OpenRouter's comments exist so clients do not time out),
 * so long-thinking reasoning models through such gateways must not be cut. A read timeout of 0 (unset) makes [limitMs] 0 too, and nothing is checked.
 * Pure logic: times come from [now] (monotonic, milliseconds), replaced by fixed values in tests.
 */
internal class SseStallWatch(
    readTimeoutMs: Long,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val limitMs = readTimeoutMs * KEEP_ALIVE_PATIENCE
    private val readTimeoutSec = readTimeoutMs / 1000
    private var lastDataAt = now()

    /** Call after reading a content-bearing `data:` line. */
    fun onData() {
        lastDataAt = now()
    }

    /** Call after reading a non-data line: returns the exception to throw when more than [limitMs] has passed since the last data line, otherwise null. */
    fun stalled(): SocketTimeoutException? {
        if (limitMs <= 0) return null
        val withoutDataMs = now() - lastDataAt
        if (withoutDataMs < limitMs) return null
        return SocketTimeoutException(
            "no SSE data for ${withoutDataMs / 1000} s (read timeout ${readTimeoutSec} s, keep-alive lines only)",
        )
    }

    internal companion object {
        /**
         * How far keep-alive lines may stretch the wait, as a multiple of the read timeout.
         * Gateways keep-alive while the model thinks (see the class comment), and the same patience covers a call that has said nothing at
         * all yet (see `HttpSupport.answered`), so long-thinking reasoning models are never cut by either watch.
         */
        const val KEEP_ALIVE_PATIENCE = 2L
    }
}
