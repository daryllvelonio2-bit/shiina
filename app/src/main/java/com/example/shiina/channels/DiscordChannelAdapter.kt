package com.example.shiina.channels

import com.example.shiina.diagnostics.DiagLog

import com.example.shiina.core.agent.AttachmentLines
import com.example.shiina.core.cap.discord.DiscordApi
import com.example.shiina.core.cap.discord.DiscordMessage
import com.example.shiina.core.run.Channel
import com.example.shiina.core.run.ChannelInputSink
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.ChannelPairing as Pairing
import com.example.shiina.core.run.Delivery
import com.example.shiina.core.run.SendOutcome
import com.example.shiina.core.run.sendOutcomeOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * P199 app-side Discord adapter (Shiina `DiscordChannel`, adapted):
 * DMs only from the bound owner; guild channels only @mentions the group
 * policy lets in. Inbound images land via [ChannelImages] (downloaded
 * with the bot token); outbound images verify-then-upload with the
 * same reply reference as text. Catch-up replays DM history after the
 * stored cursor through the same [handleIncoming] entry.
 */
class DiscordChannelAdapter(
    private val api: DiscordApi,
    private val state: DiscordRuntimeState,
    private val images: ChannelImages,
    private val imageDownloadLimit: () -> Long = { DEFAULT_IMAGE_BYTES },
    private val imageFailureText: () -> String = { "The images could not be received. No task was started. Please resend fewer or smaller images." },
    private val activeAsk: (String) -> Delivery.Ask? = { null },
    reportImageFailure: (suspend (ChannelPeer, Delivery.Notice) -> Unit)? = null,
) : Channel {

    override val id: String = ID
    override val supportsImages: Boolean = true
    override val confirms: Boolean = true

    @Volatile private var sink: ChannelInputSink? = null
    private val placeholders = ChannelPlaceholders<String>()
    private val inbox = ChannelInbox(ID, activeAsk) { peer, notice ->
        reportImageFailure?.invoke(peer, notice) ?: send(peer, notice)
    }

    override fun isAlive(peer: ChannelPeer): Boolean = state.accepts(peer)

    override fun start(sink: ChannelInputSink): AutoCloseable {
        this.sink = sink
        return AutoCloseable { if (this.sink === sink) this.sink = null }
    }

    override fun acknowledge(messageId: String) {
        // Shiina parity: the DM catch-up cursor advances when a DM is journaled
        // (see handleIncoming), not here — ack only settles the journal.
        state.journal.acknowledge(messageId)
    }

    override suspend fun send(peer: ChannelPeer, delivery: Delivery): SendOutcome {
        if (!state.accepts(peer)) return SendOutcome.Failed
        val account = state.current() ?: return SendOutcome.Failed

        return withContext(Dispatchers.IO) {
            try {
                val replyTo = peer.replyReference ?: state.lastSource(peer)
                when (delivery) {
                    is Delivery.Image -> {
                        if (!images.verify(peer, delivery)) {
                            DiagLog.warn(TAG, "Skipping unverified outbound Discord image: ${delivery.uri}")
                            return@withContext SendOutcome.Failed
                        }
                        val bytes = try { images.readWithExport(peer, delivery) } catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            DiagLog.warn(TAG, "Failed to read outbound Discord image", e)
                            return@withContext SendOutcome.Failed
                        }
                        if (!state.accepts(peer)) return@withContext SendOutcome.Failed
                        val fileName = delivery.name.ifBlank { delivery.uri.substringAfterLast('/') }.ifBlank { "image.jpg" }
                        api.sendPhoto(account.botToken, targetOf(peer), bytes, fileName, replyToMessageId = replyTo)
                    }
                    is Delivery.Progress -> {
                        runCatching { api.sendTyping(account.botToken, targetOf(peer)) }
                        sendText(account, peer, delivery.text, replyTo)
                    }
                    is Delivery.Result -> sendText(account, peer, delivery.text, replyTo)
                    is Delivery.Ask -> sendText(
                        account, peer, delivery.text, replyTo,
                        components = if (delivery.kind == Delivery.Ask.Kind.Confirm) {
                            com.example.shiina.core.cap.discord.discordApprovalComponents(
                                ApprovalButtons.approvalPayload(delivery.askId, com.example.shiina.core.action.ConfirmChoice.Once),
                                ApprovalButtons.approvalPayload(delivery.askId, com.example.shiina.core.action.ConfirmChoice.Deny),
                                allowTaskPayload = if (delivery.taskWide) {
                                    ApprovalButtons.approvalPayload(delivery.askId, com.example.shiina.core.action.ConfirmChoice.Task)
                                } else null,
                            )
                        } else null,
                    )
                    is Delivery.Notice -> placeholders.sent(delivery, sendText(account, peer, delivery.text, replyTo))
                }
                placeholders.retire(delivery) { api.deleteMessage(account.botToken, targetOf(peer), it) }
                SendOutcome.Delivered
            } catch (e: Exception) {
                sendOutcomeOf(e).also { DiagLog.warn(TAG, "Discord delivery send $it", e) }
            }
        }
    }

    private suspend fun sendText(account: DiscordAccount, peer: ChannelPeer, text: String, replyTo: String?, components: kotlinx.serialization.json.JsonElement? = null): String? {
        val body = text.trim()
        if (body.isEmpty()) return null
        return api.sendMessage(account.botToken, targetOf(peer), body, replyTo, components = components)
    }

    private fun targetOf(peer: ChannelPeer): String = peer.group ?: peer.threadId

    /**
     * One gateway message. No sink (gateway not registered): ignored and
     * NOT journaled, so reconnect replay/catch-up delivers it later.
     */
    suspend fun handleIncoming(message: DiscordMessage) {
        val input = sink ?: return
        if (message.author.bot) return
        val peer: ChannelPeer
        val body: String
        if (message.guildId == null) {
            if (!state.isOwner(message.author.id, message.channelId)) return
            peer = ChannelPeer(ID, message.author.id, message.channelId)
            body = message.content.trim()
        } else {
            val account = state.current() ?: return
            body = ChannelGroupMentions.extractUserIdMention(message.content, account.botUserId) ?: return
            peer = state.groups.peer(ID, message.author.id, message.channelId)?.copy(replyReference = message.id) ?: return
            if (ChannelGroupMentions.isBareMention(body, hasAttachments = message.attachments.isNotEmpty(),
                    quotesMessage = message.referencedMessage != null)) return
        }
        if (!state.accepts(peer) || state.journal.hasMessage(message.id)) return

        val text = composePromptText(message, body)
        val hasImages = message.imageAttachments().isNotEmpty()
        if (isPairingCommand(body)) {
            state.journal.acknowledge(message.id)
            return
        }
        state.rememberSource(peer, message.id)
        // DM cursor advances at journal time below (Shiina store.journal), not at
        // receipt: a crash mid image-download must leave the cursor behind so
        // catch-up replays this message instead of losing it.

        val askId = inbox.inputAskId(peer.threadId)
        val (unsupported, alsoNotice) = inbox.verdict(text,
            ownImages = message.attachments.any { it.isImage() },
            otherAttachments = message.attachments.any { !it.isImage() },
            quotedImages = message.referencedMessage?.attachments.orEmpty().any { it.isImage() })
        val pending = (if (unsupported) {
            state.journal.journal(PendingChannelMessage(message.id, peer, inbox.unsupportedText(), noticeOnly = true))
        } else if (!hasImages) {
            state.journal.journal(
                PendingChannelMessage(
                    message.id, peer, text,
                    replyToAskId = inbox.textReplyTo(askId, text, quotesMessage = message.referencedMessage != null),
                    requireMatchingAsk = false,
                ),
            )
        } else {
            try {
                val saved = saveMessageImages(message, peer)
                if (saved.isEmpty()) throw IOException("No Discord image could be saved")
                if (askId != null && inbox.inputAskId(peer.threadId) != askId) {
                    state.journal.acknowledge(message.id)
                    return
                }
                state.journal.journal(
                    PendingChannelMessage(
                        message.id, peer, AttachmentLines.composeBytes(text, saved.map { it.workspacePath to it.bytes }),
                        replyToAskId = askId,
                        requireMatchingAsk = askId != null,
                        alsoNotice = alsoNotice,
                    ),
                    sourceImages = saved.map { it.workspacePath },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                state.journal.journal(PendingChannelMessage(message.id, peer, imageFailureText(), noticeOnly = true))
            }
        }) ?: return
        if (peer.group == null) state.saveCatchUpCursor(message.id)
        dispatch(pending, input)
    }

    private suspend fun saveMessageImages(message: DiscordMessage, peer: ChannelPeer): List<SavedChannelImage> {
        val account = state.current() ?: throw IOException("Discord not bound")
        val limit = imageDownloadLimit()
        return images.saveIncoming(
            message.imageAttachments().map { att ->
                RemoteImage(att.contentType, att.filename, { ext -> "discord-${att.id}.$ext" }) { fetchLimit ->
                    api.downloadAttachment(att.url, minOf(fetchLimit, limit))
                }
            },
            peer, ID, limit,
        )
    }

    /**
     * IMP-182: handle a Discord button press (INTERACTION_CREATE type 3).
     * Only the bound owner (DM) or an allowed group member may press;
     * the press is validated against the thread's active Confirm ask
     * and acknowledged with an ephemeral reply either way. Channel /
     * thread derivation mirrors [handleIncoming] (DM: channel id;
     * guild: group peer from channel id).
     */
    suspend fun handleInteraction(interaction: com.example.shiina.core.cap.discord.DiscordInteraction) {
        val input = sink ?: return
        if (interaction.user.bot) return
        val customId = interaction.data?.customId ?: return
        val peer: ChannelPeer
        if (interaction.guildId == null) {
            if (!state.isOwner(interaction.user.id, interaction.channelId)) return
            peer = ChannelPeer(ID, interaction.user.id, interaction.channelId)
        } else {
            peer = state.groups.peer(ID, interaction.user.id, interaction.channelId) ?: return
        }
        if (!state.accepts(peer)) return
        val account = state.current() ?: return
        val active = activeAsk(peer.threadId)
        val confirm = resolveApprovalInput(peer, customId, null, active, interaction.id)
        if (confirm != null) input.receive(confirm)
        runCatching {
            api.createInteractionResponse(
                account.botToken, interaction.id, interaction.token,
                if (confirm == null) "That question is no longer waiting." else "Got it.",
            )
        }
    }

    /** Offline catch-up: DM history after the cursor, same entry point, deduped by journal. */
    suspend fun catchUp() {
        sink ?: return
        val account = state.current()?.takeIf { it.enabled } ?: return
        val after = state.catchUpCursor() ?: return
        for (message in api.messagesAfter(account.botToken, account.dmChannelId, after)) handleIncoming(message)
    }

    /** Re-deliver journaled-but-unacked messages after (re)connect. */
    suspend fun replayPending() {
        val input = sink ?: return
        for (pending in state.journal.pending()) {
            if (!state.accepts(pending.peer)) {
                state.journal.acknowledge(pending.messageId)
                continue
            }
            dispatch(pending, input)
        }
    }

    private suspend fun dispatch(pending: PendingChannelMessage, input: ChannelInputSink) =
        inbox.dispatch(pending, input, acknowledge = { state.journal.acknowledge(pending.messageId) })

    private fun composePromptText(message: DiscordMessage, body: String = message.content.trim()): String {
        val quoted = message.referencedMessage?.content?.trim()?.takeIf { it.isNotEmpty() } ?: return body
        return if (body.isEmpty()) quoted else "> $quoted\n\n$body"
    }

    private fun isPairingCommand(text: String): Boolean = Pairing.isPairingCommand(text)

    /** Own images; when the message carries none, fall back to the quoted
     *  (referenced) message's images — never silently drop a quoted image. */
    private fun DiscordMessage.imageAttachments() =
        ChannelImagePolicy.withQuoted(attachments.filter { it.isImage() }) {
            referencedMessage?.attachments.orEmpty().filter { it.isImage() }
        }

    companion object {
        const val ID = "discord"
        private const val TAG = "ShiinaDiscord"
        const val DEFAULT_IMAGE_BYTES: Long = 20L * 1024 * 1024
    }
}
