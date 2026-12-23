package com.example.shiina.channels

import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.core.ShiinaJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * P199 app-side: group-mention switches, all off by default (Shiina
 * `ChannelGroupPolicy` + `ChannelGroups`, verbatim semantics):
 * - [allowGroupMentions]: reply when the owner @mentions the bot in a group.
 * - [allowAnyone]: also reply to other people's @mentions.
 * - [allowNonOwnerPhoneTasks]: others may also make Shiina use the phone
 *   and owner data; off, their turns still run — as chat-only guest turns
 *   (RunSpec.guest via ChatState's guest seam, marked by
 *   ChatChannelTaskRoute.newTask), never as phone tasks.
 *
 * Persisted per channel under `filesDir/channels/<id>-groups.json`; an
 * unreadable file reads as all-off. Upper switches off force lower ones off.
 */
@Serializable
data class ChannelGroupPolicy(
    val allowGroupMentions: Boolean = false,
    val allowAnyone: Boolean = false,
    val allowNonOwnerPhoneTasks: Boolean = false,
) {
    fun allowsGroupMessage(isOwner: Boolean): Boolean =
        allowGroupMentions && (isOwner || allowAnyone)

    fun allowsPhoneTasks(isOwner: Boolean): Boolean =
        isOwner || (allowGroupMentions && allowAnyone && allowNonOwnerPhoneTasks)

    fun normalized(): ChannelGroupPolicy = when {
        !allowGroupMentions -> ChannelGroupPolicy()
        !allowAnyone -> copy(allowNonOwnerPhoneTasks = false)
        else -> this
    }
}

/** One channel's group switches + who counts as owner inside a group. */
class ChannelGroups(private val file: File, private val ownerId: () -> String?) {
    private val json = ShiinaJson.lenientKeysEncodeDefaults
    private val _policy = MutableStateFlow(read())
    val policy: StateFlow<ChannelGroupPolicy> = _policy.asStateFlow()

    @Synchronized fun set(next: ChannelGroupPolicy) {
        val value = next.normalized()
        file.parentFile?.mkdirs()
        AtomicFiles.write(file, json.encodeToString(ChannelGroupPolicy.serializer(), value), durable = true)
        _policy.value = value
    }

    @Synchronized fun clear() {
        file.delete()
        _policy.value = ChannelGroupPolicy()
    }

    /** Private chats always count (channels verify the owner themselves); groups check the speaker. */
    fun isOwner(peer: ChannelPeer): Boolean = peer.group == null || peer.peerId == ownerId()

    fun accepts(peer: ChannelPeer): Boolean =
        peer.group != null && _policy.value.allowsGroupMessage(isOwner(peer))

    fun allowsPhoneTasks(peer: ChannelPeer): Boolean =
        peer.group == null || _policy.value.allowsPhoneTasks(isOwner(peer))

    /** The group peer for [senderId] in [groupId], or null when policy says don't take it. */
    fun peer(channelId: String, senderId: String, groupId: String): ChannelPeer? =
        groupPeer(channelId, senderId, groupId).takeIf(::accepts)

    private fun read(): ChannelGroupPolicy = runCatching {
        if (!file.isFile) ChannelGroupPolicy()
        else json.decodeFromString(ChannelGroupPolicy.serializer(), file.readText()).normalized()
    }.getOrDefault(ChannelGroupPolicy())
}

/** One person's group thread: replies go to the group; tasks/asks/stop stay per-person. */
fun groupPeer(channelId: String, senderId: String, groupId: String): ChannelPeer =
    ChannelPeer(channelId, senderId, "$channelId-group_${groupId}_$senderId", group = groupId)

/**
 * P199: recognizing "@Shiina" in group messages and stripping the marker
 * (Shiina `ChannelGroupMentions`). A bare mention with nothing attached and
 * no quote is not a task: channels ignore it entirely (no journal, no reply).
 */
object ChannelGroupMentions {

    fun isBareMention(body: String, hasAttachments: Boolean, quotesMessage: Boolean): Boolean =
        body.isBlank() && !hasAttachments && !quotesMessage

    /** Discord/Slack `<@botId>` / `<@!botId>`: null when not mentioning us. */
    fun extractUserIdMention(text: String, botUserId: String?): String? {
        val id = botUserId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val plainTag = "<@$id>"
        val nickTag = "<@!$id>"
        if (!text.contains(plainTag) && !text.contains(nickTag)) return null
        return collapseWhitespace(text.replace(plainTag, " ").replace(nickTag, " "))
    }

    /** Telegram `@botname` with word boundaries, or a reply to the bot. */
    fun extractTelegramGroupText(text: String, botUsername: String?, isReplyToBot: Boolean): String? {
        val username = botUsername?.trim()?.removePrefix("@")?.takeIf { it.isNotEmpty() }
        if (username != null) {
            val target = "@$username"
            var pos = 0
            var matched = false
            val out = StringBuilder(text.length)
            while (pos < text.length) {
                val idx = text.indexOf(target, startIndex = pos, ignoreCase = true)
                if (idx < 0) {
                    out.append(text, pos, text.length)
                    break
                }
                val end = idx + target.length
                val beforeOk = idx == 0 || !isIdentChar(text[idx - 1])
                val afterOk = end == text.length || !isIdentChar(text[end])
                if (beforeOk && afterOk) {
                    matched = true
                    out.append(text, pos, idx)
                    out.append(' ')
                    pos = end
                } else {
                    out.append(text, pos, idx + 1)
                    pos = idx + 1
                }
            }
            if (matched) return collapseWhitespace(out.toString())
        }
        return if (isReplyToBot) text.trim() else null
    }

    private fun isIdentChar(c: Char): Boolean =
        c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '_'

    private val innerSpaces = Regex("(?<=\\S)[ \\t]{2,}")

    /** Trim + collapse in-line runs of spaces/tabs; newlines and code fences untouched. */
    private fun collapseWhitespace(raw: String): String {
        val out = StringBuilder(raw.length)
        var inCode = false
        for (line in raw.split('\n')) {
            if (out.isNotEmpty()) out.append('\n')
            val fence = line.trimStart().startsWith("```")
            when {
                inCode -> out.append(line)
                fence -> out.append(line)
                else -> out.append(innerSpaces.replace(line, " "))
            }
            if (fence) inCode = !inCode
        }
        return out.toString().trim()
    }
}
