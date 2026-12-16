package com.example.shiina.backup

import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.settings.AesGcmKeyCipher
import com.example.shiina.settings.ChannelConnection
import com.example.shiina.settings.KeyCipher
import com.example.shiina.settings.SettingsSnapshot
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * JVM tests for the pure halves of the backup package (P219/P220):
 * [PlainData.legacyPlain] legacy-plaintext recognition with an injected
 * in-memory AES-GCM cipher, [BackupZipEngine.dirBytes] recursive sizing,
 * the zip report counters, and the P236 §F4 settings-export gate.
 *
 * [PlainData.cipher] itself builds the AndroidKeyStore cipher and is
 * harness-only; [BackupEngine] (JSON backup via ConversationStore) and
 * [RestoreGate]/[BootRestoreReceiver] (Context files, Log, AtomicFiles
 * under filesDir) are harness-only. [BackupZipEngine.exportBackup]/
 * [BackupZipEngine.importBackup] orchestrate Context stores and are
 * harness-only; their zip-slip/allowlist guards are private, so they are
 * exercised end-to-end in the instrumented harness rather than faked here.
 */
class PlainDataTest {

    private fun key(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private fun cipher(key: SecretKey = key()): KeyCipher = AesGcmKeyCipher { key }

    @Test
    fun legacyFilesLedgerNamesTheThreeSealedStores() {
        assertEquals(
            mapOf(
                "memory/memory.bin" to "shiina-memory",
                "memory/profile.bin" to "shiina-memory",
                "task_memory/task_memory.bin" to "shiina-memory",
            ),
            PlainData.FILES,
        )
        assertEquals(setOf("shiina-memory"), PlainData.ALIASES)
    }

    @Test
    fun legacyPlainDecryptsABareCipherBlob() {
        val c = cipher()
        val plain = "legacy memory bytes".toByteArray(Charsets.UTF_8)
        val blob = c.encrypt(plain)
        assertArrayEquals(plain, PlainData.legacyPlain(blob, c))
    }

    @Test
    fun legacyPlainAnswersNullForPlaintextBytes() {
        val c = cipher()
        // Real plaintext is >= IV length but fails GCM authentication.
        assertNull(PlainData.legacyPlain("{\"items\":[\"remember this\"]}".toByteArray(Charsets.UTF_8), c))
        // Too short to be ciphertext also answers null (IllegalArgumentException path).
        assertNull(PlainData.legacyPlain(byteArrayOf(1, 2, 3), c))
        assertNull(PlainData.legacyPlain(ByteArray(0), c))
    }

    @Test
    fun legacyPlainAnswersNullWhenSealedWithAnotherKey() {
        val foreign = cipher().encrypt("secret".toByteArray(Charsets.UTF_8))
        assertNull(PlainData.legacyPlain(foreign, cipher()))
    }

    @Test
    fun legacyPlainPropagatesKeystoreFailuresInsteadOfGuessingPlaintext() {
        val broken = object : KeyCipher {
            override fun encrypt(plain: ByteArray): ByteArray = throw IllegalStateException("keystore locked")
            override fun decrypt(data: ByteArray): ByteArray = throw IllegalStateException("keystore locked")
        }
        try {
            PlainData.legacyPlain(ByteArray(32), broken)
            org.junit.Assert.fail("a locked keystore must propagate, not read as plaintext")
        } catch (expected: IllegalStateException) {
            assertEquals("keystore locked", expected.message)
        }
    }

    @Test
    fun legacyPlainTreatsBadTagAsPlaintextButNotOtherCryptoFailures() {
        // Pin the catch arms: AEADBadTagException -> null (plaintext), while
        // the envelope's byte form of the same blob opens as sealed content
        // only with the right key. A decryptor that always throws
        // AEADBadTagException must yield null here.
        val badTag = object : KeyCipher {
            override fun encrypt(plain: ByteArray): ByteArray = throw AEADBadTagException("x")
            override fun decrypt(data: ByteArray): ByteArray = throw AEADBadTagException("bad tag")
        }
        assertNull(PlainData.legacyPlain(ByteArray(32), badTag))
        // And a genuinely sealed-bytes blob is recognised by the envelope.
        val c = cipher()
        val sealed = SecretEnvelope.sealBytes(c, "payload".toByteArray(Charsets.UTF_8))
        assertTrue(SecretEnvelope.isSealedBytes(sealed))
        assertArrayEquals(
            "payload".toByteArray(Charsets.UTF_8),
            SecretEnvelope.openBytes(c, sealed),
        )
    }

    @Test
    fun dirBytesSumsNestedFilesAndIgnoresMissingDirs() {
        val root = java.nio.file.Files.createTempDirectory("backup-dirbytes").toFile()
        try {
            File(root, "a.bin").writeBytes(ByteArray(10))
            val sub = File(root, "sub").apply { mkdirs() }
            File(sub, "b.bin").writeBytes(ByteArray(5))
            File(sub, "c.bin").writeBytes(ByteArray(0))
            assertEquals(15L, BackupZipEngine.dirBytes(root))
            assertEquals(0L, BackupZipEngine.dirBytes(File(root, "missing")))
            assertEquals(10L, BackupZipEngine.dirBytes(File(root, "a.bin")))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun zipImportReportCountsOkAndFailedFiles() {
        val report = ZipImportReport(
            verified = true,
            results = listOf(
                ZipRestoreFileResult("files/a.json", ok = true),
                ZipRestoreFileResult("files/b.json", ok = false, detail = "sha mismatch"),
                ZipRestoreFileResult("files/c.json", ok = true, detail = ""),
            ),
            skippedSealed = listOf("files/memory/memory.bin"),
            sourceAppVersion = "0.1.0",
        )
        assertEquals(2, report.okCount)
        assertEquals(1, report.failCount)
        val refused = ZipImportReport(verified = false, refusedReason = "manifest format != 1")
        assertEquals(0, refused.okCount)
        assertEquals(0, refused.failCount)
        assertEquals("plain", BackupZipEngine.KIND_PLAIN)
        assertEquals("sealed", BackupZipEngine.KIND_SEALED)
        assertEquals("settings-snapshot", BackupZipEngine.KIND_SETTINGS)
        assertEquals("manifest.json", BackupZipEngine.MANIFEST_ENTRY)
        assertEquals(1, BackupZipEngine.FORMAT)
    }

    @Test
    fun settingsExportGateRefusesSecretBearingSnapshotsWhole() {
        // P236 §F4: the no-cipher export codec would write these plaintext,
        // so each secret field alone refuses the whole settings entry.
        assertTrue(
            BackupZipEngine.settingsExportRefusal(SettingsSnapshot(personaText = "be terse")) != null,
        )
        assertTrue(
            BackupZipEngine.settingsExportRefusal(
                SettingsSnapshot(networkProxy = "http://user:pass@proxy.local:8080"),
            ) != null,
        )
        assertTrue(
            BackupZipEngine.settingsExportRefusal(
                SettingsSnapshot(
                    channels = listOf(
                        ChannelConnection("telegram", "Telegram", connected = true, account = "@someone"),
                    ),
                ),
            ) != null,
        )
    }

    @Test
    fun settingsExportGatePassesSecretFreeSnapshots() {
        // Blank/whitespace/null secrets and account-less channels still export.
        assertNull(BackupZipEngine.settingsExportRefusal(SettingsSnapshot()))
        assertNull(
            BackupZipEngine.settingsExportRefusal(
                SettingsSnapshot(
                    personaText = "  ",
                    networkProxy = " ",
                    channels = listOf(
                        ChannelConnection("telegram", "Telegram"),
                        ChannelConnection("discord", "Discord", connected = true, account = ""),
                        ChannelConnection("slack", "Slack", connected = true, account = "  "),
                    ),
                ),
            ),
        )
    }

    @Test
    fun backupInfoCarriesOnDiskFactsVerbatim() {
        val info = BackupInfo(
            name = "shiina-backup-x.json",
            createdAtMs = 123L,
            sizeBytes = 456L,
            conversationCount = 7,
            hasEncryptedMemory = true,
        )
        assertEquals(123L, info.createdAtMs)
        assertEquals(456L, info.sizeBytes)
        assertEquals(7, info.conversationCount)
        assertTrue(info.hasEncryptedMemory)
        assertEquals("backups", BackupEngine.DIR)
    }
}
