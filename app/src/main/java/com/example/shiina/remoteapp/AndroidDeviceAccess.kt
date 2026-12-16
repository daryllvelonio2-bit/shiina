package com.example.shiina.remoteapp

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.UserManager
import android.text.InputType
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import com.example.shiina.a11y.ScreenAccessibility
import com.example.shiina.cap.phone.PhoneServices
import com.example.shiina.core.device.CredentialKind
import com.example.shiina.core.device.CredentialProbe
import com.example.shiina.core.device.DeviceAccess
import com.example.shiina.core.device.DeviceAccessPort
import com.example.shiina.core.device.DeviceAccessStore
import com.example.shiina.core.device.DeviceCredential
import com.example.shiina.core.device.DeviceState
import com.example.shiina.core.device.shell.KeyInjection
import com.example.shiina.device.MainScreen
import com.example.shiina.device.SystemPackages
import com.example.shiina.device.UnlockSwitch
import com.example.shiina.keepalive.RemoteUnlockStore
import com.example.shiina.settings.PhoneOpsPrefs
import com.example.shiina.shell.IShiinaShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/**
 * P203 — app-side core [DeviceAccess] for the computer-facing device tools
 * (`shiina_device_state` / `shiina_wake_device` / `shiina_unlock_device` in core
 * [com.example.shiina.core.remote.DeviceTools]): one process-wide instance shape mirroring Shiina's
 * AndroidDeviceAccess, adapted for Shiina's pieces:
 * - main-screen on/off: [MainScreen] (`device/MainScreen.kt`).
 * - wake/dismiss/credential typing: the phone helper Binder
 *   ([IShiinaShell] via [PhoneServices] hub), live per call.
 * - credential-page scan: Shiina's [ScreenAccessibility] main-display
 *   windows, SystemUI only, simplified from Shiina's scan (no
 *   KeyguardFields/KeyguardPinPad core helpers exist in Shiina): password
 *   nodes classify by input type, a full digit pad classifies as PIN.
 *
 * Honest bounds: credential typing needs Android 13+ targeted injection
 * ([CredentialUnlock.supported]); below that, secure-lock unlock reports
 * unsupported instead of typing blind. The fallback reveal tap
 * (Shiina's largest-target click) is not ported — [revealCredentialFallback]
 * always returns false and the core flow simply proceeds without it.
 * Credentials themselves never leave the phone: the port hands the bytes
 * to the helper's Binder call and wipes its copy in a finally block;
 * diagnostics carry counts/kinds only, never screen text.
 */
object RemoteDeviceAccessFactory {

    /** Builds the device-access service RemoteHostHolder hands to core RemoteHost. */
    fun create(context: Context): DeviceAccess {
        val app = context.applicationContext
        val helper: () -> IShiinaShell? = {
            runCatching { PhoneServices.of(app).hub.shell.value }.getOrNull()
        }
        return DeviceAccess(AndroidDeviceAccessPort(app, helper), RemoteDeviceAccessStore(app))
    }
}

/** Credential-page work needs Android 13 targeted injection (Shiina CredentialUnlock parity). */
object CredentialUnlock {
    fun supported(sdk: Int = Build.VERSION.SDK_INT): Boolean = sdk >= Build.VERSION_CODES.TIRAMISU
}

