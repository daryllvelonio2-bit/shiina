package com.example.shiina.cap.phone.shell

import com.example.shiina.diagnostics.DiagLog

import java.lang.reflect.Method

/**
 * Wake, by display id, the display group (power group) a display belongs to, leaving other groups alone. Two uses:
 * - The main screen (DEFAULT_DISPLAY): light the user's screen before unlocking; see [DeviceUnlockInput.wake].
 * - Shiina's own virtual displays (their own group): when the lock screen is up or the main screen is off, the system puts this group to sleep too, and InputDispatcher treats it as non-interactive,
 *   silently dropping injected touches; per-display user activity ([DisplayAwake]) cannot wake a sleeping group, and a wake without a display id lights only the main screen.
 *   Wake only the virtual displays' group, keeping the main screen black. See [DisplayAwake.beforeUse].
 *
 * From Android 16, AOSP's IPowerManager has
 * `wakeUpWithDisplayId(long time, int reason, String details, String opPackageName, int displayId)`
 * (Android 13-15 only have the 4-arg `wakeUp` without a display id, which wakes only the default group); DEVICE_POWER is required, and shell has it. When the group is already awake the system does nothing.
 * Never judge by OS version; look the method up by signature only: use it when a vendor ported it; return false when absent or the call fails.
 */
internal object DisplayWake {
    /** PowerManager.WAKE_REASON_APPLICATION (hidden constant) */
    const val WAKE_REASON_APPLICATION = 2
    private const val TAG = "ShiinaShell"

    private val SIGNATURE = arrayOf<Class<*>>(Long::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!,
        String::class.java, String::class.java, Int::class.javaPrimitiveType!!)

    /** The wake method with a display id on IPowerManager; null when absent (old version, or a vendor changed the signature). */
    fun method(cls: Class<*>): Method? = cls.methods.firstOrNull {
        it.name == "wakeUpWithDisplayId" && it.parameterTypes.contentEquals(SIGNATURE)
    }

    /**
     * Light the main screen before unlocking: try the per-display wake first, but not throwing does not mean the screen lit (a vendor's old wakeUp may handle it elsewhere while this per-display route is unconnected).
     * Within [settleMs], count success only when [mainOn] shows the main screen truly lit; if not lit, fall back to [legacy] as before (WakeLock and other global wakes, side-effect free when the screen is already on).
     */
    fun wakeMain(perDisplay: () -> Boolean, mainOn: () -> Boolean, legacy: () -> Boolean,
        sleep: (Long) -> Unit, settleMs: Long = MAIN_SETTLE_MS, pollMs: Long = MAIN_POLL_MS): Boolean {
        if (perDisplay()) {
            var waited = 0L
            while (true) {
                if (mainOn()) return true
                if (waited >= settleMs) break
                sleep(pollMs); waited += pollMs
            }
        }
        return legacy()
    }

    const val MAIN_SETTLE_MS = 400L
    const val MAIN_POLL_MS = 50L

    /** Wake the group containing [displayId] via [method]; true on success, false when the method is missing or the call fails (no fallback to another wake). */
    fun wake(power: Any?, method: Method?, opPackageName: String, now: Long, displayId: Int): Boolean {
        if (power == null || method == null) return false
        return try {
            method.invoke(power, now, WAKE_REASON_APPLICATION, "shiina:wake", opPackageName, displayId)
            true
        } catch (t: Throwable) {
            DiagLog.warn(TAG, "wakeUpWithDisplayId($displayId) failed", t)
            false
        }
    }
}
