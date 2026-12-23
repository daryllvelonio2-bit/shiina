package com.example.shiina.channels

import android.content.Context
import com.example.shiina.core.cap.discord.DiscordApi
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * P199 app-side Discord bound account (the app-side mirror of core's
 * DiscordApi identity types). Token itself lives sealed in [ChannelStore];
 * this record holds only ids/names + catch-up cursors.
 */
@Serializable
data class DiscordAccount(
    val botToken: String = "",
    val botUserId: String,
    val botUsername: String = "",
    val botDisplayName: String = "",
    val applicationId: String = "",
    val ownerUserId: String,
    val ownerUsername: String = "",
    val dmChannelId: String,
    val enabled: Boolean = true,
)

/**
 * P199 app-side: Discord binding state over [ChannelStore].
 * File: `filesDir/channels/discord-state.json` (no token — sealed in the
 * editor store; editor clearing the token unbinds usable sends).
 * Catch-up cursor = last DM message id seen (snowflake string).
 */
class DiscordRuntimeState(context: Context) {

    private val app = context.applicationContext
    private val file = File(File(app.filesDir, "channels"), "discord-state.json")
    private val json = ShiinaJson.lenientKeysEncodeDefaults

    val journal = ChannelJournalStore(ChannelJournalStore.fileIn(app.filesDir, DiscordChannelAdapter.ID))
    val groups = ChannelGroups(
        File(File(app.filesDir, "channels"), "discord-groups.json"),
        ownerId = { current()?.ownerUserId },
    )

    @Serializable
    private data class Persisted(
        val account: DiscordAccount? = null,
        val catchUpCursor: String? = null,
        val lastSourceByThread: Map<String, String> = emptyMap(),
    )

    @Volatile private var persisted: Persisted = load()
    private val lock = Any()

    fun current(): DiscordAccount? {
        val stored = persisted.account ?: return null
        val config = ChannelStore.load(app, DiscordChannelAdapter.ID) ?: return null
        val token = DiscordApi.sanitizeToken(config.token)
        if (token.isBlank()) return null
        return stored.copy(botToken = token, enabled = config.connectEnabled)
    }

    fun enabled(): Boolean = current()?.enabled == true

    fun catchUpCursor(): String? = persisted.catchUpCursor

    fun saveCatchUpCursor(id: String?) = synchronized(lock) {
        if (id.isNullOrBlank() || persisted.catchUpCursor == id) return
        // Monotonic only (Shiina latestMessageId): a replayed older DM never walks the cursor back.
        val cursor = persisted.catchUpCursor
        if (cursor != null && MESSAGE_ORDER.compare(id, cursor) <= 0) return
        persisted = persisted.copy(catchUpCursor = id)
        persistLocked()
    }

    fun lastSource(peer: ChannelPeer): String? = persisted.lastSourceByThread[peer.threadId]

    fun rememberSource(peer: ChannelPeer, messageId: String) = synchronized(lock) {
        if (persisted.lastSourceByThread[peer.threadId] == messageId) return
        persisted = persisted.copy(lastSourceByThread = persisted.lastSourceByThread + (peer.threadId to messageId))
        persistLocked()
    }

    fun saveAccount(account: DiscordAccount) = synchronized(lock) {
        // Token is sealed in ChannelStore only (see class doc); never persist it here.
        persisted = persisted.copy(account = account.copy(botToken = ""))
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

    fun setEnabled(enabled: Boolean) {
        val config = ChannelStore.load(app, DiscordChannelAdapter.ID) ?: return
        ChannelStore.save(app, config.copy(connectEnabled = enabled))
    }

    fun clear() = synchronized(lock) {
        persisted = Persisted()
        persistLocked()
        journal.dropAll()
    }

    /** Writes the pairing result into the editor store (token sealed there). */
    fun mirrorBinding(account: DiscordAccount) {
        saveAccount(account)
        val config = ChannelStore.load(app, DiscordChannelAdapter.ID) ?: return
        ChannelStore.save(
            app,
            config.copy(
                token = account.botToken,
                hasToken = account.botToken.isNotBlank(),
                ownerChatId = account.dmChannelId,
                connectEnabled = true,
            ),
        )
    }

    fun ownerPeer(): ChannelPeer? = current()?.let {
        ChannelPeer(DiscordChannelAdapter.ID, it.ownerUserId, it.dmChannelId)
    }

    fun isOwner(userId: String, channelId: String): Boolean {
        val account = current() ?: return false
        return userId == account.ownerUserId && channelId == account.dmChannelId
    }

    fun accepts(peer: ChannelPeer): Boolean {
        val account = current() ?: return false
        if (!account.enabled || peer.channelId != DiscordChannelAdapter.ID) return false
        return if (peer.group != null) groups.accepts(peer) else isOwner(peer.peerId, peer.threadId)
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
        /** Snowflake order: numeric strings by length, then lexicographically (Shiina MESSAGE_ORDER). */
        private val MESSAGE_ORDER: Comparator<String> = compareBy<String>({ it.length }, { it })
    }
}
