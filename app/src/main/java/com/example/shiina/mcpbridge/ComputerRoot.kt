package com.example.shiina.mcpbridge

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.shiina.core.remote.RemoteStage
import com.example.shiina.remoteapp.RemoteHostHolder
import com.example.shiina.setup.PhoneSetupPorts
import com.example.shiina.setup.copyToClipboard
import com.example.shiina.setup.readPhoneChecks
import com.example.shiina.setup.usbStartCommands
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RowPill
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * P204: Computer access page.
 *
 * Pairing state is read live from the existing PhoneSetupFlow public reads —
 * [readPhoneChecks] (developer options / USB debugging / wireless debugging /
 * accessibility) and [PhoneSetupPorts.lastPairingPort]/[lastConnectPort] —
 * refreshed on every resume. Nothing is cached as a fake "paired" claim: this
 * page has no readable pairing switch (the wizard says the same), so it shows
 * the switch-backed facts plus the last ports the user entered, and the manual
 * commands ([usbStartCommands]/[copyToClipboard], reused not duplicated).
 *
 * The built-in-helper sentence is the wizard's honest state verbatim in
 * substance: pairing needs the built-in helper, which isn't wired into this
 * build yet (no Android TLS exporter / identity store in `:app`).
 *
 * P203: the remote wake/unlock permission is the single M29 switch
 * ([UnlockSwitch] "Screen wake and unlock" under Phone control, default
 * on). Core device tools (`shiina_wake_device`/`shiina_unlock_device`) and
 * MCP-origin task unlock authorization read exactly that switch; PIN/
 * password unlock additionally needs the sealed credential configured
 * under Phone control on this phone — the computer can never set or read it.
 */
@Composable
fun ComputerRoot(
    onBack: () -> Unit,
    onOpenTaskLog: (() -> Unit)? = null,
    remoteHost: RemoteHostHolder? = null,
    onOpenConnectAi: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    var checks by remember(context) { mutableStateOf(readPhoneChecks(context)) }
    var pairingPort by remember(context) { mutableStateOf(PhoneSetupPorts.lastPairingPort(context)) }
    var connectPort by remember(context) { mutableStateOf(PhoneSetupPorts.lastConnectPort(context)) }
    var accessOn by remember(context) { mutableStateOf(ComputerPrefs.accessEnabled(context)) }
    var stage by remember(context) { mutableStateOf<RemoteStage?>(null) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                checks = readPhoneChecks(context)
                pairingPort = PhoneSetupPorts.lastPairingPort(context)
                connectPort = PhoneSetupPorts.lastConnectPort(context)
                accessOn = ComputerPrefs.accessEnabled(context)
                stage = remoteHost?.remoteStage()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    PlainPage(title = "Computer access", onBack = onBack) {
        GroupCard {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Computer access", style = ShiinaType.Body, color = c.ink)
                    Text(
                        "Preference only — gates nothing: nothing connects until the host wires " +
                            "RemoteAccess, and this switch starts nothing. It only records your choice " +
                            "in filesDir/mcp/computer.json.",
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                }
                ShiinaSwitch(accessOn, onCheckedChange = { on ->
                    accessOn = on
                    ComputerPrefs.setAccessEnabled(context, on)
                })
            }
            // M29: the wake/unlock lever is the single "Screen wake and unlock" switch under
            // Phone control (UnlockSwitch); the old separate "Allow computer to wake & unlock"
            // switch is gone — this page only notes where it lives now.
        }

        GroupLabel("At a distance")
        GroupCard {
            ListRow(
                "Use from other AIs",
                subtitle = "Remote MCP access: the connection ways, the token, the connected AIs and what " +
                    "this build serves.",
                value = stage?.let { RemoteStage.label(it) },
                first = true,
                onClick = onOpenConnectAi,
            )
            if (remoteHost == null) {
                ListRow(
                    "Remote access",
                    subtitle = "No server holder was passed to this page; the host (ShiinaApp) mounts it.",
                    chevron = false,
                )
            }
        }

        GroupLabel("At hand (USB and Wi-Fi)")
        GroupCard {
            ListRow(
                "Developer options",
                value = if (checks.developerOptions) "On" else "Off",
                chevron = false, first = true,
            )
            ListRow(
                "USB debugging",
                value = if (checks.usbDebugging) "On" else "Off",
                chevron = false,
            )
            ListRow(
                "Wireless debugging",
                value = when (checks.wirelessDebugging) {
                    true -> "On"; false -> "Off"; null -> "Unknown"
                },
                chevron = false,
            )
            ListRow(
                "Accessibility service",
                value = if (checks.accessibility) "On" else "Off",
                chevron = false,
            )
            if (pairingPort != null) {
                ListRow("Last pairing port", value = pairingPort.toString(), chevron = false)
            }
            if (connectPort != null) {
                ListRow("Last connect port", value = connectPort.toString(), chevron = false)
            }
            ListRow(
                "Pairing",
                subtitle = "Pairing needs the built-in helper, which isn't wired into this build yet. " +
                    "Manual path: Wireless debugging › Pair device with pairing code, then " +
                    "`adb pair <this phone>:<port> <code>` from a computer.",
                chevron = false,
            )
        }

        GroupLabel("Manual commands")
        GroupCard {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(usbStartCommands(), style = ShiinaType.Caption, color = c.ink)
                Spacer(Modifier.height(6.dp))
                if (pairingPort != null) {
                    Text(
                        "adb pair <this-phone-ip>:$pairingPort <6-digit-code>",
                        style = ShiinaType.Caption, color = c.ink,
                    )
                    Spacer(Modifier.height(6.dp))
                }
                if (connectPort != null) {
                    Text(
                        "adb connect <this-phone-ip>:$connectPort",
                        style = ShiinaType.Caption, color = c.ink,
                    )
                    Spacer(Modifier.height(6.dp))
                }
                RowPill("Copy USB commands", onClick = { copyToClipboard(context, "adb commands", usbStartCommands()) })
                Spacer(Modifier.height(6.dp))
                Text(
                    "Run on a computer. Shiina does not run these itself, and pairing cannot be " +
                        "performed in-app until the built-in helper is wired host-side.",
                    style = ShiinaType.Hint, color = c.ink3,
                )
            }
        }

        if (onOpenTaskLog != null) {
            GroupLabel("Records")
            GroupCard {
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
            val rows = remoteHost?.capabilities()?.filter { it.served }.orEmpty()
            if (rows.isEmpty()) {
                ListRow(
                    "Nothing is served yet",
                    subtitle = "Start the local server (companion page) or turn on remote access; this list " +
                        "then shows exactly the capabilities this build serves.",
                    first = true, chevron = false,
                )
            } else {
                rows.forEachIndexed { i, row -> ListRow(row.label, subtitle = row.detail, first = i == 0, chevron = false) }
            }
        }

        FooterNote("Switches tell the truth: they are re-read from the device whenever this page resumes.")
    }
}
