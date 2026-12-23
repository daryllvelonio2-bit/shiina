package com.example.shiina.cap.phone.shell

import com.example.shiina.diagnostics.DiagLog

import android.os.Bundle
import com.example.shiina.cap.OutputCollector
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import com.example.shiina.cap.phone.shell.ShellService.Companion.TAG
import com.example.shiina.cap.phone.shell.ShellService.Companion.CMD_TIMEOUT_S
import com.example.shiina.cap.phone.shell.ShellService.Companion.COMMAND_OUTPUT_MAX
import com.example.shiina.cap.phone.shell.ShellService.Companion.READER_JOIN_MS

// Helper service: command execution and unlocking
internal fun ShellService.commandResult(code: Int, output: String) = Bundle().apply { putInt("exitCode", code); putString("output", output) }

/** Run `sh -c` as the shell user with merged output, bounded in time and length; [displayId] non-null goes into SHIINA_DISPLAY_ID. */
internal fun ShellService.exec(command: String, displayId: Int?): Bundle {
    fun result(code: Int, output: String) = commandResult(code, output)
    if (command.isBlank() || command.length > 4_000) return result(-1, "Invalid command length.")
    val process = try {
        ProcessBuilder("/system/bin/sh", "-c", command).redirectErrorStream(true)
            .apply { if (displayId != null) environment()["SHIINA_DISPLAY_ID"] = displayId.toString() }.start()
    } catch (t: Throwable) {
        return result(-1, t.message ?: "Command could not start.")
    }
    val collector = OutputCollector(COMMAND_OUTPUT_MAX)
    val reader = Thread { runCatching { process.inputStream.use(collector::drain) } }.apply { isDaemon = true; start() }
    val finished = process.waitFor(CMD_TIMEOUT_S, TimeUnit.SECONDS)
    if (!finished) process.destroyForcibly()
    reader.join(READER_JOIN_MS)
    // When the reader thread times out unfinished (descendants holding the pipe), keep only what was already read
    val kept = collector.snapshot().first
    val output = String(kept, Charsets.UTF_8) + if (kept.size >= COMMAND_OUTPUT_MAX) "\n[output truncated]" else ""
    return result(if (finished) process.exitValue() else -1, output)
}

internal fun ShellService.exec(vararg cmd: String): Int = sh(*cmd).first

/**
 * Run one shell command, returning (exit code, output); -1 on timeout.
 * Output is read on a separate thread, so a stuck command never blocks a binder thread forever.
 */
internal fun ShellService.sh(vararg cmd: String): Pair<Int, String> {
    val p = try {
        ProcessBuilder(*cmd).redirectErrorStream(true).start()
    } catch (t: Throwable) {
        DiagLog.warn(TAG, "exec ${cmd.joinToString(" ")} failed", t)
        return -1 to ""
    }
    val output = AtomicReference("")
    val reader = Thread { output.set(runCatching { p.inputStream.bufferedReader().readText() }.getOrDefault("")) }
        .apply { isDaemon = true; start() }
    if (!p.waitFor(CMD_TIMEOUT_S, TimeUnit.SECONDS)) {
        p.destroyForcibly()
        DiagLog.warn(TAG, "exec ${cmd.joinToString(" ")} timed out")
        return -1 to ""
    }
    reader.join(READER_JOIN_MS)
    return p.exitValue() to output.get()
}
