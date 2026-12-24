package com.example.shiina.ui.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.example.shiina.core.theme.Appearance
import com.example.shiina.core.theme.BackgroundKind
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.cos
import kotlin.math.sin

/**
 * Persisted appearance: theme mode, accent, and the custom background image
 * file under filesDir/theme/. SharedPreferences keeps mode/accent across
 * restarts without a new dependency.
 */
object ThemeStore {
    private const val PREFS = "shiina_theme"
    private const val KEY_MODE = "mode"
    private const val KEY_ACCENT = "accent"
    private const val KEY_HAS_IMAGE = "has_image"
    private const val KEY_BLUR_DP = "blur_dp"
    private const val KEY_CROP_ZOOM = "crop_zoom"
    private const val KEY_CROP_X = "crop_x"
    private const val KEY_CROP_Y = "crop_y"
    private const val KEY_DIM_EXTRA = "dim_extra"
    private const val KEY_SCRIM_EXTRA = "scrim_extra"
    private const val KEY_BG_KIND = "bg_kind"
    private const val KEY_GRADIENT_START = "gradient_start"
    private const val KEY_GRADIENT_END = "gradient_end"
    private const val KEY_GRADIENT_ANGLE = "gradient_angle"
    private const val IMAGE_NAME = "custom_bg.img"

    // IMP-161 default studio gradient endpoints (deep indigo to teal), ARGB.
    const val DEFAULT_GRADIENT_START_ARGB: Int = 0xFF334155.toInt()
    const val DEFAULT_GRADIENT_END_ARGB: Int = 0xFF0F766E.toInt()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun imageFile(context: Context): File =
        File(File(context.applicationContext.filesDir, "theme"), IMAGE_NAME)

    fun loadMode(context: Context): ThemeMode = runCatching {
        ThemeMode.valueOf(prefs(context).getString(KEY_MODE, ThemeMode.System.name) ?: ThemeMode.System.name)
    }.getOrDefault(ThemeMode.System)

    fun saveMode(context: Context, mode: ThemeMode) {
        prefs(context).edit().putString(KEY_MODE, mode.name).apply()
    }

    fun loadAccent(context: Context): ShiinaAccent = runCatching {
        ShiinaAccent.valueOf(prefs(context).getString(KEY_ACCENT, ShiinaAccent.Blue.name) ?: ShiinaAccent.Blue.name)
    }.getOrDefault(ShiinaAccent.Blue)

    fun saveAccent(context: Context, accent: ShiinaAccent) {
        prefs(context).edit().putString(KEY_ACCENT, accent.name).apply()
    }

    fun hasImage(context: Context): Boolean =
        prefs(context).getBoolean(KEY_HAS_IMAGE, false) && imageFile(context).let { it.isFile && it.length() > 0L }

    /** Copies a picked image into app storage. Returns false when the copy fails. */
    fun savePickedImage(context: Context, uri: Uri): Boolean = try {
        val target = imageFile(context)
        target.parentFile?.mkdirs()
        val input = context.contentResolver.openInputStream(uri) ?: return false
        input.use { stream -> target.outputStream().use { out -> stream.copyTo(out) } }
        if (target.length() > 0L) {
            prefs(context).edit().putBoolean(KEY_HAS_IMAGE, true).apply()
            true
        } else {
            false
        }
    } catch (_: Exception) {
        false
    }

    fun removeImage(context: Context) {
        runCatching { imageFile(context).delete() }
        prefs(context).edit().putBoolean(KEY_HAS_IMAGE, false).apply()
    }

    /** IMP-161 background blur (dp, 0..24). */
    fun loadBlurDp(context: Context): Float =
        Appearance.clampBlurDp(prefs(context).getFloat(KEY_BLUR_DP, 0f))

    fun saveBlurDp(context: Context, dp: Float) {
        prefs(context).edit().putFloat(KEY_BLUR_DP, Appearance.clampBlurDp(dp)).apply()
    }

    /** IMP-161 studio sliders: extra independent UI dimension preference (persisted storage only). */
    fun loadStudioFloat(context: Context, key: String, default: Float): Float =
        prefs(context).getFloat(key, default)

    /** IMP-161 crop zoom (1.0 fill .. 3.0), persisted. */
    fun loadCropZoom(context: Context): Float =
        Appearance.clampCropZoom(prefs(context).getFloat(KEY_CROP_ZOOM, 1f))

