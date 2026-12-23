package com.example.shiina.chat

import com.example.shiina.diagnostics.DiagLog

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.example.shiina.a11y.ScreenAccessibility
import com.example.shiina.capsule.CapsulePendingImage
import com.example.shiina.capsule.isMostlyBlack
import com.example.shiina.capsule.region.RegionBitmap
import com.example.shiina.core.screen.uistate.UiElement
import com.example.shiina.core.screen.uistate.normalize
import com.example.shiina.core.screen.user.CapturedScreen
import com.example.shiina.core.screen.user.ScreenLine
import com.example.shiina.core.screen.user.UserScreen
import com.example.shiina.files.SandboxWorkspaceDirs
import com.example.shiina.settings.AppAccessStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * P14 Android-bound capture side for [UserScreenFiles] (kept thin: a11y
 * screenshot + foreground tree read; all storage/mapping policy is in the
 * pure `UserScreenFiles.kt` / core `UserScreenText`).
 *
 * Mirror of Shiina's `MainScreenCapture` + capsule `captureScreen`, adapted
 * to Shiina's seams:
 * - screenshot: `ScreenAccessibility.instance.value?.takeMainScreenshot()`
 *   (API 30+ a11y `takeScreenshot`, the same seam `ShiinaApp`'s capsule
 *   `onCaptureScreen` uses; no MediaProjection consent exists or is faked).
 *   The caller conceals its own windows around this call first — exactly
 *   as `CapsuleService.runCapture` hides the capsule window before the
 *   host capture callback — otherwise the capsule card can be in the shot.
 * - foreground app + lines: main-display `TYPE_APPLICATION` windows'
 *   visible, non-password node texts (text → contentDescription → hint),
 *   read immediately after the shot (Shiina `shoot()` order), mapped to
 *   0–999 line centers by [screenLinesFromElements]. No OCR supplement:
 *   Shiina has no OCR reader yet, so an inadequate tree simply yields
 *   fewer/no lines — never invented ones.
 * - blocked: `MainShot.Secure`, or a mostly-black frame while an app
 *   window is present (pre-API-34 secure windows screenshot near-black;
 *   `capsule.isMostlyBlack`, ported there from Shiina), is stored as
 *   `blocked=true` with no image and no lines. A failed shot, a missing
 *   a11y service, or a foreground package the app-access policy refuses
 *   to share (`AppAccessStore.state(...).canShare`, Shiina `canShare`
 *   parity) yields null and stores nothing.
 *
 * Deliberate divergence from Shiina: no self-package refusal. Shiina's
 * `MainScreenCapture.Result.Self` returns null when the foreground app is
 * Shiina itself (its capsule flow only captures over other apps); Shiina's
 * explicit capture of its own chat screen is legitimate, so a Shiina
 * foreground package is recorded like any other. Callers wanting Shiina
 * parity can check the returned `packageName` themselves.
 */
object UserScreenCapture {

    private const val TAG = "ShiinaUserScreen"
    private const val MAX_DEPTH = 80

    /** One foreground read: top app, its label, labelled nodes, share sources. */
    data class ForegroundRead(
        val packageName: String?,
        val appLabel: String?,
        val elements: List<UiElement>,
        /** Every main-display application window's package (share-gate sources). */
        val sourcePackages: Set<String>,
        /** Any `TYPE_APPLICATION` window on the main display, root readable or not. */
        val anyAppWindow: Boolean,
    )

    /** The [UserScreenFiles] store for [conversationId]'s workspace. */
    fun filesFor(context: Context, conversationId: String): UserScreenFiles =
        UserScreenFiles.forWorkspaceDir(
            SandboxWorkspaceDirs.dirFor(context.applicationContext, conversationId),
        )

