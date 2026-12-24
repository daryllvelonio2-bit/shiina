package com.example.shiina.core.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        assertEquals(0.5f, Appearance.relativeLuminance(188, 188, 188), 0.05f)
    }

    @Test fun contrastRatioBlackWhiteIs21() {
        assertEquals(21f, Appearance.contrastRatio(1f, 0f), 0.001f)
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

    @Test fun gradientLuminanceAveragesEndpoints() {
        assertEquals(0.5f, Appearance.gradientLuminance(255, 255, 255, 0, 0, 0)!!, 0.001f)
        assertEquals(1f, Appearance.gradientLuminance(255, 255, 255, 255, 255, 255)!!, 0.001f)
        assertNull(Appearance.gradientLuminance(null, 0, 0, 0, 0, 0))
        assertNull(Appearance.gradientLuminance(0, 0, 0, 0, 0, null))
        // gradient polarity follows the same threshold as a custom image
        assertTrue(Appearance.isDarkImage(Appearance.gradientLuminance(0, 0, 0, 0, 0, 0)!!))
        assertFalse(Appearance.isDarkImage(Appearance.gradientLuminance(255, 255, 255, 255, 255, 255)!!))
    }

    @Test fun gradientModeResolvesAndScrims() {
        assertTrue(Appearance.resolveEffectiveDark(AppearanceMode.GRADIENT, systemDark = false, imageLuminance = 0.1f))
        assertFalse(Appearance.resolveEffectiveDark(AppearanceMode.GRADIENT, systemDark = true, imageLuminance = 0.9f))
        assertTrue(Appearance.resolveEffectiveDark(AppearanceMode.GRADIENT, systemDark = true, imageLuminance = null))
        assertTrue(Appearance.scrimAlpha(AppearanceMode.GRADIENT, systemDark = false, imageLuminance = 0.5f) > 0f)
        assertEquals(0f, Appearance.scrimAlpha(AppearanceMode.GRADIENT, systemDark = false, imageLuminance = null), 0.001f)
    }

    @Test fun cropPositionAndGradientAngleClamps() {
        assertEquals(0f, Appearance.clampCropPosition(-0.5f), 0.001f)
        assertEquals(1f, Appearance.clampCropPosition(1.5f), 0.001f)
        assertEquals(0.5f, Appearance.clampCropPosition(0.5f), 0.001f)
        assertEquals(0f, Appearance.clampGradientAngle(-10f), 0.001f)
        assertEquals(360f, Appearance.clampGradientAngle(720f), 0.001f)
        assertEquals(135f, Appearance.clampGradientAngle(135f), 0.001f)
    }

    @Test fun glassBlurOffWithoutPlatformOrBackground() {
        // API < 31 (no RenderEffect) and no custom background both keep the
        // plain translucent glass colour — the graceful fallback.
        assertEquals(0f, Appearance.glassBlurDp(16f, apiSupportsBlur = false, hasCustomBackground = true), 0.001f)
        assertEquals(0f, Appearance.glassBlurDp(16f, apiSupportsBlur = true, hasCustomBackground = false), 0.001f)
        assertFalse(Appearance.glassBlurEnabled(16f, apiSupportsBlur = false, hasCustomBackground = true))
        assertFalse(Appearance.glassBlurEnabled(16f, apiSupportsBlur = true, hasCustomBackground = false))
    }

    @Test fun glassBlurDefaultsAndFloorsAtMinimum() {
        // Studio blur 0 still yields the default glass blur over a custom bg.
        assertEquals(Appearance.GLASS_DEFAULT_BLUR_DP, Appearance.glassBlurDp(0f, true, true), 0.001f)
        // A tiny studio value floors up to the glass minimum.
        assertEquals(Appearance.GLASS_MIN_BLUR_DP, Appearance.glassBlurDp(2f, true, true), 0.001f)
        // Opting out of the zero-default keeps plain glass at studio 0.
        assertEquals(0f, Appearance.glassBlurDp(0f, true, true, defaultWhenZero = false), 0.001f)
    }

    @Test fun glassBlurFollowsStudioAndCaps() {
        assertEquals(12f, Appearance.glassBlurDp(12f, true, true), 0.001f)
        assertEquals(Appearance.GLASS_MAX_BLUR_DP, Appearance.glassBlurDp(99f, true, true), 0.001f)
        assertEquals(Appearance.GLASS_MIN_BLUR_DP, Appearance.glassBlurDp(-4f, true, true), 0.001f)
        assertTrue(Appearance.glassBlurEnabled(12f, apiSupportsBlur = true, hasCustomBackground = true))
    }
}
