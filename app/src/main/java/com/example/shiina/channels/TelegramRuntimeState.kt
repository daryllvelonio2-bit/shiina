package com.example.shiina.channels

import android.content.Context
import com.example.shiina.core.cap.telegram.TelegramAccount
import com.example.shiina.core.cap.telegram.TelegramApi
import com.example.shiina.core.cap.telegram.TelegramBotInfo
import com.example.shiina.core.cap.telegram.TelegramUpdate
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.core.ShiinaJson
import com.example.shiina.settings.DEFAULT_KEY_ALIAS
import com.example.shiina.settings.KeystoreKeyCipher
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * P199 app-side: Telegram binding state over [ChannelStore] (the editor
 * store stays the single config owner; tokens sealed there). This layer
 * adds only what the editor cannot hold: the paired [TelegramAccount]
 * identity (bot id/username, owner user/chat — from pairing, never from
 * the editor text fields alone), poll offset, buffered album updates,
 * and the message peer(thread) naming.
 *
 * File: `filesDir/channels/telegram-state.json` (account token NOT stored
 * here — read back from ChannelStore's sealed token each time; if the
 * editor clears the token, the account stops being usable).
 */
class TelegramRuntimeState(context: Context) {

    private val app = context.applicationContext
    private val file = File(File(app.filesDir, "channels"), "telegram-state.json")
    private val json = ShiinaJson.lenientKeysEncodeDefaults

    val journal = ChannelJournalStore(ChannelJournalStore.fileIn(app.filesDir, TelegramChannelAdapter.ID))
    val groups = ChannelGroups(
        File(File(app.filesDir, "channels"), "telegram-groups.json"),
        ownerId = { account()?.ownerUserId?.toString() },
    )

    @kotlinx.serialization.Serializable
    private data class Persisted(
        val account: TelegramAccount? = null,
        val offset: Long = 0L,
        val bufferedAlbums: List<TelegramUpdate> = emptyList(),
    )

    @Volatile private var persisted: Persisted = load()
    private val lock = Any()

    fun account(): TelegramAccount? {
        val stored = persisted.account ?: return null
        val config = ChannelStore.load(app, TelegramChannelAdapter.ID) ?: return null
        val token = TelegramApi.sanitizeToken(config.token)
        if (!TelegramApi.isValidTokenFormat(token)) return null
        return stored.copy(botToken = token)
    }

    fun enabled(): Boolean =
        ChannelStore.load(app, TelegramChannelAdapter.ID)?.connectEnabled == true && account() != null

    fun offset(): Long = persisted.offset

    fun bufferedAlbums(): List<TelegramUpdate> = persisted.bufferedAlbums

    fun saveAccount(account: TelegramAccount, initialOffset: Long) = synchronized(lock) {
        // Token is sealed in ChannelStore only; never persist it here (class doc).
        persisted = persisted.copy(account = account.copy(botToken = ""), offset = initialOffset, bufferedAlbums = emptyList())
        persistLocked()
    }

    init {
        // Sanitize state files written before the strip above: drop any plaintext token and rewrite.
        val stored = persisted.account
        if (stored != null && stored.botToken.isNotBlank()) {
            persisted = persisted.copy(account = stored.copy(botToken = ""))
            synchronized(lock) { persistLocked() }
        }
    }

    fun savePoll(nextOffset: Long, deferred: List<TelegramUpdate>) = synchronized(lock) {
        persisted = persisted.copy(offset = nextOffset, bufferedAlbums = deferred)
        persistLocked()
    }

    fun clear() = synchronized(lock) {
        persisted = Persisted()
        persistLocked()
        journalDropAll()
    }

    private fun journalDropAll() {
        // Journal messages belong to the old binding; dropping them (memory
        // + disk) is the honest unbind — deleting the file alone would
        // resurrect them from the in-memory journal on the next persist.
        journal.dropAll()
    }

    /** Private owner thread: threadId is the owner chat id (delivery target), peerId the owner user. */
    fun messagePeer(account: TelegramAccount): ChannelPeer =
        ChannelPeer(TelegramChannelAdapter.ID, account.ownerUserId.toString(), account.ownerChatId.toString())

    fun accepts(peer: ChannelPeer): Boolean = accepts(peer, account())

    fun accepts(peer: ChannelPeer, account: TelegramAccount?): Boolean {
        if (account == null || !enabled()) return false
        if (peer.channelId != TelegramChannelAdapter.ID) return false
        return if (peer.group != null) groups.accepts(peer)
        else peer.peerId == account.ownerUserId.toString() && peer.threadId == account.ownerChatId.toString()
    }

    /** Pairing target written back into the editor store (owner chat + enabled). */
    fun mirrorBinding(account: TelegramAccount, initialOffset: Long) {
        saveAccount(account, initialOffset)
        val config = ChannelStore.load(app, TelegramChannelAdapter.ID) ?: return
        ChannelStore.save(
            app,
            config.copy(
                token = account.botToken,
                hasToken = account.botToken.isNotBlank(),
                ownerChatId = account.ownerChatId.toString(),
                connectEnabled = true,
            ),
        )
    }

    private fun load(): Persisted = runCatching {
        if (!file.isFile) Persisted()
        else json.decodeFromString(Persisted.serializer(), file.readText())
    }.getOrDefault(Persisted())

    private fun persistLocked() {
        runCatching {
            file.parentFile?.mkdirs()
            AtomicFiles.write(file, json.encodeToString(Persisted.serializer(), persisted), durable = true)
        }
    }

    companion object {
        /** Sealed-token helpers shared with the pairing flow (no plaintext at rest). */
        fun sealToken(token: String): String =
            runCatching { SecretEnvelope.sealText(KeystoreKeyCipher(DEFAULT_KEY_ALIAS), token) }.getOrDefault("")
    }
}
