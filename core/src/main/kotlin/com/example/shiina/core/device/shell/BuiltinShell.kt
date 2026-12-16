package com.example.shiina.core.device.shell

import kotlinx.coroutines.flow.StateFlow

/**
 * Current state of the built-in helper (the privileged process launched under a shell identity via on-device "wireless debugging", a computer, or su).
 * The UI, settings page and task entry points look only at this; pairing, connection and watchdog implementations each write their results as one of these.
 */
sealed interface BuiltinShellStatus {
    /** Never paired yet (or unpaired): run through the guidance. */
    data object NotPaired : BuiltinShellStatus

    /** Paired, but wireless debugging is off: it auto-connects once turned on. */
    data object WirelessDebuggingOff : BuiltinShellStatus

    /** Pairing, connecting or starting the helper. */
    data object Connecting : BuiltinShellStatus

    data object Running : BuiltinShellStatus

    /** Something failed: [reason] says which category, [fix] which one-tap repair path to take. */
    data class Failed(val reason: BuiltinShellFailure, val fix: BuiltinShellFix = reason.defaultFix) : BuiltinShellStatus
}

/** Failure category. Wording lives in the UI layer; here only distinguish cases where "what the user should do" differs. */
enum class BuiltinShellFailure(val defaultFix: BuiltinShellFix, val duringPairing: Boolean) {
    /** The pairing code was wrong or has expired. */
    WrongCode(BuiltinShellFix.RePair, duringPairing = true),
    /** The pairing window closed before the code was entered (no pairing port found). */
    PairingWindowClosed(BuiltinShellFix.RePair, duringPairing = true),
    /** Not on Wi-Fi: wireless debugging cannot be turned on or cannot connect. */
    NoWifi(BuiltinShellFix.OpenWifi, duringPairing = false),
    /** Shiina turned on wireless debugging for the user and the system immediately turned it off: this Wi-Fi has not been allowed wireless debugging yet; the user must turn it on and allow it by hand once. */
    WifiNotAllowed(BuiltinShellFix.OpenWirelessDebugging, duringPairing = false),
    /** Cannot connect to this device's wireless debugging. */
    ConnectFailed(BuiltinShellFix.Retry, duringPairing = false),
    /** The ADB target is not this machine's own address: caller error, not a network fault that recovers by itself. */
    NotLocal(BuiltinShellFix.Retry, duringPairing = false),
    /** The paired authorization is no longer accepted (revoked after long disuse, or deleted by the user in system settings). */
    AuthorizationRevoked(BuiltinShellFix.RePair, duringPairing = false),
    /** The pairing key is stored but unreadable: the device only recognizes that one key, so never swap silently; re-pair (only pairing swaps in a new key). */
    KeyUnreadable(BuiltinShellFix.RePair, duringPairing = false),
    /** Connected, but the helper failed to start or hand off. */
    HelperStartFailed(BuiltinShellFix.Retry, duringPairing = false),
    /**
     * A helper started by the USB start command stopped (most likely the phone rebooted) and wireless debugging was never paired, so Shiina cannot start it itself:
     * run the start command once more. Do not route to wireless debugging: some phones have no usable wireless debugging at all.
     */
    UsbHelperStopped(BuiltinShellFix.RunUsbCommand, duringPairing = false),
    /** "Start with root" was turned on, but su refused: do not ask again on our own; wait for the user to tap Retry (su asks again on retry). */
    RootDenied(BuiltinShellFix.Retry, duringPairing = false),
    /** su never answered (nobody tapped the authorization dialog): likewise wait for the user to tap Retry. */
    RootNoAnswer(BuiltinShellFix.Retry, duringPairing = false),
    /** "Start with root" was turned on, but no su is found on the phone (root was removed): turn this item off, or pair wireless debugging. */
    RootUnavailable(BuiltinShellFix.RePair, duringPairing = false),
    /** su agreed, but cannot switch to a shell identity: such an su cannot start the helper; use wireless debugging or a computer instead. */
    RootNoShellUid(BuiltinShellFix.RePair, duringPairing = false),
    /** Shizuku is not installed on the phone yet. */
    ShizukuNotInstalled(BuiltinShellFix.Retry, duringPairing = false),
    /** Shizuku is installed but its service is not running (e.g. not yet activated after a reboot). */
    ShizukuNotRunning(BuiltinShellFix.Retry, duringPairing = false),
    /** Shizuku is running but has not authorized Shiina yet. */
    ShizukuPermissionNeeded(BuiltinShellFix.Retry, duringPairing = false),
    /** The helper was invoked via Shizuku but could not be bound or handed over. */
    ShizukuBindFailed(BuiltinShellFix.Retry, duringPairing = false),
    Unknown(BuiltinShellFix.Retry, duringPairing = false),
}