    fun saveCropZoom(context: Context, zoom: Float) {
        prefs(context).edit().putFloat(KEY_CROP_ZOOM, Appearance.clampCropZoom(zoom)).apply()
    }

    /** IMP-161 dim slider: extra scrim alpha on top of the automatic one (0..1). */
    fun loadDimExtra(context: Context): Float =
        prefs(context).getFloat(KEY_DIM_EXTRA, 0f).coerceIn(0f, 1f)

    fun saveDimExtra(context: Context, dim: Float) {
        prefs(context).edit().putFloat(KEY_DIM_EXTRA, dim.coerceIn(0f, 1f)).apply()
    }

    /** IMP-161 scrim slider: user bump applied over the automatic scrim (0..1). */
    fun loadScrimExtra(context: Context): Float =
        prefs(context).getFloat(KEY_SCRIM_EXTRA, 0f).coerceIn(0f, 1f)

    fun saveScrimExtra(context: Context, extra: Float) {
        prefs(context).edit().putFloat(KEY_SCRIM_EXTRA, extra.coerceIn(0f, 1f)).apply()
    }

    // IMP-161 wallpaper crop position: 0 = start edge, 1 = end edge, per axis.

    fun loadCropX(context: Context): Float =
        Appearance.clampCropPosition(prefs(context).getFloat(KEY_CROP_X, 0.5f))

    fun saveCropX(context: Context, position: Float) {
        prefs(context).edit().putFloat(KEY_CROP_X, Appearance.clampCropPosition(position)).apply()
    }

    fun loadCropY(context: Context): Float =
        Appearance.clampCropPosition(prefs(context).getFloat(KEY_CROP_Y, 0.5f))

    fun saveCropY(context: Context, position: Float) {
        prefs(context).edit().putFloat(KEY_CROP_Y, Appearance.clampCropPosition(position)).apply()
    }

    // IMP-161 background kind: which studio background the root draws.

    fun loadBackgroundKind(context: Context): BackgroundKind = runCatching {
        BackgroundKind.valueOf(prefs(context).getString(KEY_BG_KIND, BackgroundKind.IMAGE.name) ?: BackgroundKind.IMAGE.name)
    }.getOrDefault(BackgroundKind.IMAGE)

    fun saveBackgroundKind(context: Context, kind: BackgroundKind) {
        prefs(context).edit().putString(KEY_BG_KIND, kind.name).apply()
    }

    // IMP-161 gradient endpoints and angle (degrees, 0..360).

    fun loadGradientStartArgb(context: Context): Int =
        prefs(context).getInt(KEY_GRADIENT_START, DEFAULT_GRADIENT_START_ARGB)

    fun saveGradientStartArgb(context: Context, argb: Int) {
        prefs(context).edit().putInt(KEY_GRADIENT_START, argb).apply()
    }

    fun loadGradientEndArgb(context: Context): Int =
        prefs(context).getInt(KEY_GRADIENT_END, DEFAULT_GRADIENT_END_ARGB)

    fun saveGradientEndArgb(context: Context, argb: Int) {
        prefs(context).edit().putInt(KEY_GRADIENT_END, argb).apply()
    }

    fun loadGradientAngle(context: Context): Float =
        Appearance.clampGradientAngle(prefs(context).getFloat(KEY_GRADIENT_ANGLE, 135f))

    fun saveGradientAngle(context: Context, degrees: Float) {
        prefs(context).edit().putFloat(KEY_GRADIENT_ANGLE, Appearance.clampGradientAngle(degrees)).apply()
    }
}

