package com.example.shiina.a11y

import com.example.shiina.diagnostics.DiagLog

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.app.Notification
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import com.example.shiina.core.screen.uistate.ScreenEvent
import com.example.shiina.device.SystemPackages
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map

/** Shiina's accessibility service: forwards operations and events to the currently connected instance, so tasks holding an old instance can recover after reconnect. */
open class ScreenAccessibility : AccessibilityService() {

    private class DisplayEvent(val displayId: Int, val event: AccessibilityEvent)


    override fun onServiceConnected() {
        super.onServiceConnected()
        // Many apps mark text controls showing results as "not important for accessibility"; without reading them results are invisible; the config already declares it,
        // and here it is also applied at runtime, to prevent the system reusing an old service configuration
        serviceInfo?.let { info ->
            if (info.flags and AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS == 0) {
                info.flags = info.flags or AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
                serviceInfo = info
            }
        }
        _instance.value = this
        // P101: user-opened apps' splash ads (pref + blocked list honoured in the gate).
        splash = MainSplashSkip(this) { pkg -> splashAllowed(pkg) }
        // Pairing code reading and onboarding checkmarks both rely on it; log one line each on connect and disconnect to debug "clearly on but treated as off"
        Log.i(TAG, "accessibility service connected")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        Log.i(TAG, "accessibility service unbound")
        clearInstance()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearInstance()
        super.onDestroy()
    }

    private fun clearInstance() {
        _instance.compareAndSet(this, null)
        splash?.close()
        splash = null
        overlayHost?.closeAll()
        overlayHost = null
    }

    private var splash: MainSplashSkip? = null

    /** P101 gate: splash skipping only when the user pref is on and the app is not blocked. */
    private fun splashAllowed(pkg: String): Boolean {
        if (!com.example.shiina.settings.SettingsPrefs.getSkipSplashAds(this)) return false
        val blocked = com.example.shiina.settings.PhoneOpsPrefs.getBlockedPackages(this)
        return pkg !in blocked
    }

    private var overlayHost: OverlayHost? = null

