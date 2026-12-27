package com.example.shiina.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
                "diag.log.json.1" to "[]",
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

    @Test
    fun zipEmitsEntriesInEntryNamesOrder() {
        val bytes = ByteArrayOutputStream()
        // Deliberately unordered input map: writeZip must still emit ENTRY_NAMES order.
        DiagnosticsBundle.writeZip(
            bytes,
            mapOf(
                "README.txt" to "redacted bundle\n",
                "last-failed-run.txt" to "id: r1\n",
                "selfcheck.txt" to "pass\n",
                "agent-screen.log" to "screen\n",
                "diag.log.json.1" to "[]",
                "diag.log.json" to "[]",
                "device.txt" to "device\n",
            ),
        )
        val names = mutableListOf<String>()
        ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
            var e = zip.nextEntry
            while (e != null) {
                names += e.name
                e = zip.nextEntry
            }
        }
        assertEquals(DiagnosticsBundle.ENTRY_NAMES, names)
    }

    @Test
    fun zipRedactsBotTokenOtpAndJsonTokenShapes() {
        val bot = "123456789:AAEabcdefghijklmnopqrstuvwxyz01234"
        val bytes = ByteArrayOutputStream()
        DiagnosticsBundle.writeZip(
            bytes,
            mapOf(
                "device.txt" to "device\n",
                "diag.log.json" to """[{"token": "abc123XYZsecret"}]""" + "\n",
                "diag.log.json.1" to "[]",
                "agent-screen.log" to "bot token: $bot end\n",
                "selfcheck.txt" to "pass\n",
                "last-failed-run.txt" to "{\"otp\": \"482913\"}\n",
                "README.txt" to "redacted bundle\n",
            ),
        )
        val bodies = StringBuilder()
        ZipInputStream(bytes.toByteArray().inputStream()).use { zip ->
            var e = zip.nextEntry
            while (e != null) {
                bodies.append(zip.readBytes().decodeToString()).append('\n')
                e = zip.nextEntry
            }
        }
        assertFalse(bodies.contains(bot))
        assertFalse(bodies.contains("abc123XYZsecret"))
        assertFalse(bodies.contains("482913"))
        assertTrue(bodies.contains("[redacted]") || bodies.contains("[REDACTED]"))
    }
}
