package com.example.shiina.chat

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.shiina.core.safety.verify.AnswerSource
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType

/** P62 row title: place · title when either is recorded, else the source kind. */
fun sourceTitleLine(src: AnswerSource): String =
    listOfNotNull(src.place, src.title).joinToString(" · ").ifBlank { src.kind }

/** P62 row step line, with the held screenshot ids when the source has any. */
fun sourceStepLine(src: AnswerSource): String =
    "Step ${src.step}" + if (src.mediaIds.isNotEmpty()) " · screenshot ${src.mediaIds.joinToString(", ")}" else ""

/** Longest excerpt shown inline on a source row; longer transcripts are cut with an ellipsis. */
const val SOURCE_EXCERPT_MAX_CHARS = 600

/** P62 transcript excerpt for display: trimmed, blank → null, over-long → truncated. */
fun sourceExcerptText(excerpt: String?): String? {
    val trimmed = excerpt?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    return if (trimmed.length <= SOURCE_EXCERPT_MAX_CHARS) trimmed
    else trimmed.take(SOURCE_EXCERPT_MAX_CHARS) + "…"
}

/**
 * Longest thumbnail side in pixels. A 72x96dp thumb needs ~288px even at
 * 3x density; 512 keeps it crisp while bounding decode memory (a full
 * phone frame decodes to tens of MB). The zoom dialog still decodes the
 * full frame — pinch zoom to 6x needs the pixels.
 */
private const val SOURCE_THUMB_MAX_DIM_PX = 512

/** Bounded thumbnail decode: bounds pass, then the smallest power-of-two sample fitting [SOURCE_THUMB_MAX_DIM_PX]. */
private fun decodeSourceThumbnail(png: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(png, 0, png.size, bounds)
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    if (longest <= 0) return null
    var sample = 1
    while (longest / sample > SOURCE_THUMB_MAX_DIM_PX && sample < 1024) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(png, 0, png.size, opts)
}

/**
 * P62 answer sources: step/place/title, the observed-text excerpt when no
 * screenshot pixels are held for that source (Shiina's rule — a screenshot
 * makes the recognised text redundant), and per-mediaId screenshot
 * thumbnails that tap through to a full-screen zoom.
 *
 * Pixels resolve by `AnswerSource.mediaIds` from [SourcePixelStore] via
 * [resolvePng] (core carries ids only): memory first, then the store's
 * persisted files when bound (see `SourcePixelStore.bindDisk`), so rows
 * of a run restored in a later process still get their thumbnails.
 * Stored pixels win; [onZoomSource] is the legacy/live fallback a caller
 * may still supply (e.g. the run page's live capture) and is invoked only
 * when no stored frame matches that source. A row with media ids but no
 * resolvable pixels and no fallback shows its excerpt and stays
 * untappable rather than silently doing nothing. Thumbnails decode
 * downsampled ([decodeSourceThumbnail]); zoom decodes full-res.
 */
