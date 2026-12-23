package com.example.shiina.chat

import android.content.Context
import org.json.JSONObject

/**
 * IMP-164 — persisted message bookmarks/pins for one conversation.
 * Stored in SharedPreferences `shiina_chat_pins` as messageId → pinnedAtMs.
 * Pins are per-conversation display state only; they never affect the
 * model context or the persisted conversation file.
 */
object ChatPins {
    private const val PREFS = "shiina_chat_pins"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(conversationId: String) = "pins:$conversationId"

    fun load(context: Context, conversationId: String): Set<String> {
        val raw = prefs(context).getString(key(conversationId), null) ?: return emptySet()
        return runCatching {
            val obj = JSONObject(raw)
            obj.keys().asSequence().toSet()
        }.getOrDefault(emptySet())
    }

    fun toggle(context: Context, conversationId: String, messageId: String): Boolean {
        val current = load(context, conversationId).toMutableSet()
        val nowPinned = if (messageId in current) {
            current.remove(messageId); false
        } else {
            current.add(messageId); true
        }
        val obj = JSONObject()
        current.forEach { obj.put(it, System.currentTimeMillis()) }
        prefs(context).edit().putString(key(conversationId), obj.toString()).apply()
        return nowPinned
    }

    fun isPinned(context: Context, conversationId: String, messageId: String): Boolean =
        messageId in load(context, conversationId)
}
