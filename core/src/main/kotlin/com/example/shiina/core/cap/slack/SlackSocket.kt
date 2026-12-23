package com.example.shiina.core.cap.slack

import com.example.shiina.core.ShiinaJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.atomic.AtomicReference

/** IMP-182: a Slack block_actions press (first action only; Shiina sends exactly one row of buttons per message). */
data class SlackInteraction(
    val actionId: String,
    val value: String?,
    val userId: String,
    val channelId: String,
    val threadTs: String? = null,
    val messageTs: String? = null,
)

/**
 * Slack Socket Mode WebSocket client: offers DM messages to the inbox before acknowledging their envelopes.
 * When Slack sends `disconnect` (refresh, warning) or the server closes cleanly, [runSession] returns normally and the caller reconnects;
 * Only connection errors throw. [http] is caller-built: long-lived, no read timeout, ping on.
 */
class SlackSocket(
    private val http: OkHttpClient,
) {
    private val json = ShiinaJson.lenientKeys

    sealed interface Event {
        data object Connected : Event
        data class Message(val message: SlackMessage) : Event
        /** IMP-182: an interactive-component press (block_actions envelope). */
        data class Interaction(val interaction: SlackInteraction) : Event
    }

    /** [onEvent] records the received message before returning; slow handling is scheduled by the caller so acks are not delayed. Throwing skips the ack for Slack to retry. */
    suspend fun runSession(
        socketUrl: String,
        /** Also receive channel @bot events (app_mention); with the group toggle off, DMs only. */
        includeMentions: Boolean = false,
        onEvent: suspend (Event) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val frames = Channel<String>(Channel.UNLIMITED)
        val closed = CompletableDeferred<Throwable?>()
        val activeWs = AtomicReference<WebSocket?>(null)

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                activeWs.set(webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                frames.trySend(text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                frames.close()
                closed.complete(null)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                frames.close(t)
                closed.complete(t)
            }
        }

        val ws = http.newWebSocket(Request.Builder().url(socketUrl).build(), listener)
        activeWs.set(ws)

        try {
            for (raw in frames) {
                val obj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: continue
                val type = obj["type"]?.jsonPrimitive?.contentOrNull
                if (type == "events_api") {
                    messageOf(obj, includeMentions)?.let { onEvent(Event.Message(it)) }
                } else if (type == "block_actions") {
                    interactionOf(obj)?.let { onEvent(Event.Interaction(it)) }
                }
                val envelopeId = obj["envelope_id"]?.jsonPrimitive?.contentOrNull
                if (!envelopeId.isNullOrBlank()) {
                    val ack = buildJsonObject { put("envelope_id", envelopeId) }.toString()
                    ws.send(ack)
                }

                when (type) {
                    "hello" -> onEvent(Event.Connected)

                    "disconnect" -> {
                        val reason = obj["reason"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (reason == "link_disabled") {
                            throw SlackSocketDisabledException("Slack Socket Mode is disabled on this app")
                        }
                        ws.close(1000, "Disconnect: $reason")
                        break
                    }

                }
            }
            val err = if (closed.isCompleted) closed.await() else null
            if (err != null && err !is CancellationException) throw err
        } finally {
            activeWs.get()?.close(1000, "Session closed")
        }
    }

    /**
     * DM messages (message.im), plus channel @bot messages (app_mention) when [includeMentions].
     * Plain channel message events (from an extra user subscription to message.channels at most) are all rejected: the mentioned message already arrived as app_mention.
     */
    private fun messageOf(envelope: JsonObject, includeMentions: Boolean): SlackMessage? {
        val payload = envelope["payload"]?.let { it as? JsonObject } ?: envelope
        val event = payload["event"] as? JsonObject ?: return null
        val channelId = event["channel"]?.jsonPrimitive?.contentOrNull ?: return null
        val eventId = payload["event_id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val teamId = payload["team_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        return when {
            event["type"]?.jsonPrimitive?.contentOrNull == SLACK_MENTION ->
                if (includeMentions) slackMessageOf(json, event, channelId, eventId, teamId, type = SLACK_MENTION, channelType = SLACK_MENTION) else null
            event["channel_type"]?.jsonPrimitive?.contentOrNull == "im" -> slackImMessageOf(json, event, channelId, eventId, teamId)
            else -> null
        }
    }

    /** IMP-182: first block_actions action (buttons row) → interaction; null when malformed. */
    private fun interactionOf(envelope: JsonObject): SlackInteraction? {
        val payload = envelope["payload"]?.let { it as? JsonObject } ?: return null
        val actions = payload["actions"] as? JsonArray ?: return null
        val action = actions.firstOrNull() as? JsonObject ?: return null
        val channel = (payload["channel"] as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull ?: return null
        val userId = (payload["user"] as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull ?: return null
        val message = payload["message"] as? JsonObject
        val threadTs = (payload["message.ts"]?.jsonPrimitive?.contentOrNull)
            ?: (message?.get("thread_ts")?.jsonPrimitive?.contentOrNull)
            ?: message?.get("ts")?.jsonPrimitive?.contentOrNull
        return SlackInteraction(
            actionId = action["action_id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            value = action["value"]?.jsonPrimitive?.contentOrNull,
            userId = userId,
            channelId = channel,
            threadTs = threadTs,
            messageTs = message?.get("ts")?.jsonPrimitive?.contentOrNull,
        )
    }
}
