package com.example.shiina.core.run

import com.example.shiina.core.action.ConfirmChoice
import kotlinx.serialization.Serializable

/**
 * One side of a channel. Private chat: [peerId] is the other party, [threadId] is this conversation.
 * A turn where someone @ Shiina in a group chat: [group] is the group (channel) id, replies go there; [peerId] is the speaker; [threadId] is split by "group + speaker",
 * so each person's task, question, and stop live in their own conversation; another person's message cannot be answered, stopped, or cancelled by someone else. In private chat [group] is null.
 */
@Serializable
data class ChannelPeer(
    val channelId: String,
    val peerId: String,
    val threadId: String,
    val group: String? = null,
    /**
     * The reply position determined when a group message triggers a task: a Slack message's ts or a Discord original message id. It belongs only to this one reply, not to "who the other party is":
     * a place stored long-term for repeated future use (scheduled plans, etc.) goes in [withoutReplyReference], otherwise every later reply lands under that original message.
     */
    val replyReference: String? = null,
) {
    /** Only "who the other party is, in which conversation": used to remember a party long-term, or to check whether it is the same party. */
    fun withoutReplyReference(): ChannelPeer = if (replyReference == null) this else copy(replyReference = null)
}

sealed interface Delivery {
    val id: String
    val threadId: String

    data class Ask(
        override val id: String, override val threadId: String, val askId: String,
        val kind: Kind, val text: String,
        /**
         * IMP-182: a confirming ask may offer an "allow for this task"
         * button alongside allow-once/refuse. Mirrors TaskState
         * WaitingConfirmation.taskWide (non-money must-ask actions only):
         * payment confirms never carry this, so no channel button can
         * widen a payment grant. Restored deliveries keep null = false.
         */
        val taskWide: Boolean = false,
    ) : Delivery {
        enum class Kind { Input, Confirm, Takeover }
    }

    data class Result(
        override val id: String, override val threadId: String, val text: String,
        val restored: Boolean = false, val title: String = "Shiina task result",
    ) : Delivery
    /** A file explicitly exported by this task; hosts resolve the opaque URI, never a model-supplied path. */
    data class Image(
        override val id: String, override val threadId: String,
        val uri: String, val name: String, val size: Long, val sha256: String? = null,
    ) : Delivery
    data class Progress(override val id: String, override val threadId: String, val text: String) : Delivery
    data class Notice(override val id: String, override val threadId: String, val text: String) : Delivery
}

/**
 * A delivery id belonging to a task: registration acknowledgement `accepted:<task>`, result `result:<task>` (when the condition is unmet, `condition:<task>`),
 * a question in a channel `ask:<task>:<number>`. The channel matches a task's several messages by this, rather than guessing from the conversation.
 */
object RunDeliveryIds {
    fun accepted(runKey: String) = "accepted:$runKey"
    fun result(runKey: String) = "result:$runKey"
    fun condition(runKey: String) = "condition:$runKey"
    fun ask(runKey: String, id: String) = "ask:$runKey:$id"

    /** The id of the task this delivery belongs to; null when it belongs to no task (or the id is in none of the shapes above). */
    fun runKey(delivery: Delivery): String? {
        val prefixes = when (delivery) {
            is Delivery.Notice -> listOf("accepted:")
            is Delivery.Result -> listOf("result:", "condition:")
            is Delivery.Ask -> listOf("ask:")
            is Delivery.Image, is Delivery.Progress -> return null
        }
        val prefix = prefixes.firstOrNull { delivery.id.startsWith(it) } ?: return null
        return delivery.id.removePrefix(prefix).substringBefore(':').ifEmpty { null }
    }

    /** Registration acknowledgement (the task's "thinking" placeholder). */
    fun isAccepted(delivery: Delivery) = delivery is Delivery.Notice && runKey(delivery) != null
}

sealed interface ChannelInput {
    val peer: ChannelPeer
    data class Text(
        override val peer: ChannelPeer, val messageId: String, val text: String, val replyToAskId: String? = null,
        val requireMatchingAsk: Boolean = false,
    ) : ChannelInput
    data class Confirm(override val peer: ChannelPeer, val askId: String, val choice: ConfirmChoice) : ChannelInput
    data class Stop(override val peer: ChannelPeer, val runId: RunId) : ChannelInput
}

fun interface ChannelInputSink { suspend fun receive(input: ChannelInput) }

enum class SendOutcome { Delivered, Failed, Uncertain }

/** The channel's server explicitly replied "not accepting it" (API error, auth failure): the message definitely was not sent. Each channel's API exceptions implement it. */
interface ChannelRejection

/**
 * How an exception thrown while sending counts as an outcome, shared by all channels: an explicit server rejection ([ChannelRejection]) counts as failure;
 * other IO exceptions (network loss, timeout, error reading the response, wrong HTTP status) have unknown delivery, so they count as uncertain; the rest (local errors) count as failure.
 * Cancellation is rethrown as usual.
 */
fun sendOutcomeOf(e: Throwable): SendOutcome = when (e) {
    is kotlinx.coroutines.CancellationException -> throw e
    is ChannelRejection -> SendOutcome.Failed
    is java.io.IOException -> SendOutcome.Uncertain
    else -> SendOutcome.Failed
}

/** A channel handles sending and receiving; it does not decide who is the owner or who may approve. */
interface Channel {
    val id: String
    val supportsImages: Boolean get() = false
    /** Can answer payment confirmations in this channel (only payments ask, and are agreed to only on the phone). */
    val confirms: Boolean
    fun isAlive(peer: ChannelPeer): Boolean = true
    fun start(sink: ChannelInputSink): AutoCloseable
    /** Confirm after an inbound message has been persisted as a task; channels without a pending ledger need not implement it. */
    fun acknowledge(messageId: String) = Unit
    suspend fun send(peer: ChannelPeer, delivery: Delivery): SendOutcome
}

/** Pairing is not ownership; only a bound peer may send messages to a Run. */
interface OwnerIdentity {
    fun isOwner(peer: ChannelPeer): Boolean
}

class MemoryOwnerIdentity : OwnerIdentity {
    private val owners = mutableSetOf<Pair<String, String>>()
    @Synchronized fun bind(peer: ChannelPeer) { owners += peer.channelId to peer.peerId }
    @Synchronized fun unbind(peer: ChannelPeer) { owners -= peer.channelId to peer.peerId }
    @Synchronized override fun isOwner(peer: ChannelPeer): Boolean = peer.channelId to peer.peerId in owners
}
