package com.example.shiina.capsule

import com.example.shiina.diagnostics.DiagLog

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.Choreographer
import android.view.Gravity
import android.view.View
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
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner as LifecycleComposeOwner
import com.example.shiina.capsule.region.RegionCaptureOverlay
import com.example.shiina.capsule.region.RegionDelivery
import com.example.shiina.capsule.region.RegionEdit
import com.example.shiina.capsule.region.RegionSession
import com.example.shiina.capsule.region.regionDelivery
import com.example.shiina.settings.DeviceAccess
import com.example.shiina.ui.theme.ShiinaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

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
 * Voice (STT selection routing): when RECORD_AUDIO is already granted the
 * service builds [capsuleVoiceCallbacks] routed to the holder's send action
 * ([CapsuleStateHolder.fireSend]); without the grant the card stays
 * text-only — the service owns no permission-request surface, so it never
 * asks. The composer/capsule both resolve the persisted speech-input
 * choice (system/pack/vendor/off) via `VoiceSource`.
 *
 * Capsule follow-ups (P177–P180):
 * - P180 pinch/size resize IMPLEMENTED here: [cardScale] is service-owned
 *   state, persisted via CapsuleShortcutsPrefs, and applied by
 *   [cycleResize] to the Card branch. The card's pinch gesture and
 *   Smaller/Larger/Reset-size controls call back into [updateCardScale];
 *   they render only when this host supplies those callbacks, so no
 *   other host can fake a resize the window would ignore.
 * - P177 RegionCaptureOverlay IMPLEMENTED (capsule-local wiring up to
 *   the capture seam): Shiina's `capsule/region/` module is ported to
 *   `capsule/region/` (RegionCaptureOverlay, RegionEdit, RegionGeometry,
 *   RegionBitmap, RegionRedaction, RegionSession, PressOrHold) and its
 *   delivery logic to `capsule/RegionCapture.kt` (shot mapping,
 *   mostly-black secure check, stage-to-file). This service collects
 *   [CapsuleStateHolder.captureRequests], hides its window (INVISIBLE, after a short settle delay),
 *   invokes the host capture callback, restores, then shows the frozen
 *   frame full-screen; confirm renders crop+marks to the pending-image
 *   slot, cancel/rotate restores the previous slot — nothing auto-sends.
 *   Host seam WIRED (verified 2026-12-16): ShiinaApp registers
 *   `onCaptureScreen` in its `CapsuleActions(...)` (ShiinaApp.kt:431-441),
 *   mapping `ScreenAccessibility.instance.value?.takeMainScreenshot()` (API 30+;
 *   NO MediaProjection consent flow exists or is needed — Shiina's path is
 *   the same a11y screenshot; null only when the a11y service is down, which
 *   maps to `CapsuleCaptureShot.Failed(-1)`). When no host registers the
 *   callback it stays null, requests note "not wired yet", and no bitmap is
 *   ever faked.
 *   Also not ported: Shiina's a11y-tree/OCR span text (`RegionText.apply`
 *   exists in capsule/region/RegionRedaction.kt but Shiina has no OCR
 *   reader to feed it; a host supplying spans can compute lines there).
 * - P178 "Ask about this screen" IMPLEMENTED end to end: the full-screen
 *   kind stages the shot straight to the pending slot (no editor) via the
 *   callback above, and sending is WIRED (verified 2026-12-16): ShiinaApp
 *   registers `CapsuleActions.onSendImage` (ShiinaApp.kt:443-452), which
 *   drives the chat-side `ChatState.attachImageFile(path)` (chat/ChatModels.kt,
 *   attaches a staged capture JPEG through the AttachmentPicker path under
 *   the 9-file/200 MiB caps), fills the capsule text as the draft, sends
 *   and pops to chat; a refused attach keeps the image held with an honest
 *   note ("Could not attach the captured image — nothing sent."). With no
 *   host registered the send tap still notes "not wired yet" and holds the
 *   image — never a fake send.
 * - P179 Quick Settings tile IMPLEMENTED: `CapsuleTileService`
 *   (`capsule/CapsuleTileService.kt`) flips the same persisted switch
 *   Floating capsule settings uses (CapsuleShortcutsPrefs) and drives
 *   CapsuleStateHolder.fireSetEnabled / this service directly on the
 *   cold-process path; the manifest declares it with
 *   BIND_QUICK_SETTINGS_TILE + the QS_TILE intent-filter (label from
 *   `capsule_tile_label`). Device feel (tile listing/opt-in) unverified
 *   pending the build/device pass.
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

    /**
     * Expanded-card window scale (P180), service-owned so pinch/buttons in
     * the card resize the real window via [updateCardScale]. Loaded from
     * CapsuleShortcutsPrefs on attach; clamped there and here.
     */
    private var cardScale by mutableStateOf(CapsuleShortcutsPrefs.DEFAULT_CARD_SCALE)

    /** Voice callbacks, built only when RECORD_AUDIO is already
     * granted; routed through VoiceSource (system/pack/vendor).
     * Without the grant the card stays text-only. */
    private val voiceCallbacks: com.example.shiina.voice.CapsuleVoiceCallbacks? by lazy {
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) null
        else com.example.shiina.voice.capsuleVoiceCallbacks(
            this,
            onSend = { CapsuleStateHolder.fireSend(it) },
            onEdit = { CapsuleStateHolder.publishNote(it) },
        )
    }

    // P177/P178 region capture (see class KDoc): the frozen frame bitmap
    // the overlay renders, session bookkeeping so detach/hide ends an
    // in-flight capture, and the continuation the overlay completes.
    private val regionSession = RegionSession()
    private var capturing = false
    private var regionBitmap by mutableStateOf<Bitmap?>(null)
    private var regionInsetTopPx = 0
    private var regionInsetBottomPx = 0
    private var regionResumeCard = false
    private var regionFinish: ((RegionEdit?) -> Unit)? = null

    // IMP-016: drag position pending one vsync. onDrag only records the
    // newest target here (no Compose state write, no IPC); a single
    // Choreographer frame callback applies it via moveWindow, so a fast
    // drag issues at most one updateViewLayout per vsync instead of one
    // per pointer event. Cleared on detach and on drag end is flushed
    // synchronously (see flushPendingDrag in the drag callbacks).
    private var pendingDragX: Int? = null
    private var pendingDragY: Int? = null
    private var dragFrameScheduled = false
    private val dragFrameCallback = Choreographer.FrameCallback {
        dragFrameScheduled = false
        val x = pendingDragX
        val y = pendingDragY
        pendingDragX = null
        pendingDragY = null
        if (x != null && y != null) moveWindow(x, y)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!DeviceAccess.overlayGranted(this)) {
            // Honest refusal: no window, no fake "running" state.
            DiagLog.warn(TAG, "CapsuleService refused: overlay permission missing (Settings.canDrawOverlays=false).")
            CapsuleStateHolder.publishNote("Display over other apps is off — capsule not shown.")
            // IMP-130: do NOT publish Closed here. Closed is the user/host
            // "hide the capsule" signal this service collects to detach +
            // stopSelf; publishing it from a denied permission start would
            // kill the NEXT valid start too (the collector detaches the new
            // window immediately). Reset any stale Closed -> Idle instead
            // so a fresh valid start is never resurrected-killed.
            if (CapsuleStateHolder.visualState.value is CapsuleVisualState.Closed) {
                CapsuleStateHolder.publishVisualState(CapsuleVisualState.Idle)
            }
            stopSelf()
            return START_NOT_STICKY
        }
        // IMP-130: a valid start clears a stale Closed left by an earlier
        // denied/closed start, so the Closed collector below cannot detach
        // this window the moment it attaches.
        if (CapsuleStateHolder.visualState.value is CapsuleVisualState.Closed) {
            CapsuleStateHolder.publishVisualState(CapsuleVisualState.Idle)
        }
        if (composeView == null) {
            runCatching { attachOverlay() }
                .onFailure { e ->
                    // IMP-130: revoked overlay permission surfaces here as
                    // BadTokenException / SecurityException from addView —
                    // stop cleanly instead of leaving a zombie service.
                    DiagLog.error(TAG, "Capsule overlay failed to attach", e)
                    CapsuleStateHolder.publishServiceRunning(false)
                    CapsuleStateHolder.publishNote("Capsule could not be shown: ${e.message ?: e.javaClass.simpleName}")
                    detachOverlay()
                    stopSelf()
                    return START_NOT_STICKY
                }
        }
        // IMP-131: the window is attached (or was already attached by an
        // earlier start in this process). Only now may the tile claim
        // the capsule is running — CapsuleStateHolder.serviceRunning is
        // the flag CapsuleTilePolicy reads for STATE_ACTIVE. A refused
        // or failed start above returns before this line.
        CapsuleStateHolder.publishServiceRunning(true)
        return START_STICKY
    }

    override fun onDestroy() {
        // IMP-131: dying service = not running, whatever the wish says.
        CapsuleStateHolder.publishServiceRunning(false)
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
        updateViewLayoutOrStop(wm, view, p)
    }

    private fun attachOverlay() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm
        val metrics = resources.displayMetrics
        val startX = (metrics.widthPixels * 0.7f).toInt()
        val startY = (metrics.heightPixels * 0.45f).toInt()

        val overlayOwner = CapsuleOverlayOwner().also { it.onStart() }
        owner = overlayOwner
        cardScale = CapsuleShortcutsPrefs.getCardScale(this)

        val view = ComposeView(this).apply {
            // DisposeCompositionOnDetachedFromWindow: leaving the window tears
            // composition down; while detached we also drop the lifecycle.
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            // ViewTree owners must be on the view BEFORE addView: on attach,
            // AbstractComposeView looks up ViewTreeLifecycleOwner to build its
            // WindowRecomposer and crashes without one (a Service window has
            // no Activity to inherit it from). Same wiring as a11y OverlayHost.
            // The CompositionLocalProvider in setContent below stays as a belt
            // for composables reading LocalLifecycleOwner directly.
            setViewTreeLifecycleOwner(overlayOwner)
            setViewTreeSavedStateRegistryOwner(overlayOwner)
            setViewTreeViewModelStoreOwner(overlayOwner)
            setContent {
                androidx.compose.runtime.CompositionLocalProvider(
                    LocalLifecycleOwner provides overlayOwner,
                    LifecycleComposeOwner provides overlayOwner,
                ) {
                val state by CapsuleStateHolder.visualState.collectAsState()
                val chipLabel by CapsuleStateHolder.chipLabel.collectAsState()
                var arcOpen by remember { mutableStateOf(false) }
                // IMP-168: quick-action dock expanded state (long-press
                // toggles; a slot tap, backdrop tap or drag closes it).
                var dockOpen by remember { mutableStateOf(false) }
                var cardOpen by remember { mutableStateOf(false) }
                // Window geometry lives in plain state vars mirrored into
                // params by the drag callbacks below (updateViewLayout).
                var winX by remember { mutableIntStateOf(startX) }
                var winY by remember { mutableIntStateOf(startY) }
                var accumulatedDx by remember { mutableFloatStateOf(0f) }
                var accumulatedDy by remember { mutableFloatStateOf(0f) }
                var collapsed by remember { mutableStateOf(false) }

                ShiinaTheme {
                    val frozen = regionBitmap
                    if (frozen != null) {
                        // P177: full-screen frozen frame. Confirm/cancel only
                        // resume runCapture (which stages or restores); the
                        // overlay itself never sends or writes files.
                        RegionCaptureOverlay(
                            bitmap = frozen,
                            insetTopPx = regionInsetTopPx,
                            insetBottomPx = regionInsetBottomPx,
                            onCancel = {
                                regionResumeCard = cardOpen
                                completeRegionCapture(null)
                            },
                            onConfirm = { edit ->
                                regionResumeCard = cardOpen
                                completeRegionCapture(edit)
                            },
                            onRotated = {
                                regionResumeCard = cardOpen
                                CapsuleStateHolder.publishNote("The screen rotated, so this region capture was cancelled.")
                                completeRegionCapture(null)
                            },
                            onIme = { show -> setRegionIme(show) },
                        )
                    } else if (cardOpen) {
                        // Voice when RECORD_AUDIO is already granted (see
                        // [voiceCallbacks]); text-only otherwise.
                        CapsuleChatCard(
                            voice = voiceCallbacks,
                            cardScale = cardScale,
                            onCardScaleChange = { newScale -> updateCardScale(newScale) },
                            onCardPinchZoom = { zoom -> updateCardScale(cardScale * zoom) },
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
                        dockOpen = dockOpen,
                        onTap = {
                            // IMP-168 (Expansion: "...on single-tap" / Test:
                            // "tap Capsule for quick actions"): a plain tap on
                            // the collapsed dot/orb opens the quick-action
                            // dock directly. The dock sits on the expanded
                            // body, so collapsing is lifted in the same tap.
                            // A tap with the dock already open dismisses it
                            // (and does NOT also expand arc/card that tap).
                            when {
                                dockOpen -> {
                                    dockOpen = false
                                    cycleResize(SurfaceBranch.Compact)
                                }
                                collapsed -> {
                                    collapsed = false
                                    arcOpen = false
                                    dockOpen = true
                                    cycleResize(SurfaceBranch.Arc)
                                }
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
                        onLongPress = {
                            // IMP-168 dock toggle: expands the quick-action
                            // dock; long-press again (or a tile tap) closes
                            // it. Collapsed dot long-press expands the body
                            // first so the dock has somewhere to sit.
                            when {
                                collapsed -> {
                                    collapsed = false
                                    dockOpen = true
                                    cycleResize(SurfaceBranch.Arc)
                                }
                                dockOpen -> {
                                    dockOpen = false
                                    cycleResize(SurfaceBranch.Compact)
                                }
                                else -> {
                                    arcOpen = false
                                    dockOpen = true
                                    cycleResize(if (cardOpen) SurfaceBranch.Card else SurfaceBranch.Arc)
                                }
                            }
                        },
                        onDrag = { dx, dy ->
                            accumulatedDx += dx
                            accumulatedDy += dy
                            winX += dx.toInt()
                            winY += dy.toInt()
                            // IMP-016: record only; one updateViewLayout per
                            // vsync via the frame callback (flushed on drag end).
                            pendingDragX = winX
                            pendingDragY = winY
                            if (!dragFrameScheduled) {
                                dragFrameScheduled = true
                                Choreographer.getInstance().postFrameCallback(dragFrameCallback)
                            }
                        },
                        onDragEnd = {
                            // IMP-016: flush the pending position now so the
                            // snap decision below reads the final spot, and
                            // cancel the deferred frame (nothing left to move).
                            Choreographer.getInstance().removeFrameCallback(dragFrameCallback)
                            dragFrameScheduled = false
                            pendingDragX = null
                            pendingDragY = null
                            if (accumulatedDx != 0f || accumulatedDy != 0f) {
                                val metricsNow = resources.displayMetrics
                                val nearLeft = winX <= EDGE_SNAP_PX
                                val nearRight = winX >= metricsNow.widthPixels - currentWidthPx() - EDGE_SNAP_PX
                                if (nearLeft || nearRight) {
                                    // Edge snap: collapse to half-circle/dot at the edge.
                                    collapsed = true
                                    arcOpen = false
                                    dockOpen = false
                                    cardOpen = false
                                    val snappedX = if (nearLeft) 0 else metricsNow.widthPixels - currentWidthPx()
                                    winX = snappedX
                                    moveWindow(winX, winY)
                                    cycleResize(SurfaceBranch.Compact)
                                } else {
                                    arcOpen = false
                                    dockOpen = false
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
                                dockOpen = false
                                cardOpen = false
                                cycleResize(SurfaceBranch.Compact)
                                // IMP-168 verify: collapsed=true alone renders
                                // the dot+ring; publishing Dot would overwrite
                                // a live Working/NeedsYou and kill the ring
                                // (collectors only republish while Working).
                                val live = CapsuleStateHolder.visualState.value
                                if (live !is CapsuleVisualState.Working &&
                                    live !is CapsuleVisualState.NeedsYou) {
                                    CapsuleStateHolder.publishVisualState(CapsuleVisualState.Dot)
                                }
                            } else if (slotId == CapsuleShortcutsPrefs.SLOT_STOP_TASK) {
                                // IMP-168 dock Stop tile: routes through the
                                // guarded fireStop seam (host onStop stops
                                // the live runs); the dock closes and the
                                // capsule returns to its compact body. No
                                // fake stop: unwired host notes honestly.
                                dockOpen = false
                                CapsuleStateHolder.fireStop()
                                cycleResize(SurfaceBranch.Compact)
                            } else {
                                arcOpen = false
                                dockOpen = false
                                CapsuleStateHolder.fireSlotAction(slotId)
                                cardOpen = slotId == CapsuleShortcutsPrefs.SLOT_NEW_CHAT ||
                                    slotId == CapsuleShortcutsPrefs.SLOT_VOICE_NOTE
                                cycleResize(if (cardOpen) SurfaceBranch.Card else SurfaceBranch.Compact)
                            }
                        },
                        onCloseArc = {
                            arcOpen = false
                            dockOpen = false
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
                    // IMP-131: hiding via Closed ends the run too; the
                    // tile must drop to INACTIVE (onDestroy also publishes
                    // this, but stopSelf here can race the QS refresh).
                    CapsuleStateHolder.publishServiceRunning(false)
                    detachOverlay()
                    stopSelf()
                }
            }
        }
        // P177/P178: card capture requests run here (window hide/restore
        // and the full-screen overlay are this service's to own).
        scope.launch {
            CapsuleStateHolder.captureRequests.collect { kind -> startCapture(kind) }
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
        // RESUMED before attach (as in OverlayHost): the LifecycleAware
        // WindowRecomposer created at attach observes this owner.
        overlayOwner.onResume()
        wm.addView(view, layoutParams)
    }

    private fun detachOverlay() {
        // An in-flight capture ends with the window (Shiina: capsule hide
        // cancels the session, its finally restores and recycles).
        regionSession.end()
        // IMP-016: drop any deferred drag move with the window.
        Choreographer.getInstance().removeFrameCallback(dragFrameCallback)
        dragFrameScheduled = false
        pendingDragX = null
        pendingDragY = null
        val view = composeView ?: return
        runCatching { windowManager?.removeViewImmediate(view) }
        composeView = null
        params = null
        owner?.onDestroy()
        owner = null
    }

    // --- P177/P178 capture run (hide window -> host screenshot -> restore) ---

    private fun startCapture(kind: CapsuleCaptureKind) {
        if (capturing) return
        scope.launch { runCapture(kind) }
    }

    /**
     * One capture attempt, Shiina `runRegionCapture` shape adapted to the
     * window this service owns: hide window, host screenshot via
     * [CapsuleStateHolder.captureScreen] (null callback = honest note,
     * never a fake bitmap), restore visibility, then either stage the
     * whole frame (P178) or show the frozen-frame overlay and await its
     * verdict (P177). Confirm stages to the pending slot; cancel/rotate
     * leaves the previous slot untouched. Nothing here sends.
     */
    private suspend fun runCapture(kind: CapsuleCaptureKind) {
        if (capturing) return
        capturing = true
        val job = currentCoroutineContext().job
        regionSession.begin(job)
        val view = composeView
        var shotBitmap: Bitmap? = null
        try {
            view?.visibility = View.INVISIBLE // concealed, as Shiina's OverlayConceal does
            delay(50) // let the window manager drop the concealed window before the shot
            val shot = CapsuleStateHolder.captureScreen()
            when (shot) {
                null -> CapsuleStateHolder.publishNote("Screen capture is not wired yet — nothing captured.")
                is CapsuleCaptureShot.Secure ->
                    CapsuleStateHolder.publishNote("This screen cannot be captured — nothing attached.")
                is CapsuleCaptureShot.Failed ->
                    CapsuleStateHolder.publishNote("Screen capture failed (code ${shot.code}) — nothing attached.")
                is CapsuleCaptureShot.Ok -> {
                    val bmp = shot.bitmap
                    shotBitmap = bmp
                    val black = withContext(Dispatchers.Default) { isMostlyBlack(bmp) }
                    if (black) {
                        CapsuleStateHolder.publishNote("This screen cannot be captured — nothing attached.")
                    } else if (kind == CapsuleCaptureKind.FullScreen) {
                        view?.visibility = View.VISIBLE
                        val staged = stageFullScreen(applicationContext, bmp)
                        if (staged != null) {
                            // P14: register as a user screen in the active
                            // conversation (best-effort; the staged image
                            // still sends generically when this is null).
                            val savedScreen = CapsuleStateHolder.activeConversationId()?.let { conv ->
                                runCatching {
                                    com.example.shiina.chat.UserScreenCapture.registerStagedCapture(
                                        applicationContext, conv, staged,
                                    )
                                }.getOrNull()
                            }
                            CapsuleStateHolder.publishPendingImage(staged.copy(screenId = savedScreen?.id))
                            CapsuleStateHolder.publishNote("Screen attached — it sends only when you tap Send.")
                        } else {
                            CapsuleStateHolder.publishNote("The capture could not be saved — nothing new attached.")
                        }
                    } else {
                        // Ownership of bmp passes to the overlay state; the
                        // finally below recycles whatever regionBitmap holds.
                        shotBitmap = null
                        regionBitmap = bmp
                        regionInsetTopPx = shot.insetTopPx
                        regionInsetBottomPx = shot.insetBottomPx
                        // P177: read the a11y tree NOW, while our overlay is
                        // still hidden, so the region crop can keep only the
                        // lines inside the user's selection (RegionText).
                        // No OCR reader exists in Shiina (no ML Kit dep), so
                        // spans are tree-only and fromOcr stays false.
                        val regionSpans = com.example.shiina.chat.UserScreenCapture
                            .readForeground(applicationContext, bmp.width, bmp.height)
                            ?.let { fg ->
                                com.example.shiina.capsule.region.spansOf(
                                    fg.elements, bmp.width, bmp.height, null, bmp.width, bmp.height,
                                )
                            }.orEmpty()
                        cycleResize(SurfaceBranch.FullScreen)
                        view?.visibility = View.VISIBLE
                        val edit = editRegion()
                        regionBitmap = null
                        if (edit != null && regionDelivery(edit) == RegionDelivery.Pending) {
                            val staged = stageRegionEdit(applicationContext, bmp, edit)
                            if (staged != null) {
                                // P177+P14: crop-local lines from the spans
                                // read at capture time (mosaic/smear-covered
                                // lines dropped, authored labels kept).
                                val (regionLines, regionFromOcr) =
                                    com.example.shiina.capsule.region.RegionText.apply(
                                        regionSpans, edit.marks, edit.crop,
                                    )
                                val savedScreen = CapsuleStateHolder.activeConversationId()?.let { conv ->
                                    runCatching {
                                        com.example.shiina.chat.UserScreenCapture.registerStagedCapture(
                                            applicationContext, conv, staged,
                                            regionLines = regionLines,
                                            regionFromOcr = regionFromOcr,
                                        )
                                    }.getOrNull()
                                }
                                CapsuleStateHolder.publishPendingImage(staged.copy(screenId = savedScreen?.id))
                                CapsuleStateHolder.publishNote("Region attached — it sends only when you tap Send.")
                            } else {
                                CapsuleStateHolder.publishNote("The region could not be saved — nothing new attached.")
                            }
                        }
                        if (!bmp.isRecycled) bmp.recycle()
                    }
                }
            }
        } finally {
            regionSession.finished(job)
            regionFinish = null
            shotBitmap?.let { if (!it.isRecycled) it.recycle() }
            regionBitmap?.let { if (!it.isRecycled) it.recycle() }
            regionBitmap = null
            view?.visibility = View.VISIBLE
            capturing = false
            cycleResize(if (regionResumeCard) SurfaceBranch.Card else SurfaceBranch.Compact)
        }
    }

    /** Await the overlay verdict; cancel/rotate complete it with null. */
    private suspend fun editRegion(): RegionEdit? = suspendCancellableCoroutine { cont ->
        regionFinish = { edit -> if (cont.isActive) cont.resume(edit) }
        regionSession.attach { completeRegionCapture(null) }
        cont.invokeOnCancellation { regionFinish = null }
    }

    private fun completeRegionCapture(edit: RegionEdit?) {
        val finish = regionFinish
        regionFinish = null
        finish?.invoke(edit)
    }

    /**
     * IMP-130: revoked overlay permission / dead token surfaces from
     * updateViewLayout as BadTokenException / SecurityException. That
     * used to be swallowed by runCatching, leaving a zombie service
     * whose window was gone but START_STICKY kept it alive. Now: log,
     * publish an honest note, publish serviceRunning=false, detach and
     * stopSelf cleanly. Other failures keep the old swallow-and-keep-
     * running behaviour (transient layout races must not kill the capsule).
     */
    private fun updateViewLayoutOrStop(wm: WindowManager, view: android.view.View, p: WindowManager.LayoutParams) {
        try {
            wm.updateViewLayout(view, p)
        } catch (e: android.view.WindowManager.BadTokenException) {
            onOverlayWindowDead(e)
        } catch (e: SecurityException) {
            onOverlayWindowDead(e)
        } catch (e: RuntimeException) {
            DiagLog.warn(TAG, "Capsule updateViewLayout failed (keeping service)", e)
        }
    }

    private fun onOverlayWindowDead(e: Throwable) {
        DiagLog.error(TAG, "Capsule overlay window dead (permission revoked?) — stopping cleanly", e)
        CapsuleStateHolder.publishServiceRunning(false)
        CapsuleStateHolder.publishNote("Capsule stopped: overlay permission was revoked.")
        detachOverlay()
        stopSelf()
    }

    /** Text entry in the region editor needs a focusable window + IME resize. */
    private fun setRegionIme(show: Boolean) {
        val wm = windowManager ?: return
        val p = params ?: return
        val view = composeView ?: return
        p.flags = if (show) {
            p.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            p.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        p.softInputMode = if (show) {
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        } else {
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        }
        updateViewLayoutOrStop(wm, view, p)
    }

    /** Move the overlay window (dragging); clamped to the screen in [moveWindow]. */
    private fun moveWindow(newX: Int, newY: Int) {
        val wm = windowManager ?: return
        val p = params ?: return
        val view = composeView ?: return
        val metrics = resources.displayMetrics
        p.x = newX.coerceIn(0, (metrics.widthPixels - p.width).coerceAtLeast(0))
        p.y = newY.coerceIn(0, (metrics.heightPixels - p.height).coerceAtLeast(0))
        updateViewLayoutOrStop(wm, view, p)
    }

    /**
     * Window size for the current surface branch ([it] is the branch):
     * true = card (92% width, tall, focusable so its text fields take the
     * keyboard), false = capsule (compact pill; tap-outside reaches the
     * app), null = arc fan (90% width so slot taps land inside it).
     * Capsule-local branches pass their Compose state as parameters so
     * this stays out of the composition.
     */
    /**
     * P180 resize entry point: clamp + persist the service-owned scale and
     * re-apply the Card window size. Called only from the expanded card's
     * own controls (pinch/buttons), which exist only when this host
     * supplies them — a Compose-local scale in the card could not resize
     * the window and is never presented as if it did.
     */
    private fun updateCardScale(newScale: Float) {
        cardScale = newScale.coerceIn(
            CapsuleShortcutsPrefs.MIN_CARD_SCALE,
            CapsuleShortcutsPrefs.MAX_CARD_SCALE,
        )
        CapsuleShortcutsPrefs.setCardScale(this, cardScale)
        cycleResize(SurfaceBranch.Card)
    }

    private fun cycleResize(it: SurfaceBranch) {
        val wm = windowManager ?: return
        val p = params ?: return
        val view = composeView ?: return
        val metrics = resources.displayMetrics
        fun dp(v: Int): Int = (v * metrics.density).toInt()
        when (it) {
            SurfaceBranch.Card -> {
                // P180: base fraction scaled by the persisted cardScale,
                // always clamped back inside the screen.
                p.width = (metrics.widthPixels * 0.92f * cardScale).toInt()
                    .coerceAtLeast(dp(220)).coerceAtMost(metrics.widthPixels)
                // Card content (thread + optional NeedsYou block + input +
                // actions) needs real height; fraction of screen, not a
                // fixed clip-prone dp value.
                p.height = (metrics.heightPixels * 0.62f * cardScale).toInt()
                    .coerceAtLeast(dp(280)).coerceAtMost(metrics.heightPixels)
                p.flags = (p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL) and
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
                p.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            }
            SurfaceBranch.Arc -> {
                // Arc fan and IMP-168 dock share this expanded geometry:
                // width 90% of screen, height 220dp, touch-modal off and
                // FLAG_NOT_FOCUSABLE kept (dock tiles need taps, never
                // key focus). The dock row sits below the body inside
                // this window, so no new branch is needed.
                p.width = (metrics.widthPixels * 0.9f).toInt().coerceAtLeast(dp(220))
                p.height = dp(220)
                p.flags = (p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL.inv()) or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                p.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            }
            SurfaceBranch.FullScreen -> {
                // P177 frozen frame: whole display at 0,0, touch-modal so
                // gestures never reach the app underneath. Focus/IME are
                // toggled per text entry by setRegionIme.
                p.width = metrics.widthPixels
                p.height = metrics.heightPixels
                p.x = 0
                p.y = 0
                p.flags = p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL.inv()
                p.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            }
            SurfaceBranch.Compact -> {
                p.width = dp(110)
                p.height = dp(80)
                p.flags = (p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL.inv()) or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                p.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            }
        }
        p.x = p.x.coerceIn(0, (metrics.widthPixels - p.width).coerceAtLeast(0))
        p.y = p.y.coerceIn(0, (metrics.heightPixels - p.height).coerceAtLeast(0))
        updateViewLayoutOrStop(wm, view, p)
    }

    private fun currentWidthPx(): Int = params?.width ?: dpFallback()

    private fun dpFallback(): Int = (110 * resources.displayMetrics.density).toInt()

    /** Surface branch for [cycleResize]; named so call sites read as intent. */
    private enum class SurfaceBranch { Card, Arc, Compact, FullScreen }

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
            // As in a11y OverlayOwners.destroy: never-started owners go
            // INITIALIZED -> CREATED -> DESTROYED; repeat calls are no-ops.
            if (registry.currentState == Lifecycle.State.DESTROYED) return
            if (registry.currentState == Lifecycle.State.INITIALIZED) {
                registry.currentState = Lifecycle.State.CREATED
            }
            registry.currentState = Lifecycle.State.DESTROYED
            store.clear()
        }
    }

    companion object {
        private const val TAG = "CapsuleService"
        private const val EDGE_SNAP_PX = 48
    }
}
