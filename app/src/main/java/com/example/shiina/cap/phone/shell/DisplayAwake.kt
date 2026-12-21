package com.example.shiina.cap.phone.shell

import java.lang.reflect.Method

/**
 * Keep Shiina's virtual displays awake. A display built with OWN_DISPLAY_GROUP (the trusted displays from Android 13) forms its own display group with its own screen-off timer;
 * injected input does not count as user activity, so left alone the group sleeps at the timeout: frames stop compositing, screenshots freeze, taps do nothing.
 * While the display exists, report user activity for it every [PERIOD_MS] (far shorter than the system's shortest allowed screen timeout), and stop when the display is released.
 * When [poke] cannot report (the system has no per-display reporting API), stop trying and use the display as usual.
 *
 * When the lock screen is up or the main screen is off, the system also puts this group to sleep; reporting user activity cannot wake it, and injected touches are dropped (#1058). While the main screen is off:
 * each round first wakes only this group by display id ([wake], see [DisplayWake]; the system does nothing when the group is already awake), and before injecting into or launching on this display also call
 * [beforeUse]: on first use after the main screen went off, wake it and wait [SETTLE_MS] for it to recover. The main screen stays black.
 * When the system has no per-display wake API, [wake] returns false and things stay as they are; never fall back to a global wake that would light the main screen.
 */
internal class DisplayAwake(
    /** Report user activity for this display once; false when reporting is impossible. */
    private val poke: (Int) -> Boolean,
    /** Run once now, then every [PERIOD_MS]; returns the way to stop it. */
    private val repeat: (Runnable) -> () -> Unit,
    /** Wake only the group this display belongs to; false when that route does not exist. */
    private val wake: (Int) -> Boolean = { false },
    /** Whether the main screen (DEFAULT_DISPLAY) is on; see [com.example.shiina.device.MainScreen]. */
    private val mainOn: () -> Boolean = { true },
    private val now: () -> Long = { 0L },
    private val pause: (Long) -> Unit = {},
) {
    private val running = HashMap<Int, () -> Unit>()
    /** When each display was first woken after the main screen went off; cleared when the main screen lights. Same lock as [running]. */
    private val woken = HashMap<Int, Long>()
    @Volatile private var unavailable = false

    fun start(displayId: Int) {
        if (unavailable) return
        val cancel = repeat(Runnable {
            if (!mainOn()) wakeGroup(displayId) else synchronized(running) { woken.clear() }
            if (!poke(displayId)) giveUp()
        })
        synchronized(running) { running.put(displayId, cancel) }?.invoke()
        // When the first report already fails, giveUp may run before registration finishes: stop once more to be sure
        if (unavailable) stopAll()
    }

    /** Call before injecting input into [displayId] or launching an app there. Displays not kept awake here (the main screen, someone else's display, a display without its own group) are left alone. */
    fun beforeUse(displayId: Int) {
        if (displayId <= DEFAULT_DISPLAY || synchronized(running) { displayId !in running }) return
        if (mainOn()) { synchronized(running) { woken.clear() }; return }
        val at = synchronized(running) { woken[displayId] } ?: (if (wakeGroup(displayId)) now() else return)
        val left = at + SETTLE_MS - now()
        if (left > 0) pause(left)
    }

    private fun wakeGroup(displayId: Int): Boolean {
        if (!wake(displayId)) return false
        val t = now()
        synchronized(running) { if (displayId in running) woken.putIfAbsent(displayId, t) }
        return true
    }

    fun stop(displayId: Int) {
        synchronized(running) { woken.remove(displayId); running.remove(displayId) }?.invoke()
    }

    fun stopAll() {
        synchronized(running) { woken.clear(); running.values.toList().also { running.clear() } }.forEach { it() }
    }

    private fun giveUp() {
        unavailable = true
        stopAll()
    }

    companion object {
        const val PERIOD_MS = 15_000L
        /** How long to wait after waking for this display group to accept input again (300-450 ms measured on device). */
        const val SETTLE_MS = 500L
        private const val DEFAULT_DISPLAY = 0
        // PowerManager.USER_ACTIVITY_EVENT_TOUCH
        const val EVENT_TOUCH = 2
        // Display.DEFAULT_DISPLAY_GROUP (hidden constant)
        private const val DEFAULT_DISPLAY_GROUP = 0

        /**
         * Whether to report for this display: only when it truly forms its own group. Reporting to the default group (the group holding the user's main screen) would keep that main screen awake forever.
         * An unreadable [groupId] is null; then judge by whether [ownGroupFlag] was set at creation.
         */
        fun needed(flags: Int, ownGroupFlag: Int, groupId: Int?): Boolean =
            flags and ownGroupFlag != 0 && groupId != DEFAULT_DISPLAY_GROUP

        /**
         * The per-display user-activity overload in IPowerManager, `userActivity(int displayId, long time, int event, int flags)` (from Android 12);
         * null when only the old overload without a display id exists: it reports to the default group and would keep the user's main screen awake, so it is not used.
         */
        fun userActivityMethod(cls: Class<*>): Method? = cls.methods.firstOrNull {
            it.name == "userActivity" && it.parameterTypes.contentEquals(PER_DISPLAY)
        }

        private val PER_DISPLAY = arrayOf<Class<*>>(Int::class.javaPrimitiveType!!, Long::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
    }
}
