package com.example.shiina.core.remote

import com.example.shiina.core.ShiinaJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.Writer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Remote access "via Tailscale": the child process [binary] (the program built from
 * companions/tailscale, shipped as libshiinats.so) gets a public https address through the user's own
 * Tailscale account (Funnel) and forwards every request to the entry here, which listens on loopback
 * only and then hands it to [handler] — the same front door requests through the self-hosted gateway use.
 * The child process cannot tell which requests come from Shiina, so it does not accept them: every request
 * carries the [secret] it was started with (anything else is 403).
 *
 * The process's events (sign in needed, Funnel needed, ready) become [state]; if the process exits
 * unexpectedly it is restarted after a while, and the sign-in state kept in [stateDir] survives.
 * [network] is the current network's JSON (interfaces, default interface, DNS): Android does not let the
 * child process read it, so the app supplies it, and again whenever the network changes.
 */
class TailscaleNode(
    private val binary: File,
    private val stateDir: File,
    private val scope: CoroutineScope,
    private val handler: (HttpRequest) -> HttpResponse,
    private val onError: (Throwable) -> Unit = {},
    private val hostname: String = "shiina",
) {
    sealed interface State {
        data object Off : State
        data object Starting : State

        /** Waiting for the user to sign in to Tailscale in a browser. */
        data class Login(val url: String) : State

        /** Signed in, waiting for the user to turn Funnel on in the Tailscale web UI ([url] is that page; empty when unavailable). */
        data class Funnel(val url: String, val user: String) : State

        /** [url] is the public address (https://<name>.<tailnet>.ts.net, no trailing slash). */
        data class Ready(val url: String, val user: String) : State

        /** The process reported an error or exited unexpectedly; retrying. */
        data class Failed(val message: String) : State
    }

    @Serializable private data class Event(val state: String, val url: String = "", val user: String = "", val message: String = "")

    private val mutable = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = mutable.asStateFlow()

    private val secret = ByteArray(32).also(SecureRandom()::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
    private var ingress: MiniHttpServer? = null
    private var process: Process? = null
    private var stdin: Writer? = null
    private var job: Job? = null
    @Volatile private var network = "{}"

    /** Start the child process (nothing happens when it already runs). */
    @Synchronized fun start(network: String) {
        this.network = network
        if (job?.isActive == true) return
        val server = ingress ?: MiniHttpServer(InetSocketAddress(LOOPBACK, 0), ::ingress,
            accept = { _, remote -> remote.isLoopbackAddress }, onError = onError).also { it.start(); ingress = it }
        mutable.value = State.Starting
        job = scope.launch {
            var backoff = 2_000L
            while (true) {
                val started = System.currentTimeMillis()
                val code = try { runOnce(server.port) } catch (e: Exception) {
                    // It cannot start (program missing, not executable): count that as one failure and try again later.
                    onError(e); mutable.value = State.Failed(e.message ?: e::class.simpleName.orEmpty()); -1
                }
                if (code == null) return@launch // stopped by us, or signed out
                if (mutable.value !is State.Failed) mutable.value = State.Failed("exit $code")
                if (System.currentTimeMillis() - started > 60_000) backoff = 2_000L
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(60_000)
            }
        }
    }

    /** Run the child process once until it exits; null means we asked it to stop. */
    private fun runOnce(port: Int): Int? {
        stateDir.mkdirs()
        val p = synchronized(this) {
            if (job == null) return null
            ProcessBuilder(binary.absolutePath).apply {
                environment().putAll(mapOf("SHIINA_TS_DIR" to stateDir.absolutePath, "SHIINA_TS_UPSTREAM" to "127.0.0.1:$port",
                    "SHIINA_TS_SECRET" to secret, "SHIINA_TS_HOSTNAME" to hostname, "HOME" to stateDir.absolutePath))
                // Keep the last run of the child process's own log (sign in, Funnel, certificates) for diagnosis; Android has no Redirect.DISCARD.
                redirectError(ProcessBuilder.Redirect.to(File(stateDir.parentFile, "tailscale.log")))
            }.start().also { proc ->
                process = proc
                stdin = proc.outputStream.bufferedWriter().also { it.write("{\"net\":$network}\n"); it.flush() }
            }
        }
        var loggedOut = false
        try {
            p.inputStream.bufferedReader().forEachLine { line ->
                val e = runCatching { json.decodeFromString<Event>(line) }.getOrNull() ?: return@forEachLine
                mutable.value = when (e.state) {
                    "login" -> State.Login(e.url)
                    "funnel" -> State.Funnel(e.url, e.user)
                    "ready" -> State.Ready(e.url.removeSuffix("/"), e.user)
                    "loggedOut" -> { loggedOut = true; State.Off }
                    else -> State.Failed(e.message)
                }
            }
        } catch (e: Exception) { onError(e) }
        val code = runCatching { p.waitFor() }.getOrDefault(-1)
        synchronized(this) {
            val stopped = job == null || process !== p
            if (process === p) { process = null; stdin = null }
            return if (stopped || loggedOut) null else code
        }
    }

    /** The network changed: hand the new one to the child process, which re-reads the interfaces and rebinds. */
    @Synchronized fun networkChanged(network: String) {
        this.network = network
        send("{\"net\":$network}")
    }

    /** Stop (the sign-in state stays, so the next start reuses it). */
    fun stop() {
        val p = synchronized(this) {
            job?.cancel(); job = null
            ingress?.stop(); ingress = null
            process.also { process = null; stdin = null }
        }
        p?.let(::kill)
        mutable.value = State.Off
    }

    /** Sign out of Tailscale: have the child process deregister this device (not waiting long when it cannot reach the network), then delete the local sign-in state. */
    fun logout() {
        val p = synchronized(this) {
            val p = process
            if (p != null) { job?.cancel(); job = null; send("{\"logout\":true}") }
            p
        }
        if (p != null && !p.waitFor(20, TimeUnit.SECONDS)) kill(p)
        stop()
        stateDir.deleteRecursively()
    }

    private fun send(line: String) {
        runCatching { stdin?.apply { write(line); write("\n"); flush() } }
    }

    private fun kill(p: Process) {
        // Closing stdin makes it exit on its own; if not, force it.
        runCatching { p.outputStream.close() }
        if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly()
    }

    /** The loopback entry: only requests carrying [secret] are accepted, and the caller becomes the real internet address behind Funnel. */
    internal fun ingress(req: HttpRequest): HttpResponse {
        val given = req.header(HEADER_SECRET)
        if (given == null || !RemoteAccess.same(given, secret)) return HttpResponse.empty(403)
        val caller = req.header(HEADER_CALLER)?.takeIf { CALLER.matches(it) } ?: "?"
        val headers = req.headers - HEADER_SECRET - HEADER_CALLER
        // The same as coming through the gateway: the peer address is recorded as 0.0.0.0 (not loopback, so
        // USB tokens are not accepted) and the source as relay|caller. The loopback connection is the one
        // Tailscale opened for the other side, so giving up there is visible here too.
        return handler(HttpRequest(req.method, req.path, headers, req.body, ANY, req.query, source = "relay|$caller", watch = req.watch))
    }

    internal fun secretForTest() = secret

    companion object {
        const val BINARY = "libshiinats.so"
        private const val HEADER_SECRET = "x-shiina-tailscale"
        private const val HEADER_CALLER = "x-shiina-caller"
        private val CALLER = Regex("[0-9A-Fa-f.:]{2,45}")
        private val ANY = InetAddress.getByAddress(byteArrayOf(0, 0, 0, 0))

        /** The child process connects to 127.0.0.1; Android's getLoopbackAddress() gives ::1, so this is spelled out. */
        private val LOOPBACK = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        private val json = ShiinaJson.lenientKeys
    }
}