internal class AndroidDeviceAccessPort(
    context: Context,
    private val helper: () -> IShiinaShell?,
) : DeviceAccessPort {

    private val app = context.applicationContext
    /** Lockscreen and credential pages live on the main screen: "on" means the main display. */
    private val mainScreen = MainScreen(app)
    private val keyguard = app.getSystemService(KeyguardManager::class.java)
    private val user = app.getSystemService(UserManager::class.java)

    override suspend fun state(): DeviceState = withContext(Dispatchers.IO) {
        DeviceState(
            interactive = mainScreen.on,
            keyguardShowing = keyguard?.isKeyguardLocked == true,
            deviceLocked = keyguard?.isDeviceLocked == true,
            secure = keyguard?.isDeviceSecure == true,
            helperAvailable = helper() != null,
            userUnlocked = user?.isUserUnlocked == true,
        )
    }

    override suspend fun wake(): Boolean = withContext(Dispatchers.IO) {
        runCatching { helper()?.wakeDevice() == true }.getOrDefault(false)
    }

    override suspend fun dismiss(): Boolean = withContext(Dispatchers.IO) {
        runCatching { helper()?.dismissDeviceKeyguard() == true }.getOrDefault(false)
    }

    /**
     * AOSP lockscreen panel scroll = showPrimaryBouncer, no touch injection
     * (wallpaper-synced touch would be refused for targeted injection).
     * Simplified from Shiina: single pass over SystemUI main-display windows,
     * with a short poll right after a wake while the panel settles.
     */
    override suspend fun revealCredentialFromLockscreen(
        afterWake: Boolean,
        authorized: () -> Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        if (!CredentialUnlock.supported()) return@withContext false
        val deadline = SystemClock.elapsedRealtime() + if (afterWake) PANEL_WAIT_MS else 0L
        fun active() = mainScreen.on &&
            keyguard?.isKeyguardLocked == true &&
            keyguard?.isDeviceLocked == true &&
            keyguard?.isDeviceSecure == true
        var last = false
        while (!last) {
            if (!authorized() || !active()) return@withContext false
            last = SystemClock.elapsedRealtime() >= deadline
            val panel = lockscreenPanel()
            if (panel != null) {
                val action = panelAction(panel) ?: return@withContext false
                return@withContext authorized() && active() &&
                    runCatching { panel.performAction(action) }.getOrDefault(false)
            }
            if (!last) delay(PANEL_POLL_MS)
        }
        false
    }

    /** The one visible/enabled SystemUI notification panel with a scroll action, if unambiguous. */
    private fun lockscreenPanel(): AccessibilityNodeInfo? {
        val service = ScreenAccessibility.instance.value ?: return null
        val panels = mutableListOf<AccessibilityNodeInfo>()
        for (window in service.windowsOn(Display.DEFAULT_DISPLAY)) {
            val root = runCatching { window.root }.getOrNull() ?: continue
            if (root.packageName?.toString() != SystemPackages.SYSTEM_UI) continue
            val found = runCatching { root.findAccessibilityNodeInfosByViewId(NOTIFICATION_PANEL) }
                .getOrNull().orEmpty()
            panels += found.filter { node ->
                node.isVisibleToUser && node.isEnabled && panelAction(node) != null
            }
        }
        return panels.singleOrNull()
    }

    private fun panelAction(node: AccessibilityNodeInfo): Int? =
        PANEL_ACTIONS.firstOrNull { id -> node.actionList.any { it.id == id } }

    /** A recognisable credential field is already showing (either kind); read-only, no focus theft. */
    override suspend fun credentialShowing(): Boolean = withContext(Dispatchers.IO) {
        scanCredentialFields()?.targets?.isNotEmpty() == true
    }

    override suspend fun revealCredential(): Boolean = withContext(Dispatchers.IO) {
        runCatching { helper()?.revealDeviceCredential() == true }.getOrDefault(false)
    }

    /** Not ported (no KeyguardReveal helper in Shiina core): honestly no fallback tap. */
    override suspend fun revealCredentialFallback(): Boolean = false

    /**
     * Only a unique, kind-matching credential target in a main-screen
     * SystemUI window counts: a password field (focused, or focusable here)
     * or a complete digit pad with a focused SystemUI window. SIM PIN pages
     * and unrecognised pages never match.
     */
    override suspend fun probeCredential(kind: CredentialKind): CredentialProbe? = withContext(Dispatchers.IO) {
        val scan = scanCredentialFields() ?: return@withContext null
        val matching = scan.targets.filter { it.kind == kind }
        val ready = matching.singleOrNull()?.let { (field, focused) ->
            field == null && focused ||
                field != null && (field.isFocused ||
                    runCatching { field.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }.getOrDefault(false) ||
                    runCatching { field.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false) ||
                    focused)
        } ?: false
        val detected = scan.targets.singleOrNull()?.kind
        CredentialProbe(
            ready = ready,
            detectedKind = detected,
            diagnostics = scan.diagnostics + listOf(
                "matching=${matching.size}", "detected=${detected?.name ?: "none"}", "ready=$ready",
            ),
        )
    }

    private data class CredentialTarget(val node: AccessibilityNodeInfo?, val windowFocused: Boolean, val kind: CredentialKind)

    private data class CredentialScan(val targets: List<CredentialTarget>, val diagnostics: List<String>)

    private fun scanCredentialFields(): CredentialScan? {
        if (!mainScreen.on || keyguard?.isKeyguardLocked != true || keyguard?.isDeviceLocked != true) return null
        if (!CredentialUnlock.supported()) {
            return CredentialScan(emptyList(), listOf("api_below_33"))
        }
        val service = ScreenAccessibility.instance.value
            ?: return CredentialScan(emptyList(), listOf("accessibility_unavailable"))
                .also { Log.i(TAG, "keyguard: accessibility off") }
        val windows = service.windowsOn(Display.DEFAULT_DISPLAY)
        val fields = mutableListOf<CredentialTarget>()
        val pinPads = mutableListOf<CredentialTarget>()
        for (window in windows) {
            val root = runCatching { window.root }.getOrNull() ?: continue
            if (root.packageName?.toString() != SystemPackages.SYSTEM_UI) continue
            val focused = runCatching { window.isFocused }.getOrDefault(false)
            val passwords = mutableListOf<AccessibilityNodeInfo>()
            val digits = mutableSetOf<Char>()
            fun visit(node: AccessibilityNodeInfo, depth: Int, simChallenge: Boolean) {
                if (depth > MAX_DEPTH) return
                val id = node.viewIdResourceName.orEmpty()
                val sim = simChallenge || "sim" in id.lowercase()
                if (node.isVisibleToUser && !sim) {
                    if (node.isPassword && node.isEnabled) {
                        passwords += node
                    } else {
                        digitOf(node)?.let { digits += it }
                    }
                }
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { visit(it, depth + 1, sim) }
                }
            }
            visit(root, 0, false)
            for (node in passwords) {
                val numeric = node.inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_NUMBER
                val kind = if (numeric) CredentialKind.Pin else CredentialKind.Password
                fields += CredentialTarget(node, focused, kind)
            }
            // No password field but a complete digit pad: PIN target without a node.
            if (passwords.isEmpty() && digits.size >= 10) {
                pinPads += CredentialTarget(null, focused, CredentialKind.Pin)
            }
        }
        // Password fields present anywhere win; digit pads only as the no-field fallback.
        val targets = if (fields.isNotEmpty()) fields else pinPads
        // Diagnostics carry counts only — never screen text.
        return CredentialScan(
            targets = targets,
            diagnostics = listOf("windows=${windows.size}", "systemui_targets=${targets.size}"),
        )
    }

    /** Single-digit key labels only (text or content description, exactly one digit). */
    private fun digitOf(node: AccessibilityNodeInfo): Char? {
        val label = node.text?.toString()?.trim().orEmpty()
            .ifEmpty { node.contentDescription?.toString()?.trim().orEmpty() }
        if (label.length != 1) return null
        val digit = label[0]
        return digit.takeIf { it.isDigit() && node.isEnabled && (node.isClickable || node.isFocusable) }
    }

    override suspend fun enter(credential: DeviceCredential): Boolean {
        if (probeCredential(credential.kind)?.ready != true) return false
        return withContext(Dispatchers.IO) {
            val clear = residualClear(credential.kind)
            val bytes = ByteArray(credential.value.size) { credential.value[it].code.toByte() }
            try {
                runCatching {
                    helper()?.enterDeviceCredential(credential.kind.ordinal, bytes, clear) == true
                }.getOrDefault(false)
            } finally {
                bytes.fill(0)
            }
        }
    }

    /** Keys refused by the system (helper lacks INJECT_EVENTS) right after a failed enter. */
    override suspend fun keysRefused(): Boolean = withContext(Dispatchers.IO) {
        runCatching { helper()?.keyInjectState() }.getOrNull() == KeyInjection.DENIED
    }

    /** Existing field text length to clear first; empty field (the common case) clears nothing. */
    private fun residualClear(kind: CredentialKind): Int {
        val target = scanCredentialFields()?.targets?.singleOrNull { it.kind == kind } ?: return 0
        val node = target.node ?: return 0
        return runCatching { node.text?.length ?: 0 }.getOrDefault(0).coerceIn(0, MAX_CLEAR)
    }

    private companion object {
        const val TAG = "ShiinaDeviceAccess"
        const val NOTIFICATION_PANEL = "${SystemPackages.SYSTEM_UI}:id/notification_panel"
        /** Scroll-up first: on AOSP the panel's up/forward scroll shows the primary bouncer. */
        val PANEL_ACTIONS = listOf(
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id,
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD.id,
        )
        const val PANEL_WAIT_MS = 750L
        const val PANEL_POLL_MS = 100L
        const val MAX_DEPTH = 40
        const val MAX_CLEAR = 16
    }
}

