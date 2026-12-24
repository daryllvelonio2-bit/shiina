package com.example.shiina.a11y

import com.example.shiina.cap.phone.a11y.AppBounds
import com.example.shiina.cap.phone.a11y.FullscreenApp
import com.example.shiina.diagnostics.DiagLog

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import android.graphics.Rect
import android.view.KeyEvent
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import android.view.Display
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlin.coroutines.resume
import kotlin.math.hypot
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Where the overlay window is placed: [gravity] uses a combination of [android.view.Gravity], and [x]/[y] are pixels from that edge.
 * Coordinates are computed over the whole screen (including the status bar, notch, and bottom gesture bar), and the caller decides what to avoid via [OverlayArea].
 */
data class OverlayPlacement(val gravity: Int, val x: Int = 0, val y: Int = 0)

/** The current screen size (in the current orientation), and the pixels taken on each edge by the status bar, notch, navigation bar, or gesture bar. */
data class OverlayArea(
    val width: Int, val height: Int,
    val insetLeft: Int = 0, val insetTop: Int = 0, val insetRight: Int = 0, val insetBottom: Int = 0,
    /** How tall the gesture zone at the bottom of the screen that the system always intercepts is (the swipe-up-to-home area, taller than the nav bar with gesture navigation); 0 if unavailable. */
    val gestureBottom: Int = 0,
)

/**
 * Dragging a window: a drag only counts after the finger moves past the system touch threshold; the button currently pressed in the window then receives a cancel and no longer counts as a tap.
 * Only part of the window (the handle, see [OverlayWindow.draggable]) can be made draggable, while slides elsewhere go to the content inside as usual (for example scrolling).
 * [move]/[end] report how many pixels the finger has moved on screen since pressing down (in screen coordinates, so the window following the finger does not jitter).
 */
interface OverlayDrag {
    fun start()
    fun move(dx: Float, dy: Float)
    fun end(dx: Float, dy: Float)
}

/**
 * Long press: the finger stays still after pressing (without passing the touch threshold) for the full holdMs to count as a long press; moving past the threshold first is a drag, and it no longer counts as a long press afterwards (see [HoldGesture]).
 * Once a long press starts the window does not follow the drag; the finger position on screen (screen coordinates) is handed here; the button pressed in the window receives a cancel at this point and a single tap no longer counts.
 */
interface OverlayHold {
    fun start(rawX: Float, rawY: Float)
    fun move(rawX: Float, rawY: Float)
    fun end(rawX: Float, rawY: Float)
    /** The system took away this touch sequence (for example the window was removed or an incoming call): this long press does not count. */
    fun cancel()
    /** Vibrate lightly when a long press is recognised; receivers that merely swallow the long press and do nothing return false and do not vibrate. */
    val haptic: Boolean get() = true
}

/**
 * Whether one touch sequence is a tap, drag, or long press (pure logic, the caller manages the clock): after [down] it is first [Kind.Tap] (could still become a tap);
 * If the finger moves farther than [slopPx] from the press point it is [Kind.Drag]; if still Tap at the deadline ([timeout]) it is [Kind.Hold]. Once a drag or long press is settled it does not change; the next [down] starts over.
 */
class HoldGesture(private val slopPx: Float) {
    enum class Kind { Tap, Drag, Hold }

    var kind = Kind.Tap
        private set

    fun down(): Kind {
        kind = Kind.Tap
        return kind
    }

    /** How many pixels the finger is currently from the press point [dist]. */
    fun move(dist: Float): Kind {
        if (kind == Kind.Tap && dist > slopPx) kind = Kind.Drag
        return kind
    }

    fun timeout(): Kind {
        if (kind == Kind.Tap) kind = Kind.Hold
        return kind
    }
}

