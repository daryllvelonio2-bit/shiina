package com.example.shiina.companion

import com.example.shiina.chat.ConversationStore
import com.example.shiina.core.agent.Conversation
import com.example.shiina.core.agent.DeskTurn
import com.example.shiina.core.agent.Turn
import com.example.shiina.core.remote.RemoteCompanion
import com.example.shiina.core.remote.RemoteConversation
import com.example.shiina.core.remote.RemoteConversationPage
import com.example.shiina.core.remote.RemoteHistory
import com.example.shiina.core.remote.RemoteRunning
import com.example.shiina.core.remote.RemoteTurn
import com.example.shiina.core.remote.RunRecordExport
import com.example.shiina.core.run.record.Redactor
import com.example.shiina.core.run.trace.TraceStore
import com.example.shiina.runrecords.RunEventsStore
import com.example.shiina.runrecords.RunRecordStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Shiina parity with Mika `PhoneHistory`: reads the same stores as the
 * phone UI. Viewing history never registers a remotely controllable task.
 * Run events/bodies are redacted exactly like Mika's (secrets never leave
 * the phone through the companion surface).
 *
 * IMP-186 (history sync): served at the canonical API-root history routes
 * and at the top-level history alias (see [com.example.shiina.core.remote.RemoteEndpoints]).
 * Turn text below is the owner's own chat, but it still passes
 * [Redactor.text] before it leaves the phone — a bearer token or API key
 * pasted into a conversation must not travel to the browser/CLI.
 */
class PhoneHistory(
    private val context: android.content.Context,
    private val conversations: ConversationStore,
    private val traces: TraceStore? = null,
    private val enabledPref: () -> Boolean = { true },
) : RemoteHistory {

    override val enabled: Boolean get() = enabledPref()

    override fun conversations(offset: Int, limit: Int): JsonObject {
        val page = conversations.list().drop(offset)
        return buildJsonObject {
            putJsonArray("conversations") {
                for (c in page.take(limit)) addJsonObject {
                    put("id", c.id); put("title", Redactor.text(c.title).take(TEXT_LIMIT))
                    put("updated_at_ms", c.updatedAtMs)
                    put("archived", c.archived)
                }
            }
            put("next_offset", if (page.size > limit) JsonPrimitive(offset + limit) else JsonNull)
        }
    }

    override fun turns(conversation: String, offset: Int, limit: Int): JsonObject? {
        val saved = conversations.turns(conversation)
        if (saved.isEmpty() && conversations.find(conversation) == null) return null
        val summaries = RunRecordStore.load(context).associateBy { it.id }
        val rows = saved.mapIndexed { index, turn ->
            turnRow(conversation, index, turn, turn.runId?.let { summaries[it]?.startedAtMs })
        }
        // Offset counts back from the latest turn; a page displays in order.
        val end = (rows.size - offset).coerceAtLeast(0)
        return buildJsonObject {
            put("conversation", conversation)
            put("total", rows.size)
            put("turns", JsonArray(rows.subList((end - limit).coerceAtLeast(0), end)))
            next(offset, limit, rows.size)
        }
    }

    private fun turnRow(conversation: String, index: Int, turn: Turn, started: Long?) = buildJsonObject {
        put("task_id", turn.runId?.let { "run-$it" } ?: "turn-$conversation-$index")
        put("conversation", conversation); put("turn_index", index); put("read_only", true)
        turn.runId?.let { put("run_id", it) }
        turn.remoteTaskId?.let { put("source_task_id", it) }
        started?.let { put("started_at_ms", it) }
        val goal = Redactor.text(turn.userText)
        val answer = Redactor.text(turn.outcome)
        put("goal", goal.take(TEXT_LIMIT)); put("answer", answer.take(TEXT_LIMIT))
        put("text_truncated", goal.length > TEXT_LIMIT || answer.length > TEXT_LIMIT)
        put("status", when {
            Conversation.replied(turn) -> "done"
            turn.status == "cancelled" -> "cancelled"
            else -> "failed"
        })
        val failure = DeskTurn.failure(turn) ?: Redactor.text(turn.outcome).takeIf { turn.status == "failed" }
        failure?.let { put("reason", it.take(TEXT_LIMIT)) }
        turn.verified?.let { put("verified", it) }
        turn.note?.let { put("verification_note", Redactor.text(it).take(TEXT_LIMIT)) }
        turn.result?.let { put("result", it) }
    }

    private fun belongs(conversation: String, runId: String) =
        conversations.turns(conversation).any { it.runId == runId }

    override fun run(conversation: String, runId: String, offset: Int, limit: Int): JsonObject? {
        if (!belongs(conversation, runId)) return null
        val events = runEvents(runId)
        val summary = RunRecordStore.load(context).firstOrNull { it.id == runId }
        val archive = traces?.archive(runId)
        val rows = archive?.rows().orEmpty()
        return buildJsonObject {
            put("run_id", runId); put("record_available", summary != null || events.isNotEmpty())
            put("recording", traces?.recording(runId) ?: false); put("trace_available", archive != null)
            rows.firstOrNull()?.let { put("trace_status", it.status) }
            put("events", JsonArray(events.drop(offset).take(limit)))
            put("rows", JsonArray(rows.drop(1).drop(offset).take(limit).map { row ->
                buildJsonObject {
                    put("id", row.id); put("name", row.name); put("step", row.step); put("attempt", row.attempt)
                    put("status", row.status); put("duration_ms", row.durationMs)
                    put("input", row.input); put("cached", row.cached); put("uncached", row.uncached); put("output", row.output)
                    put("difference", redactText(row.difference)); put("context_change", redactText(row.contextChange))
                    put("captured", row.captured); put("tool_call_id", row.toolCallId)
                }
            }))
            next(offset, limit, maxOf(events.size, (rows.size - 1).coerceAtLeast(0)))
        }
    }

    private fun runEvents(runId: String): List<JsonObject> {
        val file = RunEventsStore.eventsFile(context, runId) ?: return emptyList()
        if (!file.isFile) return emptyList()
        return runCatching { file.readLines() }.getOrDefault(emptyList()).mapNotNull { line ->
            val element = runCatching { Json.parseToJsonElement(line) }.getOrNull() ?: return@mapNotNull null
            val data = element as? JsonObject ?: return@mapNotNull null
            val detail = RunRecordExport.redact(data).toString()
            buildJsonObject {
                put("type", data["type"] ?: JsonPrimitive("unknown"))
                put("at_ms", data["at_ms"] ?: data["atMs"] ?: JsonPrimitive(0))
                data["step"]?.let { put("step", it) }
                put("detail", detail.take(EVENT_LIMIT)); put("truncated", detail.length > EVENT_LIMIT)
            }
        }
    }

    override fun body(conversation: String, runId: String, spanId: String, offset: Int, limit: Int): JsonObject? {
        if (!belongs(conversation, runId)) return null
        val archive = traces?.archive(runId) ?: return null
        val page = archive.bodyPage(spanId, offset, limit) ?: return null
        return buildJsonObject {
            put("text", redactText(page.text))
            put("next_offset", if (page.hasMore) JsonPrimitive(offset + page.text.length) else JsonNull)
        }
    }

    private fun JsonObjectBuilder.next(offset: Int, limit: Int, total: Int) {
        put("next_offset", if (offset + limit < total) JsonPrimitive(offset + limit) else JsonNull)
    }

    private fun redactText(text: String?): String {
        if (text == null) return ""
        val nested = runCatching { Json.parseToJsonElement(text) }.getOrNull()
        return if (nested is JsonObject || nested is JsonArray) RunRecordExport.redact(nested).toString()
        else Redactor.text(text)
    }

    private companion object {
        const val TEXT_LIMIT = 8_000
        const val EVENT_LIMIT = 12_000
    }
}

