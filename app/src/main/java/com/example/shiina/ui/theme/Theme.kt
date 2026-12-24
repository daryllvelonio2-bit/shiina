package com.example.shiina.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Shiina token set, recreated for Shiina. Accent is a separate token, never Material primary. */
data class ShiinaColors(
    val bg: Color,
    val surface: Color,
    val fill: Color,
    val ink: Color,
    val ink2: Color,
    val ink3: Color,
    val inkSoft: Color,
    val hair: Color,
    val edge: Color,
    val accent: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val ok: Color,
    val okSoft: Color,
    val warn: Color,
    val warnSolid: Color,
    val warnSoft: Color,
    val bad: Color,
    val badSoft: Color,
    val neutralSoft: Color,
    val answer: Color,
    val glass: Color,
    val glassEdge: Color,
    val body: Color,
    /** Effective polarity from mode resolution; stays correct when [bg] is transparent (custom image). */
    val darkEffective: Boolean = false,
    /** Scrim colour (with alpha) drawn over a custom background image; transparent otherwise. */
    val customScrim: Color = Color.Transparent,
    val hasCustomBg: Boolean = false,
    /** IMP-161: true when the root draws the studio gradient instead of an image. */
    val hasGradientBg: Boolean = false,
    /**
     * IMP-161: backdrop blur radius (dp) for floating glass surfaces
     * (chat header, composer), resolved by the pure
     * [com.example.shiina.core.theme.Appearance.glassBlurDp] rule. 0 =
     * platform/no-background fallback: glass stays a plain translucent
     * surface colour with no haze effect.
     */
    val glassBlurDp: Float = 0f,
    /** IMP-161: true when a live Haze backdrop blur backs the glass surfaces. */
    val hasGlassBackdrop: Boolean = false,
) {
    /**
     * IMP-036: unified switch-thumb token, derived from [surface] rather than
     * a per-variant literal. Light: white thumb on the black checked track
     * ([ink] #1C1C1E). Dark: dark [surface] (#1A1A1D, or #1C1C1E in plain
     * lists) on the near-white checked track ([ink] #F2F2F4) — a fixed white
     * thumb there measured ~1.1:1 and was invisible. Being computed, [forChat],
     * [forPlainList] and [withCustomBg] (0.88-alpha surface) inherit the right
     * thumb automatically, so there is no per-variant override left to drift.
     * Unchecked, the track is [fill] (near page bg) and the thumb reads via
     * the hair border + 3dp inset (Controls.kt ShiinaSwitch).
     */
    val thumb: Color get() = surface

    // Chat keeps the page polarity: light pages stay light, dark pages stay dark.
    fun forChat(): ShiinaColors = if (isDarkBg) copy(
        bg = Color(0xFF0E0E10), surface = Color(0xFF1A1A1D),
        answer = Color(0xFF1C1C1F), glass = Color(0xB81A1A1D),
        body = Color(0xFFE2E2E6),
    ) else copy(
        bg = Color(0xFFFFFFFF), surface = Color(0xFFFFFFFF),
        answer = Color(0xFFF4F5F7), glass = Color(0xF5FFFFFF),
        body = Color(0xFF2B2E34),
    )

    fun forPlainList(): ShiinaColors = if (isDarkBg) copy(
        bg = Color(0xFF000000), surface = Color(0xFF1C1C1E),
        edge = Color.Transparent,
    ) else copy(
        bg = Color(0xFFF2F2F4), surface = Color(0xFFFFFFFF),
        edge = Color.Transparent,
    )

    /**
     * Custom-image variant: the page goes transparent so the root image+scrim
     * shows through; cards stay readable on 88% surface.
     */
    fun withCustomBg(scrim: Color): ShiinaColors = copy(
        bg = Color.Transparent,
        surface = surface.copy(alpha = 0.88f),
        answer = if (answer.alpha > 0.5f) answer.copy(alpha = 0.88f) else answer,
        customScrim = scrim,
        hasCustomBg = true,
    )

    /** IMP-161 gradient variant: page transparent, cards readable on 88% surface. */
    fun withGradientBg(scrim: Color): ShiinaColors = copy(
        bg = Color.Transparent,
        surface = surface.copy(alpha = 0.88f),
        answer = if (answer.alpha > 0.5f) answer.copy(alpha = 0.88f) else answer,
        customScrim = scrim,
        hasGradientBg = true,
    )

    val isDarkBg: Boolean get() = darkEffective
}

val LocalShiinaColors = staticCompositionLocalOf {
    lightColors(accent = Color(0xFF0A7CFF))
}

