package com.example.shiina.core.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-161 studio guard tests against the actual Appearance API:
 * WCAG contrast of the image-vs-ink pair, scrim suggestion, slider clamps.
 */
class AppearanceContrastTest {

    @Test fun luminanceBlackWhite() {
        assertEquals(0f, Appearance.relativeLuminance(0, 0, 0), 0.001f)
        assertEquals(1f, Appearance.relativeLuminance(255, 255, 255), 0.001f)
        assertEquals(0.5f, Appearance.relativeLuminance(188, 188, 188), 0.01f)
    }

    @Test fun contrastRatioBlackWhiteIs21() {
        assertEquals(21.0, Appearance.contrastRatio(1f, 0f), 0.001)
    }

    @Test fun contrastWarningWhiteOnWhite() {
        assertTrue(Appearance.contrastWarning(1f, 0f, effectiveDark = true, inkLuminance = 1f))
        assertFalse(Appearance.contrastWarning(0f, 0f, effectiveDark = true, inkLuminance = 1f))
        assertFalse(Appearance.contrastWarning(null, 0f, effectiveDark = true, inkLuminance = 1f))
    }

    @Test fun suggestedScrimClearsWarning() {
        val a = Appearance.suggestedScrimAlpha(0.95f, effectiveDark = true, inkLuminance = 1f)
        assertTrue(a > 0f)
        assertFalse(Appearance.contrastWarning(0.95f, a, effectiveDark = true, inkLuminance = 1f))
        assertEquals(0f, Appearance.suggestedScrimAlpha(0f, effectiveDark = true, inkLuminance = 1f), 0.07f)
    }

    @Test fun combinedScrimAlphaSaturates() {
        assertEquals(0.5f, Appearance.combinedScrimAlpha(0.5f, 0f), 0.001f)
        assertEquals(0.65f, Appearance.combinedScrimAlpha(0.5f, 0.15f), 0.001f)
        assertEquals(1f, Appearance.combinedScrimAlpha(0.9f, 0.5f), 0.001f)
        assertEquals(0f, Appearance.combinedScrimAlpha(0f, 0f), 0.001f)
    }

    @Test fun sliderClamps() {
        assertEquals(1f, Appearance.clampCropZoom(0.5f), 0.001f)
        assertEquals(3f, Appearance.clampCropZoom(9f), 0.001f)
        assertEquals(0f, Appearance.clampBlurDp(-3f), 0.001f)
        assertEquals(24f, Appearance.clampBlurDp(99f), 0.001f)
    }

    @Test fun effectiveLuminanceDarkScrimLowers() {
        assertEquals(0.5f, Appearance.effectiveLuminance(1f, 0.5f, effectiveDark = true), 0.001f)
        assertEquals(1f, Appearance.effectiveLuminance(1f, 0f, effectiveDark = true), 0.001f)
        assertEquals(0f, Appearance.effectiveLuminance(0f, 0.5f, effectiveDark = true), 0.001f)
    }
}