    /** The package of places on the main display whose tap opens an app: system UI (notification shade) and the launcher (including recents). */
    private val launchSurfaces: Set<String> by lazy {
        val home = runCatching {
            packageManager.queryIntentActivities(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME), 0)
                .mapNotNull { it.activityInfo?.packageName }
        }.getOrDefault(emptyList())
        (home + SYSTEM_UI).filter { it != packageName }.toSet()
    }

    /** Host for drawing overlays on the user screen (main thread only); when the service disconnects, windows it added are removed together. */
    fun overlays(): OverlayHost = overlayHost ?: OverlayHost(this).also { overlayHost = it }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (instance.value !== this) return
        // Count only user interactions on the main display, retaining no text or other content; the relock obligation uses this to judge whether the user kept using the phone
        if (event.eventType in MAIN_INTERACTIONS && displayOf(event) == Display.DEFAULT_DISPLAY) {
            mainInteractions.incrementAndGet()
            // The user tapped a place on the main display that opens an app (notification shade, launcher, recents): only apps opened from these places land on the focused Shiina display.
            // Taps inside the user's own app do not count, otherwise an app opened by the task at that moment would be treated as user-opened (moved to the main display, not muted)
            if (event.eventType in MAIN_TAPS && event.packageName?.toString() in launchSurfaces) lastMainTapAt = android.os.SystemClock.uptimeMillis()
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) windowChanges.tryEmit(Unit)
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED || event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            windowGeneration.incrementAndGet()
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && displayOf(event) == Display.DEFAULT_DISPLAY) {
            splash?.onWindowState()
        }
        if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED && notifications.subscriptionCount.value > 0) {
            val notification = event.parcelableData as? Notification
            val title = notification?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            val body = notification?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            val text = listOfNotNull(title, body).joinToString(" ").ifBlank { event.text.joinToString(" ") }
            notifications.tryEmit(ScreenEvent("notification", event.packageName?.toString(), text.take(2_000)))
        }
        // If nobody subscribes, do not copy or look up the display id; events are frequent
        if (events.subscriptionCount.value == 0) return
        val displayId = displayOf(event)
        if (displayId == Display.INVALID_DISPLAY) return
        // On systems below API 33 the event object is recycled after the callback returns, so copy it before subscribers read it asynchronously
        val copy = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) AccessibilityEvent(event) else @Suppress("DEPRECATION") AccessibilityEvent.obtain(event)
        events.tryEmit(DisplayEvent(displayId, copy))
    }

    override fun onInterrupt() = Unit

    /** Windows on the given display; empty list when that display has no windows (or does not exist). */
    fun windowsOn(displayId: Int): List<AccessibilityWindowInfo> {
        val service = instance.value ?: return emptyList()
        // getWindowsOnAllDisplays exists only from Android 11; earlier systems have only the getWindows for the main display.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return service.windowsOnAllDisplays[displayId].orEmpty()
        if (displayId != Display.DEFAULT_DISPLAY) return emptyList()
        @Suppress("DEPRECATION")
        val main = service.windows
        return main.orEmpty()
    }

    /** Perform one single-finger gesture along [path] on the given display; true when complete, false when cancelled or undeliverable (also true if the system never replies, see [dispatch]). */
    suspend fun gesture(displayId: Int, path: Path, durationMs: Long): Boolean {
        return gesture(displayId, listOf(path), durationMs)
    }

    suspend fun gesture(displayId: Int, paths: List<Path>, durationMs: Long): Boolean =
        dispatch(displayId, paths.map { GestureDescription.StrokeDescription(it, 0, durationMs.coerceAtLeast(1)) })

    /** Tap the same point [count] times successively (several strokes in one gesture): each press held [holdMs], with [gapMs] between taps. */
    suspend fun taps(displayId: Int, x: Float, y: Float, count: Int, holdMs: Long, gapMs: Long): Boolean {
        val at = Path().apply { moveTo(x, y) }
        return dispatch(displayId, (0 until count).map { i -> GestureDescription.StrokeDescription(at, i * (holdMs + gapMs), holdMs.coerceAtLeast(1)) })
    }

    private suspend fun dispatch(displayId: Int, strokes: List<GestureDescription.StrokeDescription>): Boolean {
        val service = instance.value ?: return false
        // Targeting a display for gestures needs Android 11; earlier systems can only gesture on the main display
        val builder = GestureDescription.Builder()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) builder.setDisplayId(displayId)
        else if (displayId != Display.DEFAULT_DISPLAY) return false
        val gesture = builder
            .apply { strokes.forEach(::addStroke) }
            .build()
        suspend fun send(): Boolean {
            // The system does not guarantee a reply (service rebound after dispatch, target virtual display gone): after waiting out the whole gesture plus a margin, treat as dispatched,
            // success is checked by looking at the screen after the action; do not report failure, which would make the caller switch channels and inject again
            val waitMs = gestureResultWaitMs(strokes.map { it.startTime to it.duration })
            val result = awaitSystemCallback(waitMs) { done ->
                val callback = object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription) { done(true) }

                    override fun onCancelled(gestureDescription: GestureDescription) { done(false) }
                }
                if (!service.dispatchGesture(gesture, callback, null)) done(false)
            }
            if (result != null) return result
            DiagLog.warn(TAG, "gesture result not reported within $waitMs ms; continuing as delivered")
            return true
        }
        // Injection operates other apps on the user screen, not Shiina's own overlays; all single taps, double taps, and drags are isolated uniformly
        return service.overlayHost?.passInjectedGesturesThrough { send() } ?: send()
    }

    /** Result of capturing the user screen (main display): image, or a secure window on screen, or capture failed (error code). */
    sealed interface MainShot {
        class Ok(val bitmap: Bitmap) : MainShot
        data object Secure : MainShot
        data class Failed(val code: Int) : MainShot
    }

    /**
     * Capture the main display (the display the user sees, including Shiina's own overlays: the caller decides whether to hide them). The system requires an interval between screenshots,
     * so if too fast, wait one second and capture again. The image is a software bitmap (pixels can be read and encoded).
     */
    suspend fun takeMainScreenshot(): MainShot {
        val first = screenshotOnce()
        if (first !is MainShot.Failed || first.code != ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) return first
        kotlinx.coroutines.delay(SCREENSHOT_INTERVAL_MS)
        return screenshotOnce()
    }

    private suspend fun screenshotOnce(): MainShot {
        val service = instance.value ?: return MainShot.Failed(ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS)
        // takeScreenshot exists only from Android 11; on earlier systems treat as capture failed so the capsule's screenshot path does not crash.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return MainShot.Failed(ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR)
        // The system does not guarantee a reply: after the margin passes, treat as capture failed
        val shot = awaitSystemCallback(SYSTEM_CALLBACK_GRACE_MS) { done ->
            service.takeScreenshot(Display.DEFAULT_DISPLAY, service.mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    val bitmap = runCatching {
                        result.hardwareBuffer.use { buffer ->
                            val hw = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace) ?: return@runCatching null
                            hw.copy(Bitmap.Config.ARGB_8888, false).also { hw.recycle() }
                        }
                    }.getOrNull()
                    val shot: MainShot = bitmap?.let(MainShot::Ok) ?: MainShot.Failed(ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR)
                    // An image arriving after we stopped waiting (past the deadline) is unused; return it immediately
                    if (!done(shot)) (shot as? MainShot.Ok)?.bitmap?.recycle()
                }

                override fun onFailure(errorCode: Int) {
                    // A secure window is on screen: from Android 14 there is a dedicated error code; on earlier systems the capture is black and the caller judges from the image
                    val secure = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && errorCode == ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
                    done(if (secure) MainShot.Secure else MainShot.Failed(errorCode))
                }
            })
        }
        if (shot != null) return shot
        DiagLog.warn(TAG, "screenshot result not reported within $SYSTEM_CALLBACK_GRACE_MS ms")
        return MainShot.Failed(SHOT_TIMED_OUT)
    }

    /**
     * Accessibility events occurring on the given display. The flow survives instance changes; only the currently connected service publishes events.
     */
    fun eventsFor(displayId: Int): Flow<AccessibilityEvent> =
        events.filter { it.displayId == displayId }.map { it.event }

    fun notificationEvents(): Flow<ScreenEvent> = notifications

    /** Signal that windows changed (see [windowChanges]); the flow survives service instance changes. */
    fun windowChanges(): Flow<Unit> = windowChanges

    /**
     * The display the event occurred on. From API 33 events carry their display id; on earlier systems look up the event's window id among each display's windows,
     * and discard if not found (e.g. notification events without a window id).
     */
    private fun displayOf(event: AccessibilityEvent): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return event.displayId
        val windowId = event.windowId
        if (windowId == -1) return Display.INVALID_DISPLAY
        // "Windows per display" exists only from Android 11; earlier systems have only the main display's list, so search there only.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            @Suppress("DEPRECATION")
            val main = windows
            return if (main.any { it.id == windowId }) Display.DEFAULT_DISPLAY else Display.INVALID_DISPLAY
        }
        val all = windowsOnAllDisplays
        for (i in 0 until all.size()) {
            if (all.valueAt(i).any { it.id == windowId }) return all.keyAt(i)
        }
        return Display.INVALID_DISPLAY
    }

    companion object {
        private const val EVENT_BUFFER = 64
        /** The system-required interval between screenshots (one second in AOSP). */
        private const val SCREENSHOT_INTERVAL_MS = 1_000L
        /** Code used when no screenshot result arrives: the system has no timeout error code, kept separate from its own codes so logs show it was a missing reply. */
        private const val SHOT_TIMED_OUT = -1

        // Keep the flow hot: callers subscribe first with UNDISPATCHED before acting, so a service switch introduces no async subscription window.
        // Events are observation-only; when subscribers cannot keep up, drop the oldest instead of blocking the system callback
        private val events = MutableSharedFlow<DisplayEvent>(
            extraBufferCapacity = EVENT_BUFFER,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        /** Windows changed (added, removed, moved, including IME show/hide): only a signal; subscribers read the windows themselves. */
        private val windowChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        private val windowGeneration = java.util.concurrent.atomic.AtomicLong()

        /** Incremented each time a window is added, removed, or navigates (on any display); only used to judge "whether windows changed since last time", the value itself is meaningless. */
        fun windowGeneration(): Long = windowGeneration.get()

        /** Number of user touches on the main display (taps, long presses, scrolls, text edits, touch starts); no event content retained, only the count. */
        private val mainInteractions = java.util.concurrent.atomic.AtomicLong()
        private val MAIN_INTERACTIONS = setOf(
            AccessibilityEvent.TYPE_VIEW_CLICKED, AccessibilityEvent.TYPE_VIEW_LONG_CLICKED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED, AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START,
        )

        /** Current count of main-display interactions; only used to judge "whether the user touched the main display since last time", the value itself is meaningless. */
        fun mainInteractionCount(): Long = mainInteractions.get()

        private val MAIN_TAPS = setOf(
            AccessibilityEvent.TYPE_VIEW_CLICKED, AccessibilityEvent.TYPE_VIEW_LONG_CLICKED, AccessibilityEvent.TYPE_TOUCH_INTERACTION_START,
        )

        // M31 — the system-UI package name comes from the one constant (device/SystemPackages).
        private val SYSTEM_UI = SystemPackages.SYSTEM_UI

        /** The most recent time the user tapped the notification shade, launcher, or recents on the main display (uptime ms); 0 if never. */
        @Volatile var lastMainTapAt = 0L
            private set
        private val notifications = MutableSharedFlow<ScreenEvent>(
            extraBufferCapacity = EVENT_BUFFER,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

        private const val TAG = "ShiinaA11y"
        private val _instance = MutableStateFlow<ScreenAccessibility?>(null)
        /** The connected service instance; null when the service is off or disconnected. */
        val instance: StateFlow<ScreenAccessibility?> = _instance.asStateFlow()
    }
}
