package com.example.shiina.mcpbridge

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.shiina.companion.CompanionSection
import com.example.shiina.core.remote.OAuthClientInfo
import com.example.shiina.core.remote.RemoteStage
import com.example.shiina.core.remote.TokenClientInfo
import com.example.shiina.core.remote.TokenClients
import com.example.shiina.remoteapp.RemoteHostHolder
import com.example.shiina.remoteapp.RemoteHostStart
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.settings.SettingsState
import com.example.shiina.settings2.SettingsFocusKey
import com.example.shiina.setup.copyToClipboard
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RowDangerText
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.components.settingsFocus
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Connect hub — the one surface for reaching Shiina from outside the phone.
 * Clean design (use-from-other-ai-design.html):
 * 1. master switch row (the switch IS start/stop; canonical pref =
 *    `SettingsPrefs.connectComputer`, legacy `ComputerPrefs` read-once
 *    fallback) with a one-line status under it,
 * 2. ONE "Copy connect info" button (address + header + token + rules via
 *    `holder.connectMessage(token)`; the token still rotates per copy),
 * 3. Connected AIs list,
 * 4. three expandable rows (CLI companion / USB+Wi-Fi / gateway relay) —
 *    each expands its existing section in place, nothing lost,
 * 5. "More": server details, task log, capabilities.
 * Stores/tokens/holder logic are unchanged; only layout collapsed.
 * [focusKey] (`remote_device_access` / `mcp_history`) auto-expands the
 * matching area on entry.
 */
