package com.example.shiina.settings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.shiina.core.device.shell.SetupPhase
import com.example.shiina.core.device.shell.SetupStep
import com.example.shiina.core.device.shell.SetupView
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType

/**
 * M28 — the guide is one thing per screen (upstream `SetupScreen` + `SetupScreens.pick`).
 * Start: one sentence and one "Open accessibility". Ready: accessibility is on, waiting for
 * "Start assisted setup". Running: assisted setup is tapping through system settings, items tick
 * as they land. Computer: the system has no wireless debugging; the rest is a one-time start
 * command run from a computer. Checklist: manual setup, the classic step list.
 */
internal enum class SetupScreen { Start, Ready, Running, Computer, Checklist }

/**
 * M28 — per-item progress of an assisted run: the switches as read right now; [computer] is
 * "this system has no wireless debugging", so the last item is "start from a computer".
 */
internal data class AutoProgress(
    val developerOptions: Boolean = false,
    val usbDebugging: Boolean = false,
    val wirelessDebugging: Boolean = false,
    val computer: Boolean = false,
)

internal object SetupScreens {
    /** While still on these steps, a phone without wireless debugging finishes them first, then gets the computer command. */
    private val BEFORE_COMPUTER = setOf(SetupStep.Accessibility, SetupStep.DeveloperOptions, SetupStep.UsbDebugging)

    /**
     * The user does one thing (open accessibility); the rest Shiina does. The outcome is one of
     * ready, not done (manual checklist), or no wireless debugging (computer command).
     * [auto] is "this phone can be set up for the user and they did not pick manual";
     * [assisting] is "Shiina is tapping in system settings right now".
     * With [wirelessMissing], automatic and manual alike switch to the computer screen once the
     * earlier steps are done.
     */
    fun pick(
        view: SetupView,
        wirelessMissing: Boolean,
        auto: Boolean,
        assisting: Boolean,
        canConfirmAccessibility: Boolean,
    ): SetupScreen = when {
        assisting && auto -> SetupScreen.Running
        wirelessMissing && view.current !in BEFORE_COMPUTER -> SetupScreen.Computer
        !auto -> SetupScreen.Checklist
        view.phase == SetupPhase.Working -> SetupScreen.Running
        view.phase == SetupPhase.Failed -> SetupScreen.Checklist
        view.current == SetupStep.Accessibility && !canConfirmAccessibility -> SetupScreen.Start
        else -> SetupScreen.Ready
    }
}

/** One thing per screen: the content sits in the middle; scrolls when it does not fit. */
@Composable
internal fun SetupCentered(modifier: Modifier, content: @Composable () -> Unit) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) { content() }
    }
}

/** The big art, big title and one grey line of a one-thing screen. */
@Composable
internal fun SetupHero(art: @Composable () -> Unit, title: String, lead: String?, modifier: Modifier = Modifier) {
    val c = LocalShiinaColors.current
    Column(modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        art()
        Text(title, Modifier.padding(top = 24.dp), style = SetupHeroTitle, color = c.ink, textAlign = TextAlign.Center)
        lead?.let { Text(it, Modifier.padding(top = 8.dp), style = ShiinaType.Body, color = c.ink2, textAlign = TextAlign.Center) }
    }
}

private val SetupHeroTitle = ShiinaType.LargeTitle.copy(fontSize = 23.sp, lineHeight = 30.sp)
private val SetupArtShape = RoundedCornerShape(32.dp)

/** The Start hero: phone on a light tile. */
@Composable
internal fun SetupPhoneTile() = SetupArtTile(ShiinaIcons.Phone, dark = false)

/** The Ready hero: tick on a dark tile (accessibility is on). */
@Composable
internal fun SetupDoneTile() = SetupArtTile(ShiinaIcons.Check, dark = true)

/** A rounded square with an icon: [dark] is a dark tile with a light icon (done), otherwise surface. */
@Composable
private fun SetupArtTile(icon: androidx.compose.ui.graphics.vector.ImageVector, dark: Boolean) {
    val c = LocalShiinaColors.current
    Box(Modifier.size(104.dp).background(if (dark) c.ink else c.surface, SetupArtShape), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(44.dp), tint = if (dark) c.surface else c.ink)
    }
}

/** The spinning circle of an assisted run, phone in the middle. */
@Composable
internal fun SetupRing() {
    val c = LocalShiinaColors.current
    Box(Modifier.size(104.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.fillMaxSize(), color = c.ink, trackColor = c.hair, strokeWidth = 3.dp)
        Icon(ShiinaIcons.Phone, null, Modifier.size(36.dp), tint = c.ink)
    }
}