/**
 * Draw overlays on the user's screen (main display) using the accessibility service: the window type is an accessibility overlay and needs no "draw over other apps" permission.
 * Only handles the mechanics: adding windows, repositioning, dragging, toggling keyboard reception, and removing windows; what is drawn is decided by the Compose content given by the caller.
 * The window is only as large as its content; areas outside the content go to the app below as usual.
 * When the service disconnects, [ScreenAccessibility] calls [closeAll] and the windows are removed with it. Main thread only.
 */
class OverlayHost internal constructor(private val service: ScreenAccessibility) {
    private val windows = mutableListOf<OverlayWindow>()
    private val injectedGestures = InjectedGestures { isolate ->
        forEachGestureWindow(windows.toList()) { it.isolateInjectedGestures(isolate) }
    }

    /** An injected gesture is in progress: all windows temporarily do not receive touches (see [OverlayWindow.isolateInjectedGestures]). */
    internal val gesturesIsolated: Boolean get() = injectedGestures.isolated

    /**
     * Add an overlay window sized to its content. Normally it does not take focus, and areas it cannot be tapped on go to the app below as usual;
     * When [onOutside] is given, a press outside the window notifies it (used to fold away cards). When [touchable] is false the window only draws and does not receive touches (pressing on it equals pressing the app below).
     * When [allowOffscreen] is true the window may be placed off-screen and the system no longer clamps it back on-screen; use only for windows that really need to be half off-screen (capsule docked at the edge), other overlays keep this protection.
     * Cannot be added (service disconnected, system refuses): return null without throwing.
     */
    fun open(
        placement: OverlayPlacement,
        onOutside: (() -> Unit)? = null,
        touchable: Boolean = true,
        secure: Boolean = false,
        allowOffscreen: Boolean = false,
        content: @Composable () -> Unit,
    ): OverlayWindow? {
        val owners = OverlayOwners()
        val frame = OverlayFrame(service).apply {
            setViewTreeLifecycleOwner(owners)
            setViewTreeSavedStateRegistryOwner(owners)
            setViewTreeViewModelStoreOwner(owners)
            addView(
                ComposeView(service).apply { setContent(content) },
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            this.onOutside = onOutside
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                // When the capsule is docked at the edge, move the whole window out leaving only a semicircle, and ask the system not to clamp it back on-screen
                (if (allowOffscreen) WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS else 0) or
                (if (touchable && !injectedGestures.isolated) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) or
                (if (secure) WindowManager.LayoutParams.FLAG_SECURE else 0),
            PixelFormat.TRANSLUCENT,
        ).apply {
            // Place over the whole screen so the system does not squeeze the window inside the status and navigation bars: the caller decides what to avoid via area().
            // fitInsetsTypes exists only from Android 11; earlier systems do not have it, and the window is placed over the whole screen by default.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) fitInsetsTypes = 0
            // Reaching into the notch requires ALWAYS (from Android 11); earlier systems use SHORT_EDGES, which also draws into the notch area in portrait.
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            place(placement)
        }
        val window = OverlayWindow(this, frame, params, owners, touchable)
        owners.start()
        return try {
            wm().addView(frame, params)
            windows += window
            window
        } catch (e: RuntimeException) {
            // The window token may already be invalid just after disconnect, or the system may reject this window type: treat as no overlay
            DiagLog.warn(TAG, "overlay unavailable", e)
            owners.destroy()
            null
        }
    }

    /** Current screen size and the parts of each edge taken by system bars and the notch (updated on rotation). If unavailable, fall back to the display size leaving a typical status-bar height at top and bottom. */
    fun area(): OverlayArea = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) fallbackArea() else runCatching {
        val m = wm().currentWindowMetrics
        val i = m.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val g = runCatching { m.windowInsets.getInsets(WindowInsets.Type.mandatorySystemGestures()).bottom }.getOrDefault(0)
        OverlayArea(m.bounds.width(), m.bounds.height(), i.left, i.top, i.right, i.bottom, gestureBottom = g)
    }.getOrElse { fallbackArea() }

