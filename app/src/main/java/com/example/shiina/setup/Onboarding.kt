package com.example.shiina.setup

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Language
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.shiina.settings.SettingsState
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.ProgressDots
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaLogo
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

@Composable
fun WelcomePage(onGetStarted: () -> Unit, onSkipSetup: () -> Unit) {
    val c = LocalShiinaColors.current
    Column(
        modifier = Modifier.fillMaxSize().background(c.bg).statusBarsPadding().navigationBarsPadding()
            .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
    ) {
        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            Text(
                "Skip setup", style = ShiinaType.Body, color = c.ink2,
                modifier = Modifier.clickable { onSkipSetup() }.padding(8.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            ShiinaLogo(size = 76.dp, radius = 20.dp)
        }
        Spacer(Modifier.height(20.dp))
        Text("Hi, I’m Shiina", style = ShiinaType.LargeTitle, color = c.ink, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        Text(
            "Your personal assistant on your phone.\nTell me what to do and I’ll get it done in the background.",
            style = ShiinaType.Body, color = c.ink2,
        )
        Spacer(Modifier.height(20.dp))
        WelcomeFeatures()
        Spacer(Modifier.height(24.dp))
        ProgressDots(current = 0)
        Spacer(Modifier.height(16.dp))
        Text("Before you start: set up a model and turn on phone control. About 3 minutes.", style = ShiinaType.Hint, color = c.ink3)
        Spacer(Modifier.height(12.dp))
        ShiinaButton("Get started", onGetStarted)
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun WelcomeFeatures() {
    val c = LocalShiinaColors.current
    val features = listOf(
        Triple(Icons.Filled.Apps, "Use apps", "Taps, types and scrolls on a background screen, leaving yours free"),
        Triple(Icons.Filled.Language, "Browse the web", "Built-in browser to read pages, compare prices and look things up"),
        Triple(Icons.Filled.Description, "Work with files", "Spreadsheets, PDFs and data, computed and organized in a separate environment"),
        Triple(Icons.Filled.CalendarMonth, "Do it on schedule", "Daily, weekly, or automatically when a condition is met"),
    )
    Surface(color = c.surface, shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
        Column {
            features.forEachIndexed { idx, (icon, title, body) ->
                if (idx > 0) Box(Modifier.fillMaxWidth().padding(start = 64.dp).height(0.5.dp).background(c.hair))
                Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.Top) {
                    Box(Modifier.size(36.dp).clip(RoundedCornerShape(9.dp)).background(c.fill), contentAlignment = Alignment.Center) {
                        Icon(icon, contentDescription = null, tint = c.ink2, modifier = Modifier.size(20.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(title, style = ShiinaType.BodyStrong, color = c.ink)
                        Text(body, style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(top = 2.dp))
                    }
                }
            }
        }
    }
}

@Composable
fun ModelSetupPage(
    state: SettingsState,
    onBack: () -> Unit,
    onNext: () -> Unit,
    onOpenRole: (String) -> Unit,
    onProviders: () -> Unit,
    onSkipSetup: () -> Unit,
) {
    val c = LocalShiinaColors.current
    Column(
        modifier = Modifier.fillMaxSize().background(c.bg).statusBarsPadding().navigationBarsPadding()
            .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
    ) {
        Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Set up a model", style = ShiinaType.Title, color = c.ink, modifier = Modifier.weight(1f))
            Text("Skip setup", style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.clickable { onSkipSetup() }.padding(8.dp))
            Text("Back", style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.clickable { onBack() }.padding(8.dp))
        }
        Text(
            "Shiina thinks with your own model service. Connect a provider first, then pick a model for each job.",
            style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(bottom = 12.dp),
        )
        // providers first (onboarding order)
        GroupCard {
            ListRow("Providers", value = "${state.providers.size} providers", first = true) { onProviders() }
            ListRow("Token usage", value = null) { }
        }
        GroupCard {
            if (state.mainModel != null) {
                ListRow("Main model", subtitle = state.mainModel, icon = Icons.Filled.AutoAwesome, first = true) { onOpenRole("Main model") }
            } else {
                ListRow("Main model", icon = Icons.Filled.AutoAwesome, value = "Not set", first = true) { onOpenRole("Main model") }
            }
            ListRow("Vision model", icon = Icons.Filled.Visibility, value = state.visionChoice) { onOpenRole("Vision model") }
        }
        Text("Only the main model is required; the vision model can wait.", style = ShiinaType.Hint, color = c.ink3, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        Spacer(Modifier.height(16.dp))
        ProgressDots(current = 1)
        Spacer(Modifier.height(12.dp))
        ShiinaButton("Next", onNext, enabled = state.mainModel != null)
        Spacer(Modifier.height(8.dp))
        Text(
            "Skip setup", style = ShiinaType.Body, color = c.ink2,
            modifier = Modifier.align(Alignment.CenterHorizontally).clickable { onSkipSetup() }.padding(10.dp),
        )
        Spacer(Modifier.height(24.dp))
    }
}

data class SetupStep(val title: String, val action: String, val explanation: String)

@Composable
fun PhoneSetupPage(state: SettingsState, onBack: () -> Unit, onNotNow: () -> Unit, onDone: () -> Unit) {
    val c = LocalShiinaColors.current
    var current by remember { mutableIntStateOf(0) }
    var doneSteps by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var skippedSteps by remember { mutableStateOf<Set<Int>>(emptySet()) }
    val steps = listOf(
        SetupStep("Turn on Developer options", "Open About phone", "In Settings › About phone, tap “Build number” 7 times."),
        SetupStep("Turn on USB debugging", "Open Developer options", "Turn on USB debugging in Developer options."),
        SetupStep("Turn on accessibility", "Skip", "You can skip this — Shiina turns it on after pairing."),
        SetupStep("Turn on Wireless debugging", "Open Developer options", "Pairing over Wi-Fi lets Shiina connect without a cable."),
        SetupStep("Pair with a code", "Pair", "When the code appears, wait a few seconds — Shiina reads it itself."),
        SetupStep("Connect automatically", "Connect", "Pairing and connecting, just a few seconds."),
    )
    val finished = doneSteps.size + skippedSteps.size >= steps.size
    fun advance(markDone: Boolean) {
        val idx = current
        if (markDone) doneSteps = doneSteps + idx else skippedSteps = skippedSteps + idx
        val handled = (if (markDone) doneSteps + idx else skippedSteps + idx)
        current = steps.indices.firstOrNull { it !in handled } ?: steps.lastIndex
    }
    Column(
        modifier = Modifier.fillMaxSize().background(c.bg).statusBarsPadding().navigationBarsPadding()
            .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
    ) {
        Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Phone control", style = ShiinaType.Title, color = c.ink, modifier = Modifier.weight(1f))
            Text("Skip setup", style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.clickable { onNotNow() }.padding(8.dp))
            Text("Back", style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.clickable { onBack() }.padding(8.dp))
        }
        if (finished) {
            Surface(color = c.surface, shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Column(Modifier.padding(20.dp)) {
                    Text("Phone control is ready", style = ShiinaType.Title, color = c.ink)
                    Spacer(Modifier.height(6.dp))
                    Text("Shiina can now use apps for you.", style = ShiinaType.Body, color = c.ink2)
                }
            }
            Spacer(Modifier.height(20.dp))
            ProgressDots(current = 2)
            Spacer(Modifier.height(12.dp))
            ShiinaButton("Start using Shiina", {
                if (skippedSteps.isEmpty()) state.phoneReady = true
                onDone()
            })
            Spacer(Modifier.height(24.dp))
            return@Column
        }
        GroupLabel("Step ${current + 1} of ${steps.size}")
        Surface(color = c.surface, shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
            Column {
                steps.forEachIndexed { idx, step ->
                    val isDone = idx in doneSteps
                    val isSkipped = idx in skippedSteps
                    val isCurrent = idx == current && !isDone && !isSkipped
                    if (idx > 0) Box(Modifier.fillMaxWidth().padding(start = 56.dp).height(0.5.dp).background(c.hair))
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            when {
                                isDone -> Box(Modifier.size(24.dp).clip(CircleShape).background(c.okSoft), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Filled.Check, contentDescription = null, tint = c.ok, modifier = Modifier.size(14.dp))
                                }
                                isSkipped -> Box(Modifier.size(24.dp).clip(CircleShape).background(c.fill), contentAlignment = Alignment.Center) {
                                    Text("–", style = ShiinaType.Caption, color = c.ink3)
                                }
                                isCurrent -> Box(Modifier.size(24.dp).clip(CircleShape).background(c.accent), contentAlignment = Alignment.Center) {
                                    Text("${idx + 1}", style = ShiinaType.Caption.copy(fontWeight = FontWeight.Bold), color = c.onAccent)
                                }
                                else -> Box(Modifier.size(24.dp).clip(CircleShape).background(c.fill), contentAlignment = Alignment.Center) {
                                    Text("${idx + 1}", style = ShiinaType.Caption, color = c.ink3)
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Text(
                                step.title,
                                style = ShiinaType.Body.copy(fontWeight = if (isCurrent) FontWeight.Medium else FontWeight.Normal),
                                color = if (isCurrent || isDone) c.ink else c.ink3,
                                modifier = Modifier.weight(1f),
                            )
                            if (isDone) Text("On", style = ShiinaType.Caption, color = c.ink3)
                            if (isSkipped) Text("Skipped", style = ShiinaType.Caption, color = c.ink3)
                        }
                        if (isCurrent) {
                            Spacer(Modifier.height(10.dp))
                            Text(step.explanation, style = ShiinaType.Caption, color = c.ink2)
                            Spacer(Modifier.height(12.dp))
                            ShiinaButton(step.action, {
                                advance(step.action != "Skip")
                            })
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "It’s on, next",
                                style = ShiinaType.Caption, color = c.ink2,
                                modifier = Modifier.fillMaxWidth().clickable {
                                    advance(true)
                                }.padding(8.dp),
                            )
                            Text(
                                "Skip this step",
                                style = ShiinaType.Caption, color = c.ink2,
                                modifier = Modifier.fillMaxWidth().clickable {
                                    advance(false)
                                }.padding(8.dp),
                            )
                            Text("Having trouble?", style = ShiinaType.Hint, color = c.ink3, modifier = Modifier.padding(8.dp))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        ProgressDots(current = 2)
        Spacer(Modifier.height(12.dp))
        Text(
            "Skip setup", style = ShiinaType.Body, color = c.ink2,
            modifier = Modifier.align(Alignment.CenterHorizontally).clickable { onNotNow() }.padding(10.dp),
        )
        Spacer(Modifier.height(24.dp))
    }
}
