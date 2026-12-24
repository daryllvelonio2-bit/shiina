package com.example.shiina.channels

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.example.shiina.exporting.ExportShare
import com.example.shiina.files.ShareFileExporter
import com.example.shiina.settings.LinkResult
import com.example.shiina.settings.SettingsLinks
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ProgressDots
import com.example.shiina.ui.components.RowPill
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.components.ShiinaTextField
import com.example.shiina.ui.components.ValueRow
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

/**
 * Editor stepper (checklist #97): 1 Credentials -> 2 Connect & pair -> 3
 * Delivery & groups, with the test last (3b). Only the first incomplete step
 * is expanded; completed steps collapse into a tappable summary row. Steps
 * are computed from the same live fields the gates used, never stored.
 *
 * Guardrails kept from the flat editor: no auto-enable Connect on save
 * (explicit toggle only), token/appToken stay PasswordVisualTransformation
 * fields, pairing codes stay explicit text, the flat Save/Save-and-back
 * actions remain, and Test reachability only needs a token entered
 * (IMP-098; Slack also needs both tokens) -- WeChat follows its QR/state
 * flow instead. Save restarts a running monitor so edited credentials
 * take effect without a manual Connect toggle.
 */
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
    // IMP-097: transient feedback for the pairing Copy/Open/Share pills below.
    var pairingActionLine by remember(config.id) { mutableStateOf("") }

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

    // Step completeness from live fields (computed, never stored).
    val isWechat = config.id == ChannelCatalog.WECHAT
    val isSlack = config.id == ChannelCatalog.SLACK
    val credsDone = if (isWechat) {
        // WeChat needs no typed token; its QR flow lives in step 2.
        pairingState is ChannelPairingState.Done ||
            ownerChatId.isNotBlank() || config.token.isNotBlank() || config.hasToken
    } else if (isSlack) {
        token.isNotBlank() && appToken.isNotBlank()
    } else {
        token.isNotBlank()
    }
    val step1Done = credsDone
    val step2Done = when {
        isWechat -> credsDone // QR link done (or an existing binding)
        else -> connectEnabled && ownerChatId.isNotBlank()
    }
    val step1Summary = when {
        isWechat && step1Done -> "QR linked · ${ownerChatId.ifBlank { config.ownerChatId }}"
        isSlack -> "Bot token ···${token.trim().takeLast(4)} · app token ···${appToken.trim().takeLast(4)}"
        else -> "Token ···${token.trim().takeLast(4)}"
    }
    val step2Summary = when {
        isWechat -> "QR linked"
        connectEnabled && ownerChatId.isNotBlank() -> "Connect on · owner ${ownerChatId.trim()}"
        connectEnabled -> "Connect on · no owner chat"
        else -> "Connect off"
    }

    // Which step is expanded by default: first incomplete, else the open one.
    var expandedStep by remember(config.id) {
        mutableStateOf(
            when {
                !step1Done -> 1
                !step2Done -> 2
                else -> 3
            }
        )
    }
    // Manual expand/collapse only (never a LaunchedEffect on completion, so a
    // deliberately opened step is not yanked away). Tap a collapsed row -> open
    // it; tap an open step's header -> collapse it. Completed steps show as a
    // one-line summary row; the first incomplete step is expanded.
    fun toggleStep(step: Int) {
        expandedStep = if (expandedStep == step) 0 else step
    }

    val runtime = remember(config.id) { ShiinaChannels.runtimeFor(context, config.id) }
    val groupPolicy by runtime?.groupPolicy?.collectAsState() ?: remember { mutableStateOf(ChannelGroupPolicy()) }
    // IMP-098: live gateway state (same StateFlow the channel list reads).
    val gatewayState = runtime?.state?.collectAsState()?.value

    fun saveCredentials() {
        onSaved(snapshot())
        // IMP-098: edited credentials only take effect once the running
        // monitor restarts on them; restartMonitor() no-ops when Connect
        // is off or no monitor is active, so this never auto-enables.
        runCatching { runtime?.restartMonitor() }
            .exceptionOrNull()?.let { connectLine = "Saved, but the gateway did not restart: ${it.message ?: it::class.simpleName ?: "failed"}" }
    }

    PlainPage(title = config.label, onBack = onBack) {
        GroupLabel("Status")
        GroupCard(note = "Saved state only except the gateway row, which is live. \u201cReady to test\u201d means a token is stored and connect is on \u2014 it is not a live gateway connection.") {
            ListRow(config.statusLine, subtitle = "Last test: ${config.probeLine}", icon = ShiinaIcons.Link, first = true, chevron = false)
            ListRow(
                "Gateway",
                subtitle = when (val gs = gatewayState) {
                    is ChannelConnectionState.Failed -> "Gateway failed: ${gs.message.ifBlank { "unknown error" }}"
                    else -> config.gatewayLine(gs?.let { it::class.simpleName })
                },
                chevron = false,
                value = when (gatewayState) {
                    is ChannelConnectionState.Connected -> "Connected"
                    is ChannelConnectionState.Connecting -> "Connecting"
                    is ChannelConnectionState.Failed -> "Failed"
                    is ChannelConnectionState.Off -> "Off"
                    is ChannelConnectionState.NeedsBinding -> "Needs pairing"
                    null -> null
                },
            )
            ListRow("Last test message", subtitle = config.sendLine, chevron = false)
        }
        ProgressDots(
            current = when {
                !step1Done -> 0
                !step2Done -> 1
                else -> 2
            },
            total = 3,
        )
        Spacer(Modifier.height(8.dp))

        // ---- Step 1: Credentials -------------------------------------------------
        GroupLabel("Step 1 of 3 \u00b7 Credentials")
        if (!step1Done || expandedStep == 1) {
            GroupCard(note = "The token is sealed with the Android keystore before it is saved (never stored in plain text). Owner chat is the bound chat Shiina would deliver to (ChannelOwnerPort semantics).") {
                if (isWechat) {
                    Text(
                        "Link by QR in step 2 \u2014 the token field is not used for WeChat. The QR-issued token is sealed on this phone.",
                        style = ShiinaType.Caption,
                        color = colors.ink3,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                } else {
                    ChannelTextField(ChannelCatalog.tokenHint(config.id) + " (stored encrypted)", token, secret = true) { token = it }
                    if (isSlack) {
                        ChannelTextField("App token (xapp-\u2026, Socket Mode; stored encrypted)", appToken, secret = true) { appToken = it }
                    }
                }
                ChannelTextField(ChannelCatalog.ownerChatHint(config.id), ownerChatId) { ownerChatId = it }
                ShiinaButton(
                    text = "Save",
                    large = false,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    onClick = { saveCredentials() },
                )
                ShiinaButton(
                    text = "Save and back",
                    large = false,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    onClick = {
                        saveCredentials()
                        onBack()
                    },
                )
                if (step1Done) {
                    ShiinaButton(
                        text = "Done \u2014 continue",
                        large = false,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                        onClick = { expandedStep = 2 },
                    )
                }
            }
        } else {
            GroupCard {
                ListRow(
                    title = "Credentials",
                    subtitle = step1Summary,
                    icon = ShiinaIcons.Link,
                    first = true,
                    chevron = false,
                    value = "Done",
                    onClick = { toggleStep(1) },
                )
            }
        }

        // ---- Step 2: Connect & pair ---------------------------------------------
        GroupLabel("Step 2 of 3 \u00b7 Connect & pair")
        if (!step2Done || expandedStep == 2) {
            GroupCard(
                note = when (config.id) {
                    ChannelCatalog.TELEGRAM -> "Verify the token, then send the shown /start code to the bot in the private chat that should own Shiina. Only that chat is bound \u2014 pairing is what sets the owner above for you."
                    ChannelCatalog.DISCORD -> "Verify the token, add the bot from the invite, then DM it the shown code. Only that DM becomes the owner."
                    ChannelCatalog.SLACK -> "Verify both tokens, then DM the bot the shown code in Slack. Only that DM becomes the owner. The app token above is required for Socket Mode."
                    ChannelCatalog.WECHAT -> "Link by QR: scan with WeChat's camera. The QR-issued token is sealed on this phone; the token field above is not used for WeChat."
                    else -> "Verify, then send the shown code to the bot."
                },
            ) {
                // Connect toggle (explicit only; never auto-enabled on save).
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Connect", style = ShiinaType.Body, color = colors.ink)
                        Text(
                            "Starts this channel's gateway (and its keep-alive service) when saved with a bound owner. Owner messages run as full tasks; replies and screenshots come back here. A bare \u201c1\u201d approves a pending call/reset confirmation.",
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
                val captionMod = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                when (val s = pairingState) {
                    ChannelPairingState.Idle -> Text(
                        "Not pairing right now.",
                        style = ShiinaType.Caption, color = colors.ink3, modifier = captionMod,
                    )
                    ChannelPairingState.Working -> Text(
                        "Working\u2026 verifying with the vendor.",
                        style = ShiinaType.Caption, color = colors.ink, modifier = captionMod,
                    )
                    is ChannelPairingState.Waiting -> {
                        Text(s.instruction, style = ShiinaType.Caption, color = colors.ink, modifier = captionMod)
                        // IMP-097: scannable WeChat QR (qrContent) + 1-tap Copy/Open for
                        // the /start, Discord and Slack pairing codes and links.
                        if (s.qrContent.isNotBlank()) {
                            val qrBitmap = remember(s.qrContent) { QrCodeBitmap.bitmap(s.qrContent) }
                            if (qrBitmap != null) {
                                Box(
                                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Image(
                                        bitmap = qrBitmap.asImageBitmap(),
                                        contentDescription = "WeChat pairing QR code. Scan it in WeChat to link.",
                                        modifier = Modifier.size(220.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(androidx.compose.ui.graphics.Color.White)
                                            .semantics { contentDescription = "WeChat pairing QR code. Scan it in WeChat to link." },
                                    )
                                }
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                ) {
                                    RowPill("Copy link", onClick = {
                                        val ok = ExportShare.copyToClipboard(context, "WeChat pairing link", s.qrContent)
                                        pairingActionLine = if (ok) "WeChat pairing link copied." else "Could not copy the pairing link."
                                    })
                                    RowPill("Share QR", onClick = {
                                        val scope = scope
                                        scope.launch {
                                            val bmp = QrCodeBitmap.bitmap(s.qrContent, modulePx = 16)
                                            if (bmp == null) {
                                                pairingActionLine = "This pairing link is too long for a QR code. Use Copy link instead."
                                            } else {
                                                val png = withContext(Dispatchers.IO) {
                                                    val dir = java.io.File(context.cacheDir, "exports").apply { mkdirs() }
                                                    val file = java.io.File(dir, "wechat-pairing-qr.png")
                                                    java.io.FileOutputStream(file).use { out ->
                                                        bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                                                    }
                                                    file
                                                }
                                                val intent = ShareFileExporter.shareIntent(context, png)
                                                if (intent == null) {
                                                    pairingActionLine = "Sharing is unavailable on this build."
                                                } else {
                                                    context.startActivity(
                                                        android.content.Intent.createChooser(intent, "Share WeChat QR code"),
                                                    )
                                                }
                                            }
                                        }
                                    })
                                }
                            } else {
                                ValueRow(
                                    title = "WeChat pairing link",
                                    value = s.qrContent,
                                    onCopy = {
                                        val ok = ExportShare.copyToClipboard(context, "WeChat pairing link", s.qrContent)
                                        pairingActionLine = if (ok) "WeChat pairing link copied." else "Could not copy the pairing link."
                                    },
                                )
                            }
                        }
                        if (s.code.isNotBlank()) {
                            // Pairing code is an explicit credential: shown in plain text on purpose.
                            val startCommand = if (config.id == ChannelCatalog.TELEGRAM) "/start ${s.code}" else s.code
                            ValueRow(
                                title = "Code",
                                value = s.code,
                                shown = startCommand,
                                onCopy = {
                                    val ok = ExportShare.copyToClipboard(context, "Pairing code", startCommand)
                                    pairingActionLine = if (ok) "Pairing code copied. Send it to the bot." else "Could not copy the pairing code."
                                },
                            )
                        }
                        if (s.inviteUrl.isNotBlank()) {
                            ValueRow(
                                title = "Invite",
                                value = s.inviteUrl,
                                onCopy = {
                                    val ok = ExportShare.copyToClipboard(context, "Invite link", s.inviteUrl)
                                    pairingActionLine = if (ok) "Invite link copied." else "Could not copy the invite link."
                                },
                                more = {
                                    if (SettingsLinks.isHttpUrl(s.inviteUrl)) {
                                        RowPill("Open", onClick = { SettingsLinks.open(context, LinkResult.OpenUrl(s.inviteUrl)) })
                                    }
                                },
                            )
                        }
                        if (s.dmUrl.isNotBlank()) {
                            ValueRow(
                                title = "DM",
                                value = s.dmUrl,
                                onCopy = {
                                    val ok = ExportShare.copyToClipboard(context, "DM link", s.dmUrl)
                                    pairingActionLine = if (ok) "DM link copied." else "Could not copy the DM link."
                                },
                                more = {
                                    if (SettingsLinks.isHttpUrl(s.dmUrl)) {
                                        RowPill("Open", onClick = { SettingsLinks.open(context, LinkResult.OpenUrl(s.dmUrl)) })
                                    }
                                },
                            )
                        }
                        if (pairingActionLine.isNotBlank()) {
                            Text(
                                pairingActionLine,
                                style = ShiinaType.Caption, color = colors.ink3, modifier = captionMod,
                            )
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
                if (step2Done) {
                    ShiinaButton(
                        text = "Done \u2014 continue",
                        large = false,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                        onClick = { expandedStep = 3 },
                    )
                }
            }
        } else {
            GroupCard {
                ListRow(
                    title = "Connect & pair",
                    subtitle = step2Summary,
                    icon = ShiinaIcons.Link,
                    first = true,
                    chevron = false,
                    value = "Done",
                    onClick = { toggleStep(2) },
                )
            }
        }

        // ---- Step 3: Delivery & groups -------------------------------------------
        GroupLabel("Step 3 of 3 \u00b7 Delivery & groups")
        GroupCard(note = "Core ChannelOwnerPort delivers task results to bound owner chats by channel id (most-recently-active bound channel = default) via channel_send_owner during agent tasks, through the durable outbox \u2014 the same binding this editor maintains. WeChat delivers once a recent inbound message left a contextToken.") {
            ListRow("Channel id", subtitle = config.id, first = true, chevron = false)
            ListRow(
                "Bound for owner delivery",
                subtitle = if (connectEnabled && token.isNotBlank()) "Yes \u2014 gateway + outbox deliver to this owner chat." else "No",
                chevron = false,
            )
        }
        // P199: group-mention switches (Telegram/Discord/Slack; WeChat is private-only).
        if (!isWechat) {
            GroupCard(note = "Off by default: only the owner's private chat is read. Turning mentions on lets the gateway also take @Shiina messages in groups (owner-only unless \u201canyone\u201d is on); other people's turns get a short notice instead of a task unless phone tasks are allowed.") {
                GroupSwitchRow("Reply to owner @mentions in groups", groupPolicy.allowGroupMentions, first = true) { on ->
                    val next = groupPolicy.copy(allowGroupMentions = on)
                    runtime?.setGroupPolicy(next)
                }
                GroupSwitchRow("Reply to anyone's @mentions", groupPolicy.allowAnyone, enabled = groupPolicy.allowGroupMentions) { on ->
                    runtime?.setGroupPolicy(groupPolicy.copy(allowAnyone = on))
                }
                GroupSwitchRow("Let others use phone tasks", groupPolicy.allowNonOwnerPhoneTasks, enabled = groupPolicy.allowGroupMentions) { on ->
                    runtime?.setGroupPolicy(groupPolicy.copy(allowNonOwnerPhoneTasks = on))
                }
            }
        }

        // ---- Test (kept last, inside the final step) ------------------------------
        GroupLabel("Test")
        GroupCard(note = "The test button asks the vendor's own API whether it is reachable. A 401 means the token was rejected. Reachable is never shown as connected.") {
            ShiinaButton(
                text = if (busy) "Testing\u2026" else "Test reachability",
                large = false,
                // IMP-098: reachable with just a token entered (Slack: both tokens).
                enabled = !busy && when (config.id) {
                    ChannelCatalog.WECHAT -> true
                    ChannelCatalog.SLACK -> token.isNotBlank() && appToken.isNotBlank()
                    else -> token.isNotBlank()
                },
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
            if (!connectEnabled && token.isBlank() && !isWechat) {
                Text(
                    "Enter a token above to enable testing \u2014 Connect can stay off.",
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
            if (isWechat) {
                Text(
                    "WeChat test sends go through the gateway once bound by QR and a recent inbound message leaves a contextToken; the probe below only proves the ilink host answers.",
                    style = ShiinaType.Caption,
                    color = colors.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            } else {
                ShiinaButton(
                    text = if (busy) "Sending\u2026" else "Send test message",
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
        Spacer(Modifier.height(8.dp))
    }
}

/** P199 group-switch row: label left, switch right (matches Connect row). */
@Composable
private fun GroupSwitchRow(label: String, checked: Boolean, first: Boolean = false, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val colors = LocalShiinaColors.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = ShiinaType.Body, color = colors.ink, modifier = Modifier.weight(1f))
        ShiinaSwitch(checked, onChange, enabled = enabled)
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
        ShiinaTextField(
            value = value,
            onValueChange = onChange,
            secret = secret,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
    }
}
