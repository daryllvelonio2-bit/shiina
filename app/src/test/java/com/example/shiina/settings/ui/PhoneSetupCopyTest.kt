package com.example.shiina.settings.ui

import com.example.shiina.core.device.shell.BuiltinShellFailure
import com.example.shiina.core.device.shell.BuiltinShellStatus
import com.example.shiina.core.device.shell.HelperRestart
import com.example.shiina.core.device.shell.RootGrant
import com.example.shiina.core.device.shell.SetupStep
import com.example.shiina.core.device.shell.SetupSuspect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for [PhoneSetupCopy] + [ConnectPortInput] (P94–P100 copy/logic). */
class PhoneSetupCopyTest {

    @Test
    fun everyFailureHasTitleAndBody() {
        BuiltinShellFailure.entries.forEach { f ->
            val c = PhoneSetupCopy.failure(f)
            assertTrue(f.name, c.title.isNotBlank())
            assertTrue(f.name, c.body.isNotBlank())
        }
    }

    @Test
    fun notifyRetryKeepsInputGuidanceForPairingFailures() {
        assertTrue(PhoneSetupCopy.notifyRetry(BuiltinShellFailure.WrongCode).contains("Pair device with pairing code"))
        assertTrue(PhoneSetupCopy.notifyRetry(BuiltinShellFailure.PairingWindowClosed).contains("then enter it again"))
    }

    @Test
    fun usbCardSaysRunAgainWhenAlreadyUsbStarted() {
        val (againTitle, _) = PhoneSetupCopy.usbCard(HelperRestart.UsbCommand)
        assertEquals("Run the start command again", againTitle)
        val (localTitle, _) = PhoneSetupCopy.usbCard(HelperRestart.LocalPort)
        assertEquals("Run the start command again", localTitle)
        val (freshTitle, _) = PhoneSetupCopy.usbCard(HelperRestart.Wireless)
        assertEquals(PhoneSetupCopy.USB_TITLE, freshTitle)
    }

    @Test
    fun rootLinesCoverEveryGrantState() {
        RootGrant.entries.forEach { g ->
            assertTrue(g.name, PhoneSetupCopy.rootStartLine(g).isNotBlank())
            assertTrue(g.name, PhoneSetupCopy.rootCommandsLine(false, g).isNotBlank())
        }
    }

    @Test
    fun suspectCopyNamesTheStepToRedo() {
        assertTrue(PhoneSetupCopy.suspect(SetupSuspect(SetupStep.DeveloperOptions, unreadable = false)).contains("Developer options"))
        assertTrue(PhoneSetupCopy.suspect(SetupSuspect(SetupStep.WirelessDebugging, unreadable = true)).contains("read"))
        assertEquals("Back to “Turn on Developer options”", PhoneSetupCopy.goBackTo(SetupStep.DeveloperOptions))
    }

    @Test
    fun canReconnectExcludesShizukuInstallStates() {
        assertTrue(PhoneSetupCopy.canReconnect(BuiltinShellStatus.Failed(BuiltinShellFailure.ConnectFailed)))
        assertFalse(PhoneSetupCopy.canReconnect(BuiltinShellStatus.Failed(BuiltinShellFailure.ShizukuNotInstalled)))
        assertFalse(PhoneSetupCopy.canReconnect(BuiltinShellStatus.Failed(BuiltinShellFailure.ShizukuPermissionNeeded)))
        assertFalse(PhoneSetupCopy.canReconnect(BuiltinShellStatus.Running))
    }

    @Test
    fun connectPortAcceptsPastedIpPort() {
        assertEquals(41235, ConnectPortInput.parse("192.168.1.5:41235"))
        assertEquals(41235, ConnectPortInput.parse(" 41235 "))
        assertEquals(null, ConnectPortInput.parse(""))
        assertEquals(null, ConnectPortInput.parse("99999"))
        assertEquals(null, ConnectPortInput.parse("abc"))
    }

    @Test
    fun introByTransportNeverPromisesNoComputerOnUsbPhones() {
        // USB-only phone (no Wireless debugging setting): a computer IS needed once.
        assertTrue(PhoneSetupCopy.intro(wirelessMissing = true).contains("computer"))
        assertFalse(PhoneSetupCopy.intro(wirelessMissing = true).contains("no computer needed"))
        // Wireless phone: the original one-time-pairing line.
        assertEquals(PhoneSetupCopy.INTRO_SHORT, PhoneSetupCopy.intro(wirelessMissing = false))
    }

    @Test
    fun requiredProgressDropsWirelessOnlyStepsOnUsbPhones() {
        val order = SetupStep.entries.toList()
        // USB-only: 3 required steps; PairingCode/Wireless are not required, so no label.
        assertEquals("Step 3 of 3", PhoneSetupCopy.requiredProgress(order, wirelessMissing = true, at = SetupStep.Accessibility))
        assertEquals("Step 1 of 3", PhoneSetupCopy.requiredProgress(order, wirelessMissing = true, at = SetupStep.DeveloperOptions))
        assertNull(PhoneSetupCopy.requiredProgress(order, wirelessMissing = true, at = SetupStep.PairingCode))
        assertNull(PhoneSetupCopy.requiredProgress(order, wirelessMissing = true, at = SetupStep.Connect))
        // Wireless phone: all 6 count.
        assertEquals("Step 5 of 6", PhoneSetupCopy.requiredProgress(order, wirelessMissing = false, at = SetupStep.PairingCode))
        assertEquals("Step 6 of 6", PhoneSetupCopy.requiredProgress(order, wirelessMissing = false, at = SetupStep.Connect))
    }
}
