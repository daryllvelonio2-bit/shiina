package com.example.shiina.core.device.shell

import com.example.shiina.core.device.adb.AdbConnectionException
import com.example.shiina.core.device.adb.AdbKeyUnreadableException
import com.example.shiina.core.device.adb.AdbPairingException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Platform capabilities the engine needs. Blocking calls all run on the IO dispatcher. */
interface BuiltinShellPlatform {
    fun paired(): Boolean
    fun setPaired(paired: Boolean)
    /** Wireless-debugging switch; null when unreadable (does not block proceeding). */
    fun wirelessDebugging(): Boolean?
    fun wifiConnected(): Boolean
    suspend fun findPairingPorts(timeoutMs: Long): List<Int>
    /** Pair with a pairing code; throw [AdbPairingException] on failure. */
    fun pair(port: Int, code: String)
    /** Connect to local adbd and start the helper (without waiting for handoff); throw [AdbConnectionException] on failure, [AdbKeyUnreadableException] when the stored key is unreadable. */
    suspend fun launchHelper()
    /** Have the running helper undo its changes and exit; do nothing when there is none. */
    fun stopHelper()
    /** Delete the pairing key and handoff token; also turn off "Start with root" (unpairing means stopping phone operation, so the watchdog no longer brings the helper back via su). */
    fun forget()
    /** A helper was accepted over USB from a computer while unpaired: when it stops, tell the user how to restart it instead of treating it as never set up. Persisted. */
    fun usbStarted(): Boolean
    fun setUsbStarted(on: Boolean)
    /** Whether "Start with root" is usable right now (the user's switch, whether su exists, su's last answer); none of this route by default. */
    fun rootStart(): RootStart = RootStart.Off
    /**
     * Start the helper via su under a shell identity (without waiting for handoff) and return su's answer: on [SuAnswer.Granted] the helper is starting and the engine waits for handoff;
     * null when no su is found on the phone. Throw on failure (treated as an unknown reason).
     */
    suspend fun launchHelperAsRoot(): SuAnswer? = null
    /** Record su's answer, persisted; null forgets the last refusal (the user tapped Retry). */
    fun setRootAnswer(answer: SuAnswer?) {}
    /** The user explicitly tapped Retry after a Root failure. Returning true means the platform has initiated asynchronous authorization, to notify the engine when done. */
    fun requestRootStart(): Boolean = false
    /** Currently selected start channel; default [ShellTransport.Auto]. */
    fun transport(): ShellTransport = ShellTransport.Auto
    /** Persist and update the start-channel selection. */
    fun setTransport(transport: ShellTransport) {}
    /** Shizuku's install, run and authorization state right now; unavailable by default. */
    fun shizukuState(): ShizukuPlatformState = ShizukuPlatformState.Unavailable
    /** Invoke the helper via Shizuku (without waiting for handoff); return null on success, the concrete reason on failure. */
    suspend fun launchHelperViaShizuku(): BuiltinShellFailure? = BuiltinShellFailure.ShizukuNotRunning
    /** Shiina's key has been trusted on this machine's `adb tcpip` port (the user tapped "Allow USB debugging"): while the port is open Shiina can start the helper itself. Persisted. */
    fun localPortAuthorized(): Boolean = false
    fun setLocalPortAuthorized(on: Boolean) {}
    /**
     * Shiina can start Shizuku itself without a PC (own loopback ADB key + rish), and
     * auto-start is on. False by default; app wires its self-hosted Shizuku here.
     * When true, the engine treats "Shizuku installed but not running" as startable:
     * [startShizukuItself] is awaited, then the state is re-read and the helper launched via Shizuku.
     */
    fun canSelfStartShizuku(): Boolean = false
    /** Start Shizuku via Shiina's own loopback ADB identity; return true when it is running afterwards. Blocking; callers run it on IO. */
    suspend fun startShizukuItself(): Boolean = false
    /** Start the helper via this machine's `adb tcpip` port (without waiting for handoff); throw [AdbConnectionException] on failure. */
    suspend fun launchHelperViaLocalPort() {
        throw AdbConnectionException(AdbConnectionException.Reason.CONNECT_FAILED, "no local adb port")
    }
    /**
     * While this machine's `adb tcpip` port is open, have it remember Shiina's key: the phone pops up "Allow USB debugging?".
     * Return true when accepted; false when the port is closed or nobody allowed it.
     */
    suspend fun authorizeLocalPort(): Boolean = false
}

