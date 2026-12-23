package com.example.shiina.companion

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.unit.dp
import com.example.shiina.BuildConfig
import com.example.shiina.remoteapp.RemoteHostHolder
import com.example.shiina.remoteapp.RemoteHostStart
import com.example.shiina.setup.copyToClipboard
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * P205 — CLI + Skill companion page (groundwork).
 *
 * Real: token generate/rotate via [CompanionPrefs], documented
 * install/update/remove commands ([CompanionInstall], tag = app
 * `VERSION_NAME`), copy-to-clipboard (`setup.copyToClipboard`), and a real
 * reachability probe ([CompanionProbe] GET `/api/v1`).
 * Server hosting: ShiinaApp holds the one [RemoteHostHolder] over the
 * live ChatState (`companion/ChatRemoteTasks` bridge) and mounts it here
 * as [remoteHost]; the Local server card then shows real running/port/
 * activity state with Start/Stop buttons (holder refuses honestly while
 * no token exists). Without a holder the card says so plainly. Probe
 * success never claims a task ran.
 */
@Composable
fun CompanionRoot(
    onBack: () -> Unit,
    remoteHost: RemoteHostHolder? = null,
    onOpenRelay: (() -> Unit)? = null,
    onOpenComputer: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    var config by remember(context) { mutableStateOf(CompanionPrefs.load(context)) }
    var probing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    // Holder state is plain vals on RemoteHostHolder; hostTick forces a
    // recompose read after Start/Stop so the card shows the real verdict.
    var hostTick by remember { mutableStateOf(0) }
    var hostBusy by remember { mutableStateOf(false) }
    val tag = "v${BuildConfig.VERSION_NAME}"

    PlainPage(title = "CLI + Skill companion", onBack = onBack) {
        GroupLabel("Access token")
        GroupCard {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(
                    "Token: ${CompanionPrefs.masked(config.token)}",
                    style = ShiinaType.Body, color = c.ink,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "The CLI/Skill talks to this phone's HTTP task API (/api/v1) " +
                        "with this bearer token. Generate one, put it in the " +
                        "computer's token file, and never reuse a token you pasted elsewhere.",
                    style = ShiinaType.Hint, color = c.ink3,
                )
                Spacer(Modifier.height(10.dp))
                Row {
                    ShiinaButton(
                        if (config.token == null) "Generate token" else "Copy token",
                        {
                            if (config.token == null) {
                                val t = CompanionPrefs.ensureToken(context)
                                config = CompanionPrefs.load(context)
                                message = "Token generated (${CompanionPrefs.masked(t)}). Copy it to the computer."
                            } else {
                                copyToClipboard(context, "Shiina companion token", config.token.orEmpty())
                                message = "Token copied to the clipboard."
                            }
                        },
                        large = false, modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    ShiinaButton(
                        "Rotate",
                        {
                            if (config.token != null) {
                                CompanionPrefs.rotateToken(context)
                                config = CompanionPrefs.load(context)
                                message = "Token rotated. Old clients no longer authenticate."
                            }
                        },
                        large = false, enabled = config.token != null,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (message != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(message!!, style = ShiinaType.Caption, color = c.ink2)
                }
            }
        }

        GroupLabel("Transport health")
        GroupCard {
            // IMP-163: readiness from live checks only — token present,
            // host running, bound port, served capabilities. No stored
            // claims; every row recomputes on (re)entry.
            @Suppress("UNUSED_EXPRESSION") hostTick
            val caps = remoteHost?.capabilities()
            val rows = listOf(
                "Token" to if (config.token != null) "Ready" else "Not generated",
                "Host" to if (remoteHost?.running == true) "Running (port ${remoteHost.boundPort})" else "Stopped",
                "History + console" to if (caps != null) "Served" else "Host not mounted",
                "LAN bind" to if (config.lanEnabled) "All interfaces (private peers)" else "Loopback only",
            )
            rows.forEachIndexed { idx, (label, value) ->
                ListRow(label, value = value, first = idx == 0, chevron = false)
            }
        }

        GroupLabel("Status")
        GroupCard {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("LAN access", style = ShiinaType.Body, color = c.ink)
                    Text(
                        "Bind all interfaces (private-address peers only) instead of loopback only.",
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                }
                ShiinaSwitch(config.lanEnabled, onCheckedChange = { on ->
                    scope.launch {
                        val serverWasRunning = remoteHost?.running == true
                        withContext(Dispatchers.IO) {
                            CompanionPrefs.setLanEnabled(context, on)
                            if (serverWasRunning) {
                                remoteHost?.stop()
                                remoteHost?.start()
                            }
                        }
                        config = CompanionPrefs.load(context)
                        hostTick++
                        message = if (serverWasRunning) {
                            "LAN access ${if (on) "on" else "off"}; server restarted to apply it."
                        } else {
                            "LAN access ${if (on) "on" else "off"}; applies when the server next starts."
                        }
                    }
                })
            }
            // IMP-102: port editor + live LAN URL. Port edits validate to
            // 1024..65535 and restart a running host to apply them.
            var portText by remember(config.port) { mutableStateOf(config.port.toString()) }
            var portError by remember { mutableStateOf<String?>(null) }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Port", style = ShiinaType.Body, color = c.ink)
                    Text("1024–65535; applies on next start (restart if running).", style = ShiinaType.Caption, color = c.ink3)
                }
                androidx.compose.foundation.text.BasicTextField(
                    value = portText,
                    onValueChange = { portText = it.filter { ch -> ch.isDigit() }.take(5); portError = null },
                    singleLine = true,
                    textStyle = ShiinaType.Body.copy(color = c.ink),
                    modifier = Modifier.width(76.dp),
                )
                Spacer(Modifier.width(8.dp))
                ShiinaButton("Set", {
                    val parsed = portText.toIntOrNull()
                    if (parsed == null || parsed !in 1024..65535) {
                        portError = "Enter a port between 1024 and 65535."
                    } else {
                        scope.launch {
                            val wasRunning = remoteHost?.running == true
                            withContext(Dispatchers.IO) {
                                CompanionPrefs.setPort(context, parsed)
                                if (wasRunning) {
                                    remoteHost?.stop()
                                    remoteHost?.start()
                                }
                            }
                            config = CompanionPrefs.load(context)
                            hostTick++
                            message = "Port set to $parsed" + if (wasRunning) "; server restarted." else "."
                        }
                    }
                }, large = false)
            }
            if (portError != null) {
                Text(portError!!, style = ShiinaType.Caption, color = androidx.compose.ui.graphics.Color(0xFFE5483D),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            }
            val lanIp = remember(context) { lanIpv4(context) }
            ListRow(
                "LAN URL",
                value = if (lanIp != null) "http://$lanIp:${config.port}" else "No LAN address",
                chevron = false,
            )
            if (lanIp != null) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    ShiinaButton(
                        "Copy connect command",
                        {
                            copyToClipboard(
                                context, "Shiina connect",
                                "shiina connect http://$lanIp:${config.port} --token ${config.token.orEmpty()}",
                            )
                            message = "Connect command copied (includes the token — keep it private)."
                        },
                        large = false,
                    )
                }
            }
            ListRow(
                "Last probe",
                value = config.lastProbeAtMs?.let { formatProbeTime(it) } ?: "Not probed",
                chevron = false,
            )
            if (!config.lastProbeResult.isNullOrBlank()) {
                Text(
                    config.lastProbeResult!!,
                    style = ShiinaType.Caption, color = c.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                ShiinaButton(
                    if (probing) "Probing…" else "Probe loopback API",
                    {
                        if (probing) return@ShiinaButton
                        probing = true
                        message = null
                        scope.launch {
                            val origin = "http://127.0.0.1:${config.port}"
                            val result = withContext(Dispatchers.IO) {
                                CompanionProbe.probe(origin, config.token)
                            }
                            val at = System.currentTimeMillis()
                            withContext(Dispatchers.IO) {
                                CompanionPrefs.recordProbe(context, at, result)
                            }
                            config = CompanionPrefs.load(context)
                            probing = false
                            message = result
                        }
                    },
                    large = false, enabled = !probing,
                )
            }
        }

        GroupLabel("Install on the computer (CLI)")
        GroupCard {
            CommandBlock("Install (tag $tag)", CompanionInstall.cliInstall(tag), context)
            CommandBlock("Verify", CompanionInstall.cliVersionCheck(), context)
            CommandBlock("Update / roll back", CompanionInstall.cliUpdate(tag), context)
            CommandBlock("Remove", CompanionInstall.CLI_REMOVE, context)
        }

        GroupLabel("Skill (agent folder)")
        GroupCard {
            ListRow(
                "Layout",
                subtitle = CompanionInstall.skillLayout("<skills-directory>"),
                first = true, chevron = false,
            )
            CommandBlock(
                "Bundled CLI check",
                CompanionInstall.skillScriptCheck("<skills-directory>"),
                context,
            )
            Text(
                "Copy the whole companions/shiina folder (SKILL.md + scripts/) " +
                    "into the agent's skills directory. Update = move the old " +
                    "folder out, copy the new one in — never copy over. Remove = " +
                    "delete only that folder, then start a new agent session.",
                style = ShiinaType.Caption, color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        GroupLabel("Connect check")
        GroupCard {
            CompanionInstall.connectCommands().forEachIndexed { idx, cmd ->
                CommandBlock(if (idx == 0) "Devices" else if (idx == 1) "Connect" else "Doctor", cmd, context, first = idx == 0)
            }
        }

        GroupLabel("Local server")
        GroupCard {
            if (remoteHost == null) {
                Text(
                    "No server holder was passed to this page, so nothing is " +
                        "started or stopped from here. The host (ShiinaApp) holds " +
                        "the one RemoteHostHolder over the live chat; when it " +
                        "mounts it here, Start/Stop and live status appear below.",
                    style = ShiinaType.Body, color = c.ink3,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                @Suppress("UNUSED_EXPRESSION") hostTick
                ListRow(
                    "Server",
                    value = if (remoteHost.running) "Running" else "Stopped",
                    first = true, chevron = false,
                )
                ListRow(
                    "Bound port",
                    value = if (remoteHost.running) remoteHost.boundPort.toString() else "—",
                    chevron = false,
                )
                ListRow(
                    "Recent clients (10 min)",
                    value = remoteHost.activity.recentClients.toString(),
                    chevron = false,
                )
                ListRow(
                    "Last request",
                    value = remoteHost.activity.lastRequestAtMs?.let { formatProbeTime(it) } ?: "None yet",
                    chevron = false,
                )
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row {
                        ShiinaButton(
                            "Start server",
                            {
                                if (hostBusy) return@ShiinaButton
                                hostBusy = true
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) { remoteHost.start() }
                                    message = when (result) {
                                        is RemoteHostStart.Started ->
                                            "Server started on port ${result.port}."
                                        is RemoteHostStart.AlreadyRunning ->
                                            "Server already running on port ${result.port}."
                                        is RemoteHostStart.Refused ->
                                            "Not started: ${result.message}"
                                        is RemoteHostStart.BindFailed ->
                                            "Bind failed: ${result.message}"
                                    }
                                    hostTick++
                                    hostBusy = false
                                }
                            },
                            large = false, enabled = !hostBusy && !remoteHost.running,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        ShiinaButton(
                            "Stop server",
                            {
                                if (hostBusy) return@ShiinaButton
                                hostBusy = true
                                scope.launch {
                                    withContext(Dispatchers.IO) { remoteHost.stop() }
                                    message = "Server stopped."
                                    hostTick++
                                    hostBusy = false
                                }
                            },
                            large = false, enabled = !hostBusy && remoteHost.running,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Start refuses while no token has been generated above. " +
                            "A successful probe does not mean a task ran.",
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                    if (onOpenRelay != null) {
                        Spacer(Modifier.height(10.dp))
                        ShiinaButton("Open relay page", { onOpenRelay() }, large = false)
                    }
                    if (onOpenComputer != null) {
                        Spacer(Modifier.height(10.dp))
                        ShiinaButton("Open computer access", { onOpenComputer() }, large = false)
                    }
                }
            }
        }

        FooterNote("Commands target the upstream Shiina companion (pipx package shiina-phone-cli); Shiina's phone API is /api/v1 + /mcp on the configured port once the host starts RemoteHost.")
    }
}

@Composable
private fun CommandBlock(
    label: String,
    command: String,
    context: android.content.Context,
    first: Boolean = false,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(label, style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3)
        Spacer(Modifier.height(4.dp))
        Text(command, style = ShiinaType.Caption, color = LocalShiinaColors.current.ink)
        Spacer(Modifier.height(6.dp))
        ShiinaButton(
            "Copy",
            { copyToClipboard(context, label, command) },
            large = false,
        )
        Spacer(Modifier.height(4.dp))
    }
}

private fun formatProbeTime(ms: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

/** IMP-102: first non-loopback IPv4 on a private LAN interface, or null. */
private fun lanIpv4(context: android.content.Context): String? {
    val cm = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
        as? android.net.ConnectivityManager ?: return null
    val network = cm.activeNetwork ?: return null
    val props = cm.getLinkProperties(network) ?: return null
    return props.linkAddresses.firstOrNull { addr ->
        val a = addr.address
        a is java.net.Inet4Address && !a.isLoopbackAddress && !a.isLinkLocalAddress
    }?.address?.hostAddress
}
