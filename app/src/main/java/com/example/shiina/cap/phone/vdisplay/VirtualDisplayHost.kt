package com.example.shiina.cap.phone.vdisplay

import android.content.Context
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
import com.example.shiina.shell.IShiinaShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream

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
 */
class VirtualDisplayHost private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val services = PhoneServices.of(appContext)
    private val mutex = Mutex()

    /** Display id while Shiina's screen is up; -1 when it is not. */
    private val _displayId = MutableStateFlow(-1)
    val displayId: StateFlow<Int> = _displayId.asStateFlow()

    /** Most recent frame as PNG; null before the first frame arrives. */
    private val _frames = MutableStateFlow<ByteArray?>(null)
    val frames: StateFlow<ByteArray?> = _frames.asStateFlow()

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

    // ------------------------------------------------------------------ start

    /**
     * Make sure Shiina's screen is up, and return its display id. Null when it
     * cannot be created (no helper connected, or the helper refused); after a
     * miss nothing is retried for [SHELL_RETRY_MS], so reads stay fast.
     */
    suspend fun ensureDisplay(): Int? = mutex.withLock {
        val up = _displayId.value
        if (up > 0) return@withLock up
        if (attemptedRecently()) return@withLock null
        val shell = shellFor()
        if (shell == null) {
            missedAt = SystemClock.uptimeMillis()
            _error.value = NO_HELPER
            return@withLock null
        }
        val r = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, MAX_IMAGES)
        val id = withContext(Dispatchers.IO) {
            runCatching { shell.createDisplay(r.surface, width, height, DPI) }.getOrDefault(-1)
        }
        if (id <= 0) {
            runCatching { r.close() }
            missedAt = SystemClock.uptimeMillis()
            _error.value = CREATE_FAILED
            Log.w(TAG, "createDisplay returned $id")
            return@withLock null
        }
        reader = r
        startPump(r)
        _displayId.value = id
        _error.value = null
        missedAt = 0L
        Log.i(TAG, "Shiina's screen is up on display $id (${width}x$height)")
        id
    }

    /** Take Shiina's screen down: stop the frames, drop the display, let the helper go. */
    suspend fun stop() {
        mutex.withLock {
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
            _error.value = null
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
                Log.w(TAG, "frame acquire failed", t)
                null
            } ?: return@setOnImageAvailableListener
            try {
                if (publishing || SystemClock.uptimeMillis() - lastFrameAt < FRAME_GAP_MS) {
                    return@setOnImageAvailableListener
                }
                publishing = true
                try {
                    val png = encode(image)
                    if (png != null) {
                        lastFrameAt = SystemClock.uptimeMillis()
                        _frames.value = png
                    }
                } finally {
                    publishing = false
                }
            } finally {
                image.close()
            }
        }, Handler(thread.looper))
    }

    /** One frame as PNG; the bitmap is built here (before the caller closes the image). */
    private fun encode(image: Image): ByteArray? {
        val plane = image.planes.firstOrNull() ?: return null
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (pixelStride <= 0 || rowStride <= 0) return null
        val padded = Bitmap.createBitmap(rowStride / pixelStride, image.height, Bitmap.Config.ARGB_8888)
        val frame: Bitmap
        try {
            plane.buffer.rewind()
            padded.copyPixelsFromBuffer(plane.buffer)
            frame = if (rowStride == pixelStride * image.width) padded else Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
        } catch (t: Throwable) {
            padded.recycle()
            Log.w(TAG, "frame decode failed", t)
            return null
        }
        return try {
            val out = ByteArrayOutputStream()
            frame.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        } catch (t: Throwable) {
            Log.w(TAG, "frame encode failed", t)
            null
        } finally {
            if (frame !== padded) frame.recycle()
            padded.recycle()
        }
    }

    /** The newest frame, waiting up to [timeoutMs] for the first one (a fresh display needs a moment). */
    suspend fun awaitFrame(timeoutMs: Long = FRAME_WAIT_MS): ByteArray? {
        _frames.value?.let { return it }
        return withTimeoutOrNull(timeoutMs) { _frames.filterNotNull().first() }
    }

    // ---------------------------------------------------------------- control

    /** Launch [packageName] on Shiina's screen (restart it when [cold]); the helper's own codes, see [START_*]. */
    suspend fun launch(packageName: String, cold: Boolean = false): Int {
        val id = ensureDisplay() ?: return START_ERROR
        val shell = shellFor(0) ?: return START_ERROR
        return withContext(Dispatchers.IO) {
            runCatching { if (cold) shell.restartApp(id, packageName) else shell.startApp(id, packageName) }
                .getOrDefault(START_ERROR)
        }
    }

    suspend fun tap(x: Int, y: Int): Boolean = call { shell, id -> shell.injectTap(id, x, y) }

    suspend fun key(keyCode: Int): Boolean = call { shell, id -> shell.injectKey(id, keyCode) }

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
        return withContext(Dispatchers.IO) {
            runCatching { shell.injectAsciiText(id, taskId, packageName, text) }.getOrDefault(TEXT_ERROR)
        }
    }

    /** Put [text] on the clipboard as the helper, without the "copied" overlay. */
    suspend fun setClip(text: String): Boolean {
        val shell = shellFor() ?: return false
        return withContext(Dispatchers.IO) { runCatching { shell.setClipText(text) == 0 }.getOrDefault(false) }
    }

    /** The app on top of Shiina's screen; null when the screen is empty or unreadable. */
    suspend fun topPackage(): String? {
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
        val id = _displayId.value
        if (id <= 0) return -1
        val shell = shellFor(0) ?: return -1
        return withContext(Dispatchers.IO) { runCatching { shell.topTaskId(id) }.getOrDefault(-1) }
    }

    /** Run a command in Shiina's screen's task context; null when there is no helper. */
    suspend fun systemCommand(command: String): Pair<Int, String>? {
        val id = _displayId.value
        if (id <= 0) return null
        val shell = shellFor(0) ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val b = shell.runSystemCommand(id, command) ?: return@runCatching null
                b.getInt("exitCode") to b.getString("output").orEmpty()
            }.getOrNull()
        }
    }

    private suspend fun call(block: (IShiinaShell, Int) -> Boolean): Boolean {
        val id = _displayId.value
        if (id <= 0) return false
        val shell = binding?.shell?.value ?: return false
        return withContext(Dispatchers.IO) { runCatching { block(shell, id) }.getOrDefault(false) }
    }

    companion object {
        private const val TAG = "ShiinaScreen"

        /** 720x1280 at 320 dpi: a normal phone shape, small enough to encode cheaply. */
        private const val WIDTH = 720
        private const val HEIGHT = 1280
        private const val DPI = 320
        private const val MAX_IMAGES = 2

        /** At most this many frames a second reach the agent screen. */
        private const val FRAME_GAP_MS = 250L

        /** How long a first call waits for the helper's binder. */
        private const val SHELL_WAIT_MS = 3_000L

        /** After a miss, do not try to start the screen again for this long. */
        private const val SHELL_RETRY_MS = 20_000L

        /** How long a read may wait for the first frame of a fresh display. */
        private const val FRAME_WAIT_MS = 1_500L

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

        /** Helper typing codes, same as IShiinaShell.injectAsciiText. */
        const val TEXT_UNDELIVERED = 0
        const val TEXT_FULL = 1
        const val TEXT_PARTIAL = 2
        const val TEXT_ERROR = 3

        @Volatile
        private var instance: VirtualDisplayHost? = null

        /** The process-wide host; built on first use. */
        fun of(context: Context): VirtualDisplayHost =
            instance ?: synchronized(this) { instance ?: VirtualDisplayHost(context).also { instance = it } }
    }
}