    private fun fallbackArea(): OverlayArea {
        val d = service.resources.displayMetrics
        val bar = (FALLBACK_INSET_DP * d.density).toInt()
        return OverlayArea(d.widthPixels, d.heightPixels, insetTop = bar, insetBottom = bar)
    }

    /**
     * The top edge of the IME on the user's screen (screen coordinates); null when not shown. Whatever app the IME was shown for (including Shiina's own overlays),
     * the capsule and cards move aside accordingly. Re-read whenever windows change; if windows cannot be read, treat as not shown.
     */
    fun imeTop(): Flow<Int?> = service.windowChanges().onStart { emit(Unit) }
        .map { readImeTop() }
        .distinctUntilChanged()

    /** M31 — live fullscreen state: re-reads the top application window on every window change and
     *  decides with [FullscreenApp]. Emits the current state first, then distinct changes only.
     *  Honest false when the metrics/insets cannot be read (the pure detector also requires the
     *  status bar to be known-hidden). */
    fun fullscreenChanges(): Flow<Boolean> = service.windowChanges().onStart { emit(Unit) }
        .map { readFullscreen() }
        .distinctUntilChanged()

    private fun readFullscreen(): Boolean = runCatching {
        // currentWindowMetrics / window insets need API 30; older systems honestly read as not fullscreen.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val m = wm().currentWindowMetrics
        val insets = m.windowInsets
        val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val statusBarVisible = insets.isVisible(WindowInsets.Type.statusBars())
        val top = service.windowsOn(Display.DEFAULT_DISPLAY)
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .maxByOrNull { it.layer }
            ?: return false
        val b = Rect().also(top::getBoundsInScreen)
        FullscreenApp.matches(
            width = m.bounds.width(),
            height = m.bounds.height(),
            statusBarVisible = statusBarVisible,
            app = AppBounds(b.left, b.top, b.right, b.bottom),
            navigationInset = bars.bottom,
            leftInset = bars.left,
            topInset = bars.top,
            rightInset = bars.right,
        )
    }.getOrDefault(false)

    private fun readImeTop(): Int? = runCatching {
        service.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            ?.let { w -> Rect().also(w::getBoundsInScreen) }
            ?.takeIf { !it.isEmpty }?.top
    }.getOrNull()

    /**
     * During our own injected gestures, make every overlay non-touchable so
     * touches fall through to the app below. Restores each window's touchable
     * state afterwards; nested gestures restore only at the outermost end.
     * On cancellation, waits for the system gesture to finish before restoring.
     */
    suspend fun <T> passInjectedGesturesThrough(block: suspend () -> T): T = injectedGestures.passThrough(block)

    /** Remove all overlays (when the service disconnects). */
    fun closeAll() {
        windows.toList().forEach(OverlayWindow::close)
    }

    internal fun wm(): WindowManager = service.getSystemService(WindowManager::class.java)

    internal fun forget(window: OverlayWindow) {
        windows.remove(window)
    }

    private companion object {
        const val TAG = "ShiinaOverlay"
        const val FALLBACK_INSET_DP = 24
    }
}

/**
 * Visibility of an overlay window: the owner's wish to show ([want]) and the host's temporary hiding ([setConcealed]) are tracked separately,
 * actually visible = owner wants it shown && not temporarily hidden. Visibility changes made by the owner during temporary hiding are still recorded, and after the hiding is lifted the owner's latest wish applies.
 */
internal class OverlayShow(private val apply: (visible: Boolean) -> Unit) {
    var wanted = true
        private set
    var concealed = false
        private set
    val visible: Boolean get() = wanted && !concealed

    fun want(visible: Boolean) {
        wanted = visible
        apply(this.visible)
    }

    fun setConcealed(concealed: Boolean) {
        this.concealed = concealed
        apply(visible)
    }
}

/** One [OverlayHost.conceal]:Immediately hide the listed windows temporarily; [restore] only lifts this temporary hiding, and repeated calls take effect only once. */
internal class OverlayConceal(private val targets: List<OverlayShow>) {
    private var restored = false

