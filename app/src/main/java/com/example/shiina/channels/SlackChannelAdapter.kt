package com.example.shiina.channels

import com.example.shiina.diagnostics.DiagLog

import com.example.shiina.core.agent.AttachmentLines
import com.example.shiina.core.cap.slack.SLACK_MENTION
import com.example.shiina.core.cap.slack.SlackApi
import com.example.shiina.core.cap.slack.SlackFile
import com.example.shiina.core.cap.slack.SlackMessage
import com.example.shiina.core.run.Channel
import com.example.shiina.core.run.ChannelInputSink
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.ChannelPairing as Pairing
import com.example.shiina.core.run.Delivery
import com.example.shiina.core.run.SendOutcome
import com.example.shiina.core.run.sendOutcomeOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * P199 app-side Slack adapter (Shiina `SlackChannel`, adapted):
 * DMs only from the bound owner; channels only @mentions the group
 * policy lets in. Socket events are STAGED to disk before the socket
 * acks their envelope ([stageIncoming]), then drained serially:
 * image/file download happens in the drain, never on the socket thread.
 */
class SlackChannelAdapter(
    private val api: SlackApi,
    private val state: SlackRuntimeState,
    private val images: ChannelImages,
    private val imageDownloadLimit: () -> Long = { DiscordChannelAdapter.DEFAULT_IMAGE_BYTES },
    private val imageFailureText: () -> String = { "The images could not be received. No task was started. Please resend fewer or smaller images." },
    private val activeAsk: (String) -> Delivery.Ask? = { null },
    reportImageFailure: (suspend (ChannelPeer, Delivery.Notice) -> Unit)? = null,
) : Channel {

    override val id: String = ID
    override val supportsImages: Boolean = true
    override val confirms: Boolean = true

    @Volatile private var sink: ChannelInputSink? = null
    private val inboxLock = Mutex()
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
        state.journal.acknowledge(messageId)
    }

    override suspend fun send(peer: ChannelPeer, delivery: Delivery): SendOutcome {
        if (!state.accepts(peer)) return SendOutcome.Failed
        val account = state.current() ?: return SendOutcome.Failed

        return withContext(Dispatchers.IO) {
            try {
                val threadTs = peer.replyReference ?: state.lastThread(peer)
                when (delivery) {
                    is Delivery.Image -> {
                        if (!images.verify(peer, delivery)) {
                            DiagLog.warn(TAG, "Skipping unverified outbound Slack image: ${delivery.uri}")
                            return@withContext SendOutcome.Failed
                        }
                        val bytes = try { images.readWithExport(peer, delivery) } catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            DiagLog.warn(TAG, "Failed to read outbound Slack image", e)
                            return@withContext SendOutcome.Failed
                        }
                        if (!state.accepts(peer)) return@withContext SendOutcome.Failed
                        val fileName = delivery.name.ifBlank { delivery.uri.substringAfterLast('/') }.ifBlank { "image.jpg" }
                        api.uploadImage(account.botToken, targetOf(peer), bytes, fileName, threadTs = threadTs)
                    }
                    is Delivery.Result -> sendText(account, peer, delivery.text, threadTs)
                    is Delivery.Ask -> sendText(
                        account, peer, delivery.text, threadTs,
                        blocks = if (delivery.kind == Delivery.Ask.Kind.Confirm) slackApprovalBlocks(delivery) else null,
                    )
                    is Delivery.Progress -> sendText(account, peer, delivery.text, threadTs)
                    is Delivery.Notice -> placeholders.sent(delivery, sendText(account, peer, delivery.text, threadTs))
                }
                placeholders.retire(delivery) { api.deleteMessage(account.botToken, targetOf(peer), it) }
                SendOutcome.Delivered
            } catch (e: Exception) {
                sendOutcomeOf(e).also { DiagLog.warn(TAG, "Slack delivery send $it", e) }
            }
        }
    }

    private suspend fun sendText(account: SlackAccount, peer: ChannelPeer, text: String, threadTs: String?, blocks: kotlinx.serialization.json.JsonElement? = null): String? {
        val body = text.trim()
        if (body.isEmpty()) return null
        return api.postMessage(account.botToken, targetOf(peer), body, threadTs, blocks = blocks)
    }

    private fun targetOf(peer: ChannelPeer): String = peer.group ?: peer.threadId

    /**
     * IMP-182: handle a Slack button press (block_actions). The action
     * value carries allow/refuse; the press is validated against the
     * thread's active Confirm ask before anything is emitted. DM
     * presses are owner-only; channel presses go through the same
     * [addressed] gates as mentions (owner check happens in [resolve]).
     */
    suspend fun handleInteraction(interaction: com.example.shiina.core.cap.slack.SlackInteraction) {
        val input = sink ?: return
        val account = state.current() ?: return
        val peer: ChannelPeer = when {
            interaction.channelId == account.dmChannelId -> {
                if (interaction.userId != account.ownerUserId) return
                ChannelPeer(ID, interaction.userId, interaction.channelId)
            }
            else -> state.groups.peer(ID, interaction.userId, interaction.channelId) ?: return
        }
        if (!state.accepts(peer)) return
        val choice = when (interaction.value) {
            ApprovalButtons.ALLOW -> com.example.shiina.core.action.ConfirmChoice.Once
            ApprovalButtons.ALLOW_TASK -> com.example.shiina.core.action.ConfirmChoice.Task
            ApprovalButtons.REFUSE -> com.example.shiina.core.action.ConfirmChoice.Deny
            else -> ApprovalButtons.parseChoice(interaction.actionId)
        } ?: return
        val confirm = resolveApprovalInput(peer, interaction.actionId, choice, activeAsk(peer.threadId), interaction.messageTs ?: "")
        if (confirm != null) input.receive(confirm)
    }

    /** Who/where/what: DM (owner) or channel @mention; null = do nothing with this message. */
    private fun addressed(message: SlackMessage, account: SlackAccount): Pair<ChannelPeer, String>? = when (message.channelType) {
        // Owner-only DMs, checked here at ingress (stageIncoming/finishIncoming
        // re-check via accepts): a stranger's DM to the bot is ignored entirely.
        "im" -> if (message.userId == account.ownerUserId) {
            ChannelPeer(ID, message.userId, message.channelId) to message.text.trim()
        } else null
        SLACK_MENTION -> ChannelGroupMentions.extractUserIdMention(message.text, account.botUserId)
            ?.takeUnless { ChannelGroupMentions.isBareMention(it, hasAttachments = message.files.isNotEmpty(), quotesMessage = false) }
            ?.let { body ->
                val reply = message.threadTs?.takeIf { it.isNotBlank() } ?: message.ts.takeIf { it.isNotBlank() }
                state.groups.peer(ID, message.userId, message.channelId)?.copy(replyReference = reply)?.let { it to body }
            }
        else -> null
    }

    /**
     * Validates + stages only; the socket acks after this returns.
     * Download/dispatch happens in [drainIncoming].
     */
    internal fun stageIncoming(message: SlackMessage, account: SlackAccount) {
        if (message.userId == account.botUserId) return
        val (peer, text) = addressed(message, account) ?: return
        if (state.current() != account || !state.accepts(peer)) return
        if (state.journal.hasMessage(message.eventId)) return
        if (isPairingCommand(text)) return
        checkNotNull(sink) { "Slack inbox is not registered" }
        state.stage(
            SlackRuntimeState.Staged(
                eventId = message.eventId,
                channelId = message.channelId,
                channelType = message.channelType,
                userId = message.userId,
                teamId = message.teamId,
                text = message.text,
                ts = message.ts,
                threadTs = message.threadTs,
                files = message.files,
                askId = inbox.inputAskId(peer.threadId),
            ),
        )
    }

    /** Offline catch-up: DM history after the cursor through the same staging entry. */
    internal suspend fun catchUp(account: SlackAccount, after: String? = state.catchUpCursor()) {
        if (after == null) return
        for (message in api.historyAfter(account.botToken, account.dmChannelId, after)) stageIncoming(message, account)
    }

    /** After (re)connect: replay journal, then drain staged events serially. */
    internal suspend fun drainIncoming(account: SlackAccount, replayPending: Boolean = false) = inboxLock.withLock {
        val input = sink ?: return@withLock
        if (replayPending) {
            for (pending in state.journal.pending()) {
                if (!current(account, input)) return@withLock
                if (state.accepts(pending.peer)) dispatch(pending, input)
                else state.journal.acknowledge(pending.messageId)
            }
        }
        for (staged in state.stagedAll()) {
            if (!current(account, input)) return@withLock
            finishIncoming(staged, account, input)
        }
    }

    private suspend fun finishIncoming(incoming: SlackRuntimeState.Staged, account: SlackAccount, input: ChannelInputSink) {
        // Crash window: journaled before the staged copy was discarded. The
        // journal replay above already re-dispatched it — drop the staged copy.
        if (state.journal.hasMessage(incoming.eventId)) {
            state.discardStaged(incoming.eventId)
            return
        }
        val message = toMessage(incoming)
        val (peer, text) = addressed(message, account)?.takeIf { state.accepts(it.first) } ?: run {
            state.discardStaged(incoming.eventId)
            return
        }
        val askId = state.stagedAskId(incoming.eventId)
        val files = incoming.files
        val hasImages = files.any { it.isImage() }
        val (unsupported, alsoNotice) = inbox.verdict(text, ownImages = hasImages, otherAttachments = files.any { !it.isImage() })
        val pending = if (unsupported) {
            PendingChannelMessage(message.eventId, peer, inbox.unsupportedText(), noticeOnly = true)
        } else if (!hasImages) {
            PendingChannelMessage(
                message.eventId, peer, text,
                replyToAskId = inbox.textReplyTo(askId, text, quotesMessage = message.threadTs != null),
                requireMatchingAsk = false,
            )
        } else {
            try {
                val saved = saveMessageFiles(account, files, peer)
                if (saved.isEmpty()) throw IOException("No Slack image could be saved")
                if (askId != null && inbox.inputAskId(peer.threadId) != askId) {
                    state.discardStaged(incoming.eventId)
                    return
                }
                PendingChannelMessage(
                    message.eventId, peer, AttachmentLines.composeBytes(text, saved.map { it.workspacePath to it.bytes }),
                    replyToAskId = askId,
                    requireMatchingAsk = askId != null,
                    alsoNotice = alsoNotice,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                PendingChannelMessage(message.eventId, peer, imageFailureText(), noticeOnly = true)
            }
        }
        if (current(account, input) && state.journal.journal(pending) != null) {
            state.discardStaged(incoming.eventId)
            dispatch(pending, input)
        }
    }

    private fun toMessage(staged: SlackRuntimeState.Staged): SlackMessage = SlackMessage(
        eventId = staged.eventId,
        channelId = staged.channelId,
        channelType = staged.channelType,
        userId = staged.userId,
        teamId = staged.teamId,
        text = staged.text,
        ts = staged.ts,
        threadTs = staged.threadTs,
        files = staged.files,
    )

    private suspend fun saveMessageFiles(account: SlackAccount, files: List<SlackFile>, peer: ChannelPeer): List<SavedChannelImage> {
        val limit = imageDownloadLimit()
        return images.saveIncoming(
            files.filter { it.isImage() }.map { file ->
                RemoteImage(file.mimetype, file.name, { ext -> "slack-${file.id}.$ext" }) { fetchLimit ->
                    val url = file.urlPrivateDownload ?: file.urlPrivate
                        ?: throw IOException("Slack file has no download URL")
                    api.downloadPrivateFile(account.botToken, url, minOf(fetchLimit, limit))
                }
            },
            peer, ID, limit,
        )
    }

    private fun current(account: SlackAccount, input: ChannelInputSink): Boolean =
        sink === input && state.current() == account

    private suspend fun dispatch(pending: PendingChannelMessage, input: ChannelInputSink) =
        inbox.dispatch(pending, input, acknowledge = { state.journal.acknowledge(pending.messageId) })

    private fun isPairingCommand(text: String): Boolean = Pairing.isPairingCommand(text)

    companion object {
        const val ID = "slack"
        private const val TAG = "ShiinaSlack"
    }
}
