package com.example.shiina.media

import android.content.Context
import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.settings.DEFAULT_KEY_ALIAS
import com.example.shiina.settings.KeyCipher
import com.example.shiina.settings.KeystoreKeyCipher
import org.json.JSONObject

/**
 * D3/M16+M17: the keys of the media-only vendors (Kling and friends) — the
 * vendors that have an image or video API but no chat endpoint, so their key
 * cannot live in the chat provider store.
 *
 * One prefs value holds every one of them, shaped as a JSON object of
 * "service id -> sealed key". Each value is sealed on its own with the
 * AndroidKeyStore key [DEFAULT_KEY_ALIAS] through [SecretEnvelope], so an
 * entry that cannot be opened is dropped on its own and never blanks the
 * whole map — the same per-item shape [com.example.shiina.backup.BackupPrefs]
 * carries through export and re-encrypts on restore.
 *
 * The document never holds a plaintext key: a value that cannot be sealed is
 * skipped and reported, never written raw.
 */
object MediaServiceKeys {
    private const val PREFS = "shiina_media_keys"

    /** The single key of [PREFS] holding the service-id -> sealed-key map. */
    const val KEYS_KEY = "media_service_keys"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun cipher(): KeyCipher = KeystoreKeyCipher(DEFAULT_KEY_ALIAS)

    /** The raw stored value (a JSON object of sealed keys), or null when nothing is saved. */
    fun raw(context: Context): String? = prefs(context).getString(KEYS_KEY, null)

    /** Every service key that opens on this phone: service id -> plaintext key. Unreadable entries are dropped. */
    fun keys(context: Context): Map<String, String> = open(raw(context))

    /** The key saved for [serviceId], or null when none is saved or it does not open. */
    fun keyFor(context: Context, serviceId: String): String? =
        keys(context)[serviceId]?.takeIf { it.isNotBlank() }

    /** Saves (or replaces) one service key. False when the value could not be sealed — nothing is written then. */
    fun put(context: Context, serviceId: String, key: String): Boolean {
        if (serviceId.isBlank()) return false
        val sealed = sealOne(key)
        if (sealed == null) return false
        // Rebuild from the opened map, so a stale/corrupt value is dropped rather than carried, then add this one.
        val next = JSONObject()
        open(raw(context)).forEach { (id, plain) -> sealOne(plain)?.let { next.put(id, it) } }
        next.put(serviceId, sealed)
        prefs(context).edit().putString(KEYS_KEY, next.toString()).apply()
        return true
    }

    /** Removes one service key; true when something was stored under that id. */
    fun remove(context: Context, serviceId: String): Boolean {
        val current = raw(context)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return false
        if (!current.has(serviceId)) return false
        current.remove(serviceId)
        prefs(context).edit().putString(KEYS_KEY, current.toString()).apply()
        return true
    }

    /**
     * Export half of the backup contract: every entry that opens, plus the ids that
     * did not (they are dropped rather than carried as garbage).
     */
    fun exportPlain(context: Context): Pair<Map<String, String>, List<String>> {
        val rawValue = raw(context) ?: return emptyMap<String, String>() to emptyList()
        val obj = runCatching { JSONObject(rawValue) }.getOrNull()
            ?: return emptyMap<String, String>() to emptyList()
        val open = LinkedHashMap<String, String>()
        val dropped = mutableListOf<String>()
        obj.keys().forEach { id ->
            val plain = runCatching { SecretEnvelope.openText(cipher(), obj.optString(id)) }.getOrNull()
            if (plain == null) dropped += id else open[id] = plain
        }
        return open to dropped
    }

    /**
     * Restore half: seals [plain] with this install's own keystore key and stores it.
     * Ids whose value cannot be sealed are reported, never written in the clear.
     */
    fun importPlain(context: Context, plain: Map<String, String>): List<String> {
        val next = JSONObject()
        val failed = mutableListOf<String>()
        plain.forEach { (id, value) ->
            val sealed = sealOne(value)
            if (sealed == null) failed += id else next.put(id, sealed)
        }
        prefs(context).edit().putString(KEYS_KEY, next.toString()).apply()
        return failed
    }

    /** Opens one raw map value (used by the backup registry with an explicit cipher). */
    fun open(raw: String?): Map<String, String> {
        val obj = raw?.takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return emptyMap()
        return buildMap {
            obj.keys().forEach { id ->
                val plain = runCatching { SecretEnvelope.openText(cipher(), obj.optString(id)) }.getOrNull()
                if (plain != null) put(id, plain)
            }
        }
    }

    private fun sealOne(value: String): String? {
        if (value.isBlank()) return null
        return runCatching { SecretEnvelope.sealText(cipher(), value) }.getOrNull()?.takeIf { it.isNotBlank() }
    }
}