    /**
     * Capture the user's current main screen now, store it in
     * [conversationId]'s screens dir, and return the stored note (real id).
     * Null = nothing stored (no a11y service, screenshot failed, or the
     * foreground app may not be shared). Blocked (secure/black) screens
     * are stored and returned with `blocked=true`, no lines, no image.
     */
    suspend fun captureCurrent(context: Context, conversationId: String): UserScreen? {
        val appCtx = context.applicationContext
        val service = ScreenAccessibility.instance.value ?: return null
        val files = filesFor(appCtx, conversationId)
        return when (val shot = service.takeMainScreenshot()) {
            is ScreenAccessibility.MainShot.Failed -> {
                DiagLog.warn(TAG, "main screenshot failed: code=${shot.code}")
                null
            }
            ScreenAccessibility.MainShot.Secure -> {
                val metrics = appCtx.resources.displayMetrics
                val fg = readWith(service, appCtx, metrics.widthPixels, metrics.heightPixels)
                if (!shareAllowed(appCtx, fg)) return null
                files.save(
                    CapturedScreen(
                        jpeg = null,
                        screen = UserScreen(
                            id = "", takenAt = System.currentTimeMillis(),
                            packageName = fg?.packageName, appLabel = fg?.appLabel,
                            blocked = true,
                        ),
                    ),
                )
            }
            is ScreenAccessibility.MainShot.Ok -> {
                val bmp = shot.bitmap
                try {
                    val fg = readWith(service, appCtx, bmp.width, bmp.height)
                    if (!shareAllowed(appCtx, fg)) return null
                    val now = System.currentTimeMillis()
                    val blackBlocked = isMostlyBlack(bmp) && (fg == null || fg.anyAppWindow)
                    if (blackBlocked) {
                        files.save(
                            CapturedScreen(
                                jpeg = null,
                                screen = UserScreen(
                                    id = "", takenAt = now,
                                    packageName = fg?.packageName, appLabel = fg?.appLabel,
                                    blocked = true,
                                ),
                            ),
                        )
                    } else {
                        val lines = fg?.let {
                            screenLinesFromElements(it.elements, bmp.width, bmp.height, it.packageName)
                        }.orEmpty()
                        val jpeg = withContext(Dispatchers.Default) { RegionBitmap.jpeg(bmp) }
                        files.save(
                            CapturedScreen(
                                jpeg = jpeg,
                                screen = UserScreen(
                                    id = "", takenAt = now,
                                    packageName = fg?.packageName, appLabel = fg?.appLabel,
                                    lines = lines,
                                ),
                            ),
                        )
                    }
                } finally {
                    if (!bmp.isRecycled) bmp.recycle()
                }
            }
        }
    }

    /**
     * Register a capsule-staged capture ([CapsulePendingImage] from
     * `stageFullScreen`/`stageRegionEdit`, JPEG under
     * `cacheDir/region-captures/`) into [conversationId]'s screens dir and
     * return the stored note. Contract: call at staging time, immediately
     * after the shot — the foreground read below is only truthful while
     * the user is still looking at that screen. (Calling this at send
     * time, after navigation, would attribute the then-current screen's
     * lines to the staged image; use [UserScreenFiles.registerStagedImage]
     * with shot-time metadata for that flow instead.)
     *
     * Full-screen stagings ([CapsulePendingImage.region] = false) carry
     * the foreground package/label/lines read now. Region stagings are
     * registered image-only (package/label/lines null/empty): the crop
     * origin is not retained in `CapsulePendingImage`, so full-screen
     * 0–999 line centers cannot be mapped onto the cropped image without
     * inventing coordinates. Null = no staged file, or share-refused.
     */
    suspend fun registerStagedCapture(
        context: Context,
        conversationId: String,
        staged: CapsulePendingImage,
        takenAtMs: Long = System.currentTimeMillis(),
        /** P177: crop-local lines computed by the host (RegionText.apply over a11y spans) for region stagings. */
        regionLines: List<ScreenLine> = emptyList(),
        regionFromOcr: Boolean = false,
    ): UserScreen? {
        val appCtx = context.applicationContext
        val path = staged.filePath ?: return null
        val stagedFile = File(path)
        if (!stagedFile.isFile) return null
        val files = filesFor(appCtx, conversationId)
        if (staged.region) {
            return files.registerStagedImage(
                stagedFile,
                UserScreen(
                    id = "", takenAt = takenAtMs, packageName = null, appLabel = null,
                    lines = regionLines, fromOcr = regionFromOcr,
                ),
            )
        }
        val fg = if (staged.width > 0 && staged.height > 0) {
            readForeground(appCtx, staged.width, staged.height)
        } else {
            null
        }
        if (!shareAllowed(appCtx, fg)) return null
        val lines = fg?.let {
            screenLinesFromElements(it.elements, staged.width, staged.height, it.packageName)
        }.orEmpty()
        return files.registerStagedImage(
            stagedFile,
            UserScreen(
                id = "", takenAt = takenAtMs,
                packageName = fg?.packageName, appLabel = fg?.appLabel,
                lines = lines,
            ),
        )
    }

    /**
     * Read the current foreground app + labelled visible nodes on the main
     * display (no screenshot). Null when the a11y service is not connected.
     * [widthPx]/[heightPx] are the pixel space node bounds are clipped and
     * later normalized against (the shot's size, or display metrics).
     */
    suspend fun readForeground(context: Context, widthPx: Int, heightPx: Int): ForegroundRead? {
        val appCtx = context.applicationContext
        val service = ScreenAccessibility.instance.value ?: return null
        val metrics = appCtx.resources.displayMetrics
        return readWith(
            service, appCtx,
            widthPx.takeIf { it > 0 } ?: metrics.widthPixels,
            heightPx.takeIf { it > 0 } ?: metrics.heightPixels,
        )
    }

    /** False iff a known source package may not be shared (app-access policy). */
    private fun shareAllowed(context: Context, fg: ForegroundRead?): Boolean {
        if (fg == null) return true // nothing known to refuse; shot outcome already decided
        val state = AppAccessStore.state(context)
        return fg.sourcePackages.all { state.canShare(it) }
    }

