package com.example.shiina.core.device.shell

/** Pairing code and port read from the system pairing window; null when unread, ambiguous, or absent. */
data class PairingScreenReading(val code: String?, val port: Int?)

    /** Pair using the code read; when [port] is empty, use the pairing port found. */
data class PairingAttempt(val code: String, val port: Int?)

/**
 * Recognize the pairing code and "IP:port" from all the text of one window. Look only at the text's shape, never at control ids, UI language or a specific layout:
 * the pairing code is text that is exactly 6 digits (spaces allowed in between); the port is the digits after the colon in "IPv4:port" or "[IPv6]:port".
 * Two different codes or ports in the same window count as unread; better to fall back to letting the user type them by hand.
 */
object PairingScreen {
    private val CODE = Regex("""\d{6}""")
    private val IPV4_PORT = Regex("""(?<![\w.:])(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3}):(\d{1,5})(?![\w.:])""")
    private val IPV6_PORT = Regex("""\[[0-9A-Fa-f]*:[0-9A-Fa-f:.]*(?:%[\w.]+)?]:(\d{1,5})(?![\w.:])""")

    fun read(texts: List<String>): PairingScreenReading {
        val codes = texts.mapNotNull { t -> t.filterNot { it.isWhitespace() }.takeIf { CODE.matches(it) } }.toSet()
        val ports = texts.flatMap(::ports).toSet()
        return PairingScreenReading(codes.singleOrNull(), ports.singleOrNull())
    }

    private fun ports(text: String): List<Int> {
        val v4 = IPV4_PORT.findAll(text)
            .filter { m -> (1..4).all { m.groupValues[it].toInt() <= 255 } }
            .map { it.groupValues[5] }
        val v6 = IPV6_PORT.findAll(text).map { it.groupValues[1] }
        return (v4 + v6).mapNotNull { p -> p.toIntOrNull()?.takeIf { it in 1..65535 } }.toList()
    }

    /**
     * Whether to pair with the code read: a code and a port exist (read on screen, or the pairing window already found), this code has not been tried,
     * and the helper is waiting for pairing (not already pairing, nothing already done). A wrong code is never retried; wait for the window to issue a new code.
     */
    fun attempt(
        reading: PairingScreenReading,
        portFound: Boolean,
        status: BuiltinShellStatus,
        tried: Set<String>,
    ): PairingAttempt? {
        val code = reading.code ?: return null
        if (code in tried) return null
        if (reading.port == null && !portFound) return null
        val waiting = when (status) {
            BuiltinShellStatus.NotPaired, BuiltinShellStatus.WirelessDebuggingOff -> true
            is BuiltinShellStatus.Failed -> status.reason.duringPairing || status.fix == BuiltinShellFix.RePair
            BuiltinShellStatus.Connecting, BuiltinShellStatus.Running -> false
        }
        return if (waiting) PairingAttempt(code, reading.port) else null
    }
}
