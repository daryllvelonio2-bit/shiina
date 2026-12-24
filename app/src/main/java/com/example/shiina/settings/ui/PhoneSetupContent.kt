package com.example.shiina.settings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.shiina.core.device.shell.BuiltinShellFailure
import com.example.shiina.core.device.shell.BuiltinShellFix
import com.example.shiina.core.device.shell.HelperRestart
import com.example.shiina.core.device.shell.PairingCode
import com.example.shiina.core.device.shell.PairingDiscovery
import com.example.shiina.core.device.shell.PairingNotifyIssue
import com.example.shiina.core.device.shell.PhoneSetupFlow
import com.example.shiina.core.device.shell.SetupPhase
import com.example.shiina.core.device.shell.SetupStep
import com.example.shiina.core.device.shell.SetupView
import com.example.shiina.core.device.shell.StepMark
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.TopBar
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaSpacing
import com.example.shiina.ui.theme.ShiinaType

/**
 * Stateless wizard list (P93–P100 content): step rows with done/current/
 * todo marks, the current step's body (pairing guide, manual code entry,
 * connect-port fallback, USB start card), and cause-guessing back-links.
 * All live state arrives via [view]; actions emit up to the caller.
 */
@Composable
internal fun PhoneSetupContent(
    view: SetupView,
    discovery: PairingDiscovery,
    scanning: Boolean,
    usbCommand: String,
    assistPairing: Boolean,
    assistFailed: Boolean,
    screen: SetupScreen = SetupScreen.Checklist,
    progress: AutoProgress = AutoProgress(),
    onStartAssist: () -> Unit = {},
    onManualStop: (() -> Unit)? = null,
    onStepAction: (SetupStep) -> Unit,
    onFailureFix: (BuiltinShellFix) -> Unit,
    onAllowNotifications: () -> Unit,
    onOpenPairingChannel: () -> Unit,
    onConfirmStep: (SetupStep) -> Unit,
    onSubmit: (code: String, port: Int?) -> Unit,
    onAppInfo: () -> Unit,
    onSkipAccessibility: () -> Unit,
    onRevisit: (SetupStep?) -> Unit,
    onConnectPort: ((Int) -> Unit)? = null,
    onAskUsb: () -> Unit = {},
    onCopyUsbCommand: () -> Unit = {},
    onClose: () -> Unit,
    /** IMP-076: onboarding Step 3 reads "Next"; Settings reads "Done". */
    onboarding: Boolean = false,
) {
    val canRevisit = view.phase == SetupPhase.Guide || view.phase == SetupPhase.Failed
    fun revisitable(step: SetupStep) = canRevisit && step != view.current && step in PhoneSetupFlow.REVISITABLE &&
        view.marks.getValue(step) in setOf(StepMark.Done, StepMark.Skipped, StepMark.Failed)

    Column(Modifier.fillMaxWidth().padding(horizontal = ShiinaSpacing.xl)) {
        TopBar(PhoneSetupCopy.BAR_TITLE, onBack = onClose)
        if (view.phase == SetupPhase.Unavailable) {
            GroupCard {
                Column(Modifier.padding(ShiinaSpacing.xl)) {
                    Text(PhoneSetupCopy.UNAVAILABLE, style = ShiinaType.BodyStrong, color = LocalShiinaColors.current.ink)
                    Text(PhoneSetupCopy.UNAVAILABLE_REASON, Modifier.padding(top = ShiinaSpacing.sm), style = ShiinaType.Caption, color = LocalShiinaColors.current.ink2)
                }
            }
            Spacer(Modifier.height(ShiinaSpacing.xl))
            ShiinaButton("Got it", onClose)
            return@Column
        }
        val working = view.phase == SetupPhase.Working
        val oneThing = screen != SetupScreen.Checklist
        val at = view.current ?: SetupStep.Connect.takeIf { working }
        if (view.phase == SetupPhase.Success) {
            GroupCard {
                Column(Modifier.padding(ShiinaSpacing.xxl)) {
                    Text(PhoneSetupCopy.SUCCESS_LINE, style = ShiinaType.BodyStrong, color = LocalShiinaColors.current.ink)
                    Text(PhoneSetupCopy.SUCCESS_SUB, Modifier.padding(top = ShiinaSpacing.xs), style = ShiinaType.Caption, color = LocalShiinaColors.current.ink2)
                }
            }
        } else if (at != null && at in view.order && !oneThing) {
            PhoneSetupCopy.requiredProgress(view.order, wirelessMissing = progress.computer, at = at)
                ?.let { GroupLabel(it) }
        }
        when {
            // M28 — one thing per screen: Start / Ready / Running / Computer are centred hero screens
            screen == SetupScreen.Start -> SetupCentered(Modifier.weight(1f)) {
                SetupHero(
                    { SetupPhoneTile() },
                    "Set up phone control",
                    "Shiina can tap the system settings for you: open accessibility, and it takes care of the rest.",
                )
            }
            screen == SetupScreen.Ready -> SetupCentered(Modifier.weight(1f)) {
                SetupHero(
                    { SetupDoneTile() },
                    if (view.canConfirmAccessibility) "Accessibility is on" else "Set up phone control",
                    "Shiina opens developer options, USB debugging and pairing on its own; you just tap any system confirmations.",
                )
            }
            screen == SetupScreen.Running -> SetupCentered(Modifier.weight(1f)) {
                SetupHero({ SetupRing() }, "Setting things up", null)
                SetupRunList(progress, working)
            }
            screen == SetupScreen.Computer -> SetupComputerStart(
                usbCommand, onCopyUsbCommand, Modifier.weight(1f),
                again = view.restart == HelperRestart.UsbCommand,
            )
            else -> GroupCard {
                view.order.forEachIndexed { index, step ->
                    val mark = view.marks.getValue(step)
                    val connecting = working && step == SetupStep.Connect
                    val value = when (mark) {
                        StepMark.Done -> PhoneSetupCopy.step(step).done
                        StepMark.Skipped -> PhoneSetupCopy.ACCESSIBILITY_SKIPPED
                        else -> null
                    }
                    StepRow(
                        step, index + 1, mark, expanded = step == view.current || connecting, first = index == 0, value = value,
                        onClick = if (revisitable(step)) ({ onRevisit(step) }) else null,
                    ) {
                        if (step == view.current) CurrentStepBody(
                            step, view, onStepAction, onFailureFix, onAllowNotifications, onOpenPairingChannel,
                            onConfirmStep, onSubmit, onAppInfo, onSkipAccessibility, onRevisit,
                            onConnectPort, assistPairing, assistFailed,
                            onAskUsb = if (!view.usbFallback) onAskUsb else null,
                        )
                        if (connecting) WorkingLine(scanning)
                        if (view.usbFallback && (step == view.current || connecting)) {
                            UsbStartCard(view.restart, usbCommand, onCopyUsbCommand)
                        }
                    }
                }
            }
        }
        FooterNote(if (view.phase == SetupPhase.Success) PhoneSetupCopy.successNote(view.restart) else PhoneSetupCopy.intro(progress.computer))
        Spacer(Modifier.height(ShiinaSpacing.xl))
        when (view.phase) {
            // IMP-076: onboarding Step 3 advances to Step 4 ("Next"); Settings is terminal ("Done").
            SetupPhase.Success -> ShiinaButton(if (onboarding) "Next" else PhoneSetupCopy.SUCCESS_DONE, onClose)
            SetupPhase.Unavailable -> ShiinaButton("Got it", onClose)
            SetupPhase.Guide, SetupPhase.Working, SetupPhase.Failed -> {
                when (screen) {
                    SetupScreen.Start -> ShiinaButton("Open accessibility", onClick = { onStepAction(SetupStep.Accessibility) })
                    SetupScreen.Ready -> ShiinaButton("Start assisted setup", onStartAssist)
                    SetupScreen.Running -> if (onManualStop != null) Text(
                        "Stop, set it up myself",
                        style = ShiinaType.Caption, color = LocalShiinaColors.current.ink2,
                        modifier = Modifier.align(Alignment.CenterHorizontally).clickable { onManualStop() }.padding(ShiinaSpacing.base),
                    ) else {}
                    SetupScreen.Computer -> SetupWaitLine(if (working) PhoneSetupCopy.WORKING else "Waiting for the computer to run the command")
                    else -> {}
                }
                Text(
                    PhoneSetupCopy.LATER, style = ShiinaType.Caption, color = LocalShiinaColors.current.ink2,
                    modifier = Modifier.align(Alignment.CenterHorizontally).clickable { onClose() }.padding(ShiinaSpacing.base),
                )
            }
        }
        Spacer(Modifier.height(ShiinaSpacing.xxxl))
    }
}

