package com.example.shiina.companion

import android.app.Application
import com.example.shiina.settings.AesGcmKeyCipher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator

/**
 * IMP-034: CompanionConfig memoization.
 * Repeat loads without an intervening save must serve the memoized parse
 * (one Keystore decrypt, then stat hits); save() must refresh the memo so
 * rotation takes effect on the very next load; an external rewrite
 * (changed mtime/length) must miss and re-read.
 *
 * Cipher: [CompanionPrefs.testCipher] tunnels an in-memory AES-GCM cipher
 * (same construction as McpServerStoreTest) so the sealed round-trip runs
 * honestly on the JVM without AndroidKeyStore. Restored to null in
 * finally blocks so no test leaks a fake cipher into another.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CompanionMemo034Test {

    private fun freshContext(): android.content.Context {
        val ctx = RuntimeEnvironment.getApplication()
        CompanionPrefs.file(ctx).delete()
        return ctx
    }

    private fun installTestCipher() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        CompanionPrefs.testCipher = AesGcmKeyCipher { key }
    }

    @Test
    fun sealedTokenLoadsAreMemoizedAndSaveRefreshesImmediately() {
        val ctx = freshContext()
        installTestCipher()
        try {
            assertTrue(CompanionPrefs.save(ctx, CompanionConfig(token = "tok-imp034-a", port = 9101)))
            val first = CompanionPrefs.load(ctx)
            assertEquals(9101, first.port)
            assertEquals("tok-imp034-a", first.token)
            val second = CompanionPrefs.load(ctx)
            assertEquals(first, second)
            // Same instance proves the memo was hit (no re-read/decrypt).
            assertSame(first, second)

            // Rotation through save() is visible on the very next load.
            assertTrue(CompanionPrefs.save(ctx, first.copy(token = "tok-imp034-b", port = 9102)))
            val rotated = CompanionPrefs.load(ctx)
            assertEquals(9102, rotated.port)
            assertEquals("tok-imp034-b", rotated.token)
        } finally {
            CompanionPrefs.testCipher = null
        }
    }

    @Test
    fun legacyPlaintextLoadsAreMemoizedThenExternalRewriteMisses() {
        val ctx = freshContext()
        installTestCipher()
        try {
            val f = CompanionPrefs.file(ctx)
            f.parentFile?.mkdirs()
            f.writeText("""{"lanEnabled":true,"port":9201,"token":"legacy-tok"}""")
            val first = CompanionPrefs.load(ctx)
            assertEquals(9201, first.port)
            assertTrue(first.lanEnabled)
            assertEquals("legacy-tok", first.token)
            assertSame(first, CompanionPrefs.load(ctx))

            // External rewrite with a different length (and bumped mtime
            // where the FS allows): the (mtime,length) stamp must miss.
            Thread.sleep(20)
            f.writeText("""{"lanEnabled":false,"port":9202,"token":"legacy-tok-2","historyEnabled":false}""")
            f.setLastModified(System.currentTimeMillis() + 5_000)
            val second = CompanionPrefs.load(ctx)
            assertEquals(9202, second.port)
            assertEquals(false, second.historyEnabled)
            assertEquals("legacy-tok-2", second.token)
        } finally {
            CompanionPrefs.testCipher = null
        }
    }

    @Test
    fun missingFileClearsMemoAndReturnsDefaults() {
        val ctx = freshContext()
        installTestCipher()
        try {
            assertTrue(CompanionPrefs.save(ctx, CompanionConfig(port = 9301)))
            assertEquals(9301, CompanionPrefs.load(ctx).port)
            CompanionPrefs.file(ctx).delete()
            val after = CompanionPrefs.load(ctx)
            assertEquals(CompanionConfig.DEFAULT_PORT, after.port)
            assertEquals(null, after.token)
        } finally {
            CompanionPrefs.testCipher = null
        }
    }
}
