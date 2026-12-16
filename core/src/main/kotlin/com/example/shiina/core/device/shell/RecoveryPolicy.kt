package com.example.shiina.core.device.shell

import kotlinx.coroutines.delay

/** The few things looked at when deciding whether to restart the helper. */
data class RecoveryInputs(
    /** A pairing key is stored on this machine. */
    val paired: Boolean,
    /** The system's wireless-debugging switch; null on some phones that cannot read it. */
    val wirelessDebugging: Boolean?,
    val status: BuiltinShellStatus,
)

enum class StopReason {
    NotPaired,
    /** Wireless debugging is off: wait for it to be turned on (retriggered by whoever watches the switch). */
    WirelessDebuggingOff,
    /** The failure category needs the user to act (re-pair, connect Wi-Fi); retrying does not help. */
    NeedsUser,
    OutOfAttempts,
}

sealed interface RecoveryDecision {
    data object Healthy : RecoveryDecision
    /** Reconnect once with the paired key after waiting [delayMs]. */
    data class Try(val delayMs: Long) : RecoveryDecision
    /** Someone else is connecting: wait [delayMs] and look again; do not stack another reconnect. */
    data class Wait(val delayMs: Long) : RecoveryDecision
    data class Stop(val reason: StopReason) : RecoveryDecision
}

data class RecoveryOutcome(val recovered: Boolean, val attempts: Int, val stoppedBecause: StopReason?)

/**
 * When the helper is absent, when to restart it, at what interval, and how many tries. Unplugging USB and adbd restarts carry away every shell-identity process,
 * so "how it disappeared" is not distinguished: as long as pairing remains, wireless debugging is not confirmed off, and the failure needs no user action, reconnect with backoff.
 * Whether the network is trusted cannot be read, so always try first; failure speaks through the connection result.
 */
object RecoveryPolicy {
    const val MAX_ATTEMPTS = 5
    const val BASE_DELAY_MS = 2_000L
    const val MAX_DELAY_MS = 30_000L

    /** First try immediately, then after 2, 4, 8, 16 seconds... capped at 30 seconds. */
    fun backoffMs(attempt: Int): Long =
        if (attempt <= 0) 0L else (BASE_DELAY_MS shl (attempt - 1).coerceAtMost(20)).coerceAtMost(MAX_DELAY_MS)

    fun decide(inputs: RecoveryInputs, attempts: Int): RecoveryDecision {
        val s = inputs.status
        return when {
            s == BuiltinShellStatus.Running -> RecoveryDecision.Healthy
            !inputs.paired || s == BuiltinShellStatus.NotPaired -> RecoveryDecision.Stop(StopReason.NotPaired)
            inputs.wirelessDebugging == false -> RecoveryDecision.Stop(StopReason.WirelessDebuggingOff)
            s is BuiltinShellStatus.Failed && needsUser(s.reason) -> RecoveryDecision.Stop(StopReason.NeedsUser)
            attempts >= MAX_ATTEMPTS -> RecoveryDecision.Stop(StopReason.OutOfAttempts)
            s == BuiltinShellStatus.Connecting -> RecoveryDecision.Wait(backoffMs(attempts).coerceAtLeast(BASE_DELAY_MS))
            else -> RecoveryDecision.Try(backoffMs(attempts))
        }
    }

    private fun needsUser(f: BuiltinShellFailure) = f.defaultFix != BuiltinShellFix.Retry

    /**
     * Keep trying per [decide] until recovery or stopping. [attempt] is one reconnect (in the real implementation `BuiltinShellControl.retry()`,
     * which throws nothing and writes its result into the status); [inputs] is re-read every round.
     */
    suspend fun recover(
        inputs: suspend () -> RecoveryInputs,
        attempt: suspend () -> Unit,
        sleep: suspend (Long) -> Unit = { delay(it) },
    ): RecoveryOutcome {
        var attempts = 0
        while (true) {
            when (val d = decide(inputs(), attempts)) {
                RecoveryDecision.Healthy -> return RecoveryOutcome(recovered = true, attempts = attempts, stoppedBecause = null)
                is RecoveryDecision.Stop -> return RecoveryOutcome(recovered = false, attempts = attempts, stoppedBecause = d.reason)
                is RecoveryDecision.Wait -> { sleep(d.delayMs); attempts++ }
                is RecoveryDecision.Try -> { sleep(d.delayMs); attempt(); attempts++ }
            }
        }
    }
}

/** At boot, whether "auto-restore after reboot" should act: look at whether it is already in effect (on by default, or previously restored counts), not at whether the user ever toggled the switch. */
object BootRestore {
    const val MIN_SDK = 31

    enum class Gate { Act, Skip, PermissionMissing }

    fun gate(sdkInt: Int, consent: RecoveryConsent, holdsPermission: Boolean): Gate = when {
        sdkInt < MIN_SDK || !consent.isApplied(RecoveryCapability.RestoreAfterReboot) -> Gate.Skip
        !holdsPermission -> Gate.PermissionMissing
        else -> Gate.Act
    }
}

/** The result of the last boot-time auto-restore, shown truthfully on the settings page. */
enum class RestoreOutcome {
    Restored,
    /** This item was turned on, but the modify-system-settings permission is no longer held. */
    PermissionMissing,
    /** Writing the wireless-debugging switch was refused by the system or had no effect: this phone does not support auto-turning it on at boot. */
    SettingUnavailable,
    /** The switch is on, but connection failed (e.g. not on a trusted Wi-Fi). */
    NotRecovered,
}
