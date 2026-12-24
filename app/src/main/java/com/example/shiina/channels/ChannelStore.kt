package com.example.shiina.channels

import android.content.Context
import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.settings.DEFAULT_KEY_ALIAS
import com.example.shiina.settings.KeyCipher
import com.example.shiina.settings.KeystoreKeyCipher
import org.json.JSONObject
import java.io.File

/**
 * Messaging-channel configuration (P194–P199), persisted in
 * `filesDir/channels/channels.json` as plain [org.json].
 *
 * Secrets: bot tokens / secret keys are NEVER written in plaintext. They are
 * sealed with the existing [KeystoreKeyCipher] under [DEFAULT_KEY_ALIAS] via
 * [SecretEnvelope] and stored only as `tokenSealed` — the exact
 * `apiKeySealed` pattern from `voice/VoicePrefs` and `settings/ProviderStore`.
 * Slack's Socket Mode app token (xapp-…) has its own sealed slot,
 * `appTokenSealed`, exposed in memory as [ChannelConfig.appToken].
 * A token that cannot be encrypted skips the write (field stays empty)
 * rather than falling back to cleartext.
 *
 * Agreement with `settings/SettingsPrefs.channels()` (wave-1 A26): that store
 * owns the catalogue (`SHIINA_CHANNELS`: telegram/discord/slack/wechat) and
 * the `connected`/`account` summary rows. This store does not fork it — it
 * keeps the per-channel editor state (sealed token, owner chat, probe
 * results) and mirrors its derived state back through
 * `SettingsPrefs.setChannelConnection` whenever an editor change is saved.
 * This package stores config only and can never claim a live gateway:
 * `connected` is always written `false` (a probe/send acceptance is not a
 * gateway connection, so nothing here manufactures `channelsSummary`
 * "N connected"), `account` = the owner-chat id when one is set, matching
 * `ChannelConnection(id, label, connected, account)` exactly; [label]
 * always comes from `knownChannelLabel(id)`.
 *
 * Owner capability mapping (`core/cap/channel/ChannelOwnerCapability.kt`):
 * the core port is `ChannelOwnerPort { channels(): List<String>; send(text,
 * channel: String?) }` — channel ids are the short ids ("telegram",
 * "discord", "slack", "wechat"), the first bound channel is the default
 * target, and an unbound named channel reports unavailable. The persisted
 * model mirrors that: [ChannelConfig.id] is the port's channel id,
 * [ChannelConfig.ownerChatId] is the bound owner chat the port would deliver
 * to (Telegram `ownerChatId`, Discord DM `channelId`, Slack `channelId`,
 * WeChat `ownerId`/`peerId`), and [ChannelConfig.connectEnabled] is the
 * "bound" flag — only bound channels appear in `channels()` and only they
 * may be probed/sent to from this UI.
 */
object ChannelStore {

