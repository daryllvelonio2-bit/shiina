package com.example.shiina.core.device.adb

import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.PrivateKey
import java.security.Signature
import java.nio.charset.StandardCharsets

/**
 * A minimal ADB client for talking to this device's own adbd over loopback.
 *
 * Unlike [AdbConnection], this uses the original (non-TLS) ADB auth handshake:
 * CNXN -> AUTH_TOKEN -> AUTH_SIGNATURE (SHA1withRSA) -> AUTH_RSAPUBLICKEY ->
 * CNXN -> OPEN "shell:<command>" -> WRTE/OKAY -> CLSE.
 *
 * The private key normally lives in Android Keystore and never leaves the app.
 * The matching public key is the base64 of [AdbPublicKey.encode] bytes; sending it
 * lets adbd show its "allow USB debugging" dialog, after which adbd stores the key
 * itself (root-owned /data/misc/adb/adb_keys is not writable from shell).
 *
 * All sockets are loopback only: never point this at a remote host.
 */
class LocalAdbShell(
    private val privateKey: PrivateKey,
    private val publicKeyBase64: String,
    private val port: Int = DEFAULT_PORT,
    private val connectTimeoutMs: Int = 2500,
    private val readTimeoutMs: Int = 20_000,
    /** Extra loopback-class targets to try before 127.0.0.1 (LAN IPs of this device).
     *  Some firmwares (EMUI) never persist loopback ADB authorization but trust the
     *  same key from the device's LAN address, like any other LAN client. */
    private val extraHosts: List<String> = emptyList(),
) {
    /** Error from the local ADB handshake or shell stream. */
    class LocalAdbException(message: String, cause: Throwable? = null) : IOException(message, cause)

    /** Result of one shell command. */
    data class ShellResult(val exitCode: Int?, val output: String)

    /**
     * Run one shell command. If the key is not authorized yet, adbd shows its
     * dialog and [awaitingAuthorization] tells the caller so it can ask the user
     * to approve; a later retry then succeeds.
     */
    fun run(command: String): ShellResult {
        tryHosts(extraHosts + LOOPBACK).forEachIndexed { idx, host ->
            try {
                return runOn(host, command)
            } catch (e: LocalAdbException) {
                // Authorization pending is a definitive answer for this host; trying
                // more hosts would just raise more dialogs. Other failures (refused,
                // timeout) fall through to the next host.
                if (e.message?.contains(AUTH_PENDING) == true || idx == extraHosts.size) throw e
            }
        }
        throw LocalAdbException("no adb host reachable")

[tool argument clipped when replayed: middle omitted]

HOST",
        )
    }

    private fun runOn(host: String, command: String): ShellResult {
        val socket = Socket()
        return try {
            socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            socket.soTimeout = readTimeoutMs
            val input = DataInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            send(output, AdbMessage(AdbMessage.CNXN, AdbMessage.VERSION, AdbMessage.MAX_PAYLOAD, CNXN_BANNER.toByteArray(StandardCharsets.UTF_8)))
            val banner = handshake(input, output)
            val streamId = 1
            send(output, AdbMessage(AdbMessage.OPEN, streamId, 0, ("shell:$command").toByteArray(StandardCharsets.UTF_8)))

            var remoteId = 0
            val bytes = StringBuilder()
            while (true) {
                val msg = AdbMessage.read(input, AdbMessage.MAX_PAYLOAD) ?: throw LocalAdbException("adbd closed the connection")
                when (msg.command) {
                    AdbMessage.OKAY -> if (msg.arg1 == streamId && remoteId == 0) remoteId = msg.arg0
                    AdbMessage.WRTE -> {
                        if (remoteId == 0) throw LocalAdbException("shell data before OPEN was acknowledged")
                        bytes.append(String(msg.data, StandardCharsets.UTF_8))
                        send(output, AdbMessage(AdbMessage.OKAY, streamId, remoteId))
                    }
                    AdbMessage.CLSE -> break
                    else -> Unit
                }
            }
            sendCatching(output, AdbMessage(AdbMessage.CLSE, streamId, remoteId))
            ShellResult(parseExitCode(bytes.toString()), stripExitMarker(bytes.toString()))
        } finally {
            runCatching { socket.close() }
        }
    }

    /** True when the device answered with our public-key offer instead of a shell stream: user must approve the ADB dialog. */
    fun needsAuthorization(command: String = "echo ok"): Boolean = try {
        run(command)
        false
    } catch (e: LocalAdbException) {
        e.message?.contains(AUTH_PENDING) == true
    }

    private fun handshake(input: DataInputStream, output: java.io.OutputStream): String {
        var tokenSent = false
        var publicKeySent = false
        repeat(MAX_AUTH_ROUNDS) {
            val msg = AdbMessage.read(input, AdbMessage.MAX_PAYLOAD) ?: throw LocalAdbException("adbd closed during auth")
            when (msg.command) {
                AdbMessage.CNXN -> {
                    val banner = String(msg.data, StandardCharsets.UTF_8)
                    if (banner.startsWith("device::")) return banner
                    throw LocalAdbException("unexpected adbd banner: ${banner.take(120)}")
                }
                AdbMessage.AUTH -> when (msg.arg0) {
                    AdbMessage.AUTH_TOKEN -> {
                        if (msg.data.size != 20) throw LocalAdbException("bad ADB auth token size ${msg.data.size}")
                        if (!tokenSent) {
                            val sig = Signature.getInstance("SHA1withRSA").run {
                                initSign(privateKey)
                                update(msg.data)
                                sign()
                            }
                            send(output, AdbMessage(AdbMessage.AUTH, AdbMessage.AUTH_SIGNATURE, 0, sig))
                            tokenSent = true
                        } else if (!publicKeySent) {
                            // adbd expects a NUL-terminated base64 string
                            val key = (publicKeyBase64 + "\u0000").toByteArray(StandardCharsets.UTF_8)
                            send(output, AdbMessage(AdbMessage.AUTH, AdbMessage.AUTH_RSAPUBLICKEY, 0, key))
                            publicKeySent = true
                        }
                    }
                    else -> Unit
                }
                else -> Unit
            }
        }
        throw LocalAdbException(AUTH_PENDING)
    }

    private fun send(output: java.io.OutputStream, msg: AdbMessage) {
        output.write(msg.encode())
        output.flush()
    }

    private fun sendCatching(output: java.io.OutputStream, msg: AdbMessage) = runCatching { send(output, msg) }

    companion object {
        const val DEFAULT_PORT = 5555
        private const val LOOPBACK = "127.0.0.1"
        private const val CNXN_BANNER = "host::"
        private const val MAX_AUTH_ROUNDS = 12
        private const val AUTH_PENDING = "awaiting-adb-authorization"
        private const val EXIT_MARKER = "__SHIINA_EXIT__:"

        private fun parseExitCode(text: String): Int? {
            val i = text.lastIndexOf(EXIT_MARKER)
            if (i < 0) return null
            return text.substring(i + EXIT_MARKER.length).trim().toIntOrNull()
        }

        private fun stripExitMarker(text: String): String {
            val i = text.lastIndexOf(EXIT_MARKER)
            return if (i < 0) text else text.substring(0, i)
        }

        /** Append a machine-readable exit code to a command without changing its behavior. */
        fun withExitCode(command: String): String = "$command; echo -n '$EXIT_MARKER'$?"
    }
}
