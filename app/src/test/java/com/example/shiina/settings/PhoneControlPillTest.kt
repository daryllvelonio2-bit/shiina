package com.example.shiina.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneControlPillTest {
    @Test fun ready() {
        assertEquals("Ready", phoneControlPill(phoneReady = true, phoneSupported = true))
        assertEquals("Ready", phoneControlPill(phoneReady = true, phoneSupported = false))
    }

    @Test fun needsSetupWhenSupportedButUnfinished() {
        assertEquals("Needs setup", phoneControlPill(phoneReady = false, phoneSupported = true))
    }

    @Test fun notSupportedBelowAndroid12() {
        assertEquals("Not supported", phoneControlPill(phoneReady = false, phoneSupported = false))
    }
}