/**
 * The assisted-run items: done ones ticked, the current one spinning, the rest grey.
 * [connecting] leaves only the last item. Read live from [AutoProgress].
 */
@Composable
internal fun SetupRunList(p: AutoProgress, connecting: Boolean) {
    val c = LocalShiinaColors.current
    val items = buildList {
        add("Turn on developer options" to p.developerOptions)
        add("Turn on USB debugging" to p.usbDebugging)
        if (p.computer) add("Start from a computer" to false)
        else {
            add("Turn on wireless debugging" to (p.wirelessDebugging || connecting))
            add("Connect to the helper" to false)
        }
    }
    val current = items.indexOfFirst { !it.second }
    Column(Modifier.padding(top = 26.dp).width(220.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items.forEachIndexed { i, (label, done) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                    when {
                        done -> SetupDoneDot(20.dp)
                        i == current -> CircularProgressIndicator(Modifier.size(16.dp), color = c.ink, strokeWidth = 2.dp)
                        else -> Box(Modifier.size(18.dp).border(1.5.dp, c.ink3.copy(alpha = 0.6f), CircleShape))
                    }
                }
                Spacer(Modifier.width(12.dp))
                Text(label, style = ShiinaType.Body, color = if (done || i == current) c.ink else c.ink3)
            }
        }
    }
}

/** Done: a dark dot with a tick. */
@Composable
private fun SetupDoneDot(size: Dp) {
    val c = LocalShiinaColors.current
    Box(Modifier.size(size).background(c.ink, CircleShape), contentAlignment = Alignment.Center) {
        Icon(ShiinaIcons.Check, null, Modifier.size(size * 0.6f), tint = c.surface)
    }
}

/** A small spinner plus one line saying what is being waited for. */
@Composable
internal fun SetupWaitLine(text: String) {
    val c = LocalShiinaColors.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(Modifier.size(13.dp), color = c.ink2, strokeWidth = 2.dp)
        Spacer(Modifier.width(8.dp))
        Text(text, style = ShiinaType.Caption, color = c.ink2)
    }
}

/**
 * A phone without wireless debugging: developer options and USB debugging are already on; what
 * remains is running the start command once from a computer over USB.
 * [again] is true when the helper was originally started by that command and has stopped.
 */
@Composable
internal fun SetupComputerStart(command: String, onCopy: () -> Unit, modifier: Modifier, again: Boolean = false) {
    val c = LocalShiinaColors.current
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp).padding(bottom = 16.dp),
    ) {
        SetupHero(
            { SetupArtTile(ShiinaIcons.Monitor, dark = false) },
            if (again) "Run the start command again" else "Start once from a computer",
            "Developer options and USB debugging are on. Connect this phone to a computer with a " +
                "USB cable and run the command below once; the helper starts and Shiina continues on its own.",
        )
        Row(Modifier.padding(top = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            SetupDoneDot(24.dp)
            Spacer(Modifier.width(12.dp))
            Text("Developer options and USB debugging are on", Modifier.weight(1f), style = ShiinaType.Body, color = c.ink2)
            Text("Done", style = ShiinaType.Caption, color = c.ink3)
        }
        Row(Modifier.padding(top = 18.dp)) {
            Box(Modifier.size(24.dp).background(c.ink, CircleShape), contentAlignment = Alignment.Center) {
                Text("2", style = ShiinaType.Label.copy(fontWeight = FontWeight.Bold), color = c.surface)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("On the computer, run", style = ShiinaType.BodyStrong, color = c.ink)
                Text(
                    "Any computer with adb works. Copy the command and run it in a terminal.",
                    Modifier.padding(top = 3.dp), style = ShiinaType.Caption, color = c.ink2,
                )
                SetupCommandBlock(command, onCopy, Modifier.padding(top = 12.dp))
            }
        }
    }
}

/** A dark block with the command, and "Copy" at the bottom right. */
@Composable
private fun SetupCommandBlock(command: String, onCopy: () -> Unit, modifier: Modifier = Modifier) {
    val c = LocalShiinaColors.current
    Column(
        modifier.fillMaxWidth().background(c.ink, RoundedCornerShape(14.dp))
            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 10.dp),
    ) {
        Text(
            command, fontFamily = FontFamily.Monospace, style = ShiinaType.Hint, color = c.surface,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.size(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            SetupCopyPill(onCopy)
        }
    }
}

/** The small light-on-dark copy pill inside the command block. */
@Composable
private fun SetupCopyPill(onCopy: () -> Unit) {
    val c = LocalShiinaColors.current
    Box(
        Modifier.background(c.surface.copy(alpha = 0.16f), RoundedCornerShape(12.dp))
            .clickable(onClick = onCopy).padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text("Copy", style = ShiinaType.Label, color = c.surface)
    }
}
