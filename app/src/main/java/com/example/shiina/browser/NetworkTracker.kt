package com.example.shiina.browser

import com.example.shiina.diagnostics.DiagLog

import android.util.Log
import com.example.shiina.core.cap.web.CapturedResponse
import com.example.shiina.core.cap.web.NetworkLedger
import com.example.shiina.core.cap.web.cdp.CdpSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * P131 — one tab's network record (Shiina's app-side
 * `cap/web/cdp/NetworkTracker.kt`, Apache-2.0): on first use it subscribes
 * to the tab session's `Network.*` events and feeds core's pure
 * [NetworkLedger], after `Network.enable`. Session death or explicit
 * [close] stops it; the next use rebuilds it on the new session.
 *
 * Shiina subset vs Shiina: no settle/await-quiet consumer exists in the
 * WebView port, so this keeps only [list]/[get] (the `web_captures` /
 * `web_capture` tools), [markAction] (called at navigate/evaluate/hover/
 * drag entry points, so `sinceLastAction` boundaries are those) and
 * [awaitIdle] (the `NETWORK_IDLE` wait). Rendering-process response-body
 * buffering is capped exactly like Shiina's (single body = ledger cap,
 * total = ledger total × 2).
 */
internal class NetworkTracker(
    private val session: CdpSession,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val ledger = NetworkLedger()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val bodyLock = Mutex()
    @Volatile var enabled: Boolean = false
        private set

    /** Subscribe first, then enable: the event flow does not replay. False when the session/enable failed. */
    suspend fun start(): Boolean {
        if (enabled) return alive
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            session.events.collect { e ->
                if (e.method.startsWith(NETWORK)) synchronized(ledger) { ledger.onEvent(e.method, e.params, clock(), e.sessionId) }
            }
        }
        scope.launch { session.closed.first { it }; close() }
        enabled = try {
            session.send(
                "Network.enable",
                buildJsonObject {
                    put("maxResourceBufferSize", ledger.maxBodyBytes)
                    put("maxTotalBufferSize", ledger.maxTotalBodyBytes * 2)
                },
                timeoutMs = CALL_TIMEOUT_MS,
            )
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DiagLog.warn(TAG, "Network.enable failed: ${e.message}")
            false
        }
        if (!enabled) scope.cancel()
        return enabled
    }

    val alive: Boolean get() = enabled && !session.closed.value

    /** Action boundary: requests after this count as "since last action". */
    fun markAction() = synchronized(ledger) { ledger.markAction() }

    fun idle(): Boolean = synchronized(ledger) { ledger.isIdle(clock()) }

    /** Wait until idle (no in-flight counted requests, quiet for [NetworkLedger.quietMs]), at most [capMs]. */
    suspend fun awaitIdle(capMs: Long): Boolean {
        val deadline = clock() + capMs.coerceAtLeast(0)
        while (true) {
            if (!alive || idle()) return alive && idle()
            if (clock() >= deadline) return false
            delay(POLL_MS)
        }
    }

    fun list(urlContains: String?, method: String?, sinceLastAction: Boolean): List<CapturedResponse> =
        synchronized(ledger) { ledger.list(urlContains, method, sinceLastAction) }

    /** One response; fetches the body via `Network.getResponseBody` when the ledger says one is fetchable (failure just returns it bodiless). */
    suspend fun get(id: String): CapturedResponse? = bodyLock.withLock {
        val fetch = synchronized(ledger) { ledger.bodyToFetch(id) }
        if (fetch != null && alive) {
            try {
                val r = session.send(
                    "Network.getResponseBody",
                    buildJsonObject { put("requestId", fetch.requestId) },
                    fetch.sessionId,
                    CALL_TIMEOUT_MS,
                )
                val body = (r["body"] as? JsonPrimitive)?.content
                val b64 = (r["base64Encoded"] as? JsonPrimitive)?.boolean == true
                if (body != null) synchronized(ledger) { ledger.putBody(id, body, b64) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.i(TAG, "getResponseBody $id failed: ${e.message}")
            }
        }
        synchronized(ledger) { ledger.get(id) }
    }

    fun close() {
        if (!scope.isActive) return
        val s = session
        if (enabled && !s.closed.value) {
            CoroutineScope(Dispatchers.IO).launch { runCatching { s.send("Network.disable", timeoutMs = CALL_TIMEOUT_MS) } }
        }
        enabled = false
        scope.cancel()
    }

    private companion object {
        const val TAG = "ShiinaNetTrack"
        const val NETWORK = "Network."
        const val CALL_TIMEOUT_MS = 5_000L
        const val POLL_MS = 100L
    }
}
