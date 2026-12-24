package com.example.shiina.cap.phone.vdisplay

import com.example.shiina.diagnostics.DiagLog

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import com.example.shiina.MainActivity
import com.example.shiina.core.run.takeoverPoint
import com.example.shiina.core.run.takeoverStroke
import com.example.shiina.diagnostics.AgentScreenLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Floating, hardware-composited window for Shiina's virtual display so video
 * and apps stay silky smooth outside the app while Shiina is in the background.
 *
 * Uses a [TextureView] whose [Surface] is handed straight to
 * [VirtualDisplayHost.attachPreviewSurface] via `resizeDisplay`, so frames flow
 * directly through SurfaceFlinger/GPU with zero CPU copy or PNG round-trip.
 *
 * Controls are kept minimal: only a single transparent 3-dot icon button opens
 * a dropdown with Back, Home, Resize, Minimize, Open Shiina, and Close.
 */
object FloatingAgentScreen {
    private const val TAG = "FloatingAgentScreen"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _showing = MutableStateFlow(false)
    val showing: StateFlow<Boolean> = _showing.asStateFlow()

    private var windowManager: WindowManager? = null
    private var rootView: FrameLayout? = null
    private var textureView: TextureView? = null
    private var menuButton: ImageButton? = null
    private var pillLabel: TextView? = null
    private var params: WindowManager.LayoutParams? = null
    private var activeSurface: Surface? = null
    private var appContext: Context? = null
    private var minimized = false
    private var sizeStep = 1 // 0 = small, 1 = medium, 2 = large

    private var savedWidth = 0
    private var savedHeight = 0

    /** True when the app holds overlay permission to float outside Shiina. */
    fun canDraw(context: Context): Boolean = Settings.canDrawOverlays(context)

