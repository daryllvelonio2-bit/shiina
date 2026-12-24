package com.example.shiina.backup

import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.settings.AesGcmKeyCipher
import com.example.shiina.settings.KeyCipher
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator

/**
 * IMP-175 pure halves for the cross-device path: the channels portable
 * transforms (sealed -> plaintext on export, plaintext -> sealed on import)
 * and the retention prune. The full Context/keystore zip round-trip runs
 * on-device (see to-do IMP-175 test); these pin the fail-closed shapes.
 */
class PortableBackupTest {

    private fun cipher(): KeyCipher {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return AesGcmKeyCipher { key }
    }

    @Test
    fun channelsExportOpensSealedTokens() {
        val c = cipher()
        val sealed = SecretEnvelope.sealText(c, "bot-token-123")
        val appSealed = SecretEnvelope.sealText(c, "xapp-token")
        val arr = JSONArray()
            .put(
                JSONObject()
                    .put("id", "telegram")
                    .put("tokenSealed", sealed)
                    .put("appTokenSealed", appSealed)
                    .put("ownerChatId", "42"),
            )
        val dropped = mutableListOf<Pair<String, String>>()
        val out = BackupZipEngine.portedChannelsJson(arr, c, dropped, "channels/channels.json")
        assertNotNull(out)
        val row = JSONObject(out!!).getJSONArray("channels").getJSONObject(0)
        assertEquals("bot-token-123", row.optString("token"))
        assertEquals("xapp-token", row.optString("appToken"))
        assertTrue(row.optString("tokenSealed").isBlank())
        assertTrue(dropped.isEmpty())
    }

    @Test
    fun channelsExportRefusesPlaintextTokenRow() {
        val c = cipher()
        val arr = JSONArray().put(JSONObject().put("id", "telegram").put("token", "already-plain"))
        val out = BackupZipEngine.portedChannelsJson(arr, c, mutableListOf(), "channels/channels.json")
        assertNull(out)
    }

    @Test
    fun channelsImportReSealsAndRoundTrips() {
        val c = cipher()
        val doc = JSONObject()
            .put(
                "channels",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("id", "discord")
                            .put("token", "discord-bot-token")
                            .put("appToken", "")
                            .put("ownerChatId", "9"),
                    ),
            )
        val sealedJson = BackupZipEngine.reSealedChannelsJson(doc, c)
        assertNotNull(sealedJson)
        val row = JSONObject(sealedJson!!).getJSONArray("channels").getJSONObject(0)
        assertEquals("", row.optString("token"))
        val opened = SecretEnvelope.openText(c, row.optString("tokenSealed"))
        assertEquals("discord-bot-token", opened)
        assertTrue(row.optString("tokenSealed").startsWith(SecretEnvelope.TEXT_PREFIX_AAD))
    }

    @Test
    fun channelsImportRefusesMalformedDocument() {
        val c = cipher()
        assertNull(BackupZipEngine.reSealedChannelsJson(JSONObject().put("nope", 1), c))
        assertNull(
            BackupZipEngine.reSealedChannelsJson(
                JSONObject().put("channels", JSONArray().put("not-an-object")),
                c,
            ),
        )
    }

    @Test
    fun retentionPruneKeepsNewestAndNamedFile() {
        val dir = Files.createTempDirectory("shiina-prune").toFile()
        try {
            val names = listOf("a.shiinabak", "b.shiinabak", "c.shiinabak", "d.shiinabak", "e.shiinabak")
            names.forEachIndexed { i, n ->
                val f = File(dir, n)
                f.writeBytes(byteArrayOf(1))
                f.setLastModified(1_000_000L + i * 1000L)
            }
            File(dir, "keep.json").writeText("{}")
            EncryptedBackupScheduler.pruneAutoBackups(dir, keepName = "c.shiinabak", keep = 3)
            val left = dir.listFiles()?.map { it.name }?.sorted() ?: emptyList()
            assertTrue("c.shiinabak" in left)
            assertTrue("keep.json" in left)
            assertEquals(4, left.size) // 3 shiinabak + json
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun retentionPruneNeverDeletesNamedEvenWhenOldest() {
        val dir = Files.createTempDirectory("shiina-prune2").toFile()
        try {
            listOf("old.shiinabak", "m1.shiinabak", "m2.shiinabak", "m3.shiinabak").forEachIndexed { i, n ->
                val f = File(dir, n)
                f.writeBytes(byteArrayOf(1))
                f.setLastModified(1_000_000L + i * 1000L)
            }
            EncryptedBackupScheduler.pruneAutoBackups(dir, keepName = "old.shiinabak", keep = 2)
            assertTrue(File(dir, "old.shiinabak").isFile)
        } finally {
            dir.deleteRecursively()
        }
    }

}