/** Watchdog restart interval for the helper: after the nth failure wait base*2^(n-1), capped at [maxMs]; stop after [maxAttempts] consecutive failures to wait for a person or a switch change. */
data class Backoff(val baseMs: Long = 2_000, val maxMs: Long = 60_000, val maxAttempts: Int = 5) {
    fun delayAfter(failures: Int): Long? {
        if (failures >= maxAttempts) return null
        return (baseMs shl (failures - 1).coerceIn(0, 20)).coerceAtMost(maxMs)
    }
}

object BuiltinShellFailures {
    fun ofPairing(reason: AdbPairingException.Reason) = when (reason) {
        AdbPairingException.Reason.WRONG_CODE -> BuiltinShellFailure.WrongCode
        // No pairing port connects: the pairing window may already have closed (the port disappears with the window)
        AdbPairingException.Reason.CONNECT_FAILED -> BuiltinShellFailure.PairingWindowClosed
        AdbPairingException.Reason.TLS_FAILED, AdbPairingException.Reason.PROTOCOL -> BuiltinShellFailure.Unknown
        AdbPairingException.Reason.NOT_LOCAL -> BuiltinShellFailure.NotLocal
    }

    fun ofConnection(reason: AdbConnectionException.Reason) = when (reason) {
        AdbConnectionException.Reason.UNAUTHORIZED -> BuiltinShellFailure.AuthorizationRevoked
        AdbConnectionException.Reason.NOT_LOCAL -> BuiltinShellFailure.NotLocal
        AdbConnectionException.Reason.CONNECT_FAILED,
        AdbConnectionException.Reason.TLS_FAILED,
        AdbConnectionException.Reason.PROTOCOL -> BuiltinShellFailure.ConnectFailed
    }

    /** Whether the watchdog retrying on its own can help: a revoked key, an invalid address, no Wi-Fi, missing Shizuku/authorization all wait for the user or a switch change. */
    fun retryable(f: BuiltinShellFailure) = f == BuiltinShellFailure.ConnectFailed ||
        f == BuiltinShellFailure.HelperStartFailed || f == BuiltinShellFailure.ShizukuBindFailed ||
        f == BuiltinShellFailure.Unknown
}

/**
 * Built-in helper status and watchdog. A present [helper] means the helper's Binder is in hand (Running);
 * when absent: if Shiina can start it itself ("Start with root" on and usable, or wireless debugging paired) first wait [graceMs] (a still-alive helper hands itself over after the Shiina process starts),
 * then start one: via su first (see [BuiltinShellPlatform.rootStart]), otherwise via adbd when su is unavailable or not enabled; retry failures per [backoff].
 * Record su refusals and non-answers, do not ask again on our own, and wait for the user to tap Retry.
 * When wireless debugging is off at helper-start time, turn it on for the user when [autoOn] exists (conditions and stop rules in [WirelessDebuggingAutoOn]).
 */
