package com.example.shiina.capsule

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import com.example.shiina.capsule.region.RegionBitmap
import com.example.shiina.capsule.region.RegionEdit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

/**
 * P177/P178 capture seam (capsule-local driver for Mika's
 * `capsule/RegionCapture.kt`).
 *
 * Mika's driver is a `CapsuleController` extension built on its overlay
 * host (`takeFreshShot`/`OverlayConceal`), an a11y-tree snapshot plus OCR
 * (`MainScreenCapture.snapshot`/`PhoneOcr.read`), app-access share checks
 * and a chat-side `PendingScreen`. Shiina has no CapsuleController and no
 * OCR reader, so only the parts that fit are ported here (the chat-side
 * attach API exists: `ChatState.attachImageFile`, chat/ChatModels.kt):
 * - the shot result, narrowed to what the frozen-frame overlay needs
 *   ([CapsuleCaptureShot]) — the same three outcomes as the a11y
 *   `ScreenAccessibility.MainShot` (API 30+ `takeScreenshot`; NO
 *   MediaProjection consent flow is involved on either side);
 * - the mostly-black secure-window check (sampled luma, ported from
 *   Mika `media/BitmapImageOps.isMostlyBlack`, which Shiina lacks);
 * - staging the finished image: render crop+marks to a bitmap
 *   ([RegionBitmap.render]), JPEG-encode, write a cache file, and hand
 *   the file path to [CapsuleStateHolder]'s pending-image slot.
 *   Nothing here sends: delivery is the user's explicit send tap
 *   through [CapsuleActions.onSendImage] (null = not wired, honest note).
 *
 * The actual screenshot is host wiring, registered in ShiinaApp's
 * `CapsuleActions(...)` (ShiinaApp.kt:431-441; see CapsuleService KDoc).
 * Whoever shows the overlay hides its own window around that callback
 * (CapsuleService does: INVISIBLE -> capture -> restore) — the callback
 * itself only screenshots and maps the result.
 *
 * Deliberately NOT ported yet (no Shiina source exists to feed them):
 * the a11y-tree/OCR text spans Mika feeds to `RegionText.apply` (public
 * in `capsule/region/RegionRedaction.kt`). A host that later supplies
 * spans can compute the crop-local lines there; the staged image file
 * does not depend on them.
 */
sealed interface CapsuleCaptureShot {
    /**
     * A real screenshot bitmap. Ownership passes to the caller (recycle
     * when done). [insetTopPx]/[insetBottomPx] are the system-bar insets
     * the overlay should not dim over; the a11y seam reports none (0),
     * a host with inset data may supply them.
     */
    class Ok(val bitmap: Bitmap, val insetTopPx: Int = 0, val insetBottomPx: Int = 0) : CapsuleCaptureShot

    /** A secure (FLAG_SECURE) window is on screen; there is no bitmap, ever. */
    data object Secure : CapsuleCaptureShot

    /** Capture failed; [code] is the platform/a11y error code, for the note/log only. */
    data class Failed(val code: Int) : CapsuleCaptureShot
}

/** What a capture request wants: an annotated region (P177) or the whole screen (P178). */
enum class CapsuleCaptureKind { Region, FullScreen }

/**
 * Stage a confirmed region edit as a pending image file (P177 completion).
 * Renders crop+marks off the main thread, JPEG-encodes, writes
 * `cacheDir/region-captures/region-<time>.jpg` and returns the pending
 * slot value. Returns null when encoding/writing fails — the caller
 * keeps the previous pending image and says so. Never sends.
 */
internal suspend fun stageRegionEdit(context: Context, bitmap: Bitmap, edit: RegionEdit): CapsulePendingImage? =
    withContext(Dispatchers.Default) {
        val rendered = runCatching { RegionBitmap.render(bitmap, edit.crop, edit.marks) }.getOrNull() ?: return@withContext null
        try {
            writeStagedImage(context, rendered, region = true)
        } finally {
            if (!rendered.isRecycled) rendered.recycle()
        }
    }

/**
 * Stage a whole-screen shot as a pending image file (P178 attach).
 * Same contract as [stageRegionEdit] minus the render: encode as-is.
 * The source bitmap stays the caller's to recycle after this returns.
 */
internal suspend fun stageFullScreen(context: Context, bitmap: Bitmap): CapsulePendingImage? =
    withContext(Dispatchers.Default) { writeStagedImage(context, bitmap, region = false) }

private fun writeStagedImage(context: Context, bitmap: Bitmap, region: Boolean): CapsulePendingImage? {
    val dir = File(context.cacheDir, "region-captures").apply { mkdirs() }
    val file = File(dir, "region-${System.currentTimeMillis()}.jpg")
    val jpeg = RegionBitmap.jpeg(bitmap)
    return runCatching {
        file.writeBytes(jpeg)
        CapsulePendingImage(filePath = file.absolutePath, width = bitmap.width, height = bitmap.height, region = region)
    }.getOrNull()
}

/**
 * Mostly-black frame check, ported from Mika `media/BitmapImageOps.isMostlyBlack`:
 * pre-API-34 secure windows screenshot as near-black frames instead of
 * failing, so the driver treats one as Secure rather than offering a
 * black frozen frame to crop.
 */
internal fun isMostlyBlack(bmp: Bitmap): Boolean {
    if (bmp.width <= 0 || bmp.height <= 0) return true
    val sx = max(1, bmp.width / SAMPLE_SIDE)
    val sy = max(1, bmp.height / SAMPLE_SIDE)
    var total = 0
    var black = 0
    for (y in 0 until bmp.height step sy) {
        for (x in 0 until bmp.width step sx) {
            total++
            val c = bmp.getPixel(x, y)
            val luma = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
            if (luma < BLACK_LUMA) black++
        }
    }
    return total > 0 && black >= total * BLACK_SHARE
}

private const val BLACK_LUMA = 16
private const val BLACK_SHARE = 0.98
private const val SAMPLE_SIDE = 64
