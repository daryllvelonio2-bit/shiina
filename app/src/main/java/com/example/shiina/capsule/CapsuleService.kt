package com.example.shiina.capsule

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner as LifecycleComposeOwner
import com.example.shiina.settings.DeviceAccess
import com.example.shiina.ui.theme.ShiinaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * P171 floating capsule overlay service (host registers it later).
 *
 * Host wiring required (do NOT add here — manifest is host-owned):
 * ```xml
 * <service android:name=".capsule.CapsuleService"
 *          android:exported="false" />
 * ```
 * plus the already-declared `SYSTEM_ALERT_WINDOW` permission. This is a
 * plain started service, NOT a foreground service: the window itself is
 * the visible surface, `startForeground` would demand a user-visible
 * notification + FOREGROUND_SERVICE permission the capsule does not want,
 * and Android 14+ types foreground services by use-case this capsule has
 * none of. Consequence, honestly: the system may kill the process while
 * the app is backgrounded; the host restarts the service when Shiina
 * returns (START_STICKY below only covers process-death restart, and
 * overlay permission is re-checked on every start).
 *
 * The service reads ONLY CapsuleStateHolder. It launches no activities:
 * slot/chat/handoff taps dispatch through holder callbacks, and OPEN_SHIINA
 * / handoff reach MainActivity only via the host-registered onOpenApp.
 * Voice is text-only here: the service publishes no CapsuleVoiceCallbacks
 * (creating a VoiceInputController in a service, with no permission
 * surface, was considered and rejected). CapsuleChatCard's voice param
 * therefore stays null in the overlay; a host that wants capsule voice
 * must host the card in-activity instead (see host report).
 *
 * Overlay hosts class: a minimal LifecycleRegistry + SavedStateRegistry
 * owner so ComposeView works outside an Activity, installed via
 * ViewTree*Owner before setContent and driven to RESUMED while attached.
 */