/**
 * P32/P203 — [DeviceAccessStore] over Shiina's existing persisted pieces:
 * - the one M29 switch: [UnlockSwitch.enabled] ("Screen wake and unlock",
 *   default on) governs the remote lever and the local lever alike;
 * - credential: the sealed PIN/password in `PhoneOpsPrefs`
 *   (`unlockCredentialKind`/`unlockCredentialSealed`, opened per read,
 *   never cached here beyond one call);
 * - attempt placeholders: [RemoteUnlockStore] booleans (one failed guess
 *   from the computer must not block the phone's own tasks, and the
 *   reverse).
 *
 * Revision: the sealed blob's digest — re-saving the credential (even the
 * same PIN) reseals with a fresh IV, so the revision changes and stale
 * placeholders stop matching, like Shiina's per-save UUID revision.
 */
internal class RemoteDeviceAccessStore(private val context: Context) : DeviceAccessStore {

    private val app = context.applicationContext

    override val enabled: Boolean get() = UnlockSwitch.enabled(app)
    override val localEnabled: Boolean get() = UnlockSwitch.enabled(app)
    override val credentialConfigured: Boolean get() = PhoneOpsPrefs.hasUnlockCredential(app)
    override val attemptBlocked: Boolean get() = RemoteUnlockStore.remoteAttemptBlocked(app)

