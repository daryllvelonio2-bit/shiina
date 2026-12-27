package com.example.shiina.a11y

import android.accessibilityservice.AccessibilityService
import android.app.AlarmManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.graphics.Rect
import androidx.core.content.FileProvider
import com.example.shiina.core.screen.uistate.AfterTaskMarks
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.ScreenCheck
import com.example.shiina.core.screen.uistate.ScreenDiagnosis
import com.example.shiina.core.screen.uistate.ScreenEvent
import com.example.shiina.core.screen.uistate.ScreenFacts
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.ScreenState
import com.example.shiina.core.screen.uistate.SkipNode
import com.example.shiina.core.screen.uistate.SkipScan
import com.example.shiina.core.screen.uistate.SplashMemory
import com.example.shiina.core.screen.uistate.SystemAction
import com.example.shiina.core.screen.uistate.SystemActionResult
import com.example.shiina.core.screen.uistate.UiElement
import com.example.shiina.core.screen.uistate.UiStates
import com.example.shiina.core.screen.uistate.UiTreeNode
import com.example.shiina.core.screen.uistate.UiWindowTree
import com.example.shiina.core.screen.uistate.Verification
import com.example.shiina.core.screen.uistate.WheelOutcome
import com.example.shiina.core.screen.uistate.normalize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Real [ScreenPort] over the accessibility service.
 *
 * Reads the active window's node tree (`phone_observe`/`list_elements`),
 * taps/types/scrolls on it by ref or coordinates, launches apps, lists
 * installed apps and takes screenshots. Every action first resolves its
 * target node, then performs the a11y action (falling back to a gesture
 * when the node will not act), then reports back what actually happened —
 * nothing is claimed that was not done.
 *
 * Unsupported pieces honestly say so: this port operates the user's main
 * screen, so virtual-display moves, app copies in other users and shell
 * commands (no helper process yet) are `unsupported`.
 */
open class AnyAppScreenPort(context: Context) : ScreenPort {

    private val appContext = context.applicationContext
    private val packageManager: PackageManager = appContext.packageManager
    private val snapshotSeq = AtomicInteger(0)
    private val lastPackage = AtomicLong(0L)

    // ref -> node identity of the snapshot it was handed out in. Nodes die
    // between reads, so we re-find by signature (role/name/bounds) instead
    // of holding a stale AccessibilityNodeInfo.
    @Volatile private var lastElements: List<UiElement> = emptyList()
    @Volatile private var lastSnapshotId: String = ""

    // Skip nodes from the most recent skipScan(), keyed for clickSkip().
    @Volatile private var lastSkipNodes: List<SkipNode> = emptyList()
    @Volatile private var lastSkipPackage: String? = null

    private val marks = AfterTaskMarks()

    private fun service(): AccessibilityService? = AnyAppAccessibilityService.current()