fun lightColors(accent: Color = Color(0xFF0A7CFF)): ShiinaColors {
    val soft = accent.copy(alpha = 0.10f)
    return ShiinaColors(
        bg = Color(0xFFF7F7F8), surface = Color(0xFFFFFFFF),
        fill = Color(0x0A000000), ink = Color(0xFF1C1C1E),
        ink2 = Color(0xFF5F6068), ink3 = Color(0xFF6E6E76), inkSoft = Color(0xFF4A4A50),
        hair = Color(0x12000000), edge = Color(0x0D000000),
        accent = accent, accentSoft = soft, onAccent = Color.White,
        ok = Color(0xFF1F9D55), okSoft = Color(0x1F1F9D55),
        warn = Color(0xFFB86E00), warnSolid = Color(0xFFFF9F0A), warnSoft = Color(0x1FFF9F0A),
        bad = Color(0xFFE5483D), badSoft = Color(0x1AE5483D),
        neutralSoft = Color(0x0B000000), answer = Color(0x09000000),
        glass = Color(0xB8FFFFFF), glassEdge = Color(0x0F000000),
        // IMP-036: checked track is ink (#1C1C1E light / #F2F2F4 dark); the
        // thumb token c.thumb is unified as computed-from-surface in Theme.kt
        // (white in light, dark surface in dark), so checked contrast holds.
        body = Color(0xFF2B2E34),
    )
}

fun darkColors(accent: Color = Color(0xFF3D97FF)): ShiinaColors {
    val soft = accent.copy(alpha = 0.16f)
    return ShiinaColors(
        bg = Color(0xFF0E0E10), surface = Color(0xFF1A1A1D),
        fill = Color(0x0FFFFFFF), ink = Color(0xFFF2F2F4),
        ink2 = Color(0xFFA4A5AD), ink3 = Color(0xFF93949C), inkSoft = Color(0xFFC6C6CD),
        hair = Color(0x14FFFFFF), edge = Color(0x0FFFFFFF),
        accent = accent, accentSoft = soft, onAccent = Color.White,
        ok = Color(0xFF3CCF7A), okSoft = Color(0x1F3CCF7A),
        warn = Color(0xFFFFB340), warnSolid = Color(0xFFFF9F0A), warnSoft = Color(0x1FFF9F0A),
        bad = Color(0xFFFF6961), badSoft = Color(0x1AFF6961),
        neutralSoft = Color(0x12FFFFFF), answer = Color(0x0DFFFFFF),
        glass = Color(0xB81A1A1D), glassEdge = Color(0x14FFFFFF),
        // IMP-036: checked track is ink (#F2F2F4 near-white dark); the thumb
        // token c.thumb is unified as computed-from-surface in Theme.kt
        // (dark #1A1A1D here), keeping >7:1 instead of invisible white.
        body = Color(0xFFE2E2E6),
        darkEffective = true,
    )
}

enum class ThemeMode(val label: String) {
    System("Follow the system"), Light("Always light"), Dark("Always dark"),
    Custom("Custom image"), Gradient("Custom gradient")
}

enum class ShiinaAccent(val label: String, val light: Color, val dark: Color) {
    Blue("Blue", Color(0xFF0A7CFF), Color(0xFF3D97FF)),
    Indigo("Indigo", Color(0xFF5856D6), Color(0xFF7D7AFF)),
    Purple("Purple", Color(0xFF9B3FD9), Color(0xFFBF5AF2)),
    Pink("Pink", Color(0xFFE0306A), Color(0xFFFF4F80)),
    Teal("Teal", Color(0xFF0A8F8A), Color(0xFF1E9E97)),
    Graphite("Graphite", Color(0xFF3A3A3C), Color(0xFFE5E5EA)),
}

/**
 * IMP-022: the scale values are constants; marking the holder immutable
 * lets Compose skip recomposition for callers that only read styles.
 */
@androidx.compose.runtime.Immutable
object ShiinaType {
    val Display = TextStyle(fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold)
    val LargeTitle = TextStyle(fontSize = 28.sp, lineHeight = 35.sp, fontWeight = FontWeight.Bold)
    val Title = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    val Wordmark = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium)
    val Body = TextStyle(fontSize = 15.5.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal)
    val BodyStrong = TextStyle(fontSize = 15.5.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    val Value = TextStyle(fontSize = 15.sp, lineHeight = 20.sp)
    val Caption = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)
    val Label = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
    val Hint = TextStyle(fontSize = 12.sp, lineHeight = 17.sp)
    val Micro = TextStyle(fontSize = 11.sp, lineHeight = 14.sp)
}

