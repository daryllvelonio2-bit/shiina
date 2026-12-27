package com.example.shiina.channels

import com.example.shiina.diagnostics.DiagLog

import android.content.Context
import com.example.shiina.core.cap.slack.SlackApi
import com.example.shiina.core.cap.slack.SlackAuthException
import com.example.shiina.core.cap.slack.SlackBotIdentity
import com.example.shiina.core.cap.slack.SlackMessage
import com.example.shiina.core.cap.slack.SlackSocket
import com.example.shiina.core.cap.slack.SlackSocketDisabledException
import com.example.shiina.core.net.NetProxy
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.ChannelPairing as Pairing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

data class SlackPairingSession(
    val code: String,
    val dmUrl: String,
)

/**
 * P199 app-side Slack runtime (Shiina `SlackRuntime`): Socket Mode session
 * (mentions only when group policy is on), staged-inbox drain on a side
 * coroutine so socket envelopes ack fast, pairing by DM code.
 * HTTP clients go through NetProxy.shared (the settings proxy), as in Shiina.
 */
class SlackRuntime(
    context: Context,
    val runtimeState: SlackRuntimeState = SlackRuntimeState(context),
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
    private val api = SlackApi(http)
    private val socket = SlackSocket(socketHttp)

    override val channel = SlackChannelAdapter(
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

    override val service = SlackKeepAliveService::class.java
    override val tag = TAG
    override val sessionRestartMs = SESSION_RESTART_MS
    override val groups get() = runtimeState.groups

    override fun isBound() = runtimeState.current() != null
    override fun isEnabled() = runtimeState.enabled()
    override fun saveEnabled(enabled: Boolean) = runtimeState.setEnabled(enabled)
    override fun ownerPeer(): ChannelPeer? = runtimeState.ownerPeer()
    override fun clearBinding() { runtimeState.clear() }
    override fun isRevoked(e: Exception) = e is SlackAuthException
    override fun failureMessage(e: Exception) =
        if (e is SlackSocketDisabledException) SOCKET_DISABLED else super.failureMessage(e)

    override suspend fun runSession(connected: () -> Unit) {
        val account = runtimeState.current()?.takeIf { it.enabled } ?: return
        val catchUpFrom = runtimeState.catchUpCursor()
        coroutineScope {
            val wakeInbox = Channel<Unit>(Channel.CONFLATED)
            val inboxJob = launch {
                var replayPending = true
                for (signal in wakeInbox) {
                    if (replayPending) try { channel.catchUp(account, catchUpFrom) } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { DiagLog.warn(tag, "Slack catch-up failed", e) }
                    channel.drainIncoming(account, replayPending)
                    replayPending = false
                }
            }
            try {
                socket.runSession(
                    api.openSocketConnection(account.appToken),
                    includeMentions = groupPolicy.value.allowGroupMentions,
                ) { event ->
                    when (event) {
                        is SlackSocket.Event.Connected -> connected()
                        is SlackSocket.Event.Message -> channel.stageIncoming(event.message, account)
                        is SlackSocket.Event.Interaction -> channel.handleInteraction(event.interaction)
                    }
                    wakeInbox.trySend(Unit)
                }
            } finally {
                inboxJob.cancel()
            }
        }
    }

    suspend fun verifyTokens(rawBotToken: String, rawAppToken: String): SlackBotIdentity =
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            val identity = api.authTest(rawBotToken)
            api.openSocketConnection(rawAppToken)
            identity
        }

    fun generatePairingSession(identity: SlackBotIdentity): SlackPairingSession {
        val code = Pairing.generate()
        return SlackPairingSession(
            code = code,
            dmUrl = SlackApi.dmDeepLink(identity.teamId, identity.userId),
        )
    }

    /** Waits for the owner's DM pair code over throwaway socket sessions, then binds. */
    suspend fun awaitPairing(
        rawBotToken: String,
        rawAppToken: String,
        identity: SlackBotIdentity,
        code: String,
        confirmationText: String,
    ): SlackAccount = withContext(kotlinx.coroutines.Dispatchers.IO) {
        val botToken = SlackApi.sanitizeToken(rawBotToken)
        val appToken = SlackApi.sanitizeToken(rawAppToken)
        val paired = CompletableDeferred<SlackMessage>()
        val listener = launch {
            pairingSessions(appToken) { message ->
                if (message.userId != identity.userId && Pairing.matches(message.text, code)) paired.complete(message)
            }
        }
        val message = paired.await()
        listener.cancel()
        val account = SlackAccount(
            botToken = botToken,
            appToken = appToken,
            botUserId = identity.userId,
            botName = identity.user.ifBlank { "Shiina" },
            teamId = identity.teamId.ifBlank { message.teamId },
            teamName = identity.team,
            ownerUserId = message.userId,
            dmChannelId = message.channelId,
            enabled = true,
        )
        stop()
        runtimeState.mirrorBinding(account)
        runtimeState.journal.acknowledge(message.eventId)
        runtimeState.saveCatchUpCursor(message.ts)
        runCatching { api.postMessage(botToken, message.channelId, confirmationText, message.threadTs) }
        ensureRunning()
        account
    }

    private suspend fun pairingSessions(appToken: String, onMessage: (SlackMessage) -> Unit) {
        while (currentCoroutineContext().isActive) {
            socket.runSession(api.openSocketConnection(appToken)) { event ->
                if (event is SlackSocket.Event.Message) onMessage(event.message)
            }
            delay(SESSION_RESTART_MS)
        }
    }

    suspend fun sendTestMessage(text: String) = withContext(kotlinx.coroutines.Dispatchers.IO) {
        val account = checkNotNull(runtimeState.current()) { "Slack account not bound" }
        api.postMessage(account.botToken, account.dmChannelId, text)
    }

    companion object {
        private const val TAG = "ShiinaSlack"
        private const val SESSION_RESTART_MS = 1_000L
        const val SOCKET_DISABLED = "socket_mode_disabled"
    }
}
