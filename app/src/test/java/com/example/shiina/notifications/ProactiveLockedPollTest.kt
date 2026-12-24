package com.example.shiina.notifications

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * IMP-031 — the old `ProactiveRuntime.lockedFlow()` 2s infinite poll is gone:
 * `lockedState` is now driven strictly by the SCREEN_OFF / SCREEN_ON /
 * USER_PRESENT receiver (plus the refreshed reads at begin/connect/post/
 * admit), and `end()` cancels the watcher jobs. Source-scan pin in the
 * style of `SystemPackagesSingleReadTest`: whole-line comments excluded,
 * so the explanatory IMP-031 comments themselves never trip the scan.
 * Working directory is `app/` when these run.
 */
class ProactiveLockedPollTest {

    private val runtime = File("src/main/java/com/example/shiina/notifications/ProactiveRuntime.kt")

    /** Code lines in the source (whole-line comments do not count). */
    private fun codeLines(): List<Triple<File, Int, String>> {
        return runtime.readLines().mapIndexedNotNull { i, line ->
            val t = line.trim()
            if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) null else Triple(runtime, i + 1, line)
        }
    }

    @Test fun sourcesAreFound() {
        assertTrue("app main source not found (working directory should be app/)", runtime.isFile)
        assertTrue(codeLines().any { (_, _, line) -> "lockedFlow()" in line })
    }

    @Test fun noTwoSecondPollRemains() {
        val bad = codeLines().filter { (_, _, line) ->
            "LOCK_POLL" in line || "delay(2_000" in line || "delay(2000" in line ||
                Regex("""while\s*\(\s*true\s*\)""").containsMatchIn(line)
        }.map { (_, n, line) -> "${runtime.path}:$n: ${line.trim()}" }
        assertTrue("the IMP-031 2s lock poll must stay gone:\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun lockedFlowIsReceiverDrivenStateOnly() {
        val lines = runtime.readLines()
        val start = lines.indexOfFirst { "private fun lockedFlow()" in it }
        assertTrue("lockedFlow() not found", start >= 0)
        // Code-only lines in the lockedFlow block (whole-line comments
        // excluded — the IMP-031 comment mentions polling/delay in prose).
        val block = lines.subList(start, minOf(start + 14, lines.size))
            .filter { line ->
                val t = line.trim()
                !(t.startsWith("//") || t.startsWith("*") || t.startsWith("/*"))
            }
            .joinToString("\n")
        assertFalse("lockedFlow() must not poll:\n$block", "while" in block)
        assertFalse("lockedFlow() must not delay:\n$block", "delay(" in block)
        assertTrue("lockedFlow() must return the receiver-driven state:\n$block", "return lockedState" in block)
    }

    @Test fun receiverDrivesLockedStateAndEndCancelsWatchers() {
        val src = runtime.readText()
        listOf("ACTION_SCREEN_OFF", "ACTION_SCREEN_ON", "ACTION_USER_PRESENT").forEach { action ->
            assertTrue("receiver filter missing $action", action in src)
        }
        assertTrue("lockedState must refresh from one readLocked()", "lockedState.value = lockedNow" in src)
        assertTrue("end() must cancel the watcher job", "watching?.cancel()" in src)
        assertTrue("end() must cancel the reconnect job", "reconnecting?.cancel()" in src)
        assertTrue("end() must unregister the receiver", "unregisterReceiver" in src)
    }

    @Test fun queuedBroadcastAfterEndIsDropped() {
        // A broadcast queued just before end() lands on the serial scope
        // after `watching` was cancelled: the receiver must bail on
        // watching == null BEFORE mutating screenOn/lockedState, so
        // turning Read notifications off stays off.
        val src = runtime.readText()
        val onReceive = src.indexOf("override fun onReceive")
        assertTrue("onReceive not found", onReceive >= 0)
        val guard = src.indexOf("if (watching == null) return@launch", onReceive)
        assertTrue("receiver must drop queued broadcasts after end()", guard > onReceive)
        val latch = src.indexOf("screenOn =", guard)
        assertTrue("guard must precede the screenOn latch write", latch > guard)
    }
}