/**
 * IMP-038 spacing scale: named tokens for the dp values already dominant
 * across Settings/Setup/Controls (16dp page padding, 8dp default gap,
 * 12dp card gap, 4dp micro gap). Values are exact — adopting a token
 * must not change layout. Non-scale dp (sizes, radii, hairlines, offsets
 * like 60dp row indent or 52dp focus offset) stay as literals.
 */
@androidx.compose.runtime.Immutable
object ShiinaSpacing {
    val xxs: Dp = 2.dp
    val xs: Dp = 4.dp
    val sm: Dp = 6.dp
    val md: Dp = 8.dp
    val base: Dp = 10.dp
    val lg: Dp = 12.dp
    val xl: Dp = 16.dp
    val xxl: Dp = 20.dp
    val xxxl: Dp = 24.dp
}

@Composable
fun ShiinaTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    accent: ShiinaAccent = ShiinaAccent.Blue,
    plainList: Boolean = false,
    chat: Boolean = false,
    hasCustomBg: Boolean = false,
    customScrim: Color = Color.Transparent,
    hasGradientBg: Boolean = false,
    glassBlurDp: Float = 0f,
    content: @Composable () -> Unit,
) {
    val base = if (darkTheme) darkColors(accent.dark) else lightColors(accent.light)
    val themed = when {
        chat -> base.forChat()
        plainList -> base.forPlainList()
        else -> base
    }
    val colors = when {
        hasGradientBg -> themed.withGradientBg(customScrim)
        hasCustomBg -> themed.withCustomBg(customScrim)
        else -> themed
    }.let { resolved ->
        // IMP-161: stamp the resolved glass-backdrop radius (0 = fallback)
        // onto every variant so chat glass surfaces read one token.
        if (glassBlurDp > 0f) {
            resolved.copy(glassBlurDp = glassBlurDp, hasGlassBackdrop = true)
        } else {
            resolved
        }
    }
    val scheme = if (darkTheme) darkColorScheme(
        primary = colors.ink, onPrimary = colors.surface,
        secondary = colors.ink, onSecondary = colors.surface,
        background = colors.bg, onBackground = colors.ink,
        surface = colors.surface, onSurface = colors.ink,
        surfaceVariant = colors.fill, onSurfaceVariant = colors.ink2,
        outline = colors.ink3, outlineVariant = colors.hair,
        error = colors.bad, onError = Color.White,
        primaryContainer = colors.fill, secondaryContainer = colors.fill,
        surfaceContainer = colors.surface, surfaceContainerHigh = colors.surface,
        surfaceContainerHighest = colors.surface, surfaceContainerLow = colors.surface,
        surfaceContainerLowest = colors.surface, surfaceTint = colors.surface,
    ) else lightColorScheme(
        primary = colors.ink, onPrimary = colors.surface,
        secondary = colors.ink, onSecondary = colors.surface,
        background = colors.bg, onBackground = colors.ink,
        surface = colors.surface, onSurface = colors.ink,
        surfaceVariant = colors.fill, onSurfaceVariant = colors.ink2,
        outline = colors.ink3, outlineVariant = colors.hair,
        error = colors.bad, onError = Color.White,
        primaryContainer = colors.fill, secondaryContainer = colors.fill,
        surfaceContainer = colors.surface, surfaceContainerHigh = colors.surface,
        surfaceContainerHighest = colors.surface, surfaceContainerLow = colors.surface,
        surfaceContainerLowest = colors.surface, surfaceTint = colors.surface,
    )
    val typography = Typography(
        displayLarge = ShiinaType.Display, displayMedium = ShiinaType.Display,
        headlineLarge = ShiinaType.LargeTitle, headlineMedium = ShiinaType.LargeTitle,
        headlineSmall = ShiinaType.Title, titleLarge = ShiinaType.Title,
        titleMedium = ShiinaType.BodyStrong, titleSmall = ShiinaType.BodyStrong,
        bodyLarge = ShiinaType.Body, bodyMedium = ShiinaType.Body,
        bodySmall = ShiinaType.Caption, labelLarge = ShiinaType.Body.copy(fontWeight = FontWeight.Medium),
        labelMedium = ShiinaType.Label, labelSmall = ShiinaType.Micro,
    )
    CompositionLocalProvider(LocalShiinaColors provides colors) {
        MaterialTheme(colorScheme = scheme, typography = typography, content = content)
    }
}

val ShiinaColors.userBubble: Color
    @Composable get() = if (accent == Color(0xFF0A7CFF) || accent == Color(0xFF3D97FF)) {
        // composited accent over page, approximated from Shiina values
        if (!darkEffective) Color(0xFFE9F3FF) else Color(0xFF192F49)
    } else accentSoft.copy(alpha = if (!darkEffective) 0.12f else 0.24f)
