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
import com.example.shiina.keepalive.RemoteUnlockStore
import com.example.shiina.setup.PhoneSetupPorts
import com.example.shiina.setup.copyToClipboard
import com.example.shiina.setup.readPhoneChecks
import com.example.shiina.setup.usbStartCommands
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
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
 * P203 addition below the preference switch: the remote wake/unlock
 * permission ([RemoteUnlockStore], default off). Core device tools
 * (`mika_wake_device`/`mika_unlock_device`) and MCP-origin task unlock
 * authorization read exactly this switch; PIN/password unlock additionally
 * needs the sealed credential configured under Phone control on this
 * phone — the computer can never set or read it.
 */
@Composable
fun ComputerRoot(onBack: () -> Unit, onOpenTaskLog: (() -> Unit)? = null) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    var checks by remember(context) { mutableStateOf(readPhoneChecks(context)) }
    var pairingPort by remember(context) { mutableStateOf(PhoneSetupPorts.lastPairingPort(context)) }
    var connectPort by remember(context) { mutableStateOf(PhoneSetupPorts.lastConnectPort(context)) }
    var accessOn by remember(context) { mutableStateOf(ComputerPrefs.accessEnabled(context)) }
    var unlockOn by remember(context) { mutableStateOf(RemoteUnlockStore.remoteEnabled(context)) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                checks = readPhoneChecks(context)
                pairingPort = PhoneSetupPorts.lastPairingPort(context)
                connectPort = PhoneSetupPorts.lastConnectPort(context)
                accessOn = ComputerPrefs.accessEnabled(context)
                unlockOn = RemoteUnlockStore.remoteEnabled(context)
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
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Allow computer to wake & unlock", style = ShiinaType.Body, color = c.ink)
                    Text(
                        "Off by default. When on, an authenticated computer may wake this screen " +
                            "and unlock it with the credential you set under Phone control on this " +
                            "phone. The credential is never sent to the computer.",
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                }
                ShiinaSwitch(unlockOn, onCheckedChange = { on ->
                    unlockOn = on
                    RemoteUnlockStore.setRemoteEnabled(context, on)
                })
            }
        }

        GroupLabel("This phone (live)")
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
                ShiinaButton(
                    "Copy USB commands",
                    { copyToClipboard(context, "adb commands", usbStartCommands()) },
                    large = false,
                )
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

        FooterNote("Switches tell the truth: they are re-read from the device whenever this page resumes.")
    }
}
