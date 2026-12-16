package com.example.shiina.core.proactive

import com.example.shiina.core.model.takeWhole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** Result of "grant by the Shiina helper". The UI only shows one sentence per category, not the command's raw output. */
sealed interface GrantResult {
    data object Granted : GrantResult
    /** Neither the helper nor the paired connection can be used (the command never ran at all). */
    data object HelperUnavailable : GrantResult
    /** The command ran, but the system still lacks the usage right; [output] is truncated command output, for logging only. */
    data class Refused(val output: String) : GrantResult
    /** The command did not finish within the time limit. */
    data object TimedOut : GrantResult
}

/**
 * Grants "notification usage right" to Shiina's notification listener as shell: runs only once after the user taps the button and confirms, never automatically in the background.
 * Pure logic: running the command and waiting for it to take effect on the system side are passed in as parameters, for easier testing with fakes.
 */
object ListenerGrant {
    const val EXEC_TIMEOUT_MS = 10_000L
    const val WAIT_MS = 2_000L
    const val POLL_MS = 200L
    const val OUTPUT_LOG_LIMIT = 120

    /**
     * Builds the grant command. Package and class names are first validated as whole strings against a strict character set (only ASCII letters, digits, `_`, `.`; class names also allow `$`),
     * invalid ones throw [IllegalArgumentException]; an unvalidated string is never spliced into a shell command.
     * The component name is then single-quoted as a whole: the `$` in a class name will not be expanded as a variable by sh (validation already guarantees there is no single quote inside).
     */
    fun command(packageName: String, className: String): String {
        require(validPackage(packageName)) { "bad package name" }
        require(validClass(className)) { "bad class name" }
        return "cmd notification allow_listener '$packageName/$className'"
    }

    fun validPackage(s: String): Boolean = valid(s, allowDollar = false)
    fun validClass(s: String): Boolean = valid(s, allowDollar = true)

    // Checked character by character, no regex: unaffected by each platform's regex dialect (for example whether \w recognizes non-ASCII letters, or whether $ can match before a trailing newline).
    private fun valid(s: String, allowDollar: Boolean): Boolean {
        if (s.isEmpty() || s.length > 255) return false
        if (s.first() == '.' || s.last() == '.') return false
        return s.all { c ->
            c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '.' || (allowDollar && c == '$')
        }
    }

    /**
     * The whole grant flow: if usage right already exists it counts as success directly; otherwise first make sure the listener component is enabled (a disabled component's grant would be revoked by the system),
     * run the command within [EXEC_TIMEOUT_MS], then poll every [POLL_MS] within [WAIT_MS] to see whether it took effect on the system side; on success call [onGranted].
     * [exec] throwing (other than the caller itself being cancelled) counts as the helper being unusable.
     */
    suspend fun run(
        command: String,
        exec: suspend (String) -> String,
        authorized: () -> Boolean,
        ensureEnabled: () -> Unit,
        onGranted: () -> Unit,
    ): GrantResult {
        if (authorized()) {
            onGranted()
            return GrantResult.Granted
        }
        ensureEnabled()
        val output = try {
            withTimeoutOrNull(EXEC_TIMEOUT_MS) { exec(command) } ?: return GrantResult.TimedOut
        } catch (e: CancellationException) {
            // Only the caller's own cancellation propagates; timeouts inside the command channel (also CancellationException) count as the helper being unusable.
            currentCoroutineContext().ensureActive()
            return GrantResult.HelperUnavailable
        } catch (e: Exception) {
            return GrantResult.HelperUnavailable
        }
        var waited = 0L
        while (true) {
            if (authorized()) {
                onGranted()
                return GrantResult.Granted
            }
            if (waited >= WAIT_MS) break
            delay(POLL_MS)
            waited += POLL_MS
        }
        return GrantResult.Refused(shorten(output))
    }

    /** Command output keeps only one line, truncated, for logging. */
    fun shorten(output: String): String {
        val one = output.trim().replace(Regex("\\s+"), " ")
        return if (one.length <= OUTPUT_LOG_LIMIT) one else one.takeWhole(OUTPUT_LOG_LIMIT) + "…"
    }
}
