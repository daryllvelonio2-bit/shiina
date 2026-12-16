package com.example.shiina.core.device.shell

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Reason auto-turning-on wireless debugging stopped; after stopping, writes wait for a Wi-Fi change, the user turning it on by hand, a Retry tap, or the helper coming up. */
enum class AutoOnBlock {
    /** Wrote on, and the system immediately dialed it back off: this Wi-Fi has not been allowed wireless debugging yet (the system simultaneously asks the user whether to allow it). */
    NotAllowedHere,
    /** The system would not let us write (the write threw or returned failure). */
    Refused,
    /** Turned on for the user [WirelessDebuggingAutoOn.MAX_WRITES] times in a row and the helper still did not come up. */
    GaveUp,
}

/** Whether wireless debugging should be turned on for the user right now. */
sealed interface AutoOnGate {
    data object Act : AutoOnGate
    /** Too soon after the last write: come again after [ms]. */
    data class Wait(val ms: Long) : AutoOnGate
    data class Skip(val reason: AutoOnSkip) : AutoOnGate
}

enum class AutoOnSkip {
    /** The user turned off "Auto-turn-on wireless debugging" in Shiina. */
    Declined,
    /** Shiina holds no modify-system-settings permission. */
    NoPermission,
    /** Not on Wi-Fi: the system will not turn on wireless debugging without Wi-Fi (writing it would be dialed back anyway). */
    NoWifi,
    /** Already stopped; see [AutoOnBlock]. */
    Blocked,
}

/**
 * When the built-in helper must start but wireless debugging is off, turn it on for the user (on only, never off). Once the helper is up it no longer needs wireless debugging,
 * but restarting it (after a phone reboot, a Shiina update, or the helper disappearing) relies on wireless debugging; and stock Android turns it off when Wi-Fi disconnects and after reboots.
 *
 * Write only when the user has not turned off "Auto-turn-on wireless debugging", Shiina itself holds modify-system-settings permission, and Wi-Fi is connected.
 * When the helper must start the helper is of course absent, and running commands over a paired connection would first need wireless debugging, so the App writing directly is the only route; when that is impossible, do nothing and the UI still offers manual turn-on.
 *
 * Stock Android behaviour relied on (AdbDebuggingManager's handling of `adb_wifi_enabled`):
 * - After the setting is written to 1, the system checks the current Wi-Fi: with no Wi-Fi it immediately writes back 0;
 *   a network (by BSSID) not on the "always allow" list likewise immediately writes back 0, while popping a dialog asking the user "Allow wireless debugging on this network?" (with an "Always allow" checkbox).
 *   When the user allows, the system writes 1 back itself and opens it; refusal stays off.
 * - Network on the list: stays 1, then starts the wireless-debugging service (the port is found by the connect step as usual).
 * So after writing, watch [settleMs]: reading off within this window means this Wi-Fi has not been allowed yet, so stop ([AutoOnBlock.NotAllowedHere]),
 * never writing repeatedly (each write pops the dialog again), until a Wi-Fi change, the user turning it on by hand, a Retry tap, or the helper coming up ([reset]).
 * Some systems handle this setting differently (writes refused, writes ineffective); stop likewise instead of crawling each vendor's implementation.
 * Writes are spaced by [gapAfter]; also stop after [MAX_WRITES] consecutive writes with no helper coming up.
 */
class WirelessDebuggingAutoOn(
    /** Whether the user wants this item (did not turn off "Auto-turn-on wireless debugging" in Shiina). */
    private val wants: () -> Boolean,
    /** Shiina itself holds the modify-system-settings permission. */
    private val canWrite: () -> Boolean,
    /** The system's wireless-debugging switch; null when unreadable. */
    private val read: () -> Boolean?,
    /** Write the wireless-debugging switch on; return false or throw when the system will not let us write. */
    private val write: () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
    private val settleMs: Long = SETTLE_MS,
    private val pollMs: Long = POLL_MS,
) {
    private val _blocked = MutableStateFlow<AutoOnBlock?>(null)
    /** Reason for stopping; null when not stopped. For one line on the settings page and in status. */
    val blocked: StateFlow<AutoOnBlock?> = _blocked.asStateFlow()

    /** The system's reason when [AutoOnBlock.Refused] (the exception the write threw); null otherwise. Written before [blocked] changes. */
    @Volatile var refusal: String? = null
        private set

    /** Writing now, waiting for the system to process: switch changes in this window are judged here; nobody else follows along. */
    @Volatile var writing = false
        private set

    private var writes = 0
    private var lastWriteAt = 0L

    @Synchronized
    fun gate(wifi: Boolean): AutoOnGate {
        if (_blocked.value == null && writes >= MAX_WRITES) _blocked.value = AutoOnBlock.GaveUp
        return decide(wants(), canWrite(), wifi, _blocked.value, writes, now() - lastWriteAt)
    }

    /** Write on and wait for the system to finish processing. Return true when the switch stays on; on refusal or dial-back return false, record the reason and stop. */
    suspend fun turnOn(): Boolean {
        synchronized(this) {
            writing = true
            writes++
            lastWriteAt = now()
        }
        try {
            val written = runCatching(write)
            val accepted = written.getOrDefault(false)
            if (!accepted) refusal = written.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
            if (!accepted || read() == false) return false.also { block(if (accepted) AutoOnBlock.NotAllowedHere else AutoOnBlock.Refused) }
            var waited = 0L
            while (waited < settleMs) {
                delay(pollMs)
                waited += pollMs
                if (read() == false) return false.also { block(AutoOnBlock.NotAllowedHere) }
            }
            return true
        } finally {
            writing = false
        }
    }

    /** Wi-Fi changed, the user turned on wireless debugging by hand or tapped Retry, or the helper came up: start over. */
    @Synchronized
    fun reset() {
        writes = 0
        lastWriteAt = 0L
        refusal = null
        _blocked.value = null
    }

    private fun block(reason: AutoOnBlock) {
        _blocked.value = reason
    }

    companion object {
        /** How long after writing to watch for the system dialing it back; stock processes a settings change immediately on receipt and dials back within a few hundred milliseconds. */
        const val SETTLE_MS = 3_000L
        const val POLL_MS = 250L
        const val MAX_WRITES = 3
        const val BASE_GAP_MS = 10_000L
        const val MAX_GAP_MS = 5 * 60_000L

        /** Minimum gap before the next write after [writes] writes: no wait for the first, then 10 seconds, 20 seconds... capped at 5 minutes. */
        fun gapAfter(writes: Int): Long =
            if (writes <= 0) 0L else (BASE_GAP_MS shl (writes - 1).coerceAtMost(20)).coerceAtMost(MAX_GAP_MS)

        fun decide(wants: Boolean, canWrite: Boolean, wifi: Boolean, blocked: AutoOnBlock?, writes: Int, sinceLastMs: Long): AutoOnGate {
            if (!wants) return AutoOnGate.Skip(AutoOnSkip.Declined)
            if (!canWrite) return AutoOnGate.Skip(AutoOnSkip.NoPermission)
            if (blocked != null || writes >= MAX_WRITES) return AutoOnGate.Skip(AutoOnSkip.Blocked)
            if (!wifi) return AutoOnGate.Skip(AutoOnSkip.NoWifi)
            val gap = gapAfter(writes)
            return if (sinceLastMs < gap) AutoOnGate.Wait(gap - sinceLastMs) else AutoOnGate.Act
        }
    }
}
