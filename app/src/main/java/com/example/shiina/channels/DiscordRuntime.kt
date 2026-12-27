package com.example.shiina.channels

import com.example.shiina.diagnostics.DiagLog

import android.content.Context
import com.example.shiina.core.cap.discord.DiscordApi
import com.example.shiina.core.cap.discord.DiscordAuthException
import com.example.shiina.core.cap.discord.DiscordBotIdentity
import com.example.shiina.core.cap.discord.DiscordGateway
import com.example.shiina.core.cap.discord.DiscordMessage
import com.example.shiina.core.net.NetProxy
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.ChannelPairing as Pairing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

data class DiscordPairingSession(
    val code: String,
    val inviteUrl: String,
    val dmUrl: String,
)

/**
 * P199 app-side Discord runtime (Shiina `DiscordRuntime`): gateway WebSocket
 * session (DM intents; guild intents only when group mentions are on),
 * resume state reset per monitor start, pairing by DM code.
 *
 * HTTP clients go through NetProxy.shared (the settings proxy): REST
 * 20s/30s, socket readTimeout=0 + ping 30s, same shape as Shiina.
 */
class DiscordRuntime(
    context: Context,
    val runtimeState: DiscordRuntimeState = DiscordRuntimeState(context),
    client: OkHttpClient? = null,
) : ChannelLinkRuntime(context) {

    private val http = client ?: NetProxy.shared.client(
        NetProxy.shared.base().newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS),
    )
    private val socketHttp = http.newBuilder()
        .readTimeout(0, TimeUnit.SECONDS)
        .pingInterval(30, TimeUnit.SECONDS)
        .build()
    private val api = DiscordApi(http)
    private val gateway = DiscordGateway(socketHttp)

    override val channel = DiscordChannelAdapter(
        api = api,
        state = runtimeState,
        images = ChannelImages(app.filesDir, ChannelImages.contentResolverOpener(app))
            .also { imgs ->
                // IMP-182: outbound task media (screenshot frames are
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
        activeAsk = ::activeAsk,
    )

    override val service = DiscordKeepAliveService::class.java
    override val tag = TAG
    override val sessionRestartMs = SESSION_RESTART_MS
    override val groups get() = runtimeState.groups

    override fun isBound() = runtimeState.current() != null
    override fun isEnabled() = runtimeState.enabled()
    override fun saveEnabled(enabled: Boolean) = runtimeState.setEnabled(enabled)
    override fun ownerPeer(): ChannelPeer? = runtimeState.ownerPeer()
    override fun clearBinding() { runtimeState.clear() }
    override fun isRevoked(e: Exception) = e is DiscordAuthException

    @Volatile private var resume = DiscordGateway.ResumeState()
    override fun onMonitorStart() { resume = DiscordGateway.ResumeState() }

    override suspend fun runSession(connected: () -> Unit) {
        val account = runtimeState.current()?.takeIf { it.enabled } ?: return
        resume = gateway.runSession(
            api.getGatewayUrl(account.botToken), account.botToken, resume,
            includeGuilds = groupPolicy.value.allowGroupMentions,
        ) { event ->
            when (event) {
                is DiscordGateway.Event.Connected -> {
                    connected()
                    channel.replayPending()
                    try { channel.catchUp() } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { DiagLog.warn(tag, "Discord catch-up failed", e) }
                }
                is DiscordGateway.Event.Message -> channel.handleIncoming(event.message)
                is DiscordGateway.Event.Interaction -> channel.handleInteraction(event.interaction)
            }
        }
    }

    suspend fun verifyBotToken(rawToken: String): DiscordBotIdentity =
        withContext(kotlinx.coroutines.Dispatchers.IO) { api.verifyBot(rawToken) }

    fun generatePairingSession(identity: DiscordBotIdentity): DiscordPairingSession {
        val code = Pairing.generate()
        return DiscordPairingSession(
            code = code,
            inviteUrl = DiscordApi.botInviteUrl(identity.application.id),
            dmUrl = DiscordApi.dmProfileUrl(identity.user.id),
        )
    }

    /**
     * Waits for the owner's DM pair code over throwaway gateway sessions
     * (reconnecting as Discord asks), then binds + starts the monitor.
     */
    suspend fun awaitPairing(
        rawToken: String,
        identity: DiscordBotIdentity,
        code: String,
        confirmationText: String,
    ): DiscordAccount = withContext(kotlinx.coroutines.Dispatchers.IO) {
        val token = DiscordApi.sanitizeToken(rawToken)
        val paired = CompletableDeferred<DiscordMessage>()
        val listener = launch {
            pairingSessions(token) { message ->
                if (Pairing.matches(message.content, code)) paired.complete(message)
            }
        }
        val message = paired.await()
        listener.cancel()
        val account = DiscordAccount(
            botToken = token,
            botUserId = identity.user.id,
            botUsername = identity.user.username,
            botDisplayName = identity.user.displayLabel(),
            applicationId = identity.application.id,
            ownerUserId = message.author.id,
            ownerUsername = message.author.displayLabel(),
            dmChannelId = message.channelId,
            enabled = true,
        )
        stop()
        runtimeState.mirrorBinding(account)
        runtimeState.journal.acknowledge(message.id)
        runtimeState.saveCatchUpCursor(message.id)
        runCatching { api.sendMessage(token, message.channelId, confirmationText, message.id) }
        ensureRunning()
        account
    }

    private suspend fun pairingSessions(token: String, onMessage: (DiscordMessage) -> Unit) {
        var resumeState = DiscordGateway.ResumeState()
        while (currentCoroutineContext().isActive) {
            resumeState = gateway.runSession(api.getGatewayUrl(token), token, resumeState) { event ->
                if (event is DiscordGateway.Event.Message) onMessage(event.message)
            }
            delay(SESSION_RESTART_MS)
        }
    }

    suspend fun sendTestMessage(text: String) = withContext(kotlinx.coroutines.Dispatchers.IO) {
        val account = checkNotNull(runtimeState.current()) { "Discord account not bound" }
        api.sendMessage(account.botToken, account.dmChannelId, text)
    }

    companion object {
        private const val TAG = "ShiinaDiscord"
        private const val SESSION_RESTART_MS = 1_000L
    }
}
