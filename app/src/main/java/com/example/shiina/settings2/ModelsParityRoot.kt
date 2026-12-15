package com.example.shiina.settings2

import androidx.compose.animation.AnimatedVisibility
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
import com.example.shiina.settings.ProviderModelFactory
import com.example.shiina.settings.ProviderStore
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * P228 — model sub-pages parity root (Mika `ModelSubPage`).
 *
 * Real today (ProviderStore is the only store): Providers list (name/kind/
 * baseUrl/model count), AllModels (flattened, Main badge), Main role row.
 * Named honestly-empty (no getter, no invented state): ProviderDetail edit,
 * Fallbacks/FallbackPick, Groups/GroupEdit, Decision, SignIn, Context/
 * Reasoning — P38/P39/P48 work has no app store in this tree. Vision/Image/
 * Video roles read the real `SettingsPrefs` getters (persisted snapshot).
 * [onAddProvider] opens the host vendor flow; null = disabled with reason.
 */
@Composable
fun ModelsParityRoot(
    onBack: () -> Unit,
    onAddProvider: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val providers = remember(context) { ProviderStore.load(context) }
    val mainModel = remember(context) { ProviderStore.loadMainModel(context) }
    val vision = remember(context) { SettingsPrefs.getVisionChoice(context) }
    val imageModel = remember(context) { SettingsPrefs.getImageModel(context) }
    val videoModel = remember(context) { SettingsPrefs.getVideoModel(context) }
    val c = LocalShiinaColors.current

    var expanded by remember { mutableStateOf(setOf("Providers", "Roles")) }
    fun toggle(section: String) {
        expanded = if (section in expanded) expanded - section else expanded + section
    }

    PlainPage(title = "Models", onBack = onBack) {
        ParitySection("Providers", "Providers" in expanded, { toggle("Providers") }) {
            if (providers.isEmpty()) {
                ListRow(
                    "No providers yet",
                    subtitle = "Add one below; saved providers appear here.",
                    first = true, chevron = false,
                )
            } else {
                providers.forEachIndexed { idx, provider ->
                    ListRow(
                        title = provider.name,
                        subtitle = listOfNotNull(
                            ProviderModelFactory.kindOf(provider).takeIf { it.isNotBlank() },
                            provider.baseUrl.takeIf { it.isNotBlank() },
                            "${provider.models.size} models",
                            if (mainModel != null && mainModel in provider.models) "holds the main model" else null,
                        ).joinToString(" · "),
                        first = idx == 0, chevron = false,
                    )
                }
            }
        }
        ParitySection("All models", "AllModels" in expanded, { toggle("AllModels") }) {
            val allModels = providers.flatMap { provider ->
                provider.models.map { model -> model to provider.name }
            }
            if (allModels.isEmpty()) {
                ListRow(
                    "No models saved",
                    subtitle = "Models come from the provider lists you saved.",
                    first = true, chevron = false,
                )
            } else {
                allModels.forEachIndexed { idx, (model, owner) ->
                    ListRow(
                        title = model, subtitle = owner,
                        value = if (model == mainModel) "Main" else null,
                        first = idx == 0, chevron = false,
                    )
                }
            }
        }
        ParitySection("Roles", "Roles" in expanded, { toggle("Roles") }) {
            ListRow(
                "Main model", value = mainModel ?: "Not set",
                first = true, chevron = false,
            )
            ListRow("Vision model", value = vision, chevron = false)
            ListRow("Image model", value = imageModel ?: "—", chevron = false)
            ListRow("Video model", value = videoModel ?: "—", chevron = false)
            ListRow("Light / decision model", value = "—", chevron = false)
        }
        ParitySection("Fallbacks", "Fallbacks" in expanded, { toggle("Fallbacks") }) {
            HonestEmptyRow(
                "No fallback chain stored",
                "ProviderStore has no fallback setting in this tree, so there is nothing to show.",
            )
        }
        ParitySection("Groups", "Groups" in expanded, { toggle("Groups") }) {
            HonestEmptyRow(
                "No model groups stored",
                "ProviderStore has no group setting in this tree, so there is nothing to show.",
            )
        }
        ParitySection("Decision", "Decision" in expanded, { toggle("Decision") }) {
            HonestEmptyRow(
                "No decision model stored",
                "ProviderStore records no decision routing in this tree, so there is nothing to show.",
            )
        }
        ParitySection("Context & reasoning", "Context" in expanded, { toggle("Context") }) {
            HonestEmptyRow(
                "No per-model context stored",
                "ProviderStore has no context/reasoning setting in this tree, so there is nothing to show.",
            )
        }
        if (onAddProvider != null) {
            GroupCard {
                ListRow("+ Add provider", first = true) { onAddProvider() }
            }
        } else {
            Text(
                "Add provider — not wired in this host. The host opens the vendor form through this callback.",
                style = ShiinaType.Caption, color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            GroupCard {
                ListRow("+ Add provider", first = true, enabled = false, chevron = false)
            }
        }
        Text(
            "Provider detail, fallback pick, group edit, sign-in and directory forms " +
                "need a ProviderStore extension (host-owned); this page does not fake them.",
            style = ShiinaType.Caption, color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun HonestEmptyRow(title: String, subtitle: String) {
    ListRow(title, subtitle = subtitle, first = true, chevron = false)
}

@Composable
private fun ParitySection(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable () -> Unit,
) {
    GroupLabel(title)
    GroupCard {
        ListRow(
            title = title,
            value = if (expanded) "Hide" else "Show",
            first = true,
        ) { onToggle() }
        AnimatedVisibility(visible = expanded) { content() }
    }
}
