package com.example.shiina.channels

import android.content.Context
import android.util.Log
import com.example.shiina.core.cap.telegram.TelegramAccount
import com.example.shiina.core.cap.telegram.TelegramApi
import com.example.shiina.core.cap.telegram.TelegramApiException
import com.example.shiina.core.cap.telegram.TelegramBotInfo
import com.example.shiina.core.cap.telegram.isRevokedToken
import com.example.shiina.core.net.NetProxy
import com.example.shiina.core.run.ChannelPeer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/**
 * P199 app-side Telegram runtime (Mika `TelegramRuntime`): long-poll
 * session over [TelegramChannelAdapter], keep-alive via
 * [TelegramKeepAliveService] (declared in AndroidManifest), pairing by
 * `/start <code>`.
 *
 * HTTP client: NetProxy.shared (the settings proxy, wired at app start)
 * with 15s connect / 20s write / 45s read timeouts — same shape as Mika.
 */
class TelegramRuntime(
    context: Context,
    val runtimeState: TelegramRuntimeState = TelegramRuntimeState(context),
    client: OkHttpClient? = null,
) : ChannelLinkRuntime(context) {

    private val http = client ?: NetProxy.shared.client(
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS),
    )
    private val api = TelegramApi(http)

    override val channel = TelegramChannelAdapter(
        state = runtimeState,
        api = api,
        activeAsk = ::activeAsk,
        images = ChannelImages(app.filesDir, ChannelImages.contentResolverOpener(app)),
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

    fun generatePairCode(): String {
        val bytes = ByteArray(9)
        SecureRandom().nextBytes(bytes)
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        return bytes.joinToString("") { b -> alphabet[(b.toInt() and 0xFF) % alphabet.length].toString() }
    }

    /**
     * Waits for the owner's `/start <code>` DM, then binds. Mirrors Mika:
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
                if (TelegramApi.extractStartPayload(msg.userText()) != pairCode) continue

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
