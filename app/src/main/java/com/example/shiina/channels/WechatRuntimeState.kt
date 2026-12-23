package com.example.shiina.channels

import android.content.Context
import com.example.shiina.BuildConfig
import com.example.shiina.core.cap.wechat.WechatAccount
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * P199 app-side: WeChat binding state. The QR-issued bot token is a secret:
 * sealed here (`tokenSealed`, SecretEnvelope) rather than in the editor
 * store, because the editor's `token` field is the user-pasted form value;
 * the proven QR account is authoritative once bound. Editor mirror writes
 * ownerChatId + connectEnabled only (token stays sealed here).
 *
 * File: `filesDir/channels/wechat-state.json` — account, poll cursor,
 * per-peer contextTokens (required to send; refreshed by every inbound
 * message; sealed at rest as `contextTokensSealed`, P236 — plaintext only
 * in memory, legacy plaintext values migrate on first load), and
 * per-message source images for quote resolution.
 */
class WechatRuntimeState(context: Context) {

    private val app = context.applicationContext
    private val file = File(File(app.filesDir, "channels"), "wechat-state.json")
    private val json = ShiinaJson.lenientKeysEncodeDefaults

    val journal = ChannelJournalStore(ChannelJournalStore.fileIn(app.filesDir, WechatChannelAdapter.ID))

    /** ilink channel version string the API sends in every request header/body. */
    val channelVersion: String = BuildConfig.VERSION_NAME

    @Serializable
    private data class Persisted(
        val account: WechatAccount? = null,
        val tokenSealed: String = "",
        val cursor: String = "",
        /** Sealed per-peer context tokens (P236); plaintext lives only in [contextTokens]. */
        val contextTokensSealed: Map<String, String> = emptyMap(),
        /** Legacy plaintext map from older builds; read once for migration, never written non-empty. */
        val contextTokens: Map<String, String> = emptyMap(),
        val sourceImagesByMessage: Map<String, List<String>> = emptyMap(),
    )

    @Volatile private var persisted: Persisted = load()

    /**
     * Per-peer context tokens in plaintext (memory only; this process is the
     * trust boundary). Loaded by opening [Persisted.contextTokensSealed];
     * unsealed legacy values are taken as-is once and rewritten sealed by
     * the next [persistLocked]. Guarded by [lock] for writes.
     */
    private val contextTokens: MutableMap<String, String> = mutableMapOf<String, String>().also { opened ->
        persisted.contextTokensSealed.forEach { (peer, sealed) ->
            val plain = if (com.example.shiina.core.secure.SecretEnvelope.isSealedText(sealed)) openSealed(sealed) else sealed
            if (plain.isNotBlank()) opened[peer] = plain
        }
        persisted.contextTokens.forEach { (peer, legacy) ->
            if (peer !in opened && legacy.isNotBlank()) opened[peer] = legacy
        }
        if (persisted.contextTokens.isNotEmpty()) {
            persisted = persisted.copy(contextTokens = emptyMap())
        }
    }
    private val lock = Any()

    fun account(): WechatAccount? {
        val stored = persisted.account ?: return null
        val token = openSealed(persisted.tokenSealed)
        if (token.isBlank()) return null
        return stored.copy(token = token)
    }

    fun enabled(): Boolean =
        ChannelStore.load(app, WechatChannelAdapter.ID)?.connectEnabled == true && account() != null

    fun cursor(): String = persisted.cursor

    fun saveCursor(next: String) = synchronized(lock) {
        if (next.isBlank() || persisted.cursor == next) return
        persisted = persisted.copy(cursor = next)
        persistLocked()
    }

    fun contextToken(peerId: String): String? = synchronized(lock) { contextTokens[peerId] }

    fun rememberContextToken(peerId: String, token: String?) = synchronized(lock) {
        if (token.isNullOrBlank()) return
        if (contextTokens[peerId] == token) return
        contextTokens[peerId] = token
        persistLocked()
    }

    fun sourceImages(messageId: String): List<String> =
        persisted.sourceImagesByMessage[messageId].orEmpty()