    private suspend fun readWith(
        service: ScreenAccessibility,
        context: Context,
        widthPx: Int,
        heightPx: Int,
    ): ForegroundRead? = withContext(Dispatchers.Main) {
        val windows = service.windowsOn(Display.DEFAULT_DISPLAY)
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val roots: List<Pair<AccessibilityWindowInfo, AccessibilityNodeInfo?>> =
            windows.map { w -> w to runCatching { w.root }.getOrNull() }
        fun pkgOf(root: AccessibilityNodeInfo?): String? =
            runCatching { root?.packageName?.toString() }.getOrNull()?.takeIf { it.isNotBlank() }

        val sourcePackages = roots.mapNotNull { pkgOf(it.second) }.toSet()
        // Own-package windows (the capsule overlay, when visible at read
        // time) must not become the "foreground app" over the app beneath;
        // fall back to them only when nothing else is on screen.
        val own = context.packageName
        val primaryIdx = roots.indices
            .filter { pkgOf(roots[it].second) != own }
            .ifEmpty { roots.indices.toList() }
        val primary = primaryIdx.map { roots[it] }
        // Roots obtained above but not walked (own-package overlay windows
        // when a real app is beneath) still have to be recycled.
        roots.indices.filter { it !in primaryIdx.toSet() }
            .forEach { roots[it].second?.recycle() }
        val topPackage = primary.firstNotNullOfOrNull { pkgOf(it.second) } ?: run {
            val active = runCatching { service.rootInActiveWindow }.getOrNull()
            val pkg = pkgOf(active)
            active?.recycle()
            pkg
        }

        val elements = mutableListOf<UiElement>()
        primary.forEach { (_, root) ->
            root?.let { walk(it, elements, widthPx, heightPx, depth = 0) }
        }
        ForegroundRead(
            packageName = topPackage,
            appLabel = topPackage?.let { appLabel(context, it) },
            elements = elements,
            sourcePackages = sourcePackages,
            anyAppWindow = windows.isNotEmpty(),
        )
    }

    /** Depth-first labelled-node collection; recycles every node it visits. */
    private fun walk(
        node: AccessibilityNodeInfo,
        out: MutableList<UiElement>,
        widthPx: Int,
        heightPx: Int,
        depth: Int,
    ) {
        if (depth > MAX_DEPTH) {
            node.recycle()
            return
        }
        val visible = runCatching { node.isVisibleToUser }.getOrDefault(false)
        if (visible && !node.isPassword) {
            val label = nodeLabel(node)
            if (label.isNotBlank()) {
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                val l = bounds.left.coerceIn(0, widthPx)
                val t = bounds.top.coerceIn(0, heightPx)
                val r = bounds.right.coerceIn(0, widthPx)
                val b = bounds.bottom.coerceIn(0, heightPx)
                if (r > l && b > t) {
                    out += UiElement(
                        ref = "e${out.size}",
                        role = roleOf(node),
                        name = label,
                        centerX = (l + r) / 2,
                        centerY = (t + b) / 2,
                        bounds = listOf(
                            normalize(l, widthPx), normalize(t, heightPx),
                            normalize(r, widthPx), normalize(b, heightPx),
                        ),
                        resourceId = runCatching { node.viewIdResourceName }.getOrNull(),
                        clickable = node.isClickable,
                        editable = node.isEditable ||
                            node.className?.toString()?.contains("EditText") == true,
                        scrollable = node.isScrollable,
                        focused = node.isFocused,
                        secret = false,
                    )
                }
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            walk(child, out, widthPx, heightPx, depth + 1)
        }
        node.recycle()
    }

    /** Node's own visible label: text, else content description, else hint. */
    private fun nodeLabel(node: AccessibilityNodeInfo): String {
        val text = node.text?.toString()?.trim().orEmpty()
        if (text.isNotEmpty()) return text
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        if (desc.isNotEmpty()) return desc
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            @Suppress("DEPRECATION")
            node.hintText?.toString()?.trim().orEmpty()
        } else {
            ""
        }
    }

    private fun roleOf(node: AccessibilityNodeInfo): String {
        val cls = node.className?.toString().orEmpty()
        return when {
            cls.contains("EditText") || node.isEditable -> "textbox"
            cls.contains("Button") -> "button"
            cls.contains("ImageView") -> "image"
            cls.contains("Switch") || cls.contains("ToggleButton") || cls.contains("CheckBox") -> "switch"
            cls.contains("SeekBar") -> "slider"
            cls.contains("Spinner") -> "combobox"
            node.isClickable -> "button"
            cls.contains("TextView") -> "text"
            else -> "element"
        }
    }

    private fun appLabel(context: Context, pkg: String): String {
        val pm = context.packageManager
        return runCatching {
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().ifBlank { pkg }
        }.getOrDefault(pkg)
    }
}