@Composable
fun SourceScreen(
    sources: List<AnswerSource>,
    onZoomSource: ((AnswerSource) -> Unit)? = null,
    modifier: Modifier = Modifier,
    excerpts: Map<Int, String> = emptyMap(),
    resolvePng: (Int) -> ByteArray? = { SourcePixelStore.get(it) },
) {
    val c = LocalShiinaColors.current
    var zoomedPng by remember { mutableStateOf<ByteArray?>(null) }
    // Re-read the store when a frame lands while this list is composed.
    val pixelVersion by SourcePixelStore.version.collectAsState()
    if (sources.isEmpty()) return
    Column(modifier) {
        Text("Sources", style = ShiinaType.Label, color = c.ink3)
        sources.forEach { src ->
            val pixelsById = remember(src.obsId, src.mediaIds, pixelVersion) {
                src.mediaIds.distinct().mapNotNull { id -> resolvePng(id)?.let { id to it } }
            }
            val firstPng = pixelsById.firstOrNull()?.second
            val zoomable = firstPng != null || (onZoomSource != null && src.mediaIds.isNotEmpty())
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp)
                    .then(
                        if (zoomable) Modifier.clickable {
                            if (firstPng != null) zoomedPng = firstPng else onZoomSource?.invoke(src)
                        } else Modifier,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        sourceTitleLine(src),
                        style = ShiinaType.Caption, color = c.ink2,
                    )
                    Text(
                        sourceStepLine(src),
                        style = ShiinaType.Hint, color = c.ink3,
                    )
                    if (firstPng == null) {
                        // Shiina's rule: no held pixels -> the observed-text (transcript)
                        // excerpt stands in. When the caller recorded neither, say so
                        // instead of leaving a row that looks like it cites nothing.
                        val excerpt = sourceExcerptText(excerpts[src.obsId])
                        if (excerpt != null) {
                            Text(excerpt, style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.padding(top = 4.dp))
                        } else {
                            Text(
                                if (src.mediaIds.isNotEmpty()) {
                                    "Screenshot not held here · no transcript excerpt recorded for this source."
                                } else {
                                    "No screenshot or transcript excerpt recorded for this source."
                                },
                                style = ShiinaType.Hint, color = c.ink3, modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                    if (pixelsById.isNotEmpty()) {
                        Row(
                            Modifier.padding(top = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            pixelsById.forEach { (id, png) ->
                                // Downsampled: thumbnails never need the full frame.
                                val bmp = remember(png) { decodeSourceThumbnail(png) }
                                if (bmp != null) {
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = "Source screenshot $id",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.size(72.dp, 96.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { zoomedPng = png },
                                    )
                                }
                            }
                        }
                    }
                }
                if (zoomable) {
                    Icon(ShiinaIcons.ChevronRight, contentDescription = "View screenshot", tint = c.ink3, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
    zoomedPng?.let { png -> SourceZoomDialog(png) { zoomedPng = null } }
}

@Composable
private fun SourceZoomDialog(png: ByteArray, onClose: () -> Unit) {
    val bmp = remember(png) { BitmapFactory.decodeByteArray(png, 0, png.size) }
    // P62 zoom gestures: pinch (and two-finger pan) via the same
    // transformable pattern as the file viewer, double-tap toggles
    // fit <-> 2.5x, and the Close affordance dismisses (back also works
    // through the dialog). Panning is only applied while zoomed in.
    var scale by remember(png) { mutableStateOf(1f) }
    var offset by remember(png) { mutableStateOf(Offset.Zero) }
    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val next = (scale * zoomChange).coerceIn(1f, 6f)
        scale = next
        offset = if (next <= 1f) Offset.Zero else offset + panChange
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier.fillMaxSize().background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(), contentDescription = "Screenshot zoom",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        }
                        .transformable(transformState)
                        .pointerInput(png) {
                            detectTapGestures(
                                onDoubleTap = {
                                    if (scale > 1f) {
                                        scale = 1f
                                        offset = Offset.Zero
                                    } else {
                                        scale = 2.5f
                                    }
                                },
                            )
                        },
                )
            } else {
                Text("Screenshot could not be decoded.", style = ShiinaType.Body, color = Color.White)
            }
            Text(
                "Close",
                style = ShiinaType.Body, color = Color.White,
                modifier = Modifier.align(Alignment.TopEnd)
                    .clickable { onClose() }
                    .padding(16.dp),
            )
            if (scale > 1f) {
                Text(
                    "Pinch to zoom · double-tap to reset",
                    style = ShiinaType.Hint, color = Color.White,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
                )
            }
        }
    }
}

/** The run page's white group: the [SourceScreen] list inside a [GroupCard]. */
@Composable
fun SourceList(
    sources: List<AnswerSource>,
    onZoomSource: ((AnswerSource) -> Unit)? = null,
    excerpts: Map<Int, String> = emptyMap(),
    resolvePng: (Int) -> ByteArray? = { SourcePixelStore.get(it) },
) {
    GroupLabel("Sources")
    GroupCard {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            SourceScreen(sources, onZoomSource = onZoomSource, excerpts = excerpts, resolvePng = resolvePng)
        }
    }
}
