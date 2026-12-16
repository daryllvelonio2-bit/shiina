package com.example.shiina.channels

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * P194–P199 channel setup: Telegram / Discord / Slack / WeChat rows whose
 * status derives from persisted config in [ChannelStore]
 * (`filesDir/channels/channels.json`, tokens sealed), timestamped probe
 * results, and the live gateway [ChannelConnectionState] — never a fake
 * "connected" state.
 *
 * The connect toggle persists to [ChannelStore] and drives that channel's
 * P199 runtime ([ShiinaChannels]): bound + on -> gateway loop (Telegram
 * long-poll, Discord gateway socket, Slack socket mode, WeChat ilink
 * long-poll) under its keep-alive service; owner messages run as full
 * tasks through the core ChannelGateway (reply-1 approvals included),
 * results + screenshots deliver back through the durable outbox.
 * and the page says so.
 *
 * Per-channel settings seam (P200): pass [channelId] to open that channel's
 * editor directly instead of the four-channel list — the host's
 * Telegram/Discord/Slack/WeChat settings destinations mount this root with
 * their channel id. Unknown ids fall back to the list.
 *
 * Owner capability mapping: `core/cap/channel/ChannelOwnerCapability.kt`
 * defines `ChannelOwnerPort { channels(): List<String>; send(text, channel?) }`
 * with channel ids telegram/discord/slack/wechat, first bound = default,
 * unbound named channel = unavailable. [ChannelConfig.id] is that channel
 * id, [ChannelConfig.ownerChatId] is the bound owner chat, and
 * `connectEnabled` is the bound flag mirrored to
 * `SettingsPrefs.setChannelConnection(id, connected, account)`.
 */
