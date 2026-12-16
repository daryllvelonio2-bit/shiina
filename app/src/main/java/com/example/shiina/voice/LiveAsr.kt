package com.example.shiina.voice

import java.io.IOException
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Shiina `voice/LiveAsr.kt` (package swap only). Shiina's
 * `LiveSpeech`/`LiveAsrStream` session layer is adapted voice-locally in
 * `VendorAsrSession.kt` (`LiveVendorStream` + `VendorAsrSession` +
 * `VendorMicRecorder`, callbacks instead of `SpeechSession` events);
 * `SpeechSession`/`SpeechServiceTarget`/`SpeechEngineSpec` (Shiina
 * `voice/SpeechSession.kt`, `voice/SpeechServiceMic.kt`,
 * `voice/SpeechResolver.kt`) remain unported and unneeded here. Remaining
 * blocked-host: chat/capsule hold-to-talk wiring (`setup/VoiceInputController`
 * is SpeechRecognizer-only, no PCM-chunk API; `chat/ **` outside `voice/`).
 *
 * Streaming recognition over text control frames + binary PCM audio (self-hosted Fun-ASR, Bailian realtime recognition).
 * Providers differ only in [LiveAsrProtocol]: what to send at the start, what to send at the end, and how to read server messages; connection, upload, and waiting for the final result live in StreamingAsrSession (see the note about missing items above).
 */
internal interface LiveAsrProtocol {
    /** Text message sent first after connecting; after sending, wait for [LiveAsrUpdate.Started] before sending audio. */
    fun opening(): List<String>

    /** Text message sent after recording ends and the last audio packet is sent; then wait for [LiveAsrUpdate.Ended]. */
    fun closing(): List<String>

    /** Minimum milliseconds between audio packets; 0 means send as much as arrives (audio buffered before connecting catches up as fast as possible). */
    val packetGapMs: Long get() = 0

    /** Read one server message (binary messages are read as UTF-8 text). Throws [LiveAsrError] when the server reports an error. */
    fun read(message: String): LiveAsrUpdate
}

internal sealed interface LiveAsrUpdate {
    /** The server is ready to receive audio. */
    data object Started : LiveAsrUpdate

    /** Full text so far: [stable] is the settled sentences, [tail] is the sentence still changing. Each update fully replaces the previous one; it is not incremental. */
    data class Text(val stable: String, val tail: String) : LiveAsrUpdate

    /** Recognition finished; when [text] is null, use the full text of the last [Text]. */
    data class Ended(val text: String? = null) : LiveAsrUpdate

    /** Heartbeat, acknowledgements and the like; text unchanged. */
    data object None : LiveAsrUpdate
}

/** Error reported by the server: carries only the error code, not the server's words (which may echo credentials or what was said). [auth] means authentication, quota and the like; the UI directs the user to settings. */
internal class LiveAsrError(val code: String, val auth: Boolean = false) : IOException("ASR error $code")

internal interface LiveAsrSocket {
    /** Server message; close when the connection drops (with the reason on abnormal disconnect). */
    val incoming: ReceiveChannel<String>
    fun sendText(text: String)
    fun sendAudio(pcm: ByteArray)
    fun close()
}

/** Recognition connection over text control frames + binary audio; binary server messages are read as UTF-8 text. */
internal class LiveAsrTransport(private val client: OkHttpClient = streamingAsrHttp) {
    suspend fun connect(url: String, headers: Map<String, String> = emptyMap()): LiveAsrSocket {
        val request = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        val socket = openAsrWebSocket(client, request, 64, fromText = { it }, fromBytes = { it.utf8() }, size = String::length)
        return object : LiveAsrSocket {
            override val incoming = socket.incoming
            override fun sendText(text: String) = socket.sendText(text)
            override fun sendAudio(pcm: ByteArray) = socket.sendBinary(pcm)
            override fun close() = socket.close()
        }
    }
}

/**
 * Tell the service, while transcribing live, which language is spoken; [Auto] specifies nothing and lets the service decide. Stores [code] (also the language code used by Bailian's `language_hints`),
 * can only be extended. The self-hosted Fun-ASR service prompt uses Chinese language names ('transcribe speech into Chinese'), so there is also [funAsrName].
 * Whether the service can recognize a language depends on its model (Fun-ASR-Nano covers only Chinese, English, and Japanese; the multilingual version covers more).
 */
enum class AsrLanguage(val code: String, val funAsrName: String) {
    Auto("", ""),
    Chinese("zh", "Chinese"),
    English("en", "English"),
    Japanese("ja", "Japanese"),
    Cantonese("yue", "Cantonese"),
    Korean("ko", "Korean"),
    ;

    companion object {
        /** Anything unreadable or unknown counts as [Auto], so the whole choice does not break. */
        fun of(code: String?): AsrLanguage = entries.firstOrNull { it.code == code } ?: Auto
    }
}

/** Join text: insert a space when both sides are Latin letters or digits; Chinese attaches directly. */
internal fun joinAsr(parts: List<String>): String = parts.filter(String::isNotEmpty).fold("") { acc, s ->
    if (acc.isNotEmpty() && acc.last().isLetterOrDigit() && acc.last().code < 128 && s.first().isLetterOrDigit() && s.first().code < 128) "$acc $s" else acc + s
}

/**
 * Open only, without speaking: if it connects and the server replies 'started' (address, auth, and model all accepted), that counts as working; then send the closing message and disconnect.
 * Used by the settings page before saving; sends no audio and consumes no recognition time; does not wait for the server's closing reply to empty recognition (providers differ on how empty recognition ends).
 * On failure throws [LiveAsrError], ModelError (Shiina `core.model`), or IOException.
 */
internal suspend fun probeLiveAsr(protocol: LiveAsrProtocol, connect: suspend () -> LiveAsrSocket, timeoutMs: Long = 8_000) {
    withTimeout(timeoutMs) {
        val socket = connect()
        try {
            protocol.opening().forEach(socket::sendText)
            for (message in socket.incoming) {
                when (protocol.read(message)) {
                    LiveAsrUpdate.Started -> {
                        runCatching { protocol.closing().forEach(socket::sendText) }
                        return@withTimeout
                    }
                    is LiveAsrUpdate.Ended -> throw IOException("ASR ended before start")
                    else -> Unit
                }
            }
            throw IOException("ASR closed during probe")
        } finally { socket.close() }
    }
}
