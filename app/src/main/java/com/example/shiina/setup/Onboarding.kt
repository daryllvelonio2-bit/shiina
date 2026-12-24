package com.example.shiina.setup
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaSpacing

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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
            .verticalScroll(rememberScrollState()).padding(horizontal = ShiinaSpacing.xl),
    ) {
        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            Text(
                "Skip setup", style = ShiinaType.Body, color = c.ink2,
                modifier = Modifier.clickable { onSkipSetup() }.padding(ShiinaSpacing.md),
            )
        }
        Spacer(Modifier.height(ShiinaSpacing.xl))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            ShiinaLogo(size = 76.dp, radius = 20.dp)
        }
        Spacer(Modifier.height(ShiinaSpacing.xxl))
        Text("Hi, I’m Shiina", style = ShiinaType.LargeTitle, color = c.ink, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(ShiinaSpacing.md))
        Text(
            "Your personal assistant on your phone.\nTell me what to do and I’ll get it done in the background.",
            style = ShiinaType.Body, color = c.ink2,
        )
        Spacer(Modifier.height(ShiinaSpacing.xxl))
        WelcomeFeatures()
        Spacer(Modifier.height(ShiinaSpacing.xxxl))
        ProgressDots(current = 0, total = 4)
        Spacer(Modifier.height(ShiinaSpacing.xl))
        Text("Before you start: set up a model, turn on phone control, and grant the app access it needs. About 3 minutes. No Wireless debugging button on this phone? That's fine — Shiina falls back to USB debugging + accessibility, or chat only for now.", style = ShiinaType.Hint, color = c.ink3)
        Spacer(Modifier.height(ShiinaSpacing.lg))
        ShiinaButton("Get started", onGetStarted)
        Spacer(Modifier.height(ShiinaSpacing.xxxl))
    }
}

