package com.example.shiina.channels

import android.content.Context
import com.example.shiina.core.secure.SecretEnvelope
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

    private fun seal(value: String): String {
        if (value.isBlank()) return ""
        return runCatching { SecretEnvelope.sealText(cipher(), value) }.getOrDefault("")
    }

    private fun open(raw: String): String {
        if (raw.isBlank()) return ""
        return runCatching { SecretEnvelope.openText(cipher(), raw) }.getOrNull().orEmpty()
    }

    /** Every known channel merged with its stored editor config (defaults when absent). */
    fun loadAll(context: Context): List<ChannelConfig> {
        val stored = loadStored(context)
        return ChannelCatalog.all.map { def ->
            val saved = stored[def.id]
            if (saved == null) def else def.copy(
                token = saved.token,
                hasToken = saved.token.isNotBlank(),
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

    fun save(context: Context, config: ChannelConfig) {
        val stored = loadStored(context).toMutableMap()
        stored[config.id] = config
        writeAll(context, stored.values.toList())
        mirrorToSettingsPrefs(context, config)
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

    private fun writeAll(context: Context, configs: List<ChannelConfig>) {
        runCatching {
            val arr = org.json.JSONArray()
            configs.forEach { c ->
                arr.put(
                    JSONObject()
                        .put("id", c.id)
                        .put("label", c.label)
                        .put("tokenSealed", seal(c.token))
                        .put("ownerChatId", c.ownerChatId)
                        .put("connectEnabled", c.connectEnabled)
                        .put("lastProbeAtMs", c.lastProbeAtMs)
                        .put("lastProbeResult", c.lastProbeResult)
                        .put("lastSendAtMs", c.lastSendAtMs)
                        .put("lastSendResult", c.lastSendResult),
                )
            }
            file(context).writeText(JSONObject().put("channels", arr).toString())
        }
    }

    /**
     * Derived-state mirror into SettingsPrefs (see class doc): this package
     * never runs a gateway, so `connected` is always written false — the
     * editor only stores config + probe/send results, and a token being
     * saved or accepted by one probe is not a live connection. `account`
     * carries the owner-chat id so the Settings home row can name the
     * binding that would be used once the host gateway runtime exists.
     */
    private fun mirrorToSettingsPrefs(context: Context, config: ChannelConfig) {
        runCatching {
            com.example.shiina.settings.SettingsPrefs.setChannelConnection(
                context,
                config.id,
                false,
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
        SLACK -> "Bot token (xoxb-…) — app token (xapp-…) is separate, not used here"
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