@Composable
private fun StepRow(
    step: SetupStep,
    number: Int,
    mark: StepMark,
    expanded: Boolean,
    first: Boolean,
    value: String?,
    onClick: (() -> Unit)?,
    body: @Composable () -> Unit,
) {
    val c = LocalShiinaColors.current
    val title = PhoneSetupCopy.step(step).title
    Column(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)) {
        if (!first) Box(Modifier.fillMaxWidth().padding(start = 60.dp).height(0.5.dp).background(c.hair))
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = ShiinaSpacing.xl),
            verticalAlignment = if (expanded) Alignment.Top else Alignment.CenterVertically,
        ) {
            StepMarker(number, mark, expanded)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f).padding(vertical = if (expanded) 15.dp else 11.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title, Modifier.weight(1f),
                        style = if (expanded) ShiinaType.BodyStrong else ShiinaType.Body,
                        color = if (mark == StepMark.Todo || mark == StepMark.Skipped) c.ink3 else c.ink,
                    )
                    value?.let { Text(it, Modifier.padding(start = ShiinaSpacing.lg), style = ShiinaType.Value, color = c.ink3) }
                    if (onClick != null) Icon(ShiinaIcons.ChevronRight, null, Modifier.size(16.dp), tint = c.ink3)
                }
                body()
            }
        }
    }
}

