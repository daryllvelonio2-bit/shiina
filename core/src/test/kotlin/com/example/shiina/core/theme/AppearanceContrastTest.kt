package com.example.shiina.core.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-161 studio guard tests: WCAG contrast of the image-vs-ink pair and
 * the stronger-scrim recommendation, plus slider clamping.
 */
class AppearanceContrastTest {

    @Test
    fun luminanceForGray() {
        assertEquals(0f, Appearance.luminanceForGray(0f), 0.001f)
        assertEquals(1f, Appearance.luminanceForGray(1f), 0.001f)
        assertEquals(0.5f, Appearance.luminanceForGray(-1f), 0.001f)
    }

    @Test
    fun contrastRatioBlackWhiteIs21() {
        val r = Appearance.contrastRatio(
            Appearance.luminanceForGray(1f),
            Appearance.luminanceForGray(0f),
        )
        assertEquals(21.0, r, 0.001)
    }

    @Test
    fun readableRequiresAtLeast45() {
        // White text on a white image is unreadable.
        assertFalse(
            Appearance.isReadable(
                imageLuminance = 1f, inkLuminance = 1f, scrimAlpha = 0f,
            ),
        )
        // White text on a black image is readable.
        assertTrue(
            Appearance.isReadable(
                imageLuminance = 0f, inkLuminance = 1f, scrimAlpha = 0f,
            ),
        )
    }

    @Test
    fun needsStrongerScrimWhenUnreadable() {
        assertEquals(
            0.15f,
            Appearance.recommendedScrimBump(
                imageLuminance = 0.95f, inkLuminance = 1f, scrimAlpha = 0.5f,
            ),
            0.001f,
        )
        assertEquals(
            0f,
            Appearance.recommendedScrimBump(
                imageLuminance = 0f, inkLuminance = 1f, scrimAlpha = 0.5f,
            ),
            0.001f,
        )
    }

    @Test
    fun combinedScrimAlphaSaturates() {
        assertEquals(0.5f, Appearance.combinedScrimAlpha(0.5f, 0f), 0.001f)
        assertEquals(0.65f, Appearance.combinedScrimAlpha(0.5f, 0.15f), 0.001f)
        assertEquals(1f, Appearance.combinedScrimAlpha(0.9f, 0.5f), 0.001f)
        assertEquals(0f, Appearance.combinedScrimAlpha(0f, 0f), 0.001f)
    }

    @Test
    fun sliderClamps() {
        assertEquals(1f, Appearance.clampCropZoom(0.5f), 0.001f)
        assertEquals(3f, Appearance.clampCropZoom(9f), 0.001f)
        assertEquals(0f, Appearance.clampBlurDp(-3f), 0.001f)
        assertEquals(24f, Appearance.clampBlurDp(99f), 0.001f)
    }

    @Test
    fun dimmedLuminanceMovesTowardZero() {
        assertEquals(0.5f, Appearance.dimmedLuminance(1f, 0.5f), 0.001f)
        assertEquals(1f, Appearance.dimmedLuminance(1f, 0f), 0.001f)
        assertEquals(0f, Appearance.dimmedLuminance(0f, 0.5f), 0.001f)
    }
}
