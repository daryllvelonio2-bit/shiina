package com.example.shiina.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.theme.ShiinaIcons

/**
 * IMP-035 (profile baseline): the model-profiles section formerly inlined
 * in [ModelsHub] (IMP-162 one-tap presets), extracted unchanged so the
 * baseline list/apply/save flow lives in one composable. No persistence
 * keys, formats, ordering, or click behavior change: profiles still load
 * via [ModelProfiles.load], apply via [ModelProfiles.apply], and
 * "Save current as profile" still captures via
 * [ModelProfiles.captureCurrent] with the same generated name.
 */
@Composable
fun ModelProfilesSection() {
    val appContext = LocalContext.current
    GroupLabel("Profiles")
    GroupCard {
        var profilesTick by remember { mutableStateOf(0) }
        val profiles = remember(profilesTick) { ModelProfiles.load(appContext) }
        profiles.forEachIndexed { idx, profile ->
            ListRow(
                profile.name,
                subtitle = listOfNotNull(profile.mainModel, profile.visionModel, profile.lightModel)
                    .joinToString(" · ").ifBlank { "Default picks" },
                first = idx == 0,
            ) {
                ModelProfiles.apply(appContext, profile)
                profilesTick++
            }
        }
        ListRow("Save current as profile", subtitle = "Capture today's picks + efforts", icon = ShiinaIcons.Download) {
            ModelProfiles.captureCurrent(appContext, "Profile ${profiles.size - ModelProfiles.BUILTINS.size + 1}")
            profilesTick++
        }
    }
}