    init {
        targets.forEach { it.setConcealed(true) }
    }

    fun restore() {
        if (restored) return
        restored = true
        targets.forEach { it.setConcealed(false) }
    }
}

/** A window added by [OverlayHost.open]. Calls after removal do nothing. */
class OverlayWindow internal constructor(
    private val host: OverlayHost,
    private val frame: OverlayFrame,
    private val params: WindowManager.LayoutParams,
    private val owners: OverlayOwners,
    private var touchable: Boolean,
) {
    var isOpen = true
        private set

    /** The owner's visibility ([setVisible]) and the host's temporary hiding ([OverlayHost.conceal]) combine to decide actual visibility. */
    internal val show = OverlayShow { visible ->
        if (isOpen) {
            if (!visible && frame.visibility == View.VISIBLE) hiddenAt = SystemClock.uptimeMillis()
            frame.visibility = if (visible) View.VISIBLE else View.INVISIBLE
        }
    }

    /** Current window size in pixels; 0 before layout. */
    val width: Int get() = frame.width
    val height: Int get() = frame.height

    /** Reposition. */
    fun place(placement: OverlayPlacement) {
        if (!isOpen || params.gravity == placement.gravity && params.x == placement.x && params.y == placement.y) return
        params.place(placement)
        update()
    }

    /**
     * Give [drag] when draggable, null when not. [handle] means dragging only starts when pressed inside this area (pixel coordinates inside the window, e.g. a card's title bar),
     * null means draggable from anywhere; empty means not draggable anywhere.
     */
    fun draggable(drag: OverlayDrag?, handle: Rect? = null) {
        if (!isOpen) return
        frame.drag = drag
        frame.handle = handle?.let(::Rect)
    }

    /**
     * Give [hold] when long-pressable, null otherwise: holding still for [holdMs] ms is a long press (mutually exclusive with [draggable] dragging; moving first means drag).
     * Vibrate lightly when the long press starts; buttons in the window receive a cancel.
     */
    fun holdable(hold: OverlayHold?, holdMs: Long = 400) {
        if (!isOpen) return
        frame.setHold(hold, holdMs)
    }

    /**
     * Fill the whole screen (e.g. the dimming layer behind push-to-talk), or return to wrapping content size. Normally an empty wrap-content window has no size,
     * and occupies no full-screen canvas; it only fills when asked (a wrap-content window is measured at dialog width by the system and cannot reach full screen even if content fills it).
     */
    fun setFullScreen(full: Boolean) {
        if (!isOpen) return
        val size = if (full) WindowManager.LayoutParams.MATCH_PARENT else WindowManager.LayoutParams.WRAP_CONTENT
        if (params.width == size && params.height == size) return
        params.width = size
        params.height = size
        update()
    }

    /** The user pressed Back while the window can receive keyboard input (see [setFocusable]); when the IME is open, Back first dismisses the IME and does not reach here. */
    fun onBack(onBack: (() -> Unit)?) {
        if (isOpen) frame.onBack = onBack
    }

    /** Called whenever the inside of the window is pressed (anywhere): the caller restores opacity from it and reads this real touch's location and source. */
    fun onTouch(onTouch: ((MotionEvent) -> Unit)?) {
        if (isOpen) frame.onTouch = onTouch
    }

    /**
     * Whether touches are received: when not receiving, it only draws and pressing on it equals pressing the app below (the touchable of [OverlayHost.open] at creation).
     * While an injected gesture is in progress this is recorded first, and restored to this value afterwards.
     */
    fun setTouchable(touchable: Boolean) {
        if (!isOpen || this.touchable == touchable) return
        this.touchable = touchable
        isolateInjectedGestures(host.gesturesIsolated)
    }

    /** Temporarily do not receive touches during an injected gesture; restore to this window's current [touchable] afterwards. */
    internal fun isolateInjectedGestures(isolate: Boolean) {
        if (!isOpen) return
        val flags = if (touchable && !isolate) params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            else params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        if (flags == params.flags) return
        params.flags = flags
        update()
    }

    /** Called via [onResize] when the content size changes (capsule becomes a card, re-layout after rotation); the caller repositions accordingly. */
    fun onResize(onResize: (() -> Unit)?) {
        if (isOpen) frame.onResize = onResize
    }

    /**
     * Show or hide the whole window. Merely clearing Compose content waits for the next layout and frame, and the old frame may remain on the system window canvas;
     * when closing or alternating two windows, switch visibility explicitly; empty content must not be treated as already invisible.
     */
    fun setVisible(visible: Boolean) {
        if (!isOpen) return
        show.want(visible)
    }

    /** The window is currently showing: not yet removed and not hidden by [setVisible]. */
    val visible: Boolean get() = isOpen && frame.visibility == View.VISIBLE

    /** The time last hidden by [setVisible] ([SystemClock.uptimeMillis]). */
    private var hiddenAt = 0L

    /**
     * Just hidden by [setVisible], the system may not yet have removed it from screen: the next layout after hiding sets the window invisible, and the compositor swaps it in on the next refresh.
     * Hidden longer than [GONE_SETTLE_MS], currently showing, and removed windows do not count. To ensure it is really off screen (screenshots) see [awaitOverlaysGone].
     */
    val settling: Boolean get() = isOpen && frame.visibility != View.VISIBLE && SystemClock.uptimeMillis() - hiddenAt < GONE_SETTLE_MS

    /** Make the content fill the window. Full-screen frozen frames need this; wrap-content measurement cannot reach the screen edges. */
    fun fillContent() {
        if (!isOpen) return
        val child = frame.getChildAt(0) ?: return
        child.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        child.requestLayout()
    }

    /**
     * Whether keyboard input is received: open it when typing in the overlay (so the IME shows for it), and close it immediately on dismissal to return focus to the app below.
     * When [showIme] is false the window can receive Back but does not summon the IME yet (frozen frames must stay 1:1 and not be distorted by the keyboard).
     */
    fun setFocusable(focusable: Boolean, showIme: Boolean = focusable) {
        if (!isOpen) return
        val flags = if (focusable) params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
            else params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        val mode = when {
            focusable && showIme ->
                WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            focusable ->
                WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            else -> WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
        }
        if (flags == params.flags && params.softInputMode == mode) return
        params.flags = flags
        params.softInputMode = mode
        update()
        if (focusable) {
            frame.isFocusable = true
            frame.isFocusableInTouchMode = true
            frame.requestFocus()
        }
    }

    /**
     * Hide the window contents first, run [block] only after they are really off screen (e.g. screenshotting the user screen), then show them again.
     * "Really off screen" means: after the hidden frame is drawn and handed to the system (frame-commit callback), wait [GONE_FRAMES] more refreshes for the compositor to swap it in;
     * if no frame-commit callback arrives (the window is not drawing then) wait at most [GONE_WAIT_MS]. The window itself stays (position and state unchanged), only transparent during this time.
     */
    suspend fun <T> hiddenWhile(block: suspend () -> T): T {
        val content = frame.getChildAt(0)
        if (!isOpen || content == null) return block()
        content.visibility = View.INVISIBLE
        try {
            withTimeoutOrNull(GONE_WAIT_MS) {
                suspendCancellableCoroutine { cont ->
                    frame.viewTreeObserver.registerFrameCommitCallback { if (cont.isActive) cont.resume(Unit) }
                    frame.invalidate()
                }
            }
            repeat(GONE_FRAMES) { nextFrame() }
            return block()
        } finally {
            if (isOpen) content.visibility = View.VISIBLE
        }
    }

    /** Hand the hidden or newly added frame to the compositor, then wait two refreshes. */
    internal suspend fun awaitPresented() {
        if (!isOpen) return
        withTimeoutOrNull(GONE_WAIT_MS) {
            suspendCancellableCoroutine { cont ->
                frame.viewTreeObserver.registerFrameCommitCallback { if (cont.isActive) cont.resume(Unit) }
                frame.invalidate()
            }
        }
        repeat(GONE_FRAMES) {
            suspendCancellableCoroutine { cont ->
                Choreographer.getInstance().postFrameCallback { if (cont.isActive) cont.resume(Unit) }
            }
        }
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        frame.release()
        host.forget(this)
        runCatching { host.wm().removeViewImmediate(frame) }
        owners.destroy()
    }

    private fun update() {
        runCatching { host.wm().updateViewLayout(frame, params) }.onFailure { close() }
    }

    internal companion object {
        /** Wait a few refreshes after handing the hidden frame to the system: the compositor swaps it in on the next refresh. */
        const val GONE_FRAMES = 2
        const val GONE_WAIT_MS = 300L
        /** Hidden by [setVisible] this long ago, the system has certainly removed it (a few refreshes would do; here it is generous). */
        const val GONE_SETTLE_MS = 200L
    }
}