@Composable
private fun WelcomeFeatures() {
    val c = LocalShiinaColors.current
    val features = listOf(
        Triple(ShiinaIcons.Grid, "Use apps", "Taps, types and scrolls on a background screen, leaving yours free"),
        Triple(ShiinaIcons.Globe, "Browse the web", "Built-in browser to read pages, compare prices and look things up"),
        Triple(ShiinaIcons.Description, "Work with files", "Spreadsheets, PDFs and data, computed and organized in a separate environment"),
        Triple(ShiinaIcons.Calendar, "Do it on schedule", "Daily, weekly, or automatically when a condition is met"),
    )
    Surface(color = c.surface, shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
        Column {
            features.forEachIndexed { idx, (icon, title, body) ->
                if (idx > 0) Box(Modifier.fillMaxWidth().padding(start = 64.dp).height(0.5.dp).background(c.hair))
                Row(Modifier.padding(horizontal = ShiinaSpacing.xl, vertical = 14.dp), verticalAlignment = Alignment.Top) {
                    Box(Modifier.size(36.dp).clip(RoundedCornerShape(9.dp)).background(c.fill), contentAlignment = Alignment.Center) {
                        Icon(icon, contentDescription = null, tint = c.ink2, modifier = Modifier.size(20.dp))
                    }
                    Spacer(Modifier.width(ShiinaSpacing.lg))
                    Column {
                        Text(title, style = ShiinaType.BodyStrong, color = c.ink)
                        Text(body, style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(top = ShiinaSpacing.xxs))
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
    /**
     * A24: host callback for the "Token usage" row. Agent 1 wires this to
     * Route.Feature('Token usage') / the usage page; the default keeps every
     * existing caller compiling until then.
     */
    onOpenUsage: () -> Unit = {},
) {
    val c = LocalShiinaColors.current
    Column(
        modifier = Modifier.fillMaxSize().background(c.bg).statusBarsPadding().navigationBarsPadding()
            .verticalScroll(rememberScrollState()).padding(horizontal = ShiinaSpacing.xl),
    ) {
        Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            // IMP-043: standard onboarding header — leading Back chevron,
            // trailing Skip (same pattern as PermissionsSetupPage).
            IconButton(onClick = onBack) {
                Icon(ShiinaIcons.ChevronLeft, contentDescription = "Back", tint = c.ink, modifier = Modifier.size(22.dp))
            }
            Text("Set up a model", style = ShiinaType.Title, color = c.ink, modifier = Modifier.weight(1f))
            Text("Skip setup", style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.clickable { onSkipSetup() }.padding(ShiinaSpacing.md))
        }
        Text(
            "Shiina thinks with your own model service. Connect a provider first; once it's connected, the main model is picked for you.",
            style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(bottom = ShiinaSpacing.lg),
        )
        // providers first (onboarding order)
        GroupCard {
            ListRow("Providers", value = "${state.providers.size} providers", first = true) { onProviders() }
            ListRow("Token usage", value = null) { onOpenUsage() }
        }
        // M18: with no provider yet the role card cannot be used, so it is not shown —
        // this step is only "connect one"; once a provider exists the card follows the
        // provider card (onDone/pick auto-selects the main model).
        if (state.providers.isNotEmpty()) {
            GroupCard {
                if (state.mainModel != null) {
                    ListRow("Main model", subtitle = state.mainModel, icon = ShiinaIcons.Sparkles, first = true) { onOpenRole("Main model") }
                } else {
                    ListRow("Main model", icon = ShiinaIcons.Sparkles, value = "Not set", first = true) { onOpenRole("Main model") }
                }
                ListRow("Vision model", icon = ShiinaIcons.Visibility, value = state.visionChoice) { onOpenRole("Vision model") }
                ListRow(
                    "Decision model", icon = ShiinaIcons.Shield,
                    subtitle = state.decisionModel?.let { "$it · ${state.approvalMode}" },
                    value = if (state.decisionModel == null) "Off" else null,
                ) { onOpenRole("Decision model") }
            }
            Text("Only the main model is required; the vision and decision models can wait.", style = ShiinaType.Hint, color = c.ink3, modifier = Modifier.padding(horizontal = ShiinaSpacing.xl, vertical = ShiinaSpacing.md))
        } else {
            Text(
                "No provider yet. Add one whenever you like — chat will say a model is still missing until then.",
                style = ShiinaType.Hint, color = c.ink3, modifier = Modifier.padding(horizontal = ShiinaSpacing.xl, vertical = ShiinaSpacing.md),
            )
        }
        Spacer(Modifier.height(ShiinaSpacing.xl))
        ProgressDots(current = 1, total = 4)
        Spacer(Modifier.height(ShiinaSpacing.lg))
        ShiinaButton("Next", onNext, enabled = state.mainModel != null)
        // Checklist #2: say why Next is disabled, in place.
        Text(
            when {
                state.mainModel != null -> "Main model picked — you can continue."
                state.providers.isEmpty() -> "Next unlocks after you add a provider and pick its main model."
                else -> "Next unlocks after you pick a main model above."
            },
            style = ShiinaType.Caption, color = c.ink3,
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(horizontal = ShiinaSpacing.xl, vertical = ShiinaSpacing.xs),
        )
        Spacer(Modifier.height(ShiinaSpacing.md))
        // IMP-076: "Later" advances to the next step instead of skipping
        // Phone & App access entirely (onNext, not onSkipSetup).
        Text(
            "Later", style = ShiinaType.Body, color = c.ink2,
            modifier = Modifier.align(Alignment.CenterHorizontally).clickable { onNext() }.padding(ShiinaSpacing.base),
        )
        Spacer(Modifier.height(ShiinaSpacing.xxxl))
    }
}

data class SetupStep(val title: String, val action: String, val explanation: String)

/**
 * A21/P93 + A22: the real phone-setup wizard. All step state lives in
 * [PhoneSetupWizard] (setup/PhoneSetupFlow.kt) and is recomputed from polled
 * device checks (developer options, USB debugging, accessibility, wireless
 * debugging); `phoneReady` is derived via `phoneReadyNow` there (accessibility
 * on + wireless on-or-absent on this phone), never set
 * locally. Pairing/connect entry points are host callbacks (core AdbPairing
 * has no Android glue in :app yet, so the default honest manual path shows).
 */
@Composable
fun PhoneSetupPage(
    state: SettingsState,
    onBack: () -> Unit,
    onNotNow: () -> Unit,
    onDone: () -> Unit,
    onPair: ((port: Int, code: String) -> Result<Unit>)? = null,
    onConnect: ((port: Int) -> Result<Unit>)? = null,
    /** IMP-076: Step-3 button label ("Next" in onboarding, "Done" in Settings). */
    onboarding: Boolean = false,
) {
    val c = LocalShiinaColors.current
    Column(
        modifier = Modifier.fillMaxSize().background(c.bg).statusBarsPadding().navigationBarsPadding()
            .verticalScroll(rememberScrollState()),
    ) {
        Text(
            "Phones without Wireless debugging (Android 10/older): those steps are skipped — USB debugging + accessibility is the path, or chat only for now.",
            style = ShiinaType.Hint, color = c.ink3,
            modifier = Modifier.padding(horizontal = ShiinaSpacing.xl, vertical = ShiinaSpacing.md),
        )
        PhoneSetupWizard(
            state = state,
            onBack = onBack,
            onNotNow = onNotNow,
            onDone = onDone,
            onPair = onPair,
            onConnect = onConnect,
            onboarding = onboarding,
        )
    }
}
