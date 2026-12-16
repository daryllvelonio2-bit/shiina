package com.example.shiina.cap.phone.setup

import android.app.NotificationManager
import com.example.shiina.core.device.shell.BuiltinShellFailure
import com.example.shiina.core.device.shell.BuiltinShellStatus
import com.example.shiina.core.device.shell.PairingChannelHealth
import com.example.shiina.core.device.shell.PairingDiscovery
import com.example.shiina.core.device.shell.PairingScreen
import com.example.shiina.core.device.shell.PairingScreenReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingNoticeTest {

    /** The code-entry input pops only once the pairing window is found; while still searching, park a quiet one first (posted before the background gets frozen), and post nothing when not searching. */
    @Test
    fun codeEntryPopsOnceThePairingWindowIsFoundAndWaitsQuietlyBefore() {
        assertEquals(PairingNotice.EnterCode(null, quiet = true), PairingNotice.of(BuiltinShellStatus.NotPaired, PairingDiscovery.Searching))
        assertEquals(PairingNotice.EnterCode(null, quiet = true), PairingNotice.of(BuiltinShellStatus.WirelessDebuggingOff, PairingDiscovery.Searching))
        assertNull(PairingNotice.of(BuiltinShellStatus.NotPaired, PairingDiscovery.Idle))
        assertEquals(PairingNotice.EnterCode(37001), PairingNotice.of(BuiltinShellStatus.NotPaired, PairingDiscovery.Found(37001)))
    }

    /** The quietly parked one: posted at once even with accessibility on (must beat the freeze), and never re-alerts afterwards. */
    @Test
    fun quietEntryIsPostedAtOnceAndNeverRealerts() {
        val quiet = PairingNotice.EnterCode(null, quiet = true)
        assertEquals(0L, PairingNotice.delayBefore(quiet, autoRead = true))
        assertNull(PairingNotice.realertAfter(quiet, 0))
    }

    @Test
    fun enterCodeThenPairingThenSuccess() {
        val found = PairingDiscovery.Found(1)
        assertEquals(PairingNotice.EnterCode(1), PairingNotice.of(BuiltinShellStatus.NotPaired, found))
        assertEquals(PairingNotice.Working, PairingNotice.of(BuiltinShellStatus.Connecting, found))
        assertEquals(PairingNotice.Done, PairingNotice.of(BuiltinShellStatus.Running, PairingDiscovery.Idle))
    }

    @Test
    fun pairingFailuresKeepTheInputWithHowToRetry() {
        assertEquals(
            PairingNotice.EnterCode(5, "Wrong or expired code: in the pairing window, tap \u201CPair device with pairing code\u201D again to get a new code, then enter it again"),
            PairingNotice.of(BuiltinShellStatus.Failed(BuiltinShellFailure.WrongCode), PairingDiscovery.Found(5)),
        )
        // Window closed (pairing window not found): keep the input, with the same retry guidance
        val closed = PairingNotice.of(BuiltinShellStatus.Failed(BuiltinShellFailure.PairingWindowClosed), PairingDiscovery.Searching)
        closed as PairingNotice.EnterCode
        assertNull(closed.port)
        assertTrue(closed.error!!.endsWith("then enter it again"))
        // Failures after pairing: ask the user to come back to Shiina
        assertEquals(
            PairingNotice.Problem("Connected, but couldn't get ready"),
            PairingNotice.of(BuiltinShellStatus.Failed(BuiltinShellFailure.HelperStartFailed), PairingDiscovery.Found(5)),
        )
    }

    @Test
    fun discoveryAfterAClosedWindowUpdatesTheNoticeOnlyWhenANewPortIsFound() {
        val failure = BuiltinShellStatus.Failed(BuiltinShellFailure.PairingWindowClosed)
        val retry = PairingNotice.of(failure, PairingDiscovery.Idle) as PairingNotice.EnterCode
        assertEquals(retry, PairingNotice.of(failure, PairingDiscovery.Searching))
        assertEquals(retry.copy(port = 38000), PairingNotice.of(failure, PairingDiscovery.Found(38000)))
    }

    /** Pairing revoked: the guide page has the user re-pair; once the pairing window is found it gets the input just like the unpaired case, while still searching it parks a quiet one first; when not searching it still asks the user back to Shiina. */
    @Test
    fun revokedPairingGetsTheInputOnceThePairingWindowIsFound() {
        val revoked = BuiltinShellStatus.Failed(BuiltinShellFailure.AuthorizationRevoked)
        assertEquals(PairingNotice.EnterCode(37001), PairingNotice.of(revoked, PairingDiscovery.Found(37001)))
        assertEquals(PairingNotice.EnterCode(null, quiet = true), PairingNotice.of(revoked, PairingDiscovery.Searching))
        assertEquals(PairingNotice.Problem("Pairing expired"), PairingNotice.of(revoked, PairingDiscovery.Idle))
        // Helper started by the USB start command stopped: no code input even while searching for the pairing window
        assertEquals(
            PairingNotice.Problem("Phone helper stopped"),
            PairingNotice.of(BuiltinShellStatus.Failed(BuiltinShellFailure.UsbHelperStopped), PairingDiscovery.Searching),
        )
        // A helper started by the USB start command that stopped must be started again by re-running the command; no code input even once the pairing window is found
        assertEquals(
            PairingNotice.Problem("Phone helper stopped"),
            PairingNotice.of(BuiltinShellStatus.Failed(BuiltinShellFailure.UsbHelperStopped), PairingDiscovery.Found(37001)),
        )
    }

    /** Once the pairing window is found, whether the notice offers code input matches, for every status, whether auto-read would try the code (PairingScreen.attempt). */
    @Test
    fun codeInputMatchesWhatAutoReadWouldTry() {
        val reading = PairingScreenReading("123456", null)
        val statuses = listOf(
            BuiltinShellStatus.NotPaired, BuiltinShellStatus.WirelessDebuggingOff, BuiltinShellStatus.Connecting, BuiltinShellStatus.Running,
        ) + BuiltinShellFailure.entries.map { BuiltinShellStatus.Failed(it) }
        statuses.forEach { s ->
            val input = PairingNotice.of(s, PairingDiscovery.Found(5)) is PairingNotice.EnterCode
            assertEquals(s.toString(), PairingScreen.attempt(reading, portFound = true, s, emptySet()) != null, input)
        }
    }

    @Test
    fun codeEntryPopsAtOnceWithoutAccessibilityAndWaitsForAutoRead() {
        val enter = PairingNotice.EnterCode(5)
        assertEquals(0L, PairingNotice.delayBefore(enter, autoRead = false))
        assertEquals(PairingNotice.AUTO_READ_GRACE_MS, PairingNotice.delayBefore(enter, autoRead = true))
        assertEquals(0L, PairingNotice.delayBefore(PairingNotice.Working, autoRead = true))
    }

    @Test
    fun realertsAreCappedAtThree() {
        val enter = PairingNotice.EnterCode(5)
        val waits = generateSequence(0) { it + 1 }.map { PairingNotice.realertAfter(enter, it) }.takeWhile { it != null }.toList()
        assertEquals(3, waits.size)
        assertEquals(PairingNotice.MAX_REALERTS, waits.size)
        // Later re-alerts wait longer
        assertEquals(waits.filterNotNull().sorted(), waits)
        // The wrong-code notice also re-alerts; other statuses do not
        assertEquals(PairingNotice.REALERT_MS[0], PairingNotice.realertAfter(PairingNotice.EnterCode(5, "x"), 0))
        listOf(PairingNotice.Working, PairingNotice.Done, PairingNotice.Problem("x")).forEach { assertNull(PairingNotice.realertAfter(it, 0)) }
    }

    @Test
    fun aSubmittedCodeShowsPairingUntilThePairingStarts() {
        val revoked = BuiltinShellStatus.Failed(BuiltinShellFailure.AuthorizationRevoked)
        // Code submitted, pairing not started yet: ignore the pre-submission status and do not finish (same when the helper was already running; the status still changes once pairing starts)
        assertEquals(PairingNotice.Working to false, PairingNotice.follow(revoked, PairingDiscovery.Searching, repairing = false, submitted = true))
        assertEquals(PairingNotice.Working to false, PairingNotice.follow(BuiltinShellStatus.Running, PairingDiscovery.Searching, repairing = false, submitted = true))
        // Without a submitted code, follow the status as usual
        assertEquals(PairingNotice.Problem("Pairing expired") to false, PairingNotice.follow(revoked, PairingDiscovery.Idle, repairing = false, submitted = false))
    }

    @Test
    fun followingEndsOnlyWhenRunningOutsideARepair() {
        // During a re-pair the old running status does not count as paired: do not finish, and park the quiet code-entry notice just like the unpaired case
        assertEquals(PairingNotice.EnterCode(null, quiet = true) to false, PairingNotice.follow(BuiltinShellStatus.Running, PairingDiscovery.Searching, repairing = true, submitted = false))
        assertEquals(PairingNotice.Done to true, PairingNotice.follow(BuiltinShellStatus.Running, PairingDiscovery.Idle, repairing = false, submitted = false))
    }

    /** Notice sequence of one pairing: quietly parked first, replaced by the popping one once the window is found, pairing after the code is submitted, success and finish once paired; adjacent notices always differ (re-post only on change). */
    @Test
    fun aPairingRunGoesQuietThenAlertThenWorkingThenDone() {
        val steps = listOf(
            BuiltinShellStatus.NotPaired to PairingDiscovery.Searching,
            BuiltinShellStatus.NotPaired to PairingDiscovery.Found(37001),
            BuiltinShellStatus.Connecting to PairingDiscovery.Found(37001),
            BuiltinShellStatus.Running to PairingDiscovery.Idle,
        ).map { (s, d) -> PairingNotice.follow(s, d, repairing = false, submitted = false) }
        assertEquals(
            listOf(
                PairingNotice.EnterCode(null, quiet = true) to false,
                PairingNotice.EnterCode(37001) to false,
                PairingNotice.Working to false,
                PairingNotice.Done to true,
            ),
            steps,
        )
        // The notice once the window is found pops and re-alerts
        assertEquals(PairingNotice.REALERT_MS[0], PairingNotice.realertAfter(steps[1].first!!, 0))
    }

    @Test
    fun channelIsCreatedHighWhenMissing() {
        assertEquals(ChannelPlan.Create(PairingChannel.IDS.last()), PairingChannel.plan(emptyList()))
        assertEquals(PairingChannelHealth.Ready, PairingChannel.plan(emptyList()).health)
    }

    @Test
    fun channelKeepsWhatWorksMigratesOldOnesAndRespectsTheUser() {
        val old = PairingChannel.IDS.first()
        val new = PairingChannel.IDS.last()
        // Created by an old version and high enough: keep using it, do not change the id
        assertEquals(
            ChannelPlan.Use(old, PairingChannelHealth.Ready),
            PairingChannel.plan(listOf(ChannelSnapshot(old, NotificationManager.IMPORTANCE_HIGH, userSet = false))),
        )
        // Created by an old version, not high enough, untouched by the user: rebuild under a new id
        assertEquals(
            ChannelPlan.Create(new),
            PairingChannel.plan(listOf(ChannelSnapshot(old, NotificationManager.IMPORTANCE_DEFAULT, userSet = false))),
        )
        // Lowered by the user: do not change it back, just notify
        assertEquals(
            ChannelPlan.Use(old, PairingChannelHealth.Lowered),
            PairingChannel.plan(listOf(ChannelSnapshot(old, NotificationManager.IMPORTANCE_DEFAULT, userSet = true))),
        )
        // Turned off by the user: nothing can be posted
        assertEquals(
            ChannelPlan.Use(new, PairingChannelHealth.Off),
            PairingChannel.plan(listOf(ChannelSnapshot(new, NotificationManager.IMPORTANCE_NONE, userSet = true))),
        )
        // Even the newest id is not high enough and no newer one to switch to: notify only
        assertEquals(
            ChannelPlan.Use(new, PairingChannelHealth.Lowered),
            PairingChannel.plan(listOf(ChannelSnapshot(new, NotificationManager.IMPORTANCE_LOW, userSet = false))),
        )
        // When old and new both exist, the new one wins
        assertEquals(
            ChannelPlan.Use(new, PairingChannelHealth.Ready),
            PairingChannel.plan(
                listOf(
                    ChannelSnapshot(old, NotificationManager.IMPORTANCE_LOW, userSet = true),
                    ChannelSnapshot(new, NotificationManager.IMPORTANCE_HIGH, userSet = false),
                ),
            ),
        )
    }
}