    override fun credential(): DeviceCredential? {
        val kind = when (PhoneOpsPrefs.getUnlockKind(app)?.lowercase()) {
            "pin" -> CredentialKind.Pin
            "password" -> CredentialKind.Password
            else -> return null
        }
        val value = PhoneOpsPrefs.unlockCredentialValue(app) ?: return null
        val chars = value.toCharArray()
        if (!DeviceCredential.valid(kind, chars)) {
            chars.fill('\u0000')
            return null
        }
        return DeviceCredential(kind, chars, revision())
    }

    private fun revision(): String {
        val sealed = PhoneOpsPrefs.prefs(app)
            .getString("unlock_credential_sealed", null).orEmpty()
        return MessageDigest.getInstance("SHA-256")
            .digest(sealed.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
            .take(16)
    }

    private fun currentRevisionMatches(credential: DeviceCredential): Boolean {
        if (PhoneOpsPrefs.getUnlockKind(app)?.lowercase() != credential.kind.name.lowercase()) return false
        return credential.revision == revision()
    }

    override fun beginAttempt(credential: DeviceCredential): Boolean {
        if (!enabled || attemptBlocked) return false
        if (!currentRevisionMatches(credential)) return false
        RemoteUnlockStore.setRemoteAttemptBlocked(app, true)
        return true
    }

    override fun beginLocalAttempt(): Boolean {
        if (!localEnabled || RemoteUnlockStore.localAttemptBlocked(app)) return false
        if (!credentialConfigured) return false
        RemoteUnlockStore.setLocalAttemptBlocked(app, true)
        return true
    }

    override fun completeAttempt(credential: DeviceCredential) {
        // Success disproves "credential may be wrong": clear both placeholders for this revision.
        if (currentRevisionMatches(credential)) RemoteUnlockStore.clearAttemptBlocks(app)
    }

    override fun releaseAttempt(local: Boolean) {
        // Keys never reached the lockscreen: this attempt does not count as a guess.
        if (local) RemoteUnlockStore.setLocalAttemptBlocked(app, false)
        else RemoteUnlockStore.setRemoteAttemptBlocked(app, false)
    }
}
