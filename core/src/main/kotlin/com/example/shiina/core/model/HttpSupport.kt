package com.example.shiina.core.model

import com.example.shiina.core.net.NetProxy
import com.example.shiina.core.net.ProxyFailure
import com.example.shiina.core.net.readBoundedErrorString
import com.example.shiina.core.net.readBoundedString
import com.example.shiina.core.run.trace.TraceCall
import com.example.shiina.core.model.usage.ModelHttpAttempts
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class RawResponse(val status: Int, val retryAfter: String?, val body: String, private val onPacket: ((String) -> Unit)? = null) {
    /** Some chat endpoints send a buffered SSE body even when streaming was not requested. */
    fun replay(events: List<String>, accept: (String) -> Unit) {
        for (event in events) {
            onPacket?.invoke(event)
            accept(event)
        }
    }
}

/** HTTP execution (enqueue + coroutine cancellation) and Retry-After parsing shared by all adapters. */
internal object HttpSupport {
    suspend fun execute(http: OkHttpClient, req: Request): RawResponse =
        answered(http) { observe(req) { attempt -> executeRaw(http, req, attempt) } }.also(::requireProxyAccepted)

    /**
     * Run one attempt under the silence ceiling: a provider, or a path to it, can accept a request and then answer nothing at all.
     * The socket read timeout is meant to cover exactly that window, but it is a deadline on a single socket read and does not survive every
     * transport -- seen live: the app's only HTTP/2 connection reader parked in `Http2Reader.nextFrame` over a dead mobile path, no exception
     * for many minutes, the turn left behind an endless "Thinking" bubble. [ReceivedBytes] counts what this attempt got back; when nothing has
     * come back for the whole ceiling the call is cancelled and reported exactly like a socket read timeout ([ModelError.Network]), so retry,
     * key rotation and failover still engage and the caller has an error to show instead of a call that never ends.
     * The ceiling is [SseStallWatch.KEEP_ALIVE_PATIENCE] read timeouts, the same patience the mid-stream watch uses and for the same reason:
     * the first read timeout is what the socket itself already enforces, the second is room for a provider that is slow to say anything at all.
     * A read timeout of 0 (unset) turns the ceiling off, as it does for [SseStallWatch], and an attempt that keeps receiving anything at all --
     * keep-alive comments included -- is never cut here.
     */
    private suspend fun <T : Any> answered(http: OkHttpClient, block: suspend () -> T): T {
        val limitMs = http.readTimeoutMillis.toLong() * SseStallWatch.KEEP_ALIVE_PATIENCE
        if (limitMs <= 0) return block()
        val bytes = ReceivedBytes()
        return untilAnswered(limitMs, { bytes.seen }) { withContext(bytes) { block() } }
            ?: throw ModelError.Network(
                SocketTimeoutException("no bytes received for ${limitMs / 1000} s (read timeout ${http.readTimeoutMillis / 1000} s)"),
            )
    }

    /** HTTP 407 can only be a proxy along the way asking for credentials (or rejecting the ones given), never the provider's reply. */
    private fun requireProxyAccepted(raw: RawResponse) {
        if (raw.status == 407) throw ModelError.Proxy(ProxyFailure.AuthFailed)
    }

    /** Connect failure: when a proxy was in play and the failure is on the proxy leg, say so; otherwise it is a plain network failure. */
    fun networkError(http: OkHttpClient, req: Request, e: IOException): ModelError =
        NetProxy.failure(http, req.url, e)?.let { ModelError.Proxy(it, e) } ?: ModelError.Network(e)

    private suspend inline fun observe(req: Request, send: (TraceCall.Attempt?) -> RawResponse): RawResponse {
        val wire = req.tag(InferenceRequest::class.java) ?: return send(null)
        val call = currentCoroutineContext()[TraceCall] ?: return send(null)
        val attempt = call.sending(wire) ?: return send(null)
        val response = send(attempt)
        if (response.status !in 200..299) {
            call.finishError(response.body)
        } else if (response.body.isNotEmpty()) {
            attempt.packet(response.body)
            return response.copy(onPacket = attempt::packet)
        }
        return response
    }

    /** Record one request (inference requests count toward [ModelHttpAttempts]); reports back when someone is waiting on progress ([ModelProgress]), and also on receiving a reply and on every block of body bytes. */
    private suspend fun countAttempt(req: Request): ModelProgress? {
        if (req.tag(InferenceRequest::class.java) != null) {
            currentCoroutineContext()[ModelHttpAttempts]?.start()
        }
        return currentCoroutineContext()[ModelProgress]?.also { it.tick() }
    }

