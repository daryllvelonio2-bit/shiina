package com.example.shiina.voice

import java.net.URI
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Protocol of the self-hosted Fun-ASR realtime service (the `serve_realtime_ws.py` in the Fun-ASR repo)::
 * Send text `START` to begin recognition (replies `{"event":"started"}`), then stream 16 kHz mono PCM16 binary frames;;
 * the server replies about every half second with the full text so far `{"sentences":[{"text",...}],"partial":"...","is_final":false}`, `{"sentences":[{"text",...}],"partial":"...","is_final":false}`,
 * each reply fully replaces the previous one (`sentences` are the settled sentences, `partial` is the sentence still changing););
 * Send text `STOP` to finish: first reply with the final result where `is_final` is true, then reply `{"event":"stopped"}`.
 * To specify the recognition language, first send `LANGUAGE:<language name in Chinese>` (server replies `language_set`), then send `START`; the language confirmation reply comes before the 'started' reply.
 * For a long stretch of speech (no pause in between, the VAD has not split sentences yet), the server only decodes the most recent 15 seconds (`--partial-window-sec`) for `partial`, `partial`,
 * so earlier words fall out of `partial` and only enter `sentences` once the stretch ends. When the window slides forward
 * (`partial_start_ms` (`partial_start_ms` grows and `sentences` is unchanged), stitch the successive `partial` values into the full text so far here ([PartialStitch]):([PartialStitch]):
 * treat the retained words as settled and append them after the sentences; drop them once the server puts this stretch into `sentences` (or gives the final result). The final result always comes from the server.
 * Each press-and-talk uses a new connection; connections are not reused.
 *
 * This message set is not limited to Fun-ASR models: other models (such as Qwen3-ASR) can sit behind a service speaking this protocol and use the same field here; no distinction is made.
 */
internal class FunAsrProtocol(private val language: AsrLanguage = AsrLanguage.Auto) : LiveAsrProtocol {
    private var final: String? = null
    private var lockedCount = 0
    /** Text of the current stretch (not yet put into `sentences`) so far. */
    private val stitch = PartialStitch()

    override fun opening() = listOfNotNull(language.takeIf { it != AsrLanguage.Auto }?.let { "LANGUAGE:${it.funAsrName}" }, "START")
    override fun closing() = listOf("STOP")

    override fun read(message: String): LiveAsrUpdate {
        val root = Json.parseToJsonElement(message).jsonObject
        when (root["event"]?.jsonPrimitive?.contentOrNull) {
            "started" -> return LiveAsrUpdate.Started
            // If no audio was sent, the server gives no final result and replies stopped directly: treat as not heard
            "stopped" -> return LiveAsrUpdate.Ended(final ?: "")
            null -> Unit
            else -> return LiveAsrUpdate.None // hotwords_sethotwords_set, language_set and other confirmations
        }
        val sentences = (root["sentences"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull?.trim() }
        val stable = joinAsr(sentences)
        if (root["is_final"]?.jsonPrimitive?.booleanOrNull == true) {
            final = stable
            return LiveAsrUpdate.Text(stable, "")
        }
        val partial = root["partial"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (sentences.size != lockedCount) {
            // This stretch is already fully in sentences: the retained words are carried by it; the next partial is a new stretch and does not align with this one
            lockedCount = sentences.size
            stitch.reset()
        }
        stitch.feed(
            partial,
            root["partial_start_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull(),
            root["duration_ms"]?.jsonPrimitive?.contentOrNull?.toLongOrNull(),
        )
        return LiveAsrUpdate.Text(joinAsr(listOf(stable, stitch.carried)), if (partial.isEmpty()) "" else stitch.tail)
    }

    companion object {
        /** Deployment of the self-hosted service (the Fun-ASR-Nano realtime service, Qwen3-ASR + vLLM) is documented here; the settings page 'Deployment notes' opens it. */
        const val DEPLOY_GUIDE = "https://github.com/daryllvelonio2-bit/shiina#readme"

        /** Default server port. */
        const val DEFAULT_PORT = 10095

        /** Cards and diagnostics show only host and port, not path or parameters. */
        fun hostOf(url: String): String = runCatching { URI(url).let { u -> u.host + if (u.port > 0) ":${u.port}" else "" } }.getOrDefault(url)

        /**
         * Normalize the user-entered service address to a ws(s) address: a missing scheme defaults to ws, http(s) becomes ws(s), a missing port gets [DEFAULT_PORT]; [DEFAULT_PORT];
         * Return null if it is not a valid address (no host, wrong scheme, credentials included).
         */
        fun normalize(input: String): String? {
            val raw = input.trim()
            if (raw.isEmpty() || raw.any(Char::isWhitespace)) return null
            val withScheme = if ("://" in raw) raw else "ws://$raw"
            val uri = runCatching { URI(withScheme) }.getOrNull() ?: return null
            val scheme = when (uri.scheme?.lowercase()) {
                "ws", "http" -> "ws"
                "wss", "https" -> "wss"
                else -> return null
            }
            val host = uri.host ?: return null
            if (uri.userInfo != null) return null
            val port = if (uri.port > 0) uri.port else if (scheme == "ws" && "://" !in raw) DEFAULT_PORT else -1
            val hostPart = if (':' in host && !host.startsWith("[")) "[$host]" else host
            val path = uri.rawPath.orEmpty().trimEnd('/')
            val query = uri.rawQuery?.let { "?$it" }.orEmpty()
            return "$scheme://$hostPart${if (port > 0) ":$port" else ""}$path$query"
        }
    }
}
