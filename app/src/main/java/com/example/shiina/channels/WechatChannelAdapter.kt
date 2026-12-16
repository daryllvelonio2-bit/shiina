package com.example.shiina.channels

import android.util.Log
import com.example.shiina.core.agent.AttachmentLines
import com.example.shiina.core.cap.wechat.WechatAccount
import com.example.shiina.core.cap.wechat.WechatApi
import com.example.shiina.core.cap.wechat.WechatImage
import com.example.shiina.core.cap.wechat.WechatMessage
import com.example.shiina.core.cap.wechat.WechatUpdates
import com.example.shiina.core.cap.wechat.WechatUserContent
import com.example.shiina.core.run.Channel
import com.example.shiina.core.run.ChannelInputSink
import com.example.shiina.core.run.ChannelPeer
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
 * P199 app-side WeChat adapter (Shiina `WechatChannel`, adapted):
 * private owner messages only; images both ways (inbound downloaded via
 * the ilink media path, outbound uploaded then sent — never sent after
 * pause/unbind/rebind between upload and send); quoted images resolve
 * from the message itself or the journal's source images, and an
 * unresolved quote never launches a guessed attachment.
 */
class WechatChannelAdapter(
    private val state: WechatRuntimeState,
    private val api: WechatApi,
    private val images: ChannelImages,
    private val imageFailureText: () -> String = { "The images could not be received. No task was started. Please resend fewer or smaller images." },
    activeAsk: (String) -> Delivery.Ask? = { null },
    private val log: (String) -> Unit = { Log.i(TAG, it) },
    reportImageFailure: (suspend (ChannelPeer, Delivery.Notice) -> Unit)? = null,
) : Channel {
    override val id = ID
    override val confirms = false
    override val supportsImages = true

    @Volatile private var sink: ChannelInputSink? = null
    private val pollLock = Mutex()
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
                api.sendText(account, peer.peerId, delivery.id, text, state.contextToken(peer.peerId))
                SendOutcome.Delivered
            } catch (e: Exception) {
                sendOutcomeOf(e)
            }
            log("${delivery::class.simpleName} send $outcome in ${(System.nanoTime() - started) / 1_000_000} ms")
            outcome
        }
    }

    private suspend fun sendImage(account: WechatAccount, peer: ChannelPeer, delivery: Delivery.Image): SendOutcome =
        withContext(Dispatchers.IO) {
            if (!images.verify(peer, delivery)) {
                log("Skipping unverified outbound WeChat image: ${delivery.uri}")
                return@withContext SendOutcome.Failed
            }
            val uploaded = try {
                val bytes = images.readWithExport(peer, delivery)
                if (!state.accepts(peer, account)) return@withContext SendOutcome.Failed
                api.uploadImage(account, peer.peerId, bytes)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { return@withContext SendOutcome.Failed }
            if (!state.accepts(peer, account)) return@withContext SendOutcome.Failed
            try {
                api.sendImage(account, peer.peerId, delivery.id, uploaded, state.contextToken(peer.peerId))
                SendOutcome.Delivered
            } catch (e: Exception) { sendOutcomeOf(e) }
        }

    /** Replay unacked first, then one long-poll round. */
    suspend fun pollOnce(): WechatUpdates? = pollLock.withLock {
        val input = sink ?: return@withLock null
        val account = state.account()?.takeIf { state.enabled() } ?: return@withLock null
        state.journal.pending().forEach { pending ->
            if (!current(account, input) || !state.accepts(pending.peer, account)) return@withLock null
            dispatchPending(pending, account, input)
        }
        val updates = api.updatesCancellable(account, state.cursor())
        if (!current(account, input)) return@withLock null
        updates.msgs.forEach { message ->
            val owner = account.ownerId
            if (message.fromUserId != owner) return@forEach
            val content = message.userContent() ?: return@forEach
            val messageId = message.serverMessageId() ?: return@forEach
            val peer = state.messagePeer(account, message.contextToken) ?: return@withLock null
            if (state.journal.hasMessage(messageId)) return@forEach
            if (!current(account, input)) return@withLock null
            val askId = inbox.inputAskId(peer.threadId)
            val unsupported = inbox.isUnsupported(content.text,
                hasImages = content.images.isNotEmpty() || content.references.isNotEmpty(), otherAttachments = content.unsupported)
            val imageList = if (unsupported) emptyList() else resolveImages(content, peer, account)
            if (unsupported) {
                state.journal.journal(PendingChannelMessage(messageId, peer, inbox.unsupportedText(), noticeOnly = true))
            } else if (imageList != null && imageList.isEmpty()) {
                if (content.text.isBlank()) return@forEach
                val replyTo = inbox.textReplyTo(askId, content.text, quotesMessage = content.references.isNotEmpty())
                state.journal.journal(PendingChannelMessage(messageId, peer, content.text, replyTo))
            } else {
                try {
                    if (imageList == null) throw IOException("The original quoted message is unavailable")
                    val saved = images.saveIncoming(
                        imageList.map { src ->
                            RemoteImage(null, src.filename, { ext -> "wechat-${src.hashCode().and(0xffffff)}.$ext" }) { limit ->
                                api.downloadImage(src.image).bytes.also {
                                    if (it.size.toLong() > limit) throw IOException("WeChat image over limit")
                                }
                            }
                        },
                        peer, ID, MAX_IMAGE_BYTES,
                    )
                    if (saved.isEmpty()) throw IOException("No WeChat image could be saved")
                    if (askId != null && inbox.inputAskId(peer.threadId) != askId) {
                        state.journal.acknowledge(messageId)
                        return@forEach
                    }
                    val text = AttachmentLines.composeBytes(content.text, saved.map { it.workspacePath to it.bytes })
                    state.journal.journal(
                        PendingChannelMessage(messageId, peer, text, askId, requireMatchingAsk = askId != null),
                        sourceImages = saved.map { it.workspacePath },
                    )
                    state.rememberSourceImages(messageId, saved.map { it.workspacePath })
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (!current(account, input)) return@withLock null
                    state.journal.journal(PendingChannelMessage(messageId, peer, imageFailureText(), noticeOnly = true))
                }
            }
            if (!current(account, input)) return@withLock null
            state.journal.pending().firstOrNull { it.messageId == messageId }?.let { dispatchPending(it, account, input) }
        }
        if (updates.cursor.isNotEmpty() && current(account, input)) state.saveCursor(updates.cursor)
        updates
    }

    /** Unresolved quote = null (never guess an attachment); direct images win. */
    private fun resolveImages(content: WechatUserContent, peer: ChannelPeer, account: WechatAccount): List<DownloadWechatImage>? {
        if (content.references.isEmpty()) return content.images.map(::DownloadWechatImage)
        return content.references.flatMap { ref ->
            val item = ref.item
            val inline = item?.imageItem
            val media = inline?.media
            when {
                item != null && item.type != 0 && item.type != 2 -> emptyList()
                inline != null && (!media?.fullUrl.isNullOrBlank() || !media?.encryptQueryParam.isNullOrBlank()) ->
                    listOf(DownloadWechatImage(inline))
                else -> ref.targetId()?.let { state.sourceImages(it) }
                    ?.map { path -> DownloadWechatImage(WechatImage(), savedPath = path) }
                    ?: return null
            }
        }
    }

    private fun current(account: WechatAccount, input: ChannelInputSink) =
        state.account() == account && sink === input && state.enabled()

    private suspend fun dispatchPending(pending: PendingChannelMessage, account: WechatAccount, input: ChannelInputSink) {
        if (!current(account, input) || !state.accepts(pending.peer, account)) return
        inbox.dispatch(pending, input, acknowledge = { if (current(account, input)) state.journal.acknowledge(pending.messageId) })
    }

    data class DownloadWechatImage(val image: WechatImage, val savedPath: String? = null) {
        val filename: String get() = "wechat-image.jpg"
    }

    companion object {
        const val ID = "wechat"
        private const val TAG = "ShiinaWechat"
        private const val MAX_IMAGE_BYTES = 20L * 1024 * 1024
    }
}
