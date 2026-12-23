package com.example.shiina.ui.theme

import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.example.shiina.settings.SettingsMotion

/**
 * IMP-047 (narrowed): reduced-motion respect for theme/components.
 *
 * Reduced motion is on when EITHER signal says so:
 *  - the in-app Animations switch is off ([SettingsMotion] disabled), or
 *  - the system animator duration scale is 0 (accessibility "remove animations").
 *
 * The system check mirrors RegionCaptureOverlay's existing read so behaviour
 * stays consistent across the app. It is read once per composition root
 * (remembered on Context); toggling the system setting takes effect on next
 * recomposition / relaunch, same as the overlay.
 */
@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    val systemReduced = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }
    return !SettingsMotion.enabled || systemReduced
}

/** Effective tween duration: 0 (snap/instant) when reduced motion is on. */
fun reducedAwareMillis(base: Int, reduced: Boolean): Int =
    if (reduced) 0 else SettingsMotion.millis(base)
