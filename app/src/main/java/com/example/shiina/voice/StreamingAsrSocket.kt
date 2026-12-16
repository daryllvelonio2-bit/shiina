package com.example.shiina.voice

import com.example.shiina.core.model.ModelError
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
 * Extracted verbatim from Mika `voice/StreamingAsr.kt` lines 31-100 (the
 * shared streaming-ASR OkHttp client, [AsrWebSocket] and [openAsrWebSocket];
 * only the `ModelError` import swaps to Shiina's existing
 * `com.example.shiina.core.model.ModelError`). The rest of that Mika file —
 * `AsrStream` (line 106) and `StreamingAsrSession` (line 154) — is adapted
 * voice-locally in `VendorAsrSession.kt` (`VendorAsrStream`/
 * `VendorAsrSession`, [VendorAsrCallbacks] in place of Mika's
 * `SpeechSession`/`SpeechEvent`/`SessionEvents` from `voice/SpeechSession.kt`,
 * which remains unported and unneeded here).
 *
 * 流式识别(豆包、自建 Fun-ASR、百炼)共用的一个 client,也就只有一个连接池。
 * 独立于对话模型的 client:不跟随重定向(凭据只发往填的那个地址),读不设超时(说话时可能很久没有结果),不自动重试。
 */
internal val streamingAsrHttp: OkHttpClient = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(0, TimeUnit.MILLISECONDS).followRedirects(false).followSslRedirects(false)
    .retryOnConnectionFailure(false).build()

/** 连好的识别 WebSocket:服务端消息进有界的 [incoming],连接断了就关上(异常断开时带着原因)。 */
internal class AsrWebSocket<T>(val incoming: Channel<T>, private val socket: WebSocket) {
    fun sendText(text: String) { if (!socket.send(text)) throw IOException("ASR send failed") }

    /** 发送队列积压超过 256 KiB(网络卡住了)就算失败,不无限攒音频。 */
    fun sendBinary(data: ByteArray) {
        if (socket.queueSize() > MAX_QUEUE || !socket.send(data.toByteString())) throw IOException("ASR send failed")
    }

    fun close() { socket.cancel(); incoming.cancel() }

    private companion object { const val MAX_QUEUE = 256 * 1024L }
}

/**
 * 连上就返回;握手失败时 401/403 报 [ModelError.Auth]、429 报 [ModelError.RateLimited],别的状态码(对方不是这种 WebSocket 服务)
 * 报 [ModelError.Server],根本没连上算网络错误;都不带服务端原话。
 * 收到的消息经 [fromText]/[fromBytes] 转成 [T](可以抛 IOException 拒收);单条超过 1 MiB([size] 量)或缓冲满了就断开。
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
                // 连上了、对方却不肯升级成 WebSocket(地址填成了 HTTPS 接口、路径不对、协议选错):报服务拒绝和状态码,
                // 别说成网络不通,用户才知道该去核对地址和协议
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