private suspend fun nextFrame() {
    suspendCancellableCoroutine { cont -> Choreographer.getInstance().postFrameCallback { if (cont.isActive) cont.resume(Unit) } }
}

/**
 * Several windows just hidden by [OverlayWindow.setVisible] ([OverlayWindow.settling]): wait until they are really off screen: the refresh layout after hiding sets the window invisible,
 * then wait [OverlayWindow.GONE_FRAMES] refreshes for the compositor to swap in. Wait for all together, not one by one; do not wait if all were hidden long ago (or are showing, handled by [OverlayWindow.hiddenWhile]).
 */
suspend fun awaitOverlaysGone(windows: List<OverlayWindow?>) {
    if (windows.none { it?.settling == true }) return
    repeat(OverlayWindow.GONE_FRAMES + 1) { nextFrame() }
}

/**
 * Root of an overlay window containing Compose content. Receives presses outside the window ([onOutside]); when draggable ([drag]), a finger pressed in the handle ([handle], or the whole window if none),
 * moving past the touch threshold intercepts this touch sequence and buttons inside receive a cancel. Dragging uses screen coordinates.
 * When long-pressable ([hold]), pressing starts the timer; staying still for the full duration intercepts the sequence to [hold] (tap and drag no longer count).
 */
internal class OverlayFrame(context: Context) : FrameLayout(context) {
    var onOutside: (() -> Unit)? = null
    var onResize: (() -> Unit)? = null
    var onBack: (() -> Unit)? = null
    var onTouch: ((MotionEvent) -> Unit)? = null
    var drag: OverlayDrag? = null
    var handle: Rect? = null
    private var hold: OverlayHold? = null
    private var holdMs = 400L
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val gesture = HoldGesture(slop.toFloat())
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var tracking = false
    private var dragging = false
    private var holding = false
    /** The cancel we send ourselves to the inner content when a long press starts: when it passes through [track] it is not treated as a system cancel. */
    private var ownCancel = false
    private val holdTimer = Runnable(::holdReached)
    /** Long-press timing uses the main-thread Handler, not View.postDelayed: the latter waits until the window is attached before running. */
    private val timer = Handler(Looper.getMainLooper())