class BuiltinShellEngine(
    private val platform: BuiltinShellPlatform,
    private val helper: StateFlow<Any?>,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val backoff: Backoff = Backoff(),
    private val graceMs: Long = 3_000,
    private val handoffTimeoutMs: Long = 15_000,
    private val discoveryTimeoutMs: Long = 10 * 60_000L,
    private val pairingPortTimeoutMs: Long = 5_000,
    private val autoOn: WirelessDebuggingAutoOn? = null,
) : BuiltinShellControl {
    private val _status = MutableStateFlow(initialStatus())
    override val status: StateFlow<BuiltinShellStatus> = _status.asStateFlow()
    private val _discovery = MutableStateFlow<PairingDiscovery>(PairingDiscovery.Idle)
    override val pairingDiscovery: StateFlow<PairingDiscovery> = _discovery.asStateFlow()

    /** Exception category and description of the most recent pairing or connection failure (for diagnostics, unsanitized); cleared once connected. */
    @Volatile var lastError: String? = null
        private set

    private val launchLock = Mutex()
    private var failures = 0
    private var retryJob: Job? = null
    private val pairingLock = Mutex()
    private val discoveryLock = Mutex()
    private var discoveryJob: Job? = null
    private var pendingImmediate = false
    private var started = false

    override val paired: Boolean get() = platform.paired()

    override val transport: ShellTransport get() = platform.transport()

    override val shizukuStart: Boolean
        get() = platform.transport() != ShellTransport.WirelessDebugging &&
            (platform.shizukuState().ready || canSelfStart())

    override val restart: HelperRestart get() = when {
        platform.transport() == ShellTransport.Shizuku ||
            (platform.transport() == ShellTransport.Auto &&
                (platform.shizukuState().ready || (!platform.paired() && platform.shizukuState().installed))) -> HelperRestart.Shizuku
        platform.paired() -> HelperRestart.Wireless
        platform.localPortAuthorized() -> HelperRestart.LocalPort
        platform.usbStarted() -> HelperRestart.UsbCommand
        else -> HelperRestart.None
    }

    override val rootStart: Boolean get() = platform.rootStart() == RootStart.Ready

    /** Shiina can start the helper itself: by current channel, Shizuku, su, paired wireless debugging, or an authorized local port.
     *
     * Self-started Shizuku counts: when the user enabled it, "Shizuku installed but not
     * running" is startable — [launchSteps] will start Shizuku itself first, then re-read
     * the state. Without this the engine reported NotPaired forever on phones with no
     * wireless debugging and no root, even though Shiina could bring Shizuku up alone.
     */
    private fun selfStart(): Boolean = when (platform.transport()) {
        ShellTransport.Shizuku -> platform.shizukuState().ready || canSelfStart()
        ShellTransport.WirelessDebugging -> rootStart || adbStart()
        ShellTransport.Auto -> platform.shizukuState().ready || canSelfStart() || rootStart || adbStart()
    }

    /** True when Shiina may start Shizuku itself right now (auto-start on, Shizuku installed). */
    private fun canSelfStart(): Boolean =
        platform.canSelfStartShizuku() && platform.shizukuState().installed

    /** Startable via adbd: wireless debugging paired, or this machine's `adb tcpip` port has accepted Shiina's key. */
    private fun adbStart(): Boolean = platform.paired() || platform.localPortAuthorized()

    /** Accessed only by the helper-handoff collecting coroutine, preventing two handoffs from requesting authorization at once. */
    private var localPortAuthorization: Job? = null

    /**
     * The helper was started by a computer over USB (unpaired, local port never authorized): when the command also opened the local port, while the user is right by the phone have it accept Shiina's key,
     * so that afterwards, when the helper stops or Shiina updates, Shiina can start the helper itself via this port. Do nothing when the port is not open.
     */
    private fun askLocalPort() {
        if (localPortAuthorization?.isCompleted == false || platform.paired() || platform.localPortAuthorized()) return
        if (platform.rootStart() != RootStart.Off || platform.transport() == ShellTransport.Shizuku) return
        localPortAuthorization = scope.launch {
            val ok = runCatching { withContext(io) { platform.authorizeLocalPort() } }.getOrDefault(false)
            if (ok) platform.setLocalPortAuthorized(true)
        }
    }

    private fun initialStatus(): BuiltinShellStatus = when {
        helper.value != null -> BuiltinShellStatus.Running
        selfStart() -> BuiltinShellStatus.Connecting
        // A helper started by the computer may still be alive; wait for it to hand off
        platform.transport() != ShellTransport.Shizuku && platform.usbStarted() -> BuiltinShellStatus.Connecting
        else -> idleStatus()
    }

    /**
     * Status when Shiina cannot start the helper itself and holds no helper: in Shizuku mode report which Shizuku step is missing;
     * in auto mode, when unpaired with Shizuku installed, hint honestly too; otherwise look at root, a computer start, or unpaired.
     */
    private fun idleStatus(): BuiltinShellStatus =
        when (platform.transport()) {
            ShellTransport.Shizuku -> BuiltinShellStatus.Failed(platform.shizukuState().failure())
            ShellTransport.WirelessDebugging -> wirelessOrRootIdleStatus()
            ShellTransport.Auto -> {
                if (!platform.paired() && platform.rootStart() == RootStart.Off && !platform.usbStarted() && platform.shizukuState().installed) {
                    BuiltinShellStatus.Failed(platform.shizukuState().failure())
                } else {
                    wirelessOrRootIdleStatus()
                }
            }
        }

    private fun wirelessOrRootIdleStatus(): BuiltinShellStatus {
        platform.rootStart().failure?.let { return BuiltinShellStatus.Failed(it) }
        return if (platform.usbStarted()) BuiltinShellStatus.Failed(BuiltinShellFailure.UsbHelperStopped) else BuiltinShellStatus.NotPaired
    }

    /** Start watching the helper: restart on drop. Called only while the feature is enabled. */
    @Synchronized
    fun start() {
        if (started) return
        started = true
        var first = true
        scope.launch {
            helper.collect { h ->
                if (h != null) {
                    synchronized(this@BuiltinShellEngine) { failures = 0; retryJob?.cancel(); pendingImmediate = false }
                    lastError = null
                    autoOn?.reset()
                    // Arrived with neither pairing nor root or Shizuku: started by a computer over USB. Record it, so stopping knows how to hint.
                    if (!platform.paired() && platform.rootStart() == RootStart.Off && !shizukuStart && platform.transport() != ShellTransport.Shizuku) {
                        platform.setUsbStarted(true)
                        askLocalPort()
                    }
                    _status.value = BuiltinShellStatus.Running
                } else if (!selfStart()) {
                    // A helper still alive when the App just started will hand itself over; a mid-use drop may also be a new one handing over:
                    // wait a while before calling it stopped in either case, lest the UI flash "Stopped"
                    if (platform.transport() != ShellTransport.Shizuku && platform.usbStarted()) {
                        _status.value = BuiltinShellStatus.Connecting
                        schedule(graceMs)
                    } else {
                        _status.value = idleStatus()
                    }
                } else {
                    if (_status.value == BuiltinShellStatus.Running) _status.value = BuiltinShellStatus.Connecting
                    val alreadyImmediate = synchronized(this@BuiltinShellEngine) { pendingImmediate && retryJob?.isActive == true }
                    if (!alreadyImmediate) {
                        schedule(if (first) (if (shizukuStart) 0L else graceMs) else backoff.baseMs)
                    }
                }
                first = false
            }
        }
    }

/** Someone needs the helper but there is none: start one immediately when none is starting and no retry is queued. */
    fun need() {
        if (helper.value != null || !selfStart()) return
        synchronized(this) { if (retryJob?.isActive == true) return }
        if (launchLock.isLocked) return
        schedule(0)
    }

    /**
     * The "Start with root" switch or su's answer changed (the user opened, closed or re-authorized in Settings or the guidance page): when no helper is present, retry from scratch under the new situation;
     * when Shiina cannot start the helper itself, update the status honestly.
     */
    fun rootChanged() {
        if (platform.transport() == ShellTransport.Shizuku) return
        if (helper.value != null) return
        synchronized(this) {
            failures = 0
            retryJob?.cancel()
            retryJob = null
            pendingImmediate = false
        }
        if (selfStart()) schedule(0) else _status.value = idleStatus()
    }

    /** Switch start channel: stop the helper on the old channel and reconnect or update status per the new channel. */
    override fun selectTransport(transport: ShellTransport) {
        if (platform.transport() == transport) return
        platform.setTransport(transport)
        runCatching { platform.stopHelper() }
        synchronized(this) {
            failures = 0
            retryJob?.cancel()
            retryJob = null
            pendingImmediate = false
        }
        if (selfStart()) {
            _status.value = BuiltinShellStatus.Connecting
            schedule(0)
        } else {
            _status.value = idleStatus()
        }
    }

    /** Shizuku status or authorization changed: wireless-debugging-only mode does nothing; keep a present helper running; otherwise try immediately or update status honestly per the new state. */
    fun shizukuChanged() {
        if (platform.transport() == ShellTransport.WirelessDebugging) return
        synchronized(this) {
            failures = 0
            retryJob?.cancel()
            retryJob = null
            pendingImmediate = false
        }
        if (helper.value != null) return
        if (selfStart()) schedule(0) else _status.value = idleStatus()
    }

    /**
     * Wireless-debugging switch changed: retry from scratch as soon as it turns on. When turned off, change only the status and do not turn it on for the user right away (the user may have turned it off by hand); wait until the helper is needed.
     * While Shiina itself is writing this switch, do not follow along: the system may dial it back immediately, and the writing side judges.
     */
    fun wirelessDebuggingChanged() {
        // Starting the helper via su or pure Shizuku does not look at wireless debugging
        if (helper.value != null || !platform.paired() || rootStart || platform.transport() == ShellTransport.Shizuku) return
        if (autoOn?.writing == true) return
        if (platform.wirelessDebugging() == false) {
            if (!shizukuStart) _status.value = offStatus()
            return
        }
        autoOn?.reset()
        synchronized(this) { failures = 0 }
        schedule(0)
    }

    /**
     * Connected to Wi-Fi: retry immediately when previously stuck at "No Wi-Fi" (no internet needed); when wireless debugging can be turned on for the user,
     * stuck at wireless debugging off (including refusal on the previous network) also retries immediately. After a network change, refusals on the previous network no longer count.
     */
    fun wifiAvailable() {
        if (platform.transport() == ShellTransport.Shizuku) return
        autoOn?.reset()
        val s = _status.value
        val off = s == BuiltinShellStatus.WirelessDebuggingOff || s == BuiltinShellStatus.Failed(BuiltinShellFailure.WifiNotAllowed)
        if (s != BuiltinShellStatus.Failed(BuiltinShellFailure.NoWifi) && !(autoOn != null && off)) return
        synchronized(this) { failures = 0 }
        schedule(0)
    }

    /** Status shown while wireless debugging is off: say so honestly when the system just dialed it back on this Wi-Fi, otherwise simply off. */
    private fun offStatus(): BuiltinShellStatus =
        if (autoOn?.blocked?.value == AutoOnBlock.NotAllowedHere) BuiltinShellStatus.Failed(BuiltinShellFailure.WifiNotAllowed)
        else BuiltinShellStatus.WirelessDebuggingOff

    /** Wireless debugging off: turn it on for the user when possible and continue connecting on true when on and not dialed back; otherwise record the status and return false. */
    private suspend fun turnOnWirelessDebugging(): Boolean {
        val auto = autoOn ?: return false.also { _status.value = offStatus() }
        when (val g = auto.gate(platform.wifiConnected())) {
            AutoOnGate.Act -> {
                _status.value = BuiltinShellStatus.Connecting
                if (withContext(io) { auto.turnOn() }) return true
            }
            // Too close to the last write: come again at that time
            is AutoOnGate.Wait -> synchronized(this) {
                retryJob = scope.launch {
                    delay(g.ms)
                    launchOnce()
                }
            }
            is AutoOnGate.Skip -> Unit
        }
        _status.value = offStatus()
        return false
    }

    @Synchronized
    private fun schedule(delayMs: Long) {
        pendingImmediate = delayMs == 0L
        retryJob?.cancel()
        retryJob = scope.launch {
            delay(delayMs)
            launchOnce()
        }
    }

    /** Start the helper once. The whole stretch holds [launchLock]. */
    private suspend fun launchOnce(): Unit = launchLock.withLock { launchSteps() }

    private suspend fun launchSteps() {
        synchronized(this) { pendingImmediate = false }
        if (helper.value != null) return
        when (platform.transport()) {
            ShellTransport.Shizuku -> {
                var shizuku = platform.shizukuState()
                if (!shizuku.ready && canSelfStart()) {
                    // Laptop-free: bring Shizuku up ourselves (loopback adbd + rish), then re-read.
                    _status.value = BuiltinShellStatus.Connecting
                    runCatching { withContext(io) { platform.startShizukuItself() } }
                    shizuku = platform.shizukuState()
                }
                if (!shizuku.ready) {
                    failed(shizuku.failure())
                    return
                }
                _status.value = BuiltinShellStatus.Connecting
                val failure = attemptShizuku()
                if (failure == null) {
                    lastError = null
                    _status.value = BuiltinShellStatus.Running
                } else {
                    failed(failure)
                }
                return
            }
            ShellTransport.Auto -> {
                if (platform.shizukuState().ready || canSelfStart()) {
                    if (!platform.shizukuState().ready) {
                        _status.value = BuiltinShellStatus.Connecting
                        runCatching { withContext(io) { platform.startShizukuItself() } }
                    }
                    if (platform.shizukuState().ready) {
                        _status.value = BuiltinShellStatus.Connecting
                        val failure = attemptShizuku()
                        if (failure == null) {
                            lastError = null
                            _status.value = BuiltinShellStatus.Running
                            return
                        }
                        if (!rootStart && !adbStart()) {
                            failed(failure)
                            return
                        }
                    } else if (!rootStart && !adbStart()) {
                        // Self-start was allowed but Shizuku still isn't up (e.g. adbd TCP off
                        // after a reboot, or the ADB dialog not yet approved): say so honestly
                        // instead of falling through to "not paired".
                        _status.value = idleStatus()
                        return
                    }
                }
            }
            ShellTransport.WirelessDebugging -> Unit
        }
        // Root first: no pairing, no Wi-Fi needed; when that fails and wireless debugging is paired, continue via wireless debugging
        if (rootStart) {
            _status.value = BuiltinShellStatus.Connecting
            val failure = attemptRoot()
            if (failure == null) {
                lastError = null
                _status.value = BuiltinShellStatus.Running
                return
            }
            if (!adbStart()) {
                failed(failure)
                return
            }
        }
        // This machine's adb tcpip port: no pairing, no Wi-Fi needed; when the port is closed (most likely after a reboot) and unpaired, have the user plug in and run the command once more
        if (platform.localPortAuthorized()) {
            _status.value = BuiltinShellStatus.Connecting
            val failure = attemptLocalPort()
            if (failure == null) {
                lastError = null
                _status.value = BuiltinShellStatus.Running
                return
            }
            if (!platform.paired()) {
                failed(failure)
                return
            }
        }
        if (!platform.paired()) {
            _status.value = idleStatus()
            return
        }
        if (platform.wirelessDebugging() == false && !turnOnWirelessDebugging()) return
        _status.value = BuiltinShellStatus.Connecting
        val failure = attempt()
        if (failure == null) {
            lastError = null
            _status.value = BuiltinShellStatus.Running
            return
        }
        failed(failure)
    }

    /** Report failure; the watchdog schedules the next try per [backoff] when retrying on its own would help. */
    private fun failed(failure: BuiltinShellFailure) {
        _status.value = BuiltinShellStatus.Failed(failure)
        val next = synchronized(this) { ++failures }
        if (BuiltinShellFailures.retryable(failure)) backoff.delayAfter(next)?.let { d ->
            synchronized(this) {
                retryJob = scope.launch {
                    delay(d)
                    launchOnce()
                }
            }
        }
    }

    /** Start the helper once via Shizuku and wait for handoff. */
    private suspend fun attemptShizuku(): BuiltinShellFailure? {
        val failure = try {
            withContext(io) { platform.launchHelperViaShizuku() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastError = describe(e)
            return BuiltinShellFailure.ShizukuBindFailed
        }
        if (failure != null) {
            lastError = "shizuku: ${failure.name}"
            return failure
        }
        if (withTimeoutOrNull(handoffTimeoutMs) { helper.first { it != null } } != null) return null
        runCatching { platform.stopHelper() }
        lastError = "helper handoff timed out (shizuku)"
        return BuiltinShellFailure.ShizukuBindFailed
    }

    /** Start the helper once via su and wait for handoff; record su's answer (after refusal or silence, never ask again on our own). */
    private suspend fun attemptRoot(): BuiltinShellFailure? {
        val answer = try {
            withContext(io) { platform.launchHelperAsRoot() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastError = describe(e)
            return BuiltinShellFailure.Unknown
        } ?: return BuiltinShellFailure.RootUnavailable.also { lastError = "su not found" }
        platform.setRootAnswer(answer)
        return when (answer) {
            SuAnswer.Granted ->
                if (withTimeoutOrNull(handoffTimeoutMs) { helper.first { it != null } } != null) null
                else BuiltinShellFailure.HelperStartFailed.also { lastError = "helper handoff timed out (root)" }
            SuAnswer.Denied -> BuiltinShellFailure.RootDenied.also { lastError = "su denied" }
            SuAnswer.NoAnswer -> BuiltinShellFailure.RootNoAnswer.also { lastError = "su did not answer" }
            SuAnswer.WrongUid -> BuiltinShellFailure.RootNoShellUid.also { lastError = "su cannot switch to the shell uid" }
        }
    }

    /** Start the helper once via this machine's adb tcpip port and wait for handoff. Forget this route when the key is no longer accepted (the user revoked USB-debugging authorization). */
    private suspend fun attemptLocalPort(): BuiltinShellFailure? = try {
        withContext(io) { platform.launchHelperViaLocalPort() }
        if (withTimeoutOrNull(handoffTimeoutMs) { helper.first { it != null } } != null) null
        else BuiltinShellFailure.HelperStartFailed.also { lastError = "helper handoff timed out (local port)" }
    } catch (e: CancellationException) {
        throw e
    } catch (e: AdbConnectionException) {
        lastError = "local port: " + describe(e)
        if (e.reason == AdbConnectionException.Reason.UNAUTHORIZED) platform.setLocalPortAuthorized(false)
        if (e.reason == AdbConnectionException.Reason.UNAUTHORIZED || e.reason == AdbConnectionException.Reason.CONNECT_FAILED) {
            BuiltinShellFailure.UsbHelperStopped
        } else {
            BuiltinShellFailures.ofConnection(e.reason)
        }
    } catch (e: Exception) {
        lastError = "local port: " + describe(e)
        BuiltinShellFailure.Unknown
    }

    private suspend fun attempt(): BuiltinShellFailure? = try {
        withContext(io) { platform.launchHelper() }
        if (withTimeoutOrNull(handoffTimeoutMs) { helper.first { it != null } } != null) null
        else BuiltinShellFailure.HelperStartFailed.also { lastError = "helper handoff timed out" }
    } catch (e: CancellationException) {
        throw e
    } catch (e: AdbConnectionException) {
        lastError = describe(e)
        val f = BuiltinShellFailures.ofConnection(e.reason)
        if (f == BuiltinShellFailure.ConnectFailed && !platform.wifiConnected()) BuiltinShellFailure.NoWifi else f
    } catch (e: AdbKeyUnreadableException) {
        lastError = describe(e)
        BuiltinShellFailure.KeyUnreadable
    } catch (e: Exception) {
        lastError = describe(e)
        BuiltinShellFailure.Unknown
    }

    private fun describe(e: Exception): String =
        e.javaClass.simpleName + ((e as? AdbConnectionException)?.reason?.let { "($it)" } ?: (e as? AdbPairingException)?.reason?.let { "($it)" } ?: "") +
            (e.message?.let { ": " + it.take(200) } ?: "")

    override fun startDiscovery() {
        synchronized(this) {
            if (pairingLock.isLocked) return
            // Back at the pairing step after a wrong pairing code (guidance page refreshed, pairing dialog reopened): search again as usual, the reopened dialog's port has changed;
            // keep the just-answered port until the new one is found, so the notification input box does not vanish, and swap in the new one when found
            val answered = (_discovery.value as? PairingDiscovery.Found)
                ?.takeIf { _status.value == BuiltinShellStatus.Failed(BuiltinShellFailure.WrongCode) }
            // Still searching also restarts: the user is back on pairing, timing from now
            discoveryJob?.cancel()
            if (answered == null) _discovery.value = PairingDiscovery.Searching
            discoveryJob = scope.launch {
                val ports = findPairingPorts(discoveryTimeoutMs)
                synchronized(this@BuiltinShellEngine) {
                    ensureActive()
                    _discovery.value = ports.firstOrNull()?.let { PairingDiscovery.Found(it, ports.drop(1)) }
                        ?: answered ?: PairingDiscovery.Idle
                }
            }
        }
    }

    // Wait for the previous search to unregister its system listener before querying, including background searches cancelled during pairing.
    private suspend fun findPairingPorts(timeoutMs: Long): List<Int> = discoveryLock.withLock {
        withContext(io) { platform.findPairingPorts(timeoutMs) }
    }

    override fun stopDiscovery() {
        synchronized(this) {
            discoveryJob?.cancel()
            discoveryJob = null
            _discovery.value = PairingDiscovery.Idle
        }
    }

    override suspend fun startPairing(code: String, port: Int?) {
        if (!pairingLock.tryLock()) return
        try {
            val previousStatus = _status.getAndUpdate { BuiltinShellStatus.Connecting }
            val candidates = synchronized(this) {
                val found = _discovery.value as? PairingDiscovery.Found
                stopDiscovery()
                listOfNotNull(port, found?.port) + found?.otherPorts.orEmpty()
            }
            try {
                pairWithFallback(code, candidates)
            } catch (e: CancellationException) {
                _status.compareAndSet(BuiltinShellStatus.Connecting, previousStatus)
                throw e
            } catch (e: Exception) {
                val wrongCode = e as? WrongCodeAtPort
                val error = wrongCode?.error ?: e
                lastError = describe(error)
                val failure = (error as? AdbPairingException)?.let { BuiltinShellFailures.ofPairing(it.reason) }
                    ?: BuiltinShellFailure.Unknown
                synchronized(this) {
                    if (wrongCode != null) _discovery.value = PairingDiscovery.Found(wrongCode.port)
                    _status.value = BuiltinShellStatus.Failed(failure)
                }
                return
            }
            platform.setPaired(true)
            retry()
        } finally {
            pairingLock.unlock()
        }
    }

    private class WrongCodeAtPort(val port: Int, val error: AdbPairingException) : Exception(error)

    /** Try candidate ports in order; when none connect, look for a pairing port once more; throw when pairing fails. */
    private suspend fun pairWithFallback(code: String, candidates: List<Int>): Unit = withContext(io) {
        val tried = HashSet<Int>()
        var connectionFailure: AdbPairingException? = null
        fun tryPorts(ports: List<Int>): Boolean {
            for (port in ports) {
                ensureActive()
                if (port !in 1..65535 || !tried.add(port)) continue
                try {
                    platform.pair(port, code)
                    return true
                } catch (e: AdbPairingException) {
                    when (e.reason) {
                        AdbPairingException.Reason.WRONG_CODE -> throw WrongCodeAtPort(port, e)
                        AdbPairingException.Reason.CONNECT_FAILED -> connectionFailure = e
                        else -> throw e
                    }
                }
            }
            return false
        }
        if (tryPorts(candidates)) return@withContext
        if (tryPorts(findPairingPorts(pairingPortTimeoutMs))) return@withContext
        throw connectionFailure ?: AdbPairingException(AdbPairingException.Reason.CONNECT_FAILED, "pairing port not found")
    }

    override suspend fun retry() {
        synchronized(this) {
            failures = 0
            retryJob?.cancel()
            retryJob = null
            pendingImmediate = false
        }
        // The user watched the su refusal/silence hint and tapped Retry: the platform explicitly requests once more; the unauthorized state never auto-asks su
        val s = _status.value
        if (platform.transport() != ShellTransport.Shizuku && s is BuiltinShellStatus.Failed && s.reason in ROOT_ASKABLE) {
            if (platform.requestRootStart()) {
                _status.value = BuiltinShellStatus.Connecting
                return
            }
            platform.setRootAnswer(null)
        }
        // The user tapped Retry: the refusal from turning on wireless debugging for the user no longer counts (the system asks again on a disallowed network)
        autoOn?.reset()
        if (helper.value != null) {
            _status.value = BuiltinShellStatus.Running
            return
        }
        launchOnce()
    }

    override suspend fun unpair() {
        synchronized(this) {
            retryJob?.cancel()
            retryJob = null
            pendingImmediate = false
        }
        launchLock.withLock {
            withContext(io) {
                // Forget "started by computer" first: when the helper stops the status is simply unset, with no hint to run the command again
                platform.setUsbStarted(false)
                runCatching { platform.stopHelper() }
                platform.forget()
            }
            platform.setPaired(false)
            _status.value = BuiltinShellStatus.NotPaired
        }
    }

    private companion object {
        /** The failures after which tapping Retry asks su again. */
        val ROOT_ASKABLE = setOf(BuiltinShellFailure.RootDenied, BuiltinShellFailure.RootNoAnswer, BuiltinShellFailure.RootNoShellUid)
    }
}
