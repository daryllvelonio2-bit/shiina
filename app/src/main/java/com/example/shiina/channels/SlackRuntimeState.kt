package com.example.shiina.channels

import android.content.Context
import com.example.shiina.core.cap.slack.SlackApi
import com.example.shiina.core.cap.slack.slackTsAfter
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
 * P199 app-side Slack bound account. Bot token lives sealed in
 * [ChannelStore] (editor); the Socket Mode app token (xapp-) is sealed in
 * this file as `appTokenSealed` (same SecretEnvelope pattern) — never
 * plaintext at rest.
 */
@Serializable
data class SlackAccount(
    val botToken: String = "",
    val appToken: String = "",
    val botUserId: String,
    val botName: String = "",
    val teamId: String = "",
    val teamName: String = "",
    val ownerUserId: String,
    val dmChannelId: String,
    val enabled: Boolean = true,
)

/**
 * P199 app-side: Slack binding state. File:
 * `filesDir/channels/slack-state.json`; staging file for socket events:
 * `slack-staged.json` (events journaled before ack — Shiina staging).
 */
class SlackRuntimeState(context: Context) {

    private val app = context.applicationContext
    private val file = File(File(app.filesDir, "channels"), "slack-state.json")
    private val json = ShiinaJson.lenientKeysEncodeDefaults

    val journal = ChannelJournalStore(ChannelJournalStore.fileIn(app.filesDir, SlackChannelAdapter.ID))
    val groups = ChannelGroups(
        File(File(app.filesDir, "channels"), "slack-groups.json"),
        ownerId = { current()?.ownerUserId },
    )

    @Serializable
    private data class Persisted(
        val account: SlackAccount? = null,
        val appTokenSealed: String = "",
        val catchUpCursor: String? = null,
        val lastThreadByThread: Map<String, String> = emptyMap(),
    )

    /** One staged socket event not yet drained into the journal (files + ask captured at stage time). */
    @Serializable
    data class Staged(
        val eventId: String, val channelId: String, val channelType: String, val userId: String,
        val teamId: String, val text: String, val ts: String, val threadTs: String? = null,
        val files: List<com.example.shiina.core.cap.slack.SlackFile> = emptyList(),
        val askId: String? = null,
    )

    @Volatile private var persisted: Persisted = load()
    private val lock = Any()

    fun current(): SlackAccount? {
        val stored = persisted.account ?: return null
        val config = ChannelStore.load(app, SlackChannelAdapter.ID) ?: return null
        val botToken = SlackApi.sanitizeToken(config.token)
        if (botToken.isBlank()) return null
        // Paired app token wins; fall back to the editor-entered one (ChannelStore.appTokenSealed).
        val appToken = openSealed(persisted.appTokenSealed).ifBlank { config.appToken }
        return stored.copy(botToken = botToken, appToken = appToken, enabled = config.connectEnabled)
    }

    fun enabled(): Boolean = current()?.enabled == true

    fun catchUpCursor(): String? = persisted.catchUpCursor

    fun saveCatchUpCursor(ts: String?) = synchronized(lock) {
        if (persisted.catchUpCursor == ts) return
        persisted = persisted.copy(catchUpCursor = ts)
        persistLocked()
    }

    fun lastThread(peer: ChannelPeer): String? = persisted.lastThreadByThread[peer.threadId]

    fun rememberThread(peer: ChannelPeer, threadTs: String) = synchronized(lock) {
        if (persisted.lastThreadByThread[peer.threadId] == threadTs) return
        persisted = persisted.copy(lastThreadByThread = persisted.lastThreadByThread + (peer.threadId to threadTs))
        persistLocked()
    }

    fun saveAccount(account: SlackAccount) = synchronized(lock) {
        // Bot token lives sealed in ChannelStore; app token sealed below. Neither persisted in the account record.
        // IMP-155 fail-closed: seal first, before mutating state — on a
        // keystore failure neither the account record nor the previously
        // sealed app token is touched (no "" wipe, no persist).
        val appTokenSealed = seal(account.appToken) ?: return@synchronized
        persisted = persisted.copy(account = account.copy(appToken = "", botToken = ""), appTokenSealed = appTokenSealed)
        persistLocked()
    }

    init {
        // Sanitize state files written before the strip above: drop any plaintext tokens and rewrite.
        val stored = persisted.account
        if (stored != null && (stored.botToken.isNotBlank() || stored.appToken.isNotBlank())) {
            persisted = persisted.copy(account = stored.copy(botToken = "", appToken = ""))
            synchronized(lock) { persistLocked() }
        }
    }

