package com.example.shiina.voice

import com.example.shiina.core.model.ModelError
import com.example.shiina.core.net.NetProxy
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

/**
 * Extracted in Shiina `voice/StreamingAsr.kt` lines 31-100 (the
 * shared streaming-ASR OkHttp client, [AsrWebSocket] and [openAsrWebSocket];
 * only the `ModelError` import swaps to Shiina's existing
 * `com.example.shiina.core.model.ModelError`). The rest of that Shiina file —
 * `AsrStream` (line 106) and `StreamingAsrSession` (line 154) — is adapted
 * voice-locally in `VendorAsrSession.kt` (`VendorAsrStream`/
 * `VendorAsrSession`, [VendorAsrCallbacks] in place of Shiina's
 * `SpeechSession`/`SpeechEvent`/`SessionEvents` from `voice/SpeechSession.kt`,
 * which remains unported and unneeded here).
 *
 * Streaming recognition (Doubao, self-hosted Fun-ASR, Bailian) shares one client, and thus one connection pool.
 * A client independent of the chat model client: no redirect following (credentials go only to the entered address), no read timeout (a result may not arrive for a long time while speaking), no automatic retries.
 */
internal val streamingAsrHttp: OkHttpClient = NetProxy.shared.base().newBuilder().connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(0, TimeUnit.MILLISECONDS).followRedirects(false).followSslRedirects(false)
    .retryOnConnectionFailure(false).build()

/** Connected recognition WebSocket: server messages enter the bounded [incoming]; close when the connection drops (with the reason on abnormal disconnect). */
internal class AsrWebSocket<T>(val incoming: Channel<T>, private val socket: WebSocket) {
    fun sendText(text: String) { if (!socket.send(text)) throw IOException("ASR send failed") }

    /** Fail when the send queue backlog exceeds 256 KiB (network stuck) instead of buffering audio without limit. */
    fun sendBinary(data: ByteArray) {
        if (socket.queueSize() > MAX_QUEUE || !socket.send(data.toByteString())) throw IOException("ASR send failed")
    }

    fun close() { socket.cancel(); incoming.cancel() }

    private companion object { const val MAX_QUEUE = 256 * 1024L }
}

/**
 * Return once connected; on handshake failure report 401/403 as [ModelError.Auth] and 429 as [ModelError.RateLimited]; other status codes (the peer is not this kind of WebSocket service))
 * report [ModelError.Server]; never connecting counts as a network error; none carry the server's words.
 * Received messages are converted via [fromText]/[fromBytes] to [T] (may throw IOException to reject); disconnect when a single message exceeds 1 MiB (measured by [size]) or the buffer is full.
 */
internal suspend fun <T> openAsrWebSocket(
    client: OkHttpClient,
    request: Request,
    capacity: Int,
    fromText: (String) -> T,
    fromBytes: (ByteString) -> T,
    size: (T) -> Int,
): AsrWebSocket<T> {
    val ready = CompletableDeferred<Unit>()
    val messages = Channel<T>(capacity)
    val socket = client.newWebSocket(request, object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) { ready.complete(Unit) }
        override fun onMessage(webSocket: WebSocket, text: String) { offer(webSocket) { fromText(text) } }
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) { offer(webSocket) { fromBytes(bytes) } }
        private inline fun offer(webSocket: WebSocket, read: () -> T) {
            val message = try { read() } catch (e: IOException) { messages.close(e); webSocket.cancel(); return }
            if (size(message) > MAX_MESSAGE || messages.trySend(message).isFailure) {
                messages.close(IOException("ASR response buffer exceeded")); webSocket.cancel()
            }
        }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            messages.close(); webSocket.close(code, null)
        }
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { messages.close() }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val error = when (val code = response?.code) {
                401, 403 -> ModelError.Auth()
                429 -> ModelError.RateLimited(null)
                // Connected, but the peer refused to upgrade to WebSocket (address entered as an HTTPS endpoint, wrong path, wrong protocol): report service refusal and the status code,,
                // do not call it a network failure, so the user knows to check the address and protocol
                null -> ModelError.Network(t)
                else -> ModelError.Server(code)
            }
            response?.close()
            ready.completeExceptionally(error)
            messages.close(error)
        }
    })
    try { ready.await() } catch (e: Throwable) { socket.cancel(); messages.cancel(); throw e }
    return AsrWebSocket(messages, socket)
}

private const val MAX_MESSAGE = 1024 * 1024