/** Decodes [file] downsampled so its longest side is at most [maxDimension]. Null on failure. */
private fun decodeSampledBitmap(file: File, maxDimension: Int = 1440): Bitmap? {
    if (!file.isFile || file.length() == 0L) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    var w = bounds.outWidth
    var h = bounds.outHeight
    while (maxOf(w, h) / 2 >= maxDimension && maxOf(w, h) / 2 > 0) {
        w /= 2; h /= 2; sample *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return runCatching { BitmapFactory.decodeFile(file.absolutePath, opts) }.getOrNull()
}

/** Average Rec.601 luminance (0..1) sampled on a coarse grid; null for an empty bitmap. */
private fun averageImageLuminance(bitmap: Bitmap, grid: Int = 24): Float? {
    if (bitmap.width <= 0 || bitmap.height <= 0) return null
    val stepX = maxOf(1, bitmap.width / grid)
    val stepY = maxOf(1, bitmap.height / grid)
    val samples = ArrayList<Float>()
    var y = 0
    while (y < bitmap.height) {
        var x = 0
        while (x < bitmap.width) {
            val pixel = bitmap.getPixel(x, y)
            samples.add(
                Appearance.luminance(
                    android.graphics.Color.red(pixel),
                    android.graphics.Color.green(pixel),
                    android.graphics.Color.blue(pixel),
                ),
            )
            x += stepX
        }
        y += stepY
    }
    return Appearance.averageLuminance(samples)
}

/** Decoded custom background plus its average luminance, loaded off the main thread. */
@Composable
fun rememberCustomBackground(
    file: File?,
    version: Int,
): State<Pair<ImageBitmap?, Float?>> = produceState<Pair<ImageBitmap?, Float?>>(
    initialValue = Pair(null, null),
    key1 = file?.absolutePath,
    key2 = file?.let { runCatching { it.lastModified() }.getOrDefault(0L) },
    key3 = version,
) {
    val target = file
    if (target == null) {
        value = Pair(null, null)
        return@produceState
    }
    val decoded = withContext(Dispatchers.IO) {
        val bitmap = decodeSampledBitmap(target)
        if (bitmap == null) null else bitmap to averageImageLuminance(bitmap)
    }
    value = if (decoded == null) Pair(null, null) else Pair(decoded.first.asImageBitmap(), decoded.second)
}

/** Root background: cropped custom image under a readability scrim. Draws nothing without an image.
 *  IMP-161: [blurDp] softens the photo itself (live, from Appearance). On
 *  API 31+ the blur runs through a RenderEffect (the platform blur path);
 *  below that the Compose blur modifier is used when the platform supports
 *  it, and otherwise the image draws unblurred (graceful fallback). */
// IMP-161 wallpaper crop: cropX/cropY (0..1) shift the focal point; the
// translation is the overflow beyond the viewport times that position, so
// 0.5 centres and the edges clamp exactly to the image bounds.
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun AppBackground(
    bitmap: ImageBitmap?,
    scrim: Color,
    modifier: Modifier = Modifier,
    blurDp: Float = 0f,
    cropZoom: Float = 1f,
    cropX: Float = 0.5f,
    cropY: Float = 0.5f,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        if (bitmap != null) {
            val zoom = Appearance.clampCropZoom(cropZoom)
            val viewportW = constraints.maxWidth.toFloat()
            val viewportH = constraints.maxHeight.toFloat()
            val overflowX = viewportW * (zoom - 1f)
            val overflowY = viewportH * (zoom - 1f)
            val focusX = Appearance.clampCropPosition(cropX)
            val focusY = Appearance.clampCropPosition(cropY)
            var imageModifier = Modifier.fillMaxSize()
            if (blurDp > 0f) {
                // Compose blur (RenderEffect-backed on API 31+ internally);
                // no-ops on unsupported platforms.
                imageModifier = imageModifier.blur(blurDp.dp)
            }
            if (zoom > 1f) {
                imageModifier = imageModifier.graphicsLayer {
                    scaleX = zoom
                    scaleY = zoom
                    translationX = -overflowX * focusX
                    translationY = -overflowY * focusY
                }
            }
            Image(
                bitmap = bitmap,
                contentDescription = null,
                modifier = imageModifier,
                contentScale = ContentScale.Crop,
            )
            Box(Modifier.fillMaxSize().background(scrim))
        }
    }
}