    init {
        addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) onResize?.invoke()
        }
    }

    /**
     * Swap the long-press receiver ([hold] null means no longer long-pressable). Installing the same receiver again (installed on every redraw) changes nothing;
     * when swapped or removed, notify the old receiver to cancel the ongoing long press first, and the subsequent lift of this sequence goes to nobody - otherwise the old receiver would wait forever for closure.
     */
    fun setHold(hold: OverlayHold?, holdMs: Long) {
        this.holdMs = holdMs
        if (hold === this.hold) return
        val old = this.hold
        this.hold = hold
        timer.removeCallbacks(holdTimer)
        if (holding) {
            holding = false
            tracking = false
            old?.cancel()
        }
    }

    fun release() {
        timer.removeCallbacks(holdTimer)
        hold = null
        holding = false
        drag = null
        handle = null
        onResize = null
        onOutside = null
        onBack = null
        onTouch = null
        tracking = false
        dragging = false
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            val outside = onOutside ?: return false
            outside()
            return true
        }
        if (e.actionMasked == MotionEvent.ACTION_DOWN) onTouch?.invoke(e)
        return super.dispatchTouchEvent(e)
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val back = onBack
        if (back != null && e.keyCode == KeyEvent.KEYCODE_BACK) {
            if (e.action == KeyEvent.ACTION_UP && !e.isCanceled) back()
            return true
        }
        return super.dispatchKeyEvent(e)
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean = track(e) && (dragging || holding)

    /** Dragging also works when pressed on an empty area of the content. */
    @SuppressLint("ClickableViewAccessibility") // Dragging only repositions; for screen readers use "move to other side" on the capsule
    override fun onTouchEvent(e: MotionEvent): Boolean = track(e)

    /** Follow this touch sequence; returning true means continuing to receive it (when draggable or long-pressable). */
    private fun track(e: MotionEvent): Boolean {
        if (ownCancel) return true
        val d = drag
        val h = hold
        if (d == null && h == null) {
            timer.removeCallbacks(holdTimer)
            tracking = false
            dragging = false
            holding = false
            return false
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX
                downY = e.rawY
                lastX = e.rawX
                lastY = e.rawY
                tracking = handle?.contains(e.x.toInt(), e.y.toInt()) ?: true
                dragging = false
                holding = false
                gesture.down()
                timer.removeCallbacks(holdTimer)
                if (tracking && h != null) timer.postDelayed(holdTimer, holdMs)
            }
            MotionEvent.ACTION_MOVE -> if (tracking) {
                lastX = e.rawX
                lastY = e.rawY
                val dx = e.rawX - downX
                val dy = e.rawY - downY
                if (holding) {
                    hold?.move(e.rawX, e.rawY)
                } else if (gesture.move(hypot(dx, dy)) == HoldGesture.Kind.Drag) {
                    timer.removeCallbacks(holdTimer)
                    if (d != null) {
                        if (!dragging) {
                            dragging = true
                            d.start()
                        }
                        d.move(dx, dy)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                timer.removeCallbacks(holdTimer)
                val up = e.actionMasked == MotionEvent.ACTION_UP
                if (holding) {
                    if (up) hold?.end(e.rawX, e.rawY) else hold?.cancel()
                } else if (dragging) d?.end(e.rawX - downX, e.rawY - downY)
                tracking = false
                dragging = false
                holding = false
            }
        }
        return tracking
    }

    /** Held still until the deadline: it became a long press. The button being pressed inside immediately receives a cancel (without waiting for the next touch event); tap and double-tap no longer count. */
    private fun holdReached() {
        val h = hold ?: return
        if (!tracking || dragging || gesture.timeout() != HoldGesture.Kind.Hold) return
        holding = true
        if (h.haptic) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        ownCancel = true
        try {
            super.dispatchTouchEvent(cancel)
        } finally {
            ownCancel = false
            cancel.recycle()
        }
        h.start(lastX, lastY)
    }
}

private fun WindowManager.LayoutParams.place(p: OverlayPlacement) {
    gravity = p.gravity
    x = p.x
    y = p.y
}

/** Compose outside an Activity needs its own host for lifecycle, state saving, and ViewModel; it enters RESUMED when the window is added and is destroyed when removed. */
internal class OverlayOwners : SavedStateRegistryOwner, ViewModelStoreOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
    override val viewModelStore = ViewModelStore()

    fun start() {
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun destroy() {
        if (registry.currentState == Lifecycle.State.DESTROYED) return
        // Even one never started (failed before adding the window) must first enter CREATED before being destroyed
        if (registry.currentState == Lifecycle.State.INITIALIZED) registry.currentState = Lifecycle.State.CREATED
        registry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
    }
}
