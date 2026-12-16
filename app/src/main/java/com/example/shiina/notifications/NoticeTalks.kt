package com.example.shiina.notifications

import android.content.Context
import com.example.shiina.chat.ConversationStore
import com.example.shiina.core.agent.NoticeTurn
import com.example.shiina.core.agent.Turn
import com.example.shiina.core.proactive.NoticeHint
import com.example.shiina.core.proactive.NoticeHints
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * P191 app-side: the hint talk. When the user opens flagged items (capsule
 * count tap, or the Notifications page row), the unseen ones are written as
 * ONE Shiina message into today's hint-talk conversation (Shiina `NoticeTalks`
 * + core `NoticeTalk` composition):
 *
 * - One talk per local day; a same-day second open appends to it, a deleted
 *   or yesterday talk starts a new one. Only the day+id are persisted
 *   ([ProactivePrefs.hintTalk]); notification text reaches disk only here,
 *   at the moment the user opens it (same file as every other conversation).
 * - Only items actually listed in the composed message ([Draft.shown]) are
 *   marked seen — a follow-up open lists the rest.
 * - One open at a time ([lock]): a double tap cannot write the same items
 *   twice. A write failure throws and nothing is marked seen.
 *
 * The host ([ProactiveRuntime.openHintTalk]) composes copy in the UI
 * language and returns the conversation id; the host UI then opens that
 * conversation (ChatState.openConversation) — this class never navigates.
 */
class NoticeTalks(
    context: Context,
    private val store: ConversationStore = ConversationStore.of(context),
    private val prefs: ProactivePrefs = ProactivePrefs(context),
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** The message to write, its new-conversation title, and how many of the fresh items it lists. */
    class Draft(val message: String, val title: String, val shown: Int)

    private val lock = Mutex()

    /**
     * Opens the unseen hints: hands [board]'s unseen items (newest first) to
     * [draft] to compose into one message, writes it, marks only the listed
     * ones seen. Returns the talk's conversation id; a null draft writes
     * nothing and returns today's existing talk id (or null).
     */
    suspend fun open(board: NoticeHints, nowMs: Long, draft: (List<NoticeHint>) -> Draft?): String? = lock.withLock {
        val fresh = board.state.value.list.filter { !it.seen }
        var shown = 0
        val id = withContext(io) {
            val d = draft(fresh) ?: return@withContext today(nowMs)
            post(d.message, d.title, nowMs).also { shown = d.shown.coerceIn(0, fresh.size) }
        }
        if (shown > 0) board.markSeen(fresh.take(shown))
        id
    }

    /** Today's hint-talk conversation; never opened, yesterday's, or deleted: null. */
    @Synchronized
    fun today(nowMs: Long): String? =
        prefs.hintTalk?.takeIf { (id, day) -> day == dayOf(nowMs) && store.turns(id).isNotEmpty() }?.first

    /**
     * Writes [message] as one Shiina turn (no user words) into today's talk,
     * creating it with [title] when needed. Throws when the write fails so
     * the caller leaves the hints unseen. Returns the conversation id.
     */
    @Synchronized
    fun post(message: String, title: String, nowMs: Long): String {
        val existing = today(nowMs)
        val id = existing ?: store.create(title = title, atMs = nowMs).id
        val appended = store.appendTurn(
            id,
            Turn("", message, "succeeded", runId = NoticeTurn.RUN_PREFIX + newId(), atMs = nowMs),
            nowMs,
        )
        check(appended) { "hint talk append failed" }
        if (existing == null) prefs.hintTalk = id to dayOf(nowMs)
        return id
    }

    private fun dayOf(ms: Long): Long = Instant.ofEpochMilli(ms).atZone(zone()).toLocalDate().toEpochDay()
}