    fun rememberSourceImages(messageId: String, paths: List<String>) = synchronized(lock) {
        if (paths.isEmpty()) return
        persisted = persisted.copy(sourceImagesByMessage = persisted.sourceImagesByMessage + (messageId to paths))
        persistLocked()
    }

    fun saveAccount(account: WechatAccount) = synchronized(lock) {
        persisted = persisted.copy(
            account = account.copy(token = ""),
            tokenSealed = seal(account.token),
            cursor = "",
        )
        persistLocked()
    }

    fun setEnabled(enabled: Boolean) {
        val config = ChannelStore.load(app, WechatChannelAdapter.ID) ?: return
        ChannelStore.save(app, config.copy(connectEnabled = enabled))
    }

    fun clear() = synchronized(lock) {
        persisted = Persisted()
        contextTokens.clear()
        persistLocked()
        journal.dropAll()
    }

    /** Editor mirror (no token write — sealed QR token above is authoritative). */
    fun mirrorBinding(account: WechatAccount) {
        saveAccount(account)
        val config = ChannelStore.load(app, WechatChannelAdapter.ID) ?: return
        ChannelStore.save(
            app,
            config.copy(
                hasToken = account.token.isNotBlank(),
                ownerChatId = account.ownerId,
                connectEnabled = true,
            ),
        )
    }

    /** Private owner peer; threadId empty until a contextToken-bearing message arrives. */
    fun messagePeer(account: WechatAccount, contextToken: String?): ChannelPeer? {
        rememberContextToken(account.ownerId, contextToken)
        if (contextToken.isNullOrBlank() && contextToken(account.ownerId).isNullOrBlank()) return null
        return ChannelPeer(WechatChannelAdapter.ID, account.ownerId, "")
    }

    /** Owner delivery peer: only once a live contextToken exists to send with. */
    fun boundOwnerPeer(): ChannelPeer? {
        val account = account() ?: return null
        if (!enabled()) return null
        if (contextToken(account.ownerId).isNullOrBlank()) return null
        return ChannelPeer(WechatChannelAdapter.ID, account.ownerId, "")
    }

    fun accepts(peer: ChannelPeer): Boolean {
        val account = account() ?: return false
        return enabled() && peer.channelId == WechatChannelAdapter.ID && peer.peerId == account.ownerId
    }

    fun accepts(peer: ChannelPeer, account: WechatAccount): Boolean =
        enabled() && peer.channelId == WechatChannelAdapter.ID && peer.peerId == account.ownerId &&
            this.account() == account

    private fun seal(value: String): String =
        if (value.isBlank()) "" else runCatching {
            com.example.shiina.core.secure.SecretEnvelope.sealText(
                com.example.shiina.settings.KeystoreKeyCipher(com.example.shiina.settings.DEFAULT_KEY_ALIAS), value,
            )
        }.getOrDefault("")

    private fun openSealed(raw: String): String =
        if (raw.isBlank()) "" else runCatching {
            com.example.shiina.core.secure.SecretEnvelope.openText(
                com.example.shiina.settings.KeystoreKeyCipher(com.example.shiina.settings.DEFAULT_KEY_ALIAS), raw,
            )
        }.getOrNull().orEmpty()

    private fun load(): Persisted = runCatching {
        if (!file.isFile) Persisted()
        else json.decodeFromString(Persisted.serializer(), file.readText())
    }.getOrDefault(Persisted())

    /** Caller holds [lock] (or is in init). Context tokens are sealed here; the legacy field is always written empty. */
    private fun persistLocked() {
        val snapshot = persisted.copy(
            contextTokensSealed = contextTokens.mapValues { (_, plain) -> seal(plain) },
            contextTokens = emptyMap(),
        )
        // Keep the in-memory persisted in step so later copies stay sealed-side consistent.
        persisted = snapshot
        runCatching {
            file.parentFile?.mkdirs()
            AtomicFiles.write(file, json.encodeToString(Persisted.serializer(), snapshot), durable = true)
        }
    }
}
