package com.example.shiina.a11y

import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.example.shiina.core.cap.phone.SplashAd
import com.example.shiina.core.cap.phone.SplashAdSkipper
import com.example.shiina.core.screen.uistate.SkipScan
import com.example.shiina.core.screen.uistate.SplashMemory
import com.example.shiina.device.SystemPackages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * P101 main-screen splash-ad skipping: when the user opens a new app
 * themselves, watch that app for a few seconds and tap its Skip button
 * when one appears (the same targeted scan + pick rules core's
 * [SplashAdSkipper] uses on the agent screen). Adapted from Shiina's
 * `MainSplashSkip`/`SplashScan`/`SplashButtons` (Apache-2.0):
 * [allowed] decides per package at watch start (the ScreenAccessibility
 * caller honours the skip-splash pref and the PhoneOpsPrefs blocked list).
 * It is not re-checked mid-watch, and a task operating the same app on the
 * main screen is not distinguished — both are caller-side limits, not
 * claims this class makes.
 *
 * Runs only while Shiina's accessibility service is connected; on
 * service disconnect [close] cancels everything.
 */
internal class MainSplashSkip(
    private val service: ScreenAccessibility,
    private val allowed: (String) -> Boolean,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val changed = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var last: String? = null
    private var watch: Job? = null

    /** Packages that do not count as "opened an app": Shiina, system UI, launchers. */
    private val ignored: Set<String> by lazy {
        val home = runCatching {
            service.packageManager.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0,
            ).mapNotNull { it.activityInfo?.packageName }
        }.getOrDefault(emptyList())
        setOf(service.packageName, SystemPackages.SYSTEM_UI, SystemPackages.FRAMEWORK) + home
    }

    private val scan = SplashScan(
        windows = { service.windowsOn(Display.DEFAULT_DISPLAY) },
        size = ::mainSize,
        clickNode = { n ->
            val target = generateSequence(n) { it.parent }.take(CLICK_PARENTS)
                .firstOrNull { it.isClickable && it.isEnabled }
            target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true || run {
                val r = Rect().also(n::getBoundsInScreen)
                tap(r.centerX(), r.centerY())
            }
        },
    )

    private val port = object : SplashAdSkipper.Port {
        override suspend fun skipScan(thorough: Boolean, ids: List<String>): SkipScan? = scan.scan(thorough, ids)
        override val memory: SplashMemory = SplashButtons.of(service)
        override suspend fun clickSkip(key: Int): Boolean = scan.click(key)
        override suspend fun tap(x: Int, y: Int) { this@MainSplashSkip.tap(x, y) }
        override suspend fun settle(ms: Long) = delay(ms)
        override fun changes() = service.eventsFor(Display.DEFAULT_DISPLAY)
            .filter { it.eventType and IGNORED_EVENTS == 0 }.map { }
    }

    init {
        scope.launch {
            for (u in changed) {
                @Suppress("UNUSED_VARIABLE") val signal = u
                val top = topPackage(service.windowsOn(Display.DEFAULT_DISPLAY)) ?: continue
                if (top == last) continue
                last = top
                watch?.cancel()
                if (top in ignored || !allowed(top)) continue
                watch = scope.launch {
                    try {
                        SplashAdSkipper.watch(this, port, top, WATCH_MS) { target: SplashAd.Target ->
                            Log.i(TAG, "skipped splash ad in $top: ${target.label}")
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Background watching never throws outward.
                    }
                }
            }
        }
    }

    /** Window changed on the main screen — just a signal; scanning happens in the background. */
    fun onWindowState() {
        changed.trySend(Unit)
    }

    fun close() {
        scope.cancel()
    }

    private suspend fun tap(x: Int, y: Int): Boolean =
        service.gesture(Display.DEFAULT_DISPLAY, Path().apply { moveTo(x.toFloat(), y.toFloat()) }, TAP_MS)

    private fun mainSize(): Pair<Int, Int> {
        val wm = service.getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm.maximumWindowMetrics.bounds.let { return it.width() to it.height() }
        }
        @Suppress("DEPRECATION")
        val m = android.util.DisplayMetrics()
        @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m)
        return m.widthPixels to m.heightPixels
    }

    companion object {
        private const val TAG = "ShiinaSplash"
        /** How long to watch a newly opened app (cold-start ads appear within a few seconds). */
        const val WATCH_MS = 10_000L
        private const val TAP_MS = 50L
        private const val CLICK_PARENTS = 5
        /** Hover/explore/focus events: not page-content changes (Shiina's AndroidScreen set). */
        private const val IGNORED_EVENTS =
            android.view.accessibility.AccessibilityEvent.TYPE_VIEW_HOVER_ENTER or
                android.view.accessibility.AccessibilityEvent.TYPE_VIEW_HOVER_EXIT or
                android.view.accessibility.AccessibilityEvent.TYPE_TOUCH_EXPLORATION_GESTURE_START or
                android.view.accessibility.AccessibilityEvent.TYPE_TOUCH_EXPLORATION_GESTURE_END or
                android.view.accessibility.AccessibilityEvent.TYPE_GESTURE_DETECTION_START or
                android.view.accessibility.AccessibilityEvent.TYPE_GESTURE_DETECTION_END or
                android.view.accessibility.AccessibilityEvent.TYPE_TOUCH_INTERACTION_START or
                android.view.accessibility.AccessibilityEvent.TYPE_TOUCH_INTERACTION_END or
                android.view.accessibility.AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED or
                android.view.accessibility.AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED

        fun topPackage(windows: List<AccessibilityWindowInfo>): String? =
            windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                .maxByOrNull { it.layer }
                ?.root?.packageName?.toString()
    }
}

