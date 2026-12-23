package com.example.shiina.settings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.cap.phone.PhoneServices
import com.example.shiina.cap.phone.setup.RootControl
import com.example.shiina.core.device.shell.RootGrant
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType

/**
 * Root page (P98): shown only when su is present. Helper auto-start is a
 * tap-to-authorize row (approved once, no switch); root commands are a
 * separate off-by-default switch behind a risk warning.
 *
 * Checklist #96: ONE helper row owns the start authorization state. The
 * former inert "Root status" card restated the same `startGrant` (its
 * subtitle was a subset of the helper row's per-grant lines; the "su was
 * found" fact already lives in the helper card's note), and the
 * `helperRow` variant had no caller (the sole mount always showed it) —
 * both are gone and the helper row is unconditional. The su-absent
 * branch, the commands switch + warning dialog, and every
 * `RootControl` call are unchanged.
 */
@Composable
fun RootScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val root = remember { PhoneServices.of(context).shellManager.root }
    LaunchedEffect(Unit) { root.refresh() }
    val state by root.state.collectAsState()
    if (!state.suPresent) {
        PlainPage(title = PhoneSetupCopy.ROOT_GROUP, onBack = onBack) {
            GroupCard {
                ListRow("su", subtitle = "No su binary found on this phone, so root is unavailable.", value = "Not found", chevron = false, first = true)
            }
            FooterNote("Shiina checks for su by file presence and the uid it reports; it never guesses which root solution is installed.")
        }
        return
    }
    RootContent(state, root::requestStart, root::setCommands, onBack)
}

@Composable
private fun RootContent(
    state: RootControl.State,
    onRequestStart: () -> Unit,
    onCommands: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    var warn by remember { mutableStateOf(false) }
    val commandsTo = { on: Boolean -> if (on) warn = true else onCommands(false) }
    PlainPage(title = PhoneSetupCopy.ROOT_GROUP, onBack = onBack) {
        // One helper row owns the start authorization: its value, per-grant
        // subtitle and tap are the single display of `startGrant` (#96).
        GroupLabel("Phone control")
        GroupCard(note = PhoneSetupCopy.ROOT_NOTE) {
            val request = state.startGrant != RootGrant.Granted && state.startGrant != RootGrant.Pending
            ListRow(
                PhoneSetupCopy.ROOT_START, subtitle = PhoneSetupCopy.rootStartLine(state.startGrant),
                icon = ShiinaIcons.Shield, first = true,
                value = PhoneSetupCopy.ROOT_AUTO,
                valueTone = if (state.startGrant == RootGrant.Granted) ValueTone.Ok else ValueTone.Plain,
                onClick = if (request) onRequestStart else null,
            )
        }
        GroupLabel(PhoneSetupCopy.ROOT_COMMANDS_GROUP)
        GroupCard(note = PhoneSetupCopy.ROOT_COMMANDS_NOTE) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(PhoneSetupCopy.ROOT_COMMANDS, style = ShiinaType.Body, color = LocalShiinaColors.current.ink)
                    Text(PhoneSetupCopy.rootCommandsLine(state.commands, state.commandsGrant), style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3, modifier = Modifier.padding(top = 2.dp))
                }
                ShiinaSwitch(
                    state.commands,
                    if (state.commandsGrant == RootGrant.Pending) ({ _ -> }) else commandsTo,
                )
            }
        }
        if (warn) {
            androidx.compose.ui.window.Dialog(onDismissRequest = { warn = false }) {
                Column(
                    Modifier.fillMaxWidth().background(LocalShiinaColors.current.surface, androidx.compose.foundation.shape.RoundedCornerShape(22.dp)).padding(20.dp),
                ) {
                    Text(PhoneSetupCopy.ROOT_COMMANDS_TITLE, style = ShiinaType.Title, color = LocalShiinaColors.current.ink)
                    Spacer(Modifier.height(8.dp))
                    Text(PhoneSetupCopy.ROOT_COMMANDS_WARNING, style = ShiinaType.Caption, color = LocalShiinaColors.current.ink2)
                    Spacer(Modifier.height(16.dp))
                    Row {
                        Text("Cancel", style = ShiinaType.Label, color = LocalShiinaColors.current.ink2, modifier = Modifier.clickable { warn = false }.padding(10.dp))
                        Spacer(Modifier.width(12.dp))
                        Text(PhoneSetupCopy.ROOT_COMMANDS_CONFIRM, style = ShiinaType.Label, color = LocalShiinaColors.current.bad, modifier = Modifier.clickable { warn = false; onCommands(true) }.padding(10.dp))
                    }
                }
            }
        }
    }
}