    /**
     * Record progress ([ModelProgress]) for every block of response-body bytes read: still moving even when a non-streamed body or a stream line arrives slowly
     * (OkHttp's read timeout is per read, so bytes keep arriving and we keep waiting; this must match). Each call has its own counter, thread-safe to increment; returns as-is when nobody waits on progress.
     */
    private fun ResponseBody.counted(progress: ModelProgress?, bytes: ReceivedBytes?): ResponseBody {
        if (progress == null && bytes == null) return this
        val inner = this
        val source = object : ForwardingSource(inner.source()) {
            override fun read(sink: Buffer, byteCount: Long): Long = super.read(sink, byteCount).also {
                if (it > 0) {
                    progress?.tick()
                    bytes?.tick()
                }
            }
        }.buffer()
        return object : ResponseBody() {
            override fun contentType(): MediaType? = inner.contentType()
            override fun contentLength(): Long = inner.contentLength()
            override fun source(): BufferedSource = source
        }
    }

    private suspend fun executeRaw(http: OkHttpClient, req: Request, attempt: TraceCall.Attempt?): RawResponse {
        val progress = countAttempt(req)
        val bytes = currentCoroutineContext()[ReceivedBytes]
        return suspendCancellableCoroutine { cont ->
            val call = http.newCall(req)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(networkError(http, req, e))
                }

                override fun onResponse(call: Call, response: Response) {
                    progress?.tick()
                    bytes?.tick()
                    response.use {
                        attempt?.httpStatus(it.code)
                        try {
                            val body = it.body?.counted(progress, bytes)
                            val raw = if (it.code in 200..299) {
                                body.readBoundedString()
                                    ?: throw ModelError.BadResponse("Response body too large")
                            } else {
                                body.readBoundedErrorString()
                            }
                            val response = RawResponse(it.code, it.header("retry-after"), raw)
                            if (cont.isActive) cont.resume(response)
                        } catch (e: IOException) {
                            if (cont.isActive) cont.resumeWithException(ModelError.Network(e))
                        } catch (e: ModelError) {
                            if (cont.isActive) cont.resumeWithException(e)
                        }
                    }
                }
            })
        }
    }

    /**
     * SSE is delivered per event; cancelling the coroutine also cancels the HTTP request. [onEvent] returning true means the protocol layer reached
     * its terminal state (e.g. OpenAI's [DONE], Anthropic's message_stop), so the read loop ends and closes the connection --
     * some servers never close the stream after the terminal event (through a tunnel, generation finishes but the stream hangs silently until the read timeout),
     * so waiting for EOF would hang. Callers still judge from their own protocol whether the stream ended properly; an improper end is [ModelError.StreamCut].
     * A successful response with no events at all that is not in event-stream format (e.g. the endpoint points at a web page) is [ModelError.BadResponse] (a configuration problem, no retry);
     * a successful response with no body is a stream problem ([ModelError.BadResponse.inStream], retried like [ModelError.StreamCut]).
     * The read timeout here counts data: when only keep-alive lines arrive (comments, blank lines, event / id / retry, events with blank data), wait at most one more read timeout;
     * see [SseStallWatch].
     */
    suspend fun stream(http: OkHttpClient, req: Request, onEvent: (String) -> Boolean): RawResponse =
        answered(http) { observe(req) { attempt -> streamRaw(http, req, attempt, onEvent) } }.also(::requireProxyAccepted)

    private suspend fun streamRaw(http: OkHttpClient, req: Request, attempt: TraceCall.Attempt?, onEvent: (String) -> Boolean): RawResponse {
        val progress = countAttempt(req)
        val bytes = currentCoroutineContext()[ReceivedBytes]
        return suspendCancellableCoroutine { cont ->
            val call = http.newCall(req)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(networkError(http, req, e))
                }

                override fun onResponse(call: Call, response: Response) {
                    progress?.tick()
                    bytes?.tick()
                    response.use {
                        attempt?.httpStatus(it.code)
                        try {
                            if (it.code !in 200..299) {
                                val error = RawResponse(it.code, it.header("retry-after"), it.body?.counted(progress, bytes).readBoundedErrorString())
                                if (cont.isActive) cont.resume(error)
                                return
                            }
                            if (it.header("Content-Type")?.contains("application/json", ignoreCase = true) == true) {
                                val body = it.body?.counted(progress, bytes).readBoundedString()
                                    ?: throw ModelError.BadResponse("Response body too large")
                                if (cont.isActive) cont.resume(RawResponse(it.code, it.header("retry-after"), body))
                                return
                            }
                            val source = it.body?.counted(progress, bytes)?.source() ?: throw ModelError.BadResponse("Streamed response has no body", inStream = true)
                            val framer = SseFramer()
                            // The socket read timeout only watches bytes; a gateway waiting on upstream sends SSE comments or empty data events as keep-alive, and the timeout never fires while bytes keep coming
                            val stall = SseStallWatch(http.readTimeoutMillis.toLong())
                            var events = 0
                            /** Dispatch one event; returning true means the protocol layer reached its terminal state (e.g. [DONE]), so the read loop ends without waiting for the connection to close. */
                            fun dispatch(event: String?): Boolean {
                                if (event == null) return false
                                events++
                                attempt?.packet(event)
                                return onEvent(event)
                            }
                            while (cont.isActive) {
                                val line = try {
                                    readBoundedLine(source, MAX_SSE_LINE_BYTES)
                                } catch (e: ModelError.BadResponse) {
                                    throw e
                                } ?: break
                                // Only data lines with content count as data; blank data events are keep-alive, like comment lines, used only to gauge stalls
                                if (SseFramer.carriesData(line)) stall.onData() else stall.stalled()?.let { throw it }
                                if (dispatch(framer.feed(line))) break
                                if (events > MAX_SSE_EVENTS) {
                                    throw ModelError.BadResponse("SSE event count exceeded", inStream = true)
                                }
                            }
                            if (cont.isActive) {
                                dispatch(framer.flush())
                                val eventStream = it.header("Content-Type")?.contains("event-stream", ignoreCase = true) == true
                                if (events == 0 && !eventStream) throw ModelError.BadResponse("Response is not streamed content (Content-Type: ${it.header("Content-Type").orEmpty()})")
                                cont.resume(RawResponse(it.code, it.header("retry-after"), ""))
                            }
                        } catch (e: Exception) {
                            if (cont.isActive) cont.resumeWithException(if (e is IOException) ModelError.Network(e) else e)
                        }
                    }
                }
            })
        }
    }

    /** Same bounded line read for the local NDJSON transport, which is not SSE-framed. */
    internal fun readBoundedLineForLocal(source: BufferedSource, maxBytes: Long): String? =
        readBoundedLine(source, maxBytes)

    /** Read one line without buffering past [maxBytes]; an over-long line is a stream error, never a silent truncation. */
    private fun readBoundedLine(source: BufferedSource, maxBytes: Long): String? {
        val buffer = Buffer()
        var total = 0L
        while (true) {
            val index = source.indexOf(10.toByte())
            if (index >= 0L) {
                if (total + index > maxBytes) throw ModelError.BadResponse("SSE line too large", inStream = true)
                source.read(buffer, index)
                source.readByte()
                // Strip trailing CR like readUtf8Line.
                val text = buffer.readUtf8()
                return text.removeSuffix("\r")
            }
            val available = source.buffer().size
            if (available == 0L) {
                if (total == 0L) return null
                return buffer.readUtf8()
            }
            if (total + available > maxBytes + 1) throw ModelError.BadResponse("SSE line too large", inStream = true)
            total += source.read(buffer, available)
            if (buffer.size > maxBytes + 1) throw ModelError.BadResponse("SSE line too large", inStream = true)
        }
    }

    private val RETRY_AFTER_BODY = Regex("""(?:try again in|retry after|wait|retry in)\s+(\d+(?:\.\d+)?)\s*(?:s|sec|second)""", RegexOption.IGNORE_CASE)

    const val MAX_RETRY_AFTER_MS = 120_000L
    const val MAX_SSE_LINE_BYTES = 8L * 1024 * 1024
    const val MAX_SSE_EVENTS = 100_000

    fun retryAfterMs(header: String?, body: String? = null): Long? {
        header?.trim()?.toDoubleOrNull()?.let { return clampedRetryAfter(it) }
        if (body != null) {
            RETRY_AFTER_BODY.find(body)?.groupValues?.get(1)?.toDoubleOrNull()?.let { return clampedRetryAfter(it) }
        }
        return null
    }

    private fun clampedRetryAfter(seconds: Double): Long? {
        if (!seconds.isFinite() || seconds < 0) return null
        return (seconds * 1000).toLong().coerceIn(0L, MAX_RETRY_AFTER_MS)
    }
}

/**
 * Bytes received on the current attempt, ticked where the shared [ModelProgress] is ticked (a reply arriving, every block of body bytes read),
 * so `HttpSupport.answered` can tell an attempt that is still being answered from one that has been given nothing at all.
 * Deliberately not the shared [ModelProgress] element: that one counts a whole chain of retries and failovers in the caller's coroutine, and
 * nesting a second one would hide those ticks from an outer owner (a mini-app host call); this counter belongs to one attempt and is read only
 * by that attempt's silence ceiling. Ticked from OkHttp's own threads, so it counts atomically.
 */
private class ReceivedBytes : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ReceivedBytes>

    private val count = AtomicLong()
    val seen: Long get() = count.get()

    fun tick() {
        count.incrementAndGet()
    }
}
