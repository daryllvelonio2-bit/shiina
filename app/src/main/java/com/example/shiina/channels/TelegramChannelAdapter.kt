package com.example.shiina.channels

import android.util.Log
import com.example.shiina.core.agent.AttachmentLines
import com.example.shiina.core.cap.telegram.TelegramAccount
import com.example.shiina.core.cap.telegram.TelegramApi
import com.example.shiina.core.cap.telegram.TelegramMessage
import com.example.shiina.core.cap.telegram.TelegramUpdate
import com.example.shiina.core.run.Channel
import com.example.shiina.core.run.ChannelInputSink
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.ChannelPairing as Pairing
import com.example.shiina.core.run.Delivery
import com.example.shiina.core.run.SendOutcome
import com.example.shiina.core.run.sendOutcomeOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * P199 app-side Telegram adapter (Shiina `TelegramChannel`, adapted to
 * [ChannelStore] binding + [ChannelJournalStore]):
 * - Private chats: only the bound owner (`ownerChatId`/`ownerUserId`).
 * - Groups: only @bot / reply-to-bot messages the group policy lets in.
 * - Images both ways (attachments land via [ChannelImages], compose into
 *   the task text with [AttachmentLines]; failures notice-only).
 * - Albums settle briefly so one task carries the whole photo set.
 * Outbound re-checks the binding ([TelegramRuntimeState.accepts]) before
 * every send — a pause/unbind mid-queue never emits.
 */