/** IMP-161: studio gradient drawn as the root background, under the same scrim. */
@Composable
fun GradientBackground(
    startArgb: Int,
    endArgb: Int,
    angleDegrees: Float,
    scrim: Color,
    modifier: Modifier = Modifier,
) {
    val angle = Appearance.clampGradientAngle(angleDegrees)
    BoxWithConstraints(modifier.fillMaxSize()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val rad = Math.toRadians(angle.toDouble())
        val dx = sin(rad).toFloat()
        val dy = (-cos(rad)).toFloat()
        val horizontal = kotlin.math.abs(dx) * w
        val vertical = kotlin.math.abs(dy) * h
        val extent = horizontal + vertical
        val cx = w / 2f
        val cy = h / 2f
        val brush = Brush.linearGradient(
            colors = listOf(Color(startArgb), Color(endArgb)),
            start = Offset(cx - dx * extent / 2f, cy - dy * extent / 2f),
            end = Offset(cx + dx * extent / 2f, cy + dy * extent / 2f),
        )
        Box(Modifier.fillMaxSize().background(brush))
        Box(Modifier.fillMaxSize().background(scrim))
    }
}

/**
 * IMP-161: a floating glass surface (chat header block, title pill,
 * scroll-to-bottom FAB) with a real backdrop blur behind it.
 *
 * When [hazeState] is supplied and the theme resolved a live glass blur
 * (`hasGlassBackdrop`), the surface draws the captured background through
 * Haze: a RenderEffect blur on API 31+ (Haze's own gate, with the
 * translucent scrim fallback below it and when blur is unavailable).
 * Otherwise it falls back to the exact pre-studio rendering — a solid
 * translucent [ShiinaColors.glass] surface with the hairline edge — so
 * plain themes and pre-31 devices are unchanged.
 *
 * This is a Material3 surface with the same semantics, testTag and click
 * handling the caller already had; the haze effect draws the blurred
 * backdrop behind the surface colour. The surface colour stays
 * [ShiinaColors.glass]: Haze tints the blurred backdrop itself, and
 * keeping the translucent glass colour on top preserves the established
 * look over the now-blurred background.
 */
@Composable
fun GlassSurface(
    hazeState: HazeState?,
    modifier: Modifier = Modifier,
    shape: androidx.compose.ui.graphics.Shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
    shadowElevation: androidx.compose.ui.unit.Dp = 6.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val c = LocalShiinaColors.current
    val backdrop = if (hazeState != null && c.hasGlassBackdrop && c.glassBlurDp > 0f) {
        Modifier.glassHazeBackdrop(hazeState, c)
    } else {
        Modifier
    }
    val clickModifier = if (onClick != null) Modifier.clickable { onClick() } else Modifier
    androidx.compose.material3.Surface(
        color = c.glass,
        shape = shape,
        shadowElevation = shadowElevation,
        border = androidx.compose.foundation.BorderStroke(0.5.dp, c.glassEdge),
        modifier = backdrop.then(clickModifier).then(modifier),
    ) {
        content()
    }
}

/**
 * IMP-161: marks its content as the Haze backdrop source — everything the
 * glass surfaces blur. Applied to the root content box (studio background
 * + page) inside [com.example.shiina.ShiinaRoot] when a live glass blur is
 * resolved; with no custom background the theme keeps `glassBlurDp = 0`
 * and no source/effect nodes exist at all (graceful fallback).
 */
@Composable
fun GlassBackdropSource(
    hazeState: HazeState?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val c = LocalShiinaColors.current
    val source = if (hazeState != null && c.hasGlassBackdrop && c.glassBlurDp > 0f) {
        Modifier.hazeSource(hazeState)
    } else {
        Modifier
    }
    Box(modifier = source.then(modifier)) { content() }
}

/**
 * The Haze modifier for [GlassSurface]: blurs the captured root backdrop
 * behind the surface, tinted with the glass colour. `blurEnabled` is cut
 * off below API 31 — Haze itself also draws its scrim fallback there — so
 * the node stays inert on unsupported platforms and the plain glass
 * surface colour carries the look.
 */
private fun Modifier.glassHazeBackdrop(
    state: HazeState,
    c: ShiinaColors,
): Modifier {
    val radius = c.glassBlurDp
    if (radius <= 0f) return this
    val style = HazeStyle(
        backgroundColor = c.glass,
        tint = HazeTint(c.glass),
        blurRadius = radius.dp,
        fallbackTint = HazeTint(c.glass),
    )
    return hazeEffect(state = state, style = style) {
        blurEnabled = android.os.Build.VERSION.SDK_INT >= 31
        blurRadius = radius.dp
        backgroundColor = c.glass
        tints = listOf(HazeTint(c.glass))
        fallbackTint = HazeTint(c.glass)
    }
}
