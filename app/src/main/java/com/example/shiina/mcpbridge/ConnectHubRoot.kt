package com.example.shiina.mcpbridge

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import com.example.shiina.core.remote.RemoteStage
import com.example.shiina.remoteapp.RemoteHostHolder
import com.example.shiina.remoteapp.RemoteHostStart
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.settings.SettingsState
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.settingsFocus
import com.example.shiina.settings2.SettingsFocusKey
import androidx.compose.foundation.relocation.BringIntoViewRequester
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
 * Connect hub — the one surface for reaching Shiina from outside the phone
 * (checklist #84/#103/#104/#105). All four former pages mount here now:
 * [com.example.shiina.Route.ConnectAi] (drawer "connect", the old first
 * item), [com.example.shiina.Route.Companion], [com.example.shiina.Route.Relay],
 * [com.example.shiina.Route.Computer], and the Feature CONNECT/COMPUTER
 * settings rows. The route/feature enums stay as aliases so deep links and
 * `open_*` commands keep resolving; only the mount changed.
 *
 * One scroll, top to bottom:
 * 1. the unified master switch: canonical pref is `SettingsPrefs.
 *    connectComputer`; `ComputerPrefs` is legacy fallback (read-only)
 *    (migration, see below) and no longer written here. ON starts the
 *    holder, OFF stops it; a refused/bind-failed start surfaces on-page
 *    and the switch snaps back (never fake-on),
 * 2. the remote path + Add-a-new-AI + Connected AIs ([ConnectAiSection]),
 * 3. the ONE shared Local server card (replaces the three copies the
 *    companion/relay/connect pages each carried),
 * 4. the CLI companion token/LAN/port/probe/install ([CompanionSection]),
 * 5. the computer-access facts + real adb commands ([ComputerSection]),
 * 6. gateway pairing ([RelaySection]),
 * 7. ONE capabilities list (was duplicated on the computer and connect
 *    pages) + the one task-log entry.
 *
 * Four distinct credentials stay separately labelled and masked: the
 * per-AI header token (ConnectAiSection), the shared companion bearer
 * token (CompanionSection), the gateway pair token — sealed, password
 * field (RelaySection) — and the web-AI authorization code
 * (ConnectAiSection). Nothing on-disk changes format; no prefs/store/API
 * behaviour changes besides the one dual-write switch.
 *
 * IMP-067: this hub is the canonical Computer Access screen (Settings,
 * Feature CONNECT/COMPUTER, drawer ConnectAi/Computer all mount here;
 * [ComputerSection] carries the former ComputerRoot facts/commands with
 * no second switch). The switch above is now wired: ON ->
 * [RemoteHostHolder.start], OFF -> [RemoteHostHolder.stop], and
 * ShiinaApp's auto-start is gated on the same canonical pref, so the
 * toggle genuinely gates listening. Pref migration: canonical =
 * `SettingsPrefs.connectComputer`; legacy `ComputerPrefs` (computer.json)
 * is read as fallback once at first read (canonical OR legacy), never
 * written by this screen anymore — both stores are left on disk as-is so
 * backup/restore of either keeps working. A null holder (previews/tests)
 * keeps the honest no-holder card and the switch cannot fake-on.
 *
 * [withoutHolder] (FeaturePage entries have no holder threaded) shows the
 * honest no-holder state while still rendering the computer facts, since
 * those need no holder — matching the old Feature page's behaviour.
 */
@Composable
fun ConnectHubRoot(
    onBack: () -> Unit,
    remoteHost: RemoteHostHolder?,
    onOpenTaskLog: (() -> Unit)? = null,
    settingsState: SettingsState? = null,
    /** IMP-075: in-page focus key (remote_device_access / mcp_history). */
    focusKey: String? = null,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()

    // IMP-067 canonical pref: SettingsPrefs.connectComputer. Legacy
    // ComputerPrefs is a read-once fallback (canonical OR legacy) so a
    // pre-unification "on" still counts; new writes go to canonical only.
    var prefOn by remember(context) {
        mutableStateOf(
            SettingsPrefs.getConnectComputer(context) || ComputerPrefs.accessEnabled(context),
        )
    }
    var stage by remember(context) { mutableStateOf<RemoteStage?>(null) }
    // Holder state is plain vals on RemoteHostHolder; hostTick forces a
    // recompose read after Start/Stop/restart so the card shows the verdict.
    var hostTick by remember { mutableStateOf(0) }
    var hostBusy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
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

    var hubFocusY by remember { mutableStateOf<Float?>(null) }
    val hubFocusRequester = remember { BringIntoViewRequester() }
    PlainPage(title = "Use from other AIs", onBack = onBack, focusKey = focusKey, focusTargetY = hubFocusY, focusRequester = hubFocusRequester) {
        GroupCard(
            modifier = Modifier.settingsFocus(SettingsFocusKey.REMOTE_DEVICE_ACCESS, focusKey, { hubFocusY = it }, hubFocusRequester),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Connect a computer / other AI", style = ShiinaType.Body, color = c.ink)
                    Text(
                        "On starts the local server so a computer or another AI can connect; " +
                            "Off stops it. Starting refuses honestly (shown below) while no " +
                            "companion token exists yet.",
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                }
                ShiinaSwitch(prefOn, enabled = !hostBusy && remoteHost != null, onCheckedChange = { on ->
                    prefOn = on
                    SettingsPrefs.setConnectComputer(context, on)
                    settingsState?.connectComputer = on
                    val host = remoteHost
                    if (hostBusy || host == null) {
                        prefOn = !on
                        return@ShiinaSwitch
                    }
                    hostBusy = true
                    scope.launch {
                        if (on) {
                            val result = withContext(Dispatchers.IO) { host.start() }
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
                })
            }
        }

        if (remoteHost == null) {
            GroupCard {
                ListRow(
                    "No server holder was passed to this page",
                    subtitle = "The host (ShiinaApp) holds the one RemoteHostHolder over the live chat; " +
                        "when it mounts it here, the connection ways, the token and the connected-AI list appear.",
                    first = true,
                    chevron = false,
                )
            }
            ComputerSection()
            FooterNote(
                "Switches tell the truth: they are re-read from the device whenever this page resumes.",
            )
            return@PlainPage
        }

        ConnectAiSection(holder = remoteHost, onMessage = { message = it })

        GroupLabel("Local server")
        GroupCard {
            @Suppress("UNUSED_EXPRESSION") hostTick
            ListRow(
                "Server",
                value = if (remoteHost.running) "Running" else "Stopped",
                first = true, chevron = false,
            )
            ListRow(
                "Bound port",
                value = if (remoteHost.running) remoteHost.boundPort.toString() else "\u2014",
                chevron = false,
            )
            ListRow(
                "Recent clients (10 min)",
                value = remoteHost.activity.recentClients.toString(),
                chevron = false,
            )
            ListRow(
                "Last request",
                value = remoteHost.activity.lastRequestAtMs?.let { formatHubTime(it) } ?: "None yet",
                chevron = false,
            )
            ListRow(
                "Remote path",
                value = stage?.let { RemoteStage.label(it) } ?: "\u2014",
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
                                stage = remoteHost.remoteStage()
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
                                stage = remoteHost.remoteStage()
                                hostBusy = false
                            }
                        },
                        large = false, enabled = !hostBusy && remoteHost.running,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(8.dp))
                if (message != null) {
                    Text(message!!, style = ShiinaType.Caption, color = c.ink2)
                    Spacer(Modifier.height(8.dp))
                }
                Text(
                    "Start refuses while no companion token has been generated below. " +
                        "A successful probe does not mean a task ran.",
                    style = ShiinaType.Caption, color = c.ink3,
                )
            }
        }

        CompanionSection(
            onMessage = { message = it },
            onHostRestart = { restartAfterConfigChange() },
        )

        ComputerSection()

        RelaySection(remoteHost = remoteHost, onMessage = { message = it })

        if (onOpenTaskLog != null) {
            GroupLabel("Records")
            GroupCard(
                modifier = Modifier.settingsFocus(SettingsFocusKey.MCP_HISTORY, focusKey, { hubFocusY = it }, hubFocusRequester),
            ) {
                ListRow(
                    "Computer task log",
                    subtitle = "Tasks a computer started on this phone (transport, source, goal summary)",
                    first = true,
                    onClick = onOpenTaskLog,
                )
            }
        }

        GroupLabel("What a connected AI can do here")
        GroupCard {
            val rows = remoteHost.capabilities().filter { it.served }
            if (rows.isEmpty()) {
                ListRow(
                    "Nothing is served yet",
                    subtitle = "Start the local server above or turn on remote access; this list " +
                        "then shows exactly the capabilities this build serves.",
                    first = true, chevron = false,
                )
            } else {
                rows.forEachIndexed { i, row -> ListRow(row.label, subtitle = row.detail, first = i == 0, chevron = false) }
            }
        }

        FooterNote(
            "Capabilities come from the tools this build really serves; a capability that is not wired in is not " +
                "listed. Switches tell the truth: they are re-read from the device whenever this page resumes.",
        )
    }
}

private fun formatHubTime(ms: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
