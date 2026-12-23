package com.example.shiina.setup

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * IMP-200 tour host: short card sequence after setup. Skippable at any
 * step; finishing (or skipping) marks done and never re-shows. Sample
 * prompts themselves live on the empty chat (chat/EmptyIdeas) — this page
 * only explains them so the tour never duplicates the composer logic.
 */
@Composable
fun OnboardingTourRoot(onBack: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val prefs = remember(context) { OnboardingTourPrefs(context) }
    var step by remember { mutableStateOf(prefs.step.coerceIn(0, OnboardingTour.steps.lastIndex)) }

    fun finish() {
        prefs.done = true
        prefs.step = 0
        onDone()
    }

    PlainPage(title = "Tour", onBack = onBack) {
        val current = OnboardingTour.steps[step]
        GroupLabel("Quick tour (${step + 1} of ${OnboardingTour.steps.size})")
        GroupCard(note = "You can skip this any time — Shiina works without it.") {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(current.title, style = ShiinaType.Body, color = c.ink)
                Spacer(Modifier.height(6.dp))
                Text(current.body, style = ShiinaType.Caption, color = c.ink2)
            }
        }
        Spacer(Modifier.height(12.dp))
        ShiinaButton(
            text = if (OnboardingTour.isLast(step)) "Finish tour" else "Next",
            onClick = {
                if (OnboardingTour.isLast(step)) finish()
                else {
                    step = OnboardingTour.nextStep(step)
                    prefs.step = step
                }
            },
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Spacer(Modifier.height(8.dp))
        ShiinaButton(
            text = "Skip tour",
            onClick = { finish() },
            large = false,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        GroupLabel("Sample prompts")
        GroupCard {
            SamplePrompts.all.forEachIndexed { idx, p ->
                ListRow(title = p.title, subtitle = p.prompt, first = idx == 0, chevron = false)
            }
        }
    }
}
