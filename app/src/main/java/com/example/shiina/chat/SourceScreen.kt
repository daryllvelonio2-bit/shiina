package com.example.shiina.chat

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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

/** Bounded thumbnail decode: bounds pass, then the smallest power-of-two sample fitting [SOURCE_THUMB_MAX_DIM_PX].
 * IO-only helper (see [rememberSourceThumbImage]); never call during composition. */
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

/** Full-res decode for the zoom dialog. Call only off-Main. */
private fun decodeFullPng(png: ByteArray): Bitmap? =
    runCatching { BitmapFactory.decodeByteArray(png, 0, png.size) }.getOrNull()

/** Downsampled-to-[targetPx] decode, matching [decodeSampled] semantics elsewhere. Call only off-Main. */
private fun decodeSampledTo(png: ByteArray, targetPx: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(png, 0, png.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= targetPx && bounds.outHeight / (sample * 2) >= targetPx) {
        sample *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(png, 0, png.size, opts)
}

// IMP-012: stable decoded-thumbnail cache keyed by (runId, mediaId, targetPx).
// `runId == null` is the legacy unscoped key (SourcePixelStore's null-run
// frames / caller-supplied resolvers without a run). Keyed by ids, never by
// ByteArray identity, so SourcePixelStore.get()'s copyOf() per call (and any
// resolver returning a fresh array) can no longer bust remember() and force
// a re-decode on every new frame. Bounded like AttachmentThumbCache:
// 1/8 heap clamped to 4-16 MB. Process-wide, memory-only (no new persistence).
internal data class SourceThumbKey(val runId: String?, val mediaId: Int, val targetPx: Int)

internal object SourceThumbCache {
    private val maxBytes = (Runtime.getRuntime().maxMemory() / 8).toInt()
        .coerceIn(4 * 1024 * 1024, 16 * 1024 * 1024)
    // Lazy so JVM unit tests of the pure miss-set logic never touch the
    // android.util.LruCache stub (not mocked); on-device it inits on first use.
    private val cache: LruCache<SourceThumbKey, ImageBitmap> by lazy {
        object : LruCache<SourceThumbKey, ImageBitmap>(maxBytes) {
            override fun sizeOf(key: SourceThumbKey, value: ImageBitmap): Int =
                maxOf(1, value.width * value.height * 4)
        }
    }

    // Bounded saw-miss set: LruCache cannot hold null values, so a
    // missing/undecodable frame is remembered here instead of being
    // re-resolved/re-decoded on every recomposition. A pixelVersion tick
    // (a frame landed) clears the key — otherwise a frame persisted
    // out-of-band (runs/<runId>/screens/, no pixelVersion bump) would
    // stay hidden forever behind the miss. The set never grows past
    // MAX_MISSES (oldest evicted first).
    private const val MAX_MISSES = 512
    private val missLock = Any()
    private val missOrder = LinkedHashSet<SourceThumbKey>()

    fun get(key: SourceThumbKey): ImageBitmap? = cache.get(key)

    fun put(key: SourceThumbKey, value: ImageBitmap) {
        cache.put(key, value)
        synchronized(missLock) { missOrder.remove(key) }
    }

    /** True when this exact key was already resolved and decoded to nothing. */
    val misses: Set<SourceThumbKey> get() = synchronized(missLock) { missOrder.toSet() }

    fun recordMiss(key: SourceThumbKey) {
        synchronized(missLock) {
            missOrder.remove(key)
            missOrder.add(key)
            while (missOrder.size > MAX_MISSES) {
                missOrder.remove(missOrder.first())
            }
        }
    }

    /** Forget a miss so the next producer run re-resolves (pixelVersion tick). */
    fun clearMiss(key: SourceThumbKey) {
        synchronized(missLock) { missOrder.remove(key) }
    }
}

internal fun sourceThumbKeyString(runId: String?, mediaId: Int, targetPx: Int): String =
    "${runId ?: ""}|$mediaId|$targetPx"

/**
 * Default [SourcePixelStore] resolver for [SourceScreen]/[SourceList]
 * (IMP-136): scoped by [runId] when the caller knows it, so a run's rows
 * never resolve another run's frame #1 (core media ids restart at 1 per
 * run). A null [runId] keeps the legacy unscoped (null-run) key for
 * genuinely run-less callers / pre-scoping persisted frames.
 */
internal fun scopedSourceResolver(
    runId: String?,
    resolver: (String?, Int) -> ByteArray?,
): (Int) -> ByteArray? = { id -> resolver(runId, id) }

/**
 * Decoded source thumbnail/state for ([runId], [mediaId]) at [targetPx],
 * resolved + decoded entirely off-Main ([Dispatchers.IO] does the
 * `SourcePixelStore.get` copy/disk read plus the `BitmapFactory` decode),
 * cached in [SourceThumbCache] under the stable [SourceThumbKey].
 *
 * The cache-hit path returns the cached [ImageBitmap] synchronously as the
 * `produceState` initial value. A cached *miss* is not stored in the
 * LruCache (LruCache rejects null values) — it lives in the bounded
 * [SourceThumbCache.misses] set instead, so a genuinely missing/
 * undecodable frame is not re-resolved/re-decoded on every recomposition
 * within one `pixelVersion`, yet still becomes visible as soon as a later
 * `pixelVersion` tick (or a changed key) re-runs the producer (the miss
 * is cleared on a tick, so a frame persisted out-of-band after first
 * resolution is never hidden forever). [resolve] is invoked on IO and may
 * itself do disk reads (e.g. `RunEventsStore.screenFile(...).readBytes()`).
 */
@Composable
internal fun rememberSourceThumbImage(
    runId: String?,
    mediaId: Int,
    targetPx: Int,
    pixelVersion: Long,
    resolve: suspend () -> ByteArray?,
): ImageBitmap? {
    val key = SourceThumbKey(runId, mediaId, targetPx)
    val resolveNow by rememberUpdatedState(resolve)
    // IMP-012: changing pixelVersion means "a frame landed" — forget any
    // stale miss so a frame persisted out-of-band (no version bump at
    // first miss, then a tick from an unrelated put) still resolves.
    LaunchedEffect(key, pixelVersion) {
        if (pixelVersion != 0L) SourceThumbCache.clearMiss(key)
    }
    val img by produceState<ImageBitmap?>(
        initialValue = SourceThumbCache.get(key),
        key, pixelVersion,
    ) {
        val cached = SourceThumbCache.get(key)
        if (cached != null) {
            value = cached
        } else if (key in SourceThumbCache.misses) {
            value = null
        } else {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    val png = resolveNow() ?: return@runCatching null
                    val bmp = if (targetPx <= 0) decodeFullPng(png) else decodeSampledTo(png, targetPx)
                    bmp?.asImageBitmap()
                }.getOrNull()?.also { SourceThumbCache.put(key, it) }
            }
            if (value == null) SourceThumbCache.recordMiss(key)
        }
    }
    return img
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
 * downsampled off-Main (see [rememberSourceThumbImage]); zoom decodes
 * full-res.
 */