@Composable
private fun StepMarker(n: Int, mark: StepMark, expanded: Boolean) {
    val c = LocalShiinaColors.current
    Box(Modifier.width(30.dp).then(if (expanded) Modifier.padding(top = 14.dp) else Modifier), contentAlignment = Alignment.Center) {
        when (mark) {
            StepMark.Done -> Icon(ShiinaIcons.Check, null, Modifier.size(20.dp), tint = c.ink)
            StepMark.Failed -> Icon(ShiinaIcons.Exclaim, null, Modifier.size(20.dp), tint = c.bad)
            StepMark.Current -> Box(Modifier.size(24.dp).clip(CircleShape).background(c.accent), contentAlignment = Alignment.Center) {
                Text("$n", style = ShiinaType.Label, color = c.onAccent)
            }
            StepMark.Todo, StepMark.Skipped -> Box(
                Modifier.size(24.dp).clip(CircleShape).background(c.fill), contentAlignment = Alignment.Center,
            ) {
                Text(if (mark == StepMark.Skipped) "–" else "$n", style = ShiinaType.Hint, color = c.ink3)
            }
        }
    }
}

private class StepAction(val text: String, val primary: Boolean, val onClick: () -> Unit)

@Composable
private fun CurrentStepBody(
    step: SetupStep,
    view: SetupView,
    onStepAction: (SetupStep) -> Unit,
    onFailureFix: (BuiltinShellFix) -> Unit,
    onAllowNotifications: () -> Unit,
    onOpenPairingChannel: () -> Unit,
    onConfirmStep: (SetupStep) -> Unit,
    onSubmit: (String, Int?) -> Unit,
    onAppInfo: () -> Unit,
    onSkipAccessibility: () -> Unit,
    onRevisit: (SetupStep?) -> Unit,
    onConnectPort: ((Int) -> Unit)?,
    assistPairing: Boolean,
    assistFailed: Boolean,
    onAskUsb: (() -> Unit)?,
) {
    val c = LocalShiinaColors.current
    val copy = PhoneSetupCopy.step(step)
    if (view.canConfirmAccessibility && step == SetupStep.Accessibility) {
        BodyText("Shiina's accessibility is on.")
        StepActions(listOf(StepAction(PhoneSetupCopy.TURNED_ON_NEXT, true) { onConfirmStep(step) }))
        return
    }
    val actions = mutableListOf<StepAction>()
    var manualOpen by rememberSaveable(step) { mutableStateOf(false) }
    if (assistFailed && step != SetupStep.Accessibility && step != SetupStep.Connect) {
        Notice("Couldn't finish automatically. Please do it yourself.")
    }
    view.failure?.let { f ->
        val fc = PhoneSetupCopy.failure(f.reason)
        Column(Modifier.padding(top = ShiinaSpacing.md).fillMaxWidth().background(c.badSoft, androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).padding(horizontal = ShiinaSpacing.lg, vertical = 9.dp)) {
            Text(fc.title, style = ShiinaType.BodyStrong, color = c.bad)
            Text(fc.body, Modifier.padding(top = ShiinaSpacing.xxs), style = ShiinaType.Caption, color = c.ink2)
        }
        if (f.fix != BuiltinShellFix.RunUsbCommand || !view.usbFallback) {
            actions += StepAction(PhoneSetupCopy.fixLabel(f.fix), true) { onFailureFix(f.fix) }
        }
    }
    view.suspect?.let { s ->
        Notice(PhoneSetupCopy.suspect(s))
        actions += StepAction(PhoneSetupCopy.goBackTo(s.step), view.failure == null) { onRevisit(s.step) }
    }
    val fixNotificationsFirst = step == SetupStep.PairingCode && view.needsNotifications && !view.autoRead
    if (step == SetupStep.PairingCode) {
        when (view.notifyIssue) {
            PairingNotifyIssue.NotificationsOff -> {
                Notice(PhoneSetupCopy.NEED_NOTIFICATIONS)
                actions += StepAction(PhoneSetupCopy.ALLOW_NOTIFICATIONS, fixNotificationsFirst, onAllowNotifications)
            }
            PairingNotifyIssue.ChannelOff -> {
                Notice(PhoneSetupCopy.PAIRING_CHANNEL_OFF)
                actions += StepAction(PhoneSetupCopy.OPEN_PAIRING_CHANNEL, fixNotificationsFirst, onOpenPairingChannel)
            }
            PairingNotifyIssue.NotHeadsUp -> if (!view.autoRead) {
                Notice(PhoneSetupCopy.PAIRING_LOWERED)
                actions += StepAction(PhoneSetupCopy.OPEN_HEADS_UP, false, onOpenPairingChannel)
            }
            null -> Unit
        }
    }
    when {
        step == SetupStep.PairingCode && (assistPairing || view.autoRead) -> BodyText(
            if (assistPairing) "Shiina opens the pairing window and reads the code itself." else PhoneSetupCopy.AUTO_READ_HINT,
        )
        step == SetupStep.PairingCode -> NotifyGuide()
        step == SetupStep.Accessibility && view.canConfirmAccessibility -> BodyText("Shiina's accessibility is on. Confirm and Shiina taps through the next steps for you.")
        else -> BodyText(copy.body)
    }
    if (step == SetupStep.PairingCode && view.portFound && !view.autoRead) {
        Text(PhoneSetupCopy.PORT_FOUND, Modifier.padding(top = ShiinaSpacing.xs), style = ShiinaType.Caption, color = c.ok)
    }
    val skipFirst = step == SetupStep.Accessibility && !assistPairing
    if (skipFirst) actions += StepAction(PhoneSetupCopy.ACCESSIBILITY_SKIP, true, onSkipAccessibility)
    if (view.failure == null && copy.action != null) {
        actions += StepAction(if (assistPairing) "Open pairing" else copy.action, !skipFirst && !fixNotificationsFirst) { onStepAction(step) }
    }
    if (step == SetupStep.Accessibility && view.showAppInfo) actions += StepAction(PhoneSetupCopy.APP_INFO, false, onAppInfo)
    if (step == SetupStep.Accessibility && !skipFirst) actions += StepAction(PhoneSetupCopy.ACCESSIBILITY_SKIP_MANUAL, false, onSkipAccessibility)
    if (step in PhoneSetupFlow.CONFIRMABLE) actions += StepAction(PhoneSetupCopy.TURNED_ON_NEXT, false) { onConfirmStep(step) }
    if (step == SetupStep.PairingCode) actions += StepAction(PhoneSetupCopy.MANUAL_TOGGLE, false) { manualOpen = !manualOpen }
    if (step == SetupStep.WirelessDebugging) onAskUsb?.let { actions += StepAction(PhoneSetupCopy.USB_ASK, false, it) }
    if (view.revisiting) actions += StepAction(PhoneSetupCopy.REVISIT_BACK, false) { onRevisit(null) }
    StepActions(actions)

    if (step == SetupStep.PairingCode && manualOpen) ManualCode(askPort = !view.portFound, onSubmit = onSubmit)
    if (step == SetupStep.Connect && view.failure?.reason == BuiltinShellFailure.ConnectFailed) onConnectPort?.let { ConnectPort(it) }
    Trouble(PhoneSetupCopy.trouble(step, assistedDeveloper = false, autoRead = view.autoRead))
}