@Composable
fun ChannelSetupRoot(onBack: () -> Unit, channelId: String? = null) {
    val context = LocalContext.current
    var configs by remember(context) { mutableStateOf(ChannelStore.loadAll(context)) }
    var selectedId by remember(channelId) {
        mutableStateOf(channelId?.takeIf { id -> ChannelCatalog.byId(id) != null })
    }

    fun refresh() {
        configs = ChannelStore.loadAll(context)
    }

    val selected = configs.firstOrNull { it.id == selectedId }

    if (selected != null) {
        ChannelEditorRoot(
            config = selected,
            onBack = {
                selectedId = null
                refresh()
            },
            onSaved = { saved ->
                ChannelStore.save(context, saved)
                refresh()
            },
        )
        return
    }

    PlainPage(title = "Messaging channels", onBack = onBack) {
        GroupLabel("Channels")
        GroupCard(note = "Status comes from what is saved on this phone, the last test result, and the live gateway state below. The connect toggle starts/stops that channel's gateway (long-poll / socket / ilink) via its keep-alive service; owner messages then run as full tasks here, replies come back to the same chat, and a bare “1” approves a pending call/reset confirmation.") {
            com.example.shiina.settings.SettingsPrefs.channels(context).forEachIndexed { i, known ->
                val config = configs.firstOrNull { it.id == known.id }
                val gatewayRuntime = remember(known.id) { ShiinaChannels.runtimeFor(context, known.id) }
                val gatewayState = gatewayRuntime?.state?.collectAsState()?.value
                ListRow(
                    title = known.label,
                    subtitle = listOfNotNull(
                        config?.statusLine,
                        config?.gatewayLine(gatewayState?.let { it::class.simpleName }),
                        config?.takeIf { it.lastProbeAtMs > 0 }?.probeLine,
                    ).joinToString(" · ").ifBlank { "Not set up" },
                    icon = ShiinaIcons.Link,
                    first = i == 0,
                    value = when {
                        config == null || (config.token.isBlank() && !config.hasToken) -> "Not set up"
                        gatewayState is ChannelConnectionState.Connected -> "Connected"
                        !config.connectEnabled -> "Saved"
                        else -> "Ready"
                    },
                    onClick = { selectedId = known.id },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Settings › channels mirrors this list (SettingsPrefs.channels): the same four ids, and its connected/account rows are derived from the saved editor state — a token being stored is never shown as a live connection.",
            style = ShiinaType.Caption,
            color = LocalShiinaColors.current.ink3,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
}

@Composable
private fun ChannelEditorRoot(
    config: ChannelConfig,
    onBack: () -> Unit,
    onSaved: (ChannelConfig) -> Unit,
) {
    val context = LocalContext.current
    val colors = LocalShiinaColors.current
    val scope = rememberCoroutineScope()

    var token by remember(config.id) { mutableStateOf(config.token) }
    var appToken by remember(config.id) { mutableStateOf(config.appToken) }
    var ownerChatId by remember(config.id) { mutableStateOf(config.ownerChatId) }
    var connectEnabled by remember(config.id) { mutableStateOf(config.connectEnabled) }
    var busy by remember(config.id) { mutableStateOf(false) }
    var liveProbeLine by remember(config.id) { mutableStateOf("") }
    var liveSendLine by remember(config.id) { mutableStateOf("") }
    var connectLine by remember(config.id) { mutableStateOf("") }

    val pairing = remember(config.id) { ChannelPairingHolder(context, scope) }
    DisposableEffect(config.id) { onDispose { pairing.cancel() } }
    val pairingState by pairing.state.collectAsState()
    LaunchedEffect(pairingState) {
        // Pairing wrote the binding straight to the store; reload it so this
        // editor's status rows stop showing the pre-pair state. Sync the
        // local field/switch state too: remember(config.id) would otherwise
        // keep the pre-pair owner/connect values, and a later Save could
        // overwrite the just-paired binding with blanks.
        if (pairingState is ChannelPairingState.Done) {
            ChannelStore.load(context, config.id)?.let { loaded ->
                token = loaded.token
                appToken = loaded.appToken
                ownerChatId = loaded.ownerChatId
                connectEnabled = loaded.connectEnabled
                onSaved(loaded)
            }
        }
    }

    fun snapshot(): ChannelConfig = config.copy(
        token = token.trim(),
        hasToken = token.isNotBlank(),
        appToken = appToken.trim(),
        ownerChatId = ownerChatId.trim(),
        connectEnabled = connectEnabled,
    )

    PlainPage(title = config.label, onBack = onBack) {
        GroupLabel("Status")
        GroupCard(note = "Saved state only. “Ready to test” means a token is stored and connect is on — it is not a live gateway connection.") {
            ListRow(config.statusLine, subtitle = "Last test: ${config.probeLine}", icon = ShiinaIcons.Link, first = true, chevron = false)
            ListRow("Last test message", subtitle = config.sendLine, chevron = false)
        }

        GroupLabel("Credentials")
        GroupCard(note = "The token is sealed with the Android keystore before it is saved (never stored in plain text). Owner chat is the bound chat Shiina would deliver to (ChannelOwnerPort semantics).") {
            ChannelTextField(ChannelCatalog.tokenHint(config.id) + " (stored encrypted)", token, secret = true) { token = it }
            if (config.id == ChannelCatalog.SLACK) {
                ChannelTextField("App token (xapp-…, Socket Mode; stored encrypted)", appToken, secret = true) { appToken = it }
            }
            ChannelTextField(ChannelCatalog.ownerChatHint(config.id), ownerChatId) { ownerChatId = it }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Connect", style = ShiinaType.Body, color = colors.ink)
                    Text(
                        "Starts this channel's gateway (and its keep-alive service) when saved with a bound owner. Owner messages run as full tasks; replies and screenshots come back here. A bare “1” approves a pending call/reset confirmation.",
                        style = ShiinaType.Caption,
                        color = colors.ink3,
                    )
                }
                ShiinaSwitch(checked = connectEnabled, onCheckedChange = { on ->
                connectEnabled = on
                // P199: persist + drive the gateway immediately (toggle is the switch).
                val saved = snapshot().copy(connectEnabled = on)
                onSaved(saved)
                // WeChat refuses to enable before its QR link binds an owner; say so instead of crashing.
                val failure = runCatching {
                    ShiinaChannels.runtimeFor(context, config.id)?.setEnabled(on)
                }.exceptionOrNull()
                connectLine = failure?.let {
                    "Saved, but the gateway did not start: ${it.message ?: it::class.simpleName ?: "failed"}"
                }.orEmpty()
            })
            }
            if (connectLine.isNotBlank()) {
                Text(
                    connectLine,
                    style = ShiinaType.Caption,
                    color = colors.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            ShiinaButton(
                text = "Save",
                large = false,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                onClick = {
                    onSaved(snapshot())
                },
            )
            ShiinaButton(
                text = "Save and back",
                large = false,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                onClick = {
                    onSaved(snapshot())
                    onBack()
                },
            )
        }

        GroupLabel("Pairing")
        GroupCard(
            note = when (config.id) {
                ChannelCatalog.TELEGRAM -> "Verify the token, then send the shown /start code to the bot in the private chat that should own Shiina. Only that chat is bound — pairing is what sets the owner above for you."
                ChannelCatalog.DISCORD -> "Verify the token, add the bot from the invite, then DM it the shown code. Only that DM becomes the owner."
                ChannelCatalog.SLACK -> "Verify both tokens, then DM the bot the shown code in Slack. Only that DM becomes the owner. The app token above is required for Socket Mode."
                ChannelCatalog.WECHAT -> "Link by QR: scan with WeChat's camera. The QR-issued token is sealed on this phone; the token field above is not used for WeChat."
                else -> "Verify, then send the shown code to the bot."
            },
        ) {
            val captionMod = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            when (val s = pairingState) {
                ChannelPairingState.Idle -> Text(
                    "Not pairing right now.",
                    style = ShiinaType.Caption, color = colors.ink3, modifier = captionMod,
                )
                ChannelPairingState.Working -> Text(
                    "Working… verifying with the vendor.",
                    style = ShiinaType.Caption, color = colors.ink3, modifier = captionMod,
                )
                is ChannelPairingState.Waiting -> {
                    Text(s.instruction, style = ShiinaType.Caption, color = colors.ink, modifier = captionMod)
                    if (s.code.isNotBlank()) {
                        Text("Code: ${s.code}", style = ShiinaType.Body, color = colors.ink, modifier = captionMod)
                    }
                    if (s.inviteUrl.isNotBlank()) {
                        Text("Invite: ${s.inviteUrl}", style = ShiinaType.Caption, color = colors.ink3, modifier = captionMod)
                    }
                    if (s.dmUrl.isNotBlank()) {
                        Text("DM: ${s.dmUrl}", style = ShiinaType.Caption, color = colors.ink3, modifier = captionMod)
                    }
                }
                is ChannelPairingState.Done -> Text(
                    s.line,
                    style = ShiinaType.Caption, color = colors.ink, modifier = captionMod,
                )
                is ChannelPairingState.Failed -> Text(
                    s.line,
                    style = ShiinaType.Caption, color = colors.ink3, modifier = captionMod,
                )
            }
            val pairingEnabled = when (config.id) {
                ChannelCatalog.WECHAT -> true
                ChannelCatalog.SLACK -> token.isNotBlank() && appToken.isNotBlank()
                else -> token.isNotBlank()
            }
            ShiinaButton(
                text = when (config.id) {
                    ChannelCatalog.SLACK -> "Verify tokens and pair"
                    ChannelCatalog.WECHAT -> "Link by QR scan"
                    else -> "Verify token and pair"
                },
                large = false,
                enabled = pairingEnabled &&
                    pairingState !is ChannelPairingState.Working &&
                    pairingState !is ChannelPairingState.Waiting,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                onClick = {
                    when (config.id) {
                        ChannelCatalog.TELEGRAM -> pairing.pairTelegram(token)
                        ChannelCatalog.DISCORD -> pairing.pairDiscord(token)
                        ChannelCatalog.SLACK -> pairing.pairSlack(token, appToken)
                        else -> pairing.linkWechat()
                    }
                },
            )
            if (pairingState is ChannelPairingState.Working || pairingState is ChannelPairingState.Waiting) {
                ShiinaButton(
                    text = "Cancel pairing",
                    large = false,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    onClick = { pairing.cancel() },
                )
            }
        }

        GroupLabel("Test")
        GroupCard(note = "The test button asks the vendor's own API whether it is reachable. A 401 means the token was rejected. Reachable is never shown as connected.") {
            ShiinaButton(
                text = if (busy) "Testing…" else "Test reachability",
                large = false,
                enabled = !busy && connectEnabled,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                onClick = {
                    busy = true
                    val toTest = snapshot()
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { ChannelProbe.probe(toTest) }
                        liveProbeLine = result.line
                        onSaved(toTest.copy(lastProbeAtMs = result.atMs, lastProbeResult = result.line))
                        busy = false
                    }
                },
            )
            if (!connectEnabled) {
                Text(
                    "Turn Connect on (and Save) to enable testing. Saving alone does not enable it.",
                    style = ShiinaType.Caption,
                    color = colors.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            if (liveProbeLine.isNotBlank()) {
                Text(
                    liveProbeLine,
                    style = ShiinaType.Caption,
                    color = colors.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
            if (config.id == ChannelCatalog.WECHAT) {
                Text(
                    "WeChat test sends go through the gateway once bound by QR and a recent inbound message leaves a contextToken; the probe below only proves the ilink host answers.",
                    style = ShiinaType.Caption,
                    color = colors.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            } else {
                ShiinaButton(
                    text = if (busy) "Sending…" else "Send test message",
                    large = false,
                    enabled = !busy && connectEnabled && ChannelProbe.canSendTest(snapshot()),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    onClick = {
                        busy = true
                        val toSend = snapshot()
                        scope.launch {
                            val result = withContext(Dispatchers.IO) { ChannelProbe.sendTestMessage(toSend) }
                            liveSendLine = result.line
                            onSaved(toSend.copy(lastSendAtMs = result.atMs, lastSendResult = result.line))
                            busy = false
                        }
                    },
                )
                if (ownerChatId.isBlank()) {
                    Text(
                        "Set the owner chat above to enable test messages.",
                        style = ShiinaType.Caption,
                        color = colors.ink3,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                if (liveSendLine.isNotBlank()) {
                    Text(
                        liveSendLine,
                        style = ShiinaType.Caption,
                        color = colors.ink3,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
            }
        }

        GroupLabel("Owner delivery")
        GroupCard(note = "Core ChannelOwnerPort delivers task results to bound owner chats by channel id (most-recently-active bound channel = default) via channel_send_owner during agent tasks, through the durable outbox — the same binding this editor maintains. WeChat delivers once a recent inbound message left a contextToken.") {
            ListRow("Channel id", subtitle = config.id, first = true, chevron = false)
            ListRow(
                "Bound for owner delivery",
                subtitle = if (connectEnabled && token.isNotBlank()) "Yes — gateway + outbox deliver to this owner chat." else "No",
                chevron = false,
            )
        }
        // P199: group-mention switches (Telegram/Discord/Slack; WeChat is private-only).
        if (config.id != ChannelCatalog.WECHAT) {
            val runtime = remember(config.id) { ShiinaChannels.runtimeFor(context, config.id) }
            val policy by runtime?.groupPolicy?.collectAsState() ?: remember { mutableStateOf(ChannelGroupPolicy()) }
            GroupLabel("Groups")
            GroupCard(note = "Off by default: only the owner's private chat is read. Turning mentions on lets the gateway also take @Shiina messages in groups (owner-only unless “anyone” is on); other people's turns get a short notice instead of a task unless phone tasks are allowed.") {
                GroupSwitchRow("Reply to owner @mentions in groups", policy.allowGroupMentions, first = true) { on ->
                    val next = policy.copy(allowGroupMentions = on)
                    runtime?.setGroupPolicy(next)
                }
                GroupSwitchRow("Reply to anyone's @mentions", policy.allowAnyone) { on ->
                    runtime?.setGroupPolicy(policy.copy(allowAnyone = on))
                }
                GroupSwitchRow("Let others use phone tasks", policy.allowNonOwnerPhoneTasks) { on ->
                    runtime?.setGroupPolicy(policy.copy(allowNonOwnerPhoneTasks = on))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

/** P199 group-switch row: label left, switch right (matches Connect row). */
@Composable
private fun GroupSwitchRow(label: String, checked: Boolean, first: Boolean = false, onChange: (Boolean) -> Unit) {
    val colors = LocalShiinaColors.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = ShiinaType.Body, color = colors.ink, modifier = Modifier.weight(1f))
        ShiinaSwitch(checked, onChange)
    }
}

@Composable
private fun ChannelTextField(
    label: String,
    value: String,
    secret: Boolean = false,
    onChange: (String) -> Unit,
) {
    val c = LocalShiinaColors.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(label, style = ShiinaType.Caption, color = c.ink3)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = ShiinaType.Body.copy(color = c.ink),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
    }
}
