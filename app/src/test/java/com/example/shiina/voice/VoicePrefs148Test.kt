package com.example.shiina.voice

import android.app.Application
import com.example.shiina.settings.AesGcmKeyCipher
import com.example.shiina.settings.KeyCipher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator

/**
 * IMP-148: VoicePrefs must not wipe sealed API keys to "" on Keystore errors.
 *
 * Same shape as CallStores148Test: the Keystore exception from the to-do.md
 * expected test is injected at the store's own cipher boundary
 * ([VoicePrefs.testCipher], the same tunnel `CompanionPrefs` uses) with a
 * flaky cipher flipped to throw after a real sealed save, so the
 * sealed-bytes-at-rest assertion stays honest:
 *
 * 1. Save a custom STT service + a realtime config with a working
 *    in-memory AES-GCM cipher.
 * 2. Flip the cipher to throw on every encrypt/decrypt (busy Keystore).
 * 3. Attempt unrelated saves and the enabled-toggle: each must abort
 *    before writing, leaving the stored JSON byte-identical — no `""` wipe.
 * 4. Flip the cipher back to working: the original keys open again.
 *
 * Robolectric shares one sandbox (incl. SharedPreferences) across
 * methods, so [@Before] clears the `shiina_voice` prefs and each test
 * restores `testCipher` to null in finally.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class VoicePrefs148Test {

    /** Delegates to a real AES-GCM cipher until [broken] flips it to a throwing Keystore stand-in. */
    private class FlakyCipher(private val delegate: KeyCipher) : KeyCipher {
        @Volatile var broken: Boolean = false

        override fun encrypt(plain: ByteArray): ByteArray =
            if (broken) throw IllegalStateException("simulated Keystore failure") else delegate.encrypt(plain)

        override fun decrypt(data: ByteArray): ByteArray =
            if (broken) throw IllegalStateException("simulated Keystore failure") else delegate.decrypt(data)

        override fun encrypt(plain: ByteArray, aad: ByteArray): ByteArray =
            if (broken) throw IllegalStateException("simulated Keystore failure") else delegate.encrypt(plain, aad)

        override fun decrypt(data: ByteArray, aad: ByteArray): ByteArray =
            if (broken) throw IllegalStateException("simulated Keystore failure") else delegate.decrypt(data, aad)
    }

    private val context get() = RuntimeEnvironment.getApplication()

    private fun flakyCipher(): FlakyCipher {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return FlakyCipher(AesGcmKeyCipher { key })
    }

    private fun storedJson(key: String): String? =
        context.applicationContext.getSharedPreferences("shiina_voice", android.content.Context.MODE_PRIVATE)
            .getString(key, null)

    @Before
    fun clearPrefs() {
        context.applicationContext.getSharedPreferences("shiina_voice", android.content.Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun customServiceSaveDuringKeystoreFailureLeavesSealedKeyIntact() {
        val cipher = flakyCipher()
        VoicePrefs.testCipher = cipher
        try {
            val saved = VoicePrefs.CustomVoiceService(
                name = "Whisper",
                endpoint = "https://example.invalid/stt",
                model = "whisper-1",
                apiKey = "sk-stt-secret",
            )
            VoicePrefs.saveCustomService(context, saved)
            val before = storedJson("custom_services_json")!!
            assertTrue(before.contains("apiKeySealed"))
            assertFalse(before.contains("sk-stt-secret"))

            cipher.broken = true
            // An unrelated save must abort, not re-seal "" over the stored key.
            VoicePrefs.saveCustomService(
                context,
                VoicePrefs.CustomVoiceService(name = "Other", apiKey = "sk-other"),
            )
            assertEquals(before, storedJson("custom_services_json"))

            // The enabled-toggle rewrites the whole list too; it must refuse.
            VoicePrefs.setCustomServiceEnabled(context, saved.id, enabled = false)
            assertEquals(before, storedJson("custom_services_json"))

            cipher.broken = false
            val reloaded = VoicePrefs.loadCustomServices(context).single { it.id == saved.id }
            assertEquals("sk-stt-secret", reloaded.apiKey)
            assertTrue(reloaded.enabled)
        } finally {
            VoicePrefs.testCipher = null
        }
    }

    @Test
    fun realtimeSaveDuringKeystoreFailureLeavesSealedKeyIntact() {
        val cipher = flakyCipher()
        VoicePrefs.testCipher = cipher
        try {
            val saved = VoicePrefs.RealtimeConfig(
                name = "Live",
                endpoint = "https://example.invalid/realtime",
                model = "live-1",
                apiKey = "sk-realtime-secret",
            )
            VoicePrefs.saveRealtime(context, saved)
            val before = storedJson("realtime_json")!!
            assertTrue(before.contains("apiKeySealed"))
            assertFalse(before.contains("sk-realtime-secret"))

            cipher.broken = true
            VoicePrefs.saveRealtime(
                context,
                VoicePrefs.RealtimeConfig(name = "Other", apiKey = "sk-other"),
            )
            assertEquals(before, storedJson("realtime_json"))

            cipher.broken = false
            val reloaded = VoicePrefs.loadRealtime(context).single { it.id == saved.id }
            assertEquals("sk-realtime-secret", reloaded.apiKey)
        } finally {
            VoicePrefs.testCipher = null
        }
    }
}
