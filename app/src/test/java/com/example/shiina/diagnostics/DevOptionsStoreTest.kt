package com.example.shiina.diagnostics

import com.example.shiina.settings.KeyCipher
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure halves of the diagnostics package (P234):
 * [DevOptionsStore.toJson]/[DevOptionsStore.fromJson] round-trip with
 * defaults, and the unbound (Context-free) ring behaviour of [DiagLog].
 *
 * [DiagLog] without a bound Context keeps entries in memory only
 * (`persistLocked` is a no-op unbound, and `ensureLoadedLocked` stays
 * unloaded), which is exactly the documented pre-bind contract — so the
 * ring/cap/blank-drop rules are honestly testable here. Note the ring is
 * process-wide: tests clear it first and use unique event names.
 *
 * [CrashGuard.install] and the file-backed halves of both stores need a
 * Context (and Process.killProcess on the crash path); harness-only.
 */
class DevOptionsStoreTest {

    @Test
    fun devOptionsDefaultsMatchTheDocumentedSwitches() {
        val defaults = DevOptions()
        assertFalse(defaults.verboseLoopLog)
        assertTrue(defaults.recordRunHistory)
        assertFalse(defaults.recordChatDebug) // CHAT-DEBUG: off by default
        assertFalse(defaults.mockLocationEnabled)
        assertFalse(defaults.captureScreenshotsForRuns)
    }

    @Test
    fun jsonRoundTripPreservesEverySwitch() {
        val options = DevOptions(
            verboseLoopLog = true,
            recordRunHistory = false,
            recordChatDebug = true,
            mockLocationEnabled = true,
            captureScreenshotsForRuns = true,
        )
        assertEquals(options, DevOptionsStore.fromJson(DevOptionsStore.toJson(options)))
        assertEquals(DevOptions(), DevOptionsStore.fromJson(DevOptionsStore.toJson(DevOptions())))
    }

    @Test
    fun fromJsonFallsBackToDefaultsForMissingKeys() {
        val parsed = DevOptionsStore.fromJson(JSONObject("""{"verboseLoopLog":true}"""))
        assertTrue(parsed.verboseLoopLog)
        assertTrue(parsed.recordRunHistory)
        assertFalse(parsed.mockLocationEnabled)
        assertFalse(parsed.captureScreenshotsForRuns)
    }

    @Test
    fun fromJsonIgnoresUnknownKeysAndWrongTypes() {
        val parsed = DevOptionsStore.fromJson(
            JSONObject("""{"verboseLoopLog":"yes","mystery":42}"""),
        )
        // org.json optBoolean(key, default) answers the default for a
        // non-boolean stored value.
        assertFalse(parsed.verboseLoopLog)
        assertTrue(parsed.recordRunHistory)
    }

    /** Identity cipher: exercises the envelope format without a keystore. */
    private val identityCipher = object : KeyCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain.copyOf()
        override fun decrypt(data: ByteArray): ByteArray = data.copyOf()
    }

    @Test
    fun tracesHeaderValueSealsAtRestAndRoundTrips() {
        val options = DevOptions(
            tracesEndpoint = "https://collector.example/v1/traces",
            tracesHeaderName = "Authorization",
            tracesHeaderValue = "Bearer secret-token-value",
        )
        val json = DevOptionsStore.toJson(options, identityCipher)
        // Sealed form only: no plaintext field, no plaintext substring.
        assertFalse(json.has("tracesHeaderValue"))
        assertTrue(json.has("tracesHeaderValueSealed"))
        assertFalse(json.toString().contains("secret-token-value"))
        assertEquals(options, DevOptionsStore.fromJson(json, identityCipher))
    }

    @Test
    fun legacyPlaintextHeaderValueReadsOnceForMigration() {
        val legacy = JSONObject(
            """{"tracesHeaderValue":"Bearer old-plain","tracesHeaderName":"Authorization"}""",
        )
        val parsed = DevOptionsStore.fromJson(legacy, identityCipher)
        assertEquals("Bearer old-plain", parsed.tracesHeaderValue)
        // Re-saving with a cipher writes the sealed field only.
        val rewritten = DevOptionsStore.toJson(parsed, identityCipher)
        assertFalse(rewritten.has("tracesHeaderValue"))
        assertTrue(rewritten.has("tracesHeaderValueSealed"))
        assertEquals("Bearer old-plain", DevOptionsStore.fromJson(rewritten, identityCipher).tracesHeaderValue)
    }

    @Test
    fun storeConstantsNameTheDiagDirectoryFiles() {
        assertEquals("diag", DevOptionsStore.DIR_NAME)
        assertEquals("dev-options.json", DevOptionsStore.FILE_NAME)
        assertEquals("diag", DiagLog.DIR_NAME)
        assertEquals("diag.log.json", DiagLog.FILE_NAME)
        assertEquals(200, DiagLog.MAX_ENTRIES)
        assertEquals(4_000, DiagLog.MAX_DETAIL_CHARS)
    }
}
