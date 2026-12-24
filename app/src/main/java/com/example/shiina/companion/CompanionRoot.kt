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
import com.example.shiina.core.remote.RemoteAccess
import com.example.shiina.setup.copyToClipboard
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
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
 * CLI + Skill companion section of the Connect hub (checklist #103, folded
 * into the hub with #84/#104/#105).
 *
 * Real: token generate/rotate via [CompanionPrefs], documented
 * install/update/remove commands ([CompanionInstall], tag = app
 * `VERSION_NAME`), copy-to-clipboard (`setup.copyToClipboard`), and a real
 * reachability probe ([CompanionProbe] GET `/api/v1`).
 * Probe success never claims a task ran.
 *
 * The Local server card is NOT here any more: the hub owns the one shared
 * server card ([com.example.shiina.mcpbridge.ConnectHubRoot]) reading the
 * same [com.example.shiina.remoteapp.RemoteHostHolder]. This section keeps
 * only what is companion-specific (token, LAN/port, probe, install) and
 * reports the LAN/port restart through [onHostRestart] so the hub's
 * server card refreshes. The hub-level preference switch writes the two
 * preference stores; nothing here changes on-disk formats.
 *
 * Emits into a plain column; [onMessage] surfaces this section's feedback
 * on the hub. The standalone [CompanionRoot] page wrapper is gone (all four
 * routes mount the hub); this section keeps the full companion surface.
 */
@Composable
fun CompanionSection(
    onMessage: (String?) -> Unit,
    onHostRestart: () -> Unit,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    var config by remember(context) { mutableStateOf(CompanionPrefs.load(context)) }
    var probing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val tag = "v${BuildConfig.VERSION_NAME}"

    androidx.compose.runtime.LaunchedEffect(message) { onMessage(message) }

    GroupLabel("CLI companion \u00b7 Access token")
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

    GroupLabel("Status")
    GroupCard {
        // IMP-163: readiness from live checks only — token present, host
        // running, bound port, served capabilities. No stored claims.
        // (The hub's shared server card carries the live host row; this
        // card keeps the companion-specific transport facts.)
        val rows = listOf(
            "Token" to if (config.token != null) "Ready" else "Not generated",
            "LAN bind" to if (config.lanEnabled) "All interfaces (private peers)" else "Loopback only",
        )
        rows.forEachIndexed { idx, (label, value) ->
            ListRow(label, value = value, first = idx == 0, chevron = false)
        }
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
                    withContext(Dispatchers.IO) {
                        CompanionPrefs.setLanEnabled(context, on)
                    }
                    config = CompanionPrefs.load(context)
                    // The hub restarts a running server so the new bind
                    // applies (same behaviour as the old companion page).
                    onHostRestart()
                    message = "LAN access ${if (on) "on — " + RemoteAccess.LAN_CLEARTEXT_WARNING else "off"}; applies when the server next starts (restarted now if it was running)."
                }
            })
        }
        // IMP-186: the owner switch for the read-only history sync surface
        // (/history/* + the canonical /api/v1/history/*). Off answers every
        // history route 403 — checked per request off the prefs file, so no
        // restart is needed: the holder reads historyEnabled on each request.
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Allow history viewing", style = ShiinaType.Body, color = c.ink)
                Text(
                    "Serve /history (conversations, runs, bodies) to the web console and CLI. " +
                        "Off blocks it (403)",
                    style = ShiinaType.Caption, color = c.ink3,
                )
            }
            ShiinaSwitch(config.historyEnabled, onCheckedChange = { on ->
                scope.launch {
                    withContext(Dispatchers.IO) {
                        CompanionPrefs.setHistoryEnabled(context, on)
                    }
                    config = CompanionPrefs.load(context)
                    message = "History viewing ${if (on) "on" else "off"} — applies to the next request (no restart needed)."
                }
            })
        }
        // IMP-154: cleartext LAN HTTP carries no encryption — warn wherever the LAN listener is
        // on, and gate CGNAT (100.64/10, carrier-shared space) behind the explicit Tailscale opt-in.
        if (config.lanEnabled) {
            Text(
                RemoteAccess.LAN_CLEARTEXT_WARNING,
                style = ShiinaType.Caption, color = c.bad,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Allow CGNAT peers (Tailscale opt-in)", style = ShiinaType.Body, color = c.ink)
                    Text(
                        "Also accept 100.64.0.0/10 peers on LAN HTTP. Off blocks carrier CGNAT; " +
                            "the built-in Tailscale path does not need this socket switch.",
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                }
                ShiinaSwitch(config.allowCgnat, onCheckedChange = { on ->
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            CompanionPrefs.setAllowCgnat(context, on)
                        }
                        config = CompanionPrefs.load(context)
                        onHostRestart()
                        message = "CGNAT opt-in ${if (on) "on" else "off"}; applies when the server next starts (restarted now if it was running)."
                    }
                })
            }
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
                Text("1024\u201365535; applies on next start (restart if running).", style = ShiinaType.Caption, color = c.ink3)
            }
            androidx.compose.foundation.text.BasicTextField(
                cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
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
                        withContext(Dispatchers.IO) {
                            CompanionPrefs.setPort(context, parsed)
                        }
                        config = CompanionPrefs.load(context)
                        onHostRestart()
                        message = "Port set to $parsed; applies on next start (restarted now if it was running)."
                    }
                }
            }, large = false)
        }
        if (portError != null) {
            Text(portError!!, style = ShiinaType.Caption, color = androidx.compose.ui.graphics.Color(0xFFE5483D),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        val lanIps = remember(context) { lanIpv4s(context) }
        val lanIp = lanIps.firstOrNull()
        ListRow(
            "LAN URL",
            value = if (lanIps.isEmpty()) {
                "No LAN address"
            } else {
                lanIps.joinToString(" \u00b7 ") { "http://$it:${config.port}" }
            },
            chevron = false,
        )
        // IMP-186: the browser console URL (token-free, like the page load
        // itself; paste the bearer token on the page). Loopback variant
        // always works while the host runs; LAN variants appear only when
        // an address exists and the listener is bound to all interfaces.
        ListRow(
            "Web console (loopback)",
            value = "http://127.0.0.1:${config.port}/companion",
            chevron = false,
        )
        // IMP-186 (verify): copyable console URL (no token in it — paste the
        // token on the page, where it lives in page memory only). Always
        // shown: previously it sat inside the LAN-address block, so a
        // loopback-only (USB/adb) install had the URL row but no copy button.
        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            ShiinaButton(
                "Copy console URL",
                {
                    copyToClipboard(
                        context, "Shiina web console",
                        if (config.lanEnabled && lanIp != null) "http://$lanIp:${config.port}/companion"
                        else "http://127.0.0.1:${config.port}/companion",
                    )
                    message = "Console URL copied — open it in a browser and paste the token on the page."
                },
                large = false,
            )
        }
        if (lanIp != null && config.lanEnabled) {
            ListRow(
                "Web console (LAN)",
                value = "http://$lanIp:${config.port}/companion",
                chevron = false,
            )
        }
        if (lanIp != null) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Row {
                    ShiinaButton(
                        "Copy connect command",
                        {
                            copyToClipboard(
                                context, "Shiina connect",
                                CompanionInstall.connectCommand(lanIp, config.port, config.token),
                            )
                            message = "Connect command copied (includes the token \u2014 keep it private)."
                        },
                        large = false,
                    )
                    Spacer(Modifier.width(8.dp))
                    ShiinaButton(
                        "Copy QR payload",
                        {
                            copyToClipboard(
                                context, "Shiina QR payload",
                                CompanionInstall.qrPayload(lanIp, config.port, config.token),
                            )
                            message = "QR payload copied (includes the token \u2014 encode as QR to share)."
                        },
                        large = false,
                    )
                }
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
                if (probing) "Probing\u2026" else "Probe loopback API",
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
                "folder out, copy the new one in \u2014 never copy over. Remove = " +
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

/** IMP-102: non-loopback IPv4 addresses on the active LAN interface (usually Wi-Fi), or empty. */
private fun lanIpv4s(context: android.content.Context): List<String> {
    val cm = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
        as? android.net.ConnectivityManager ?: return emptyList()
    val network = cm.activeNetwork ?: return emptyList()
    val props = cm.getLinkProperties(network) ?: return emptyList()
    return props.linkAddresses.mapNotNull { addr ->
        val a = addr.address
        if (a is java.net.Inet4Address && !a.isLoopbackAddress && !a.isLinkLocalAddress
            && a.hostAddress != null
        ) a.hostAddress else null
    }.distinct()
}
