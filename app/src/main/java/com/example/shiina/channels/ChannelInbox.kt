package com.example.shiina.channels

import com.example.shiina.core.run.ChannelCommands
import com.example.shiina.core.run.ChannelInput
import com.example.shiina.core.run.ChannelInputSink
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.Delivery
import kotlinx.serialization.Serializable

/**
 * P199 app-side: one journaled inbound message, shared by all four channels
 * (Shiina `PendingChannelMessage`). Persisted by each channel's journal store
 * under `filesDir/channels/<id>-inbox.json` until the gateway sink accepts
 * it and the channel acknowledges it — a crash between receive and task
 * start replays it instead of losing the owner's message.
 */
@Serializable
data class PendingChannelMessage(
    val messageId: String,
    val peer: ChannelPeer,
    val text: String,
    val replyToAskId: String? = null,
    /**
     * Only reply with [text] as a notice, start no task (image download
     * failed, unsupported message type). Cannot run a task missing its
     * attachments. (Shiina SerialName "imageFailure" legacy name kept via
     * field name only — no legacy files exist in Shiina.)
     */
    val noticeOnly: Boolean = false,
    /** Null = pre-image-marking journal record; treated as false on dispatch. */
    val requireMatchingAsk: Boolean? = null,
    /** Also send this notice before handing the task over (mixed attachments). */
    val alsoNotice: String? = null,
)

/**
 * P199 app-side: the shared inbound rules every channel walks (Shiina
 * `ChannelInbox`, verbatim semantics):
 * - While a task waits for an Input ask, a new message carries that ask id
 *   so the gateway treats it as the answer, not a new task.
 * - A bare stop command with no quote carries NO ask id, so it stops the
 *   whole thread instead of answering.
 * - Images arriving after the ask changed are acknowledged only, never
 *   delivered as that ask's answer (enforced by channels before journal).
 * - Unsupported messages (non-image attachments, or blank without images)
 *   get one notice reply and no task; mixed messages start the task for
 *   their images and add one notice for the rest.
 *
 * Channels call this only after confirming the sender is the bound owner
 * (or a group sender the group policy lets in) — everyone else is ignored
 * inside the channel, exactly like Shiina.
 */
class ChannelInbox(
    private val channelId: String,
    private val activeAsk: (String) -> Delivery.Ask?,
    private val reportNotice: suspend (ChannelPeer, Delivery.Notice) -> Unit,
) {
    /** The Input ask waiting on this thread; Confirm asks are not answers here. */
    fun inputAskId(threadId: String): String? =
        activeAsk(threadId)?.takeIf { it.kind == Delivery.Ask.Kind.Input }?.askId

    /** Ask id a plain-text message should carry. [quotesMessage] = user quoted a message. */
    fun textReplyTo(askId: String?, text: String, quotesMessage: Boolean): String? =
        askId.takeUnless { !quotesMessage && ChannelCommands.isStop(text) }

    /** Shiina cannot take this message: non-image attachments, or neither text nor images. */
    fun isUnsupported(text: String, hasImages: Boolean, otherAttachments: Boolean): Boolean =
        otherAttachments || (text.isBlank() && !hasImages)

    fun unsupportedText(): String =
        "I can't take that kind of message here (only text and images). Please resend as text or an image."

    /**
     * Multi-attachment channels (Discord/Slack): when the message carries
     * its own images, unsupported = false and [alsoNotice] carries the
     * notice for the other attachments; quoted images only count as
     * content when the message itself can start a task.
     */
    fun verdict(text: String, ownImages: Boolean, otherAttachments: Boolean, quotedImages: Boolean = false): Pair<Boolean, String?> =
        if (ownImages) false to if (otherAttachments) unsupportedText() else null
        else isUnsupported(text, hasImages = quotedImages, otherAttachments) to null

    suspend fun dispatch(
        pending: PendingChannelMessage,
        sink: ChannelInputSink,
        acknowledge: () -> Unit,
        requireMatchingAsk: Boolean = pending.requireMatchingAsk ?: false,
    ) {
        if (pending.noticeOnly) {
            val notice = Delivery.Notice(
                "$channelId:notice:${pending.peer.threadId}:${pending.messageId}",
                pending.peer.threadId,
                pending.text,
            )
            reportNotice(pending.peer, notice)
            acknowledge()
        } else {
            pending.alsoNotice?.let {
                reportNotice(pending.peer, Delivery.Notice(
                    "$channelId:notice:${pending.peer.threadId}:${pending.messageId}:attachments", pending.peer.threadId, it,
                ))
            }
            sink.receive(ChannelInput.Text(pending.peer, pending.messageId, pending.text, pending.replyToAskId, requireMatchingAsk))
        }
    }
}
