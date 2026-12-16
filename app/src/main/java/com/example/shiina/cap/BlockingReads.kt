package com.example.shiina.cap

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.CompletableFuture

// A small tool to block the output of the reading process: read cannot be cancelled, so it is placed on its own line of protection and is limited to length.

/** Blocking on a separate guardian line [name] (not taking advantage of the public pool); passing the result or dropping the anomaly to the returned future. */
internal fun <T> onDaemonThread(name: String, block: () -> T): CompletableFuture<T> = CompletableFuture<T>().also { f ->
    Thread({ runCatching(block).fold({ f.complete(it) }, { f.completeExceptionally(it) }) }, name).apply { isDaemon = true }.start()
}

/** Read [stream] to the end, leaving a maximum [limit] byte, more reading and dropping and counting; read error stops there and read it back. */
internal fun drainBounded(stream: InputStream, limit: Int): Pair<ByteArray, Long> =
    OutputCollector(limit).also { runCatching { it.drain(stream) } }.snapshot()

/** Read to the end of stream; leave a maximum of [limit] bytes, and read more about discarding and counting (which is stuck on the output if the command is not read out). */
internal class OutputCollector(private val limit: Int) {
    private val kept = ByteArrayOutputStream(minOf(limit, READ_CHUNK))
    private var dropped = 0L

    fun drain(input: InputStream) {
        val buf = ByteArray(READ_CHUNK)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            synchronized(this) {
                val room = limit - kept.size()
                if (room > 0) kept.write(buf, 0, minOf(n, room))
                if (n > room) dropped += n - maxOf(room, 0)
            }
        }
    }

    @Synchronized fun snapshot(): Pair<ByteArray, Long> = kept.toByteArray() to dropped

    private companion object {
        const val READ_CHUNK = 64 * 1024
    }
}
