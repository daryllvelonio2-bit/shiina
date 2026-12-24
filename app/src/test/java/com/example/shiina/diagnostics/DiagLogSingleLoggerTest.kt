package com.example.shiina.diagnostics

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * M32 — the single logger for warnings/errors: every warning/error in app
 * and core main sources routes through [DiagLog.warn] / [DiagLog.error]
 * (which land in the diagnostic ring/bundle), never through bare
 * framework logging (`Log.w` / `Log.e` / `Log.wtf` / `printStackTrace`).
 * Info/debug `Log.i` / `Log.d` logcat calls are kept — upstream's rule
 * covers warnings/errors only. Source-scanning like core's
 * SingleEntryTest: code lines only (whole-line comments excluded);
 * test sources are not scanned.
 */
class DiagLogSingleLoggerTest {

    private val roots = listOf(
        File("src/main/java/com/example/shiina"),
        File("../core/src/main/kotlin/com/example/shiina/core"),
    )

    private fun codeLines(): List<Triple<File, Int, String>> = roots
        .filter { it.isDirectory }
        .flatMap { root ->
            root.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
                f.readLines().mapIndexedNotNull { i, line ->
                    val t = line.trim()
                    if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) null else Triple(f, i + 1, line)
                }
            }.toList()
        }

    private fun offenders(pattern: Regex): List<String> = codeLines()
        .filter { (_, _, line) -> pattern.containsMatchIn(line) }
        .map { (f, n, line) -> "${f.path}:$n: ${line.trim()}" }

    @Test fun sourcesAreFound() {
        assertTrue("app main sources not found (working directory should be app/)", roots[0].isDirectory)
        assertTrue(
            "DiagLog.warn/error not found in sources",
            codeLines().any { (_, _, line) -> "DiagLog.warn" in line || "DiagLog.error" in line },
        )
    }

    @Test fun noBareWarningOrErrorLogging() {
        val bad = offenders(Regex("""\bLog\.(w|e|wtf)\s*\("""))
        assertTrue("bare Log.w/e/wtf bypasses the M32 logger (use DiagLog.warn/error):\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun noPrintStackTrace() {
        val bad = offenders(Regex("""\.printStackTrace\s*\("""))
        assertTrue("printStackTrace bypasses the M32 logger (use DiagLog.warn/error with the throwable):\n" + bad.joinToString("\n"), bad.isEmpty())
    }
}
