package com.example.shiina.core.theme

/**
 * Pure appearance rules for Shiina theming. No Android types: the app layer
 * supplies the system-dark flag and the sampled image luminance (0..1,
 * Rec.601 luma) and renders the result.
 */
enum class AppearanceMode { SYSTEM, LIGHT, DARK, CUSTOM }

object Appearance {

    /** Images at or below this average luminance get the dark (light-text) treatment. */
    const val DARK_LUMINANCE_THRESHOLD: Float = 0.45f

    /** Rec.601 luma of an RGB triple, normalized to 0..1. Inputs are clamped. */
    fun luminance(red: Int, green: Int, blue: Int): Float {
        val r = red.coerceIn(0, 255)
        val g = green.coerceIn(0, 255)
        val b = blue.coerceIn(0, 255)
        return (0.299f * r + 0.587f * g + 0.114f * b) / 255f
    }

    /** Mean of sampled luminances, or null when there are no samples. */
    fun averageLuminance(samples: List<Float>): Float? {
        if (samples.isEmpty()) return null
        return samples.sum() / samples.size
    }

    fun isDarkImage(imageLuminance: Float): Boolean =
        imageLuminance.coerceIn(0f, 1f) <= DARK_LUMINANCE_THRESHOLD

    /**
     * Effective dark/light for rendering. CUSTOM follows the image when one
     * is present and falls back to the system setting while there is none,
     * so the UI stays readable before the user picks an image.
     */
    fun resolveEffectiveDark(
        mode: AppearanceMode,
        systemDark: Boolean,
        imageLuminance: Float?,
    ): Boolean = when (mode) {
        AppearanceMode.SYSTEM -> systemDark
        AppearanceMode.LIGHT -> false
        AppearanceMode.DARK -> true
        AppearanceMode.CUSTOM ->
            if (imageLuminance == null) systemDark else isDarkImage(imageLuminance)
    }

    /**
     * Alpha for the readability scrim drawn over a custom background image.
     * Brighter images need a stronger dark scrim under light text; darker
     * images need a stronger light scrim under dark text. Always in
     * 0.45..0.80 so text stays readable while the image remains visible.
     */
    fun scrimAlpha(imageLuminance: Float, effectiveDark: Boolean): Float {
        val l = imageLuminance.coerceIn(0f, 1f)
        return if (effectiveDark) 0.45f + l * 0.35f else 0.45f + (1f - l) * 0.35f
    }

    /** Scrim alpha for a mode; 0 when there is no custom image to cover. */
    fun scrimAlpha(
        mode: AppearanceMode,
        systemDark: Boolean,
        imageLuminance: Float?,
    ): Float {
        if (mode != AppearanceMode.CUSTOM || imageLuminance == null) return 0f
        val dark = resolveEffectiveDark(mode, systemDark, imageLuminance)
        return scrimAlpha(imageLuminance, dark)
    }
}