    /** Show the floating agent screen over other apps. Returns false if overlay permission is missing. */
    @SuppressLint("ClickableViewAccessibility")
    fun show(context: Context): Boolean {
        val app = context.applicationContext
        if (!canDraw(app)) {
            AgentScreenLog.record("floating_denied", "SYSTEM_ALERT_WINDOW not granted")
            return false
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { show(app) }
            return true
        }
        if (rootView != null) {
            setMinimized(false)
            return true
        }

        val host = VirtualDisplayHost.of(app)
        appContext = app
        val wm = app.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        windowManager = wm

        val density = app.resources.displayMetrics.density
        val dm = app.resources.displayMetrics
        val aspect = host.height.toFloat() / host.width.toFloat()
        val initialW = sizeWidthPx(dm.widthPixels, sizeStep)
        val initialH = (initialW * aspect).roundToInt().coerceAtMost((dm.heightPixels * 0.72f).roundToInt())
        savedWidth = initialW
        savedHeight = initialH

        val lp = WindowManager.LayoutParams(
            initialW,
            initialH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            android.graphics.PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (dm.widthPixels - initialW - (12 * density).roundToInt()).coerceAtLeast(0)
            y = (dm.heightPixels * 0.14f).roundToInt()
        }
        params = lp

        val container = FrameLayout(app).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 16f * density
                setColor(Color.BLACK)
            }
            clipToOutline = true
            elevation = 10f * density
        }

        val tv = TextureView(app).apply {
            isOpaque = true
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                    st.setDefaultBufferSize(host.width, host.height)
                    val s = Surface(st)
                    activeSurface = s
                    scope.launch {
                        val ensured = host.ensureDisplay()
                        if (ensured != null) {
                            host.attachPreviewSurface(s) { captureTexturePng() }
                        }
                    }
                }

                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                    st.setDefaultBufferSize(host.width, host.height)
                }

                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    val s = activeSurface
                    activeSurface = null
                    scope.launch {
                        host.detachPreviewSurface()
                        runCatching { s?.release() }
                    }
                    return true
                }

                override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
            }
        }
        textureView = tv
        container.addView(tv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        // Compact pill label shown only when minimized.
        val pill = TextView(app).apply {
            text = "Shiina"
            setTextColor(Color.WHITE)
            textSize = 12f
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding((10 * density).roundToInt(), (6 * density).roundToInt(), (10 * density).roundToInt(), (6 * density).roundToInt())
        }
        pillLabel = pill
        container.addView(pill, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        // Single icon-only 3-dot button (no background fill).
        val moreBtn = ImageButton(app).apply {
            background = null
            setImageResource(android.R.drawable.ic_menu_more)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setColorFilter(Color.WHITE)
            contentDescription = "Agent screen menu"
            val pad = (6 * density).roundToInt()
            setPadding(pad, pad, pad, pad)
            setOnClickListener { anchor -> showMenu(anchor, host) }
        }
        menuButton = moreBtn
        val btnSize = (36 * density).roundToInt()
        container.addView(
            moreBtn,
            FrameLayout.LayoutParams(btnSize, btnSize, Gravity.TOP or Gravity.END).apply {
                val m = (4 * density).roundToInt()
                setMargins(m, m, m, m)
            },
        )

        // Drag to move; tap to forward to the virtual display (or expand when minimized).
        // IMP-181 takeover gestures on the pop-out: quick tap forwards a tap,
        // a held press past the long-press threshold forwards host.press, and
        // a drag that stays inside the window forwards one stroke instead of
        // moving the window. Window move is only for drags anchored on the
        // pill/menu chrome (a drag starting in the video area never moves it).
        val touchSlop = ViewConfiguration.get(app).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var downX = 0f
        var downY = 0f
        var downAtMs = 0L
        var startX = 0
        var startY = 0
        var dragging = false
        var gestureDrag = false
        var longPressed = false
        var longPressTimer: Runnable? = null
        val dragPoints = mutableListOf<Pair<Float, Float>>()
        container.setOnTouchListener { v, ev ->
            val currentParams = params ?: return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    downX = ev.x
                    downY = ev.y
                    downAtMs = ev.eventTime
                    startX = currentParams.x
                    startY = currentParams.y
                    dragging = false
                    gestureDrag = false
                    longPressed = false
                    dragPoints.clear()
                    // A purely static hold fires no MOVE, so arm a timer:
                    // past the threshold with no movement, this counts as a
                    // long-press. Movement past slop cancels it below.
                    longPressTimer?.let { mainHandler.removeCallbacks(it) }
                    val timer = Runnable {
                        if (!dragging && !gestureDrag && !minimized) longPressed = true
                    }
                    longPressTimer = timer
                    if (!minimized) mainHandler.postDelayed(timer, LONG_PRESS_MS)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    val heldMs = ev.eventTime - downAtMs
                    if (!dragging && !gestureDrag && heldMs >= LONG_PRESS_MS && hypot(dx, dy) <= touchSlop) {
                        longPressed = true
                    }
                    if (!dragging && !gestureDrag && hypot(dx, dy) > touchSlop) {
                        longPressTimer?.let { mainHandler.removeCallbacks(it) }
                        // Past slop quickly = a stroke inside the video; past
                        // the pill area = window move. Video covers the whole
                        // container, so only touches in the top strip move it.
                        val inTopStrip = downY < (36 * density)
                        if (inTopStrip && !longPressed) {
                            dragging = true
                        } else {
                            gestureDrag = true
                            dragPoints.clear()
                        }
                    }
                    if (dragging) {
                        currentParams.x = (startX + dx).roundToInt()
                        currentParams.y = (startY + dy).roundToInt()
                        clampInsideScreen(currentParams)
                        runCatching { wm.updateViewLayout(v, currentParams) }
                    }
                    if (gestureDrag && v.width > 0 && v.height > 0) {
                        // Keep view-space points; scaling happens once, at
                        // stroke build time in ACTION_UP. Cap drops the
                        // newest tail, never the down point at index 0.
                        if (dragPoints.size < 64) dragPoints += ev.x to ev.y
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    longPressTimer?.let { mainHandler.removeCallbacks(it) }
                    if (!dragging) {
                        if (minimized) {
                            setMinimized(false)
                        } else if (v.width > 0 && v.height > 0 && abs(ev.x) <= v.width && abs(ev.y) <= v.height) {
                            val (tx, ty) = takeoverPoint(
                                ev.x, ev.y, v.width.toFloat(), v.height.toFloat(), host.width, host.height,
                            )
                            // IMP-181: one drag = one stroke through the
                            // captured view-space path (down point first).
                            val stroke = takeoverStroke(
                                listOf(downX to downY) + dragPoints.toList(),
                                previewWidth = v.width.toFloat(), previewHeight = v.height.toFloat(),
                                inputWidth = host.width, inputHeight = host.height,
                            )
                            dragPoints.clear()
                            when {
                                longPressed -> scope.launch { host.press(tx, ty, 600L) }
                                gestureDrag && stroke.first.isNotEmpty() ->
                                    scope.launch { host.stroke(stroke.first, stroke.second, stroke.third) }
                                else -> scope.launch { host.tap(tx, ty) }
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    longPressTimer?.let { mainHandler.removeCallbacks(it) }
                    dragPoints.clear()
                    dragging = false
                    gestureDrag = false
                    longPressed = false
                    true
                }
                else -> false
            }
        }

        return try {
            wm.addView(container, lp)
            rootView = container
            minimized = false
            host.attachViewer()
            _showing.value = true
            AgentScreenLog.record("floating_open", "${initialW}x${initialH}")
            true
        } catch (t: Throwable) {
            DiagLog.error(TAG, "failed to add floating agent screen", t)
            cleanupRefs()
            false
        }
    }

    /** Dismiss the floating agent screen and return the virtual display to ImageReader mode. */
    fun hide() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { hide() }
            return
        }
        val app = appContext
        val view = rootView ?: return
        val wm = windowManager
        runCatching { wm?.removeViewImmediate(view) }
        val s = activeSurface
        activeSurface = null
        cleanupRefs()
        _showing.value = false
        if (app != null) {
            val host = VirtualDisplayHost.of(app)
            host.detachViewer()
            scope.launch {
                host.detachPreviewSurface()
                runCatching { s?.release() }
            }
        } else {
            runCatching { s?.release() }
        }
        AgentScreenLog.record("floating_close", "dismissed")
    }

    private fun showMenu(anchor: View, host: VirtualDisplayHost) {
        val ctx = appContext ?: return
        val popup = PopupMenu(ctx, anchor)
        val menu = popup.menu
        menu.add(0, ID_BACK, 0, "Back")
        menu.add(0, ID_ENTER, 1, "Enter")
        menu.add(0, ID_DELETE, 2, "Delete")
        menu.add(0, ID_HOME, 3, "Home")
        menu.add(0, ID_RESIZE, 4, if (sizeStep == 2) "Smaller" else "Larger")
        menu.add(0, ID_MINIMIZE, 5, if (minimized) "Restore" else "Minimize")
        menu.add(0, ID_OPEN_APP, 6, "Open Shiina")
        menu.add(0, ID_CLOSE, 7, "Close")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                ID_BACK -> scope.launch { host.key(KeyEvent.KEYCODE_BACK) }
                // IMP-181: Enter/Delete keys type into the focused field on
                // the virtual display while the pop-out is over another app.
                ID_ENTER -> scope.launch { host.key(KeyEvent.KEYCODE_ENTER) }
                ID_DELETE -> scope.launch { host.key(KeyEvent.KEYCODE_DEL) }
                ID_HOME -> scope.launch { host.home() }
                ID_RESIZE -> cycleSize(host)
                ID_MINIMIZE -> setMinimized(!minimized)
                ID_OPEN_APP -> openMainApp(ctx)
                ID_CLOSE -> hide()
            }
            true
        }
        popup.show()
    }

    private fun cycleSize(host: VirtualDisplayHost) {
        val app = appContext ?: return
        val wm = windowManager ?: return
        val v = rootView ?: return
        val lp = params ?: return
        sizeStep = (sizeStep + 1) % 3
        val dm = app.resources.displayMetrics
        val aspect = host.height.toFloat() / host.width.toFloat()
        val w = sizeWidthPx(dm.widthPixels, sizeStep)
        val h = (w * aspect).roundToInt().coerceAtMost((dm.heightPixels * 0.78f).roundToInt())
        savedWidth = w
        savedHeight = h
        if (!minimized) {
            lp.width = w
            lp.height = h
            clampInsideScreen(lp)
            runCatching { wm.updateViewLayout(v, lp) }
        }
    }

    private fun setMinimized(collapse: Boolean) {
        val app = appContext ?: return
        val wm = windowManager ?: return
        val v = rootView ?: return
        val lp = params ?: return
        val density = app.resources.displayMetrics.density
        minimized = collapse
        if (collapse) {
            textureView?.visibility = View.INVISIBLE
            menuButton?.visibility = View.GONE
            pillLabel?.visibility = View.VISIBLE
            lp.width = (86 * density).roundToInt()
            lp.height = (36 * density).roundToInt()
        } else {
            pillLabel?.visibility = View.GONE
            textureView?.visibility = View.VISIBLE
            menuButton?.visibility = View.VISIBLE
            lp.width = savedWidth
            lp.height = savedHeight
        }
        clampInsideScreen(lp)
        runCatching { wm.updateViewLayout(v, lp) }
    }

    private fun openMainApp(ctx: Context) {
        val intent = Intent(ctx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
        runCatching { ctx.startActivity(intent) }
    }

    private fun clampInsideScreen(lp: WindowManager.LayoutParams) {
        val dm = appContext?.resources?.displayMetrics ?: return
        val maxX = (dm.widthPixels - lp.width).coerceAtLeast(0)
        val maxY = (dm.heightPixels - lp.height).coerceAtLeast(0)
        lp.x = lp.x.coerceIn(0, maxX)
        lp.y = lp.y.coerceIn(0, maxY)
    }

    private fun sizeWidthPx(screenWidth: Int, step: Int): Int = when (step) {
        0 -> (screenWidth * 0.40f).roundToInt()
        2 -> (screenWidth * 0.72f).roundToInt()
        else -> (screenWidth * 0.56f).roundToInt()
    }

    /** On-demand PNG snapshot straight from the live TextureView for agent vision reads. */
    private fun captureTexturePng(): ByteArray? {
        val tv = textureView ?: return null
        if (!tv.isAvailable) return null
        val bmp = try {
            tv.bitmap
        } catch (t: Throwable) {
            null
        } ?: return null
        return try {
            val out = ByteArrayOutputStream(256 * 1024)
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        } catch (t: Throwable) {
            null
        } finally {
            bmp.recycle()
        }
    }

    private fun cleanupRefs() {
        rootView = null
        textureView = null
        menuButton = null
        pillLabel = null
        params = null
        windowManager = null
        minimized = false
    }

    private const val ID_BACK = 1
    private const val ID_HOME = 2
    private const val ID_RESIZE = 3
    private const val ID_MINIMIZE = 4
    private const val ID_OPEN_APP = 5
    private const val ID_CLOSE = 6
    private const val ID_ENTER = 7
    private const val ID_DELETE = 8
    private const val LONG_PRESS_MS = 600L
}
