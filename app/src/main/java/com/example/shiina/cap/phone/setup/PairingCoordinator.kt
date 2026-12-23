package com.example.shiina.cap.phone.setup

import com.example.shiina.diagnostics.DiagLog

import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.example.shiina.a11y.ScreenAccessibility
import com.example.shiina.cap.phone.PhoneServices
import com.example.shiina.core.device.shell.BuiltinShellControl
import com.example.shiina.core.device.shell.BuiltinShellFailure
import com.example.shiina.core.device.shell.BuiltinShellStatus
import com.example.shiina.core.device.shell.PairingCode
import com.example.shiina.core.device.shell.PairingDiscovery
import com.example.shiina.settings.ui.PhoneSetupCopy
import com.example.shiina.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A whole pairing run: find the pairing window, read the pairing code itself while accessibility is on ([PairingCodeReader]),
 * post a notification with an input field when it cannot be read, hand the code to the built-in helper [control], and show the result.
 * Lives with the process, not the UI (Shiina's UI is no longer in the foreground while the user reads the code in system Settings): built by [com.example.shiina.cap.phone.PhoneServices].
 */
class PairingCoordinator(context: Context, private val control: BuiltinShellControl) {
    private val app = context.applicationContext
    /** Pairing, retries, and unpairing also run here: they must finish even after the UI closes. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var watch: Job? = null
    private val deadline = SlidingDeadline(WINDOW_MS) { SystemClock.elapsedRealtime() }
    /** What the notification currently shows; check before re-alerting, since a newer state (such as a just-submitted code) supersedes the old one. */
    @Volatile private var shown: PairingNotice? = null
    private val _repairing = MutableStateFlow(false)
    /** The user tapped 'Pair again' and the new pairing has not started yet: even a running helper must wait for the new pairing. */
    val repairing: StateFlow<Boolean> = _repairing
    /**
     * A code was submitted but pairing has not started yet (from [submit] until [pair] sets the state to 'Pairing'): throughout this time the notification always says 'Pairing'.
     * The notification no longer posts an error or input field based on the pre-submit state, and tracking does not end now either; see [PairingNotice.follow].
     */
    @Volatile private var submitted = false
    /** Distinguishes this wizard actually pairing from an already-paired helper reconnecting on its own. */
    @Volatile private var pairingAttempted = false

    fun startRepair() { _repairing.value = true }

    fun cancelRepair() { _repairing.value = false }

    /** Start a pairing run: as soon as the state becomes 'Pairing', end both the wait for re-pairing (so a stale running state cannot win as 'already done') and the post-submit wait ([submitted]). */
    suspend fun pair(code: String, port: Int?) = coroutineScope {
        Log.i(TAG, "pairing with ${if (port != null) "port $port" else "the found port"}")
        pairingAttempted = true
        val job = launch(start = CoroutineStart.UNDISPATCHED) { control.startPairing(code, port) }
        _repairing.value = false
        submitted = false
        job.join()
        resumeDiscoveryAfterClosedWindow()
    }

    @Synchronized
    private fun resumeDiscoveryAfterClosedWindow() {
        if (watch?.isActive == true &&
            control.status.value == BuiltinShellStatus.Failed(BuiltinShellFailure.PairingWindowClosed) &&
            control.pairingDiscovery.value == PairingDiscovery.Idle
        ) {
            control.startDiscovery()
        }
    }

    /** Start watching for pairing; if already watching, restart the deadline at [WINDOW_MS] from now instead of redoing everything (so the notification does not restart from the top). */
    fun begin() = begin(discover = true)

    @Synchronized
    private fun begin(discover: Boolean) {
        deadline.extend()
        if (discover) control.startDiscovery()
        if (watch?.isActive == true) {
            Log.i(TAG, "already watching; deadline extended")
            return
        }
        Log.i(TAG, "watching for pairing (status ${control.status.value}, accessibility ${ScreenAccessibility.instance.value != null})")
        pairingAttempted = false
        watch = scope.launch {
            val reader = launch { PairingCodeReader.run(app, control, this@PairingCoordinator) }
            val notices = launch {
                // The three values each arrive via their own coroutine, not necessarily in write order (an earlier 'Pairing' write may arrive late): always compute from the current values.
                // Read in reverse write order: pair writes 'Pairing' first, then clears repairing and submitted
                combine(control.status, control.pairingDiscovery, _repairing) { _, _, _ ->
                    val pending = submitted
                    val r = _repairing.value
                    val status = control.status.value
                    // Before publishing the bad-pairing-code state, the engine first keeps the port it received the reply on.
                    val discovery = control.pairingDiscovery.value
                    PairingNotice.follow(status, discovery, r, pending)
                }
                    .distinctUntilChanged()
                    .onEach { (notice, done) -> Log.i(TAG, "notice ${notice?.let { it::class.simpleName } ?: "none"} (discovery ${control.pairingDiscovery.value}, status ${control.status.value})${if (done) "; done" else ""}") }
                    .transformWhile { emit(it.first); !it.second }
                    // On any state change, drop pending posts and re-alerts that are not due yet
                    .collectLatest { notice ->
                        if (notice == null) return@collectLatest
                        post(notice)
                        if (notice == PairingNotice.Done && pairingAttempted) returnFromSettings()
                    }
            }
            if (!deadline.await(notices)) {
                Log.i(TAG, "stopped watching: no pairing within ${WINDOW_MS / 60_000} min")
                notices.cancel()
                cancelNotice()
            }
            reader.cancel()
            control.stopDiscovery()
        }
    }

    private suspend fun returnFromSettings(): Unit = withContext(Dispatchers.Main.immediate) {
        val service = ScreenAccessibility.instance.value ?: return@withContext
        if (!DeveloperOptionsNavigator.awaitSettingsAfterPairing(service)) return@withContext
        runCatching {
            service.startActivity(Intent(service, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { DiagLog.warn(TAG, "could not return to Shiina after pairing", it) }
    }

    /** Post [notice]; if ignored, post again after an interval, up to a cap. */
    private suspend fun post(notice: PairingNotice) {
        delay(PairingNotice.delayBefore(notice, autoRead = ScreenAccessibility.instance.value != null))
        show(notice)
        var sent = 0
        while (true) {
            delay(PairingNotice.realertAfter(notice, sent) ?: return)
            if (shown != notice) return
            show(notice)
            sent++
        }
    }

    private fun show(notice: PairingNotice) {
        Log.i(TAG, "show notification ${notice::class.simpleName}")
        shown = notice
        PairingNotifier.show(app, notice)
    }

    private fun cancelNotice() {
        shown = null
        PairingNotifier.cancel(app)
    }

    @Synchronized
    fun end(keepRepairing: Boolean = false) {
        if (watch?.isActive == true) Log.i(TAG, "stopped watching")
        watch?.cancel()
        watch = null
        if (!keepRepairing) _repairing.value = false
        control.stopDiscovery()
        cancelNotice()
    }

    /**
     * The code entered in the notification or guide page. Unless it is 6 digits, prompt a re-entry in place without trying, and return null; if valid, switch to 'Pairing' at once so the input field does not spin forever,
     * and return this pairing run (the notification side waits for it to finish before ending the broadcast; see [PairingCodeInput]).
     */
    fun submit(raw: String, port: Int?): Job? {
        val code = PairingCode.normalize(raw)
        if (code == null) {
            Log.i(TAG, "entered code is not 6 digits")
            show(PairingNotice.EnterCode(port, PhoneSetupCopy.NOTIFY_CODE_INVALID))
            return null
        }
        submitted = true
        begin(discover = false)
        show(PairingNotice.Working)
        return scope.launch { pair(code, port) }
    }

    private companion object {
        const val TAG = "ShiinaPairing"
        /** The pairing window stays open only briefly; if pairing has not succeeded this long after the last [begin], stop looking and wait for the next [begin]. */
        const val WINDOW_MS = 10 * 60_000L
    }
}

/**
 * Landing spot for the notification input field. The system may freeze background Shiina: receiving the broadcast unfreezes it, and it may freeze again as soon as the broadcast ends,
 * leaving pairing half done. So wait for pairing to finish (at most [HOLD_MS]) before ending the broadcast; during this time the process counts as handling the broadcast and will not be frozen as background.
 */
open class PairingCodeInput : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(PairingNotifier.KEY_CODE)?.toString() ?: return
        val port = intent.getIntExtra(PairingNotifier.EXTRA_PORT, -1).takeIf { it > 0 }
        val pairing = PhoneServices.of(context).pairing
        val job = pairing.submit(code, port) ?: return
        val pending = goAsync()
        pairing.scope.launch {
            try {
                withTimeoutOrNull(HOLD_MS) { job.join() }
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        /** A broadcast that does not end within its minimum 10 seconds counts as unresponsive; leave margin. That covers finding the pairing port (5 seconds) and then pairing; if the later connection is frozen it is merely delayed, and pairing is already recorded. */
        const val HOLD_MS = 8_000L
    }
}
