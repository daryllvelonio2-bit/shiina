package com.example.shiina.core.model

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * A raw TCP server: accept the request, send the response headers for the event stream, then write the body piece by piece per [script]; on completion keep the connection open until the client closes it.
 * For stall scenarios like "the server keeps sending keep-alives and no data". One connection per request.
 */
internal class KeepAliveSseServer(private val script: Sink.() -> Unit) : Closeable {
    /** The writing end of the body; each writer returns false once the client has disconnected, so the script wraps up. */
    class Sink(private val output: OutputStream) {
        fun line(text: String): Boolean = try {
            output.write((text + "\n").toByteArray(Charsets.UTF_8))
            output.flush()
            true
        } catch (_: IOException) {
            false
        }

        /** An SSE comment line: the keep-alive a gateway sends while waiting for upstream (OpenRouter's `: OPENROUTER PROCESSING`). */
        fun comment(): Boolean = line(": OPENROUTER PROCESSING")

        /** An event with blank data: some gateways keep alive with empty `data:` lines; when [spaced] is true it is written `data: ` (with one space). */
        fun blankEvent(spaced: Boolean = false): Boolean = line(if (spaced) "data: " else "data:") && line("")

        /** One event: each element is one `data:` line's content, followed by a blank line. */
        fun event(vararg data: String): Boolean = data.fold(true) { ok, text -> ok && line("data: $text") } && line("")

        fun pause(ms: Long) = Thread.sleep(ms)
    }

    private val listener = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "keep-alive-sse-server").apply { isDaemon = true }
    }
    private val requestRead = CountDownLatch(1)
    @Volatile private var peer: Socket? = null
    private val task = executor.submit { serve() }

    val baseUrl = "http://${listener.inetAddress.hostAddress}:${listener.localPort}"

    fun awaitClientClosed() {
        try {
            task.get(5, TimeUnit.SECONDS)
        } catch (e: Exception) {
            throw AssertionError("the client did not close the connection promptly", e)
        }
    }

    override fun close() {
        listener.close()
        peer?.close()
        executor.shutdownNow()
    }

    private fun serve() {
        try {
            listener.accept().use { socket ->
                peer = socket
                socket.soTimeout = 15_000
                val input = socket.getInputStream()
                readRequest(input)
                requestRead.countDown()
                val output = socket.getOutputStream()
                output.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: keep-alive\r\n\r\n".toByteArray(Charsets.UTF_8))
                output.flush()
                Sink(output).script()
                while (input.read() != -1) {
                    // The body is fully written; leave the connection for the client to close
                }
            }
        } catch (_: IOException) {
            // The client disconnected or timed out; this connection ends here
        } finally {
            requestRead.countDown()
        }
    }

    private fun readRequest(input: InputStream) {
        check(readLine(input).startsWith("POST "))
        var contentLength = 0
        while (true) {
            val line = readLine(input)
            if (line.isEmpty()) break
            val header = line.split(':', limit = 2)
            if (header.size == 2 && header[0].equals("Content-Length", ignoreCase = true)) {
                contentLength = header[1].trim().toInt()
            }
        }
        repeat(contentLength) { check(input.read() != -1) }
    }

    private fun readLine(input: InputStream): String {
        val bytes = ByteArrayOutputStream()
        while (true) {
            val next = input.read()
            if (next == -1) throw EOFException("incomplete request headers")
            if (next == '\n'.code) return String(bytes.toByteArray(), Charsets.ISO_8859_1).removeSuffix("\r")
            bytes.write(next)
        }
    }
}
