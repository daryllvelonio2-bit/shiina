package com.example.shiina.a11y

import android.accessibilityservice.AccessibilityServiceInfo
import com.example.shiina.notifications.ProactiveRuntime
import java.util.concurrent.atomic.AtomicReference

/**
 * The accessibility service Shiina runs on the user's own screen.
 *
 * It exists so the phone-control tools have a real port: read the visible
 * window, tap/type/scroll in the foreground app, take screenshots and launch
 * apps. It has one job only — the user asked Shiina to operate an app, or is
 * doing a "do this on this page" handover from the app already on screen.
 *
 * Main-screen operation is clearly less isolated than a virtual display, so
 * the parts that only make sense with one (moving an app between screens,
 * multi-user copies) honestly report unsupported instead of pretending.
 */
class AnyAppAccessibilityService : ScreenAccessibility() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceInfo = serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        instance.set(this)
    }

    override fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent) {
        // Pairing navigators / screen reader share this service via
        // ScreenAccessibility; the screen port additionally needs its
        // signal fan-out (A11yHelpers + awaitChange wakeups).
        super.onAccessibilityEvent(event)
        runCatching {
            val texts = event.text.mapNotNull { it?.toString()?.takeIf(String::isNotBlank) }
            A11yHelpers.onEvent(
                type = A11yHelpers.kindOf(event.eventType),
                packageName = event.packageName?.toString(),
                text = texts.firstOrNull(),
            )
        }.onFailure { AnyAppScreenPort.onUiEvent() }
    }

    override fun onDestroy() {
        instance.compareAndSet(this, null)
        super.onDestroy()
    }

    companion object {
        private val instance = AtomicReference<AnyAppAccessibilityService?>()

        /** The running service, or null when phone control is not enabled. */
        fun current(): AnyAppAccessibilityService? = instance.get()

        /** True when the user has turned this service on in system settings. */
        fun isEnabled(): Boolean = instance.get() != null
    }
}

/**
 * Records notifications the user can read through the phone-data port.
 * Declared in the manifest with `BIND_NOTIFICATION_LISTENER_SERVICE`.
 * When the user has not granted listener access, [latest] stays empty and
 * the port reports `permission_missing` honestly.
 */
class ShiinaNotificationListener : android.service.notification.NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance.set(this)
        runCatching { refresh() }
        // P191: hand the live pipeline the connected service (catch-up /
        // unbind-while-off decisions live in ProactiveRuntime).
        ProactiveRuntime.current()?.let { runtime ->
            runCatching { runtime.onConnected(this) }
        }
    }

    override fun onListenerDisconnected() {
        val was = instance.get()
        instance.compareAndSet(this, null)
        super.onListenerDisconnected()
        // P191: pipeline learns the disconnect (only its own service counts).
        if (was === this) {
            ProactiveRuntime.current()?.let { runtime ->
                runCatching { runtime.onDisconnected(this) }
            }
        }
    }

    override fun onNotificationPosted(sbn: android.service.notification.StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn != null) runCatching { record(sbn) }
        // P191: the proactive pipeline has its own ingest (whitelist gate
        // before content, sanitize/shape/dedup/live-update filters). The
        // record() store above stays the phone-data read port's source.
        if (sbn != null) {
            ProactiveRuntime.current()?.let { runtime ->
                runCatching { runtime.onPosted(sbn) }
            }
        }
    }

    override fun onNotificationRemoved(sbn: android.service.notification.StatusBarNotification?) {
        super.onNotificationRemoved(sbn)
        if (sbn != null) {
            val key = sbn.key
            synchronized(lock) { notifications.removeAll { it.key == key } }
            // P191: user opened/swiped it away — hint feedback + inbox drop.
            ProactiveRuntime.current()?.let { runtime ->
                runCatching { runtime.onRemoved(key) }
            }
        }
    }

    /** One recorded notification (package, title text, body text, post time). */
    data class Recorded(val key: String, val packageName: String, val title: String?, val text: String?, val postTimeMs: Long)

    private fun refresh() {
        runCatching {
            val active = activeNotifications ?: return
            val fresh = active.mapNotNull { sbn -> runCatching { recordOf(sbn) }.getOrNull() }
            synchronized(lock) {
                notifications.clear()
                notifications.addAll(fresh)
            }
        }
    }

    private fun record(sbn: android.service.notification.StatusBarNotification) {
        val rec = recordOf(sbn) ?: return
        synchronized(lock) {
            notifications.removeAll { it.key == rec.key }
            notifications.add(0, rec)
            while (notifications.size > MAX) notifications.removeAt(notifications.lastIndex)
        }
    }

    private fun recordOf(sbn: android.service.notification.StatusBarNotification): Recorded? {
        val pkg = sbn.packageName ?: return null
        // Skip our own self-notifications? No — record everything readable; the port filters.
        val extras = sbn.notification?.extras
        val title = extras?.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString()
            
        val text = extras?.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString()
            ?: extras?.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT)?.toString()
        return Recorded(sbn.key ?: "$pkg/${sbn.id}", pkg, title, text, sbn.postTime)
    }

    companion object {
        private val instance = AtomicReference<ShiinaNotificationListener?>()
        private val lock = Any()
        private val notifications = mutableListOf<Recorded>()

        private const val MAX = 100

        /** The running listener, or null when notification access is not granted. */
        fun current(): ShiinaNotificationListener? = instance.get()

        /** Shade contents for proactive catch-up; null when the read failed (not "empty"). */
        fun activeOrNull(): Array<android.service.notification.StatusBarNotification>? =
            runCatching { instance.get()?.activeNotifications }.getOrNull()

        /** True when the user granted notification-listener access. */
        fun isEnabled(): Boolean = instance.get() != null

        /** Snapshot of recorded notifications, newest first. */
        fun snapshot(): List<Recorded> = synchronized(lock) { notifications.toList() }

        /** Drop all recorded notifications (e.g. after a user clear). */
        fun clear() = synchronized(lock) { notifications.clear() }
    }
}
