package com.example.shiina.cap.phone.setup

import com.example.shiina.diagnostics.DiagLog

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.util.Log
import com.example.shiina.core.device.adb.AdbConnectPort
import com.example.shiina.core.device.adb.AdbConnection
import com.example.shiina.core.device.adb.ConnectCandidates
import com.example.shiina.core.device.adb.AdbPairing
import com.example.shiina.core.device.adb.AdbServiceTypes
import com.example.shiina.core.device.adb.AdbTls
import com.example.shiina.core.device.adb.LocalPortScan
import com.example.shiina.core.device.adb.NioPortScanner
import com.example.shiina.core.device.adb.PortCache
import com.example.shiina.core.device.shell.BuiltinShellEngine
import com.example.shiina.core.device.shell.BuiltinShellFailure
import com.example.shiina.core.device.shell.BuiltinShellPlatform
import com.example.shiina.core.device.shell.HelperHandoff
import com.example.shiina.core.device.shell.PermissionCommands
import com.example.shiina.core.device.shell.RecoveryCapability
import com.example.shiina.core.device.shell.RecoveryConsent
import com.example.shiina.core.device.shell.WirelessDebuggingAutoOn
import com.example.shiina.core.device.shell.ShellCommandRunner
import com.example.shiina.core.device.shell.ShellTransport
import com.example.shiina.core.device.shell.ShizukuPlatformState
import com.example.shiina.core.device.shell.SuAnswer
import com.example.shiina.core.device.shell.SuProbe
import com.example.shiina.cap.phone.shell.HelperHub
import com.example.shiina.cap.phone.shell.adb.AndroidAdb
import com.example.shiina.cap.phone.shell.adb.NsdAdbServiceFinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

/**
 * Real implementation of the built-in helper: pairing, starting the helper via on-device adbd or su, and the watchdog. Built by [com.example.shiina.cap.phone.PhoneServices];
 * [start] watches the helper from app start; [hub] is where the helper hands over its Binder; [consent] is the user's choice for those capabilities (it gates "turn on wireless debugging automatically").
 */
class BuiltinShellManager(context: Context, private val hub: HelperHub, private val consent: () -> RecoveryConsent) {
    private val app = context.applicationContext
    private var started = false

    private val _scanningPorts = MutableStateFlow(false)
    /** Scanning this device for the wireless debugging port (the guide shows 'Searching on this device...'). */
    val scanningPorts: StateFlow<Boolean> = _scanningPorts.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** On a rooted phone, the two switches 'Start phone helper with root' and 'Allow Shiina to run root commands'; when they change, let the watchdog retry with the new settings. */
    val root = RootControl(app, scope) { engine.rootChanged() }

    /** Official Shizuku API channel: check install/run/authorization and bind the UserService. */
    val shizuku = ShizukuController(app, hub, scope) { engine.shizukuChanged() }

    private val _transport = MutableStateFlow(
        ShellTransport.Auto,
    )
    val transport: StateFlow<ShellTransport> = _transport.asStateFlow()

    private val platform: AndroidPlatform by lazy {
        AndroidPlatform(
            app, hub, root, shizuku, scope,
            { _transport.value = it },
            { lastConnectCandidates = it },
            { _scanningPorts.value = it },
            { lastHelperLaunchStage = it },
            selfHostedShizukuProvider,
        )
    }

    /**
     * Late-bound self-hosted Shizuku: `PhoneServices` builds it after this manager,
     * so the platform reads it through this provider instead of a constructor cycle.
     * Null until wired (headless/tests) — self-start then simply reports unavailable.
     */
    @Volatile var selfHostedShizukuProvider: () -> SelfHostedShizuku? = { null }

    /** How many candidates each source offered at the last port lookup (for diagnostics); null if this process has not connected yet. */
    @Volatile var lastConnectCandidates: ConnectCandidates? = null
        private set

    /** The furthest definite stage the last helper launch reached; excludes passwords, addresses, command lines, and raw exception text. */
    @Volatile var lastHelperLaunchStage: String? = null
        private set

