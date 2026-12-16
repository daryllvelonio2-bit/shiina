package com.example.shiina.device

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Display

/**
 * Whether the main screen (DEFAULT_DISPLAY, the screen the user is looking at) is on.
 *
 * [PowerManager.isInteractive] means "any display group is awake": Shiina's own keep-alive virtual display (its own group, see
 * [com.example.shiina.cap.phone.shell.DisplayAwake]), a secondary display on dual-screen models, or an external display awake, it is still true,
 * even though the main screen is actually dark, and no SCREEN_OFF broadcast fires then. So judge "main screen on" by the main screen's own [Display.getState],
 * falling back to [PowerManager.isInteractive] when unreadable (no main screen, unknown state).
 * When a foldable switches between inner and outer screens, DEFAULT_DISPLAY follows to the one in use, so the judgment still holds.
 */
class MainScreen(context: Context) {
    private val displays = context.getSystemService(DisplayManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)

    private fun state(): Int? = runCatching { displays?.getDisplay(Display.DEFAULT_DISPLAY)?.state }.getOrNull()

    val on: Boolean get() = isOn(state()) { power?.isInteractive == true }

    /**
     * Calls [onChange] (main thread) whenever the main screen state changes; returns an unregister function. Covers the broadcast gap: the main screen going dark while another display group is awake fires no SCREEN_OFF.
     * Called only when the state really changes; refresh-rate changes and the like do not count.
     */
    fun watch(onChange: () -> Unit): () -> Unit {
        val dm = displays ?: return {}
        var last = state()
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayChanged(displayId: Int) {
                if (displayId != Display.DEFAULT_DISPLAY) return
                val now = state()
                if (now != last) { last = now; onChange() }
            }
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
        }
        runCatching { dm.registerDisplayListener(listener, Handler(Looper.getMainLooper())) }.onFailure { return {} }
        return { runCatching { dm.unregisterDisplayListener(listener) } }
    }

    companion object {
        /** Per AOSP Display.isOnState: ON / VR / ON_SUSPEND count as on; OFF / DOZE (always-on display) / DOZE_SUSPEND count as off; anything else (UNKNOWN, unreadable) falls back to [interactive]. */
        internal fun isOn(state: Int?, interactive: () -> Boolean): Boolean = when (state) {
            Display.STATE_ON, Display.STATE_VR, Display.STATE_ON_SUSPEND -> true
            Display.STATE_OFF, Display.STATE_DOZE, Display.STATE_DOZE_SUSPEND -> false
            else -> interactive()
        }
    }
}
