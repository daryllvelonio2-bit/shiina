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
import com.example.shiina.chat.ChatState
import com.example.shiina.core.chat.SamplePrompts.TapAction
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType

/**
 * IMP-200 tour host: short card sequence after setup. Skippable at any
 * step; finishing (or skipping) marks done and never re-shows. Sample
 * prompts live on the empty chat (chat/EmptyChat) — this page lists the
 * full gallery grouped by category and, when a chat [chatState] is wired,
 * tapping a row fills that prompt into the composer (never auto-sends)
 * or hides the row from the empty chat (tap the row's trailing
 * "Dismissed" text is only a status label; hiding is the empty-chat ×).
 *
 * [onOpenModels] guides a no-model tap to model setup; both are optional
 * so existing hosts (Settings › tour) keep compiling unchanged.
 */
@Composable
fun OnboardingTourRoot(
    onBack: () -> Unit,
    onDone: () -> Unit,
    chatState: ChatState? = null,
    onOpenModels: (() -> Unit)? = null,
    modelConfigured: Boolean = true,
) {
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
        SamplePrompts.byCategory(SamplePrompts.all).forEach { (category, prompts) ->
            GroupLabel(category)
            GroupCard {
                prompts.forEachIndexed { idx, p ->
                    ListRow(
                        title = p.title,
                        subtitle = p.prompt,
                        first = idx == 0,
                        chevron = false,
                        icon = ShiinaIcons.Sparkles,
                        trailing = {
                            Text(
                                when {
                                    p.key in prefs.dismissed -> "Dismissed"
                                    SamplePrompts.onTap(modelConfigured) == TapAction.GUIDE_TO_MODEL_SETUP -> "Needs model"
                                    else -> ""
                                },
                                style = ShiinaType.Caption, color = c.ink3,
                            )
                        },
                        onClick = {
                            when (SamplePrompts.onTap(modelConfigured)) {
                                TapAction.FILL_COMPOSER -> chatState?.requestFillDraft(p.prompt)
                                TapAction.GUIDE_TO_MODEL_SETUP -> onOpenModels?.invoke()
                            }
                        },
                    )
                }
            }
        }
        if (SamplePrompts.needsModelHint(modelConfigured)) {
            Spacer(Modifier.height(8.dp))
            Text(
                "Connect a model in Settings › Models before sending a sample prompt.",
                style = ShiinaType.Caption,
                color = c.ink2,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
    }
}