    private fun file(context: Context): File {
        val dir = File(context.filesDir, "channels")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "channels.json")
    }

    private fun cipher(): KeyCipher = KeystoreKeyCipher(DEFAULT_KEY_ALIAS)

    private fun seal(value: String): String? {
        if (value.isBlank()) return ""
        // IMP-155: null on failure — writeAll aborts instead of wiping
        // stored tokens to "" on a transient keystore error.
        return runCatching { SecretEnvelope.sealText(cipher(), value) }.getOrNull()
    }

    /**
     * IMP-155 pure half of the fail-closed write: seals every row, and
     * returns null (abort — the existing channels.json is left byte-for-
     * byte intact) the moment any token cannot be sealed. Sealing happens
     * entirely BEFORE the file is opened, so a keystore failure mid-save
     * can never truncate, empty or partially rewrite the stored file —
     * unlike the old write-then-hope order, which overwrote channels.json
     * with ""-sealed tokens on a transient failure. Unit-tested on the JVM
     * by injecting a failing [sealer].
     */
    internal fun sealedRowsOrNull(
        configs: List<ChannelConfig>,
        sealer: (String) -> String?,
    ): List<org.json.JSONObject>? {
        val rows = mutableListOf<org.json.JSONObject>()
        for (c in configs) {
            val tokenSealed = sealer(c.token) ?: return null
            val appTokenSealed = sealer(c.appToken) ?: return null
            rows += JSONObject()
                .put("id", c.id)
                .put("label", c.label)
                .put("tokenSealed", tokenSealed)
                .put("appTokenSealed", appTokenSealed)
                .put("ownerChatId", c.ownerChatId)
                .put("connectEnabled", c.connectEnabled)
                .put("lastProbeAtMs", c.lastProbeAtMs)
                .put("lastProbeResult", c.lastProbeResult)
                .put("lastSendAtMs", c.lastSendAtMs)
                .put("lastSendResult", c.lastSendResult)
        }
        return rows
    }

    private fun open(raw: String): String {
        if (raw.isBlank()) return ""
        return runCatching { SecretEnvelope.openText(cipher(), raw) }.getOrNull().orEmpty()
    }

    /** IMP-155 strict open: null on failure (blank input stays ""), so
     *  [save] can abort instead of re-sealing a secret that [open]
     *  silently blanked during a transient keystore error. */
    private fun openOrNull(raw: String): String? {
        if (raw.isBlank()) return ""
        return runCatching { SecretEnvelope.openText(cipher(), raw) }.getOrNull()
    }

    /** IMP-155: true only when every stored sealed token opens cleanly. */
    private fun canOpenAll(context: Context): Boolean {
        val f = file(context)
        if (!f.exists()) return true
        return runCatching {
            val arr = JSONObject(f.readText()).optJSONArray("channels") ?: return true
            (0 until arr.length()).all { i ->
                val o = arr.optJSONObject(i) ?: return@all false
                openOrNull(o.optString("tokenSealed")) != null &&
                    openOrNull(o.optString("appTokenSealed")) != null
            }
        }.getOrDefault(false)
    }

    /** Every known channel merged with its stored editor config (defaults when absent). */
    fun loadAll(context: Context): List<ChannelConfig> {
        val stored = loadStored(context)
        return ChannelCatalog.all.map { def ->
            val saved = stored[def.id]
            if (saved == null) def else def.copy(
                token = saved.token,
                // WeChat's QR token is sealed in WechatRuntimeState, never here; a QR-bound
                // account still counts as having credentials for status purposes.
                hasToken = saved.token.isNotBlank() || wechatBound(context, def.id),
                appToken = saved.appToken,
                ownerChatId = saved.ownerChatId,
                connectEnabled = saved.connectEnabled,
                lastProbeAtMs = saved.lastProbeAtMs,
                lastProbeResult = saved.lastProbeResult,
                lastSendAtMs = saved.lastSendAtMs,
                lastSendResult = saved.lastSendResult,
            )
        }
    }

    fun load(context: Context, id: String): ChannelConfig? = loadAll(context).firstOrNull { it.id == id }

    private fun wechatBound(context: Context, id: String): Boolean =
        id == ChannelCatalog.WECHAT &&
            runCatching { ShiinaChannels.wechat(context).runtimeState.account() != null }.getOrDefault(false)

    fun save(context: Context, config: ChannelConfig) {
        // IMP-155: refuse the save when a stored token cannot be opened —
        // loadStored blanks it and re-sealing "" would wipe it for good.
        if (!canOpenAll(context)) return
        val stored = loadStored(context).toMutableMap()
        stored[config.id] = config
        // IMP-155: mirror only on a landed write — a seal failure aborts
        // writeAll with channels.json intact, and mirroring an unsaved
        // config would claim an owner binding the file does not hold.
        if (writeAll(context, stored.values.toList())) {
            mirrorToSettingsPrefs(context, config)
        }
    }

    private fun loadStored(context: Context): Map<String, ChannelConfig> = runCatching {
        val f = file(context)
        if (!f.exists()) return emptyMap()
        val root = JSONObject(f.readText())
        val arr = root.optJSONArray("channels") ?: return emptyMap()
        buildMap {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id").trim()
                if (id.isEmpty()) continue
                val def = ChannelCatalog.byId(id) ?: continue
                val token = open(o.optString("tokenSealed"))
                put(
                    id,
                    def.copy(
                        token = token,
                        hasToken = token.isNotBlank(),
                        appToken = open(o.optString("appTokenSealed")),
                        ownerChatId = o.optString("ownerChatId"),
                        connectEnabled = o.optBoolean("connectEnabled", false),
                        lastProbeAtMs = o.optLong("lastProbeAtMs", 0L),
                        lastProbeResult = o.optString("lastProbeResult"),
                        lastSendAtMs = o.optLong("lastSendAtMs", 0L),
                        lastSendResult = o.optString("lastSendResult"),
                    ),
                )
            }
        }
    }.getOrDefault(emptyMap())

    private fun writeAll(context: Context, configs: List<ChannelConfig>): Boolean {
        // IMP-155 fail-closed: seal EVERY row before touching the file.
        // Any seal failure aborts the whole write — channels.json keeps its
        // previous contents instead of being overwritten with empty tokens.
        // True only when the atomic write landed, so [save] mirrors derived
        // state only for a config the file actually holds.
        val sealedRows = sealedRowsOrNull(configs) { seal(it) } ?: return false
        return runCatching {
            val arr = org.json.JSONArray()
            sealedRows.forEach { arr.put(it) }
            // IMP-155: atomic write (tmp + rename) — a crash mid-writeText
            // would truncate channels.json to unparseable JSON.
            AtomicFiles.write(file(context), JSONObject().put("channels", arr).toString(), durable = false,
                move = AtomicFiles.Move.AtomicThenRename, fallback = AtomicFiles.Fallback.None)
            true
        }.getOrDefault(false)
    }

    /**
     * Derived-state mirror into SettingsPrefs (see class doc): `connected`
     * is true ONLY when a real gateway runtime reports it (the P199
     * runtime mirrors its live session state here via
     * `ChannelLinkRuntime.mirrorSettingsPrefs` — this editor never writes
     * true on its own; a probe/send acceptance is not a live connection).
     * `account` carries the owner-chat id so the Settings home row can name
     * the binding the gateway delivers to.
     */
    private fun mirrorToSettingsPrefs(context: Context, config: ChannelConfig) {
        runCatching {
            val live = com.example.shiina.settings.SettingsPrefs.channels(context)
                .firstOrNull { it.id == config.id }?.connected == true
            com.example.shiina.settings.SettingsPrefs.setChannelConnection(
                context,
                config.id,
                live,
                config.ownerChatId.takeIf { it.isNotBlank() },
            )
        }
    }
}