/**
 * Targeted skip-button search: let the system find candidates by text /
 * view id inside the target app's windows instead of pulling the whole
 * tree. Remembered ids (per package) are checked first.
 */
internal class SplashScan(
    private val windows: () -> List<AccessibilityWindowInfo>?,
    private val size: () -> Pair<Int, Int>,
    private val clickNode: suspend (AccessibilityNodeInfo) -> Boolean,
) {
    private val found = ConcurrentHashMap<Int, AccessibilityNodeInfo>()

    private fun roots(all: List<AccessibilityWindowInfo>): Pair<String?, List<AccessibilityNodeInfo>> {
        val roots = all.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.mapNotNull { it.root }
        val pkg = roots.firstOrNull()?.packageName?.toString() ?: return null to emptyList()
        return pkg to roots.filter { it.packageName?.toString() == pkg }
    }

    suspend fun scan(thorough: Boolean, ids: List<String> = emptyList()): SkipScan? =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            val all = windows() ?: return@withContext null
            val (w, h) = size()
            val (pkg, mine) = roots(all)
            var visible = emptyList<AccessibilityNodeInfo>()
            if (pkg != null && ids.isNotEmpty()) {
                val known = LinkedHashSet<AccessibilityNodeInfo>()
                for (root in mine) ids.forEach { known += root.findAccessibilityNodeInfosByViewId(it).orEmpty() }
                visible = known.filter { it.isVisibleToUser }
            }
            if (visible.isEmpty()) {
                val hits = LinkedHashSet<AccessibilityNodeInfo>()
                if (pkg != null) for (root in mine) {
                    TEXTS.forEach { hits += root.findAccessibilityNodeInfosByText(it).orEmpty() }
                    if (thorough) {
                        MORE_TEXTS.forEach { hits += root.findAccessibilityNodeInfosByText(it).orEmpty() }
                        IDS.map { "$pkg:id/$it" }.filter { it !in ids }
                            .forEach { hits += root.findAccessibilityNodeInfosByViewId(it).orEmpty() }
                    }
                }
                visible = hits.filter { it.isVisibleToUser }
            }
            val rect = Rect()
            found.clear()
            val nodes = visible.mapIndexed { i, n ->
                n.getBoundsInScreen(rect)
                found[i] = n
                com.example.shiina.core.screen.uistate.SkipNode(
                    key = i,
                    text = (n.text ?: n.contentDescription)?.toString().orEmpty(),
                    id = n.viewIdResourceName,
                    bounds = listOf(
                        com.example.shiina.core.screen.uistate.normalize(rect.left, w),
                        com.example.shiina.core.screen.uistate.normalize(rect.top, h),
                        com.example.shiina.core.screen.uistate.normalize(rect.right, w),
                        com.example.shiina.core.screen.uistate.normalize(rect.bottom, h),
                    ),
                    centerX = rect.centerX(),
                    centerY = rect.centerY(),
                )
            }
            SkipScan(pkg, nodes, w, h)
        }

    suspend fun click(key: Int): Boolean {
        val n = found[key] ?: return false
        return kotlinx.coroutines.withContext(Dispatchers.IO) { n.refresh() && clickNode(n) }
    }

    companion object {
        val TEXTS = listOf("Skip", "skip")
        val MORE_TEXTS = listOf("Skip", "Close ad")
        val IDS = listOf("tt_splash_skip_btn", "skip", "skip_view", "skip_btn", "btn_skip", "tv_skip", "splash_skip", "ksad_splash_skip_view")
    }
}

/** Remembered skip-button ids per package (shared prefs; in-memory cache). */
internal class SplashButtons private constructor(context: Context) : SplashMemory {
    private val prefs = context.getSharedPreferences("splash_buttons", Context.MODE_PRIVATE)
    private val cache = ConcurrentHashMap<String, List<String>>()

    override fun ids(pkg: String): List<String> = cache.getOrPut(pkg) {
        prefs.getString(pkg, null)?.split('\n')?.filter(String::isNotBlank).orEmpty()
    }

    override fun remember(pkg: String, id: String) {
        val now = (listOf(id) + ids(pkg)).distinct().take(MAX_IDS)
        if (now == ids(pkg)) return
        cache[pkg] = now
        prefs.edit().putString(pkg, now.joinToString("\n")).apply()
    }

    companion object {
        const val MAX_IDS = 3

        @Volatile private var instance: SplashButtons? = null
        fun of(context: Context): SplashButtons =
            instance ?: synchronized(this) {
                instance ?: SplashButtons(context.applicationContext).also { instance = it }
            }
    }
}
