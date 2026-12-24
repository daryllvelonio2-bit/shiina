package com.example.shiina.cap.phone.vdisplay

import com.example.shiina.diagnostics.DiagLog

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import com.example.shiina.cap.phone.PhoneServices
import com.example.shiina.cap.phone.shell.ShellBinding
import com.example.shiina.diagnostics.AgentScreenLog
import com.example.shiina.shell.IShiinaShell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import android.view.Surface
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * Shiina's own phone screen: a virtual display made by the shell helper and fed
 * by an ImageReader this process owns. Apps opened here (and anything they show
 * afterwards) never reach the user's screen; this host hands the frames to the
 * agent screen and to vision, and injects input on that display id.
 *
 * One host per process: the screen is a property of the phone, not of a task,
 * so a second run reuses the display that is already up. Everything degrades
 * honestly - with no helper connected [ensureDisplay] returns null within
 * [SHELL_RETRY_MS] of the last attempt, and callers fall back to the user's
 * screen.
 *
 * The task-end finish ([AppsAfterTaskEnd.finish] via the helper's
 * `finishDisplay`) releases the helper-side display as its last step, so the
 * id cached here dies with each finished task. [finishCurrentAtTaskEnd]
 * therefore drops the cached id/reader after a successful finish (and the
 * launch paths retry once on a fresh display if the helper answers
 * [START_ERROR]), so the next task rebuilds the screen instead of launching
 * onto a dead id forever. The display itself is not kept up across tasks;
 * only the shell binding is, and its refcount is untouched by this.
 *
 * An app left open here is closed automatically after [IDLE_CLOSE_MS] with
 * no activity on this screen (no launch, tap, key, stroke, typing or read):
 * the idle watchdog closes what is open via [home], like the panel's Home
 * button, so a finished task cannot leave its app sitting on the agent
 * screen forever.
 */