class CapsuleService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var windowManager: WindowManager? = null
    private var composeView: ComposeView? = null
    private var params: WindowManager.LayoutParams? = null
    private var owner: CapsuleOverlayOwner? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!DeviceAccess.overlayGranted(this)) {
            // Honest refusal: no window, no fake "running" state.
            Log.w(TAG, "CapsuleService refused: overlay permission missing (Settings.canDrawOverlays=false).")
            CapsuleStateHolder.publishNote("Display over other apps is off — capsule not shown.")
            CapsuleStateHolder.publishVisualState(CapsuleVisualState.Closed)
            stopSelf()
            return START_NOT_STICKY
        }
        if (composeView == null) {
            runCatching { attachOverlay() }
                .onFailure { e ->
                    Log.e(TAG, "Capsule overlay failed to attach", e)
                    CapsuleStateHolder.publishNote("Capsule could not be shown: ${e.message ?: e.javaClass.simpleName}")
                    stopSelf()
                    return START_NOT_STICKY
                }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        detachOverlay()
        scope.cancel()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Re-snap into the new bounds; rotation must not strand the capsule off-screen.
        val wm = windowManager ?: return
        val p = params ?: return
        val view = composeView ?: return
        val metrics = resources.displayMetrics
        p.x = p.x.coerceIn(0, (metrics.widthPixels - p.width).coerceAtLeast(0))
        p.y = p.y.coerceIn(0, (metrics.heightPixels - p.height).coerceAtLeast(0))
        runCatching { wm.updateViewLayout(view, p) }
    }

    private fun attachOverlay() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm
        val metrics = resources.displayMetrics
        val startX = (metrics.widthPixels * 0.7f).toInt()
        val startY = (metrics.heightPixels * 0.45f).toInt()

        val overlayOwner = CapsuleOverlayOwner().also { it.onStart() }
        owner = overlayOwner

        val view = ComposeView(this).apply {
            // DisposeCompositionOnDetachedFromWindow: leaving the window tears
            // composition down; while detached we also drop the lifecycle.
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            // Manual owner wiring: the androidx.lifecycle ViewTree*Owner helpers
            // are not on this module's compile classpath, so provide owners via
            // CompositionLocals inside setContent instead.
            setContent {
                androidx.compose.runtime.CompositionLocalProvider(
                    LocalLifecycleOwner provides overlayOwner,
                    LifecycleComposeOwner provides overlayOwner,
                ) {
                val state by CapsuleStateHolder.visualState.collectAsState()
                val chipLabel by CapsuleStateHolder.chipLabel.collectAsState()
                var arcOpen by remember { mutableStateOf(false) }
                var cardOpen by remember { mutableStateOf(false) }
                // Window geometry lives in plain state vars mirrored into
                // params by the drag callbacks below (updateViewLayout).
                var winX by remember { mutableIntStateOf(startX) }
                var winY by remember { mutableIntStateOf(startY) }
                var accumulatedDx by remember { mutableFloatStateOf(0f) }
                var accumulatedDy by remember { mutableFloatStateOf(0f) }
                var collapsed by remember { mutableStateOf(false) }

                ShiinaTheme {
                    if (cardOpen) {
                        // Text-only in the overlay: service owns no voice
                        // controller / RECORD_AUDIO surface (see class doc).
                        CapsuleChatCard(
                            voice = null,
                            onClose = {
                                cardOpen = false
                                collapsed = false
                                cycleResize(SurfaceBranch.Compact)
                            },
                        )
                    } else {
                        CapsuleContent(
                        state = state,
                        chipLabel = chipLabel,
                        collapsed = collapsed,
                        showArc = arcOpen && !collapsed,
                        onTap = {
                            when {
                                collapsed -> collapsed = false
                                cardOpen -> {
                                    cardOpen = false
                                    cycleResize(SurfaceBranch.Compact)
                                }
                                state is CapsuleVisualState.NeedsYou -> {
                                    // NeedsYou tap opens the card (P175 prompt),
                                    // it does not silently hand off to the app.
                                    arcOpen = false
                                    cardOpen = true
                                    cycleResize(SurfaceBranch.Card)
                                }
                                arcOpen -> {
                                    arcOpen = false
                                    cycleResize(SurfaceBranch.Compact)
                                }
                                else -> {
                                    arcOpen = true
                                    cycleResize(SurfaceBranch.Arc)
                                }
                            }
                        },
                        onDrag = { dx, dy ->
                            accumulatedDx += dx
                            accumulatedDy += dy
                            winX += dx.toInt()
                            winY += dy.toInt()
                            moveWindow(winX, winY)
                        },
                        onDragEnd = {
                            if (accumulatedDx != 0f || accumulatedDy != 0f) {
                                val metricsNow = resources.displayMetrics
                                val nearLeft = winX <= EDGE_SNAP_PX
                                val nearRight = winX >= metricsNow.widthPixels - currentWidthPx() - EDGE_SNAP_PX
                                if (nearLeft || nearRight) {
                                    // Edge snap: collapse to half-circle/dot at the edge.
                                    collapsed = true
                                    arcOpen = false
                                    cardOpen = false
                                    val snappedX = if (nearLeft) 0 else metricsNow.widthPixels - currentWidthPx()
                                    winX = snappedX
                                    moveWindow(winX, winY)
                                    cycleResize(SurfaceBranch.Compact)
                                } else {
                                    arcOpen = false
                                    cardOpen = false
                                    cycleResize(SurfaceBranch.Compact)
                                }
                            }
                            accumulatedDx = 0f
                            accumulatedDy = 0f
                        },
                        onSlotAction = { slotId ->
                            if (slotId == CapsuleShortcutsPrefs.SLOT_HIDE) {
                                collapsed = true
                                arcOpen = false
                                cardOpen = false
                                cycleResize(SurfaceBranch.Compact)
                                CapsuleStateHolder.publishVisualState(CapsuleVisualState.Dot)
                            } else {
                                arcOpen = false
                                CapsuleStateHolder.fireSlotAction(slotId)
                                cardOpen = slotId == CapsuleShortcutsPrefs.SLOT_NEW_CHAT
                                cycleResize(if (cardOpen) SurfaceBranch.Card else SurfaceBranch.Compact)
                            }
                        },
                        onCloseArc = {
                            arcOpen = false
                            cycleResize(SurfaceBranch.Compact)
                        },
                        modifier = Modifier,
                        )
                    }
                }
                }
            }
        }
        // Closed removes the window (holder-driven): collect once here, not
        // inside setContent where recomposition would re-launch duplicates.
        scope.launch {
            CapsuleStateHolder.visualState.collect { visual ->
                if (visual is CapsuleVisualState.Closed && composeView != null) {
                    detachOverlay()
                    stopSelf()
                }
            }
        }
        composeView = view

        val layoutParams = WindowManager.LayoutParams(
            (110 * metrics.density).toInt().coerceAtLeast(1),
            (80 * metrics.density).toInt().coerceAtLeast(1),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX.coerceIn(0, (metrics.widthPixels - width).coerceAtLeast(0))
            y = startY.coerceIn(0, (metrics.heightPixels - height).coerceAtLeast(0))
        }
        params = layoutParams
        wm.addView(view, layoutParams)
        overlayOwner.onResume()
    }

    private fun detachOverlay() {
        val view = composeView ?: return
        runCatching { windowManager?.removeViewImmediate(view) }
        composeView = null
        params = null
        owner?.onDestroy()
        owner = null
    }

    /** Move the overlay window (dragging); clamped to the screen in [moveWindow]. */
    private fun moveWindow(newX: Int, newY: Int) {
        val wm = windowManager ?: return
        val p = params ?: return
        val view = composeView ?: return
        val metrics = resources.displayMetrics
        p.x = newX.coerceIn(0, (metrics.widthPixels - p.width).coerceAtLeast(0))
        p.y = newY.coerceIn(0, (metrics.heightPixels - p.height).coerceAtLeast(0))
        runCatching { wm.updateViewLayout(view, p) }
    }

    /**
     * Window size for the current surface branch ([it] is the branch):
     * true = card (92% width, tall, focusable so its text fields take the
     * keyboard), false = capsule (compact pill; tap-outside reaches the
     * app), null = arc fan (90% width so slot taps land inside it).
     * Capsule-local branches pass their Compose state as parameters so
     * this stays out of the composition.
     */
    private fun cycleResize(it: SurfaceBranch) {
        val wm = windowManager ?: return
        val p = params ?: return
        val view = composeView ?: return
        val metrics = resources.displayMetrics
        fun dp(v: Int): Int = (v * metrics.density).toInt()
        when (it) {
            SurfaceBranch.Card -> {
                p.width = (metrics.widthPixels * 0.92f).toInt().coerceAtLeast(dp(220))
                // Card content (thread + optional NeedsYou block + input +
                // actions) needs real height; fraction of screen, not a
                // fixed clip-prone dp value.
                p.height = (metrics.heightPixels * 0.62f).toInt().coerceAtLeast(dp(280))
                p.flags = p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                p.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            }
            SurfaceBranch.Arc -> {
                p.width = (metrics.widthPixels * 0.9f).toInt().coerceAtLeast(dp(220))
                p.height = dp(220)
                p.flags = p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL.inv()
                p.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            }
            SurfaceBranch.Compact -> {
                p.width = dp(110)
                p.height = dp(80)
                p.flags = p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL.inv()
                p.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            }
        }
        p.x = p.x.coerceIn(0, (metrics.widthPixels - p.width).coerceAtLeast(0))
        p.y = p.y.coerceIn(0, (metrics.heightPixels - p.height).coerceAtLeast(0))
        runCatching { wm.updateViewLayout(view, p) }
    }

    private fun currentWidthPx(): Int = params?.width ?: dpFallback()

    private fun dpFallback(): Int = (110 * resources.displayMetrics.density).toInt()

    /** Surface branch for [cycleResize]; named so call sites read as intent. */
    private enum class SurfaceBranch { Card, Arc, Compact }

    internal class CapsuleOverlayOwner : androidx.savedstate.SavedStateRegistryOwner,
        androidx.lifecycle.ViewModelStoreOwner {
        private val registry = LifecycleRegistry(this)
        private val savedStateController = SavedStateRegistryController.create(this)
        private val store = androidx.lifecycle.ViewModelStore()

        override val lifecycle: LifecycleRegistry get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry
        override val viewModelStore: androidx.lifecycle.ViewModelStore get() = store

        init {
            savedStateController.performRestore(null)
        }

        fun onStart() { registry.handleLifecycleEvent(Lifecycle.Event.ON_START) }
        fun onResume() { registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME) }
        fun onDestroy() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            store.clear()
        }
    }

    companion object {
        private const val TAG = "CapsuleService"
        private const val EDGE_SNAP_PX = 48
    }
}
