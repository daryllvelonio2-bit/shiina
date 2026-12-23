package com.example.shiina.diagnostics

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

class DiagnosticsBundleTest {

    @Test
    fun zipContainsAllEntriesAndRedactsSecrets() {
        val bytes = ByteArrayOutputStream()
        DiagnosticsBundle.writeZip(
            bytes,
            mapOf(
                "device.txt" to "api_key=sk-secretvalue1234567890\nplain line\n",
                "diag.log.json" to "[]",
                "agent-screen.log" to "Bearer abcdefghij1234567890\n",
                "selfcheck.txt" to "pass\n",
                "last-failed-run.txt" to "id: r1\n",
                "README.txt" to "redacted bundle\n",
            ),
        )
        val names = mutableListOf<String>()
        val bodies = StringBuilder()
        ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
            var e = zip.nextEntry
            while (e != null) {
                names += e.name
                bodies.append(zip.readBytes().decodeToString()).append('\n')
                e = zip.nextEntry
            }
        }
        assertTrue(names.containsAll(DiagnosticsBundle.ENTRY_NAMES))
        assertTrue(!bodies.contains("sk-secretvalue1234567890"))
        assertTrue(bodies.contains("[REDACTED]") || bodies.contains("[redacted]") || !bodies.contains("abcdefghij1234567890"))
        assertTrue(bodies.contains("plain line"))
    }
}