class VirtualDisplayHost private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val services = PhoneServices.of(appContext)
    private val mutex = Mutex()

    /** Display id while Shiina's screen is up; -1 when it is not. */
    private val _displayId = MutableStateFlow(-1)
    val displayId: StateFlow<Int> = _displayId.asStateFlow()

    /** Most recent frame as PNG/JPEG; null before the first frame arrives. */
    private val _frames = MutableStateFlow<ByteArray?>(null)
    val frames: StateFlow<ByteArray?> = _frames.asStateFlow()

    /** Direct decoded bitmap for zero-PNG-roundtrip in-app preview. */
    private val _previewBitmap = MutableStateFlow<Bitmap?>(null)
    val previewBitmap: StateFlow<Bitmap?> = _previewBitmap.asStateFlow()

    // IMP-027: lazy encode cache. The pump retains the newest decoded bitmap;
    // PNG/JPEG bytes are materialized only in awaitFrame() (agent vision) so
    // the live preview never pays per-frame lossless compression. A fresh
    // decode supersedes the previous bitmap/bytes; encoding runs off the pump
    // thread on Dispatchers.Default. Guarded by frameLock because the pump
    // thread, awaitFrame callers, and stop()/drop paths touch it concurrently.
    private val frameLock = Any()
    @Volatile private var latestBitmap: Bitmap? = null
    @Volatile private var latestBitmapIsJpeg: Boolean = false
    @Volatile private var latestEncoded: ByteArray? = null
    @Volatile private var latestGeneration: Long = 0L
    @Volatile private var encodedGeneration: Long = -1L

    // IMP-027 follow-up: superseded bitmaps are retired, not recycled in
    // place. Compose reads _previewBitmap on the main thread, so recycling
    // the predecessor in the same pump tick that swaps the preview can draw
    // a recycled bitmap; retired bitmaps are recycled after a short grace
    // delay, and only once they are no longer the latest bitmap, the
    // published preview, or pinned by an in-flight lazy encode (see
    // encodeLatestIfNeeded). Guarded by frameLock.
    private val retiredBitmaps = mutableListOf<Bitmap>()
    private var retireScheduled = false
    // Set (not a single slot): concurrent awaitFrame() encodes can pin
    // different generations at once.
    private val pinnedBitmaps = mutableSetOf<Bitmap>()

    /** Why Shiina's screen is not up; null while it is fine or running. */
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** Frame size in pixels: what ui elements, taps and vision all agree on. */
    val width = WIDTH
    val height = HEIGHT

    private var binding: ShellBinding? = null
    private var reader: ImageReader? = null
    private var pump: HandlerThread? = null
    private var publishing = false
    private var lastFrameAt = 0L
    private var missedAt = 0L

    /** Active live-viewer count (e.g. FloatingAgentScreen / VirtualScreenPanel). */
    private val activeViewers = AtomicInteger(0)

    /** True while an external GPU Surface (e.g. TextureView) owns the virtual display output. */
    @Volatile var hasPreviewSurface: Boolean = false
        private set

    /** Optional on-demand snapshot provider registered by the attached GPU preview view. */
    @Volatile private var surfaceFrameCapture: (() -> ByteArray?)? = null

    /**
     * Whether Shiina's own UI is in the foreground (MainActivity onStart/onStop).
     * While a floating viewer is attached ([activeViewers] > 0), the display
     * stays in active mode even when MainActivity is in the background.
     */
    @Volatile var foreground: Boolean = true
        private set

    private val isActiveMode: Boolean
        get() = foreground || activeViewers.get() > 0

    @Volatile private var lastReadAt = 0L

    /**
     * Last successful activity on this screen (uptime ms): a launch, tap, key,
     * stroke, typing or frame/top read. New frames arriving alone do not
     * count — a playing video is not activity. 0 while nothing was ever done.
     */
    @Volatile private var lastActivityAt = 0L

    private val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var idleJob: Job? = null

    private fun noteActivity() {
        lastActivityAt = SystemClock.uptimeMillis()
    }

    /** MainActivity lifecycle hook: switch the pump between foreground and background rates. */
    fun setForeground(value: Boolean) {
        foreground = value
        if (value) lastFrameAt = 0L
    }

    /** Mark a live viewer (in-app panel or floating window) as open so playback stays active. */
    fun attachViewer() {
        activeViewers.incrementAndGet()
        lastFrameAt = 0L
        // IMP-027: publish the retained bitmap immediately. The pump only
        // publishes to _previewBitmap when a viewer is attached, so a frame
        // decoded while no viewer was open (or before detachViewer cleared
        // the preview) would otherwise leave a freshly opened panel blank
        // on a static screen until the next buffer arrived.
        synchronized(frameLock) {
            latestBitmap?.takeIf { !it.isRecycled }?.let { _previewBitmap.value = it }
        }
    }

    /** Release a live viewer previously added with [attachViewer]. */
    fun detachViewer() {
        if (activeViewers.decrementAndGet() <= 0) {
            activeViewers.set(0)
            // IMP-027: last viewer left; drop the published preview so its
            // bitmap can be recycled by the next pump/store-clear instead of
            // lingering as a stale still behind the panel.
            _previewBitmap.value = null
        }
    }

    /**
     * Route the virtual display directly onto a hardware-composited [surface]
     * (e.g. a TextureView inside FloatingAgentScreen) for zero-copy 30-60 fps
     * playback. While attached, [capture] supplies on-demand PNG frames for
     * agent vision reads via [awaitFrame].
     */
    suspend fun attachPreviewSurface(surface: Surface, capture: (() -> ByteArray?)? = null): Boolean = mutex.withLock {
        val id = _displayId.value
        if (id <= 0 || !surface.isValid) return@withLock false
        val shell = shellFor(0) ?: return@withLock false
        val ok = withContext(Dispatchers.IO) {
            runCatching { shell.resizeDisplay(id, surface, width, height, DPI) }.getOrDefault(false)
        }
        if (ok) {
            hasPreviewSurface = true
            surfaceFrameCapture = capture
            // Pause ImageReader pumping while the GPU surface owns the display.
            pump?.quitSafely()
            pump = null
            runCatching { reader?.close() }
            reader = null
            AgentScreenLog.record("preview_surface_on", "display $id switched to live GPU surface")
        }
        ok
    }

    /**
     * Detach the live GPU preview surface and restore the ImageReader pump so
     * agent vision reads and the in-app panel continue to receive frames.
     */
    suspend fun detachPreviewSurface() = mutex.withLock {
        if (!hasPreviewSurface) return@withLock
        hasPreviewSurface = false
        surfaceFrameCapture = null
        val id = _displayId.value
        if (id <= 0) return@withLock
        val shell = shellFor(0) ?: return@withLock
        val r = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, MAX_IMAGES)
        startPump(r)
        val ok = withContext(Dispatchers.IO) {
            runCatching { shell.resizeDisplay(id, r.surface, width, height, DPI) }.getOrDefault(false)
        }
        if (ok) {
            reader = r
            AgentScreenLog.record("preview_surface_off", "display $id restored to ImageReader")
        } else {
            pump?.quitSafely()
            pump = null
            runCatching { r.close() }
        }
    }

    // ------------------------------------------------------------------ start

    /**
     * Make sure Shiina's screen is up, and return its display id. Null when it
     * cannot be created (no helper connected, or the helper refused); after a
     * miss nothing is retried for [SHELL_RETRY_MS], so reads stay fast.
     */
    suspend fun ensureDisplay(): Int? = mutex.withLock {
        val up = _displayId.value
        if (up > 0) return@withLock up
        // A miss only backs off while no helper has shown up since: if the
        // binder connected meanwhile (a cold start finishing just after the
        // wait gave up), go straight for the display instead of stalling.
        if (attemptedRecently() && binding?.shell?.value == null) {
            AgentScreenLog.record("display_create_skipped", "recent miss within ${SHELL_RETRY_MS}ms backoff and no helper connected")
            return@withLock null
        }
        if (binding?.shell?.value != null) missedAt = 0L
        buildDisplayLocked()
    }

    /** Take Shiina's screen down: stop the frames, drop the display, let the helper go. */
    suspend fun stop() {
        mutex.withLock {
            idleJob?.cancel()
            idleJob = null
            lastActivityAt = 0L
            pump?.quitSafely()
            pump = null
            runCatching { reader?.close() }
            reader = null
            val id = _displayId.value
            if (id > 0) {
                val shell = shellFor(0)
                if (shell != null) {
                    withContext(Dispatchers.IO) { runCatching { shell.releaseDisplay(id) } }
                }
            }
            _displayId.value = -1
            _frames.value = null
            _previewBitmap.value = null
            // IMP-027: recycle the retained lazy-encode bitmap so stop()
            // leaves no native frame behind.
            clearLatestFrameLocked()
            _error.value = null
            hasPreviewSurface = false
            surfaceFrameCapture = null
            AgentScreenLog.record("display_down", "display $id released; helper released")
            binding?.let { runCatching { services.sharedShell.release() } }
            binding = null
        }
    }

    private fun attemptedRecently(): Boolean =
        missedAt != 0L && SystemClock.uptimeMillis() - missedAt < SHELL_RETRY_MS

    /** The helper while it is connected; waits [waitMs] for the binder on first use, 0 to take it as it is. */
    private suspend fun shellFor(waitMs: Long = SHELL_WAIT_MS): IShiinaShell? {
        if (binding == null && attemptedRecently()) return null
        val bound = binding ?: services.sharedShell.acquire().also { binding = it }
        bound.shell.value?.let { return it }
        if (waitMs <= 0) return null
        return withTimeoutOrNull(waitMs) { bound.shell.filterNotNull().first() }
    }

    // ------------------------------------------------------------- idle close

    /** Start the idle watchdog (once per screen-up); it stops with [stop]. */
    private fun startIdleWatchdog() {
        if (idleJob?.isActive == true) return
        noteActivity()
        idleJob = idleScope.launch {
            while (isActive) {
                delay(IDLE_CHECK_MS)
                closeIfIdle()
            }
        }
    }

    /**
     * Close what is open when this screen saw no activity for [IDLE_CLOSE_MS].
     * Reads the top app without stamping activity (the public [topPackage]
     * stamps, which would reset the very timer being checked); with nothing
     * open the timer simply restarts, so an empty screen costs no binder
     * calls beyond one check per [IDLE_CHECK_MS] window.
     */
    private suspend fun closeIfIdle() {
        val last = lastActivityAt
        if (last == 0L) return
        if (SystemClock.uptimeMillis() - last < IDLE_CLOSE_MS) return
        if (_displayId.value <= 0) return
        val top = topPackageRaw()
        if (top == null) {
            // Nothing is open any more (e.g. the task closed its app): the
            // cached frame of that app is stale. Drop it so the preview
            // falls through to the browser page instead of showing the
            // closed app.
            _frames.value = null
            // IMP-027: also drop the retained bitmap so the next
            // awaitFrame() cannot resurrect the closed app's frame.
            clearLatestFrameLocked()
            // IMP-027: the retired bitmap is no longer the published
            // preview either, so the grace drain can recycle it instead
            // of redrawing the closed app from _previewBitmap.
            _previewBitmap.value = null
            AgentScreenLog.record("idle_frame_drop", "nothing open (top=null); dropped cached frame of the closed app")
            noteActivity()
            return
        }
        Log.i(TAG, "Closing idle $top on Shiina's screen (no activity for ${IDLE_CLOSE_MS / 60_000} minutes)")
        AgentScreenLog.record("idle_close", "closing idle $top (no activity for ${IDLE_CLOSE_MS / 60_000} min)")
        // home() stamps activity on success (via call), restarting the timer;
        // on failure the next check retries while the screen stays idle.
        home()
    }

    // ----------------------------------------------------------------- frames

    /**
     * Drain the display's buffers, keeping the newest frame. Doing this on one
     * thread and publishing at most one frame per [FRAME_GAP_MS] keeps the
     * phone cool; a skipped buffer is closed at once so the display never
     * stalls waiting for a reader.
     */
    private fun startPump(r: ImageReader) {
        val thread = HandlerThread("shiina-vdisplay").apply { start() }
        pump = thread
        r.setOnImageAvailableListener({ source ->
            val image = try {
                source.acquireLatestImage()
            } catch (t: Throwable) {
                DiagLog.warn(TAG, "frame acquire failed", t)
                null
            } ?: return@setOnImageAvailableListener
            try {
                val now = SystemClock.uptimeMillis()
                val active = isActiveMode
                val gap = if (active) FRAME_GAP_MS else BACKGROUND_FRAME_GAP_MS
                if (publishing || now - lastFrameAt < gap) {
                    return@setOnImageAvailableListener
                }
                // Background + no live viewer + nothing read a frame for a while +
                // one is already cached: skip the decode entirely (the image is
                // still drained and closed below, so the display never stalls).
                // IMP-027: cache check now reads the retained bitmap, matching
                // the lazy-encode flow (no _frames bytes until awaitFrame()).
                if (!active && synchronized(frameLock) { latestBitmap != null } && now - lastReadAt > BACKGROUND_IDLE_MS) {
                    return@setOnImageAvailableListener
                }
                publishing = true
                try {
                    val bmp = decodeBitmap(image)
                    if (bmp != null) {
                        lastFrameAt = SystemClock.uptimeMillis()
                        // IMP-027: retain the decoded bitmap for on-demand
                        // encode; only publish a preview bitmap when a viewer
                        // is attached (same gate as before). No PNG/JPEG work
                        // on the pump thread. The superseded bitmap is
                        // retired (recycled after a grace delay) rather than
                        // recycled inline, so Compose never draws a bitmap
                        // recycled in the same tick that swapped it out.
                        val superseded = synchronized(frameLock) {
                            val prev = latestBitmap
                            latestBitmap = bmp
                            latestBitmapIsJpeg = !active
                            latestGeneration += 1
                            latestEncoded = null
                            encodedGeneration = -1L
                            // Signal a fresh generation before encode so
                            // awaitFrame() waiters proceed to encode it.
                            _frames.value = null
                            prev
                        }
                        if (activeViewers.get() > 0) {
                            // Publish first; the predecessor is recycled only
                            // after the grace delay below, by which time
                            // Compose has dropped the old draw.
                            _previewBitmap.value = bmp
                        }
                        if (superseded != null && superseded !== bmp) {
                            retireBitmap(superseded)
                        }
                    }
                } finally {
                    publishing = false
                }
            } finally {
                image.close()
            }
        }, Handler(thread.looper))
    }

    /** Build an immutable ARGB_8888 Bitmap from an ImageReader RGBA frame. */
    private fun decodeBitmap(image: Image): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (pixelStride <= 0 || rowStride <= 0) return null
        val padded = Bitmap.createBitmap(rowStride / pixelStride, image.height, Bitmap.Config.ARGB_8888)
        return try {
            plane.buffer.rewind()
            padded.copyPixelsFromBuffer(plane.buffer)
            if (rowStride == pixelStride * image.width) {
                padded
            } else {
                val cropped = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
                padded.recycle()
                cropped
            }
        } catch (t: Throwable) {
            padded.recycle()
            DiagLog.warn(TAG, "frame decode failed", t)
            null
        }
    }

    /** Compress a Bitmap to PNG (active/vision) or JPEG (background idle). */
    private fun compressBitmap(frame: Bitmap, jpeg: Boolean): ByteArray? = try {
        val out = ByteArrayOutputStream(if (jpeg) 64 * 1024 else 256 * 1024)
        if (jpeg) frame.compress(Bitmap.CompressFormat.JPEG, 80, out)
        else frame.compress(Bitmap.CompressFormat.PNG, 100, out)
        out.toByteArray()
    } catch (t: Throwable) {
        DiagLog.warn(TAG, "frame encode failed", t)
        null
    }

    /**
     * A frame captured after this call, so a tap or a vision read never acts on
     * a picture the screen has already moved past. A static screen produces no
     * new buffers; after [timeoutMs] the newest cached frame is returned
     * instead (it is still current), and null only when no frame ever arrived.
     * The refresh wait is shorter than the first-frame wait: a live screen
     * publishes within [FRAME_GAP_MS], so anything longer only stalls reads.
     *
     * IMP-027: encoding is lazy. The pump retains only the decoded bitmap;
     * this method materializes PNG (active) or JPEG (background) bytes off
     * the pump thread the first time a generation is read, then reuses them
     * until the pump publishes a newer bitmap. When a GPU preview surface
     * owns the display, its on-demand capture is returned as before.
     */
    suspend fun awaitFrame(timeoutMs: Long = FRAME_WAIT_MS): ByteArray? {
        noteActivity()
        lastReadAt = SystemClock.uptimeMillis()
        // When a GPU preview surface (e.g. FloatingAgentScreen) owns the display,
        // grab a snapshot straight from it instead of waiting on an idle ImageReader.
        if (hasPreviewSurface) {
            val shot = surfaceFrameCapture?.invoke()
            if (shot != null) {
                _frames.value = shot
                return shot
            }
        }
        val beforeGen = synchronized(frameLock) { latestGeneration }
        val hadCache = synchronized(frameLock) { latestBitmap != null }
        val waitMs = if (!hadCache) timeoutMs else minOf(timeoutMs, FRAME_REFRESH_MS)
        // Wait for a newer generation than the one at entry (or any frame on
        // a cold display). _frames is set to null on each pump publish, so
        // polling the flow alone cannot distinguish generations; the
        // generation counter is the source of truth.
        val deadline = SystemClock.uptimeMillis() + waitMs
        while (SystemClock.uptimeMillis() < deadline) {
            val gen = synchronized(frameLock) { latestGeneration }
            if (gen != beforeGen || (gen > 0 && !hadCache)) break
            // No newer frame yet and a cached one exists: stop waiting early
            // only after the loop deadline; on a cold display keep waiting.
            delay(20L)
        }
        // Encode (or reuse) the newest retained bitmap off the pump thread.
        // One retry covers the race where the pump superseded the bitmap
        // awaitFrame picked: the second pass encodes the newest. encode
        // pins its bitmap under frameLock, so the pump's retire path never
        // recycles it mid-compress.
        var result = withContext(Dispatchers.Default) { encodeLatestIfNeeded() }
        if (result == null && synchronized(frameLock) { latestBitmap != null }) {
            result = withContext(Dispatchers.Default) { encodeLatestIfNeeded() }
        }
        // Log only the interesting cases: a wait that found a fresh frame is
        // routine (every screenshot does it); a null result or a stale-cache
        // reuse is what explains a frozen/black preview.
        val genAfter = synchronized(frameLock) { latestGeneration }
        if (result == null) {
            AgentScreenLog.record("frame_wait", "no frame available after ${waitMs}ms (display=${_displayId.value})")
        } else if (genAfter == beforeGen && hadCache) {
            AgentScreenLog.record("frame_wait", "reused cached frame (no fresh frame in ${waitMs}ms, hadCache=$hadCache)")
        }
        return result
    }

    /**
     * Materialize [_frames] for the newest retained bitmap, reusing the
     * previous encode when the generation is unchanged. Runs on
     * [Dispatchers.Default] from [awaitFrame]; the bitmap is pinned under
     * [frameLock] for the duration of the compress so the pump's retire
     * path can never recycle it mid-encode (it re-checks the pin after the
     * grace delay). The pin is released in a finally, including when a
     * newer generation superseded this one, in which case the encoded
     * bytes are returned to the caller but not cached/published.
     */
    private fun encodeLatestIfNeeded(): ByteArray? {
        val (bmp, jpeg, gen) = synchronized(frameLock) {
            val cached = latestEncoded
            if (cached != null && encodedGeneration == latestGeneration) {
                return cached
            }
            val b = latestBitmap ?: return null
            // Pin under the lock: retireBitmap() re-checks this before
            // recycling, and clearLatestFrameLocked() only retires.
            pinnedBitmaps += b
            Triple(b, latestBitmapIsJpeg, latestGeneration)
        }
        try {
            if (bmp.isRecycled) return null
            val bytes = compressBitmap(bmp, jpeg = jpeg) ?: return null
            synchronized(frameLock) {
                // Only cache/publish when this generation is still the newest;
                // a newer pump frame already superseded it.
                if (latestGeneration == gen && latestBitmap === bmp) {
                    latestEncoded = bytes
                    encodedGeneration = gen
                    _frames.value = bytes
                }
            }
            return bytes
        } finally {
            synchronized(frameLock) {
                pinnedBitmaps -= bmp
            }
        }
    }

    /**
     * Recycle a superseded bitmap after [PREVIEW_RECYCLE_GRACE_MS], once it
     * is confirmed dead: not the latest bitmap, not the published preview,
     * and not pinned by an in-flight [encodeLatestIfNeeded]. A bitmap still
     * referenced at the check (e.g. it became latest again via
     * [attachViewer]) is kept in the list and re-checked on the next drain;
     * [clearLatestFrameLocked] drops the whole list on teardown.
     */
    private fun retireBitmap(bitmap: Bitmap) {
        synchronized(frameLock) {
            if (bitmap.isRecycled) return
            retiredBitmaps += bitmap
            if (retireScheduled) return
            retireScheduled = true
        }
        idleScope.launch {
            delay(PREVIEW_RECYCLE_GRACE_MS)
            drainRetiredBitmaps()
        }
    }

    private fun drainRetiredBitmaps() {
        var reschedule = false
        synchronized(frameLock) {
            retireScheduled = false
            val preview = _previewBitmap.value
            val stillHeld = mutableListOf<Bitmap>()
            for (b in retiredBitmaps) {
                if (b.isRecycled) continue
                if (b === latestBitmap || b === preview || b in pinnedBitmaps) {
                    stillHeld += b
                } else {
                    // Re-checks above ran under frameLock, so no pump publish
                    // or encode pin can have claimed this bitmap since.
                    runCatching { b.recycle() }
                }
            }
            retiredBitmaps.clear()
            retiredBitmaps += stillHeld
            // Launch outside the lock below: holding frameLock while
            // starting the next drain could stall the pump on dispatch.
            reschedule = stillHeld.isNotEmpty()
            if (reschedule) retireScheduled = true
        }
        if (reschedule) {
            idleScope.launch {
                delay(PREVIEW_RECYCLE_GRACE_MS)
                drainRetiredBitmaps()
            }
        }
    }

    /**
     * Drop the retained bitmap/encode. The bitmap is retired (not recycled
     * inline) for the same reason as [retireBitmap]: _previewBitmap may
     * still point at it and Compose may be mid-draw. Callers that also
     * clear _previewBitmap reschedule the drain via [retireBitmap].
     */
    private fun clearLatestFrameLocked() {
        val prev = synchronized(frameLock) {
            val p = latestBitmap
            latestBitmap = null
            latestEncoded = null
            encodedGeneration = -1L
            p
        }
        if (prev != null && !prev.isRecycled) retireBitmap(prev)
    }

    // ---------------------------------------------------------------- control

    /** Launch [packageName] on Shiina's screen (restart it when [cold]); the helper's own codes, see [START_*]. */
    suspend fun launch(packageName: String, cold: Boolean = false): Int {
        val id = ensureDisplay()
        if (id == null) {
            AgentScreenLog.record("launch_failed", "pkg=$packageName cold=$cold no display (ensureDisplay null)")
            return START_ERROR
        }
        val shell = shellFor(0)
        if (shell == null) {
            AgentScreenLog.record("launch_failed", "pkg=$packageName cold=$cold no helper on display $id")
            return START_ERROR
        }
        var code = withContext(Dispatchers.IO) {
            runCatching { if (cold) shell.restartApp(id, packageName) else shell.startApp(id, packageName) }
                .getOrDefault(START_ERROR)
        }
        // Stale display recovery: the helper answers START_ERROR for every
        // launch path when the id died under us (its task-end finish released
        // it, or a disconnect/reconnect left it unknown). isDisplayAlive can
        // tell them apart (START_ERROR there vs. a returned Int), so only a
        // dead display triggers the one rebuild-and-retry; a live display
        // with a real START_ERROR keeps the original code.
        if (code == START_ERROR) {
            val alive = withContext(Dispatchers.IO) {
                runCatching { shell.isDisplayAlive(id) }.getOrDefault(false)
            }
            if (!alive) {
                val fresh = recreateDisplay(id)
                if (fresh != null && fresh != id) {
                    code = withContext(Dispatchers.IO) {
                        runCatching { if (cold) shell.restartApp(fresh, packageName) else shell.startApp(fresh, packageName) }
                            .getOrDefault(START_ERROR)
                    }
                    AgentScreenLog.record("launch_retry_fresh", "pkg=$packageName cold=$cold old=$id fresh=$fresh code=$code(${startCodeLabel(code)})")
                }
            }
        }
        if (code == START_OK || code == START_OK_COLD_IGNORED) noteActivity()
        AgentScreenLog.record(
            "launch",
            "pkg=$packageName cold=$cold display=${_displayId.value} code=$code(${startCodeLabel(code)})",
        )
        return code
    }

    /** Open a link or settings page on Shiina's screen; the helper's own codes, see [START_*]. */
    suspend fun openView(action: String?, uri: String?, packageName: String?): Int {
        val id = ensureDisplay()
        if (id == null) {
            AgentScreenLog.record("open_view_failed", "action=$action uri=$uri pkg=$packageName no display")
            return START_ERROR
        }
        val shell = shellFor(0)
        if (shell == null) {
            AgentScreenLog.record("open_view_failed", "action=$action uri=$uri pkg=$packageName no helper on display $id")
            return START_ERROR
        }
        var code = withContext(Dispatchers.IO) {
            runCatching { shell.startView(id, action, uri, packageName) }.getOrDefault(START_ERROR)
        }
        if (code == START_ERROR) {
            val alive = withContext(Dispatchers.IO) {
                runCatching { shell.isDisplayAlive(id) }.getOrDefault(false)
            }
            if (!alive) {
                val fresh = recreateDisplay(id)
                if (fresh != null && fresh != id) {
                    code = withContext(Dispatchers.IO) {
                        runCatching { shell.startView(fresh, action, uri, packageName) }.getOrDefault(START_ERROR)
                    }
                    AgentScreenLog.record("open_view_retry_fresh", "action=$action uri=$uri pkg=$packageName old=$id fresh=$fresh code=$code(${startCodeLabel(code)})")
                }
            }
        }
        if (code == START_OK || code == START_OK_COLD_IGNORED) noteActivity()
        AgentScreenLog.record(
            "open_view",
            "action=$action uri=$uri pkg=$packageName display=${_displayId.value} code=$code(${startCodeLabel(code)})",
        )
        return code
    }

    /** Share [text] to [packageName] on Shiina's screen; the helper's own codes, see [START_*]. */
    suspend fun shareTextTo(packageName: String, text: String): Int {
        val id = ensureDisplay() ?: return START_ERROR
        val shell = shellFor(0) ?: return START_ERROR
        var code = withContext(Dispatchers.IO) {
            runCatching { shell.startShare(id, packageName, text) }.getOrDefault(START_ERROR)
        }
        if (code == START_ERROR && displayDead(id)) {
            val fresh = recreateDisplay(id)
            if (fresh != null && fresh != id) {
                code = withContext(Dispatchers.IO) {
                    runCatching { shell.startShare(fresh, packageName, text) }.getOrDefault(START_ERROR)
                }
                AgentScreenLog.record("share_retry_fresh", "pkg=$packageName old=$id fresh=$fresh code=$code(${startCodeLabel(code)})")
            }
        }
        if (code == START_OK || code == START_OK_COLD_IGNORED) noteActivity()
        return code
    }

    /** Share the file at [uri] (a content URI) to [packageName] on Shiina's screen; codes as in [launch]. */
    suspend fun shareFileTo(packageName: String, uri: String, mime: String, text: String?): Int {
        val id = ensureDisplay() ?: return START_ERROR
        val shell = shellFor(0) ?: return START_ERROR
        var code = withContext(Dispatchers.IO) {
            runCatching { shell.startShareFile(id, packageName, uri, mime, text.orEmpty()) }.getOrDefault(START_ERROR)
        }
        if (code == START_ERROR && displayDead(id)) {
            val fresh = recreateDisplay(id)
            if (fresh != null && fresh != id) {
                code = withContext(Dispatchers.IO) {
                    runCatching { shell.startShareFile(fresh, packageName, uri, mime, text.orEmpty()) }.getOrDefault(START_ERROR)
                }
                AgentScreenLog.record("share_file_retry_fresh", "uri=$uri old=$id fresh=$fresh code=$code(${startCodeLabel(code)})")
            }
        }
        if (code == START_OK || code == START_OK_COLD_IGNORED) noteActivity()
        return code
    }

    /** Launch a copy of [packageName] installed in another user on Shiina's screen; codes as in [launch]. */
    suspend fun launchInUser(packageName: String, userId: Int, cold: Boolean): Int {
        val id = ensureDisplay()
        if (id == null) {
            AgentScreenLog.record("launch_copy_failed", "pkg=$packageName user=$userId cold=$cold no display")
            return START_ERROR
        }
        val shell = shellFor(0)
        if (shell == null) {
            AgentScreenLog.record("launch_copy_failed", "pkg=$packageName user=$userId cold=$cold no helper on display $id")
            return START_ERROR
        }
        var code = withContext(Dispatchers.IO) {
            runCatching { shell.startAppInUser(id, packageName, userId, cold) }.getOrDefault(START_ERROR)
        }
        if (code == START_ERROR) {
            val alive = withContext(Dispatchers.IO) {
                runCatching { shell.isDisplayAlive(id) }.getOrDefault(false)
            }
            if (!alive) {
                val fresh = recreateDisplay(id)
                if (fresh != null && fresh != id) {
                    code = withContext(Dispatchers.IO) {
                        runCatching { shell.startAppInUser(fresh, packageName, userId, cold) }.getOrDefault(START_ERROR)
                    }
                    AgentScreenLog.record("launch_copy_retry_fresh", "pkg=$packageName user=$userId cold=$cold old=$id fresh=$fresh code=$code(${startCodeLabel(code)})")
                }
            }
        }
        if (code == START_OK || code == START_OK_COLD_IGNORED) noteActivity()
        val top = if (code == START_OK || code == START_OK_COLD_IGNORED) topPackageRaw() else null
        AgentScreenLog.record(
            "launch_copy",
            "pkg=$packageName user=$userId cold=$cold display=${_displayId.value} code=$code(${startCodeLabel(code)}) topAfter=$top",
        )
        return code
    }

    /** Open a system action (alarm/timer/calendar insert) on Shiina's screen; codes as in [launch]. The [PendingIntent] lets the helper land it as this app when shell lacks the permission. */
    suspend fun systemAction(intent: Intent, asShiina: PendingIntent?): Int {
        val id = ensureDisplay() ?: return START_ERROR
        val shell = shellFor(0) ?: return START_ERROR
        var code = withContext(Dispatchers.IO) {
            runCatching { shell.startSystemAction(id, intent, asShiina) }.getOrDefault(START_ERROR)
        }
        if (code == START_ERROR && displayDead(id)) {
            val fresh = recreateDisplay(id)
            if (fresh != null && fresh != id) {
                code = withContext(Dispatchers.IO) {
                    runCatching { shell.startSystemAction(fresh, intent, asShiina) }.getOrDefault(START_ERROR)
                }
                AgentScreenLog.record("system_action_retry_fresh", "old=$id fresh=$fresh code=$code(${startCodeLabel(code)})")
            }
        }
        if (code == START_OK || code == START_OK_COLD_IGNORED) noteActivity()
        return code
    }

    suspend fun tap(x: Int, y: Int): Boolean = call { shell, id -> shell.injectTap(id, x, y) }

    suspend fun key(keyCode: Int): Boolean = call { shell, id -> shell.injectKey(id, keyCode) }

    /** Leave the app in front on Shiina's screen: the display has no launcher, so home closes what is open on it. */
    suspend fun home(): Boolean = call { shell, id -> shell.homeDisplay(id) }

    /** Ctrl+[keyCode] on Shiina's screen; only Ctrl+A and Ctrl+V pass at the helper. */
    suspend fun chord(keyCode: Int): Boolean = call { shell, id -> shell.injectCtrlKey(id, keyCode) > 0 }

    /** Press and hold at a point for [holdMs]. */
    suspend fun press(x: Int, y: Int, holdMs: Long): Boolean =
        stroke(intArrayOf(x), intArrayOf(y), longArrayOf(holdMs.coerceAtLeast(1)))

    /** One stroke through the given points, each at its own offset in [times] (ms since the stroke started). */
    suspend fun stroke(xs: IntArray, ys: IntArray, times: LongArray): Boolean =
        call { shell, id -> shell.injectStroke(id, xs, ys, times) }

    /** Type on Shiina's screen into the focused box of [taskId]; the helper's own codes, see [TEXT_*]. */
    suspend fun text(text: String, taskId: Int, packageName: String): Int {
        val id = ensureDisplay() ?: return TEXT_ERROR
        val shell = shellFor(0) ?: return TEXT_ERROR
        val code = withContext(Dispatchers.IO) {
            runCatching { shell.injectAsciiText(id, taskId, packageName, text) }.getOrDefault(TEXT_ERROR)
        }
        if (code == TEXT_FULL || code == TEXT_PARTIAL) noteActivity()
        return code
    }

    /** Put [text] on the clipboard as the helper, without the "copied" overlay. */
    suspend fun setClip(text: String): Boolean {
        val shell = shellFor() ?: return false
        return withContext(Dispatchers.IO) { runCatching { shell.setClipText(text) == 0 }.getOrDefault(false) }
    }

    /** The app on top of Shiina's screen; null when the screen is empty or unreadable. A read counts as activity. */
    suspend fun topPackage(): String? {
        noteActivity()
        return topPackageRaw()
    }

    /**
     * Whether an app is actually open on Shiina's screen right now, without
     * stamping activity (for the preview's source pick: an up-but-empty
     * display must not shadow the browser/page it is paired with). Unlike
     * [topPackage] this never counts as activity, so the idle watchdog and
     * its callers cannot keep a finished task's app alive by polling.
     */
    suspend fun hasOpenApp(): Boolean = topPackageRaw() != null

    /** Run [block] against the live helper while the virtual screen is up; false when there is no screen/helper or the call failed. */
    suspend fun finishCurrentAtTaskEnd(block: suspend (IShiinaShell, Int) -> Unit): Boolean {
        val id = _displayId.value
        if (id <= 0) {
            AgentScreenLog.record("finish_skipped", "no display up (id=$id); nothing to finish")
            return false
        }
        val shell = shellFor(0)
        if (shell == null) {
            AgentScreenLog.record("finish_skipped", "display $id up but no helper connected")
            return false
        }
        val ok = withContext(Dispatchers.IO) {
            runCatching { block(shell, id) }.isSuccess
        }
        AgentScreenLog.record("finish", "task-end finish on display $id ok=$ok")
        // The helper's task-end finish sorts the display's apps and then
        // releases the display itself (ShellTaskOps.closeOut), so the id this
        // host caches is dead from here on. Drop it (and the reader feeding
        // it) so the next task rebuilds a fresh screen instead of launching
        // onto a dead id and getting START_ERROR forever. The shell binding
        // and its refcount stay untouched: only the display goes. If the
        // block never actually finished anything (helper threw), the display
        // may still be alive; dropStaleDisplay only drops a dead one.
        if (ok) dropStaleDisplay(id)
        return ok
    }

    /**
     * If [staleId] is the display this host currently caches, tear the local
     * side down (pump, reader, cached frame, idle watchdog) and clear the id
     * so the next [ensureDisplay] builds a fresh display. No-op when another
     * display is already cached (a concurrent recreate won the race) or when
     * there is no helper to ask. The helper side is *not* touched here: this
     * is for ids the helper already released (task-end finish), and
     * [recreateDisplay] releases explicitly before rebuilding.
     */
    private suspend fun dropStaleDisplay(staleId: Int) {
        if (_displayId.value != staleId) return
        val shell = shellFor(0)
        val alive = shell != null && withContext(Dispatchers.IO) {
            runCatching { shell.isDisplayAlive(staleId) }.getOrDefault(false)
        }
        if (alive) {
            AgentScreenLog.record("display_drop_skipped", "display $staleId still alive on helper; keeping it")
            return
        }
        mutex.withLock {
            if (_displayId.value != staleId) return@withLock
            idleJob?.cancel()
            idleJob = null
            lastActivityAt = 0L
            pump?.quitSafely()
            pump = null
            runCatching { reader?.close() }
            reader = null
            _displayId.value = -1
            _frames.value = null
            // IMP-027: retired retained bitmap; new display starts clean.
            // _previewBitmap is cleared so the grace drain can recycle it
            // rather than holding the dead display's frame as the preview.
            _previewBitmap.value = null
            clearLatestFrameLocked()
            AgentScreenLog.record("display_drop", "display $staleId gone on helper; dropped cached id (next ensureDisplay rebuilds)")
        }
    }

    /**
     * True when the helper no longer knows [displayId] (see [dropStaleDisplay]
     * for the check). Used by the launch paths' one-retry recovery: only a
     * dead display earns a rebuild, so a real launch error on a live display
     * keeps its original code.
     */
    private suspend fun displayDead(displayId: Int): Boolean {
        val shell = shellFor(0) ?: return false
        val alive = withContext(Dispatchers.IO) {
            runCatching { shell.isDisplayAlive(displayId) }.getOrDefault(false)
        }
        return !alive
    }

    /**
     * Tear down a dead cached display and build a fresh one, returning its id
     * (or null when it cannot be built). The helper side is released first
     * (a no-op there when it already forgot the id) so the rebuild never
     * leaves two displays behind. Serialized on [mutex] with [ensureDisplay],
     * [stop] and [dropStaleDisplay]; the caller must have already established
     * that [staleId] is dead (see [displayDead]).
     */
    private suspend fun recreateDisplay(staleId: Int): Int? = mutex.withLock {
        val shell = shellFor(0)
        if (shell != null) {
            withContext(Dispatchers.IO) { runCatching { shell.releaseDisplay(staleId) } }
        }
        idleJob?.cancel()
        idleJob = null
        lastActivityAt = 0L
        pump?.quitSafely()
        pump = null
        runCatching { reader?.close() }
        reader = null
        _displayId.value = -1
        _frames.value = null
        // IMP-027: retired retained bitmap; rebuild starts clean.
        // _previewBitmap is cleared (see dropStaleDisplay) so the grace
        // drain can recycle the dead display's frame.
        _previewBitmap.value = null
        clearLatestFrameLocked()
        missedAt = 0L
        AgentScreenLog.record("display_recreate", "display $staleId dead; rebuilding on next ensure")
        // ensureDisplay re-acquires mutex: it is a ReentrantMutex-free
        // kotlinx Mutex, so inline the build instead of recursing.
        buildDisplayLocked()
    }

    /**
     * Build the virtual display on the helper and cache it. Caller holds
     * [mutex] (the ensureDisplay fast path checks the cached id under it);
     * this is the body of [ensureDisplay] after its backoff checks.
     */
    private suspend fun buildDisplayLocked(): Int? {
        val shell = shellFor()
        if (shell == null) {
            missedAt = SystemClock.uptimeMillis()
            _error.value = NO_HELPER
            AgentScreenLog.record("display_create_failed", "no helper connected (binder wait ${SHELL_WAIT_MS}ms); error=$NO_HELPER")
            return null
        }
        val r = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, MAX_IMAGES)
        // Attach the listener before the display exists: a frame produced before
        // the listener is set is never notified, and a static screen then leaves
        // the buffer queue full and starves every later frame.
        startPump(r)
        val id = withContext(Dispatchers.IO) {
            runCatching { shell.createDisplay(r.surface, width, height, DPI) }.getOrDefault(-1)
        }
        if (id <= 0) {
            pump?.quitSafely()
            pump = null
            runCatching { r.close() }
            missedAt = SystemClock.uptimeMillis()
            _error.value = CREATE_FAILED
            DiagLog.warn(TAG, "createDisplay returned $id")
            AgentScreenLog.record("display_create_failed", "helper refused: createDisplay=$id; error=$CREATE_FAILED")
            return null
        }
        reader = r
        _displayId.value = id
        _error.value = null
        missedAt = 0L
        Log.i(TAG, "Shiina's screen is up on display $id (${width}x$height)")
        AgentScreenLog.record("display_up", "display $id ${width}x$height @${DPI}dpi created by helper")
        startIdleWatchdog()
        return id
    }

    /** [topPackage] without stamping activity, for the idle watchdog's own check. */
    private suspend fun topPackageRaw(): String? {
        val id = _displayId.value
        if (id <= 0) return null
        val shell = shellFor(0) ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val task = shell.topTaskId(id)
                if (task <= 0) null else shell.packageOfTask(task)
            }.getOrNull()
        }
    }

    suspend fun topTask(): Int {
        noteActivity()
        val id = _displayId.value
        if (id <= 0) return -1
        val shell = shellFor(0) ?: return -1
        return withContext(Dispatchers.IO) { runCatching { shell.topTaskId(id) }.getOrDefault(-1) }
    }

    /**
     * The top app on Shiina's screen, without stamping activity; null when the
     * screen is empty or unreadable. For virtual-first app reads in
     * [VirtualScreenPort] (its `currentApp`/`diagnose`), which must not keep
     * a finished task's app alive by polling like [topPackage] does.
     */
    suspend fun peekTopPackage(): String? = topPackageRaw()

    /** Run a command in Shiina's screen's task context; null when there is no helper. */
    suspend fun systemCommand(command: String): Pair<Int, String>? {
        val id = _displayId.value
        if (id <= 0) return null
        val shell = shellFor(0) ?: return null
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val b = shell.runSystemCommand(id, command) ?: return@runCatching null
                b.getInt("exitCode") to b.getString("output").orEmpty()
            }.getOrNull()
        }
        if (result != null) noteActivity()
        return result
    }

    /** Tap/key/stroke entry point: a successful injection counts as activity. */
    private suspend fun call(block: (IShiinaShell, Int) -> Boolean): Boolean {
        val id = _displayId.value
        if (id <= 0) return false
        val shell = binding?.shell?.value ?: return false
        val done = withContext(Dispatchers.IO) { runCatching { block(shell, id) }.getOrDefault(false) }
        if (done) noteActivity()
        return done
    }

    companion object {
        private const val TAG = "ShiinaScreen"

        /**
         * Desktop-class screen: 1200x1920 at 300 dpi is a 640dp-wide tablet
         * viewport. Apps get tablet layouts with larger, well-separated tap
         * targets (easier and harder to miss for a by-sight tap than a cramped
         * 450dp phone viewport), and vision reads a sharper frame. Coordinates
         * stay fractional everywhere, so the size change needs no mapping code.
         */
        private const val WIDTH = 1200
        private const val HEIGHT = 1920
        private const val DPI = 300
        private const val MAX_IMAGES = 2

        /** At most this many frames a second reach the fallback ImageReader preview. */
        private const val FRAME_GAP_MS = 100L

        /**
         * How long a first call waits for the helper's binder. A cold helper
         * start (wireless debugging connect, Shizuku attach) takes far longer
         * than the binder wait used to allow; the engine's own handoff
         * timeout is 15 s, so wait most of that before calling it missing.
         */
        private const val SHELL_WAIT_MS = 12_000L

        /** After a miss, do not try to start the screen again for this long. */
        private const val SHELL_RETRY_MS = 20_000L

        /** How long a read may wait for the first frame of a fresh display. */
        private const val FRAME_WAIT_MS = 1_500L

        /** How long a read waits for a frame newer than the cached one before reusing it. */
        private const val FRAME_REFRESH_MS = 600L

        /** Background pump cadence: a quarter of the foreground rate. */
        private const val BACKGROUND_FRAME_GAP_MS = 1_000L

        /** In the background, stop encoding after this long with no frame read (buffers still drain). */
        private const val BACKGROUND_IDLE_MS = 20_000L

        /**
         * IMP-027: grace before a superseded preview bitmap is recycled.
         * Long enough for Compose (main thread) to drop the previous draw
         * after the pump swaps _previewBitmap; short enough that a 10 fps
         * pump retains at most a couple of retired frames.
         */
        private const val PREVIEW_RECYCLE_GRACE_MS = 300L

        /** No activity on Shiina's screen for this long closes the app left open on it. */
        private const val IDLE_CLOSE_MS = 5 * 60_000L

        /** How often the idle watchdog checks for [IDLE_CLOSE_MS] of silence. */
        private const val IDLE_CHECK_MS = 30_000L

        /** The helper could not be reached (no shell connected). */
        const val NO_HELPER = "no_helper"

        /** The helper is connected but refused to make the display. */
        const val CREATE_FAILED = "create_display_failed"

        /** Helper launch codes, same as IShiinaShell.startApp. */
        const val START_OK = 0
        const val START_IN_USE = 1
        const val START_NOT_FOUND = 2
        const val START_ERROR = 3
        const val START_OK_COLD_IGNORED = 4

        /** Nothing on this phone can take the link/share/action. */
        const val START_UNRESOLVED = 5

        /** The link was refused by the helper's allowlist. */
        const val START_INVALID_LINK = 6

        /** That user copy may not be used here. */
        const val START_USER_NOT_ALLOWED = 8

        /** Helper typing codes, same as IShiinaShell.injectAsciiText. */
        const val TEXT_UNDELIVERED = 0
        const val TEXT_FULL = 1
        const val TEXT_PARTIAL = 2
        const val TEXT_ERROR = 3

        /** Human label for a helper launch code, for the agent-screen log. */
        fun startCodeLabel(code: Int): String = when (code) {
            START_OK -> "ok"
            START_IN_USE -> "in_use_by_user"
            START_NOT_FOUND -> "not_found"
            START_ERROR -> "error"
            START_OK_COLD_IGNORED -> "ok_cold_ignored"
            START_UNRESOLVED -> "unresolved"
            START_INVALID_LINK -> "invalid_link"
            START_USER_NOT_ALLOWED -> "user_not_allowed"
            else -> "code_$code"
        }

        @Volatile
        private var instance: VirtualDisplayHost? = null

        /** The process-wide host; built on first use. */
        fun of(context: Context): VirtualDisplayHost =
            instance ?: synchronized(this) { instance ?: VirtualDisplayHost(context).also { instance = it } }
    }
}