/**
 * One channel's persisted editor state. [token] is plaintext only in memory;
 * on disk it exists solely as `tokenSealed`. [ownerChatId] mirrors
 * `ChannelOwnerPort`'s bound-owner-chat semantics (see [ChannelStore] doc).
 */
data class ChannelConfig(
    val id: String,
    val label: String,
    val token: String = "",
    val hasToken: Boolean = false,
    /** Slack Socket Mode app token (xapp-…); plaintext only in memory, sealed as `appTokenSealed` on disk. Empty for other channels. */
    val appToken: String = "",
    val ownerChatId: String = "",
    val connectEnabled: Boolean = false,
    val lastProbeAtMs: Long = 0L,
    val lastProbeResult: String = "",
    val lastSendAtMs: Long = 0L,
    val lastSendResult: String = "",
) {
    /** Honest status derived from persisted config only — never from a probe claim. */
    val statusLine: String
        get() = when {
            token.isBlank() && !hasToken -> "No token saved"
            !connectEnabled -> "Token saved · connect is off"
            ownerChatId.isBlank() -> "Token saved · connect on · no owner chat"
            else -> "Token saved · connect on · owner chat set"
        }

    /**
     * P199: gateway line derived from the runtime (never from probe claims).
     * [state] is the live [ChannelConnectionState] name, or null when no
     * runtime runs in this process.
     */
    fun gatewayLine(state: String?): String = when (state) {
        null -> "No gateway running in this process"
        "Connected" -> "Gateway connected"
        "Connecting" -> "Gateway connecting…"
        "Off" -> "Gateway off (connect is on, waiting for bind)"
        "NeedsBinding" -> "Needs pairing before the gateway can run"
        else -> "Gateway: $state"
    }

    val probeLine: String
        get() = if (lastProbeAtMs > 0L && lastProbeResult.isNotBlank()) {
            "${formatTime(lastProbeAtMs)} · $lastProbeResult"
        } else {
            "Not tested yet"
        }

    val sendLine: String
        get() = if (lastSendAtMs > 0L && lastSendResult.isNotBlank()) {
            "${formatTime(lastSendAtMs)} · $lastSendResult"
        } else {
            "No test message sent yet"
        }

    companion object {
        private fun formatTime(ms: Long): String {
            val fmt = java.time.format.DateTimeFormatter.ofPattern("d MMM HH:mm", java.util.Locale.ENGLISH)
            return java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).format(fmt)
        }
    }
}

/** The four known channels and their vendor API facts, read from the core cap classes. */
object ChannelCatalog {

    const val TELEGRAM = "telegram"
    const val DISCORD = "discord"
    const val SLACK = "slack"
    const val WECHAT = "wechat"

    /** Same catalogue ids/labels as `settings.SHIINA_CHANNELS` via `knownChannelLabel`. */
    val all: List<ChannelConfig> = listOf(TELEGRAM, DISCORD, SLACK, WECHAT).map { id ->
        ChannelConfig(id = id, label = com.example.shiina.settings.knownChannelLabel(id))
    }

    fun byId(id: String): ChannelConfig? = all.firstOrNull { it.id == id }

    /** Default vendor API bases copied from the core cap classes (probes must hit the vendor's own API). */
    // TelegramApi DEFAULT_BASE_URL (private const in core) = https://api.telegram.org
    const val TELEGRAM_BASE = "https://api.telegram.org"
    // DiscordApi.DEFAULT_BASE_URL
    val DISCORD_BASE: String = com.example.shiina.core.cap.discord.DiscordApi.DEFAULT_BASE_URL
    // SlackApi.DEFAULT_BASE_URL
    val SLACK_BASE: String = com.example.shiina.core.cap.slack.SlackApi.DEFAULT_BASE_URL
    // WechatApi DEFAULT_BASE_URL (private const in core) = https://ilinkai.weixin.qq.com
    const val WECHAT_BASE = "https://ilinkai.weixin.qq.com"

    fun tokenHint(id: String): String = when (id) {
        TELEGRAM -> "BotFather bot token"
        DISCORD -> "Bot token (Authorization: Bot …)"
        SLACK -> "Bot token (xoxb-…) — Socket Mode app token (xapp-…) is entered separately below"
        WECHAT -> "ilink bot token from the QR link flow (WechatQrStatus.token)"
        else -> "Token"
    }

    fun ownerChatHint(id: String): String = when (id) {
        TELEGRAM -> "Owner chat id (numeric; Telegram ownerChatId)"
        DISCORD -> "DM channel id (Discord createDm channel)"
        SLACK -> "Channel/DM id to post to (Slack channelId)"
        WECHAT -> "Owner user id / peer id (ilink_user_id)"
        else -> "Owner chat id"
    }
}
