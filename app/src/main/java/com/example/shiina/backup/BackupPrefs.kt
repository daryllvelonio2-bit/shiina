package com.example.shiina.backup

import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.media.MediaServiceKeys
import com.example.shiina.settings.DEFAULT_KEY_ALIAS
import com.example.shiina.settings.KeyCipher
import org.json.JSONObject

/**
 * D3/M17: the single registry of SharedPreferences values that are stored
 * sealed.
 *
 * Everything else in a prefs file is carried as-is; the values registered here
 * are sealed with the AndroidKeyStore key of their alias, so a raw copy would
 * leave the next install unable to read them (the old keystore keys die with
 * the old install). Export opens them, import re-seals them with this
 * install's own key, and an entry that cannot be opened is dropped on its own
 * and named in the skipped list instead of failing the whole restore.
 *
 * [Shape] is upstream's addition: [Shape.WHOLE] is a value that is one sealed
 * text, [Shape.JSON_MAP] is a JSON object ("service id -> sealed key", the
 * shape the media service keys use) that converts entry by entry. Adding a
 * store that writes a sealed prefs value without registering it here is the
 * bug upstream fixed for the image and video service keys.
 */
object BackupPrefs {

    /** The prefs file the media service keys live in. */
    const val MEDIA_PREFS = "shiina_media_keys"

    /** What one registered value looks like: one sealed text, or a JSON object of sealed texts. */
    enum class Shape { WHOLE, JSON_MAP }

    /** One registered key: the alias it is sealed with, its shape, and how it matches a prefs key. */
    sealed interface EncryptedPrefKey {
        val alias: String
        val shape: Shape
        fun matches(key: String): Boolean

        data class Exact(
            val key: String,
            override val alias: String,
            override val shape: Shape = Shape.WHOLE,
        ) : EncryptedPrefKey {
            override fun matches(key: String): Boolean = key == this.key
        }

        data class Prefix(
            val prefix: String,
            override val alias: String,
            override val shape: Shape = Shape.WHOLE,
        ) : EncryptedPrefKey {
            override fun matches(key: String): Boolean = key.startsWith(prefix)
        }
    }

    /**
     * The sealed values this build writes: prefs file name -> the keys that hold
     * ciphertext. The media service keys are the item M17 added (one JSON map of
     * service id -> key, sealed per entry, so the image/video keys survive an
     * export and are re-sealed on restore).
     */
    private val SECRET_KEYS: Map<String, List<EncryptedPrefKey>> = mapOf(
        "${MEDIA_PREFS}.xml" to listOf(
            EncryptedPrefKey.Exact(MediaServiceKeys.KEYS_KEY, DEFAULT_KEY_ALIAS, Shape.JSON_MAP),
        ),
    )

    /** prefs file name -> its sealed keys; [PlainData.PREFS] entries are folded in here. */
    val encryptedKeys: Map<String, List<EncryptedPrefKey>> =
        (SECRET_KEYS.entries.map { it.key to it.value } +
            PlainData.PREFS.map { (name, entry) ->
                "$name.xml" to listOf<EncryptedPrefKey>(EncryptedPrefKey.Exact(entry.first, entry.second))
            })
            .groupBy({ it.first }, { it.second })
            .mapValues { it.value.flatten() }

    /** The registered entry for one prefs key, or null when the value is not a sealed one. */
    fun entryFor(fileName: String, key: String): EncryptedPrefKey? =
        encryptedKeys[fileName]?.firstOrNull { it.matches(key) }

    /**
     * Export: the plain value to carry for one registered prefs value, plus the
     * map-entry ids that could not be opened (they are dropped, never carried as
     * garbage). Unknown keys are returned unchanged by the caller, not here.
     * Returns null when the value cannot be converted at all.
     */
    fun plainForExport(fileName: String, key: String, raw: String, cipherFor: (String) -> KeyCipher): Pair<String?, List<String>>? {
        val entry = entryFor(fileName, key) ?: return null
        val openOne = { sealed: String ->
            runCatching { SecretEnvelope.openText(cipherFor(entry.alias), sealed) }.getOrNull()
        }
        return when (entry.shape) {
            Shape.WHOLE -> openOne(raw)?.let { plain -> plain to emptyList<String>() }
                ?: (null to listOf(key))
            Shape.JSON_MAP -> {
                val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null to listOf(key)
                val kept = JSONObject()
                val dropped = mutableListOf<String>()
                obj.keys().forEach { id ->
                    val plain = openOne(obj.optString(id))
                    if (plain == null) dropped += id else kept.put(id, plain)
                }
                kept.toString() to dropped.map { id -> "$key/$id" }
            }
        }
    }

    /**
     * Import: re-seal a carried plain value with this install's key. Returns the
     * value to write plus the ids that could not be sealed (reported, never
     * written in the clear). Null when the carried value does not match the
     * registered shape.
     */
    fun sealedForImport(fileName: String, key: String, plain: String, cipherFor: (String) -> KeyCipher): Pair<String?, List<String>>? {
        val entry = entryFor(fileName, key) ?: return null
        val sealOne = { value: String ->
            runCatching { SecretEnvelope.sealText(cipherFor(entry.alias), value) }.getOrNull()?.takeIf { it.isNotBlank() }
        }
        return when (entry.shape) {
            Shape.WHOLE -> sealOne(plain)?.let { sealed -> sealed to emptyList<String>() }
            Shape.JSON_MAP -> {
                val obj = runCatching { JSONObject(plain) }.getOrNull() ?: return null
                val out = JSONObject()
                val failed = mutableListOf<String>()
                obj.keys().forEach { id ->
                    val sealed = sealOne(obj.optString(id))
                    if (sealed == null) failed += id else out.put(id, sealed)
                }
                out.toString() to failed
            }
        }
    }

}
