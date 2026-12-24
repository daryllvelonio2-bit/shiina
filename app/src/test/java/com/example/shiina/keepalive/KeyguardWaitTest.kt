package com.example.shiina.keepalive

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * M36 — [KeyguardWait.isUnlockWakeAction]: only the user-unlocked
 * broadcast wakes a gated run; screen/power events must not, because
 * they do not by themselves clear the keyguard (the waiter re-reads
 * the live lock state on every wake regardless).
 *
 * The concurrent-waiter tests pin the M36 follow-up: waiters share one
 * dispatcher, so a waiter finishing out of order removes only itself
 * and must never restore a stale chain or drop the pre-existing
 * consumer. Events are delivered by invoking the installed
 * [DeviceStateWatcher.onStateChanged] handler directly (the same
 * entry point the watcher's receiver calls), with lock state driven
 * through Robolectric's shadow [KeyguardManager].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class KeyguardWaitTest {

    private val app: Context = RuntimeEnvironment.getApplication()

    /** Events the pre-existing consumer received, in order. */
    private val consumerEvents = CopyOnWriteArrayList<String?>()

    private val preExisting: (DeviceStateWatcher.State, String?) -> Unit = { _, action ->
        consumerEvents.add(action)
    }

    private fun shadowKeyguard() =
        Shadows.shadowOf(app.getSystemService(KeyguardManager::class.java) as KeyguardManager)

    private fun setLocked(locked: Boolean) {
        shadowKeyguard().setKeyguardLocked(locked)
        shadowKeyguard().setIsDeviceLocked(locked)
    }

    private fun state(locked: Boolean) = DeviceStateWatcher.State(
        interactive = true,
        keyguardLocked = locked,
        deviceLocked = locked,
        charging = false,
        timeZoneId = "UTC",
    )

    /** Live lock check: `awaitRunReady` re-reads it after every wake, so a
     *  constant-true lambda would loop forever (the unlock wake resumes the
     *  suspension but readiness never turns true). Mirrors production,
     *  which passes a live keyguard read. Read through the real
     *  [KeyguardManager] (the shadow's own getters are protected). */
    private fun isLiveLocked(): Boolean {
        val km = app.getSystemService(KeyguardManager::class.java) as KeyguardManager
        return km.isKeyguardLocked || km.isDeviceLocked
    }

    /** Delivers a broadcast exactly as the watcher's receiver would. */
    private fun deliver(action: String?) {
        DeviceStateWatcher.onStateChanged?.invoke(state(false), action)
    }

    @Before
    fun setUp() {
        setLocked(true)
        consumerEvents.clear()
        DeviceStateWatcher.onStateChanged = null
    }

    @After
    fun tearDown() {
        DeviceStateWatcher.onStateChanged = null
        setLocked(false)
    }

    @Test
    fun userPresentIsTheUnlockWake() {
        assertTrue(KeyguardWait.isUnlockWakeAction(Intent.ACTION_USER_PRESENT))
    }

    @Test
    fun screenAndPowerEventsDoNotWake() {
        assertFalse(KeyguardWait.isUnlockWakeAction(Intent.ACTION_SCREEN_ON))
        assertFalse(KeyguardWait.isUnlockWakeAction(Intent.ACTION_SCREEN_OFF))
        assertFalse(KeyguardWait.isUnlockWakeAction(Intent.ACTION_POWER_CONNECTED))
        assertFalse(KeyguardWait.isUnlockWakeAction(Intent.ACTION_POWER_DISCONNECTED))
        assertFalse(KeyguardWait.isUnlockWakeAction(null))
        assertFalse(KeyguardWait.isUnlockWakeAction(""))
    }

    @Test
    fun concurrentWaitersBothCompleteAndConsumerIsRestored() = runTest {
        DeviceStateWatcher.onStateChanged = preExisting
        val first = async { KeyguardWait.awaitUnlocked(app) { isLiveLocked() } }
        val second = async { KeyguardWait.awaitUnlocked(app) { isLiveLocked() } }
        runCurrent() // both waiters reach their suspension
        setLocked(false)
        deliver(Intent.ACTION_USER_PRESENT)
        first.await()
        second.await()
        assertSame(preExisting, DeviceStateWatcher.onStateChanged)
        assertEquals(listOf(Intent.ACTION_USER_PRESENT), consumerEvents.toList())
    }

    @Test
    fun olderWaiterCancellingFirstKeepsNewerWaiterWaking() = runTest {
        DeviceStateWatcher.onStateChanged = preExisting
        val first = async { KeyguardWait.awaitUnlocked(app) { isLiveLocked() } }
        val second = async { KeyguardWait.awaitUnlocked(app) { isLiveLocked() } }
        runCurrent()
        // The older waiter leaves first: it must remove only itself.
        first.cancel()
        runCurrent()
        assertTrue(first.isCancelled)
        setLocked(false)
        deliver(Intent.ACTION_USER_PRESENT)
        second.await()
        assertSame(preExisting, DeviceStateWatcher.onStateChanged)
        assertEquals(listOf(Intent.ACTION_USER_PRESENT), consumerEvents.toList())
    }

    @Test
    fun nonUnlockEventsForwardToConsumerWithoutWaking() = runTest {
        DeviceStateWatcher.onStateChanged = preExisting
        val waiter = async { KeyguardWait.awaitUnlocked(app) { isLiveLocked() } }
        runCurrent()
        deliver(Intent.ACTION_SCREEN_ON)
        runCurrent()
        assertFalse(waiter.isCompleted)
        setLocked(false)
        deliver(Intent.ACTION_USER_PRESENT)
        waiter.await()
        assertEquals(
            listOf(Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT),
            consumerEvents.toList(),
        )
        assertSame(preExisting, DeviceStateWatcher.onStateChanged)
    }

    @Test
    fun alreadyUnlockedAtSubscriptionWakesWithoutLeakingHandler() = runTest {
        DeviceStateWatcher.onStateChanged = preExisting
        // isLocked reports locked on the entry check, but the live
        // keyguard state read after subscription reports unlocked.
        setLocked(false)
        val waiter = async { KeyguardWait.awaitUnlocked(app) { isLiveLocked() } }
        runCurrent()
        waiter.await()
        assertSame(preExisting, DeviceStateWatcher.onStateChanged)
        assertTrue(consumerEvents.isEmpty())
    }

    @Test
    fun handlerInstalledOverDispatcherIsNotClobberedOnTeardown() = runTest {
        DeviceStateWatcher.onStateChanged = preExisting
        val waiter = async { KeyguardWait.awaitUnlocked(app) { isLiveLocked() } }
        runCurrent()
        // A consumer installed over the dispatcher mid-wait owns the slot now.
        val replacement: (DeviceStateWatcher.State, String?) -> Unit = { _, _ -> }
        DeviceStateWatcher.onStateChanged = replacement
        waiter.cancel()
        runCurrent()
        assertSame(replacement, DeviceStateWatcher.onStateChanged)
    }
}
