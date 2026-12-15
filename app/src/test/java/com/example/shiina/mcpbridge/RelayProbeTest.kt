package com.example.shiina.mcpbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure early-exits in [RelayProbe] (P205): blank and
 * non-HTTP gateway URLs are refused before any socket opens, so they are
 * exact-string assertable on the JVM. The live GET path needs a network
 * and is harness-only (see .verify/eval-harness.md).
 *
 * [RelayStore]/[ComputerPrefs] file I/O needs a Context (and, for relay
 * tokens, the real KeystoreKeyCipher); both are harness-only. [RelayConfig]
 * defaults are plain data and asserted here.
 */
class RelayProbeTest {

    @Test
    fun blankGatewayUrlIsRefusedWithoutNetwork() {
        assertEquals("No gateway URL configured.", RelayProbe.probe(""))
        assertEquals("No gateway URL configured.", RelayProbe.probe("   "))
    }

    @Test
    fun malformedGatewayUrlIsRefusedWithoutNetwork() {
        val line = RelayProbe.probe("ht tp://bad url")
        assertTrue(line.startsWith("Invalid gateway URL:"))
    }

    @Test
    fun nonHttpSchemeIsRefusedWithoutNetwork() {
        assertEquals("Gateway URL must be http:// or https://.", RelayProbe.probe("ftp://gateway.example"))
        assertEquals("Gateway URL must be http:// or https://.", RelayProbe.probe("file:///etc/hosts"))
    }

    @Test
    fun relayConfigDefaultsAreEmptyAndUnprobed() {
        val config = RelayConfig()
        assertEquals("", config.gatewayUrl)
        assertEquals("", config.deviceName)
        assertEquals(null, config.pairToken)
        assertEquals(null, config.lastProbeAtMs)
        assertEquals(null, config.lastProbeResult)
    }
}
