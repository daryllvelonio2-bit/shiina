package com.example.shiina.channels

import android.content.Context
import com.example.shiina.core.cap.telegram.TelegramAccount
import com.example.shiina.core.cap.telegram.TelegramApi
import com.example.shiina.core.cap.telegram.TelegramApiException
import com.example.shiina.core.cap.telegram.TelegramBotInfo
import com.example.shiina.core.cap.telegram.isRevokedToken
import com.example.shiina.core.net.NetProxy
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.ChannelPairing as Pairing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * P199 app-side Telegram runtime (Shiina `TelegramRuntime`): long-poll
 * session over [TelegramChannelAdapter], keep-alive via
 * [TelegramKeepAliveService] (declared in AndroidManifest), pairing by
 * `/start <code>`.
 *
 * HTTP client: NetProxy.shared (the settings proxy, wired at app start)
 * with 15s connect / 20s write / 45s read timeouts — same shape as Shiina.
 */
class TelegramRuntime(
    context: Context,
    val runtimeState: TelegramRuntimeState = TelegramRuntimeState(context),
    client: OkHttpClient? = null,
) : ChannelLinkRuntime(context) {

    private val http = client ?: NetProxy.shared.client(
        NetProxy.shared.base().newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS),
    )
    private val api = TelegramApi(http)

    override val channel = TelegramChannelAdapter(
        state = runtimeState,
        api = api,
        activeAsk = ::activeAsk,
        images = ChannelImages(app.filesDir, ChannelImages.contentResolverOpener(app))
            .also { imgs ->
                // IMP-182: outbound task media (screenshots frames are
                // pixel-store bytes; generated photos live under the
                // originating conversation's sandbox workspace).
                imgs.workspaceDirFor = { threadId ->
                    com.example.shiina.files.SandboxWorkspaceDirs.dirFor(
                        app,
                        ThreadConversationMap(app).conversationOf(threadId) ?: threadId,
                    )
                }
            },
        reportImageFailure = ::reportNotice,
    )

    override val service = TelegramKeepAliveService::class.java
    override val tag = TAG
    override val groups get() = runtimeState.groups

    override fun isBound() = runtimeState.account() != null
    override fun isEnabled() = runtimeState.enabled()
    override fun saveEnabled(enabled: Boolean) {
        val config = ChannelStore.load(app, TelegramChannelAdapter.ID) ?: return
        ChannelStore.save(app, config.copy(connectEnabled = enabled))
    }
    override fun ownerPeer(): ChannelPeer? = runtimeState.account()?.let { runtimeState.messagePeer(it) }
    override fun clearBinding() { runtimeState.clear() }
    override fun isRevoked(e: Exception) = e.isRevokedToken()

    @Volatile private var verifiedConnection = false

    override fun onMonitorStart() { verifiedConnection = false }

    override suspend fun runSession(connected: () -> Unit) {
        val timeout = if (verifiedConnection) TelegramApi.DEFAULT_POLL_TIMEOUT_SEC else 0
        if (channel.pollOnce(timeout) != null) {
            verifiedConnection = true
            connected()
        }
    }

    override suspend fun onSessionFailure(e: Exception) {
        verifiedConnection = false
        if (e is TelegramApiException && e.code == 409) {
            val token = runtimeState.account()?.botToken
            if (token != null) runCatching { api.deleteWebhook(token) }
        }
    }

    suspend fun verifyBotToken(rawToken: String): TelegramBotInfo = withContext(kotlinx.coroutines.Dispatchers.IO) {
        val token = TelegramApi.sanitizeToken(rawToken)
        require(TelegramApi.isValidTokenFormat(token)) { "Invalid Telegram bot token format" }
        val info = api.getMe(token)
        runCatching { api.deleteWebhook(token) }
        info
    }

    fun generatePairCode(): String = Pairing.generate(Pairing.TELEGRAM_CODE_LENGTH)

    /**
     * Waits for the owner's `/start <code>` DM, then binds. Mirrors Shiina:
     * offset advances past every seen update; on match, saves the account,
     * enables, welcomes, and starts the keep-alive monitor.
     */
    suspend fun awaitPairing(
        rawToken: String,
        botInfo: TelegramBotInfo,
        pairCode: String,
        welcomeMessage: String,
    ): TelegramAccount = withContext(kotlinx.coroutines.Dispatchers.IO) {
        val token = TelegramApi.sanitizeToken(rawToken)
        var offset = runtimeState.offset()
        while (currentCoroutineContext().isActive) {
            val updates = api.getUpdatesCancellable(token, offset, timeoutSeconds = 20)
            for (u in updates) {
                if (u.updateId + 1 > offset) offset = u.updateId + 1
                val msg = u.message ?: continue
                if (msg.chat.type != "private") continue
                val sender = msg.from ?: continue
                if (sender.isBot) continue
                if (Pairing.startPayload(msg.userText()) != pairCode) continue

                val account = TelegramAccount(
                    botToken = token,
                    botId = botInfo.id,
                    botUsername = botInfo.username,
                    botName = botInfo.firstName,
                    ownerUserId = sender.id,
                    ownerChatId = msg.chat.id,
                    ownerUsername = sender.username,
                    ownerDisplayName = sender.displayName(),
                )
                stop()
                runtimeState.mirrorBinding(account, initialOffset = offset)
                owners.bind(ChannelPeer(TelegramChannelAdapter.ID, account.ownerUserId.toString(), ""))
                runCatching { api.sendMessage(token, msg.chat.id, welcomeMessage) }
                ensureRunning()
                return@withContext account
            }
        }
        throw CancellationException("Pairing cancelled")
    }

    suspend fun sendTestMessage(text: String) = withContext(kotlinx.coroutines.Dispatchers.IO) {
        val account = checkNotNull(runtimeState.account()) { "Telegram not paired" }
        api.sendMessage(account.botToken, account.ownerChatId, text)
    }

    companion object {
        private const val TAG = "ShiinaTelegram"
    }
}
