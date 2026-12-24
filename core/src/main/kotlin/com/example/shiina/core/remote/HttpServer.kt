package com.example.shiina.core.remote

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** One HTTP request. Header names are always lowercase; [remote] is the peer address (rate limiting and recent connections are counted by it). */
class HttpRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val body: ByteArray,
    val remote: InetAddress,
    val query: String = "",
    /** Failure cooldown is counted by this. For local listening it is the peer address; through the gateway it is the caller address the gateway saw, counted separately from local addresses. */
    val source: String = remote.hostAddress ?: "?",
    /** Task ownership of an authenticated connection; adapter calls that did not go through RemoteAccess use only the compatibility scope. */
    val accessOwner: String? = null,
    /** Authorized web AI: which granted client this is (id and the name it registered); null for token callers. */
    val accessClient: RemoteOAuth.ClientRef? = null,
    /** Whether the connection behind this request is still there (the caller closes it when it gives up); null over a gateway, which has no connection to watch. */
    val watch: ConnectionWatch? = null,
    /** A caller using its own issued token ([TokenClients]): that AI's token id; null for the shared or USB token. */
    val accessGrant: String? = null,
) {
    fun header(name: String): String? = headers[name.lowercase()]

    /**
     * What counts as "the same client": the source ([source]) plus its User-Agent. Through Tailscale or a
     * gateway, [source] is the caller's public address and two AIs on one computer share it, so the
     * User-Agent tells them apart (with no User-Agent, the address alone).
     */
    val connection: String get() = header("user-agent")?.take(80)?.let { "$source|$it" } ?: source

    fun ownedBy(owner: String, client: RemoteOAuth.ClientRef? = null, grant: String? = null) =
        HttpRequest(method, path, headers, body, remote, query, source, owner, client, watch, grant)

    fun watched(watch: ConnectionWatch) =
        HttpRequest(method, path, headers, body, remote, query, source, accessOwner, accessClient, watch, accessGrant)
}

class HttpResponse(val status: Int, val body: ByteArray = ByteArray(0), val headers: Map<String, String> = emptyMap()) {
    companion object {
        fun json(status: Int, text: String, extra: Map<String, String> = emptyMap()) =
            HttpResponse(status, text.toByteArray(Charsets.UTF_8), mapOf("Content-Type" to "application/json") + extra)

        fun empty(status: Int, extra: Map<String, String> = emptyMap()) = HttpResponse(status, ByteArray(0), extra)
    }
}

/** The request itself breaks HTTP rules (too large, malformed): answer [status] and close. */
class HttpProtocolException(val status: Int, message: String) : IOException(message)

/**
 * A minimal HTTP/1.1 server used only for computer connections: one port, a fixed-size
 * worker pool for connections, a connection cap, and size limits on both headers and body.
 * Only Content-Length and chunked bodies are supported; no TLS (it is used only on a LAN and private networks, with the access token as the gate).
 * [accept] decides by both peer addresses whether to accept the connection (if not, it is closed at once with no bytes sent).
 */