    /**
     * IMP-026: current main-display size (pixels) from [WindowManager],
     * without a full accessibility [snapshot]. Used by per-touch input paths
     * that only need dimensions. Returns 0x0 when the manager/size is
     * unavailable; callers fail closed on non-positive size.
     */
    open fun screenSize(): Pair<Int, Int> {
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            ?: return 0 to 0
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val m = wm.maximumWindowMetrics.bounds
            (m.width() to m.height())
        } else {
            @Suppress("DEPRECATION")
            val dm = appContext.resources.displayMetrics
            (dm.widthPixels to dm.heightPixels)
        }
    }

    private fun unsupported(): ActionResult = ActionResult.Failed("unsupported")

    private fun noService(): ActionResult =
        ActionResult.Failed("phone_control_off", "Turn on Shiina's accessibility service in Settings to let it operate apps.")

    // ------------------------------------------------------------------ read

    override suspend fun snapshot(): ScreenSnapshot = withContext(Dispatchers.Main) {
        val svc = service() ?: return@withContext ScreenSnapshot("none", null, emptyList(), 0, 0, hasWindow = false)
        val root = svc.rootInActiveWindow ?: return@withContext ScreenSnapshot("none", null, emptyList(), 0, 0, hasWindow = false)
        val bounds = Rect()
        root.getBoundsInScreen(bounds)
        // IMP-139: capture before walk() recycles the root (walk owns it).
        val rootPkg = runCatching { root.packageName?.toString() }.getOrNull()
        val width = if (bounds.right > bounds.left) bounds.right - bounds.left else appContext.resources.displayMetrics.widthPixels
        val height = if (bounds.bottom > bounds.top) bounds.bottom - bounds.top else appContext.resources.displayMetrics.heightPixels
        val elements = mutableListOf<UiElement>()
        walk(root, elements, width, height, depth = 0, budget = intArrayOf(0))
        val id = "a${snapshotSeq.incrementAndGet()}"
        lastElements = elements
        lastSnapshotId = id
        // Full window trees for extract/dialog/query/collect: rebuild from a
        // fresh read so nodes in these trees carry the same refs as elements.
        val windows = buildWindows(svc, elements, width, height)
        ScreenSnapshot(
            snapshotId = id,
            packageName = rootPkg,
            elements = elements,
            width = width,
            height = height,
            hasWindow = true,
            windows = windows,
        )
    }

    /**
     * Build [UiWindowTree]s from `svc.windows`. Each node that matches a
     * collected element (same bounds+role) carries that element's ref;
     * bounds are normalized 0–999 as core expects for tree nodes.
     */
    private fun buildWindows(
        svc: AccessibilityService,
        elements: List<UiElement>,
        width: Int,
        height: Int,
    ): List<UiWindowTree> {
        val byBounds = elements.associateBy { it.bounds.joinToString(",") }
        val out = mutableListOf<UiWindowTree>()
        runCatching {
            val ws = svc.windows ?: return out
            ws.forEachIndexed { idx, w ->
                // IMP-139: read w.root once. treeNode() owns (recycles) the
                // node it reads; a second w.root below would leak a fresh
                // node and read packageName from a different instance.
                val rootNode = runCatching { w.root }.getOrNull()
                val winPkg = rootNode?.let { runCatching { it.packageName?.toString() }.getOrNull() }
                val nodes = if (rootNode != null) {
                    val list = mutableListOf<UiTreeNode>()
                    treeNode(rootNode, elements, byBounds, width, height, depth = 0, budget = intArrayOf(0))?.let { list += it }
                    list
                } else emptyList()
                out += UiWindowTree(
                    id = w.id,
                    type = windowType(w),
                    layer = w.layer ?: idx,
                    title = runCatching { w.title?.toString() }.getOrNull(),
                    packageName = winPkg,
                    active = runCatching { w.isActive }.getOrDefault(false),
                    focused = runCatching { w.isFocused }.getOrDefault(false),
                    nodes = nodes,
                )
            }
        }
        return out.sortedByDescending { it.layer }
    }

    @Suppress("DEPRECATION")
    private fun windowType(w: android.view.accessibility.AccessibilityWindowInfo): String = when (w.type) {
        android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION -> "application"
        android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "input_method"
        android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM -> "system"
        android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "accessibility_overlay"
        else -> "other"
    }

    private fun treeNode(
        node: AccessibilityNodeInfo,
        elements: List<UiElement>,
        byBounds: Map<String, UiElement>,
        width: Int,
        height: Int,
        depth: Int,
        budget: IntArray,
    ): UiTreeNode? {
        // IMP-139: single-owner contract. This function owns [node] and
        // recycles it exactly once in the finally below — after every
        // property (including roleOf/isWheelNode reads and children) has
        // been captured. Reading a recycled node throws
        // IllegalStateException on API <=33.
        try {
            // IMP-026: cap depth/nodes so a deep WebView tree cannot ANR the
            // accessibility callback thread.
            budget[0]++
            if (depth > MAX_TREE_DEPTH || budget[0] > MAX_TREE_NODES) return null
            val b = Rect()
            node.getBoundsInScreen(b)
            val pxBounds = listOf(b.left, b.top, b.right, b.bottom)
            val el = byBounds[pxBounds.joinToString(",")]
            val norm = listOf(
                normalize(b.left, width), normalize(b.top, height),
                normalize(b.right, width), normalize(b.bottom, height),
            )
            val text = node.text?.toString()?.takeIf(String::isNotBlank)
            val desc = node.contentDescription?.toString()?.takeIf(String::isNotBlank)
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                @Suppress("DEPRECATION") node.hintText?.toString()?.takeIf(String::isNotBlank)
            } else null
            val secret = node.isPassword
            val role = roleOf(node)
            val resourceId = node.viewIdResourceName
            val clickable = node.isClickable
            val className = node.className?.toString().orEmpty()
            val editable = node.isEditable || className.contains("EditText")
            val scrollable = node.isScrollable
            val checkable = node.isCheckable
            val checked = node.isChecked
            val selected = node.isSelected
            val enabled = node.isEnabled
            val focused = node.isFocused
            val wheel = isWheelNode(node)
            val longClickable = node.isLongClickable
            val children = mutableListOf<UiTreeNode>()
            for (i in 0 until node.childCount) {
                // Once over budget, do not even fetch children: stop expanding.
                if (budget[0] > MAX_TREE_NODES) break
                // treeNode recycles the child it reads (IMP-139) — do not
                // recycle again here.
                val child = node.getChild(i) ?: continue
                treeNode(child, elements, byBounds, width, height, depth + 1, budget)?.let { children += it }
            }
            return UiTreeNode(
                role = role,
                bounds = norm,
                ref = el?.ref,
                text = if (secret) null else text,
                description = if (secret) null else desc,
                hintText = if (secret) null else hint,
                resourceId = resourceId,
                clickable = clickable,
                editable = editable,
                scrollable = scrollable,
                checkable = checkable,
                checked = checked,
                selected = selected,
                enabled = enabled,
                focused = focused,
                secret = secret,
                wheel = wheel,
                longClickable = longClickable,
                children = children,
            )
        } finally {
            runCatching { node.recycle() }
        }
    }

    // IMP-139: reads [node] but never recycles it — caller (treeNode) owns
    // the node and recycles it once in finally, after this returns.
    private fun isWheelNode(node: AccessibilityNodeInfo): Boolean {
        val cls = node.className?.toString().orEmpty()
        if (cls.contains("NumberPicker") || cls.contains("Picker") || cls.contains("Wheel")) return true
        // A scrollable container whose children are mostly short numeric labels looks like a wheel.
        if (!node.isScrollable || node.childCount == 0) return false
        var numeric = 0
        var total = 0
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val t = child.text?.toString()?.trim().orEmpty()
            if (t.isNotEmpty()) {
                total++
                if (t.all { it.isDigit() || it == '-' || it == ',' || it == '.' }) numeric++
            }
            child.recycle()
        }
        return total >= 2 && numeric >= (total * 2) / 3
    }

    private fun walk(
        node: AccessibilityNodeInfo,
        out: MutableList<UiElement>,
        width: Int,
        height: Int,
        depth: Int,
        budget: IntArray,
    ) {
        // IMP-139: single-owner — walk() recycles [node] exactly once in
        // finally, after every property read. Callers must not recycle again.
        try {
            // IMP-026: cap depth/nodes so a deep WebView tree cannot ANR the
            // accessibility callback thread.
            budget[0]++
            if (depth > MAX_TREE_DEPTH || budget[0] > MAX_TREE_NODES) return
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            val supported = node.isVisibleToUser || node.isClickable || node.isFocusable
            if (supported && (bounds.right > bounds.left || bounds.width() > 0)) {
                val label = nodeLabel(node)
                val className = node.className?.toString().orEmpty()
                val editable = className.contains("EditText") ||
                    node.isEditable || node.isPassword
                val ref = "e${out.size}"
                val states = mutableSetOf<String>()
                if (node.isChecked) states += UiStates.CHECKED
                if (node.isSelected) states += UiStates.SELECTED
                if (!node.isEnabled) states += UiStates.DISABLED
                out += UiElement(
                    ref = ref,
                    role = roleOf(node),
                    name = label,
                    centerX = (bounds.left + bounds.right) / 2,
                    centerY = (bounds.top + bounds.bottom) / 2,
                    bounds = listOf(bounds.left, bounds.top, bounds.right, bounds.bottom),
                    resourceId = node.viewIdResourceName,
                    clickable = node.isClickable,
                    editable = editable,
                    scrollable = node.isScrollable,
                    focused = node.isFocused,
                    secret = node.isPassword,
                    states = states,
                    hint = node.hintText?.toString()?.trim().isNullOrEmpty() == false &&
                        node.text.isNullOrBlank(),
                    placeholder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        @Suppress("DEPRECATION") node.hintText?.toString()
                    } else null,
                    searchField = className.contains("Search"),
                    longClickable = node.isLongClickable,
                )
            }
            for (i in 0 until node.childCount) {
                if (budget[0] > MAX_TREE_NODES) break
                // walk() recycles the child it reads (IMP-139).
                node.getChild(i)?.let { walk(it, out, width, height, depth + 1, budget) }
            }
        } finally {
            runCatching { node.recycle() }
        }
    }

    private fun nodeLabel(node: AccessibilityNodeInfo): String {
        val text = node.text?.toString()?.trim().orEmpty()
        if (text.isNotEmpty()) return text
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        if (desc.isNotEmpty()) return desc
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            @Suppress("DEPRECATION") node.hintText?.toString()?.trim().orEmpty()
        } else ""
        return hint
    }

    private fun roleOf(node: AccessibilityNodeInfo): String {
        val cls = node.className?.toString().orEmpty()
        return when {
            node.isPassword -> "password"
            cls.contains("EditText") || node.isEditable -> "textbox"
            cls.contains("Button") -> "button"
            cls.contains("ImageButton") -> "button"
            cls.contains("ImageView") -> "image"
            cls.contains("Switch") || cls.contains("ToggleButton") || cls.contains("CheckBox") -> "switch"
            cls.contains("SeekBar") -> "slider"
            cls.contains("Spinner") -> "combobox"
            node.isClickable -> "button"
            cls.contains("TextView") -> "text"
            else -> "element"
        }
    }

    // IMP-025: delegate to ScreenAccessibility.takeMainScreenshot(), which
    // hands back a safe ARGB_8888 copy (the HARDWARE source is recycled
    // there) and handles the 1s screenshot interval. PNG compression is
    // the expensive part (100-400ms), so it runs on Dispatchers.Default,
    // never on Main; the caller-owned bitmap is always recycled.
    override suspend fun screenshotPng(): ByteArray? {
        val shot = ScreenAccessibility.instance.value?.takeMainScreenshot() ?: return null
        if (shot !is ScreenAccessibility.MainShot.Ok) return null
        val bitmap = shot.bitmap
        return try {
            withContext(Dispatchers.Default) {
                val out = ByteArrayOutputStream()
                val ok = bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                if (ok) out.toByteArray() else null
            }
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    // ------------------------------------------------------------------ act

    private fun findNode(service: AccessibilityService, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val root = service.rootInActiveWindow ?: return null
        val found = findIn(root, predicate)
        if (found == null) root.recycle()
        return found
    }

    private fun findIn(node: AccessibilityNodeInfo, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (predicate(node)) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val hit = findIn(child, predicate)
            if (hit != null) {
                node.recycle()
                return hit
            }
            child.recycle()
        }
        return null
    }

    private fun resolveBounds(ref: String, snapshotId: String?): List<Int>? =
        // IMP-140: a tap/text/scroll against a stale snapshot must expire,
        // not act on whatever element now reuses the ref. Blank or
        // mismatched snapshot ids are stale by definition.
        ActionResult.resolveRefBounds(lastElements, lastSnapshotId, ref, snapshotId)

    /**
     * The live node for [bounds]: exact-bounds match first; when the layout
     * shifted since the snapshot (scroll, animation, resize), the smallest
     * interactive node containing the snapshot centre instead. Tapping the
     * snapshot centre blind would miss; this follows the target.
     */
    private fun nodeAtBounds(svc: AccessibilityService, bounds: List<Int>): AccessibilityNodeInfo? {
        findNode(svc) { n ->
            val b = Rect(); n.getBoundsInScreen(b)
            b.left == bounds[0] && b.top == bounds[1] && b.right == bounds[2] && b.bottom == bounds[3]
        }?.let { return it }
        val cx = (bounds[0] + bounds[2]) / 2
        val cy = (bounds[1] + bounds[3]) / 2
        return findNode(svc) { n ->
            if (!n.isVisibleToUser) return@findNode false
            if (!n.isClickable && !n.isEditable && !n.isFocusable) return@findNode false
            val b = Rect(); n.getBoundsInScreen(b)
            b.width() > 0 && b.height() > 0 && cx in b.left until b.right && cy in b.top until b.bottom
        }
    }

    /** Centre of a live node's current bounds (computed before any action stales it). */
    private fun liveCentre(node: AccessibilityNodeInfo, fallback: List<Int>): Pair<Int, Int> {
        val b = Rect(); node.getBoundsInScreen(b)
        return if (b.width() > 0 && b.height() > 0) ((b.left + b.right) / 2) to ((b.top + b.bottom) / 2)
        else ((fallback[0] + fallback[2]) / 2) to ((fallback[1] + fallback[3]) / 2)
    }

    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
        val svc = service() ?: return noService()
        val bounds = resolveBounds(ref, snapshotId) ?: return ActionResult.Failed("ref_expired")
        return withContext(Dispatchers.Main) {
            val node = nodeAtBounds(svc, bounds) ?: return@withContext ActionResult.Failed("ref_expired")
            val (x, y) = liveCentre(node, bounds)
            val clicked = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            node.recycle()
            if (clicked) ActionResult.Ok(changed = null)
            else if (svc.dispatchGesture(stationaryPath(x, y, 80L), null, null)) ActionResult.Ok(changed = null)
            else ActionResult.Failed("tap_failed")
        }
    }

    override suspend fun tapXY(x: Int, y: Int): ActionResult {
        val svc = service() ?: return noService()
        return withContext(Dispatchers.Main) {
            if (svc.dispatchGesture(gesturePath(x, y, x, y, 80L), null, null)) ActionResult.Ok() else ActionResult.Failed("tap_failed")
        }
    }

    override suspend fun doubleTapRef(ref: String, snapshotId: String): ActionResult {
        val svc = service() ?: return noService()
        val bounds = resolveBounds(ref, snapshotId) ?: return ActionResult.Failed("ref_expired")
        return withContext(Dispatchers.Main) {
            // Follow the live layout like tapRef instead of the snapshot centre.
            val live = nodeAtBounds(svc, bounds)
            val (x, y) = live?.let { liveCentre(it, bounds).also { _ -> it.recycle() } }
                ?: ((bounds[0] + bounds[2]) / 2) to ((bounds[1] + bounds[3]) / 2)
            // Two quick stationary strokes; continueOnBeforeLift keeps the gap inside the double-tap window.
            val path = android.graphics.Path().apply { moveTo(x.toFloat(), y.toFloat()) }
            val desc = android.accessibilityservice.GestureDescription.Builder()
                .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 60L, true))
                .build()
            if (!svc.dispatchGesture(desc, null, null)) return@withContext ActionResult.Failed("tap_failed")
            delay(60)
            if (svc.dispatchGesture(stationaryPath(x, y, 60L), null, null)) ActionResult.Ok() else ActionResult.Failed("tap_failed")
        }
    }

    override suspend fun doubleTapXY(x: Int, y: Int): ActionResult {
        val svc = service() ?: return noService()
        return withContext(Dispatchers.Main) {
            if (!svc.dispatchGesture(stationaryPath(x, y, 60L), null, null)) return@withContext ActionResult.Failed("tap_failed")
            delay(60)
            if (svc.dispatchGesture(stationaryPath(x, y, 60L), null, null)) ActionResult.Ok() else ActionResult.Failed("tap_failed")
        }
    }

    override suspend fun longPressRef(ref: String, snapshotId: String, holdMs: Long): ActionResult {
        val svc = service() ?: return noService()
        val bounds = resolveBounds(ref, snapshotId) ?: return ActionResult.Failed("ref_expired")
        return withContext(Dispatchers.Main) {
            val node = nodeAtBounds(svc, bounds)
            val (x, y) = node?.let { liveCentre(it, bounds) } ?: ((bounds[0] + bounds[2]) / 2) to ((bounds[1] + bounds[3]) / 2)
            val held = node?.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) == true
            node?.recycle()
            if (held) return@withContext ActionResult.Ok()
            if (svc.dispatchGesture(stationaryPath(x, y, holdMs.coerceIn(300L, 5_000L)), null, null)) ActionResult.Ok()
            else ActionResult.Failed("long_press_failed")
        }
    }

    override suspend fun longPressXY(x: Int, y: Int, holdMs: Long): ActionResult {
        val svc = service() ?: return noService()
        return withContext(Dispatchers.Main) {
            if (svc.dispatchGesture(stationaryPath(x, y, holdMs.coerceIn(300L, 5_000L)), null, null)) ActionResult.Ok()
            else ActionResult.Failed("long_press_failed")
        }
    }

    override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult {
        val svc = service() ?: return noService()
        return withContext(Dispatchers.Main) {
            val root = svc.rootInActiveWindow ?: return@withContext ActionResult.Failed("no_window")
            // IMP-140: a ref with a blank snapshot id is stale by
            // definition — refuse instead of acting on whatever node now
            // reuses the ref. (A null ref still targets the focused field.)
            val expired = ref != null && !ActionResult.refIsFresh(lastSnapshotId, snapshotId)
            if (expired) {
                root.recycle()
                return@withContext ActionResult.Failed("ref_expired")
            }
            val target = (ref?.let { r ->
                val bounds = resolveBounds(r, snapshotId)
                bounds?.let { b -> nodeAtBounds(svc, b) }
            }) ?: focusedEditable(root)
            if (target == null) {
                root.recycle()
                return@withContext ActionResult.Failed("type_failed", "No editable field is focused; tap the field first.")
            }
            try {
                target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            } catch (_: Exception) { /* focus is best-effort */ }
            val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
            val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (ok) {
                val readBack = readNodeText(target)
                val verification = when {
                    readBack == null -> Verification.UNKNOWN
                    readBack == text -> Verification.MATCH
                    else -> Verification.MISMATCH
                }
                val secret = target.isPassword
                target.recycle()
                root.recycle()
                return@withContext ActionResult.Ok(secret = secret, verification = verification)
            }
            // Clipboard-paste fallback (works on fields that refuse ACTION_SET_TEXT).
            val pasted = A11yHelpers.pasteInto(appContext, target, text)
            val secret = target.isPassword
            val readBack = if (pasted) readNodeText(target) else null
            target.recycle()
            root.recycle()
            if (pasted) {
                val verification = when {
                    readBack == null -> Verification.UNKNOWN
                    readBack == text -> Verification.MATCH
                    else -> Verification.MISMATCH
                }
                ActionResult.Ok(secret = secret, verification = verification, hint = "typed via clipboard paste")
            } else {
                ActionResult.Failed("type_failed")
            }
        }
    }

    private fun readNodeText(node: AccessibilityNodeInfo): String? =
        runCatching { node.text?.toString() }.getOrNull()

    override suspend fun clearText(ref: String?, snapshotId: String?): ActionResult = typeText(ref, snapshotId, "")

    override suspend fun typeAt(x: Int, y: Int, text: String): ActionResult {
        val svc = service() ?: return noService()
        return withContext(Dispatchers.Main) {
            if (!svc.dispatchGesture(stationaryPath(x, y, 80L), null, null)) return@withContext ActionResult.Failed("tap_failed")
            delay(250)
            // Prefer the focused editable; fall back to a paste into the node under the point.
            val root = svc.rootInActiveWindow ?: return@withContext ActionResult.Failed("no_window")
            val focused = focusedEditable(root)
            if (focused != null) {
                val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
                val ok = focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                val readBack = if (ok) readNodeText(focused) else null
                val secret = focused.isPassword
                focused.recycle(); root.recycle()
                if (ok) {
                    val v = when { readBack == null -> Verification.UNKNOWN; readBack == text -> Verification.MATCH; else -> Verification.MISMATCH }
                    return@withContext ActionResult.Ok(secret = secret, verification = v)
                }
            } else {
                focused?.recycle()
            }
            // No focused editable: try paste into the node at (x,y).
            val node = findNode(svc) { n ->
                val b = Rect(); n.getBoundsInScreen(b); x in b.left..b.right && y in b.top..b.bottom
            }
            val pasted = node != null && A11yHelpers.pasteInto(appContext, node, text)
            val secret = node?.isPassword == true
            val readBack = if (pasted) node?.let { readNodeText(it) } else null
            node?.recycle(); root.recycle()
            if (pasted) {
                val v = when { readBack == null -> Verification.UNKNOWN; readBack == text -> Verification.MATCH; else -> Verification.MISMATCH }
                if (v == Verification.MISMATCH) ActionResult.Failed("point_not_typed")
                else ActionResult.Ok(secret = secret, verification = v, hint = "typed via clipboard paste")
            } else {
                ActionResult.Failed("point_not_typed", "That point does not look like an editable field.")
            }
        }
    }

    override suspend fun clearAt(x: Int, y: Int): ActionResult = typeAt(x, y, "")

    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ActionResult {
        val svc = service() ?: return noService()
        // IMP-140: a ref with a blank or stale snapshot id must expire,
        // not scroll whatever node now reuses the ref (matches tapRef/typeText).
        if (ref != null && !ActionResult.refIsFresh(lastSnapshotId, snapshotId)) return ActionResult.Failed("ref_expired")
        val metrics = appContext.resources.displayMetrics
        val cx = (ref?.let { resolveBounds(it, snapshotId) }?.let { (it[0] + it[2]) / 2 })
            ?: (metrics.widthPixels / 2)
        val fromY = if (down) (metrics.heightPixels * 0.7).toInt() else (metrics.heightPixels * 0.3).toInt()
        val toY = if (down) (metrics.heightPixels * 0.3).toInt() else (metrics.heightPixels * 0.7).toInt()
        return withContext(Dispatchers.Main) {
            // Prefer ACTION_SCROLL_* on the resolved node; gesture fallback.
            val bounds = ref?.let { resolveBounds(it, snapshotId) }
            if (bounds != null) {
                val node = nodeAtBounds(svc, bounds)
                val act = if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                val ok = node?.performAction(act) == true
                node?.recycle()
                if (ok) return@withContext ActionResult.Ok()
            }
            if (svc.dispatchGesture(gesturePath(cx, fromY, cx, toY, 350L), null, null)) ActionResult.Ok() else ActionResult.Failed("scroll_failed")
        }
    }

    override suspend fun idleScroll(fraction: Double): Boolean {
        val svc = service() ?: return false
        val metrics = appContext.resources.displayMetrics
        val cx = metrics.widthPixels / 2
        val fromY = (metrics.heightPixels * 0.6).toInt()
        val dist = (metrics.heightPixels * fraction.coerceIn(-1.0, 1.0) * 0.4).toInt()
        val toY = (fromY - dist).coerceIn(0, metrics.heightPixels)
        return withContext(Dispatchers.Main) {
            runCatching { svc.dispatchGesture(gesturePath(cx, fromY, cx, toY, 450L), null, null) }.getOrDefault(false)
        }
    }

    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult {
        val svc = service() ?: return noService()
        return withContext(Dispatchers.Main) {
            if (svc.dispatchGesture(gesturePath(x1, y1, x2, y2, durationMs.coerceIn(50L, 5_000L)), null, null)) ActionResult.Ok() else ActionResult.Failed("swipe_failed")
        }
    }

    override suspend fun gesture(paths: List<List<Pair<Int, Int>>>, durationMs: Long): ActionResult {
        val svc = service() ?: return noService()
        if (paths.isEmpty()) return ActionResult.Failed("invalid_gesture")
        return withContext(Dispatchers.Main) {
            val builder = android.accessibilityservice.GestureDescription.Builder()
            for (path in paths) {
                if (path.size < 2) return@withContext ActionResult.Failed("invalid_gesture")
                val ap = android.graphics.Path()
                ap.moveTo(path.first().first.toFloat(), path.first().second.toFloat())
                for (p in path.drop(1)) ap.lineTo(p.first.toFloat(), p.second.toFloat())
                builder.addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(ap, 0, durationMs.coerceIn(50L, 5_000L)))
            }
            if (svc.dispatchGesture(builder.build(), null, null)) ActionResult.Ok() else ActionResult.Failed("gesture_failed")
        }
    }

    override suspend fun back(): ActionResult {
        val svc = service() ?: return noService()
        return withContext(Dispatchers.Main) {
            if (svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) ActionResult.Ok() else ActionResult.Failed("back_failed")
        }
    }

    override suspend fun pressKey(keyCode: Int): ActionResult {
        val svc = service() ?: return noService()
        // Device keys go through AudioManager; navigation/editing keys need an IME or a focused node.
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_STOP -> {
                return if (dispatchMediaKey(keyCode)) ActionResult.Ok() else ActionResult.Failed("key_failed")
            }
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                return withContext(Dispatchers.Main) {
                    val root = svc.rootInActiveWindow ?: return@withContext ActionResult.Failed("no_window")
                    val focused = focusedEditable(root) ?: focusedNode(root)
                    val ok = focused != null && A11yHelpers.imeEnter(focused)
                    focused?.recycle(); root.recycle()
                    if (ok) ActionResult.Ok()
                    else ActionResult.Failed("key_unsupported", "Enter needs a focused field that accepts IME enter; this screen does not.")
                }
            }
            KeyEvent.KEYCODE_BACK -> return back()
            KeyEvent.KEYCODE_HOME -> return withContext(Dispatchers.Main) {
                if (svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)) ActionResult.Ok() else ActionResult.Failed("key_failed")
            }
            KeyEvent.KEYCODE_APP_SWITCH -> return withContext(Dispatchers.Main) {
                if (svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)) ActionResult.Ok() else ActionResult.Failed("key_failed")
            }
            KeyEvent.KEYCODE_NOTIFICATION -> return withContext(Dispatchers.Main) {
                if (svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)) ActionResult.Ok() else ActionResult.Failed("key_failed")
            }
            KeyEvent.KEYCODE_MENU -> return withContext(Dispatchers.Main) {
                if (svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)) ActionResult.Ok()
                else ActionResult.Failed("key_failed")
            }
        }
        // DPAD / DEL / TAB / SPACE / ESCAPE / PAGE / MOVE_* : move focus or act on the focused node.
        return withContext(Dispatchers.Main) {
            val root = svc.rootInActiveWindow ?: return@withContext ActionResult.Failed("no_window")
            val focused = focusedNode(root)
            if (focused == null) {
                root.recycle()
                return@withContext ActionResult.Failed("key_unsupported", "No focused element to send this key to.")
            }
            val ok = when (keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER -> focused.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                KeyEvent.KEYCODE_DEL -> {
                    val cur = focused.text?.toString().orEmpty()
                    if (cur.isEmpty()) false
                    else {
                        val args = Bundle().apply {
                            putCharSequence(
                                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                                cur.dropLast(1),
                            )
                        }
                        focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    }
                }
                KeyEvent.KEYCODE_FORWARD_DEL -> {
                    val cur = focused.text?.toString().orEmpty()
                    if (cur.isEmpty()) false
                    else {
                        val args = Bundle().apply {
                            putCharSequence(
                                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                                cur.drop(1),
                            )
                        }
                        focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    }
                }
                KeyEvent.KEYCODE_SPACE -> {
                    val cur = focused.text?.toString().orEmpty()
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, cur + " ")
                    }
                    focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                }
                KeyEvent.KEYCODE_TAB -> focused.performAction(AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY) ||
                    moveFocus(svc, next = true)
                KeyEvent.KEYCODE_DPAD_UP -> moveFocus(svc, next = false, up = true)
                KeyEvent.KEYCODE_DPAD_DOWN -> moveFocus(svc, next = true)
                KeyEvent.KEYCODE_DPAD_LEFT -> focused.performAction(AccessibilityNodeInfo.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY)
                KeyEvent.KEYCODE_DPAD_RIGHT -> focused.performAction(AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY)
                KeyEvent.KEYCODE_ESCAPE -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                KeyEvent.KEYCODE_PAGE_UP -> focused.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                KeyEvent.KEYCODE_PAGE_DOWN -> focused.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                KeyEvent.KEYCODE_MOVE_HOME -> focused.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                KeyEvent.KEYCODE_MOVE_END -> focused.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                else -> false
            }
            focused.recycle(); root.recycle()
            if (ok) ActionResult.Ok()
            else ActionResult.Failed("key_unsupported", "This key cannot be sent to the focused element by the accessibility service.")
        }
    }

    private fun dispatchMediaKey(keyCode: Int): Boolean {
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
                true
            } else false
        }.getOrDefault(false)
    }

    private fun focusedNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (root.isFocused) return root
        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            val hit = focusedNode(child)
            if (hit != null) {
                root.recycle()
                return hit
            }
            child.recycle()
        }
        return null
    }

    private fun moveFocus(svc: AccessibilityService, next: Boolean, up: Boolean = false): Boolean {
        val root = svc.rootInActiveWindow ?: return false
        val focused = focusedNode(root)
        focused?.recycle()
        root.recycle()
        return false // a11y has no reliable "next focusable" verb; report honestly via caller
    }

    override suspend fun openApp(packageName: String, cold: Boolean): ActionResult {
        val intent = packageManager.getLaunchIntentForPackage(packageName)
            ?: return ActionResult.Failed("app_not_found")
        if (cold) {
            runCatching {
                appContext.packageManager.getPackageInfo(packageName, 0)
            }
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return runCatching {
            appContext.startActivity(intent)
            ActionResult.Ok()
        }.getOrDefault(ActionResult.Failed("open_failed"))
    }

    override suspend fun openAppCopy(packageName: String, userId: Int, cold: Boolean): ActionResult =
        ActionResult.Failed("unsupported")

    // P26 honest Unsupported: Shiina's awaitAppFree waits on its virtual-
    // display reservation registry (checkOtherTasks gate in AppOpening.kt)
    // and only matters when openApp can fail with APP_IN_USE_BY_OTHER_TASK.
    // This main-screen port has no displays/reservations and openApp above
    // never returns in-use, so there is nothing to wait for; runs are
    // serialised by ChatLoopRunner's PhoneSeats gate instead. Delegating
    // to core TaskCenter.awaitApp would need a shared app-side TaskCenter
    // instance in the host - named follow-up, not faked here.
    override suspend fun awaitAppFree(packageName: String, userId: Int?, timeoutMs: Long): com.example.shiina.core.screen.uistate.AppWait =
        com.example.shiina.core.screen.uistate.AppWait.Unsupported

    // ------------------------------------------------------ open link / share

    override suspend fun openLink(action: String?, uri: String?, packageName: String?): ActionResult {
        val intent: Intent?
        if (action != null) {
            intent = Intent(action)
            val target = uri?.removePrefix("package:")
            if (target != null) intent.data = Uri.parse("package:$target")
        } else {
            if (uri.isNullOrBlank()) return ActionResult.Failed("invalid_link")
            intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri))
            if (packageName != null) intent.setPackage(packageName)
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (packageName == null && action == null) {
            val resolved = runCatching { appContext.packageManager.queryIntentActivities(intent, 0) }.getOrNull()
            if (resolved.isNullOrEmpty()) return ActionResult.Failed("link_unresolved")
        } else {
            val resolved = runCatching { appContext.packageManager.resolveActivity(intent, 0) }.getOrNull()
            if (resolved == null && action == null) return ActionResult.Failed("link_unresolved")
        }
        return runCatching {
            appContext.startActivity(intent)
            ActionResult.Ok()
        }.getOrElse { ActionResult.Failed("link_unresolved", it.message) }
    }

    override suspend fun shareText(packageName: String, text: String): ActionResult {
        if (!providerWorks()) return ActionResult.Failed("cannot_share", "Sharing is not set up on this device.")
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            setPackage(packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return launchShare(intent, packageName, expectChooser = true)
    }

    override val canShareAudio: Boolean get() = providerWorks()
    override val canShareImage: Boolean get() = providerWorks()
    override val canShareVideo: Boolean get() = providerWorks()

    override suspend fun shareAudio(packageName: String, path: String, text: String?): ActionResult =
        shareFile(packageName, path, text, "audio/*")

    override suspend fun shareImage(packageName: String, path: String, text: String?): ActionResult =
        shareFile(packageName, path, text, "image/*")

    override suspend fun shareVideo(packageName: String, path: String, text: String?): ActionResult =
        shareFile(packageName, path, text, "video/*")

    private fun shareFile(packageName: String, path: String, text: String?, mime: String): ActionResult {
        if (!providerWorks()) return ActionResult.Failed("cannot_share", "Sharing is not set up on this device.")
        val file = workspaceFile(path) ?: return ActionResult.Failed("cannot_share", "That file is not available to share.")
        val uri = runCatching {
            FileProvider.getUriForFile(appContext, appContext.packageName + ".fileprovider", file)
        }.getOrNull() ?: return ActionResult.Failed("cannot_share", "That file cannot be shared.")
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            text?.let { putExtra(Intent.EXTRA_TEXT, it) }
            setPackage(packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return launchShare(intent, packageName, expectChooser = false)
    }

    private fun launchShare(intent: Intent, packageName: String, expectChooser: Boolean): ActionResult {
        val resolved = runCatching { appContext.packageManager.queryIntentActivities(intent, 0) }.getOrNull()
        if (resolved.isNullOrEmpty()) return ActionResult.Failed("cannot_share")
        return runCatching {
            appContext.startActivity(intent)
            ActionResult.Ok()
        }.getOrElse { ActionResult.Failed("cannot_share", it.message) }
    }

    /** True only when our FileProvider is actually declared and resolvable. */
    private fun providerWorks(): Boolean {
        val authority = appContext.packageName + ".fileprovider"
        return runCatching {
            appContext.packageManager.resolveContentProvider(authority, 0) != null
        }.getOrDefault(false)
    }

    /** Map a `/workspace/...` sandbox path to a real file under filesDir/workspace. */
    private fun workspaceFile(path: String): File? {
        val rel = path.removePrefix("/workspace/").removePrefix("/workspace")
        if (rel.isBlank() || rel.split('/').any { it == ".." || it == "." }) return null
        val roots = listOf(
            File(appContext.filesDir, "workspace"),
            File(appContext.filesDir, "sandbox/workspace"),
            File(appContext.cacheDir, "workspace"),
        )
        for (root in roots) {
            val f = File(root, rel)
            if (f.exists() && f.isFile) {
                // Refuse symlink escapes outside the root. IMP-146: the
                // separator matters — bare startsWith(canonRoot) also
                // admits a sibling like `workspace2/secret` whose path
                // merely shares the `workspace` prefix.
                val canonRoot = root.canonicalPath
                val canonFile = f.canonicalPath
                if (canonFile == canonRoot || canonFile.startsWith(canonRoot + File.separator)) return f
            }
        }
        // Fallback: treat path relative to filesDir (sandbox ports store under filesDir).
        val direct = File(appContext.filesDir, rel)
        val canonFiles = appContext.filesDir.canonicalPath
        val canonDirect = direct.canonicalPath
        if (direct.exists() && direct.isFile &&
            (canonDirect == canonFiles || canonDirect.startsWith(canonFiles + File.separator))) {
            return direct
        }
        return null
    }

    // ------------------------------------------------------- system actions

    override suspend fun systemAction(action: SystemAction): SystemActionResult {
        // Next-alarm-before for verification (clock tools read next alarm via AlarmManager).
        val before = nextAlarmMs()
        val readable = before != null || runCatching {
            val am = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            am != null
        }.getOrDefault(false)
        return when (action) {
            is SystemAction.SetAlarm -> {
                val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, action.hour)
                    putExtra(AlarmClock.EXTRA_MINUTES, action.minute)
                    action.label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) }
                    if (action.days.isNotEmpty()) {
                        putExtra(AlarmClock.EXTRA_DAYS, java.util.ArrayList(action.days))
                    }
                    action.vibrate?.let { putExtra(AlarmClock.EXTRA_VIBRATE, it) }
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val handled = resolvePackage(intent)
                if (handled == null) {
                    SystemActionResult(ActionResult.Failed(SystemActionResult.NOT_SUPPORTED), alarmReadable = readable)
                } else {
                    val res = runCatching {
                        appContext.startActivity(intent)
                        ActionResult.Ok()
                    }.getOrElse { ActionResult.Failed("launch_failed", it.message) }
                    SystemActionResult(
                        result = res,
                        handledBy = handled,
                        nextAlarmBefore = before,
                        nextAlarmAfter = nextAlarmMs(),
                        alarmReadable = readable,
                    )
                }
            }
            is SystemAction.SetTimer -> {
                val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                    putExtra(AlarmClock.EXTRA_LENGTH, action.seconds)
                    action.label?.let { putExtra(AlarmClock.EXTRA_MESSAGE, it) }
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val handled = resolvePackage(intent)
                if (handled == null) {
                    SystemActionResult(ActionResult.Failed(SystemActionResult.NOT_SUPPORTED))
                } else {
                    val res = runCatching {
                        appContext.startActivity(intent)
                        ActionResult.Ok()
                    }.getOrElse { ActionResult.Failed("launch_failed", it.message) }
                    SystemActionResult(result = res, handledBy = handled)
                }
            }
            SystemAction.ShowAlarms -> {
                val intent = Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val handled = resolvePackage(intent)
                if (handled == null) {
                    SystemActionResult(ActionResult.Failed(SystemActionResult.NOT_SUPPORTED))
                } else {
                    val res = runCatching {
                        appContext.startActivity(intent)
                        ActionResult.Ok()
                    }.getOrElse { ActionResult.Failed("launch_failed", it.message) }
                    SystemActionResult(result = res, handledBy = handled, showing = true)
                }
            }
            is SystemAction.AddCalendarEvent -> {
                // Single event: open the prefilled calendar UI (core keeps save with the model).
                // Uses INSERT action which needs no WRITE_CALENDAR permission.
                if (!hasCalendarWriter()) {
                    // Still try the intent; the calendar app may offer itself without permission.
                }
                val intent = Intent(Intent.ACTION_INSERT).apply {
                    data = CalendarContract.Events.CONTENT_URI
                    putExtra(CalendarContract.Events.TITLE, action.title)
                    putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, action.beginMs)
                    action.endMs?.let { putExtra(CalendarContract.EXTRA_EVENT_END_TIME, it) }
                    if (action.allDay) putExtra(CalendarContract.Events.ALL_DAY, true)
                    action.location?.let { putExtra(CalendarContract.Events.EVENT_LOCATION, it) }
                    action.description?.let { putExtra(CalendarContract.Events.DESCRIPTION, it) }
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val handled = resolvePackage(intent)
                if (handled == null) {
                    SystemActionResult(ActionResult.Failed(SystemActionResult.NOT_SUPPORTED))
                } else {
                    val res = runCatching {
                        appContext.startActivity(intent)
                        ActionResult.Ok()
                    }.getOrElse { ActionResult.Failed("launch_failed", it.message) }
                    SystemActionResult(result = res, handledBy = handled, showing = true)
                }
            }
        }
    }

    private fun resolvePackage(intent: Intent): String? =
        runCatching { appContext.packageManager.resolveActivity(intent, 0)?.activityInfo?.packageName }
            .getOrNull()

    private fun hasCalendarWriter(): Boolean {
        return runCatching {
            val intent = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
            appContext.packageManager.resolveActivity(intent, 0) != null
        }.getOrDefault(false)
    }

    private fun nextAlarmMs(): Long? {
        // AlarmManager.getNextAlarmClock() needs no permission on modern Android for our own alarms;
        // for other apps' alarms it may return null — that is honest (alarmReadable only gates the check).
        return runCatching {
            val am = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                am.nextAlarmClock?.triggerTime
            } else null
        }.getOrNull()
    }

    override suspend fun bulkCalendarInsert(events: List<SystemAction.AddCalendarEvent>): SystemActionResult {
        // Direct provider write needs WRITE_CALENDAR. Without it, fail honestly — never claim inserted.
        val granted = runCatching {
            appContext.checkSelfPermission(android.Manifest.permission.WRITE_CALENDAR) ==
                PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (!granted) {
            return SystemActionResult(ActionResult.Failed("permission_denied", "Calendar write permission is not granted."))
        }
        // Granted: insert via ContentResolver with all-day UTC handling already in begin/end ms.
        val uris = mutableListOf<String>()
        for (ev in events) {
            val uri = runCatching {
                insertCalendarEvent(ev)
            }.getOrNull() ?: return SystemActionResult(
                ActionResult.Failed("calendar_write_unconfirmed"),
                eventUris = uris,
            )
            uris += uri
        }
        if (uris.size != events.size) {
            return SystemActionResult(ActionResult.Failed("calendar_write_unconfirmed"), eventUris = uris)
        }
        return SystemActionResult(ActionResult.Ok(), eventUris = uris)
    }

    private fun insertCalendarEvent(ev: SystemAction.AddCalendarEvent): String? {
        val resolver = appContext.contentResolver
        val calId = pickWritableCalendarId() ?: return null
        val values = android.content.ContentValues().apply {
            put(CalendarContract.Events.TITLE, ev.title)
            put(CalendarContract.Events.DTSTART, ev.beginMs)
            put(CalendarContract.Events.DTEND, ev.endMs ?: ev.beginMs + 3_600_000L)
            put(CalendarContract.Events.ALL_DAY, if (ev.allDay) 1 else 0)
            put(CalendarContract.Events.CALENDAR_ID, calId)
            put(CalendarContract.Events.EVENT_TIMEZONE, java.util.TimeZone.getDefault().id)
            ev.location?.let { put(CalendarContract.Events.EVENT_LOCATION, it) }
            ev.description?.let { put(CalendarContract.Events.DESCRIPTION, it) }
        }
        val uri = resolver.insert(CalendarContract.Events.CONTENT_URI, values) ?: return null
        return uri.toString()
    }

    private fun pickWritableCalendarId(): Long? {
        val resolver = appContext.contentResolver
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
        )
        val cursor = resolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            projection,
            "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ?",
            arrayOf(CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR.toString()),
            null,
        ) ?: return null
        cursor.use {
            if (it.moveToFirst()) return it.getLong(0)
        }
        return null
    }

    // ------------------------------------------------------------------ wheel

    override suspend fun setWheel(ref: String, snapshotId: String, value: String): WheelOutcome {
        val svc = service() ?: return WheelOutcome(false, null, null, 0, "none", error = "no_app_open")
        val bounds = resolveBounds(ref, snapshotId) ?: return WheelOutcome(false, null, null, 0, "none", error = "ref_expired")
        return withContext(Dispatchers.Main) {
            val node = nodeAtBounds(svc, bounds) ?: return@withContext WheelOutcome(false, null, null, 0, "none", error = "ref_expired")
            try {
                val from = nodeText(node)
                // Strategy 1: type directly if editable.
                val editableNode = if (node.isEditable) node else descendantEditable(node)
                if (editableNode != null) {
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
                    }
                    if (editableNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                        val now = nodeText(editableNode) ?: nodeText(node)
                        if (now != null) {
                            return@withContext WheelOutcome(now == value, now, from, 1, "text",
                                error = if (now == value) null else "not_reached")
                        }
                        // Could not read back; assume set (hint says unverified).
                        return@withContext WheelOutcome(true, null, from, 1, "text", hint = "value set but could not be read back")
                    }
                    editableNode.recycle()
                }
                // Strategy 2: scroll actions step by step.
                var attempts = 0
                var current = from
                if (current == null) {
                    return@withContext WheelOutcome(false, null, null, 0, "none", error = "unknown_value")
                }
                // Read child labels as the wheel's option list when possible.
                val options = childLabels(node)
                if (options.isEmpty()) {
                    return@withContext WheelOutcome(false, current, from, 0, "none", error = "not_a_wheel")
                }
                fun numeric(s: String): Double? = s.replace(",", "").trim().toDoubleOrNull()
                val targetNum = numeric(value)
                val currentNum = numeric(current)
                if (targetNum == null || currentNum == null) {
                    // Text wheel: swipe toward the target's index.
                    val fromIdx = options.indexOfFirst { it.equals(current, true) }
                    val toIdx = options.indexOfFirst { it.equals(value, true) }
                    if (fromIdx < 0 || toIdx < 0) {
                        return@withContext WheelOutcome(false, current, from, 0, "none", error = "unknown_value")
                    }
                    val steps = kotlin.math.abs(toIdx - fromIdx)
                    if (steps == 0) return@withContext WheelOutcome(true, current, from, 0, "actions")
                    val down = toIdx > fromIdx
                    val cx = (bounds[0] + bounds[2]) / 2
                    val cy = (bounds[1] + bounds[3]) / 2
                    val stepPx = ((bounds[3] - bounds[1]) / options.size.coerceAtLeast(3)).coerceAtLeast(24)
                    for (i in 0 until steps.coerceAtMost(200)) {
                        val ok = node.performAction(
                            if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                        )
                        attempts++
                        if (!ok) break
                        delay(120)
                    }
                    val now = nodeText(node) ?: current
                    val reached = now.equals(value, true)
                    WheelOutcome(reached, now, from, attempts, "actions",
                        error = if (reached) null else "not_reached")
                } else {
                    // Numeric wheel: step toward target.
                    if (currentNum == targetNum) return@withContext WheelOutcome(true, current, from, 0, "actions")
                    val down = targetNum > currentNum
                    var last = currentNum
                    var stuck = 0
                    while (attempts < 200) {
                        val ok = node.performAction(
                            if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                        )
                        attempts++
                        if (!ok) {
                            // Gesture fallback: drag one step.
                            val cx = (bounds[0] + bounds[2]) / 2
                            val cy = (bounds[1] + bounds[3]) / 2
                            val stepPx = ((bounds[3] - bounds[1]) / 8).coerceAtLeast(32)
                            val fromY = if (down) cy + stepPx else cy - stepPx
                            val toY = if (down) cy - stepPx else cy + stepPx
                            svc.dispatchGesture(gesturePath(cx, fromY, cx, toY, 200L), null, null)
                        }
                        delay(120)
                        val nowText = nodeText(node) ?: break
                        val nowNum = numeric(nowText)
                        current = nowText
                        if (nowNum == null) break
                        if (nowNum == targetNum) {
                            return@withContext WheelOutcome(true, nowText, from, attempts, "drag")
                        }
                        if (nowNum == last) {
                            stuck++
                            if (stuck >= 3) {
                                return@withContext WheelOutcome(false, nowText, from, attempts, "drag", error = "at_end")
                            }
                        } else stuck = 0
                        last = nowNum
                        // Overshot without landing (step changed): reverse
                        // one step toward the target, then keep trying.
                        // The old `attempts > 220` guard was dead code (the
                        // loop ends at 200), so overshoot never recovered.
                        if (ActionResult.wheelPassedTarget(nowNum, targetNum, down)) {
                            reverseWheelStep(svc, down)
                            attempts++
                        }
                    }
                    WheelOutcome(false, current, from, attempts, "drag", error = "not_reached")
                }
            } finally {
                node.recycle()
            }
        }
    }

    private fun nodeText(node: AccessibilityNodeInfo): String? {
        val own = node.text?.toString()?.takeIf(String::isNotBlank)
        if (own != null) return own
        // Wheel center item often is a child TextView.
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            val t = c.text?.toString()?.takeIf(String::isNotBlank)
            c.recycle()
            if (t != null) return t
        }
        return null
    }

    /** IMP-140: one opposite-direction step after a wheel overshoot. */
    private fun reverseWheelStep(svc: AccessibilityService, down: Boolean) {
        val action = if (down) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        val root = svc.rootInActiveWindow ?: return
        root.performAction(action)
    }

    /** IMP-140: true only for a fully black frame (pre-Android 14 FLAG_SECURE capture). */
    private fun isBlankScreenshot(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return false
        val stepX = (w / 16).coerceAtLeast(1)
        val stepY = (h / 16).coerceAtLeast(1)
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                if (bitmap.getPixel(x, y) != Color.BLACK) return false
                x += stepX
            }
            y += stepY
        }
        return true
    }

    private fun descendantEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            if (c.isEditable || c.className?.toString()?.contains("EditText") == true) return c
            val deep = descendantEditable(c)
            if (deep != null) {
                c.recycle()
                return deep
            }
            c.recycle()
        }
        return null
    }

    private fun childLabels(node: AccessibilityNodeInfo): List<String> {
        val out = mutableListOf<String>()
        fun collect(n: AccessibilityNodeInfo) {
            val t = n.text?.toString()?.trim().orEmpty()
            if (t.isNotBlank()) out += t
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                collect(c)
                c.recycle()
            }
        }
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            collect(c)
            c.recycle()
        }
        return out.distinct()
    }

    // ------------------------------------------------------------- wait/event

    override suspend fun waitStable(timeoutMs: Long): Boolean {
        val before = snapshotSignature()
        val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(0L)
        while (System.currentTimeMillis() < deadline) {
            delay(300)
            if (snapshotSignature() == before) return true
        }
        return snapshotSignature() == before
    }

    override suspend fun awaitChange(timeoutMs: Long): Boolean {
        val before = snapshotSignature()
        val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(0L)
        while (System.currentTimeMillis() < deadline) {
            withTimeoutOrNull(remaining(deadline)) { changes.first() }
            if (snapshotSignature() != before) return true
        }
        return snapshotSignature() != before
    }

    override suspend fun waitFor(condition: String, value: String?, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(0L)
        if (condition == "stable") return waitStable(timeoutMs)
        // Poll the snapshot signature + event flow together; activity = window change.
        val beforePkg = runCatching { snapshot().packageName }.getOrNull()
        while (System.currentTimeMillis() < deadline) {
            val snap = snapshot()
            val met = when (condition) {
                "appear" -> value != null && snap.elements.any { it.name.contains(value, true) || it.resourceId?.contains(value, true) == true }
                "disappear" -> value != null && snap.elements.none { it.name.contains(value, true) }
                "activity" -> {
                    val cls = value
                    val pkgChanged = snap.packageName != beforePkg
                    val classHit = cls != null && snap.elements.any { it.role.contains(cls, true) }
                    pkgChanged || classHit
                }
                else -> false
            }
            if (met) return true
            withTimeoutOrNull(500) { changes.first() }
        }
        return false
    }

    override suspend fun nextEvent(kind: String, packageName: String?, timeoutMs: Long): ScreenEvent? {
        val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(0L)
        while (System.currentTimeMillis() < deadline) {
            val remainingMs = (deadline - System.currentTimeMillis()).coerceAtLeast(1L)
            val got = withTimeoutOrNull(remainingMs) { changes.first() }
            if (got == null) return null
            val ev = A11yHelpers.latestEvent() ?: continue
            if (packageName != null && ev.packageName != packageName) continue
            if (kind != "any" && ev.type != kind) continue
            return ScreenEvent(ev.type, ev.packageName, ev.text)
        }
        return null
    }

    override suspend fun watchEvents(kind: String, packageName: String?, durationMs: Long, maxEvents: Int): List<ScreenEvent> {
        val deadline = System.currentTimeMillis() + durationMs.coerceAtLeast(0L)
        val out = mutableListOf<ScreenEvent>()
        while (System.currentTimeMillis() < deadline && out.size < maxEvents) {
            val remainingMs = (deadline - System.currentTimeMillis()).coerceAtLeast(1L)
            val ev = nextEvent(kind, packageName, remainingMs) ?: break
            out += ev
        }
        return out
    }

    override suspend fun listApps(): List<Pair<String, String>> =
        withContext(Dispatchers.Default) {
            packageManager.getInstalledApplications(PackageManager.GET_META_DATA)
                .filter { packageManager.getLaunchIntentForPackage(it.packageName) != null }
                .map { it.packageName to it.loadLabel(packageManager).toString() }
                .sortedBy { it.second.lowercase() }
        }

    override fun uiChanges() = changesLabelled

    override suspend fun systemCommand(command: String): com.example.shiina.core.screen.uistate.SystemCommandResult? = null

    // --------------------------------------------------------- diagnose etc.

    override val afterTask: AfterTaskMarks get() = marks

    override suspend fun takeUserApp(): ActionResult = unsupported()
    override suspend fun presentToUser(): ActionResult = unsupported()

    override suspend fun checkScreen(): ScreenCheck? {
        val svc = service() ?: return ScreenCheck(
            ScreenState.BLANK, null, needsHuman = false, cause = ScreenDiagnosis.NO_WINDOW,
        )
        val snap = snapshot()
        val facts = ScreenFacts(
            currentApp = snap.packageName,
            hasWindow = snap.hasWindow,
            readableElements = snap.elements.count { it.meaningful },
            changing = false,
            blackFrames = emptyList(),
            texts = snap.elements.mapNotNull { it.name.takeIf(String::isNotBlank) },
            passwordField = snap.elements.any { it.secret },
            anyWindow = snap.hasWindow,
            foregroundApp = snap.packageName,
        )
        return ScreenDiagnosis.classify(facts)
    }

    override suspend fun isProtected(): Boolean {
        // IMP-140: FLAG_SECURE surfaces as MainShot.Secure on Android 14+;
        // earlier captures come back black, so an all-black frame counts
        // as protected too. Any other outcome (failed/no service) is not
        // proof of a secure window, so it reports false.
        if (service() == null) return false
        return when (val shot = ScreenAccessibility.instance.value?.takeMainScreenshot()) {
            is ScreenAccessibility.MainShot.Secure -> true
            is ScreenAccessibility.MainShot.Ok -> isBlankScreenshot(shot.bitmap)
            else -> false
        }
    }

    override suspend fun skipScan(thorough: Boolean, ids: List<String>): SkipScan? {
        val svc = service() ?: return null
        return withContext(Dispatchers.Main) {
            val root = svc.rootInActiveWindow ?: return@withContext null
            val pkg = root.packageName?.toString()
            val words = if (thorough) {
                listOf("Skip", "Skip page", "skip", "Skip", "SKIP", "Close ad", "Close", "×", "✕")
            } else {
                listOf("Skip", "skip", "Skip")
            }
            val found = mutableListOf<SkipNode>()
            fun visit(node: AccessibilityNodeInfo, depth: Int) {
                if (found.size >= 8 || depth > 40) return
                val text = node.text?.toString().orEmpty()
                val desc = node.contentDescription?.toString().orEmpty()
                val rid = node.viewIdResourceName.orEmpty()
                val hitWord = words.any { w -> text.contains(w, true) || desc.contains(w, true) }
                val hitId = ids.any { id -> rid.contains(id, true) } ||
                    listOf("skip", "close_ad", "ad_close", "iv_close").any { rid.contains(it, true) }
                if ((hitWord || hitId) && (node.isClickable || node.isFocusable)) {
                    val b = Rect(); node.getBoundsInScreen(b)
                    val key = found.size
                    found += SkipNode(
                        key = key,
                        text = text.ifBlank { desc }.ifBlank { rid },
                        id = rid.ifBlank { null },
                        bounds = listOf(normalize(b.left, snapWidth()), normalize(b.top, snapHeight()), normalize(b.right, snapWidth()), normalize(b.bottom, snapHeight())),
                        centerX = (b.left + b.right) / 2,
                        centerY = (b.top + b.bottom) / 2,
                    )
                }
                for (i in 0 until node.childCount) {
                    val c = node.getChild(i) ?: continue
                    visit(c, depth + 1)
                    c.recycle()
                }
            }
            visit(root, 0)
            val width = appContext.resources.displayMetrics.widthPixels
            val height = appContext.resources.displayMetrics.heightPixels
            root.recycle()
            lastSkipNodes = found
            lastSkipPackage = pkg
            SkipScan(pkg, found, width, height)
        }
    }

    private fun snapWidth(): Int = appContext.resources.displayMetrics.widthPixels
    private fun snapHeight(): Int = appContext.resources.displayMetrics.heightPixels

    override val splashMemory: SplashMemory get() = SplashButtons.of(appContext)

    override suspend fun pageContent(cap: Int): Int? {
        val svc = service() ?: return null
        return withContext(Dispatchers.Main) {
            val root = svc.rootInActiveWindow ?: return@withContext null
            var count = 0
            fun visit(node: AccessibilityNodeInfo) {
                if (count >= cap) return
                val hasText = node.text?.toString()?.isNotBlank() == true
                if ((hasText || node.isClickable) && node.isVisibleToUser) count++
                for (i in 0 until node.childCount) {
                    val c = node.getChild(i) ?: continue
                    visit(c)
                    c.recycle()
                    if (count >= cap) return
                }
            }
            visit(root)
            root.recycle()
            count
        }
    }

    override suspend fun clickSkip(key: Int): Boolean {
        val node = lastSkipNodes.firstOrNull { it.key == key } ?: return false
        val svc = service() ?: return false
        return withContext(Dispatchers.Main) {
            val target = findNode(svc) { n ->
                val b = Rect(); n.getBoundsInScreen(b)
                (b.left + b.right) / 2 == node.centerX && (b.top + b.bottom) / 2 == node.centerY
            }
            val clicked = target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            target?.recycle()
            if (clicked) true
            else svc.dispatchGesture(stationaryPath(node.centerX, node.centerY, 60L), null, null)
        }
    }

    override suspend fun tapSkip(x: Int, y: Int): Boolean {
        val svc = service() ?: return false
        return withContext(Dispatchers.Main) {
            svc.dispatchGesture(stationaryPath(x, y, 50L), null, null)
        }
    }

    override suspend fun frameGrid(): com.example.shiina.core.screen.visual.FrameGrid? = null

    // ------------------------------------------------------------- helpers

    private fun focusedEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (root.isFocused && (root.isEditable || root.className?.toString()?.contains("EditText") == true)) return root
        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            val hit = focusedEditable(child)
            if (hit != null) {
                root.recycle()
                return hit
            }
            child.recycle()
        }
        return null
    }

    private suspend fun snapshotSignature(): String {
        val snap = snapshot()
        lastPackage.set((snap.packageName ?: "").hashCode().toLong())
        return snap.elements.joinToString("|") { "${it.role}:${it.name}:${it.centerX},${it.centerY}" }
    }

    private fun remaining(deadline: Long): Long = (deadline - System.currentTimeMillis()).coerceAtLeast(1L)

    private fun stationaryPath(x: Int, y: Int, durationMs: Long): android.accessibilityservice.GestureDescription {
        val path = android.graphics.Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        return android.accessibilityservice.GestureDescription.Builder()
            .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, durationMs.coerceAtLeast(1L)))
            .build()
    }

    private fun gesturePath(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): android.accessibilityservice.GestureDescription {
        val path = android.graphics.Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        return android.accessibilityservice.GestureDescription.Builder()
            .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, durationMs.coerceAtLeast(1L)))
            .build()
    }

    companion object {
        // IMP-026 caps: a deep WebView/accessibility tree must not walk
        // unbounded on the accessibility thread (ANR). When over budget the
        // walk stops expanding; nodes already handed in are still recycled.
        private const val MAX_TREE_DEPTH = 50
        private const val MAX_TREE_NODES = 1500

        private val changes = MutableSharedFlow<Unit>(replay = 0, extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        private val changesLabelled = MutableSharedFlow<Unit>(replay = 0, extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

        // IMP-026: trailing-edge coalescing. Accessibility events arrive in
        // bursts (scroll/animation); consumers only need "something changed",
        // so emit at most once per window and always emit the last event of
        // a burst. A single isolated event still emits (no added latency
        // beyond the window for the trailing one).
        private val coalesceLock = Any()
        private const val COALESCE_MS = 40L
        private var lastEmitAtMs = 0L
        private var pendingEmit = false

        private fun emitChanges() {
            changes.tryEmit(Unit)
            changesLabelled.tryEmit(Unit)
        }

        /** Called by the service on every accessibility event. */
        fun onUiEvent() {
            val now = android.os.SystemClock.uptimeMillis()
            var shouldEmit = false
            var schedule: Boolean
            synchronized(coalesceLock) {
                if (now - lastEmitAtMs >= COALESCE_MS) {
                    lastEmitAtMs = now
                    pendingEmit = false
                    shouldEmit = true
                    schedule = false
                } else {
                    val firstInWindow = !pendingEmit
                    pendingEmit = true
                    schedule = firstInWindow
                }
            }
            if (shouldEmit) {
                emitChanges()
                return
            }
            if (schedule) {
                // Trailing edge: after the window, emit once if any event
                // arrived during it. Runs on a daemon thread so it never
                // blocks the accessibility callback thread.
                Thread {
                    try {
                        val waitMs = synchronized(coalesceLock) {
                            (COALESCE_MS - (android.os.SystemClock.uptimeMillis() - lastEmitAtMs)).coerceAtLeast(0L)
                        }
                        if (waitMs > 0) Thread.sleep(waitMs)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                    var emit = false
                    synchronized(coalesceLock) {
                        if (pendingEmit) {
                            pendingEmit = false
                            lastEmitAtMs = android.os.SystemClock.uptimeMillis()
                            emit = true
                        }
                    }
                    if (emit) emitChanges()
                }.apply {
                    isDaemon = true
                    name = "shiina-a11y-coalesce"
                }.start()
            }
        }
    }
}