@Composable
fun ConnectHubRoot(
    onBack: () -> Unit,
    remoteHost: RemoteHostHolder?,
    onOpenTaskLog: (() -> Unit)? = null,
    settingsState: SettingsState? = null,
    focusKey: String? = null,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()

    var prefOn by remember(context) {
        mutableStateOf(
            SettingsPrefs.getConnectComputer(context) || ComputerPrefs.accessEnabled(context),
        )
    }
    var stage by remember(context) { mutableStateOf<RemoteStage?>(null) }
    var hostTick by remember { mutableStateOf(0) }
    var hostBusy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var copyToken by remember(remoteHost) { mutableStateOf(remoteHost?.newToken()) }
    var moreExpanded by remember(focusKey) { mutableStateOf(focusKey == SettingsFocusKey.MCP_HISTORY) }

    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                prefOn = SettingsPrefs.getConnectComputer(context) ||
                    ComputerPrefs.accessEnabled(context)
                stage = remoteHost?.remoteStage()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    fun restartAfterConfigChange() {
        val host = remoteHost ?: return
        scope.launch {
            withContext(Dispatchers.IO) {
                if (host.running) {
                    host.stop()
                    host.start()
                }
            }
            hostTick++
        }
    }

    fun setOn(on: Boolean) {
        val host = remoteHost
        if (hostBusy || host == null) {
            prefOn = !on
            return
        }
        prefOn = on
        SettingsPrefs.setConnectComputer(context, on)
        settingsState?.connectComputer = on
        hostBusy = true
        scope.launch {
            if (on) {
                val result = withContext(Dispatchers.IO) { host.start() }
                message = when (result) {
                    is RemoteHostStart.Started -> "Server started on port ${result.port}."
                    is RemoteHostStart.AlreadyRunning -> "Server already running on port ${result.port}."
                    is RemoteHostStart.Refused -> "Not started: ${result.message}"
                    is RemoteHostStart.BindFailed -> "Bind failed: ${result.message}"
                }
                if (result is RemoteHostStart.Refused || result is RemoteHostStart.BindFailed) {
                    prefOn = false
                    SettingsPrefs.setConnectComputer(context, false)
                    settingsState?.connectComputer = false
                }
            } else {
                withContext(Dispatchers.IO) { host.stop() }
                message = "Server stopped."
            }
            hostTick++
            stage = host.remoteStage()
            hostBusy = false
        }
    }

    var hubFocusY by remember { mutableStateOf<Float?>(null) }

    PlainPage(title = "Use from other AIs", onBack = onBack, focusKey = focusKey, focusTargetY = hubFocusY) {
        // 1 · Master switch + one-line status (switch IS start/stop).
        GroupCard(
            modifier = Modifier.settingsFocus(SettingsFocusKey.REMOTE_DEVICE_ACCESS, focusKey, { hubFocusY = it }),
        ) {
            @Suppress("UNUSED_EXPRESSION") hostTick
            val statusLine = when {
                remoteHost == null -> "No server on this page"
                hostBusy -> "Working\u2026"
                remoteHost.running -> "Running \u00B7 port ${remoteHost.boundPort}"
                prefOn -> "On \u2014 start needed"
                else -> "Stopped"
            }
            val failed = message != null &&
                (message!!.startsWith("Not started") || message!!.startsWith("Bind failed"))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Other devices & AIs", style = ShiinaType.Body, color = c.ink)
                    Text(
                        message ?: statusLine,
                        style = ShiinaType.Caption,
                        color = if (failed) c.bad else c.ink3,
                    )
                }
                ShiinaSwitch(prefOn, enabled = !hostBusy && remoteHost != null, onCheckedChange = { setOn(it) })
            }
        }

        if (remoteHost == null) {
            Spacer(Modifier.height(16.dp))
            GroupCard {
                ListRow(
                    "No server holder was passed to this page",
                    subtitle = "When Shiina mounts it here, connect info and connected AIs appear.",
                    first = true,
                    chevron = false,
                )
            }
            WaysInSection(remoteHost = null, onMessage = { message = it }, onHostRestart = { restartAfterConfigChange() })
            FooterNote("Switches are re-read from the device when this page resumes.")
            return@PlainPage
        }

        // 2 · ONE copy button: address + header + token + rules.
        Spacer(Modifier.height(16.dp))
        val copyUrl = remoteHost.publicMcp()
            ?: if (remoteHost.running) "http://127.0.0.1:${remoteHost.boundPort}${RemoteHostHolder.protocolPath}" else null
        ShiinaButton(
            "Copy connect info",
            {
                val token = copyToken
                if (token != null && copyUrl != null) {
                    copyToClipboard(context, "Shiina connect info", remoteHost.connectMessage(token))
                    remoteHost.issueToken(token, TokenClients.FROM_MESSAGE)
                    copyToken = remoteHost.newToken()
                    message = "Copied. That token now works; the next copy gets a new one."
                } else {
                    message = "No address yet \u2014 turn on the switch above first."
                }
            },
            enabled = copyUrl != null,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "Pastes server address, header and token for the other AI.",
            style = ShiinaType.Caption, color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )

        // 3 · Connected AIs.
        ConnectedAisCard(holder = remoteHost, onMessage = { message = it })

        // 4 · Ways in (expand in place).
        WaysInSection(
            remoteHost = remoteHost,
            onMessage = { message = it },
            onHostRestart = { restartAfterConfigChange() },
        )

        // 5 · More: server details, task log, capabilities.
        Spacer(Modifier.height(16.dp))
        GroupCard {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().clickable { moreExpanded = !moreExpanded }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("More", style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
                    Text("\u203A", style = ShiinaType.Caption, color = c.ink3)
                }
                if (moreExpanded) {
                    @Suppress("UNUSED_EXPRESSION") hostTick
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text("Server \u00B7 ${if (remoteHost.running) "Running" else "Stopped"}", style = ShiinaType.Caption, color = c.ink2)
                        Text("Port \u00B7 ${if (remoteHost.running) remoteHost.boundPort else "\u2014"}", style = ShiinaType.Caption, color = c.ink2)
                        Text("Recent clients (10 min) \u00B7 ${remoteHost.activity.recentClients}", style = ShiinaType.Caption, color = c.ink2)
                        Text(
                            "Last request \u00B7 ${remoteHost.activity.lastRequestAtMs?.let { formatHubTime(it) } ?: "None yet"}",
                            style = ShiinaType.Caption, color = c.ink2,
                        )
                        Text("Remote path \u00B7 ${stage?.let { RemoteStage.label(it) } ?: "\u2014"}", style = ShiinaType.Caption, color = c.ink2)
                    }
                    if (onOpenTaskLog != null) {
                        GroupCard(
                            modifier = Modifier.settingsFocus(SettingsFocusKey.MCP_HISTORY, focusKey, { hubFocusY = it }),
                        ) {
                            ListRow(
                                "Computer task log",
                                subtitle = "Tasks a computer started on this phone",
                                first = true,
                                onClick = onOpenTaskLog,
                            )
                        }
                    }
                    val caps = remoteHost.capabilities().filter { it.served }
                    if (caps.isEmpty()) {
                        Text(
                            "Nothing is served yet.",
                            style = ShiinaType.Caption, color = c.ink2,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    } else {
                        caps.forEach { row ->
                            Text(
                                "${row.label} \u2014 ${row.detail}",
                                style = ShiinaType.Caption, color = c.ink2,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The three ways in, each expanding its existing section in place. */
@Composable
private fun WaysInSection(
    remoteHost: RemoteHostHolder?,
    onMessage: (String?) -> Unit,
    onHostRestart: () -> Unit,
) {
    GroupLabel("Ways in")
    ExpandableRow("From a computer (CLI)", "Token, install commands, probe") {
        CompanionSection(onMessage = onMessage, onHostRestart = onHostRestart)
    }
    ExpandableRow("From a computer (USB / Wi-Fi)", "Developer options \u00B7 USB debugging \u00B7 pairing") {
        ComputerSection()
    }
    ExpandableRow("Gateway (relay)", "Self-hosted relay pairing") {
        RelaySection(remoteHost = remoteHost, onMessage = onMessage)
    }
}

/** One collapsed/expanded row: header tap toggles the section body. */
@Composable
private fun ExpandableRow(title: String, subtitle: String, content: @Composable () -> Unit) {
    val c = LocalShiinaColors.current
    var expanded by remember(title) { mutableStateOf(false) }
    GroupCard {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = ShiinaType.Body, color = c.ink)
                    Text(subtitle, style = ShiinaType.Caption, color = c.ink3)
                }
                Text(if (expanded) "\u2304" else "\u203A", style = ShiinaType.Caption, color = c.ink3)
            }
            if (expanded) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    content()
                }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
}

/** Connected AIs list (OAuth grants + token clients), one card. */
@Composable
private fun ConnectedAisCard(holder: RemoteHostHolder, onMessage: (String?) -> Unit) {
    val oauthClients by holder.oauth.clients.collectAsState()
    val tokenClients by holder.tokenClients.clients.collectAsState()
    GroupLabel("Connected AIs")
    GroupCard {
        val ais = connectedAis(oauthClients, tokenClients)
        if (ais.isEmpty()) {
            ListRow("None yet", first = true, chevron = false)
        } else {
            ais.forEachIndexed { i, ai ->
                ListRow(
                    title = ai.label,
                    subtitle = ai.detail,
                    first = i == 0,
                    chevron = false,
                    trailing = {
                        RowDangerText("Remove", {
                            when (ai.kind) {
                                ConnectedAiKind.Oauth -> {
                                    holder.oauth.remove(ai.id)
                                    onMessage("That AI's grant was revoked; it has to authorize again.")
                                }
                                ConnectedAiKind.Token -> {
                                    holder.removeTokenClient(ai.id)
                                    onMessage("That AI's token no longer works.")
                                }
                            }
                        })
                    },
                )
            }
        }
    }
    Spacer(Modifier.height(8.dp))
}

private enum class ConnectedAiKind { Oauth, Token }

private class ConnectedAi(val id: String, val kind: ConnectedAiKind, val label: String, val detail: String)

private fun connectedAis(
    oauth: List<OAuthClientInfo>,
    tokens: List<TokenClientInfo>,
): List<ConnectedAi> =
    oauth.map { client ->
        ConnectedAi(
            client.id,
            ConnectedAiKind.Oauth,
            client.name.ifBlank { "Authorized AI" },
            "${client.host} \u00B7 authorized with a code \u00B7 added ${agoLabel(client.approvedAt)}",
        )
    } + tokens.map { client ->
        ConnectedAi(
            client.id,
            ConnectedAiKind.Token,
            client.name.ifBlank { "Unnamed AI" },
            "${client.via.name} \u00B7 last used ${agoLabel(client.lastAt)}",
        )
    }

private fun agoLabel(atMs: Long): String {
    val minutes = ((System.currentTimeMillis() - atMs) / 60_000).coerceAtLeast(0)
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> "${minutes}m ago"
        minutes < 1440 -> "${minutes / 60}h ago"
        else -> "${minutes / 1440}d ago"
    }
}

private fun formatHubTime(ms: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