    /** Turn on wireless debugging for the user when starting the helper: only the app itself writes system settings (no other connection is available then). */
    val wirelessAutoOn: WirelessDebuggingAutoOn by lazy {
        WirelessDebuggingAutoOn(
            wants = { consent().wants(RecoveryCapability.AutoWirelessDebugging) },
            canWrite = { app.checkSelfPermission(PermissionCommands.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED },
            read = platform::wirelessDebugging,
            write = { DeveloperSettings.writeWirelessDebuggingOn(app.contentResolver) },
        )
    }

    /** Pairing client + watchdog. */
    val engine: BuiltinShellEngine by lazy {
        BuiltinShellEngine(
            platform, hub.shell, scope, Dispatchers.IO, autoOn = wirelessAutoOn,
        )
    }

    /**
     * Used by restore and the authorization switches: run through it while the helper is up (a helper started from a computer over USB works without a paired connection);
     * only when it is absent does each command connect separately to the paired adbd and disconnect afterwards.
     */
    val commandRunner = ShellCommandRunner { command ->
        withContext(Dispatchers.IO) {
            if (hub.shell.value == null && engine.shizukuStart) {
                engine.need()
                withTimeoutOrNull(SHIZUKU_COMMAND_WAIT_MS) { hub.shell.first { it != null } }
            }
            val running = hub.shell.value
            if (running != null) {
                running.runCommand(command)?.getString("output").orEmpty()
            } else if (engine.transport == ShellTransport.Shizuku) {
                throw IOException("Shizuku helper is not running")
            } else {
                platform.connect().use { it.exec(command).readText() }
            }
        }
    }

    /** The "start from a computer" script: rewritten whenever the helper comes and goes. */
    val usbScript = UsbStartScript(app, hub)

    /** Someone needs the helper but there is none: the watchdog starts one (only if paired), and the script is also prepared for use from a computer. */
    fun need() {
        engine.need()
        usbScript.refresh()
    }

    /** Refresh Shizuku status; notify the engine at once if it changed. */
    fun refreshShizuku(): ShizukuPlatformState {
        val before = shizuku.state.value
        val after = shizuku.refresh()
        if (after != before) engine.shizukuChanged()
        return after
    }

    /** Refresh Shizuku status on a background thread; notify the engine at once if it changed. */
    fun refreshShizukuAsync() {
        scope.launch(Dispatchers.IO) { refreshShizuku() }
    }

    /** The user entered a wireless debugging port on the guide page: carry it into the next connection (used once, then cached once connected) and retry. */
    suspend fun connectWithPort(port: Int) {
        platform.manualPort.set(port)
        engine.retry()
    }

    @Synchronized
    fun start() {
        if (started) return
        started = true
        // The 'start from a computer' script needs no wireless pairing, so it is
        // written on older systems too: below Android 12 it is the only way the
        // helper (and with it Shiina's virtual screen) can come up.
        usbScript.start()
        if (Build.VERSION.SDK_INT < MIN_SDK) return
        root.refresh()
        refreshShizukuAsync()
        val e = engine
        // Try to reconnect as soon as wireless debugging turns on; when it turns off the state immediately becomes "wireless debugging off"
        app.contentResolver.registerContentObserver(
            DeveloperSettings.wirelessDebuggingUri, false,
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) = e.wirelessDebuggingChanged()
            },
        )
        // When stuck on "no Wi-Fi" or with wireless debugging off, retry as soon as any Wi-Fi connects (internet access not required)
        runCatching {
            app.getSystemService(ConnectivityManager::class.java).registerNetworkCallback(
                NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) = e.wifiAvailable()
                },
            )
        }
        e.start()
        shizuku.start(refreshNow = false)
    }

    private class AndroidPlatform(
        private val app: Context,
        private val hub: HelperHub,
        private val root: RootControl,
        private val shizuku: ShizukuController,
        private val scope: CoroutineScope,
        private val onTransportChanged: (ShellTransport) -> Unit,
        private val candidates: (ConnectCandidates) -> Unit,
        private val scanning: (Boolean) -> Unit,
        private val launchStage: (String) -> Unit,
        private val selfHosted: () -> SelfHostedShizuku?,
    ) : BuiltinShellPlatform {
        /** The port the user entered, consumed by the next connection. */
        val manualPort = AtomicReference<Int?>(null)
        private val scan = LocalPortScan(NioPortScanner(), ::localHosts, { LocalPortScan.parseRange(portRangeText()) })
        private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        private val finder = NsdAdbServiceFinder(app)
        private val portCache = object : PortCache {
            override fun load() = prefs.getInt("port", 0).takeIf { it > 0 }
            override fun save(port: Int) { prefs.edit().putInt("port", port).apply() }
        }

        override fun paired() = Build.VERSION.SDK_INT >= MIN_SDK && prefs.getBoolean("paired", false)

        override fun setPaired(paired: Boolean) {
            prefs.edit().putBoolean("paired", paired).apply()
        }

        override fun rootStart() = root.rootStart()

        override fun setRootAnswer(answer: SuAnswer?) = root.setStartAnswer(answer)

        override fun requestRootStart(): Boolean {
            root.requestStart()
            return true
        }

        override fun transport(): ShellTransport =
            // No longer chosen in Settings: prefer Shizuku when ready, fall back to wireless debugging when unusable
            ShellTransport.Auto

        override fun setTransport(transport: ShellTransport) {
            prefs.edit().putString(KEY_TRANSPORT, transport.name).apply()
            onTransportChanged(transport)
        }

        override fun shizukuState(): ShizukuPlatformState = shizuku.state.value

        /**
         * Laptop-free self-start is available to **automatic** callers only when the
         * key is already silently authorized (probe passed, no pending latch).
         * Otherwise the watchdog must not offer the key: EMUI would raise the
         * "Allow USB debugging" dialog again and again. The manual Settings
         * buttons (Prepare / Start) remain the way to re-probe.
         */
        override fun canSelfStartShizuku(): Boolean {
            val host = selfHosted() ?: return false
            return host.state.value.autoStart && !host.state.value.authPending && host.state.value.authorized
        }

        /**
         * Start Shizuku through Shiina's own loopback ADB identity (rish), then refresh
         * the Shizuku state so the engine's re-read sees it running. Returns whether
         * Shizuku is running afterwards. Never throws into the watchdog.
         */
        override suspend fun startShizukuItself(): Boolean {
            val host = selfHosted() ?: return false
            val ok = runCatching { host.startBlocking() }.getOrDefault(false)
            runCatching { shizuku.refresh() }
            return ok || shizuku.state.value.running
        }

        override suspend fun launchHelperViaShizuku(): BuiltinShellFailure? {
            shizuku.launchHelper()?.let { return it }
            dropRootShizukuHelper()
            return null
        }

        /**
         * In Shizuku root mode the UserService runs as uid 0 and cannot create virtual displays (see [HelperHandoff.mustDropRoot]).
         * Ask it to start a built-in helper: as with adbd under root, that helper first drops to shell, then hands over via the provider (password, APK, and signature still checked).
         * Once handed over, drop the Shizuku one; if starting or handover fails, keep using the root one as before.
         */
        private suspend fun dropRootShizukuHelper() {
            val bound = withTimeoutOrNull(HANDOFF_WAIT_MS) { hub.shell.first { it != null } } ?: return
            val uid = runCatching { bound.identity()[0] }.getOrNull() ?: return
            if (!HelperHandoff.mustDropRoot(uid)) return
            val started = runCatching {
                bound.startShellHelper(app.applicationInfo.sourceDir, app.packageName, Process.myUid(), ownCertPin(app), hub.issueLaunchNonce())
            }.getOrDefault(false)
            if (!started) {
                DiagLog.warn(TAG, "shizuku runs as root and could not start a shell helper; keeping the root one")
                return
            }
            if (withTimeoutOrNull(HANDOFF_WAIT_MS) { hub.shell.first { it != null && it !== bound } } == null) {
                DiagLog.warn(TAG, "shell helper from shizuku root did not hand off; keeping the root one")
                return
            }
            Log.i(TAG, "shizuku runs as root: switched to a shell helper")
            shizuku.stopHelper()
        }

        /**
         * Start the same helper via su as the shell user: `su 2000 -c '<id -u; same command as wireless debugging>'`. Only after reading 2000
         * (su agreed and switched to shell) write the password to standard input; handover checks are identical to the wireless-debugging path (shell identity, APK, password, signature fingerprint).
         * Close standard input after handover (or on timeout); sh exits at end of input, and the helper, in its own setsid session, is unaffected.
         */
        override suspend fun launchHelperAsRoot(): SuAnswer? {
            val su = RootShell.su() ?: return null.also { root.suGone() }
            val command = HelperHandoff.rootCommand(app.applicationInfo.sourceDir, app.packageName, Process.myUid(), ownCertPin(app))
            val p = RootShell.start(SuProbe.shellArgs(su, command))
            val before = hub.shell.value
            try {
                val uid = try {
                    runInterruptible { RootShell.readUid(p, ROOT_ASK_MS) }
                } catch (e: TimeoutException) {
                    return SuAnswer.NoAnswer
                } catch (e: ExecutionException) {
                    return SuAnswer.Denied
                }
                when (uid) {
                    null -> return SuAnswer.Denied
                    HelperHandoff.SHELL_UID -> Unit
                    else -> return SuAnswer.WrongUid
                }
                p.outputStream.apply {
                    write(HelperHandoff.stdinLine(hub.issueLaunchNonce()))
                    flush()
                }
                withTimeoutOrNull(HANDOFF_WAIT_MS) { hub.shell.first { s -> s != null && s !== before } }
                return SuAnswer.Granted
            } finally {
                runCatching { p.outputStream.close() }
                if (!p.waitFor(2, TimeUnit.SECONDS)) p.destroy()
            }
        }

        override fun localPortAuthorized() = prefs.getBoolean(KEY_LOCAL_PORT, false)

        override fun setLocalPortAuthorized(on: Boolean) {
            prefs.edit().putBoolean(KEY_LOCAL_PORT, on).apply()
        }

        override suspend fun launchHelperViaLocalPort() {
            val tls = AndroidAdb.tls(AndroidAdb.identity(app))
            launchOver { AdbConnection.open(LOCALHOST, AdbConnectPort.TCPIP_PORT, tls, timeoutMs = LOCAL_PORT_TIMEOUT_MS) }
        }

        override suspend fun authorizeLocalPort(): Boolean = runCatching {
            val tls = AndroidAdb.tls(AndroidAdb.pairingIdentity(app))
            AdbConnection.open(LOCALHOST, AdbConnectPort.TCPIP_PORT, tls, timeoutMs = LOCAL_PORT_TIMEOUT_MS, offerKey = true).close()
            Log.i(PAIRING_TAG, "local adb port accepted our key")
            true
        }.getOrElse {
            Log.i(PAIRING_TAG, "local adb port not authorized: ${it.message}")
            false
        }

        override fun usbStarted() = prefs.getBoolean("usbStarted", false)

        override fun setUsbStarted(on: Boolean) {
            prefs.edit().putBoolean("usbStarted", on).apply()
        }

        // Reads null when this setting was never written: when unsure, do not block
        override fun wirelessDebugging(): Boolean? =
            Settings.Global.getString(app.contentResolver, DeveloperSettings.ADB_WIFI_ENABLED)?.let { it == "1" }

        override fun wifiConnected(): Boolean = runCatching {
            val cm = app.getSystemService(ConnectivityManager::class.java)
            @Suppress("DEPRECATION")
            cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
        }.getOrDefault(true)

        override suspend fun findPairingPorts(timeoutMs: Long): List<Int> =
            finder.findPorts(AdbServiceTypes.PAIRING, timeoutMs)
                .also { Log.i(PAIRING_TAG, if (it.isNotEmpty()) "found pairing ports $it" else "no pairing window within $timeoutMs ms") }

        override fun pair(port: Int, code: String) {
            AdbPairing(AndroidAdb.tls(AndroidAdb.pairingIdentity(app))).pair(LOCALHOST, port, code)
        }

        override suspend fun launchHelper() {
            launchStage("preparing")
            val tls = AndroidAdb.tls(AndroidAdb.identity(app))
            launchOver { connect(tls) }
        }

        /** Start the helper once a connection to adbd is obtained: shared by wireless debugging and the on-device adb tcpip port. */
        private suspend fun launchOver(open: suspend () -> AdbConnection) {
            // The helper verifies Shiina's signature before every handover
            val command = HelperHandoff.command(app.applicationInfo.sourceDir, app.packageName, Process.myUid(), ownCertPin(app))
            launchStage("adb_connecting")
            val connection = open()
            launchStage("adb_connected")
            // While the stream is open sh keeps waiting; close it after handover (or on timeout); the engine still judges the handover result from HelperHub
            val before = hub.shell.value
            connection.use {
                val stream = it.exec(command)
                launchStage("exec_opened")
                stream.write(HelperHandoff.stdinLine(hub.issueLaunchNonce()))
                launchStage("launch_nonce_written")
                val handedOff = withTimeoutOrNull(HANDOFF_WAIT_MS) { hub.shell.first { s -> s != null && s !== before } }
                launchStage(if (handedOff != null) "handoff_received" else "handoff_timeout")
            }
        }

        suspend fun connect(tls: AdbTls = AndroidAdb.tls(AndroidAdb.identity(app))): AdbConnection =
            AdbConnectPort(
                ::tlsPort, finder, portCache, report = candidates, scan = scan, manual = { manualPort.getAndSet(null) }, scanning = scanning,
            ).connect { host, port -> AdbConnection.open(host, port, tls) }

        /** When scanning ports, scan only this device itself: 127.0.0.1 and the Wi-Fi IPv4 address. */
        private fun localHosts(): List<String> = listOf(LOCALHOST) + runCatching {
            val cm = app.getSystemService(ConnectivityManager::class.java)
            @Suppress("DEPRECATION")
            cm.allNetworks.filter { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
                .flatMap { cm.getLinkProperties(it)?.linkAddresses.orEmpty() }
                .mapNotNull { (it.address as? Inet4Address)?.hostAddress }
        }.getOrDefault(emptyList())

        /** The system's ephemeral port range; some systems deny apps reading it, so fall back to a default range when unreadable. */
        private fun portRangeText(): String? = runCatching { File(PORT_RANGE_FILE).readText() }.getOrNull()

        override fun stopHelper() {
            val remaining = hub.shell.value
            hub.detachShizuku(remaining)
            val unbind = shizuku.prepareStop()
            if (unbind || remaining != null) {
                scope.launch(Dispatchers.IO) {
                    if (unbind) shizuku.unbindService()
                    // destroy exits the helper process on the spot, so this call usually ends with DeadObjectException
                    if (remaining != null) runCatching { remaining.destroy() }
                }
            }
        }

        override fun forget() {
            root.turnOffStart()
            hub.forget()
            AndroidAdb.forget(app)
            prefs.edit().remove("port").remove(KEY_LOCAL_PORT).apply()
        }

        @SuppressLint("PrivateApi")
        private fun tlsPort(): Int? = runCatching {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
                .invoke(null, TLS_PORT_PROPERTY) as String?
        }.getOrNull()?.trim()?.toIntOrNull()
    }

    companion object {
        /** The built-in helper is enabled from Android 12; older systems use a compatibility path without the newer display flags. */
        const val MIN_SDK = Build.VERSION_CODES.S
        private const val PREFS = "builtin_shell"
        private const val KEY_TRANSPORT = "transport"
        private const val SHIZUKU_COMMAND_WAIT_MS = 5_000L
        /** Shared with the other pairing sites (PairingCoordinator, PairingCodeReader), so one command shows the whole pairing story. */
        private const val PAIRING_TAG = "ShiinaPairing"
        private const val TAG = "ShiinaBuiltinShell"
        /** AOSP adbd writes the wireless debugging connection port in this system property; when unreadable, rely on the cache, mDNS, scanning local ports, and the user-entered port. */
        private const val TLS_PORT_PROPERTY = "service.adb.tls.port"
        private const val LOCALHOST = AdbConnectPort.LOCALHOST
        private const val KEY_LOCAL_PORT = "localPortAuthorized"
        private const val LOCAL_PORT_TIMEOUT_MS = 3_000
        private const val PORT_RANGE_FILE = "/proc/sys/net/ipv4/ip_local_port_range"
        private const val HANDOFF_WAIT_MS = 15_000L
        /** When the watchdog starts the helper via su, how long to wait for su to answer (immediate if already authorized; give the user time if an authorization dialog appears). */
        private const val ROOT_ASK_MS = 45_000L
    }
}
