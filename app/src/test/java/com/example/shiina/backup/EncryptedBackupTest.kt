package com.example.shiina.backup

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-175 pure halves: format round-trip, wrong-passphrase and tamper
 * refusals, blank-passphrase and work-factor gates. PBKDF2 at the minimum
 * accepted iterations keeps the JVM suite fast; production uses
 * [EncryptedBackup.DEFAULT_ITERATIONS].
 */
class EncryptedBackupTest {

    private val salt = ByteArray(16) { (it * 7 + 3).toByte() }
    private val iterations = 50_000

    private fun zipBytes(): ByteArray = "PK\u0003\u0004 fake portable zip bytes for the test".toByteArray(Charsets.UTF_8)

    @Test
    fun roundTripRestoresExactBytes() {
        val zip = zipBytes()
        val enc = EncryptedBackup.encryptBytes(zip, "correct horse battery".toCharArray(), salt, iterations)
        assertNotNull(enc)
        assertTrue(EncryptedBackup.isEncrypted(enc!!))
        val out = EncryptedBackup.decryptBytes(enc, "correct horse battery".toCharArray())
        assertTrue(out is EncryptedBackup.DecryptOutcome.Ok)
        assertArrayEquals(zip, (out as EncryptedBackup.DecryptOutcome.Ok).zipBytes)
    }

    @Test
    fun wrongPassphraseRefusesCleanly() {
        val enc = EncryptedBackup.encryptBytes(zipBytes(), "right one".toCharArray(), salt, iterations)!!
        val out = EncryptedBackup.decryptBytes(enc, "wrong one".toCharArray())
        assertTrue(out is EncryptedBackup.DecryptOutcome.Refused)
        assertTrue((out as EncryptedBackup.DecryptOutcome.Refused).reason.contains("wrong passphrase"))
    }

    @Test
    fun tamperedBodyAndHeaderRefuse() {
        val enc = EncryptedBackup.encryptBytes(zipBytes(), "pw123456".toCharArray(), salt, iterations)!!
        val bodyTampered = enc.copyOf()
        bodyTampered[bodyTampered.lastIndex] = (bodyTampered[bodyTampered.lastIndex].toInt() xor 1).toByte()
        assertTrue(EncryptedBackup.decryptBytes(bodyTampered, "pw123456".toCharArray()) is EncryptedBackup.DecryptOutcome.Refused)

        val headerTampered = enc.copyOf()
        headerTampered[14] = (headerTampered[14].toInt() xor 1).toByte() // salt byte (AAD)
        assertTrue(EncryptedBackup.decryptBytes(headerTampered, "pw123456".toCharArray()) is EncryptedBackup.DecryptOutcome.Refused)
    }

    @Test
    fun blankPassphraseAndForeignBytesRefuse() {
        assertEquals(null, EncryptedBackup.encryptBytes(zipBytes(), CharArray(0), salt, iterations))
        assertTrue(
            EncryptedBackup.decryptBytes(zipBytes(), "pw".toCharArray())
                is EncryptedBackup.DecryptOutcome.Refused,
        )
        assertFalse(EncryptedBackup.isEncrypted(zipBytes()))
        assertTrue(
            EncryptedBackup.decryptBytes(ByteArray(0), "pw123456".toCharArray())
                is EncryptedBackup.DecryptOutcome.Refused,
        )
    }

    @Test
    fun absurdWorkFactorIsRefusedBeforeDecrypting() {
        val enc = EncryptedBackup.encryptBytes(zipBytes(), "pw123456".toCharArray(), salt, iterations)!!
        val tampered = enc.copyOf()
        // iterations := 1 (below the accepted floor) — must refuse, not decrypt fast.
        tampered[8] = 0; tampered[9] = 0; tampered[10] = 0; tampered[11] = 1
        val out = EncryptedBackup.decryptBytes(tampered, "pw123456".toCharArray())
        assertTrue(out is EncryptedBackup.DecryptOutcome.Refused)
        assertTrue((out as EncryptedBackup.DecryptOutcome.Refused).reason.contains("work factor"))
    }
}