enum class BuiltinShellFix {
    /** Connect once more with the already-paired key. */
    Retry,
    /** Run the pairing step again. */
    RePair,
    /** Go to the system Wi-Fi settings. */
    OpenWifi,
    /** Turn on wireless debugging by hand in developer options. */
    OpenWirelessDebugging,
    /** Run the USB start command once more (the UI shows the command with a copy button). */
    RunUsbCommand,
}

/**
 * What the helper relies on to come back after stopping depends on how it was last started. This governs where to point the user when stopped, and what the success and settings pages say.
 */
enum class HelperRestart {
    /** Never set up yet. */
    None,
    /** Wireless debugging was paired: Shiina restarts it itself via that route; after a phone reboot just turn wireless debugging on (unneeded when it can be turned on for the user). */
    Wireless,
    /**
     * Started only ever by the USB start command, never paired with wireless debugging: Shiina cannot start it itself, and when it stops (e.g. after a phone reboot) the command must be run once more.
     * Some phones have no usable wireless debugging and can only take this route, so this case never hints at turning on wireless debugging.
     */
    UsbCommand,
    /**
     * Started by the USB start command before, whose command also opened this machine's `adb tcpip` port and Shiina's key was accepted: until the next reboot,
     * whenever the helper stops or Shiina updates, Shiina restarts the helper itself via this port; after a reboot the port closes, so run the command once more.
     */
    LocalPort,
    /** Helper started via Shizuku: needs neither wireless debugging nor a computer command. */
    Shizuku,
}

/** Result of finding the pairing port published by the "Pair device with pairing code" window (local mDNS). */
sealed interface PairingDiscovery {
    data object Idle : PairingDiscovery
    data object Searching : PairingDiscovery
    data class Found(val port: Int, internal val otherPorts: List<Int> = emptyList()) : PairingDiscovery
}

/**
 * The built-in helper's interface to the UI. The implementation handles pairing (mDNS port discovery, 6-digit code), connecting to local adbd, launching and watching the helper;
 * all results are reflected through [status]; the actions themselves throw nothing.
 */
interface BuiltinShellControl {
    val status: StateFlow<BuiltinShellStatus>
    val pairingDiscovery: StateFlow<PairingDiscovery>

    /** Wireless debugging was paired (Shiina can start the helper and run commands through it itself). The helper may also have been started by a computer over USB, so running does not imply paired. */
    val paired: Boolean get() = status.value != BuiltinShellStatus.NotPaired

    /** What the helper relies on to come back after stopping (see [HelperRestart]). */
    val restart: HelperRestart get() = when {
        status.value == BuiltinShellStatus.Failed(BuiltinShellFailure.UsbHelperStopped) -> HelperRestart.UsbCommand
        paired -> HelperRestart.Wireless
        else -> HelperRestart.None
    }

    /** The user turned on "Start with root" and it is usable right now: the watchdog first starts the helper via su (while connecting, the UI says starting with root). */
    val rootStart: Boolean get() = false

    /** Starting the helper via Shizuku takes priority right now (not wireless-debugging-only mode, and Shizuku is ready). */
    val shizukuStart: Boolean get() = false

    /** The currently selected start channel. */
    val transport: ShellTransport get() = ShellTransport.Auto

    /** Switch the start channel. */
    fun selectTransport(transport: ShellTransport) {}

    /** Start looking for the pairing port (the user is going to open the pairing window). Repeated calls are harmless: still searching restarts timing from now. */
    fun startDiscovery()
    fun stopDiscovery()

    /** Pair with the 6-digit pairing code, then connect and start the helper on success. When [port] is empty, use the pairing port found. */
    suspend fun startPairing(code: String, port: Int? = null)

    /** Reconnect with the already-paired key and start the helper. */
    suspend fun retry()

    /** Delete the pairing key, stop the helper, revoke the helper's authorization for Shiina; afterwards the state is [BuiltinShellStatus.NotPaired]. */
    suspend fun unpair()
}

/** Pairing code: 6 digits. Users may include spaces, hyphens or fullwidth digits; normalize them all away; return null when not exactly 6 digits. */
object PairingCode {
    const val LENGTH = 6

    /** The various hyphens an IME may produce: ASCII hyphen, hyphen, non-breaking hyphen, en dash, em dash. */
    private const val DASHES = "-\u2010\u2011\u2013\u2014"

    fun normalize(input: String): String? {
        val digits = input.filterNot { it.isWhitespace() || it in DASHES }
            .map { c -> if (c in '0'..'9') '0' + (c - '0') else c }
            .joinToString("")
        return digits.takeIf { it.length == LENGTH && it.all { c -> c in '0'..'9' } }
    }

    /** A manually entered port: 1-65535. */
    fun port(input: String): Int? = input.trim().toIntOrNull()?.takeIf { it in 1..65535 }
}
