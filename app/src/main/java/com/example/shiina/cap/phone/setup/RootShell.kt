package com.example.shiina.cap.phone.setup

import com.example.shiina.cap.drainBounded
import com.example.shiina.cap.onDaemonThread
import com.example.shiina.core.device.shell.SuAnswer
import com.example.shiina.core.device.shell.SuProbe
import java.io.File
import java.io.InputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * su on the phone: find it, ask it, run processes through it. Judged by capability only (an su file exists, the uid it runs as), never by which root implementation it is.
 * Every method blocks (su may be showing an authorization dialog and waiting for the user); call only on IO threads.
 */
object RootShell {
    /** Full path to su; null when not found. */
    fun su(): String? = SuProbe.find(System.getenv("PATH")) { runCatching { File(it).exists() }.getOrDefault(false) }

    /**
     * Ask su once: run `id` as [uid] (0 is root, 2000 is shell), waiting at most [timeoutMs] (the first time shows an authorization dialog, so give the user time).
     * No su found: null.
     */
    fun ask(uid: Int, timeoutMs: Long): SuAnswer? {
        val su = su() ?: return null
        val args = if (uid == 0) SuProbe.rootArgs(su, "id") else SuProbe.shellArgs(su, "id")
        val p = runCatching { start(args) }.getOrElse { return SuAnswer.Denied }
        val out = collect(p.inputStream)
        val exited = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!exited) p.destroyForcibly()
        val text = runCatching { out.get(1, TimeUnit.SECONDS) }.getOrDefault("")
        return SuProbe.answer(text, timedOut = !exited, expectUid = uid)
    }

    /** Start an su process; stderr merges into stdout (su's explanation lives there on refusal). */
    fun start(args: List<String>): Process = ProcessBuilder(args).redirectErrorStream(true).start()

    /**
     * Read process output until a uid line is read (return it), the stream ends (null: su exited without running the command), or [timeoutMs] passes (throws java.util.concurrent.TimeoutException).
     * On timeout the caller ends the process.
     */
    fun readUid(p: Process, timeoutMs: Long): Int? {
        val f = onDaemonThread(THREAD) {
            val r = p.inputStream.bufferedReader()
            generateSequence { runCatching { r.readLine() }.getOrNull() }.firstNotNullOfOrNull(SuProbe::uid)
        }
        return f.get(timeoutMs, TimeUnit.MILLISECONDS)
    }

    /** Drain [stream] on another thread (at most [max] bytes; the excess is discarded). */
    fun collect(stream: InputStream, max: Int = 16 * 1024): CompletableFuture<String> = onDaemonThread(THREAD) {
        String(drainBounded(stream, max).first, Charsets.UTF_8)
    }

    private const val THREAD = "shiina-su"
}
