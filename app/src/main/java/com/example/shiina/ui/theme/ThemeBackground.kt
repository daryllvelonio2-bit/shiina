package com.example.shiina.ui.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.example.shiina.core.theme.Appearance
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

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
    private const val KEY_DIM_EXTRA = "dim_extra"
    private const val KEY_SCRIM_EXTRA = "scrim_extra"
    private const val IMAGE_NAME = "custom_bg.img"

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
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun AppBackground(
    bitmap: ImageBitmap?,
    scrim: Color,
    modifier: Modifier = Modifier,
    blurDp: Float = 0f,
    cropZoom: Float = 1f,
) {
    Box(modifier.fillMaxSize()) {
        if (bitmap != null) {
            val zoom = Appearance.clampCropZoom(cropZoom)
            val scale = ContentScale.Crop
            var imageModifier = Modifier.fillMaxSize()
            if (blurDp > 0f) {
                imageModifier = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    // API 31+: RenderEffect blur, the platform rendering path.
                    imageModifier.graphicsLayer {
                        renderEffect = androidx.compose.ui.graphics.asComposeRenderEffect(android.graphics.RenderEffect.createBlurEffect(
                            blurDp, blurDp, android.graphics.Shader.TileMode.CLAMP,
                        ))
                    }
                } else {
                    // Below API 31: Compose blur where available; Modifier.blur
                    // itself no-ops on unsupported platforms.
                    imageModifier.blur(blurDp.dp)
                }
            }
            if (zoom > 1f) {
                imageModifier = imageModifier.graphicsLayer {
                    scaleX = zoom
                    scaleY = zoom
                }
            }
            Image(
                bitmap = bitmap,
                contentDescription = null,
                modifier = imageModifier,
                contentScale = scale,
            )
            Box(Modifier.fillMaxSize().background(scrim))
        }
    }
}
