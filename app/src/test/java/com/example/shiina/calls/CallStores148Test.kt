package com.example.shiina.calls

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
 * IMP-148: CallStores must not wipe sealed secrets to "" on Keystore errors.
 *
 * The expected test in to-do.md simulates a Keystore exception during save;
 * here the throw is injected at the store's own cipher boundary
 * ([CallSealer.testCipher], the same tunnel `CompanionPrefs` uses) with a
 * flaky cipher whose failure flag is flipped after a real sealed save, so
 * the sealed-bytes-at-rest assertion stays honest:
 *
 * 1. Save a persona + a summary with a working in-memory AES-GCM cipher.
 * 2. Flip the cipher to throw on every encrypt/decrypt (busy Keystore).
 * 3. Attempt a save of a *different* record (and a delete): the store must
 *    abort before writing, leaving the file byte-identical — no `""` wipe,
 *    no truncated JSON.
 * 4. Flip the cipher back to working: the original sealed secrets open
 *    again, unchanged.
 *
 * Robolectric shares one sandbox across methods, so each test clears the
 * two store dirs in [@Before] and restores `testCipher` to null in finally.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CallStores148Test {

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

    @Before
    fun clearStores() {
        CallPersonaStore.file(context).delete()
        CallSummariesStore.file(context).delete()
    }

    @Test
    fun personaSaveDuringKeystoreFailureLeavesSealedFileIntact() {
        val cipher = flakyCipher()
        CallSealer.testCipher = cipher
        try {
            val saved = CallPersona(
                name = "Ada",
                callName = "call-me-ada",
                details = "allergic to peanuts",
            )
            CallPersonaStore.save(context, saved)
            val before = CallPersonaStore.file(context).readText()
            assertTrue(before.contains("callNameSealed"))
            assertFalse(before.contains("call-me-ada"))

            cipher.broken = true
            // A save of a different persona must abort, not re-seal "" over Ada.
            CallPersonaStore.save(
                context,
                CallPersona(name = "Bob", callName = "bob", details = "bob-details"),
            )
            assertEquals(before, CallPersonaStore.file(context).readText())

            // A delete must also refuse rather than rewrite the store.
            assertFalse(CallPersonaStore.delete(context, saved.id))
            assertEquals(before, CallPersonaStore.file(context).readText())

            cipher.broken = false
            val reloaded = CallPersonaStore.load(context).single { it.id == saved.id }
            assertEquals("call-me-ada", reloaded.callName)
            assertEquals("allergic to peanuts", reloaded.details)
        } finally {
            CallSealer.testCipher = null
        }
    }

    @Test
    fun summaryAppendDuringKeystoreFailureLeavesSealedFileIntact() {
        val cipher = flakyCipher()
        CallSealer.testCipher = cipher
        try {
            val first = CallSummaryRecord(
                number = "+15550001",
                summary = "quoted the price",
                transcript = "they said hello",
            )
            CallSummariesStore.append(context, first)
            val before = CallSummariesStore.file(context).readText()
            assertTrue(before.contains("summarySealed"))
            assertTrue(before.contains("transcriptSealed"))
            assertFalse(before.contains("quoted the price"))

            cipher.broken = true
            CallSummariesStore.append(
                context,
                CallSummaryRecord(number = "+15550002", summary = "second", transcript = "second transcript"),
            )
            assertEquals(before, CallSummariesStore.file(context).readText())

            cipher.broken = false
            val reloaded = CallSummariesStore.load(context)
            assertEquals(1, reloaded.size)
            assertEquals("quoted the price", reloaded.single().summary)
            assertEquals("they said hello", reloaded.single().transcript)
        } finally {
            CallSealer.testCipher = null
        }
    }
}
