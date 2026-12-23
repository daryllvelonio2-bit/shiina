package com.example.shiina.voice

import com.example.shiina.chat.ChatItem
import com.example.shiina.chat.ChatState
import com.example.shiina.chat.Role
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * App-side [VoiceCallHost] backed by the live [ChatState] (P159 host wiring).
 *
 * Drives chat through its public API only, mirroring
 * `channels/ChatChannelTaskRoute.kt`: each settled voice-call transcript is
 * sent exactly like a typed message (`fillDraft` + `send` on the main
 * dispatcher, so the turn lands in the same conversation, store and desk
 * path as chat). [respondAsync] then waits for that turn to settle: it
 * polls the public `items`/`working` state on the main dispatcher until a
 * NEW assistant bubble appears after the send AND the chat is no longer
 * working (a still-streaming bubble is partial text, never returned), or
 * the chat settles with no new bubble (blank reply), or [REPLY_TIMEOUT_MS]
 * elapses (e.g. the desk dispatched a long task instead of answering) —
 * the last two return null rather than inventing a reply. The settled
 * bubble's real text (including the chat's own "add a provider" notice
 * when no model is configured) is returned as-is.
 *
 * Mount (one line in `ShiinaApp.kt`, `Route.VoiceCall` branch):
 * `Route.VoiceCall -> VoiceCallRoot(onBack = { pop() }, host = ChatVoiceCallHost(chat))`
 * with `import com.example.shiina.voice.ChatVoiceCallHost` next to the
 * existing `VoiceCallRoot` import. Not mounted yet — `ShiinaApp.kt` is
 * outside this change's ownership.
 */
class ChatVoiceCallHost(private val chat: ChatState) : VoiceCallHost {

    /**
     * IMP-178: streaming reply. Sends like a typed message, then forwards
     * each growth of the fresh assistant bubble to [onDelta] as it
     * streams, returning the settled text (or null on timeout/silent
     * settle, exactly like [respondAsync]). VoiceCallRoot speaks each
     * delta segment immediately; a barge-in stops it via ReadAloud.
     */
    override suspend fun respondStreaming(userText: String, onDelta: (String) -> Unit): String? {
        val text = userText.trim()
        if (text.isBlank()) return null
        val beforeAssistantIds = withContext(Dispatchers.Main) { assistantIds() }
        withContext(Dispatchers.Main) {
            chat.fillDraft(text)
            chat.send()
        }
        return withTimeoutOrNull(REPLY_TIMEOUT_MS) {
            var seen = ""
            var settledText: String? = null
            var settled = false
            while (!settled) {
                val poll = withContext(Dispatchers.Main) { pollStreaming(beforeAssistantIds) }
                when (poll) {
                    is PollStreaming.Pending -> {
                        val delta = poll.text.removePrefix(seen)
                        if (delta.isNotEmpty()) { onDelta(delta); seen = poll.text }
                        delay(POLL_MS)
                    }
                    is PollStreaming.Reply -> {
                        val delta = poll.text.removePrefix(seen)
                        if (delta.isNotEmpty()) onDelta(delta)
                        settledText = poll.text; settled = true
                    }
                    PollStreaming.SettledSilent -> settled = true
                }
            }
            settledText
        }
    }

    /** Live-bubble settle check (main dispatcher): Pending carries the current partial text. */
    private fun pollStreaming(beforeAssistantIds: Set<String>): PollStreaming {
        val fresh = chat.items.filterIsInstance<ChatItem.Msg>()
            .map { it.msg }
            .lastOrNull { it.role == Role.Assistant && it.id !in beforeAssistantIds }
        return when {
            chat.working -> PollStreaming.Pending(fresh?.text.orEmpty())
            fresh == null -> PollStreaming.SettledSilent
            fresh.text.isNotBlank() -> PollStreaming.Reply(fresh.text)
            else -> PollStreaming.SettledSilent
        }
    }

    private sealed interface PollStreaming {
        data class Pending(val text: String) : PollStreaming
        data class Reply(val text: String) : PollStreaming
        data object SettledSilent : PollStreaming
    }

    /**
     * Synchronous entry: ChatState replies are async (desk streaming), so a
     * synchronous call cannot return the settled reply without blocking the
     * caller and deadlocking the main-dispatcher send. Returns null and
     * sends nothing — [VoiceCallRoot] always goes through [respondAsync],
     * which is the chat-backed path. Null here never means "no model";
     * it means "no synchronous reply available".
     */
    override fun respond(userText: String): String? = null

    override suspend fun respondAsync(userText: String): String? {
        val text = userText.trim()
        if (text.isBlank()) return null
        val beforeAssistantIds = withContext(Dispatchers.Main) { assistantIds() }
        withContext(Dispatchers.Main) {
            chat.fillDraft(text)
            chat.send()
        }
        return withTimeoutOrNull(REPLY_TIMEOUT_MS) {
            var settledText: String? = null
            var settled = false
            while (!settled) {
                when (val poll = withContext(Dispatchers.Main) { poll(beforeAssistantIds) }) {
                    Poll.Pending -> delay(POLL_MS)
                    is Poll.Reply -> { settledText = poll.text; settled = true }
                    Poll.SettledSilent -> settled = true
                }
            }
            settledText
        }
    }

    /** Ids of assistant bubbles already in chat before this turn's send. */
    private fun assistantIds(): Set<String> =
        chat.items.filterIsInstance<ChatItem.Msg>()
            .map { it.msg }
            .filter { it.role == Role.Assistant }
            .map { it.id }
            .toSet()

    /**
     * One settle check (main dispatcher): [Poll.Pending] while chat is still
     * working (streaming bubble or running task — text may still change),
     * [Poll.Reply] with the newest fresh assistant bubble once idle,
     * [Poll.SettledSilent] when idle with no fresh bubble (blank reply
     * removed its bubble, or the send produced no bubble).
     */
    private fun poll(beforeAssistantIds: Set<String>): Poll {
        if (chat.working) return Poll.Pending
        val fresh = chat.items.filterIsInstance<ChatItem.Msg>()
            .map { it.msg }
            .lastOrNull { it.role == Role.Assistant && it.id !in beforeAssistantIds }
            ?: return Poll.SettledSilent
        return if (fresh.text.isNotBlank()) Poll.Reply(fresh.text) else Poll.SettledSilent
    }

    private sealed interface Poll {
        data object Pending : Poll
        data class Reply(val text: String) : Poll
        data object SettledSilent : Poll
    }

    private companion object {
        /** Longest wait for one voice-call reply to settle in chat. */
        const val REPLY_TIMEOUT_MS = 120_000L
        const val POLL_MS = 250L
    }
}
