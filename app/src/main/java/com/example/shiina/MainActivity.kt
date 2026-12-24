package com.example.shiina

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.shiina.backup.RestoreGate
import com.example.shiina.browser.BrowserMediaKeeper
import com.example.shiina.browser.WebViewParking
import com.example.shiina.calls.CallStateHolder
import com.example.shiina.cap.phone.vdisplay.VirtualDisplayHost
import com.example.shiina.diagnostics.CrashGuard
import com.example.shiina.settings.SettingsPrefs
import java.util.Locale

class MainActivity : ComponentActivity() {

    /**
     * P226-A28: wrap with the persisted language tag so a picked locale
     * actually switches resources (values-fil/ar/fa subsets ship; every
     * other locale falls back to values/ per-string). A blank raw tag
     * means system default / never picked — unwrapped, exactly the
     * pre-wrap behaviour. Any failure falls back to the unwrapped base;
     * this never blocks launch, and CrashGuard/RestoreGate/PendingIntents
     * in onCreate are untouched.
     */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(wrapLanguage(newBase))
    }

    private fun wrapLanguage(base: Context): Context = runCatching {
        // IMP-001: plaintext bootstrap mirror — no Keystore decrypt / JSON
        // parse on (every) cold start; first-ever launch falls back to the
        // sealed snapshot once and seeds the mirror there.
        val tag = SettingsPrefs.bootstrapLanguageTag(base).trim()
        if (tag.isBlank()) {
            base
        } else {
            val locale = Locale.forLanguageTag(tag)
            if (locale.language.isBlank()) {
                base
            } else {
                val config = Configuration(base.resources.configuration)
                config.setLocales(LocaleList(locale))
                base.createConfigurationContext(config)
            }
        }
    }.getOrDefault(base)
    override fun onCreate(savedInstanceState: Bundle?) {
        // No edge-to-edge: the window itself is fitted between the system
        // bars, so no screen can draw under the status/navigation bars on
        // any display. This is forced explicitly, not left to the default:
        // on this device the activity window still carries
        // LAYOUT_IN_SCREEN with zero content insets (and Compose receives
        // zero navigation-bar insets, e.g. on virtual displays), which
        // defeats both the fitted default and insets padding — every
        // bottom row ended up under the gesture bar. ShiinaRoot consumes
        // the system-bar insets so pages that also pad for them do not pad
        // twice inside the fitted window.
        super.onCreate(savedInstanceState)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, true)
        // Host integration (P234/P220): record uncaught crashes to DiagLog
        // before anything composes, and note a boot that sees a pending
        // restore (record-only — RestoreGate applies nothing and never
        // clears itself; the Settings backup page surfaces the follow-up).
        CrashGuard.install(applicationContext)
        RestoreGate.recordBootSeen(applicationContext, intent?.action)
        // Kicked off (share-in / self-screen) before composition: the root
        // consumes this once on its first frame.
        intent?.let { PendingIntents.intents.trySend(it) }
        setContent {
            ShiinaRoot()
        }
        // Browser pages not shown in the UI park in this window (invisible,
        // attached, running) instead of being left detached/hidden; without
        // it, agent-opened pages pause and stall. Posted so the content
        // parent exists even if setContent attaches asynchronously.
        window.decorView.post { WebViewParking.attach(this) }
        // Window-fit diagnostics: whether the fitted window really excludes
        // the system bars on this display (full-bleed frames with zero
        // content insets are what made bottom rows collide with the
        // gesture bar). One line per launch, for device bug reports.
        window.decorView.post {
            val dm = resources.displayMetrics
            val disp = getSystemService(android.view.WindowManager::class.java)?.defaultDisplay
            val real = android.graphics.Point().also { disp?.getRealSize(it) }
            val rect = android.graphics.Rect().also { disp?.getRectSize(it) }
            android.util.Log.i(
                "ShiinaWindow",
                "decor=${window.decorView.width}x${window.decorView.height} " +
                    "metrics=${dm.widthPixels}x${dm.heightPixels} real=${real.x}x${real.y} " +
                    "rect=$rect fits=${window.decorView.fitsSystemWindows} " +
                    "flags=${window.attributes.flags}",
            )
        }
        // IMP-179: while a Telecom call is live this activity may be
        // raised over the lock screen by ShiinaInCallService, so opt into
        // show-when-locked / turn-screen-on only while a call is live.
        // Both flags are cleared again when the call ends, so normal
        // launches keep the default lock-screen behaviour. Re-evaluated
        // on every START/RESUME: an incoming call raises this activity
        // (onNewIntent -> START), which is exactly when the flags matter.
        applyCallWindowFlags(CallStateHolder.current.value != null)
        val callFlagObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START || event == Lifecycle.Event.ON_RESUME) {
                applyCallWindowFlags(CallStateHolder.current.value != null)
            }
        }
        lifecycle.addObserver(callFlagObserver)
        // No removal needed: the activity owns this observer for life.
    }

    /**
     * IMP-179: show over the lock screen and turn the screen on while a
     * call is live (API 27+ activity methods; no-op below). Both flags
     * are cleared when no call is live. `runCatching` so a window quirk
     * on an OEM never breaks launch.
     */
    private fun applyCallWindowFlags(callLive: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return
        runCatching {
            setShowWhenLocked(callLive)
            setTurnScreenOn(callLive)
        }
    }

    override fun onStart() {
        super.onStart()
        // IMP-191: Shiina is on screen — proactive banners silence.
        com.example.shiina.notifications.AppForeground.appInForeground = true
        // Foreground again: full-rate frames, and re-check browser media so
        // its foreground service can (re)start while starts are allowed.
        runCatching { VirtualDisplayHost.of(this).setForeground(true) }
        BrowserMediaKeeper.refreshNow(this)
    }

    override fun onStop() {
        // IMP-191: leaving the screen ends foreground silence.
        com.example.shiina.notifications.AppForeground.appInForeground = false
        // Background: throttle the virtual-display frame pump (and switch it
        // to JPEG) so Shiina costs little CPU/RAM, and make sure audible
        // browser media holds its foreground service before we leave.
        runCatching { VirtualDisplayHost.of(this).setForeground(false) }
        BrowserMediaKeeper.refreshNow(this)
        super.onStop()
    }

    override fun onDestroy() {
        WebViewParking.onActivityDestroyed(this)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        PendingIntents.intents.trySend(intent)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Under memory pressure, release background-tab WebViews (parked pages
        // hold native/GL memory); tab metadata stays, reopening reloads.
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            runCatching { com.example.shiina.browser.BrowserStore.of(applicationContext).destroyBackgroundWebViews() }
        }
    }
}
