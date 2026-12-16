package com.example.shiina.voice

import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.channels.ReceiveChannel
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Extracted verbatim from Mika `voice/DoubaoSpeech.kt` lines 18-54
 * ([DoubaoSocket] + [DoubaoTransport]; package swap only). The rest of that
 * Mika file — `StreamingRecorder` (line 14), `DoubaoSpeech` (line 57) and
 * `DoubaoStream` (line 66) — is adapted voice-locally in
 * `VendorAsrSession.kt` (`StreamingPcmRecorder`/`VendorMicRecorder`
 * feeding `ReceiveChannel<ShortArray>` chunks + `DoubaoVendorStream` on
 * `VendorAsrSession`); Mika's `SpeechSession` layer remains unported and
 * unneeded here, and Shiina's `setup/VoiceInputController` stays
 * SpeechRecognizer-only (the PCM recorder lives in `voice/`).
 */
internal interface DoubaoSocket {
    val incoming: ReceiveChannel<ByteArray>
    fun send(packet: ByteArray)
    fun close()
}

/** Speech-only connection: Ark/provider headers, keys and retry policies are not reused; binary frames only. */
internal class DoubaoTransport(
    private val client: OkHttpClient = streamingAsrHttp,
    private val endpoint: String = DoubaoProtocol.ENDPOINT,
) {
    suspend fun connect(credentials: DoubaoCredentials, resource: String): DoubaoSocket {
        require(credentials.valid && resource in DoubaoProtocol.resources)
        val request = Request.Builder().url(endpoint)
            .header("X-Api-Resource-Id", resource)
            .header("X-Api-Request-Id", UUID.randomUUID().toString())
            .header("X-Api-Connect-Id", UUID.randomUUID().toString())
            .apply {
                if (credentials.apiKey.isNotBlank()) header("X-Api-Key", credentials.apiKey)
                else {
                    header("X-Api-App-Key", credentials.appId)
                    header("X-Api-Access-Key", credentials.accessKey)
                }
            }.build()
        val socket = openAsrWebSocket(
            client, request, 32,
            fromText = { throw IOException("Expected binary ASR response") },
            fromBytes = { it.toByteArray() },
            size = ByteArray::size,
        )
        return object : DoubaoSocket {
            override val incoming = socket.incoming
            override fun send(packet: ByteArray) = socket.sendBinary(packet)
            override fun close() = socket.close()
        }
    }
}