@Composable
fun SourceScreen(
    sources: List<AnswerSource>,
    onZoomSource: ((AnswerSource) -> Unit)? = null,
    modifier: Modifier = Modifier,
    excerpts: Map<Int, String> = emptyMap(),
    resolvePng: ((Int) -> ByteArray?)? = null,
    runId: String? = null,
) {
    // IMP-136: default resolution is scoped by [runId] (null = legacy
    // unscoped); an explicit [resolvePng] still wins.
    val effectiveResolvePng: (Int) -> ByteArray? =
        resolvePng ?: scopedSourceResolver(runId) { rid, id -> SourcePixelStore.get(rid, id) }
    val c = LocalShiinaColors.current
    // Zoom targets an id (resolved off-Main by SourceZoomDialog), never a
    // ByteArray captured during composition.
    var zoomedSourceId by remember { mutableStateOf<Int?>(null) }
    var zoomedPng by remember { mutableStateOf<ByteArray?>(null) }
    val zoomResolveNow by rememberUpdatedState(effectiveResolvePng)
    // Re-read the store when a frame lands while this list is composed.
    val pixelVersion by SourcePixelStore.version.collectAsState()
    if (sources.isEmpty()) return
    Column(modifier) {
        Text("Sources", style = ShiinaType.Label, color = c.ink3)
        sources.forEach { src ->
            // IMP-012: stable per-(runId, mediaId) existence probe. With a
            // runId the scoped bytes are resolved off-Main (see below); the
            // unscoped legacy probe is a cheap in-memory/disk contains on
            // [SourcePixelStore.has] — but `has` can still touch disk
            // (File.isFile), so it must not run during composition either.
            // Existence is therefore derived from the decoded thumbs'
            // resolution below, keyed by a produceState per row, never by
            // calling resolvePng on Main. `resolvedIds` holds ids whose
            // bytes resolved (even if undecodable) so the excerpt rule and
            // tap affordance match the pre-change behaviour.
            val mediaIds = src.mediaIds.distinct()
            val resolveNow by rememberUpdatedState(effectiveResolvePng)
            val resolvedIds by produceState<Set<Int>>(
                initialValue = emptySet(), mediaIds, pixelVersion, runId,
            ) {
                // All resolve/decode IO hops to Dispatchers.IO here.
                value = withContext(Dispatchers.IO) {
                    mediaIds.filter { id -> runCatching { resolveNow(id) != null }.getOrDefault(false) }.toSet()
                }
            }
            val hasPixels = resolvedIds.isNotEmpty()
            val zoomable = hasPixels || (onZoomSource != null && src.mediaIds.isNotEmpty())
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp)
                    .then(
                        if (zoomable) Modifier.clickable {
                            val firstId = resolvedIds.firstOrNull()
                            if (firstId != null) {
                                // Zoom tap: bytes are fetched off-Main by the
                                // dialog's own producer; request them async here
                                // is unnecessary — the dialog re-resolves by id.
                                zoomedPng = null
                                zoomedSourceId = firstId
                            } else onZoomSource?.invoke(src)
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
                    if (!hasPixels) {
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
                    if (resolvedIds.isNotEmpty()) {
                        Row(
                            Modifier.padding(top = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            resolvedIds.forEach { id ->
                                // Downsampled: thumbnails never need the full
                                // frame. Resolved + decoded off-Main, cached
                                // under the stable (runId, mediaId, targetPx)
                                // key — recomposition reuses the same bitmap.
                                val thumb = rememberSourceThumbImage(
                                    runId = runId,
                                    mediaId = id,
                                    targetPx = SOURCE_THUMB_MAX_DIM_PX,
                                    pixelVersion = pixelVersion,
                                    resolve = { resolveNow(id) },
                                )
                                if (thumb != null) {
                                    Image(
                                        bitmap = thumb,
                                        contentDescription = "Source screenshot $id",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.size(72.dp, 96.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { zoomedSourceId = id },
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
    val zoomId = zoomedSourceId
    if (zoomId != null) {
        // Bytes are resolved off-Main by the dialog's producer (resolve ->
        // decode on IO); no ByteArray is held in composition state.
        SourceZoomDialog(
            runId = runId,
            mediaId = zoomId,
            resolve = { zoomResolveNow(zoomId) },
            pixelVersion = pixelVersion,
        ) { zoomedSourceId = null }
    }
    // Legacy byte-carrying zoom slot kept for compatibility with any caller
    // that still sets zoomedPng via the row-tap fallback path.
    zoomedPng?.let { png -> SourceZoomDialog(png = png) { zoomedPng = null } }
}

/**
 * Full-res zoom dialog. Recorded frames go through
 * [rememberSourceThumbImage] at [targetPx] <= 0 (full decode, cached under
 * the stable (runId, mediaId, 0) key so tap-to-zoom reuses the decoded
 * bitmap); a raw [png] supplied directly (live fallback) is decoded in a
 * [produceState] on IO and cached under its content hash — no
 * `BitmapFactory` decode ever runs during composition.
 */
@Composable
private fun SourceZoomDialog(
    runId: String? = null,
    mediaId: Int = -1,
    resolve: (suspend () -> ByteArray?)? = null,
    pixelVersion: Long = 0L,
    png: ByteArray? = null,
    onClose: () -> Unit,
) {
    val zoomBitmap = if (png == null && resolve != null) {
        rememberSourceThumbImage(
            runId = runId,
            mediaId = mediaId,
            targetPx = 0,
            pixelVersion = pixelVersion,
            resolve = resolve,
        )
    } else {
        null
    }
    val cacheKey = if (png != null) "png:${png.contentHashCode()}" else sourceThumbKeyString(runId, mediaId, 0)
    val pngBitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
        initialValue = null, cacheKey,
    ) {
        if (png != null) {
            value = withContext(Dispatchers.IO) {
                runCatching { decodeFullPng(png)?.asImageBitmap() }.getOrNull()
            }
        }
    }
    val bmp = zoomBitmap ?: pngBitmap
    // P62 zoom gestures: pinch (and two-finger pan) via the same
    // transformable pattern as the file viewer, double-tap toggles
    // fit <-> 2.5x, and the Close affordance dismisses (back also works
    // through the dialog). Panning is only applied while zoomed in.
    var scale by remember(cacheKey) { mutableStateOf(1f) }
    var offset by remember(cacheKey) { mutableStateOf(Offset.Zero) }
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
                    bitmap = bmp!!, contentDescription = "Screenshot zoom",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        }
                        .transformable(transformState)
                        .pointerInput(cacheKey) {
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
    resolvePng: ((Int) -> ByteArray?)? = null,
    runId: String? = null,
) {
    GroupLabel("Sources")
    GroupCard {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            SourceScreen(sources, onZoomSource = onZoomSource, excerpts = excerpts, resolvePng = resolvePng, runId = runId)
        }
    }
}
