package com.example.shiina.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure half of [PhoneSetupFlow]: the wireless-debugging
 * supported signal, the [phoneReady] core used by [phoneReadyNow], the
 * [stepTick] live-switch reads, and the required-steps / finished logic that
 * lets phones without Wireless debugging (Android <11 / EMUI / many OEMs)
 * complete onboarding. Android `Context` reads are not exercised here.
 */
class PhoneSetupFlowTest {

    private fun checks(
        developerOptions: Boolean = true,
        usbDebugging: Boolean = true,
        accessibility: Boolean = true,
        wirelessDebugging: Boolean? = true,
        overlay: Boolean = false,
        batteryUnrestricted: Boolean = false,
        notificationAccess: Boolean = false,
    ) = PhoneChecks(
        developerOptions = developerOptions,
        usbDebugging = usbDebugging,
        accessibility = accessibility,
        wirelessDebugging = wirelessDebugging,
        overlay = overlay,
        batteryUnrestricted = batteryUnrestricted,
        notificationAccess = notificationAccess,
    )

    // ------------------------------------------------- wireless supported

    @Test
    fun wirelessAbsentIsUnsupported() {
        // null (adb_wifi_enabled key absent) is the ONLY unsupported signal.
        assertFalse(wirelessDebuggingSupported(checks(wirelessDebugging = null)))
    }

    @Test
    fun wirelessOffIsSupported() {
        // false means the setting exists but is off: supported, actionable.
        assertTrue(wirelessDebuggingSupported(checks(wirelessDebugging = false)))
    }

    @Test
    fun wirelessOnIsSupported() {
        assertTrue(wirelessDebuggingSupported(checks(wirelessDebugging = true)))
    }

    // ------------------------------------------------------------ phoneReady

    @Test
    fun phoneReadyWhenWirelessAbsentAndAccessibilityOn() {
        assertTrue(phoneReady(accessibility = true, wireless = null))
    }

    @Test
    fun phoneNotReadyWhenWirelessAbsentAndAccessibilityOff() {
        assertFalse(phoneReady(accessibility = false, wireless = null))
    }

    @Test
    fun phoneNotReadyWhenWirelessOffEvenWithAccessibilityOn() {
        // Setting exists but is switched off: honest block.
        assertFalse(phoneReady(accessibility = true, wireless = false))
    }

    @Test
    fun phoneReadyWhenWirelessOnAndAccessibilityOn() {
        assertTrue(phoneReady(accessibility = true, wireless = true))
    }

    @Test
    fun phoneNotReadyWhenWirelessOnAndAccessibilityOff() {
        assertFalse(phoneReady(accessibility = false, wireless = true))
    }

    // ------------------------------------------------------------- stepTick

    @Test
    fun stepTickReadsRealSwitches() {
        val on = checks()
        assertEquals(true, stepTick(PhoneStepKind.DeveloperOptions, on))
        assertEquals(true, stepTick(PhoneStepKind.UsbDebugging, on))
        assertEquals(true, stepTick(PhoneStepKind.Accessibility, on))
        assertEquals(true, stepTick(PhoneStepKind.WirelessDebugging, on))

        val off = checks(
            developerOptions = false,
            usbDebugging = false,
            accessibility = false,
            wirelessDebugging = false,
        )
        assertEquals(false, stepTick(PhoneStepKind.DeveloperOptions, off))
        assertEquals(false, stepTick(PhoneStepKind.UsbDebugging, off))
        assertEquals(false, stepTick(PhoneStepKind.Accessibility, off))
        assertEquals(false, stepTick(PhoneStepKind.WirelessDebugging, off))
    }

    @Test
    fun stepTickWirelessAbsentReadsFalseNeverFakedOn() {
        // stepTick stays a pure live-switch read: absent is not "On".
        assertEquals(
            false,
            stepTick(PhoneStepKind.WirelessDebugging, checks(wirelessDebugging = null)),
        )
    }

    @Test
    fun stepTickPairingAndConnectHaveNoLiveSwitch() {
        assertNull(stepTick(PhoneStepKind.PairingCode, checks()))
        assertNull(stepTick(PhoneStepKind.Connect, checks()))
        assertNull(stepTick(PhoneStepKind.PairingCode, checks(wirelessDebugging = null)))
        assertNull(stepTick(PhoneStepKind.Connect, checks(wirelessDebugging = null)))
    }

    // ------------------------------------------------- required / not-required

    @Test
    fun unsupportedPhoneMarksWirelessStepsNotRequired() {
        val c = checks(wirelessDebugging = null)
        assertTrue(isStepNotRequired(PhoneStepKind.WirelessDebugging, c))
        assertTrue(isStepNotRequired(PhoneStepKind.PairingCode, c))
        assertTrue(isStepNotRequired(PhoneStepKind.Connect, c))
        assertFalse(isStepNotRequired(PhoneStepKind.DeveloperOptions, c))
        assertFalse(isStepNotRequired(PhoneStepKind.UsbDebugging, c))
        assertFalse(isStepNotRequired(PhoneStepKind.Accessibility, c))
    }

    @Test
    fun supportedPhoneRequiresEveryStep() {
        // Both off (false) and on (true) mean the setting exists: required.
        for (wireless in listOf(false, true)) {
            val c = checks(wirelessDebugging = wireless)
            PHONE_STEPS.forEach { spec ->
                assertTrue(
                    "expected ${spec.kind} required when wireless=$wireless",
                    stepRequired(spec.kind, c),
                )
            }
        }
    }

