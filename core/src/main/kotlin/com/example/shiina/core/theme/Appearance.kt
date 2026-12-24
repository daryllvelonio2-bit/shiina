package com.example.shiina.core.theme

/**
 * Pure appearance rules for Shiina theming. No Android types: the app layer
 * supplies the system-dark flag and the sampled image luminance (0..1,
 * Rec.601 luma) and renders the result.
 */
enum class AppearanceMode { SYSTEM, LIGHT, DARK, CUSTOM, GRADIENT }

/** What the root background draws: a flat theme colour, the custom photo, or the studio gradient. */
enum class BackgroundKind { IMAGE, GRADIENT }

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
        AppearanceMode.GRADIENT ->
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
        if (mode != AppearanceMode.CUSTOM && mode != AppearanceMode.GRADIENT) return 0f
        if (imageLuminance == null) return 0f
        val dark = resolveEffectiveDark(mode, systemDark, imageLuminance)
        return scrimAlpha(imageLuminance, dark)
    }

    // --- IMP-161 Theme and Wallpaper Studio -----------------------------------
    // Pure helpers for the custom-background sliders and the contrast guard.
    // The app layer supplies the sampled average luminance and the ink
    // luminances; everything here stays plain JVM so the rules are testable.

    /** WCAG 2.x relative luminance from sRGB channels 0..255 (linearised). */
    fun relativeLuminance(red: Int, green: Int, blue: Int): Float {
        fun channel(v: Int): Float {
            val s = v.coerceIn(0, 255) / 255f
            return if (s <= 0.03928f) s / 12.92f else ((s + 0.055f) / 1.055f).let { Math.pow(it.toDouble(), 2.4).toFloat() }
        }
        return 0.2126f * channel(red) + 0.7152f * channel(green) + 0.0722f * channel(blue)
    }

    /** WCAG contrast ratio (1..21) between two relative luminances. */
    fun contrastRatio(luminanceA: Float, luminanceB: Float): Float {
        val hi = maxOf(luminanceA, luminanceB).coerceAtLeast(0f)
        val lo = minOf(luminanceA, luminanceB).coerceAtLeast(0f)
        return (hi + 0.05f) / (lo + 0.05f)
    }

    /**
     * Effective background luminance after a scrim of [scrimAlpha] (0..1)
     * drawn over an image of average luminance [imageLuminance]: a dark
     * treatment composites the image towards black, a light treatment
     * towards white.
     */
    fun effectiveLuminance(imageLuminance: Float, scrimAlpha: Float, effectiveDark: Boolean): Float {
        val l = imageLuminance.coerceIn(0f, 1f)
        val a = scrimAlpha.coerceIn(0f, 1f)
        return if (effectiveDark) l * (1f - a) else l * (1f - a) + a
    }

    /** Minimum WCAG contrast for body text (AA normal text). */
    const val MIN_READABLE_CONTRAST: Float = 4.5f

    /**
     * Contrast guard: true when text in [inkLuminance] over the scr-immed
     * image would fall below [MIN_READABLE_CONTRAST]. Null image luminance
     * means no custom image, so no warning.
     */
    fun contrastWarning(
        imageLuminance: Float?,
        scrimAlpha: Float,
        effectiveDark: Boolean,
        inkLuminance: Float,
    ): Boolean {
        if (imageLuminance == null) return false
        val bg = effectiveLuminance(imageLuminance, scrimAlpha, effectiveDark)
        return contrastRatio(bg, inkLuminance) < MIN_READABLE_CONTRAST
    }

    /** Scrim alpha that reaches [MIN_READABLE_CONTRAST] for [inkLuminance]; clamped to 0..1. */
    fun suggestedScrimAlpha(
        imageLuminance: Float,
        effectiveDark: Boolean,
        inkLuminance: Float,
    ): Float {
        val ink = inkLuminance.coerceIn(0f, 1f)
        // Contrast is monotonic in scrim alpha for a fixed treatment, so a
        // short linear scan finds the first alpha that clears the guard.
        var candidate = 0f
        while (candidate <= 1f) {
            if (!contrastWarning(imageLuminance, candidate, effectiveDark, ink)) return candidate
            candidate += 0.05f
        }
        return 1f
    }

    /** Combined scrim: the automatic alpha plus the studio dim slider (0..1 extra). */
    fun combinedScrimAlpha(autoAlpha: Float, dimExtra: Float): Float =
        (autoAlpha.coerceIn(0f, 1f) + dimExtra.coerceIn(0f, 1f)).coerceIn(0f, 1f)

    /** Clamp a crop zoom slider (1.0 = fill, up to 3.0) into its studio range. */
    fun clampCropZoom(zoom: Float): Float = zoom.coerceIn(1f, 3f)

    /** Clamp a blur slider (dp) into its studio range. */
    fun clampBlurDp(dp: Float): Float = dp.coerceIn(0f, 24f)

    // IMP-161 gradient studio: endpoint luminance drives polarity and scrim.
    // Channels are plain 0..255 ints so the rules stay testable on the JVM.

    /** Rec.601 luma of two endpoints, averaged; null when either is missing. */
    fun gradientLuminance(
        startRed: Int?,
        startGreen: Int?,
        startBlue: Int?,
        endRed: Int?,
        endGreen: Int?,
        endBlue: Int?,
    ): Float? {
        if (startRed == null || startGreen == null || startBlue == null ||
            endRed == null || endGreen == null || endBlue == null
        ) return null
        return (luminance(startRed, startGreen, startBlue) + luminance(endRed, endGreen, endBlue)) / 2f
    }

    /** Clamp a crop-position slider (0 = start, 1 = end) into range. */
    fun clampCropPosition(position: Float): Float = position.coerceIn(0f, 1f)

    /** Clamp a gradient-angle slider (degrees) into range. */
    fun clampGradientAngle(degrees: Float): Float = degrees.coerceIn(0f, 360f)

    // IMP-161 glass backdrop: the floating chat header/composer blur sits on
    // top of the list (and the studio background). Haze handles the API 31+
    // RenderEffect path and its own scrim fallback below that; the pure rule
    // here decides *whether* to ask for the effect at all and how strong it
    // may get, so the studio blur slider, the custom-background presence and
    // the platform gate stay testable on the JVM.

    /** Lower bound for a backdrop blur that still reads as glass, in dp. */
    const val GLASS_MIN_BLUR_DP: Float = 8f

    /** Upper bound for the glass backdrop blur, in dp (studio slider parity). */
    const val GLASS_MAX_BLUR_DP: Float = 24f

    /** Default backdrop blur for glass surfaces when no background blur is set. */
    const val GLASS_DEFAULT_BLUR_DP: Float = 16f

    /**
     * Effective glass blur radius (dp) for a floating glass surface.
     *
     * Returns 0 (no haze effect; the caller keeps the plain translucent
     * glass colour) when the platform cannot blur ([apiSupportsBlur]
     * false — the API 31+ RenderEffect gate), when there is no custom
     * background to blur behind ([hasCustomBackground] false), or when the
     * studio background blur is explicitly 0 *and* no default glass blur is
     * wanted ([defaultWhenZero] false). Otherwise the studio blur wins,
     * floored at [GLASS_MIN_BLUR_DP] so a tiny slider value still reads as
     * glass, and capped at [GLASS_MAX_BLUR_DP].
     */
    fun glassBlurDp(
        backgroundBlurDp: Float,
        apiSupportsBlur: Boolean,
        hasCustomBackground: Boolean,
        defaultWhenZero: Boolean = true,
    ): Float {
        if (!apiSupportsBlur || !hasCustomBackground) return 0f
        val studio = clampBlurDp(backgroundBlurDp)
        // A negative slider value floors at GLASS_MIN_BLUR_DP (test-pinned);
        // exactly 0 means "unset" and takes the default (or off).
        val wanted = when {
            studio > 0f -> studio
            backgroundBlurDp < 0f -> GLASS_MIN_BLUR_DP
            defaultWhenZero -> GLASS_DEFAULT_BLUR_DP
            else -> return 0f
        }
        return wanted.coerceIn(GLASS_MIN_BLUR_DP, GLASS_MAX_BLUR_DP)
    }

    /** True when [glassBlurDp] would produce a live backdrop blur. */
    fun glassBlurEnabled(
        backgroundBlurDp: Float,
        apiSupportsBlur: Boolean,
        hasCustomBackground: Boolean,
        defaultWhenZero: Boolean = true,
    ): Boolean = glassBlurDp(backgroundBlurDp, apiSupportsBlur, hasCustomBackground, defaultWhenZero) > 0f
}
