package com.example.shiina.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons

/**
 * IMP-035 profile baseline, IMP-162 presets: the model-profiles section
 * extracted from [ModelsHub]. Profiles load via [ModelProfiles.load]
 * (seeded Coding/Fast/Deep/Privacy built-ins first, then user-saved
 * ones), apply atomically via [ModelProfiles.apply], and "Save current
 * as profile" captures via [ModelProfiles.captureCurrent]. The row whose
 * picks match the current roles carries a check + "Active" value; user
 * profiles get a trailing delete affordance (built-ins do not).
 */
@Composable
fun ModelProfilesSection(onApplied: () -> Unit = {}) {
    val appContext = LocalContext.current
    val colors = LocalShiinaColors.current
    GroupLabel("Profiles")
    GroupCard {
        var profilesTick by remember { mutableStateOf(0) }
        val profiles = remember(profilesTick) { ModelProfiles.load(appContext) }
        val activeName = remember(profilesTick) { ModelProfiles.loadActiveName(appContext) }
        profiles.forEachIndexed { idx, profile ->
            val isActive = remember(profilesTick, profile.name) {
                ModelProfiles.isActive(appContext, profile)
            }
            val subtitle = listOfNotNull(
                profile.description,
                profile.mainModel,
                profile.visionModel,
                profile.lightModel,
                profile.decisionModel,
            ).joinToString(" · ").ifBlank { "Default picks" }
            ListRow(
                profile.name,
                subtitle = subtitle,
                first = idx == 0,
                value = if (isActive) "Active" else null,
                trailing = {
                    if (isActive) {
                        Icon(
                            ShiinaIcons.Check,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                },
            ) {
                ModelProfiles.apply(appContext, profile)
                onApplied()
                profilesTick++
            }
            if (!profile.builtin) {
                ListRow(
                    "Delete ${profile.name}",
                    subtitle = "Remove this saved profile",
                    icon = ShiinaIcons.Trash,
                    danger = true,
                ) {
                    ModelProfiles.deleteCustom(appContext, profile.name)
                    profilesTick++
                }
            }
        }
        ListRow("Save current as profile", subtitle = "Capture today's picks + efforts", icon = ShiinaIcons.Download) {
            ModelProfiles.captureCurrent(appContext, "Profile ${profiles.size - ModelProfiles.BUILTIN_NAMES.size + 1}")
            profilesTick++
        }
        if (activeName != null) {
            ListRow("Clear active preset", subtitle = "Forget which preset is active", icon = ShiinaIcons.Close) {
                ModelProfiles.clearActive(appContext)
                profilesTick++
            }
        }
    }
}
