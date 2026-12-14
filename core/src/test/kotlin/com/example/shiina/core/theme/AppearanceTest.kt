package com.example.shiina.core.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearanceTest {

    @Test fun luminance() {
        assertEquals(0f, Appearance.luminance(0, 0, 0), 0.001f)
        assertEquals(1f, Appearance.luminance(255, 255, 255), 0.001f)
        assertEquals(0.299f, Appearance.luminance(255, 0, 0), 0.001f)
        assertEquals(0.587f, Appearance.luminance(0, 255, 0), 0.001f)
        // out-of-range input is clamped, not wrapped
        assertEquals(1f, Appearance.luminance(999, 999, 999), 0.001f)
    }

    @Test fun averageLuminance() {
        assertNull(Appearance.averageLuminance(emptyList()))
        assertEquals(0.5f, Appearance.averageLuminance(listOf(0f, 1f))!!, 0.001f)
        assertEquals(0.4f, Appearance.averageLuminance(listOf(0.2f, 0.4f, 0.6f))!!, 0.001f)
    }

    @Test fun isDarkImageThreshold() {
        assertTrue(Appearance.isDarkImage(0f))
        assertTrue(Appearance.isDarkImage(Appearance.DARK_LUMINANCE_THRESHOLD))
        assertFalse(Appearance.isDarkImage(0.46f))
        assertFalse(Appearance.isDarkImage(1f))
    }

    @Test fun resolveEffectiveDark() {
        // System follows the system flag
        assertTrue(Appearance.resolveEffectiveDark(AppearanceMode.SYSTEM, systemDark = true, imageLuminance = null))
        assertFalse(Appearance.resolveEffectiveDark(AppearanceMode.SYSTEM, systemDark = false, imageLuminance = null))
        // Light / Dark ignore system and image
        assertFalse(Appearance.resolveEffectiveDark(AppearanceMode.LIGHT, systemDark = true, imageLuminance = 0f))
        assertTrue(Appearance.resolveEffectiveDark(AppearanceMode.DARK, systemDark = false, imageLuminance = 1f))
        // Custom follows the image
        assertTrue(Appearance.resolveEffectiveDark(AppearanceMode.CUSTOM, systemDark = false, imageLuminance = 0.1f))
        assertFalse(Appearance.resolveEffectiveDark(AppearanceMode.CUSTOM, systemDark = true, imageLuminance = 0.9f))
        // Custom with no image falls back to system
        assertTrue(Appearance.resolveEffectiveDark(AppearanceMode.CUSTOM, systemDark = true, imageLuminance = null))
        assertFalse(Appearance.resolveEffectiveDark(AppearanceMode.CUSTOM, systemDark = false, imageLuminance = null))
    }

    @Test fun scrimAlpha() {
        // Dark text treatment (light effective): darker image -> stronger light scrim
        assertEquals(0.80f, Appearance.scrimAlpha(0f, effectiveDark = false), 0.001f)
        assertEquals(0.45f, Appearance.scrimAlpha(1f, effectiveDark = false), 0.001f)
        // Light text treatment (dark effective): brighter image -> stronger dark scrim
        assertEquals(0.45f, Appearance.scrimAlpha(0f, effectiveDark = true), 0.001f)
        assertEquals(0.80f, Appearance.scrimAlpha(1f, effectiveDark = true), 0.001f)
        // monotonic within each treatment
        assertTrue(Appearance.scrimAlpha(0.2f, false) > Appearance.scrimAlpha(0.8f, false))
        assertTrue(Appearance.scrimAlpha(0.8f, true) > Appearance.scrimAlpha(0.2f, true))
        // clamped input stays in range
        assertEquals(0.80f, Appearance.scrimAlpha(-1f, effectiveDark = false), 0.001f)
        assertEquals(0.80f, Appearance.scrimAlpha(2f, effectiveDark = true), 0.001f)
    }

    @Test fun scrimAlphaForMode() {
        assertEquals(0f, Appearance.scrimAlpha(AppearanceMode.LIGHT, systemDark = false, imageLuminance = 0.5f), 0.001f)
        assertEquals(0f, Appearance.scrimAlpha(AppearanceMode.CUSTOM, systemDark = false, imageLuminance = null), 0.001f)
        assertTrue(
            Appearance.scrimAlpha(AppearanceMode.CUSTOM, systemDark = false, imageLuminance = 0f) > 0f,
        )
    }
}
