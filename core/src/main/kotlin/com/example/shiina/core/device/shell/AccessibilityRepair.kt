package com.example.shiina.core.device.shell

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Shiina's accessibility service as the App sees it: whether it is in the system list ([enabled]), and whether the service instance is connected ([connected]). */
data class A11yObservation(val enabled: Boolean, val connected: Boolean) {
    /**
     * When the service is not running it must be repaired: whether it is enabled in the system but never bound (the system treated it as crashed after the process was killed),
     * or it was taken out of the system list (which a force-stop does). To turn it off, turn off "Open accessibility for me".
     */
    val stuck: Boolean get() = !connected
}

/** Which step automatic accessibility-service restart has reached: whoever needs the service decides from this whether to wait longer or give up at once. */
enum class RepairPhase {
    /** Nothing to repair (service connected, user turned off "open for me" in Shiina, helper absent, or gave up after two tries). */
    Idle,
    /** Stuck; wait a while first to see whether the system connects on its own. */
    Pending,
    /** Removing and re-adding now, waiting for the service to connect. */
    Repairing,
}

/**
 * The result of the last automatic accessibility-service restart (memory only, for a one-line summary on the settings page, self-check and diagnostics).
 * [error] is the reason the last system-settings write failed when unsuccessful; null when every command succeeded and only the service never connected.
 */
data class RepairOutcome(val restarted: Boolean, val atMillis: Long, val attempts: Int, val error: String? = null)

/**
 * Automatically turn on Shiina's accessibility service when it is not running: while the built-in helper runs, use it to write Shiina's service back into the system list
 * ([RecoveryPermissions.restartAccessibility]: remove then re-add when already listed so the system rebinds, add directly when absent).
 * When the App itself holds permission to modify system settings ([direct]), write directly without waiting for the helper (works with wireless debugging off).
 * Look only at three states: the service ([A11yObservation]), the built-in helper, and whether the user has unlocked; re-judge on any change, never poll.
 *
 * - Repair whenever not running; ignore only when the user turned off "Open accessibility for me" in Shiina.
 * - Before the user has ever unlocked after boot (credential-encrypted storage still locked), a service that does not support direct boot cannot bind anyway: do not repair then,
 * judge again after the user unlocks ([watch]'s unlocked becomes true), repairing as still needed.
 * - When first stuck, wait [GRACE_MS] first: just-started processes usually connect immediately, no action needed.
 * - At most [MAX_ATTEMPTS] tries per stuck episode, intervals lengthening each time; if still unconnected, stop and leave the hint for manual handling in the UI.
 *   Only a connected service closes this episode; a later disconnect recounts.
 */
class AccessibilityRepair(
    private val restart: suspend (gapMs: Long) -> PermissionResult,
    private val consent: () -> RecoveryConsent,
    /** True when the App can itself write system settings (holding the modify-system-settings permission): then no need to wait for the built-in helper. */
    private val direct: () -> Boolean = { false },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val _last = MutableStateFlow<RepairOutcome?>(null)
    val last: StateFlow<RepairOutcome?> = _last.asStateFlow()

    private val _phase = MutableStateFlow(RepairPhase.Idle)
    val phase: StateFlow<RepairPhase> = _phase.asStateFlow()

    private enum class Result { Restored, GaveUp, Interrupted }

    private data class WatchInputs(
        val service: A11yObservation,
        val helper: BuiltinShellStatus,
        val unlocked: Boolean,
    )

    /**
     * Watch continuously until cancelled. State changes during repair (including our own remove-and-re-add) are re-judged from the latest copy.
     * [unlocked] is whether the user has unlocked since boot; do not repair before unlocking, and its change at unlock triggers a re-judgement here.
     */
    suspend fun watch(
        service: StateFlow<A11yObservation>,
        helper: StateFlow<BuiltinShellStatus>,
        unlocked: StateFlow<Boolean> = MutableStateFlow(true),
    ) {
        var exhausted = false
        combine(service, helper, unlocked, ::WatchInputs).conflate().collect { (s, h, u) ->
            if (s.connected) {
                exhausted = false
                return@collect
            }
            if (exhausted || !eligible(s, h, u)) return@collect
            try {
                _phase.value = RepairPhase.Pending
                delay(GRACE_MS)
                if (!eligible(service.value, helper.value, unlocked.value)) return@collect
                _phase.value = RepairPhase.Repairing
                exhausted = repair(service, helper, unlocked) == Result.GaveUp
            } finally {
                _phase.value = RepairPhase.Idle
            }
        }
    }

    private fun eligible(s: A11yObservation, h: BuiltinShellStatus, unlocked: Boolean) =
        s.stuck && unlocked &&
            (direct() || h == BuiltinShellStatus.Running) && consent().wants(RecoveryCapability.Accessibility)

    private suspend fun repair(
        service: StateFlow<A11yObservation>,
        helper: StateFlow<BuiltinShellStatus>,
        unlocked: StateFlow<Boolean>,
    ): Result {
        var error: String? = null
        for (attempt in 1..MAX_ATTEMPTS) {
            if (attempt > 1) {
                delay(BACKOFF_MS * (attempt - 1))
                val s = service.value
                if (s.connected) return Result.Restored.also { record(true, attempt - 1) }
                if (!eligible(s, helper.value, unlocked.value)) return Result.Interrupted
            }
            val result = restart(GAP_MS * attempt)
            error = (result as? PermissionResult.Failed)?.detail
            if (result == PermissionResult.Done &&
                withTimeoutOrNull(CONNECT_TIMEOUT_MS) { service.first { it.connected } } != null
            ) {
                return Result.Restored.also { record(true, attempt) }
            }
        }
        record(false, MAX_ATTEMPTS, error)
        return Result.GaveUp
    }

    private fun record(restarted: Boolean, attempts: Int, error: String? = null) {
        _last.value = RepairOutcome(restarted, now(), attempts, error)
    }

    companion object {
        const val GRACE_MS = 3_000L
        const val MAX_ATTEMPTS = 2
        /** Pause between remove and re-add, lengthening each time (1 second, 2 seconds): two writes too close together may leave the system seeing only the final list. */
        const val GAP_MS = 1_000L
        const val BACKOFF_MS = 5_000L
        const val CONNECT_TIMEOUT_MS = 8_000L
        /** How long at most from stuck to giving up: wait first, two remove-and-re-adds each waiting for connection, one backoff between, plus slack for running commands. */
        const val WORST_CASE_MS = GRACE_MS + MAX_ATTEMPTS * CONNECT_TIMEOUT_MS + GAP_MS * 3 + BACKOFF_MS + 2_000L

        /**
         * When the accessibility service is needed, wait for it: first wait the usual [baseMs]; if still unconnected but repair is about to happen or in progress ([phase] is not Idle),
         * keep waiting until it connects or the repairing side stops (repaired means the service is already connected; gave up returns null), at most [capMs] in total.
         * With nothing to repair it behaves as before: [baseMs] expiry returns null.
         */
        suspend fun <T : Any> awaitService(
            service: StateFlow<T?>,
            phase: StateFlow<RepairPhase>,
            baseMs: Long,
            capMs: Long = WORST_CASE_MS,
        ): T? {
            withTimeoutOrNull(baseMs) { service.filterNotNull().first() }?.let { return it }
            if (phase.value == RepairPhase.Idle) return service.value
            return withTimeoutOrNull((capMs - baseMs).coerceAtLeast(0)) {
                combine(service, phase, ::Pair).first { (s, p) -> s != null || p == RepairPhase.Idle }.first
            }
        }
    }
}
