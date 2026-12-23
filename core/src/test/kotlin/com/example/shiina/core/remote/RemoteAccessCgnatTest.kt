package com.example.shiina.core.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/**
 * IMP-154: CGNAT (100.64.0.0/10, shared carrier space) must be blocked on the cleartext
 * LAN HTTP listener by default, and accepted only under the explicit Tailscale opt-in.
 */
class RemoteAccessCgnatTest {

    private fun addr(spec: String): InetAddress = InetAddress.getByName(spec)

    @Test fun cgnatRangeBlockedByDefault() {
        // Whole /10: 100.64.0.0 - 100.127.255.255
        assertTrue(RemoteAccess.isCgnat(addr("100.64.0.1")))
        assertTrue(RemoteAccess.isCgnat(addr("100.100.5.5")))
        assertTrue(RemoteAccess.isCgnat(addr("100.127.255.254")))
        assertFalse(RemoteAccess.isCgnat(addr("100.63.255.255")))
        assertFalse(RemoteAccess.isCgnat(addr("100.128.0.1")))
        assertFalse(RemoteAccess.isCgnat(addr("192.168.1.20")))
        // IPv4-mapped IPv6 form is treated as IPv4.
        assertTrue(RemoteAccess.isCgnat(addr("::ffff:100.64.0.1")))
        // Default: never private on the cleartext listener.
        assertFalse(RemoteAccess.privateAddress(addr("100.64.0.1")))
        assertFalse(RemoteAccess.privateAddress(addr("100.127.0.9")))
        assertFalse(RemoteAccess.acceptAddress(addr("192.168.1.2"), addr("100.64.0.1")))
        assertFalse(RemoteAccess.acceptAddress(addr("100.64.0.1"), addr("192.168.1.2")))
    }

    @Test fun cgnatAcceptedOnlyUnderExplicitOptIn() {
        assertTrue(RemoteAccess.privateAddress(addr("100.64.0.1"), allowCgnat = true))
        assertTrue(RemoteAccess.acceptAddress(addr("192.168.1.2"), addr("100.64.0.1"), allowCgnat = true))
        assertTrue(RemoteAccess.acceptAddress(addr("100.64.0.1"), addr("100.65.0.1"), allowCgnat = true))
        // The opt-in widens nothing else: public peers still blocked.
        assertFalse(RemoteAccess.privateAddress(addr("8.8.8.8"), allowCgnat = true))
        assertFalse(RemoteAccess.acceptAddress(addr("192.168.1.2"), addr("8.8.8.8"), allowCgnat = true))
    }

    @Test fun privateRangesUnchanged() {
        assertTrue(RemoteAccess.privateAddress(addr("127.0.0.1")))
        assertTrue(RemoteAccess.privateAddress(addr("10.0.0.5")))
        assertTrue(RemoteAccess.privateAddress(addr("172.16.0.5")))
        assertTrue(RemoteAccess.privateAddress(addr("172.31.255.5")))
        assertFalse(RemoteAccess.privateAddress(addr("172.32.0.5")))
        assertTrue(RemoteAccess.privateAddress(addr("192.168.0.5")))
        assertTrue(RemoteAccess.privateAddress(addr("169.254.1.1")))
        assertTrue(RemoteAccess.privateAddress(addr("fd00::1")))
        assertFalse(RemoteAccess.privateAddress(addr("8.8.8.8")))
        assertTrue(RemoteAccess.acceptAddress(addr("192.168.1.2"), addr("10.0.0.9")))
    }

    @Test fun lanCleartextWarningNamesTheRisk() {
        assertTrue(RemoteAccess.LAN_CLEARTEXT_WARNING.contains("unencrypted"))
        assertTrue(RemoteAccess.LAN_CLEARTEXT_WARNING.contains("100.64.0.0/10"))
        assertEquals(
            "LAN HTTP is unencrypted: anyone on this network can read requests (tokens included) in transit. " +
                "Prefer loopback/USB, or the authenticated Tailscale/relay path. " +
                "Carrier CGNAT (100.64.0.0/10) peers are blocked unless the Tailscale opt-in is on.",
            RemoteAccess.LAN_CLEARTEXT_WARNING,
        )
    }
}
