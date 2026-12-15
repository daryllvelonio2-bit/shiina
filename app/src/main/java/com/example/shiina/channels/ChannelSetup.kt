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
 * status derives ONLY from persisted config in [ChannelStore]
 * (`filesDir/channels/channels.json`, tokens sealed) plus timestamped probe
 * results — never a fake "connected" state.
 *
 * The connect toggle is persisted and gates only the on-demand probe/send
 * actions in this UI. It does not start any gateway, socket or polling:
 * that host runtime (core `TelegramRuntime`/`DiscordGateway`/`SlackSocket`/
 * WeChat keep-alive + `ChannelOwnerPort` delivery) is not wired app-side,
 * and the page says so.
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
fun ChannelSetupRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    var configs by remember(context) { mutableStateOf(ChannelStore.loadAll(context)) }
    var selectedId by remember { mutableStateOf<String?>(null) }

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
        GroupCard(note = "Status comes from what is saved on this phone plus the last test result below. Nothing here connects in the background: the connect toggle only enables the test buttons in each channel's editor until the host gateway runtime is wired.") {
            com.example.shiina.settings.SettingsPrefs.channels(context).forEachIndexed { i, known ->
                val config = configs.firstOrNull { it.id == known.id }
                ListRow(
                    title = known.label,
                    subtitle = listOfNotNull(
                        config?.statusLine,
                        config?.takeIf { it.lastProbeAtMs > 0 }?.probeLine,
                    ).joinToString(" · ").ifBlank { "Not set up" },
                    icon = ShiinaIcons.Link,
                    first = i == 0,
                    value = when {
                        config == null || (config.token.isBlank() && !config.hasToken) -> "Not set up"
                        !config.connectEnabled -> "Saved"
                        else -> "Ready to test"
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
    var ownerChatId by remember(config.id) { mutableStateOf(config.ownerChatId) }
    var connectEnabled by remember(config.id) { mutableStateOf(config.connectEnabled) }
    var busy by remember(config.id) { mutableStateOf(false) }
    var liveProbeLine by remember(config.id) { mutableStateOf("") }
    var liveSendLine by remember(config.id) { mutableStateOf("") }

    fun snapshot(): ChannelConfig = config.copy(
        token = token.trim(),
        hasToken = token.isNotBlank(),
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
            ChannelTextField(ChannelCatalog.ownerChatHint(config.id), ownerChatId) { ownerChatId = it }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Connect", style = ShiinaType.Body, color = colors.ink)
                    Text(
                        "Gates the test buttons on this page only. No background gateway runs yet.",
                        style = ShiinaType.Caption,
                        color = colors.ink3,
                    )
                }
                ShiinaSwitch(connectEnabled, { connectEnabled = it })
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
                    ChannelProbe.wechatSendUnavailableLine(),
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
        GroupCard(note = "Core ChannelOwnerPort delivers task results to bound owner chats by channel id (first bound = default) via channel_send_owner during agent tasks. This editor maintains that binding. WeChat has no send path yet (missing channelVersion + live contextToken).") {
            ListRow("Channel id", subtitle = config.id, first = true, chevron = false)
            ListRow(
                "Bound for owner delivery",
                subtitle = if (connectEnabled && token.isNotBlank()) "Yes — in this UI's binding. Runtime delivery needs host wiring." else "No",
                chevron = false,
            )
        }
        Spacer(Modifier.height(8.dp))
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
