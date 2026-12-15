package com.example.shiina.a11y

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.atomic.AtomicReference

/**
 * Shared a11y plumbing for the phone port and the phone-data listener:
 * event fan-out (`waitFor`/`nextEvent`/`watchEvents`), the clipboard
 * fallback paste, and IME-enter injection via `ACTION_IME_ENTER`.
 *
 * Everything here only talks to the system through the running
 * [AnyAppAccessibilityService]; when it is off every helper fails honestly.
 */
object A11yHelpers {

    data class Event(val type: String, val packageName: String?, val text: String?, val atMs: Long)

    private val lastEvent = AtomicReference<Event?>()

    /** Called by the service on every accessibility event (type, package, first text). */
    fun onEvent(type: String, packageName: String?, text: String?) {
        lastEvent.set(Event(type, packageName, text, System.currentTimeMillis()))
        AnyAppScreenPort.onUiEvent()
    }

    fun latestEvent(): Event? = lastEvent.get()

    /** Map an OS event type to the core kind vocabulary (window/content/notification/any). */
    fun kindOf(eventType: Int): String = when (eventType) {
        android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
        android.view.accessibility.AccessibilityEvent.TYPE_WINDOWS_CHANGED,
        android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> "window"
        android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED,
        android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED,
        android.view.accessibility.AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
        android.view.accessibility.AccessibilityEvent.TYPE_VIEW_SELECTED,
        android.view.accessibility.AccessibilityEvent.TYPE_VIEW_SCROLLED -> "content"
        android.view.accessibility.AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED -> "notification"
        else -> "any"
    }

    fun matchesKind(want: String?, eventType: Int): Boolean {
        if (want.isNullOrBlank() || want == "any") return true
        return kindOf(eventType) == want
    }

    // ------------------------------------------------------------- clipboard

    /** Paste [text] into [target] via clipboard + ACTION_PASTE. Returns false when unavailable. */
    fun pasteInto(context: Context, target: AccessibilityNodeInfo, text: String): Boolean {
        if (!target.isFocusable && !target.isEditable) return false
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        return try {
            cm.setPrimaryClip(ClipData.newPlainText("shiina", text))
            target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        } catch (_: Exception) {
            false
        }
    }

    /** Read the current clipboard text, or null when unavailable/empty. */
    fun clipboardText(context: Context): String? {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        return try {
            val clip = cm.primaryClip ?: return null
            if (clip.itemCount == 0) null else clip.getItemAt(0).coerceToText(context)?.toString()
        } catch (_: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------ keys

    /**
     * Send IME enter (commit/submit) to the focused node. API 30+ exposes
     * ACTION_IME_ENTER on AccessibilityAction (not as a node constant);
     * older devices report false so callers stay honest.
     */
    fun imeEnter(target: AccessibilityNodeInfo): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return false
        return try {
            val action = AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER
            target.performAction(action.id)
        } catch (_: Exception) {
            false
        }
    }

    /** True when the service can take screenshots (API 30+ and service declares it). */
    fun canScreenshot(): Boolean = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R
}
