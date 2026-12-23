package com.example.shiina.settings

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * One configured MCP server endpoint: a stable id, a display name, its base URL
 * and whether it is currently enabled.
 */
data class McpServer(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true,
)

/**
 * Persisted MCP servers in SharedPreferences, following the same pattern as
 * ProviderStore / MemoryStore: a small JSON document under one key, written
 * with apply(). The pure JSON codec and label helpers live on this object so
 * the JVM tests can exercise them without Android (top-level `toJson` /
 * `fromJson` / `countLabel` names are already taken by MemoryStore).
 */
object McpServers {
    private const val PREFS = "shiina_mcp"
    private const val KEY_SERVERS = "servers_json"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): List<McpServer> =
        fromJson(prefs(context).getString(KEY_SERVERS, null))

    /**
     * Adds a server with a fresh UUID. Blank names or URLs are ignored: the
     * returned server is still well formed but is not written, so it never
     * shows up in [load] or [count].
     */
    fun add(context: Context, name: String, url: String): McpServer? {
        if (name.isBlank() || url.isBlank()) return null
        val server = McpServer(
            id = UUID.randomUUID().toString(),
            name = name.trim(),
            url = url.trim(),
        )
        persist(context, load(context) + server)
        return server
    }

    /** Drops the server with this id, if any, and persists the shorter list. */
    fun remove(context: Context, id: String) {
        if (id.isBlank()) return
        persist(context, load(context).filterNot { it.id == id })
    }

    /** Flips the enabled flag for the server with this id, if any. */
    fun setEnabled(context: Context, id: String, enabled: Boolean) {
        if (id.isBlank()) return
        persist(context, load(context).map { if (it.id == id) it.copy(enabled = enabled) else it })
    }

    /**
     * Checklist #76: empties the legacy list once its servers have been
     * migrated into `McpServerStore` (see `McpServerStore.migrateFromLegacy`).
     * The persisted key is kept (written as an empty array) so no new
     * persistence format is introduced.
     */
    fun clear(context: Context) {
        persist(context, emptyList())
    }

    /**
     * Checklist #76: the one count every home row shows — the union of the
     * legacy list and the full editor's store by id, so a server migrated
     * into McpServerStore (legacy not yet cleared) counts once, and a
     * not-yet-migrated legacy server still counts. After migration the
     * legacy list is empty and this equals the McpServerStore size.
     */
    fun count(context: Context): Int {
        val legacyIds = load(context).map { it.id }.toSet()
        if (legacyIds.isEmpty()) {
            return runCatching { com.example.shiina.mcpbridge.McpServerStore.load(context).size }
                .getOrDefault(0)
        }
        val storeIds = runCatching { com.example.shiina.mcpbridge.McpServerStore.load(context).map { it.id } }
            .getOrDefault(emptyList()).toSet()
        return (legacyIds + storeIds).size
    }

    private fun persist(context: Context, servers: List<McpServer>) {
        prefs(context).edit().putString(KEY_SERVERS, toJson(servers)).apply()
    }

    // ---- Pure helpers (no Android, covered by JVM tests) ----

    /** Serializes [servers] into the single JSON document persisted by [McpServers]. */
    fun toJson(servers: List<McpServer>): String {
        val arr = JSONArray()
        servers.forEach { s ->
            arr.put(
                JSONObject()
                    .put("id", s.id)
                    .put("name", s.name)
                    .put("url", s.url)
                    .put("enabled", s.enabled)
            )
        }
        return arr.toString()
    }

    /**
     * Parses the persisted JSON document. Defensive by design: null/blank/
     * garbage input and malformed entries are skipped, and this never throws.
     */
    fun fromJson(raw: String?): List<McpServer> = runCatching {
        if (raw.isNullOrBlank()) return emptyList()
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val server = runCatching {
                    val o = arr.getJSONObject(i)
                    val id = o.optString("id")
                    val name = o.optString("name")
                    val url = o.optString("url")
                    if (id.isBlank() || name.isBlank() || url.isBlank()) return@runCatching null
                    McpServer(
                        id = id,
                        name = name,
                        url = url,
                        enabled = o.optBoolean("enabled", true),
                    )
                }.getOrNull()
                if (server != null) add(server)
            }
        }
    }.getOrDefault(emptyList())

    /** "0 servers" / "1 server" / "N servers" — the Settings home label. */
    fun countLabel(n: Int): String = when {
        n <= 0 -> "0 servers"
        n == 1 -> "1 server"
        else -> "$n servers"
    }

    /** Pure URL check: only http and https endpoints are accepted. */
    fun validUrl(url: String): Boolean {
        val value = url.trim()
        return (value.startsWith("http://", ignoreCase = true) && value.length > "http://".length) ||
            (value.startsWith("https://", ignoreCase = true) && value.length > "https://".length)
    }
}