class TelegramChannelAdapter(
    private val state: TelegramRuntimeState,
    private val api: TelegramApi,
    private val activeAsk: (String) -> Delivery.Ask? = { null },
    private val log: (String) -> Unit = { Log.i(TAG, it) },
    private val images: ChannelImages,
    private val imageFailureText: () -> String = { "The images could not be received. No task was started. Please resend fewer or smaller images." },
    private val reportImageFailure: (suspend (ChannelPeer, Delivery.Notice) -> Unit)? = null,
) : Channel {
    override val id = ID
    override val confirms = true
    override val supportsImages = true

    @Volatile private var sink: ChannelInputSink? = null
    private val pollLock = Mutex()
    private val placeholders = ChannelPlaceholders<Long>()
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
        if (peer.channelId != id || !isAlive(peer)) return SendOutcome.Failed
        val account = state.account() ?: return SendOutcome.Failed
        if (delivery is Delivery.Image) return sendImage(account, peer, delivery)
        val text = when (delivery) {
            is Delivery.Ask -> delivery.text
            is Delivery.Result -> delivery.text
            is Delivery.Notice -> delivery.text
            is Delivery.Progress -> delivery.text
            is Delivery.Image -> error("handled above")
        }
        return withContext(Dispatchers.IO) {
            val started = System.nanoTime()
            val outcome = try {
                if (!state.accepts(peer, account)) return@withContext SendOutcome.Failed
                val chat = chatOf(peer, account)
                if (delivery is Delivery.Progress) {
                    runCatching { api.sendChatAction(account.botToken, chat, "typing") }
                }
                val sentId = api.sendMessage(
                    account.botToken, chat, text,
                    replyMarkup = if (delivery is Delivery.Ask && delivery.kind == Delivery.Ask.Kind.Confirm) {
                        com.example.shiina.core.cap.telegram.telegramInlineKeyboard(ApprovalButtons.approvalButtons(delivery))
                    } else null,
                )
                placeholders.sent(delivery, sentId)
                placeholders.retire(delivery) { api.deleteMessage(account.botToken, chat, it) }
                SendOutcome.Delivered
            } catch (e: Exception) {
                sendOutcomeOf(e)
            }
            log("${delivery::class.simpleName} send $outcome in ${(System.nanoTime() - started) / 1_000_000} ms")
            outcome
        }
    }

    private suspend fun sendImage(account: TelegramAccount, peer: ChannelPeer, delivery: Delivery.Image): SendOutcome =
        withContext(Dispatchers.IO) {
            val bytes = try {
                if (!images.verify(peer, delivery)) {
                    log("Skipping unverified outbound Telegram image: ${delivery.uri}")
                    return@withContext SendOutcome.Failed
                }
                if (!state.accepts(peer, account)) return@withContext SendOutcome.Failed
                images.readWithExport(peer, delivery)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@withContext SendOutcome.Failed
            }
            if (!state.accepts(peer, account)) return@withContext SendOutcome.Failed
            try {
                api.sendPhoto(account.botToken, chatOf(peer, account), bytes, "shiina-image.png")
                SendOutcome.Delivered
            } catch (e: Exception) {
                sendOutcomeOf(e)
            }
        }

    suspend fun pollOnce(timeoutSeconds: Int = TelegramApi.DEFAULT_POLL_TIMEOUT_SEC): List<TelegramUpdate>? =
        pollLock.withLock {
            val input = sink ?: return@withLock null
            val account = state.account()?.takeIf { state.enabled() } ?: return@withLock null
            state.journal.pending().forEach { pending ->
                if (!current(account, input)) return@withLock null
                if (!state.accepts(pending.peer, account)) {
                    state.journal.acknowledge(pending.messageId)
                    return@forEach
                }
                dispatchPending(pending, account, input)
            }
            val buffered = state.bufferedAlbums()
            val updates = receiveUpdates(account, input, buffered.isNotEmpty(), timeoutSeconds) ?: return@withLock null
            if (!current(account, input)) return@withLock null

            val pageFull = updates.size >= TelegramApi.MAX_UPDATE_PAGE_SIZE
            val ready = if (pageFull) updates.filterNot { isAlbumUpdate(it) }
                else (buffered + updates).distinctBy { it.updateId }
            val deferred = if (pageFull) (buffered + updates.filter { isAlbumUpdate(it) }).distinctBy { it.updateId }
                else emptyList()
            val albums = mutableMapOf<Pair<Long, String>, MutableList<TelegramMessage>>()
            for (update in ready) {
                val message = update.message ?: continue
                val groupId = message.mediaGroupId ?: continue
                albums.getOrPut(message.chat.id to groupId) { mutableListOf() } += message
            }
            val processedAlbums = mutableSetOf<Pair<Long, String>>()
            for (update in ready) {
                // IMP-182: callback queries (inline-button presses) are
                // handled before/instead of message processing; the
                // album settle above only ever defers message updates.
                val callback = update.callbackQuery
                if (callback != null) {
                    if (!processCallbackQuery(callback, account, input)) return@withLock null
                    continue
                }
                val message = update.message ?: continue
                val groupId = message.mediaGroupId
                val parts = if (groupId == null) {
                    listOf(message)
                } else {
                    val key = message.chat.id to groupId
                    if (!processedAlbums.add(key)) continue
                    albums.getValue(key).sortedBy { it.messageId }
                }
                if (!processIncoming(parts, account, input)) return@withLock null
            }
            val nextOffset = updates.maxOfOrNull { it.updateId + 1 } ?: state.offset()
            if (current(account, input)) state.savePoll(nextOffset, deferred)
            updates
        }

    private suspend fun receiveUpdates(
        account: TelegramAccount,
        input: ChannelInputSink,
        hasBufferedAlbum: Boolean,
        timeoutSeconds: Int,
    ): List<TelegramUpdate>? {
        val offset = state.offset()
        val timeout = if (hasBufferedAlbum) minOf(timeoutSeconds, 1) else timeoutSeconds
        var updates = api.getUpdatesCancellable(account.botToken, offset, timeout)
        if (!current(account, input)) return null
        if (updates.size >= TelegramApi.MAX_UPDATE_PAGE_SIZE) return updates
        if (!hasBufferedAlbum && updates.none { isAlbumUpdate(it) }) return updates
        repeat(ALBUM_SETTLE_ROUNDS) {
            delay(ALBUM_SETTLE_MS)
            if (!current(account, input)) return null
            val more = api.getUpdatesCancellable(account.botToken, offset, timeout)
            if (!current(account, input)) return null
            val known = updates.mapTo(mutableSetOf()) { it.updateId }
            val fresh = more.filter { known.add(it.updateId) }
            if (fresh.isEmpty()) return updates
            updates = updates + fresh
            if (updates.size >= TelegramApi.MAX_UPDATE_PAGE_SIZE) return updates
        }
        return updates
    }

    private fun isAlbumUpdate(update: TelegramUpdate): Boolean = update.message?.mediaGroupId != null

    /**
     * IMP-182: handle an inline-button press. Only the bound owner in a
     * private chat (or an allowed group member via the same gates as
     * messages) may press; the press is validated against the thread's
     * active Confirm ask by [telegramCallbackInput] and answered with
     * a toast either way so the button stops spinning. Unparseable or
     * stale presses change nothing.
     */
    private suspend fun processCallbackQuery(
        query: com.example.shiina.core.cap.telegram.TelegramCallbackQuery,
        account: TelegramAccount,
        input: ChannelInputSink,
    ): Boolean {
        val sender = query.from ?: return true
        val message = query.message ?: return true
        val peer: ChannelPeer = when (message.chat.type) {
            "private" -> {
                if (sender.id != account.ownerUserId) return true
                state.messagePeer(account) ?: return false
            }
            "group", "supergroup" -> state.groups.peer(ID, sender.id.toString(), message.chat.id.toString()) ?: return true
            else -> return true
        }
        val active = activeAsk(peer.threadId)
        val confirm = telegramCallbackInput(query, peer, active)
        if (confirm != null) input.receive(confirm)
        runCatching {
            api.answerCallbackQuery(
                account.botToken, query.id,
                if (confirm == null) "That question is no longer waiting." else null,
            )
        }
        return true
    }

    private suspend fun processIncoming(
        parts: List<TelegramMessage>,
        account: TelegramAccount,
        input: ChannelInputSink,
    ): Boolean {
        val first = parts.first()
        val sender = first.from ?: return true
        if (sender.isBot) return true
        val userText = parts.firstNotNullOfOrNull { part -> part.userText().takeIf { it.isNotBlank() } }.orEmpty()
        val quotedText = parts.firstNotNullOfOrNull { part ->
            part.replyToMessage?.userText()?.takeIf { it.isNotBlank() }
        }
        val quotesMessage = parts.any { it.replyToMessage != null }
        val peer: ChannelPeer
        val body: String
        when (first.chat.type) {
            "private" -> {
                if (sender.id != account.ownerUserId) return true
                peer = state.messagePeer(account) ?: return false
                body = userText
            }
            "group", "supergroup" -> {
                body = ChannelGroupMentions.extractTelegramGroupText(userText, account.botUsername,
                    isReplyToBot = parts.any { it.replyToMessage?.from?.id == account.botId }) ?: return true
                if (ChannelGroupMentions.isBareMention(body,
                        hasAttachments = parts.any { directImageOf(it) != null || it.hasNonImageAttachment() },
                        quotesMessage = quotesMessage)) return true
                peer = state.groups.peer(ID, sender.id.toString(), first.chat.id.toString()) ?: return true
            }
            else -> return true
        }

        val rawText = composePromptText(body, quotedText)
        val askId = inbox.inputAskId(peer.threadId)
        val directImages = parts.mapNotNull { directImageOf(it) }
        val unsupportedParts = if (directImages.isEmpty()) emptyList() else
            parts.filter { directImageOf(it) == null && it.hasNonImageAttachment() }
        val kept = if (unsupportedParts.isEmpty()) parts else
            parts.filter { directImageOf(it) != null || !it.hasNonImageAttachment() }
        val lead = kept.first()
        val messageId = "tg-${lead.chat.id}-${lead.messageId}"
        if (state.journal.hasMessage(messageId)) return true
        if (!current(account, input)) return false
        val alsoHandled = kept.drop(1).map { "tg-${it.chat.id}-${it.messageId}" }
        for (part in unsupportedParts) {
            val partId = "tg-${part.chat.id}-${part.messageId}"
            if (state.journal.hasMessage(partId)) continue
            state.journal.journal(PendingChannelMessage(partId, peer, inbox.unsupportedText(), noticeOnly = true))
            state.journal.pending().firstOrNull { it.messageId == partId }?.let { dispatchPending(it, account, input) }
        }

        val unsupported = inbox.isUnsupported(rawText,
            hasImages = directImages.isNotEmpty(), otherAttachments = kept.any { it.hasNonImageAttachment() })
        val imageSources = if (unsupported) emptyList() else resolveImages(kept, directImages, peer, account)

        if (unsupported) {
            state.journal.journal(PendingChannelMessage(messageId, peer, inbox.unsupportedText(), noticeOnly = true))
        } else if (imageSources.isEmpty()) {
            if (rawText.isBlank()) return true
            if (Pairing.isStartCommand(rawText)) return true
            val replyTo = inbox.textReplyTo(askId, rawText, quotesMessage = quotesMessage)
            state.journal.journal(PendingChannelMessage(messageId, peer, rawText, replyTo))
        } else {
            try {
                val saved = images.saveIncoming(
                    imageSources.map { src ->
                        RemoteImage(null, src.filename, { ext -> "telegram-${src.fileId.hashCode().and(0xffffff)}.$ext" }) { limit ->
                            val bytes = api.downloadFile(account.botToken, src.fileId, limit)
                            bytes
                        }
                    },
                    peer, ID, MAX_IMAGE_BYTES,
                )
                if (saved.isEmpty()) throw IOException("No Telegram image could be saved")
                if (askId != null && inbox.inputAskId(peer.threadId) != askId) {
                    state.journal.acknowledge(messageId, alsoHandled)
                    return true
                }
                val composed = AttachmentLines.composeBytes(rawText, saved.map { it.workspacePath to it.bytes })
                state.journal.journal(
                    PendingChannelMessage(messageId, peer, composed, askId, requireMatchingAsk = askId != null),
                    sourceImages = saved.map { it.workspacePath },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!current(account, input)) return false
                state.journal.journal(PendingChannelMessage(messageId, peer, imageFailureText(), noticeOnly = true))
            }
        }
        if (!current(account, input)) return false
        state.journal.pending().firstOrNull { it.messageId == messageId }?.let { dispatchPending(it, account, input) }
        return true
    }

    private fun composePromptText(body: String, quoted: String?): String =
        if (quoted.isNullOrBlank()) body else if (body.isBlank()) quoted else "$body\n\n[Quoted: $quoted]"

    private fun resolveImages(
        parts: List<TelegramMessage>,
        direct: List<DownloadTelegramImage>,
        peer: ChannelPeer,
        @Suppress("UNUSED_PARAMETER") account: TelegramAccount,
    ): List<DownloadTelegramImage> {
        if (direct.isNotEmpty()) return direct
        val replied = parts.firstNotNullOfOrNull { it.replyToMessage } ?: return emptyList()
        directImageOf(replied)?.let { return listOf(it) }
        return emptyList()
    }

    private fun directImageOf(message: TelegramMessage): DownloadTelegramImage? {
        val largest = message.photo?.maxByOrNull { it.width * it.height }
        if (largest != null) return DownloadTelegramImage(largest.fileId, "jpg")
        val doc = message.document ?: return null
        val mime = doc.mimeType.orEmpty().lowercase()
        if (!mime.startsWith("image/")) return null
        val ext = mime.substringAfter("image/").substringBefore(';').ifBlank { "jpg" }
        return DownloadTelegramImage(doc.fileId, if (ext == "jpeg") "jpg" else ext)
    }

    private fun chatOf(peer: ChannelPeer, account: TelegramAccount): Long = peer.group?.toLong() ?: account.ownerChatId

    private fun current(account: TelegramAccount, input: ChannelInputSink) =
        state.account() == account && sink === input && state.enabled()

    private suspend fun dispatchPending(pending: PendingChannelMessage, account: TelegramAccount, input: ChannelInputSink) {
        if (!current(account, input) || !state.accepts(pending.peer, account)) return
        inbox.dispatch(pending, input, acknowledge = { if (current(account, input)) state.journal.acknowledge(pending.messageId) })
    }

    data class DownloadTelegramImage(val fileId: String, val ext: String) {
        val filename: String get() = "telegram-image.$ext"
    }

    companion object {
        const val ID = "telegram"
        private const val TAG = "ShiinaTelegram"
        private const val ALBUM_SETTLE_MS = 500L
        private const val ALBUM_SETTLE_ROUNDS = 3
        private const val MAX_IMAGE_BYTES = 20L * 1024 * 1024
    }
}
