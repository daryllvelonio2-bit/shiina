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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.BuildConfig
import com.example.shiina.setup.copyToClipboard
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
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
 * BLOCKED (stated on-page): no server start/stop — core `RemoteHost`
 * needs an app-side `RemoteTasks` impl that does not exist in `:app`
 * yet (host-owned wiring). Probe success never claims a task ran.
 */
@Composable
fun CompanionRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    var config by remember(context) { mutableStateOf(CompanionPrefs.load(context)) }
    var probing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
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

        GroupLabel("Status")
        GroupCard {
            ListRow(
                "LAN access preference",
                value = if (config.lanEnabled) "On" else "Off",
                first = true, chevron = false,
            )
            ListRow("Port (configured)", value = config.port.toString(), chevron = false)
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
                "Copy the whole companions/mika folder (SKILL.md + scripts/) " +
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
            Text(
                "No server is started from this page. Core RemoteHost can bind " +
                    "a plain socket, but it needs an app-side RemoteTasks " +
                    "implementation that does not exist yet (host wiring) — " +
                    "start/stop buttons would be fake. The probe above is the " +
                    "only live action; a successful probe does not mean a task ran.",
                style = ShiinaType.Body, color = c.ink3,
                modifier = Modifier.padding(16.dp),
            )
        }

        FooterNote("Commands target the upstream Mika companion (pipx package mika-phone-cli); Shiina's phone API is /api/v1 + /mcp on the configured port once the host starts RemoteHost.")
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
