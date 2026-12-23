package com.example.shiina.cap.phone.setup

import com.example.shiina.diagnostics.DiagLog

import com.example.shiina.cap.phone.shell.HelperHub
import com.example.shiina.core.device.shell.A11yObservation
import com.example.shiina.core.device.shell.RecoveryCapability
import com.example.shiina.core.device.shell.RecoveryConsent
import com.example.shiina.core.device.shell.RestoreWish
import com.example.shiina.core.device.shell.RestoreWishSender
import com.example.shiina.shell.IShiinaShell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch

/**
 * Hands the "revive Shiina after it is killed" wish to the helper
 * ([RestoreWish]): capsule-on, a task running, consent to auto-open
 * accessibility, and whether the system list still has Shiina's service.
 * The helper cannot read Shiina settings, so it acts on the last wish handed over.
 */
class RestoreWishSync(
    private val hub: HelperHub,
    private val capsuleAlways: Flow<Boolean>,
    private val taskRunning: Flow<Boolean>,
    private val consent: Flow<RecoveryConsent>,
    private val accessibility: Flow<A11yObservation>,
) {
    private val sender = RestoreWishSender<IShiinaShell> { shell, wish ->
        runCatching { shell.setRestoreWish(wish.flags) }
            .onFailure { DiagLog.warn(TAG, "cannot hand the restore wish to the helper", it) }
            .isSuccess
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun start(scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)) {
        var lastOn: Boolean? = null
        val accessibilityOn = accessibility.map { it.enabled }.distinctUntilChanged().mapLatest { on ->
            if (!on && lastOn == true) delay(OFF_SETTLE_MS)
            lastOn = on
            on
        }
        val wishes = combine(capsuleAlways, taskRunning, consent, accessibilityOn) { always, busy, c, on ->
            RestoreWish.of(always, busy, c.wants(RecoveryCapability.Accessibility), on)
        }.distinctUntilChanged()
        scope.launch { combine(hub.shell, wishes, ::Pair).collect { (shell, wish) -> sender.update(shell, wish) } }
    }

    private companion object {
        const val TAG = "ShiinaRestoreWish"
        const val OFF_SETTLE_MS = 3_000L
    }
}
