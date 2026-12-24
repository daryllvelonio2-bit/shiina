package com.example.shiina.mcpbridge

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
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
import com.example.shiina.cap.phone.PhoneServices
import com.example.shiina.core.device.shell.BuiltinShellStatus
import com.example.shiina.setup.PhoneSetupPorts
import com.example.shiina.setup.copyToClipboard
import com.example.shiina.setup.readPhoneChecks
import com.example.shiina.setup.usbStartCommands
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.RowPill
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * Computer-access section of the Connect hub (checklist #84, folded into
 * the hub with #103/#104/#105): the phone-side computer-control facts —
 * live device/debug state and the real manual commands — now living on the
 * same page as the other connection paths, instead of a second page
 * repeating them.
 *
 * State is read live from the existing PhoneSetupFlow public reads —
 * [readPhoneChecks] (developer options / USB debugging / wireless debugging /
 * accessibility) and [PhoneSetupPorts.lastPairingPort]/[lastConnectPort] —
 * refreshed on every resume, plus the live shell pairing status and the
 * real USB start command from [PhoneServices] (the old Feature-page facts).
 * Nothing is cached as a fake "paired" claim.
 *
 * The preference switch is NOT here: the hub owns the one unified switch
 * (IMP-067 canonical: `SettingsPrefs.connectComputer`, which starts/stops
 * the RemoteHostHolder; legacy [ComputerPrefs] is read as fallback only).
 * The capabilities list and the task-log entry likewise live once on the
 * hub, not here. This section carries no switch of its own.
 *
 * Emits into a plain column (the hub owns the page scaffold).
 */
@Composable
fun ComputerSection() {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    var checks by remember(context) { mutableStateOf(readPhoneChecks(context)) }
    var pairingPort by remember(context) { mutableStateOf(PhoneSetupPorts.lastPairingPort(context)) }
    var connectPort by remember(context) { mutableStateOf(PhoneSetupPorts.lastConnectPort(context)) }
    val phone = remember(context) { PhoneServices.of(context) }
    val usbCommand = remember(context) { phone.shellManager.usbScript.command() }
    val shellStatus by phone.shellControl.status.collectAsState()
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                checks = readPhoneChecks(context)
                pairingPort = PhoneSetupPorts.lastPairingPort(context)
                connectPort = PhoneSetupPorts.lastConnectPort(context)
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    GroupLabel("This phone (USB and Wi-Fi)")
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
            subtitle = when (shellStatus) {
                BuiltinShellStatus.Running -> "Paired and connected. Pair again from Phone control setup if needed."
                BuiltinShellStatus.NotPaired -> "Not paired yet. Open Phone control setup to pair with a code, or run the USB start command below."
                else -> "Pairing happens in Phone control setup (code via notification or auto-read). Manual path: Wireless debugging \u203a Pair device with pairing code."
            },
            value = when (shellStatus) {
                BuiltinShellStatus.Running -> "Paired"
                else -> "Not paired"
            },
            chevron = false,
        )
    }

    GroupLabel("Start from a computer (USB)")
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
            Text(usbCommand, style = ShiinaType.Caption, color = c.ink)
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                RowPill("Copy USB commands", onClick = { copyToClipboard(context, "adb commands", usbStartCommands()) })
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                RowPill("Copy helper command", onClick = { copyToClipboard(context, "adb commands", usbCommand) })
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Run on a computer. Shiina does not run these itself, and pairing cannot be " +
                    "performed in-app until the built-in helper is wired host-side. After \u201cAllow USB " +
                    "debugging?\u201d (tick \u201cAlways allow\u201d), Shiina restarts the helper by itself until " +
                    "the phone restarts.",
                style = ShiinaType.Hint, color = c.ink3,
            )
        }
    }
}
