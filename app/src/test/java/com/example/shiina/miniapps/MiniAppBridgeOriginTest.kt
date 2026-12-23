package com.example.shiina.miniapps

import com.example.shiina.core.cap.web.DownloadAddressPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMP-123 seams: bridge origin gate + http SSRF policy (pure helpers). */
class MiniAppBridgeOriginTest {

    @Test
    fun bridgeOriginIsOwnHttpsOriginOnly() {
        assertTrue(MiniAppBridge.isBridgeOrigin("https://app.shiina.local/ui/index.html"))
        assertTrue(MiniAppBridge.isBridgeOrigin("https://app.shiina.local/"))
        assertFalse(MiniAppBridge.isBridgeOrigin("http://app.shiina.local/ui/index.html"))
        assertFalse(MiniAppBridge.isBridgeOrigin("https://evil.example/ui/index.html"))
        assertFalse(MiniAppBridge.isBridgeOrigin("https://lib.shiina.local/1/shiina-ui.js"))
        assertFalse(MiniAppBridge.isBridgeOrigin("https://app.shiina.local.evil.com/"))
        assertFalse(MiniAppBridge.isBridgeOrigin(null))
        assertFalse(MiniAppBridge.isBridgeOrigin(""))
        assertFalse(MiniAppBridge.isBridgeOrigin("about:blank"))
    }

    @Test
    fun httpRefusalBlocksLoopbackLanAndMetadata() {
        // Loopback / LAN / metadata literals are refused before any connect.
        assertNotNull(DownloadAddressPolicy.refusal("http://127.0.0.1:8080/admin"))
        assertNotNull(DownloadAddressPolicy.refusal("http://10.0.0.5/"))
        assertNotNull(DownloadAddressPolicy.refusal("http://192.168.1.1/router"))
        assertNotNull(DownloadAddressPolicy.refusal("http://169.254.169.254/latest/meta-data/"))
        assertNotNull(DownloadAddressPolicy.refusal("http://localhost:3000/"))
        assertNotNull(DownloadAddressPolicy.refusal("https://[::1]/"))
        assertTrue(DownloadAddressPolicy.blockedHost("127.0.0.1"))
        assertTrue(DownloadAddressPolicy.blockedHost("10.0.0.5"))
        assertTrue(DownloadAddressPolicy.blockedHost("foo.local"))
    }

    @Test
    fun httpRefusalAllowsPublicHttps() {
        assertNull(DownloadAddressPolicy.refusal("https://example.com/page"))
        assertFalse(DownloadAddressPolicy.blockedHost("example.com"))
        assertFalse(DownloadAddressPolicy.blockedHost("1.1.1.1"))
    }

    @Test
    fun httpCapIsEightMegabytes() {
        assertEquals(8 * 1024 * 1024, MiniAppBridge.MAX_HTTP_BYTES)
    }
}
