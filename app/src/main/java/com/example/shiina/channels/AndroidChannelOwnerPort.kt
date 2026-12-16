package com.example.shiina.channels

import android.content.Context
import com.example.shiina.core.cap.channel.ChannelOwnerPort
import com.example.shiina.core.cap.channel.ChannelOwnerResult
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.Delivery
import com.example.shiina.core.run.DeliveryState
import com.example.shiina.core.run.Outbox
import com.example.shiina.diagnostics.DiagLog
import java.security.MessageDigest

/**
 * P199 app-side [ChannelOwnerPort] (Shiina `AndroidChannelOwnerPort`
 * semantics, adapted to [ShiinaChannels] + durable [Outbox]):
 * - Construction snapshots owner targets (most-recently-active first);
 *   the first snapshot target is the default when the model names none.
 * - At send time targets are re-read: a binding changed/paused mid-run
 *   reports Unavailable and sends nothing.
 * - Delivery goes through [Outbox] with a stable per-run id: the same
 *   (runKey, channel, text) is delivered at most once across process
 *   restarts; Uncertain is reported honestly and never auto-resent.
 * - Outcome status only is mirrored to DiagLog + the editor's
 *   last-send row — message text never enters the log.
 */
class AndroidChannelOwnerPort(
    context: Context,
    private val runKey: String,
    private val outbox: Outbox = ShiinaChannelsOutbox.of(context),
) : ChannelOwnerPort {

    private val appContext = context.applicationContext

    private val expected: List<ChannelPeer> = ShiinaChannels.ownerTargets(appContext)

    override fun channels(): List<String> = expected.map { it.channelId }

    override suspend fun send(text: String, channel: String?): ChannelOwnerResult {
        val peer = if (channel == null) expected.firstOrNull() else expected.firstOrNull { it.channelId == channel }
        if (peer == null) {
            return ChannelOwnerResult(
                ChannelOwnerResult.Status.Unavailable,
                if (channel == null) {
                    "No messaging chat is bound to the owner; nothing was sent."
                } else {
                    "The owner has no bound $channel chat; nothing was sent. Bound: ${channels().joinToString().ifEmpty { "none" }}."
                },
            )
        }
        val sink = ShiinaChannels.channelFor(appContext, peer.channelId)
        if (sink == null || peer !in ShiinaChannels.ownerTargets(appContext)) {
            return ChannelOwnerResult(
                ChannelOwnerResult.Status.Unavailable,
                "The ${peer.channelId} binding changed or was paused during this run; nothing was sent.",
            )
        }
        val id = "owner-send:$runKey:${sha256(peer.channelId + peer.threadId + text)}"
        val record = outbox.deliver(sink, peer, Delivery.Result(id, peer.threadId, text))
        val result = when (record.state) {
            DeliveryState.Delivered -> ChannelOwnerResult(ChannelOwnerResult.Status.Delivered, "Sent via ${peer.channelId}.")
            DeliveryState.Uncertain -> ChannelOwnerResult(
                ChannelOwnerResult.Status.Uncertain,
                "The message was handed to ${peer.channelId} but delivery was not confirmed; it was not resent.",
            )
            else -> ChannelOwnerResult(ChannelOwnerResult.Status.Failed, "The ${peer.channelId} channel did not accept the message.")
        }
        DiagLog.record("channel_send_owner", "${peer.channelId} ${result.status.name.lowercase()}")
        stampEditorRow(peer.channelId, result)
        return result
    }

    private fun stampEditorRow(channelId: String, result: ChannelOwnerResult) {
        runCatching {
            val config = ChannelStore.load(appContext, channelId) ?: return
            ChannelStore.save(
                appContext,
                config.copy(
                    lastSendAtMs = System.currentTimeMillis(),
                    lastSendResult = result.message ?: result.status.name.lowercase(),
                ),
            )
        }
    }

    private fun sha256(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(16)
}

/** The one durable outbox: `filesDir/channels/outbox.json`. */
object ShiinaChannelsOutbox {
    @Volatile private var instance: Outbox? = null

    fun of(context: Context): Outbox =
        instance ?: synchronized(this) {
            instance ?: Outbox(
                FileOutboxStore(
                    java.io.File(
                        java.io.File(context.applicationContext.filesDir, "channels"),
                        "outbox.json",
                    ),
                ),
            ).also { instance = it }
        }
}