    fun setEnabled(enabled: Boolean) {
        val config = ChannelStore.load(app, SlackChannelAdapter.ID) ?: return
        ChannelStore.save(app, config.copy(connectEnabled = enabled))
    }

    fun clear() = synchronized(lock) {
        persisted = Persisted()
        persistLocked()
        journal.dropAll()
        runCatching { stagedFile().delete() }
    }

    /** Editor mirror: bot token sealed in ChannelStore, owner DM id recorded. */
    fun mirrorBinding(account: SlackAccount) {
        saveAccount(account)
        val config = ChannelStore.load(app, SlackChannelAdapter.ID) ?: return
        ChannelStore.save(
            app,
            config.copy(
                token = account.botToken,
                hasToken = account.botToken.isNotBlank(),
                // IMP-155: copy the Socket Mode app token into the editor
                // slot too. `current()` falls back to
                // ChannelStore.appToken when the paired sealed slot is
                // blank, so a mirror that dropped it here silently lost
                // socket mode for editor-only bindings.
                appToken = account.appToken,
                ownerChatId = account.dmChannelId,
                connectEnabled = true,
            ),
        )
    }

    fun ownerPeer(): ChannelPeer? = current()?.let {
        ChannelPeer(SlackChannelAdapter.ID, it.ownerUserId, it.dmChannelId)
    }

    fun accepts(peer: ChannelPeer): Boolean {
        val account = current() ?: return false
        if (!account.enabled || peer.channelId != SlackChannelAdapter.ID) return false
        return if (peer.group != null) groups.accepts(peer)
        else peer.peerId == account.ownerUserId && peer.threadId == account.dmChannelId
    }

    // ------------------------------------------------------------- staging

    private fun stagedFile(): File = File(file.parentFile, "slack-staged.json")

    @Synchronized
    fun stage(staged: Staged) {
        val list = stagedAll().filterNot { it.eventId == staged.eventId } + staged
        writeStaged(list)
        // Shiina store.stage parity: a staged top-level DM advances the DM
        // catch-up cursor now, so reconnect catch-up starts after it instead
        // of replaying the whole DM history since pairing on every restart.
        // (DM peer ⟺ channelType "im"; threaded replies don't move the cursor
        // because historyAfter only returns top-level messages.)
        val ts = staged.ts
        if (staged.channelType == "im" && ts.isNotBlank() &&
            (staged.threadTs == null || staged.threadTs == ts)
        ) {
            val cursor = persisted.catchUpCursor
            if (cursor == null || slackTsAfter(ts, cursor)) {
                synchronized(lock) {
                    persisted = persisted.copy(catchUpCursor = ts)
                    persistLocked()
                }
            }
        }
    }

    @Synchronized
    fun stagedAll(): List<Staged> = runCatching {
        val f = stagedFile()
        if (!f.isFile) emptyList()
        else json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(Staged.serializer()), f.readText())
    }.getOrDefault(emptyList())

    /** The Input ask captured when [eventId] was staged (null = none then). */
    @Synchronized
    fun stagedAskId(eventId: String): String? = stagedAll().firstOrNull { it.eventId == eventId }?.askId

    @Synchronized
    fun discardStaged(eventId: String) {
        writeStaged(stagedAll().filterNot { it.eventId == eventId })
    }

    private fun writeStaged(list: List<Staged>) {
        runCatching {
            stagedFile().parentFile?.mkdirs()
            AtomicFiles.write(
                stagedFile(),
                json.encodeToString(kotlinx.serialization.builtins.ListSerializer(Staged.serializer()), list),
                durable = true,
            )
        }
    }

    // --------------------------------------------------------------- persist

    // IMP-155: null on failure — saveAccount aborts instead of wiping the
    // stored paired app token to "" on a transient keystore error (the
    // same fail-closed rule as ChannelStore.seal).
    private fun seal(value: String): String? =
        if (value.isBlank()) "" else runCatching {
            SecretEnvelope.sealText(KeystoreKeyCipher(DEFAULT_KEY_ALIAS), value)
        }.getOrNull()

    private fun openSealed(raw: String): String =
        if (raw.isBlank()) "" else runCatching {
            SecretEnvelope.openText(KeystoreKeyCipher(DEFAULT_KEY_ALIAS), raw)
        }.getOrNull().orEmpty()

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
}