class MiniHttpServer(
    private val bind: InetSocketAddress,
    private val handler: (HttpRequest) -> HttpResponse,
    private val accept: (local: InetAddress, remote: InetAddress) -> Boolean = { _, _ -> true },
    private val maxConnections: Int = 16,
    private val readTimeoutMs: Int = 30_000,
    private val onError: (Throwable) -> Unit = {},
) {
    private val running = AtomicBoolean(false)
    private val slots = Semaphore(maxConnections)
    private val open = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<Socket, Boolean>())
    @Volatile private var server: ServerSocket? = null

    // IMP-034: two bounded pools replace thread-per-connection + thread-per-watch.
    // serve() runs on a fixed pool (maxConnections threads, bounded queue the
    // same size); ConnectionWatch.awaitGone() ticks run on a SEPARATE small
    // fixed pool (WATCH_THREADS) — never on the serve pool and never drawing
    // the connection-slot semaphore. Sharing one pool (the first landed cut)
    // starved watchers: every serve() thread is parked for the connection's
    // whole life, so with maxConnections live keep-alive connections no pool
    // thread was ever free to run a watch, and queued watches could also
    // reject fresh connections with 503. Total threads stay bounded
    // (maxConnections + WATCH_THREADS + accept), excess work is refused
    // (503 for connections, watch silently disabled) instead of growing
    // threads. Daemon threads so a forgotten stop() cannot pin the process.
    // Both pools are created fresh in start() and torn down in stop(): a stopped
    // server can be started again on the same instance (RemoteHost creates a
    // new MiniHttpServer per start, TailscaleNode reuses one ingress — both
    // patterns keep working), while a lazy val would stay shut down forever.
    @Volatile private var poolRef: ThreadPoolExecutor? = null
    @Volatile private var watchPoolRef: ThreadPoolExecutor? = null
    private fun pool(): ThreadPoolExecutor = poolRef ?: synchronized(this) {
        poolRef ?: newPool().also { poolRef = it }
    }
    private fun watchPool(): ThreadPoolExecutor = watchPoolRef ?: synchronized(this) {
        watchPoolRef ?: newWatchPool().also { watchPoolRef = it }
    }
    private fun newPool(): ThreadPoolExecutor {
        val counter = AtomicInteger(0)
        val factory = ThreadFactory { r -> Thread(r, "remote-worker-${counter.incrementAndGet()}").apply { isDaemon = true } }
        return ThreadPoolExecutor(
            maxConnections, maxConnections, 60L, TimeUnit.SECONDS,
            ArrayBlockingQueue(maxConnections), factory,
            ThreadPoolExecutor.AbortPolicy(),
        )
    }
    private fun newWatchPool(): ThreadPoolExecutor {
        val counter = AtomicInteger(0)
        val factory = ThreadFactory { r -> Thread(r, "remote-watch-${counter.incrementAndGet()}").apply { isDaemon = true } }
        return ThreadPoolExecutor(
            WATCH_THREADS, WATCH_THREADS, 60L, TimeUnit.SECONDS,
            ArrayBlockingQueue(WATCH_THREADS * 2), factory,
            ThreadPoolExecutor.AbortPolicy(),
        )
    }

    /** The port actually listened on (when 0 is given the system picks one). */
    val port: Int get() = server?.localPort ?: -1

    /** Bind the port and start accepting connections; a failed bind throws (port in use, and so on). */
    @Synchronized fun start() {
        check(!running.get()) { "already running" }
        val s = ServerSocket()
        s.reuseAddress = true
        try { s.bind(bind, 32) } catch (e: IOException) { s.close(); throw e }
        server = s
        running.set(true)
        Thread({ acceptLoop(s) }, "remote-accept").apply { isDaemon = true }.start()
    }

    @Synchronized fun stop() {
        running.set(false)
        runCatching { server?.close() }
        server = null
        open.forEach { runCatching { it.close() } }
        open.clear()
        poolRef?.shutdownNow()
        poolRef = null
        watchPoolRef?.shutdownNow()
        watchPoolRef = null
    }

    private fun acceptLoop(s: ServerSocket) {
        while (running.get()) {
            val socket = try { s.accept() } catch (e: IOException) { if (running.get()) onError(e); break }
            if (!accept(socket.localAddress, socket.inetAddress)) { runCatching { socket.close() }; continue }
            if (!slots.tryAcquire()) {
                runCatching { socket.soTimeout = 2_000; write(socket.getOutputStream(), HttpResponse.empty(503), close = true); socket.close() }
                continue
            }
            open += socket
            try {
                pool().execute {
                    try { serve(socket) } finally {
                        open -= socket
                        runCatching { socket.close() }
                        slots.release()
                    }
                }
            } catch (_: RejectedExecutionException) {
                // Pool queue full (or stopped): refuse like the slot cap does.
                open -= socket
                slots.release()
                runCatching { socket.soTimeout = 2_000; write(socket.getOutputStream(), HttpResponse.empty(503), close = true); socket.close() }
            }
        }
    }

    private fun serve(socket: Socket) {
        try {
            socket.soTimeout = readTimeoutMs
            socket.tcpNoDelay = true
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            while (running.get()) {
                val request = try { readRequest(input, socket.inetAddress, output) ?: return } catch (e: HttpProtocolException) {
                    write(output, HttpResponse.empty(e.status), close = true)
                    return
                }
                val watcher = Watcher(socket, input, readTimeoutMs, watchPool())
                val response = try { handler(request.watched(watcher.watch)) } catch (e: Exception) { onError(e); HttpResponse.empty(500) }
                    finally { watcher.stop() }
                val close = request.header("connection")?.split(',')
                    ?.any { it.trim().equals("close", ignoreCase = true) } == true
                write(output, response, close, headOnly = request.method == "HEAD")
                if (close) return
            }
        } catch (_: SocketException) {
        } catch (_: java.net.SocketTimeoutException) {
        } catch (e: IOException) {
            onError(e)
        }
    }

    /**
     * Watches the connection behind one request: while it is being handled, the caller closing the
     * connection (read to the end) counts as giving up. A thread is started only when a call that waits
     * long asks for it ([ConnectionWatch.awaitGone]), reading in short ticks; if the caller sent more bytes
     * (the next request) they are put back and the watch stops. Handling finishes by stopping the watcher
     * before reading the next request.
     */
    private class Watcher(
        private val socket: Socket,
        private val input: BufferedInputStream,
        private val readTimeoutMs: Int,
        private val pool: ThreadPoolExecutor,
    ) {
        @Volatile private var stopped = false
        @Volatile private var thread: Thread? = null
        // Set under lock BEFORE queueing: `thread` is only assigned once the
        // task runs, so without this flag a queued watch could double-start.
        @Volatile private var queued = false
        val watch = ConnectionWatch { w ->
            synchronized(this) {
                if (stopped || queued || thread != null) return@synchronized
                // IMP-034: watchers run on the dedicated bounded watch pool,
                // not a fresh thread per awaitGone() and not the serve pool
                // (whose threads are parked in serve() for the connection's
                // life). If the watch pool/queue is full the watch never
                // starts (awaitGone merely never returns early — exactly as
                // if the caller never asked); thread count stays bounded.
                queued = true
                try {
                    pool.execute {
                        thread = Thread.currentThread()
                        loop(w)
                    }
                } catch (_: RejectedExecutionException) {
                    // Watch pool full: silently unwatched (see above).
                    queued = false
                }
            }
        }

        private fun loop(w: ConnectionWatch) {
            // IMP-034: the queued task must re-check `stopped` before touching
            // the socket — stop() sets the flag and joins, so a task that
            // starts (or resumes) after stop() must not flip soTimeout back to
            // TICK_MS after stop() restored readTimeoutMs.
            if (stopped) {
                synchronized(this) { thread = null; queued = false }
                return
            }
            try {
                socket.soTimeout = TICK_MS
                while (!stopped) {
                    input.mark(1)
                    val b = try { input.read() } catch (_: java.net.SocketTimeoutException) { continue }
                    if (b < 0) { w.markGone(); return }
                    input.reset()
                    return
                }
            } catch (_: IOException) {
                w.markGone()
            } finally {
                synchronized(this) { thread = null; queued = false }
            }
        }

        fun stop() {
            val t = synchronized(this) { stopped = true; thread } ?: run {
                // Queued-but-never-started watch: no thread to join, and loop()
                // will exit on its `stopped` check before touching soTimeout.
                runCatching { socket.soTimeout = readTimeoutMs }
                return
            }
            // join() only waits for a task that already started; a still-queued
            // task sees `stopped` in loop() and exits without touching soTimeout,
            // so restoring the timeout here can never be overwritten after.
            t.join()
            runCatching { socket.soTimeout = readTimeoutMs }
        }

        companion object {
            /** How long one read waits: stopping the watcher takes at most this long. */
            const val TICK_MS = 100
        }
    }

    companion object {
        const val MAX_HEAD = 16 * 1024
        const val MAX_BODY = 256 * 1024
        /** IMP-034: fixed size of the dedicated connection-watch pool (serve uses [maxConnections] of its own). */
        const val WATCH_THREADS = 4

        /**
         * Read one request; returns null when the peer closed the connection before the request began. When the peer first asks whether it may send a body (`Expect: 100-continue`,
         * which command-line tools do for a slightly larger body) and [output] is given, answer "continue" first so it does not wait for nothing.
         */
        fun readRequest(input: InputStream, remote: InetAddress, output: OutputStream? = null): HttpRequest? {
            val head = readHead(input) ?: return null
            val lines = head.split("\r\n")
            val parts = lines.first().split(' ')
            if (parts.size != 3 || !parts[2].startsWith("HTTP/1.")) throw HttpProtocolException(400, "bad request line")
            val headers = HashMap<String, String>()
            for (line in lines.drop(1)) {
                if (line.isEmpty()) continue
                val colon = line.indexOf(':')
                if (colon <= 0) throw HttpProtocolException(400, "bad header")
                val name = line.substring(0, colon).trim().lowercase()
                val value = line.substring(colon + 1).trim()
                // Headers with the same name are merged; a repeated Content-Length with different values is a bad request
                headers[name] = headers[name]?.let { old ->
                    if (name == "content-length" && old != value) throw HttpProtocolException(400, "conflicting length")
                    if (name == "content-length") old else "$old, $value"
                } ?: value
            }
            if (output != null && headers["expect"].equals("100-continue", ignoreCase = true)) {
                output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                output.flush()
            }
            val body = when {
                headers["transfer-encoding"]?.lowercase()?.contains("chunked") == true -> readChunked(input)
                headers["content-length"] != null -> {
                    val n = headers["content-length"]!!.toLongOrNull() ?: throw HttpProtocolException(400, "bad length")
                    if (n < 0) throw HttpProtocolException(400, "bad length")
                    if (n > MAX_BODY) throw HttpProtocolException(413, "body too large")
                    readExactly(input, n.toInt())
                }
                else -> ByteArray(0)
            }
            val target = parts[1]
            return HttpRequest(parts[0], target.substringBefore('?'), headers, body, remote, target.substringAfter('?', ""))
        }

        private fun readHead(input: InputStream): String? {
            val buf = ByteArrayOutputStream()
            var matched = 0
            val end = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
            while (matched < 4) {
                val b = input.read()
                if (b < 0) {
                    if (buf.size() == 0) return null
                    throw HttpProtocolException(400, "truncated head")
                }
                // Blank lines between two requests are ignored
                if (buf.size() == 0 && (b == '\r'.code || b == '\n'.code)) continue
                buf.write(b)
                if (buf.size() > MAX_HEAD) throw HttpProtocolException(431, "head too large")
                matched = if (b.toByte() == end[matched]) matched + 1 else if (b.toByte() == end[0]) 1 else 0
            }
            return String(buf.toByteArray(), 0, buf.size() - 4, Charsets.ISO_8859_1)
        }

        private fun readExactly(input: InputStream, n: Int): ByteArray {
            val out = ByteArray(n)
            var off = 0
            while (off < n) {
                val r = input.read(out, off, n - off)
                if (r < 0) throw HttpProtocolException(400, "truncated body")
                off += r
            }
            return out
        }

        private fun readLine(input: InputStream): String {
            val sb = StringBuilder()
            while (true) {
                val b = input.read()
                if (b < 0) throw HttpProtocolException(400, "truncated chunk")
                if (b == '\n'.code) return sb.toString().trimEnd('\r')
                sb.append(b.toChar())
                if (sb.length > 1024) throw HttpProtocolException(400, "chunk line too long")
            }
        }

        private fun readChunked(input: InputStream): ByteArray {
            val out = ByteArrayOutputStream()
            while (true) {
                val size = readLine(input).substringBefore(';').trim().toIntOrNull(16) ?: throw HttpProtocolException(400, "bad chunk")
                // Check against the remaining allowance so an overflow cannot let an oversized chunk through and trigger an allocation.
                if (size < 0 || size > MAX_BODY - out.size()) throw HttpProtocolException(413, "body too large")
                if (size == 0) {
                    while (readLine(input).isNotEmpty()) Unit
                    return out.toByteArray()
                }
                out.write(readExactly(input, size))
                readLine(input)
            }
        }

        private val REASONS = mapOf(
            200 to "OK", 201 to "Created", 202 to "Accepted", 400 to "Bad Request", 401 to "Unauthorized", 403 to "Forbidden",
            404 to "Not Found", 405 to "Method Not Allowed", 406 to "Not Acceptable", 409 to "Conflict", 413 to "Payload Too Large",
            415 to "Unsupported Media Type", 429 to "Too Many Requests", 431 to "Request Header Fields Too Large",
            500 to "Internal Server Error", 503 to "Service Unavailable",
        )

        /** HEAD keeps the response headers and length for the body but sends no body. */
        fun write(output: OutputStream, r: HttpResponse, close: Boolean, headOnly: Boolean = false) {
            val head = StringBuilder("HTTP/1.1 ${r.status} ${REASONS[r.status] ?: "Status"}\r\n")
            r.headers.forEach { (k, v) -> head.append(k).append(": ").append(v).append("\r\n") }
            head.append("Content-Length: ").append(r.body.size).append("\r\n")
            head.append("Cache-Control: no-store\r\n")
            if (close) head.append("Connection: close\r\n")
            head.append("\r\n")
            output.write(head.toString().toByteArray(Charsets.ISO_8859_1))
            if (!headOnly) output.write(r.body)
            output.flush()
        }
    }
}