    @Test
    fun requiredStepsExcludeWirelessStepsWhenUnsupported() {
        val unsupported = requiredPhoneSteps(checks(wirelessDebugging = null))
        assertEquals(
            listOf(
                PhoneStepKind.DeveloperOptions,
                PhoneStepKind.UsbDebugging,
                PhoneStepKind.Accessibility,
            ),
            unsupported.map { it.kind },
        )
        assertEquals(3, requiredSwitchSteps(checks(wirelessDebugging = null)).size)

        val supported = requiredPhoneSteps(checks(wirelessDebugging = false))
        assertEquals(PHONE_STEPS, supported)
        assertEquals(
            listOf(
                PhoneStepKind.DeveloperOptions,
                PhoneStepKind.UsbDebugging,
                PhoneStepKind.Accessibility,
                PhoneStepKind.WirelessDebugging,
            ),
            requiredSwitchSteps(checks(wirelessDebugging = false)).map { it.kind },
        )
    }

    @Test
    fun notRequiredExplanationNamesThePlatformFallback() {
        val wireless = notRequiredExplanation(PhoneStepKind.WirelessDebugging)
        assertTrue(wireless.contains("Android 10 and older"))
        assertTrue(wireless.contains("USB debugging + accessibility"))
        assertTrue(wireless.contains("chat-only"))
        assertTrue(notRequiredExplanation(PhoneStepKind.PairingCode).contains("USB start commands"))
        assertTrue(notRequiredExplanation(PhoneStepKind.Connect).contains("USB debugging"))
        assertEquals("", notRequiredExplanation(PhoneStepKind.DeveloperOptions))
    }

    // ------------------------------------------------ finished / current step

    @Test
    fun stepProgressLabelCountsOnlyRequiredSteps() {
        // USB-only phone (wireless setting absent): 3 required steps, and
        // Accessibility (index 2) is the last of them — never "of 6".
        assertEquals("Step 3 of 3", stepProgressLabel(checks(wirelessDebugging = null), 2))
        assertEquals("Step 1 of 3", stepProgressLabel(checks(wirelessDebugging = null), 0))
        // Phone with Wireless debugging: all 6 steps count; PairingCode is 5th.
        assertEquals("Step 5 of 6", stepProgressLabel(checks(), 4))
        assertEquals("Step 1 of 6", stepProgressLabel(checks(), 0))
    }

    @Test
    fun finishedOnUnsupportedPhoneWhenSupportedSwitchesOn() {
        val c = checks(wirelessDebugging = null)
        assertTrue(allRequiredSwitchesOn(c))
        assertTrue(wizardFinished(c))
    }

    @Test
    fun notFinishedOnUnsupportedPhoneWhileASwitchIsOff() {
        assertFalse(wizardFinished(checks(wirelessDebugging = null, accessibility = false)))
        assertFalse(wizardFinished(checks(wirelessDebugging = null, usbDebugging = false)))
        assertFalse(wizardFinished(checks(wirelessDebugging = null, developerOptions = false)))
    }

    @Test
    fun finishedRequiresWirelessOnWhenSettingExists() {
        assertFalse(wizardFinished(checks(wirelessDebugging = false)))
        assertTrue(wizardFinished(checks(wirelessDebugging = true)))
    }

    @Test
    fun naturalCurrentNeverLandsOnWirelessStepsWhenUnsupported() {
        // Nothing on: first required step, not a wireless one.
        val nothingOn = checks(
            developerOptions = false,
            usbDebugging = false,
            accessibility = false,
            wirelessDebugging = null,
        )
        assertEquals(
            PhoneStepKind.DeveloperOptions,
            PHONE_STEPS[naturalCurrentStepIndex(nothingOn)!!].kind,
        )

        // Supported switches on, wireless absent: no actionable step remains
        // (the wizard shows the finished UI instead of Pairing/Connect).
        assertNull(naturalCurrentStepIndex(checks(wirelessDebugging = null)))

        // Accessibility still off on an unsupported phone: Accessibility is
        // current, never WirelessDebugging/PairingCode/Connect.
        val idx = naturalCurrentStepIndex(checks(wirelessDebugging = null, accessibility = false))!!
        assertTrue(PHONE_STEPS[idx].kind != PhoneStepKind.WirelessDebugging)
        assertEquals(PhoneStepKind.Accessibility, PHONE_STEPS[idx].kind)
    }

    @Test
    fun naturalCurrentLandsOnPairingWhenWirelessSupportedAndSwitchesOn() {
        val idx = naturalCurrentStepIndex(checks(wirelessDebugging = true))!!
        assertEquals(PhoneStepKind.PairingCode, PHONE_STEPS[idx].kind)
    }

    @Test
    fun naturalCurrentSkipsUserSkippedSteps() {
        val c = checks(
            developerOptions = false,
            usbDebugging = false,
            accessibility = false,
            wirelessDebugging = null,
        )
        val idx = naturalCurrentStepIndex(c, skipped = setOf(PhoneStepKind.DeveloperOptions))!!
        assertEquals(PhoneStepKind.UsbDebugging, PHONE_STEPS[idx].kind)
    }
}