@Composable
private fun BodyText(text: String) {
    Text(text, Modifier.padding(top = ShiinaSpacing.sm), style = ShiinaType.Caption, color = LocalShiinaColors.current.ink2)
}

@Composable
private fun Notice(text: String) {
    Text(
        text,
        Modifier.padding(top = ShiinaSpacing.md).fillMaxWidth().background(LocalShiinaColors.current.warnSoft, androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
            .padding(horizontal = ShiinaSpacing.lg, vertical = 9.dp),
        style = ShiinaType.Caption, color = LocalShiinaColors.current.ink,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepActions(actions: List<StepAction>) {
    if (actions.isEmpty()) return
    val c = LocalShiinaColors.current
    val primary = actions.firstOrNull { it.primary }
    val ordered = listOfNotNull(primary) + actions.filter { it !== primary }
    FlowRow(
        Modifier.padding(top = ShiinaSpacing.lg),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalArrangement = Arrangement.spacedBy(ShiinaSpacing.xxs),
    ) {
        ordered.forEach { a ->
            if (a === primary) {
                ShiinaButton(a.text, a.onClick, large = true)
            } else {
                Box(Modifier.heightIn(min = 42.dp).clickable(onClick = a.onClick).padding(horizontal = ShiinaSpacing.xs), contentAlignment = Alignment.CenterStart) {
                    Text(a.text, style = ShiinaType.Label, color = c.ink)
                }
            }
        }
    }
}

@Composable
private fun Trouble(lines: List<String>) {
    if (lines.isEmpty()) return
    var open by rememberSaveable(lines) { mutableStateOf(false) }
    Text(
        PhoneSetupCopy.TROUBLE, Modifier.padding(top = ShiinaSpacing.sm).clickable { open = !open }.padding(vertical = ShiinaSpacing.xs),
        style = ShiinaType.Hint, color = LocalShiinaColors.current.ink3,
    )
    if (!open) return
    lines.forEach { Text("· $it", Modifier.padding(top = ShiinaSpacing.xxs), style = ShiinaType.Caption, color = LocalShiinaColors.current.ink2) }
}

@Composable
private fun NotifyGuide() {
    val c = LocalShiinaColors.current
    Column(Modifier.padding(top = ShiinaSpacing.sm), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        PhoneSetupCopy.NOTIFY_GUIDE.forEachIndexed { i, line ->
            Row {
                Text("${i + 1}.", Modifier.width(18.dp), style = ShiinaType.Caption, color = c.ink3)
                Text(line, Modifier.weight(1f), style = ShiinaType.Caption, color = c.ink2)
            }
        }
    }
}

@Composable
private fun ManualCode(askPort: Boolean, onSubmit: (String, Int?) -> Unit) {
    var code by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    Text(PhoneSetupCopy.MANUAL_HINT, Modifier.padding(top = ShiinaSpacing.xs), style = ShiinaType.Hint, color = LocalShiinaColors.current.ink3)
    Text(PhoneSetupCopy.CODE_LABEL, style = ShiinaType.Caption, color = LocalShiinaColors.current.ink2, modifier = Modifier.padding(top = ShiinaSpacing.sm))
    androidx.compose.foundation.text.BasicTextField(
        value = code, onValueChange = { code = it; error = null }, singleLine = true,
        textStyle = ShiinaType.Body.copy(color = LocalShiinaColors.current.ink),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(LocalShiinaColors.current.accent),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        modifier = Modifier.fillMaxWidth().padding(top = ShiinaSpacing.sm),
        decorationBox = { inner -> Box { if (code.isEmpty()) Text("6 digits", style = ShiinaType.Body, color = LocalShiinaColors.current.ink3); inner() } },
    )
    if (askPort) {
        Text(PhoneSetupCopy.PORT_LABEL, style = ShiinaType.Caption, color = LocalShiinaColors.current.ink2, modifier = Modifier.padding(top = ShiinaSpacing.sm))
        Text(PhoneSetupCopy.PORT_HINT, style = ShiinaType.Hint, color = LocalShiinaColors.current.ink3)
        androidx.compose.foundation.text.BasicTextField(
            value = port, onValueChange = { port = it; error = null }, singleLine = true,
            textStyle = ShiinaType.Body.copy(color = LocalShiinaColors.current.ink),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(LocalShiinaColors.current.accent),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth().padding(top = ShiinaSpacing.sm),
            decorationBox = { inner -> Box { if (port.isEmpty()) Text("e.g. 37123", style = ShiinaType.Body, color = LocalShiinaColors.current.ink3); inner() } },
        )
    }
    error?.let { Text(it, Modifier.padding(top = ShiinaSpacing.xs), style = ShiinaType.Hint, color = LocalShiinaColors.current.bad) }
    ShiinaButton(PhoneSetupCopy.SUBMIT, {
        val c = PairingCode.normalize(code)
        val p = if (askPort && port.isNotBlank()) PairingCode.port(port) else null
        error = when {
            c == null -> PhoneSetupCopy.CODE_INVALID
            askPort && port.isNotBlank() && p == null -> PhoneSetupCopy.PORT_INVALID
            else -> null
        }
        if (error == null && c != null) onSubmit(c, p)
    }, large = false)
}

/** Manual connect port: accepts a pasted "IP:port" (takes the tail after the last colon), spaces and full-width digits. */
internal object ConnectPortInput {
    fun parse(text: String): Int? {
        val tail = text.substringAfterLast(':').substringAfterLast(':')
        val digits = tail.filterNot { it.isWhitespace() }.map { ch -> if (ch in '0'..'9') '0' + (ch - '0') else ch }.joinToString("")
        return PairingCode.port(digits)
    }
}

@Composable
private fun ConnectPort(onConnect: (Int) -> Unit) {
    var port by rememberSaveable { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    Text(PhoneSetupCopy.CONNECT_PORT_LABEL, style = ShiinaType.Caption, color = LocalShiinaColors.current.ink2, modifier = Modifier.padding(top = ShiinaSpacing.base))
    Text(if (invalid) PhoneSetupCopy.PORT_INVALID else PhoneSetupCopy.CONNECT_PORT_HINT, style = ShiinaType.Hint, color = if (invalid) LocalShiinaColors.current.bad else LocalShiinaColors.current.ink3)
    androidx.compose.foundation.text.BasicTextField(
        value = port, onValueChange = { port = it; invalid = false }, singleLine = true,
        textStyle = ShiinaType.Body.copy(color = LocalShiinaColors.current.ink),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(LocalShiinaColors.current.accent),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth().padding(top = ShiinaSpacing.base),
        decorationBox = { inner -> Box { if (port.isEmpty()) Text("e.g. 41235", style = ShiinaType.Body, color = LocalShiinaColors.current.ink3); inner() } },
    )
    ShiinaButton(PhoneSetupCopy.CONNECT_PORT_SUBMIT, {
        val p = ConnectPortInput.parse(port)
        invalid = p == null
        if (p != null) onConnect(p)
    }, large = false)
}

@Composable
private fun WorkingLine(scanning: Boolean) {
    Row(Modifier.padding(top = ShiinaSpacing.sm), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(ShiinaSpacing.md)) {
        CircularProgressIndicator(Modifier.size(14.dp), color = LocalShiinaColors.current.accent, strokeWidth = 2.dp)
        Text(
            if (scanning) PhoneSetupCopy.SCANNING_PORTS else PhoneSetupCopy.WORKING,
            style = ShiinaType.Caption, color = LocalShiinaColors.current.ink2,
        )
    }
}

/**
 * USB start card (P97): shown only when wireless debugging looks unusable or
 * stalled. Title/body switch to "run it again" when the helper was already
 * started this way.
 */
@Composable
internal fun UsbStartCard(restart: HelperRestart, command: String, onCopy: () -> Unit) {
    val c = LocalShiinaColors.current
    val (title, body) = PhoneSetupCopy.usbCard(restart)
    Column(Modifier.padding(top = ShiinaSpacing.lg).fillMaxWidth().background(c.bg, androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).padding(ShiinaSpacing.lg)) {
        Text(title, style = ShiinaType.BodyStrong, color = c.ink)
        Text(body, Modifier.padding(top = ShiinaSpacing.xxs), style = ShiinaType.Caption, color = c.ink2)
        Text(
            command, Modifier.padding(top = ShiinaSpacing.md).fillMaxWidth().background(c.surface, androidx.compose.foundation.shape.RoundedCornerShape(10.dp)).padding(ShiinaSpacing.base),
            fontFamily = FontFamily.Monospace, style = ShiinaType.Hint, color = c.ink,
        )
        Spacer(Modifier.height(ShiinaSpacing.md))
        ShiinaButton(PhoneSetupCopy.USB_COPY, onCopy, large = false)
    }
}
