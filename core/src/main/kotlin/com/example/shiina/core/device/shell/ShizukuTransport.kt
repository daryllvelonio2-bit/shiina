package com.example.shiina.core.device.shell

/**
 * Which channel the phone's built-in helper starts through.
 * [Auto] prefers usable Shizuku, falling back to the original root / wireless-debugging routes when that fails;
 * [WirelessDebugging] ignores Shizuku and takes only the original route;
 * [Shizuku] takes only Shizuku and never falls back to root or wireless debugging.
 */
enum class ShellTransport {
    Auto,
    WirelessDebugging,
    Shizuku;

    companion object {
        fun parse(raw: String?): ShellTransport {
            val normalized = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return Auto
            return entries.firstOrNull { it.name.equals(normalized, ignoreCase = true) } ?: Auto
        }
    }
}

/** Shizuku status seen on the platform: installed or not, service running or not, Shiina authorized or not. */
data class ShizukuPlatformState(
    val installed: Boolean = false,
    val running: Boolean = false,
    val permissionGranted: Boolean = false,
) {
    val ready: Boolean get() = installed && running && permissionGranted

    fun failure(): BuiltinShellFailure = when {
        !installed -> BuiltinShellFailure.ShizukuNotInstalled
        !running -> BuiltinShellFailure.ShizukuNotRunning
        !permissionGranted -> BuiltinShellFailure.ShizukuPermissionNeeded
        else -> BuiltinShellFailure.ShizukuBindFailed
    }

    companion object {
        val Unavailable = ShizukuPlatformState()
    }
}
