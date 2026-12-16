package com.example.shiina.backup

import com.example.shiina.media.MediaServiceKeys
import com.example.shiina.settings.KeyCipher
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D3/M17: the sealed-prefs registry and its per-item JSON-map shape. Uses a
 * stand-in cipher (this is a JVM test, no keystore), so what is checked is the
 * shape handling: a value opens entry by entry, an unreadable entry is dropped
 * and named, and an import re-seals with the new key.
 */
class BackupPrefsTest {

    /** Stand-in cipher: "encrypt" reverses the bytes, so a wrong key cannot open it either. */
    private class FakeCipher(private val tag: Byte) : KeyCipher {
        override fun encrypt(plain: ByteArray): ByteArray = byteArrayOf(tag) + plain.reversedArray()
        override fun decrypt(data: ByteArray): ByteArray {
            require(data.firstOrNull() == tag) { "wrong key" }
            return data.drop(1).toByteArray().reversedArray()
        }
    }

    private val file = "shiina_media_keys.xml"
    private val key = MediaServiceKeys.KEYS_KEY

    private fun cipher(tag: Byte): (String) -> KeyCipher = { FakeCipher(tag) }

    private fun sealedFor(tag: Byte, plain: String): String =
        com.example.shiina.core.secure.SecretEnvelope.sealText(FakeCipher(tag), plain)

    @Test
    fun theMediaServiceKeysAreRegisteredAsAJsonMap() {
        val entry = BackupPrefs.entryFor(file, key)
        assertEquals("the media keys are registered", BackupPrefs.Shape.JSON_MAP, entry?.shape)
        assertEquals("with the shared provider alias", "shiina-provider-keys", entry?.alias)
        assertEquals("an unregistered key is not treated as sealed", null, BackupPrefs.entryFor("other.xml", key))
        assertTrue("an unregistered file has no entries", BackupPrefs.entryFor("nope.xml", "x") == null)
    }

    @Test
    fun exportOpensEveryReadableEntryAndDropsTheRest() {
        val raw = JSONObject()
            .put("kling", sealedFor(1, "sk-kling"))
            .put("broken", "not-a-sealed-value")
            .toString()
        val (plain, dropped) = BackupPrefs.plainForExport(file, key, raw, cipher(1))!!
        val obj = JSONObject(plain!!)
        assertEquals("the readable entry is carried", "sk-kling", obj.getString("kling"))
        assertEquals("the unreadable entry is not carried", false, obj.has("broken"))
        assertEquals(listOf("$key/broken"), dropped)
    }

    @Test
    fun anUnreadableValueIsDroppedWholeInsteadOfFailingTheExport() {
        val (plain, dropped) = BackupPrefs.plainForExport(file, key, sealedFor(2, "sk-lost"), cipher(1))!!
        assertNull("nothing opens with the wrong key", plain)
        assertEquals(listOf(key), dropped)
    }

    @Test
    fun importReSealsEachEntryWithTheNewKey() {
        val carried = JSONObject().put("kling", "sk-new").toString()
        val (sealed, failed) = BackupPrefs.sealedForImport(file, key, carried, cipher(3))!!
        assertTrue("nothing failed", failed.isEmpty())
        val back = JSONObject(sealed!!)
        val opened = com.example.shiina.core.secure.SecretEnvelope.openText(FakeCipher(3), back.getString("kling"))
        assertEquals("the value reads back with the new key", "sk-new", opened)
    }

    @Test
    fun aCarriedValueThatIsNotAJsonObjectIsRefused() {
        assertNull(
            "a map-shaped key must carry a JSON object",
            BackupPrefs.sealedForImport(file, key, "not json", cipher(3)),
        )
    }
}