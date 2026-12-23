package com.example.shiina.core.remote

import com.example.shiina.core.ShiinaJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * One AI that connected with a token.
 * [name] is the name it reported itself (the MCP handshake's clientInfo, the command line's
 * X-Shiina-Client, with the version dropped); empty when it reported none.
 * [kind] says which kind of token it used, which decides whether it can be removed on its own; [source] is
 * where the token it was given was copied from (connection instructions, request header, config, command line).
 */
data class TokenClientInfo(
    val id: String, val name: String, val via: RemoteTransport, val firstAt: Long, val lastAt: Long,
    val kind: TokenKind = TokenKind.Own, val source: String? = null,
)

enum class TokenKind {
    /** Its own token: issued when connection instructions, the header, or a config was copied; one per AI, removed on its own. */
    Own,

    /** The access token everyone used to share; removing replaces it, so everyone using it disconnects too. */
    Shared,

    /** Over USB (the loopback token); unplugging ends it and it is not removed here. */
    Usb,
}

/**
 * The AIs that connected with a token (not the web AIs' OAuth grants), listed on the "use Shiina from
 * other AIs" page so each one can be removed on its own. Every time connection instructions, the header
 * value, an MCP config or a command-line token is copied, a fresh token is issued through [issue] (only its
 * digest is kept): whoever connects with it is one AI, and the first use records the name it reported and
 * the path it came in on — removing it revokes that token. A copied token nobody used expires after
 * [UNUSED_MS], so invisible tokens do not stay valid. Tokens that came in with the old shared token or over
 * USB are listed one line per name. Names are self-reported, only to recognize who is who, and never take
 * part in authentication. The last-used time is written every ten minutes; the list the UI sees is
 * refreshed on every change.
 */
class TokenClients(
    private val load: () -> String? = { null },
    private val save: (String) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
) {
    @Serializable private data class Entry(
        val name: String = "", val via: String? = null, val firstAt: Long? = null, val lastAt: Long? = null,
        val id: String = "", val kind: String = "", val source: String? = null, val hash: String? = null, val createdAt: Long = 0,
    )
    @Serializable private data class Stored(val clients: List<Entry> = emptyList())

    private val map = LinkedHashMap<String, Entry>()
    private var lastSaved = 0L
    private val mutable = MutableStateFlow<List<TokenClientInfo>>(emptyList())

    /** Ones that connected (issued but never used tokens are not listed), most recently used first. */
    val clients: StateFlow<List<TokenClientInfo>> = mutable.asStateFlow()

    init {
        runCatching { load()?.let { json.decodeFromString<Stored>(it) } }.getOrNull()?.clients?.forEach { e ->
            // An earlier version recorded the shared and USB entries by name only; fill in the id and kind.
            val kind = e.kind.ifEmpty { if (e.via == RemoteTransport.Usb.name) TokenKind.Usb.name else TokenKind.Shared.name }
            val id = e.id.ifEmpty { keyOf(kind, e.name) }
            map[id] = e.copy(id = id, kind = kind)
        }
        publish()
    }

    /** A fresh token that does not count yet: [issue] it when it is actually copied out. */
    fun newToken(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))

    /** Record a token that was copied out so it works from now on; [source] is where it was copied from. */
    @Synchronized fun issue(token: String, source: String) {
        val now = clock()
        prune(now)
        val id = "t" + newToken().take(12)
        map[id] = Entry(id = id, kind = TokenKind.Own.name, source = source, hash = hash(token), createdAt = now)
        persist(now)
    }

    /** Which AI this token belongs to (its id); null when it was not issued here, or was removed, or expired unused. */
    @Synchronized fun grantFor(token: String): String? {
        val now = clock()
        val h = hash(token)
        // Compare every entry, so finding one early does not shorten the work.
        var found: String? = null
        for (e in map.values) if (e.hash != null && RemoteAccess.same(e.hash, h) && !expired(e, now)) found = e.id
        return found
    }

    /** Record one use: a caller with its own token by [grant] (even before its name is known); the shared token and USB need a name. */
    @Synchronized fun seen(rawName: String?, via: RemoteTransport, grant: String? = null, usb: Boolean = false) {
        val name = normalize(rawName)
        val now = clock()
        val id = grant ?: if (name.isEmpty()) return else keyOf(if (usb) TokenKind.Usb.name else TokenKind.Shared.name, name)
        val old = map[id]
        if (grant != null && old == null) return
        val kind = old?.kind ?: if (usb) TokenKind.Usb.name else TokenKind.Shared.name
        val next = (old ?: Entry(id = id, kind = kind)).let {
            it.copy(name = name.ifEmpty { it.name }, via = via.name, firstAt = it.firstAt ?: now, lastAt = now)
        }
        map[id] = next
        // A first arrival, a new name or a new path is saved at once; a plain reuse every ten minutes.
        if (old?.lastAt == null || old.via != via.name || old.name != next.name || now - lastSaved > SAVE_EVERY_MS) persist(now) else publish()
    }

    /** Remove one: its token stops working at once. The shared token is replaced by the caller, then [clearShared]. */
    @Synchronized fun remove(id: String): Boolean {
        if (map.remove(id) == null) return false
        persist(clock()); return true
    }

    /** The shared access token was replaced: everyone who used it is disconnected and no longer listed. */
    @Synchronized fun clearShared() {
        if (map.entries.removeAll { it.value.kind == TokenKind.Shared.name }) persist(clock())
    }

    private fun expired(e: Entry, now: Long) = e.lastAt == null && now - e.createdAt > UNUSED_MS

    private fun prune(now: Long) {
        map.entries.removeAll { expired(it.value, now) }
        // Many copies and nobody used them: keep only the most recent ones.
        val unused = map.values.filter { it.hash != null && it.lastAt == null }.sortedBy { it.createdAt }
        unused.take((unused.size - MAX_UNUSED + 1).coerceAtLeast(0)).forEach { map.remove(it.id) }
    }

    private fun persist(now: Long) {
        lastSaved = now
        runCatching { save(json.encodeToString(Stored.serializer(), Stored(map.values.toList()))) }
        publish()
    }

    private fun publish() {
        mutable.value = map.values.filter { it.lastAt != null }.sortedByDescending { it.lastAt }.map {
            TokenClientInfo(it.id, it.name, runCatching { RemoteTransport.valueOf(it.via!!) }.getOrDefault(RemoteTransport.Network),
                it.firstAt ?: it.lastAt!!, it.lastAt!!, runCatching { TokenKind.valueOf(it.kind) }.getOrDefault(TokenKind.Shared), it.source)
        }
    }

    companion object {
        private val json = ShiinaJson.lenientKeys
        private const val SAVE_EVERY_MS = 10 * 60_000L

        /** How long a copied token nobody used stays valid. */
        const val UNUSED_MS = 7 * 24 * 60 * 60_000L
        private const val MAX_UNUSED = 50

        /** Where it was copied from: connection instructions, the header value, an MCP config, the command line. */
        const val FROM_MESSAGE = "message"
        const val FROM_HEADER = "header"
        const val FROM_CONFIG = "config"
        const val FROM_CLI = "cli"

        private fun keyOf(kind: String, name: String) = "${kind.lowercase()}:$name"

        private fun hash(token: String): String =
            Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8)))

        /** "claude-code/2.1" and "shiina-cli/0.1.62" lose their version; names are capped and empty when unreported. */
        fun normalize(raw: String?): String = raw?.trim()?.substringBefore('/')?.trim()?.take(64).orEmpty()
    }
}