package com.example.shiina.channels

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * P195–P198 pairing state shown by the channel editor ([ChannelSetupRoot]):
 * verify the pasted credentials against the vendor, show the one-time code
 * (or QR) the owner must send/scan, then wait for that private message to
 * bind the owner. Backed by each runtime's existing pairing API
 * (Telegram `/start <code>`, Discord/Slack DM code, WeChat QR link) — this
 * holder adds no second pairing path, it only drives those and reports
 * progress honestly (Working / Waiting / Done / Failed, never "paired"
 * before the runtime's await returns an account).
 */
sealed interface ChannelPairingState {
    data object Idle : ChannelPairingState
    data object Working : ChannelPairingState
    data class Waiting(
        val instruction: String,
        val code: String = "",
        val inviteUrl: String = "",
        val dmUrl: String = "",
        /** WeChat `qrcode_img_content`: the scannable link rendered as a QR image (IMP-097). */
        val qrContent: String = "",
    ) : ChannelPairingState
    data class Done(val line: String) : ChannelPairingState
    data class Failed(val line: String) : ChannelPairingState
}

class ChannelPairingHolder(
    context: Context,
    private val scope: CoroutineScope,
) {
    private val app = context.applicationContext

    private val _state = MutableStateFlow<ChannelPairingState>(ChannelPairingState.Idle)
    val state: StateFlow<ChannelPairingState> = _state.asStateFlow()

    private var job: Job? = null

    /** Stops the wait loop (leaving the editor disposes the holder's job). */
    fun cancel() {
        job?.cancel()
        job = null
        val s = _state.value
        if (s is ChannelPairingState.Working || s is ChannelPairingState.Waiting) {
            _state.value = ChannelPairingState.Idle
        }
    }

    fun pairTelegram(botToken: String) = launch {
        val token = botToken.trim()
        require(token.isNotBlank()) { "Paste the bot token above first, then pair." }
        val runtime = ShiinaChannels.telegram(app)
        val botInfo = runtime.verifyBotToken(token)
        val code = runtime.generatePairCode()
        val who = botInfo.username.ifBlank { botInfo.firstName }.ifBlank { "the bot" }
        _state.value = ChannelPairingState.Waiting(
            instruction = "Open Telegram, find @$who, and send: /start $code " +
                "(from the private chat that should own Shiina, not a group).",
            code = code,
        )
        val account = runtime.awaitPairing(
            token, botInfo, code,
            "Shiina is paired. Send a message here to start a task.",
        )
        _state.value = ChannelPairingState.Done(
            "Paired with ${account.ownerDisplayName ?: account.ownerUsername ?: "the owner"} " +
                "(chat ${account.ownerChatId}). The gateway is starting.",
        )
    }

    fun pairDiscord(botToken: String) = launch {
        val token = botToken.trim()
        require(token.isNotBlank()) { "Paste the bot token above first, then pair." }
        val runtime = ShiinaChannels.discord(app)
        val identity = runtime.verifyBotToken(token)
        val session = runtime.generatePairingSession(identity)
        _state.value = ChannelPairingState.Waiting(
            instruction = "Add the bot from the invite link, open a DM with it, and send the code below.",
            code = session.code,
            inviteUrl = session.inviteUrl,
            dmUrl = session.dmUrl,
        )
        val account = runtime.awaitPairing(
            token, identity, session.code,
            "Shiina is paired. Send a message here to start a task.",
        )
        _state.value = ChannelPairingState.Done(
            "Paired with ${account.ownerUsername.ifBlank { "the owner" }}. The gateway is starting.",
        )
    }

    fun pairSlack(botToken: String, appToken: String) = launch {
        val bot = botToken.trim()
        val appTok = appToken.trim()
        require(bot.isNotBlank()) { "Paste the bot token (xoxb-…) above first, then pair." }
        require(appTok.isNotBlank()) { "Paste the Socket Mode app token (xapp-…) below first, then pair." }
        val runtime = ShiinaChannels.slack(app)
        val identity = runtime.verifyTokens(bot, appTok)
        val session = runtime.generatePairingSession(identity)
        _state.value = ChannelPairingState.Waiting(
            instruction = "Open a DM with the bot in Slack and send the code below.",
            code = session.code,
            dmUrl = session.dmUrl,
        )
        val account = runtime.awaitPairing(
            bot, appTok, identity, session.code,
            "Shiina is paired. Send a message here to start a task.",
        )
        _state.value = ChannelPairingState.Done(
            "Paired with ${account.ownerUserId} in Slack. The gateway is starting.",
        )
    }

    fun linkWechat() = launch {
        val runtime = ShiinaChannels.wechat(app)
        val start = runtime.startLogin()
        val qrCode = start.qrcode?.takeIf { it.isNotBlank() }
        val qrContent = start.qrContent?.takeIf { it.isNotBlank() }
        require(qrCode != null || qrContent != null) {
            start.errmsg?.takeIf { it.isNotBlank() } ?: "WeChat did not return a QR code."
        }
        _state.value = ChannelPairingState.Waiting(
            instruction = listOfNotNull(
                qrContent?.let { "Scan this QR code in WeChat: $it" },
                qrCode?.let { "QR id: $it" },
                "Waiting for the scan to confirm…",
            ).joinToString("\n"),
            qrContent = qrContent.orEmpty(),
        )
        val account = runtime.awaitLogin(qrCode ?: qrContent ?: "")
        _state.value = if (account == null) {
            ChannelPairingState.Failed("The QR link expired or was cancelled before confirmation. Try again.")
        } else {
            ChannelPairingState.Done(
                "WeChat linked for ${account.ownerId}. It can only send after that owner " +
                    "messages Shiina once (that message leaves the context token sends need).",
            )
        }
    }

    private fun launch(block: suspend () -> Unit) {
        job?.cancel()
        _state.value = ChannelPairingState.Working
        job = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                _state.value = ChannelPairingState.Idle
                throw e
            } catch (e: Exception) {
                _state.value = ChannelPairingState.Failed(
                    e.message?.takeIf { it.isNotBlank() } ?: e::class.simpleName ?: "Pairing failed",
                )
            }
        }
    }
}
