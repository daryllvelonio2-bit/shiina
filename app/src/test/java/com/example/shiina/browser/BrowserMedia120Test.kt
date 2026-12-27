package com.example.shiina.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * IMP-120 — pure JVM guards for the three fixes that landed in HEAD
 * (a010aa2), plus the pure decision logic behind them:
 *
 *  1. `BrowserMediaKeeper.serviceStarted` must be reset when the service
 *     destroys itself (trim-memory `stopSelf`, start failure) or the
 *     keeper can never restart it — `BrowserMediaService.onDestroy` calls
 *     `markServiceStopped()`. The lockup itself is Android-bound (Service
 *     lifecycle), so it is pinned here by source scan; the pure half —
 *     "should a trim at this level stop the service?" — is exercised
 *     directly via [BrowserTrimPolicy].
 *  2. The FGS type is `mediaPlayback` in both the manifest and the
 *     permission set (API 34+ `FOREGROUND_SERVICE_MEDIA_PLAYBACK`),
 *     not `specialUse`, which risks API 35 rejection for this service.
 *  3. `WebView.setWebContentsDebuggingEnabled` is gated on the app being
 *     debuggable (`FLAG_DEBUGGABLE`, which AGP sets only for debug
 *     builds), so release builds never expose the DevTools socket.
 *     [WebViewDebugPolicy] is the pure half of that gate.
 *
 * Working directory is the app module (`src/main/...`), like
 * NetworkSecurity112Test. Code lines only (whole-line comments excluded)
 * so explanatory comments quoting the old patterns cannot false-positive.
 */
class BrowserMedia120Test {

    private val manifest = File("src/main/AndroidManifest.xml")
    private val mainRoot = File("src/main/java/com/example/shiina")

    private fun codeText(f: File): String = f.readLines()
        .filterNot { val t = it.trim(); t.startsWith("//") || t.startsWith("*") || t.startsWith("/*") || t.startsWith("<!--") }
        .joinToString("\n")

    private fun fileOf(vararg parts: String): File = parts.fold(mainRoot) { acc, p -> File(acc, p) }

    private val service by lazy { codeText(fileOf("browser", "BrowserMediaService.kt")) }
    private val keeper by lazy { codeText(fileOf("browser", "BrowserMediaKeeper.kt")) }
    private val host by lazy { codeText(fileOf("browser", "WebViewHost.kt")) }
    private val manifestText by lazy { codeText(manifest) }

    @Test
    fun sourcesAreFound() {
        assertTrue("app main sources not found (working directory should be app/)", mainRoot.isDirectory)
        assertTrue(manifest.isFile)
        assertTrue(fileOf("browser", "BrowserMediaService.kt").isFile)
        assertTrue(fileOf("browser", "BrowserMediaKeeper.kt").isFile)
        assertTrue(fileOf("browser", "WebViewHost.kt").isFile)
    }

    // ---- IMP-120 fix 1: onDestroy resets the keeper flag --------------------

    @Test
    fun serviceDestroyResetsKeeperFlagSoItCanRestart() {
        // The service clears the keeper's flag on every destroy path
        // (trim-memory stopSelf, startForeground failure, keeper stop).
        assertTrue("onDestroy must be overridden", service.contains("override fun onDestroy()"))
        assertTrue(
            "onDestroy must call BrowserMediaKeeper.markServiceStopped()",
            service.contains("BrowserMediaKeeper.markServiceStopped()"),
        )
        assertTrue("keeper must expose markServiceStopped()", keeper.contains("fun markServiceStopped()"))
        assertTrue("markServiceStopped must clear serviceStarted", keeper.contains("serviceStarted = false"))

        // And the trim path still stops itself under critical pressure —
        // the unlock above is what makes that restartable.
        assertTrue("onTrimMemory must be overridden", service.contains("override fun onTrimMemory(level: Int)"))
        assertTrue("critical trim must stopSelf()", service.contains("stopSelf()"))
    }

    @Test
    fun trimPolicyStopsOnlyAtCriticalLevels() {
        // Pure decision behind onTrimMemory (TRIM_MEMORY_RUNNING_CRITICAL
        // is level 15): only critical+ stops the service; ordinary
        // background trims must not kill playing media.
        assertEquals(15, BrowserTrimPolicy.TRIM_MEMORY_RUNNING_CRITICAL)
        assertFalse(BrowserTrimPolicy.shouldStopOnTrim(5))
        assertFalse(BrowserTrimPolicy.shouldStopOnTrim(10))
        assertFalse(BrowserTrimPolicy.shouldStopOnTrim(14))
        assertTrue(BrowserTrimPolicy.shouldStopOnTrim(15))
        assertTrue(BrowserTrimPolicy.shouldStopOnTrim(20))
        assertTrue(BrowserTrimPolicy.shouldStopOnTrim(80))
    }

    // ---- IMP-120 fix 2: mediaPlayback FGS type, manifest == code -----------

    @Test
    fun manifestDeclaresMediaPlaybackTypeForBrowserMediaService() {
        assertTrue(
            "BrowserMediaService must declare mediaPlayback FGS type",
            manifestText.contains("android:name=\".browser.BrowserMediaService\""),
        )
        assertTrue(
            "manifest must use foregroundServiceType=\"mediaPlayback\"",
            manifestText.contains("android:foregroundServiceType=\"mediaPlayback\""),
        )
        assertTrue(
            "manifest must declare the FOREGROUND_SERVICE_MEDIA_PLAYBACK permission",
            manifestText.contains("android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK"),
        )
    }

    @Test
    fun serviceReadsItsTypeFromTheManifest() {
        // Code side of the match: the service passes its manifest-declared
        // type to startForeground instead of hard-coding a mismatched one.
        assertTrue("service must read the manifest FGS type", service.contains("foregroundServiceType"))
        assertTrue("service must use the 3-arg startForeground with the type", service.contains("startForeground(NOTIFICATION_ID, buildNotification(), type)"))
    }

    // ---- IMP-120 fix 3: WebView debugging gated to debuggable builds -------

    @Test
    fun webContentsDebuggingIsGatedOnDebuggableFlag() {
        assertTrue("WebView debugging must be enabled via setWebContentsDebuggingEnabled", host.contains("WebView.setWebContentsDebuggingEnabled("))
        assertTrue(
            "the gate must be the FLAG_DEBUGGABLE app flag (debug builds only)",
            host.contains("ApplicationInfo.FLAG_DEBUGGABLE"),
        )
        assertFalse(
            "WebView debugging must never be hard-coded on",
            host.contains("setWebContentsDebuggingEnabled(true)"),
        )
        assertFalse(
            "the manifest must not force debuggability on",
            manifestText.contains("android:debuggable=\"true\""),
        )
    }

    @Test
    fun debugPolicyMirrorsTheFlagGate() {
        // Pure half of the WebViewHost gate: enabled iff the app is
        // debuggable (AGP sets FLAG_DEBUGGABLE only for debug builds).
        assertFalse(WebViewDebugPolicy.isEnabled(debuggableApp = false))
        assertTrue(WebViewDebugPolicy.isEnabled(debuggableApp = true))
        // The source must actually use the policy, not a parallel check.
        assertTrue("WebViewHost must call WebViewDebugPolicy.isEnabled", host.contains("WebViewDebugPolicy.isEnabled"))
    }

    @Test
    fun serviceRoutesTrimThroughPolicy() {
        // The service must use the same pure rule the test exercises.
        assertTrue(
            "onTrimMemory must route through BrowserTrimPolicy.shouldStopOnTrim",
            service.contains("BrowserTrimPolicy.shouldStopOnTrim(level)"),
        )
    }
}