/** Shiina parity with Mika `RemoteConversationReader`: console-facing
 *  conversation list/page/running over the same stores.
 *
 *  IMP-186: titles and turn text are redacted like [PhoneHistory] before
 *  they reach the browser (a secret pasted into chat never leaves the
 *  phone); the page-marker stripping the API layer already applies
 *  (`PageValues.plain`) still runs on top in [CompanionApi]. */
class RemoteConversationReader(
    private val conversations: ConversationStore,
    private val runningNow: () -> List<RemoteRunning> = { emptyList() },
) : RemoteCompanion {

    override fun conversations(limit: Int): List<RemoteConversation> =
        conversations.list()
            .filter { it.turns.isNotEmpty() }
            .take(limit.coerceIn(0, RemoteCompanion.MAX_LIST))
            .map { c ->
                RemoteConversation(
                    id = c.id,
                    title = Redactor.text(c.title).take(RemoteCompanion.MAX_TITLE),
                    updatedAtMs = c.updatedAtMs,
                    pinnedAtMs = if (c.pinned) c.updatedAtMs else null,
                    turnCount = c.turns.size,
                )
            }

    override fun conversation(id: String, from: Int, limit: Int): RemoteConversationPage? {
        val record = conversations.find(id) ?: return null
        val all = conversations.turns(id)
        val capped = limit.coerceIn(0, RemoteCompanion.MAX_PAGE)
        val start = if (from < 0) (all.size - capped).coerceAtLeast(0) else from.coerceIn(0, all.size)
        val page = all.drop(start).take(capped)
        return RemoteConversationPage(
            id = record.id,
            title = Redactor.text(record.title).take(RemoteCompanion.MAX_TITLE),
            total = all.size,
            from = start,
            turns = page.mapIndexed { i, turn ->
                // IMP-186: redact before measuring/truncating, so a masked
                // secret never counts toward (or leaks past) the page caps.
                val user = Redactor.text(turn.userText)
                val out = Redactor.text(turn.outcome)
                val userOver = user.length > RemoteCompanion.MAX_USER_TEXT
                val outOver = out.length > RemoteCompanion.MAX_OUTCOME
                RemoteTurn(
                    index = start + i,
                    userText = user.take(RemoteCompanion.MAX_USER_TEXT),
                    outcome = out.take(RemoteCompanion.MAX_OUTCOME),
                    status = turn.status,
                    note = turn.note?.let { Redactor.text(it).take(RemoteCompanion.MAX_NOTE) },
                    runId = turn.runId,
                    steers = turn.steers.map { Redactor.text(it) }.take(RemoteCompanion.MAX_STEERS),
                    truncated = userOver || outOver,
                )
            },
        )
    }

    override fun running(): List<RemoteRunning> = runningNow()
}
