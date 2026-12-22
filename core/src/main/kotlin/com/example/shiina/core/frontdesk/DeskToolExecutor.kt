package com.example.shiina.core.frontdesk

import com.example.shiina.core.model.ModelName
import com.example.shiina.core.model.takeWhole
import com.example.shiina.core.net.scalar
import com.example.shiina.core.agent.QuoteMessage
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.learn.memory.MemoryRecord
import com.example.shiina.core.learn.memory.MemoryStoreDb
import com.example.shiina.core.learn.memory.RecordScope
import com.example.shiina.core.model.wholeEnd
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** The same verbatim sentence (the verified full sentence) dispatched again within this window counts as a duplicate and returns the first task. */
const val DISPATCH_DEDUPE_MS = 30_000L

/**
 * Execute front-desk tool calls. All four tools carry the user's verbatim words, first passed through [words] (code verifies this passage was indeed said by the user); mismatch means rejection;
 * What is handed to the background and recorded in the ledger is the whole sentence containing this passage, not the front desk's excerpt. So one sentence dispatches one task: the background receives the whole sentence and handles everything in it,
 * dispatching the same sentence again (even if the front desk excerpted a different passage with a different title) would just redo the whole sentence, so the first task is returned. Cancel only accepts the user's words from this turn.
 * Task ids are only accepted from [ledger] tasks dispatched in this conversation. Dispatched tasks hang under [conversationId]; once started or queued they are handed to [onDispatched]. [DeskTools.ASK_OWNER] is handled by the phone adapter layer itself, not here;
 * Any other unknown tool name (including removed query tools) returns unsupported.
 *
 * Task results seen by the front desk are truncated ([clipForDesk]): [DeskTools.READ_RESULT] reads the full text section by section by offset; when dispatch or follow-up carries
 * [DeskTools.RESULT_OF], that task's full result is handed over in front of the verbatim request as the quoted "your earlier answer", without the front desk transcribing it.
 */
class DeskToolExecutor(
    private val tasks: DeskTaskPort,
    private val ledger: DeskLedger,
    private val words: DeskWords,
    private val clock: () -> Long,
    private val conversationId: String,
    private val onDispatched: (DeskTaskEntry) -> Unit = {},
    /**
     * P3 talker gate: show one pending-save card and suspend for the user's
     * scope choice; null = unavailable/no answer. Null (default) refuses.
     */
    private val onRemember: (suspend (detail: String) -> String?)? = null,
    /**
     * Direct writer for an approved talker remember (single-writer fix):
     * the host persists the row itself and returns the stored record, so
     * `saved_*` is only reported after the DB commit. Null = no direct
     * writer wired (remember refuses rather than dispatching a worker).
     */
    private val rememberWriter: ((scope: RecordScope, detail: String, quote: String) -> MemoryRecord?)? = null,
    /** Records the 30-day deny fingerprint for a talker-denied fact. */
    private val onRememberDeny: ((detail: String, quote: String) -> Unit)? = null,
    /**
     * Parks a timed-out remember (no tap within 15 s) as an *active* row
     * tagged `auto-parked` in this conversation's scope (via the host's
     * park callback): it recalls immediately and is listed in Memory →
     * Auto-saved, where the user can move it to Global/Session, keep it
     * (untag), or deny it. Returns the stored record.
     */nding* row
     * in this conversation's scope: not active memory, not denied. The
     * user later moves it to Session/Global (or denies) in
     * Memory → Auto-saved later. Returns the stored pending record.
     */
    private val rememberPark: ((detail: String, quote: String) -> MemoryRecord?)? = null,
) {
    /** Dedup and registration must happen together, otherwise concurrent dispatches of the same sentence would both go through. */
    private val dispatching = Mutex()

    suspend fun execute(name: String, args: JsonObject): JsonObject = when (name) {
        DeskTools.DISPATCH -> dispatch(args)
        DeskTools.ADD -> withVerifiedTask(args) { id, words ->
            val passed = withResult(words, args)
            withResultStatus(accepted(tasks.steer(id, passed.first)), passed.second)
        }
        DeskTools.ANSWER -> withVerifiedTask(args) { id, words -> accepted(tasks.answer(id, words)) }
        DeskTools.CANCEL -> cancel(args)
        DeskTools.READ_RESULT -> readResult(args)
        DeskTools.REMEMBER -> remember(args)
        else -> status("unsupported")
    }

    /**
     * P3: the talker's own remember. Word verification first (the detail must
     * be the user's), then the host shows the 3-choice card and suspends;
     * [onRemember] returns the tapped label or null (no answer = deny).
     * On approval the talker writes the row itself via [rememberWriter]
     * (single writer — no worker dispatch, no second prompt) and reports
     * `saved_*` only with the stored record's id. On deny it records the
     * 30-day fingerprint so worker/saver never re-ask the same fact.
     */
    private suspend fun remember(args: JsonObject): JsonObject {
        val fragment = args.scalar("words").orEmpty()
        val sentence = words.said(fragment) ?: return wordsRejected()
        val quote = args.scalar("quote")?.trim().orEmpty()
        if (quote.isBlank() || words.said(quote) == null) return wordsRejected()
        val detail = sentence.trim().takeWhole(240)
        return when (onRemember?.invoke(detail)?.trim()?.lowercase()) {
            "save globally" -> writeRemembered(RecordScope.Global, detail, quote, "saved_globally")
            "save to this session" -> writeRemembered(RecordScope.Session(conversationId), detail, quote, "saved_session")
            "parked", "auto-saved later" -> parkRemembered(detail, quote)
            else -> {
                // Explicit deny only: fingerprint so this fact is never
                // re-asked. (No-answer is "parked" above, never here.)
                runCatching { onRememberDeny?.invoke(detail, quote) }
                status("denied")
            }
        }
    }

    private fun parkRemembered(detail: String, quote: String): JsonObject {
        val parker = rememberPark ?: return buildJsonObject {
            put("status", "failed"); put("reason", "memory_unavailable")
        }
        val stored = runCatching { parker(detail, quote) }.getOrElse { e ->
            return buildJsonObject { put("status", "failed"); put("reason", e.message ?: "park_failed") }
        } ?: return buildJsonObject {
            put("status", "failed"); put("reason", "memory_unavailable")
        }
        return buildJsonObject {
            put("status", "parked"); put("id", stored.id)
            put("scope", RecordScope.Session(conversationId).wire)
            put("note", "Auto-saved as active memory (session scope), listed in Auto-saved until you move or deny it.")
        }
    }

    private fun writeRemembered(scope: RecordScope, detail: String, quote: String, savedStatus: String): JsonObject {
        val writer = rememberWriter ?: return buildJsonObject {
            put("status", "failed"); put("reason", "memory_unavailable")
        }
        val stored = runCatching { writer(scope, detail, quote) }.getOrElse { e ->
            return buildJsonObject { put("status", "failed"); put("reason", e.message ?: "save_failed") }
        } ?: return buildJsonObject {
            put("status", "failed"); put("reason", "memory_unavailable")
        }
        return buildJsonObject {
            put("status", savedStatus); put("id", stored.id); put("scope", scope.wire)
        }
    }

    /**
     * One section, from offset, of a finished task's result: including JSON wrapping it stays within [DESK_RESULT_MAX_CHARS] (realtime calls limit total tool-result length),
     * and provides next_offset when not fully read. Offsets match the truncation markers (both computed over the trimmed full text).
     */
    private fun readResult(args: JsonObject): JsonObject {
        val id = knownTask(args) ?: return status("unknown_task")
        val full = result(id) ?: return status("no_result")
        val offset = args.scalar("offset")?.trim()?.toIntOrNull()?.coerceIn(0, full.length) ?: 0
        var end = full.wholeEnd(offset, DESK_RESULT_MAX_CHARS)
        while (true) {
            val part = buildJsonObject {
                put("status", "ok")
                put("total_chars", full.length)
                put("offset", offset)
                put("text", full.substring(offset, end))
                if (end < full.length) put("next_offset", end)
            }
            val over = part.toString().length - DESK_RESULT_MAX_CHARS
            if (over <= 0 || end <= offset + 1) return part
            end = full.wholeEnd(offset, (end - offset - over).coerceAtLeast(1))
        }
    }

    /** Full result of task [id] dispatched in this conversation after it finished (trimmed, same as the line written back to the conversation); null when unfinished or without a result. */
    private fun result(id: String): String? =
        (tasks.state(id)?.value as? TaskState.Succeeded)?.answer?.trim()?.ifEmpty { null }

    /**
     * When [DeskTools.RESULT_OF] is present, quote that task's full result in front of the verbatim request; the second item is this item's outcome (null when absent,
     * not_found when present but unknown or without a result, in which case only the verbatim request is handed over as usual).
     */
    private fun withResult(words: String, args: JsonObject): Pair<String, String?> {
        val ref = args.scalar(DeskTools.RESULT_OF)?.trim()?.ifEmpty { null } ?: return words to null
        val full = ref.takeIf { ledger.get(it) != null }?.let(::result) ?: return words to "not_found"
        return QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Shiina, full), words, max = Int.MAX_VALUE) to "attached"
    }

    private fun withResultStatus(result: JsonObject, passed: String?): JsonObject =
        if (passed == null) result else JsonObject(result + (DeskTools.RESULT_OF to JsonPrimitive(passed)))

    private suspend fun dispatch(args: JsonObject): JsonObject {
        val fragment = args.scalar("words").orEmpty()
        val words = verifiedWords(args) ?: return wordsRejected()
        val note = args.scalar("note").orEmpty()
        // Names are accepted per [ModelName]: if it does not look like a name (overlong, answering or explaining), fall back to the user's words instead of truncating model text to fake one
        val title = ModelName.accept(args.scalar("title"), ModelName.Task) ?: fragment.trim().takeWhole(DESK_LINE_MAX_CHARS)
        return dispatching.withLock {
            val now = clock()
            // Dedup looks at the full sentence handed to the background: if one task is already handling the same sentence, it is already handling everything in it.
            // When the previous one already ended (or the port no longer knows it), it is not a duplicate; dispatch a new task.
            ledger.find(words, since = now - DISPATCH_DEDUPE_MS)?.takeIf { isUnfinished(it.taskId) }?.let {
                return@withLock buildJsonObject { put("status", "already_dispatched"); put("task_id", it.taskId) }
            }
            val passed = withResult(words, args)
            val outcome = try {
                tasks.dispatch(passed.first, note, conversationId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DispatchOutcome.Failed(e.message ?: e::class.simpleName ?: "dispatch_error")
            }
            when (outcome) {
                is DispatchOutcome.Started -> {
                    record(DeskTaskEntry(outcome.taskId, title, words, now))
                    withResultStatus(buildJsonObject { put("status", "started"); put("task_id", outcome.taskId) }, passed.second)
                }
                is DispatchOutcome.Queued -> {
                    record(DeskTaskEntry(outcome.taskId, title, words, now))
                    withResultStatus(buildJsonObject { put("status", "queued"); put("task_id", outcome.taskId); put("position", outcome.position) }, passed.second)
                }
                is DispatchOutcome.Failed -> buildJsonObject { put("status", "failed"); put("reason", outcome.reason) }
            }
        }
    }

    /**
     * A sentence the user sent with files from the input box: bypasses the front-desk model and dispatches straight as a new task (front-desk tools take no files). [typed] is the full sentence the user typed,
     * when non-empty it still must pass verification (with files only and no text, the background receives only the code-written file lines); see [DeskTaskPort.dispatchWithFiles] for [prepare].
     * Result has the same shape as dispatch_task. No dedup: attached files differ each time. Placing files does not hold the dispatch lock, so the front desk can still dispatch others.
     */
    suspend fun dispatchWithFiles(typed: String, title: String, prepare: suspend (child: String) -> String?): JsonObject {
        val words = if (typed.isBlank()) typed else this.words.said(typed) ?: return wordsRejected()
        val outcome = try {
            tasks.dispatchWithFiles(conversationId, prepare)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DispatchOutcome.Failed(e.message ?: e::class.simpleName ?: "dispatch_error")
        }
        val name = title.trim().ifBlank { words }.take(DESK_LINE_MAX_CHARS)
        return when (outcome) {
            is DispatchOutcome.Started -> {
                record(DeskTaskEntry(outcome.taskId, name, words, clock()))
                buildJsonObject { put("status", "started"); put("task_id", outcome.taskId) }
            }
            is DispatchOutcome.Queued -> {
                record(DeskTaskEntry(outcome.taskId, name, words, clock()))
                buildJsonObject { put("status", "queued"); put("task_id", outcome.taskId); put("position", outcome.position) }
            }
            is DispatchOutcome.Failed -> buildJsonObject { put("status", "failed"); put("reason", outcome.reason) }
        }
    }

    private fun record(entry: DeskTaskEntry) {
        ledger.add(entry)
        // Store the dispatch-time name: after reopening the conversation or restarting, the task keeps this name instead of getting a new one
        tasks.named(entry.taskId, entry.title)
        onDispatched(entry)
    }

    private fun isUnfinished(taskId: String): Boolean = tasks.state(taskId)?.value?.let { it !is TaskState.Terminal } ?: false

    private inline fun withVerifiedTask(args: JsonObject, action: (String, String) -> JsonObject): JsonObject {
        val id = knownTask(args) ?: return status("unknown_task")
        val words = verifiedWords(args) ?: return wordsRejected()
        return action(id, words)
    }

    /** Stop a task: the id must be one that was dispatched, and the words must be from the user's current turn (reports and task-board text cannot stop it). */
    private fun cancel(args: JsonObject): JsonObject {
        val id = knownTask(args) ?: return status("unknown_task")
        args.scalar("words")?.takeIf { it.isNotBlank() }?.let(words::saidNow) ?: return wordsRejected()
        return accepted(tasks.cancel(id))
    }

    private fun knownTask(args: JsonObject): String? = args.scalar("task_id")?.takeIf { ledger.get(it) != null }

    /** The verified full sentence: whichever user sentence contains the front desk's passage is handed over. */
    private fun verifiedWords(args: JsonObject): String? = args.scalar("words")?.takeIf { it.isNotBlank() }?.let(words::said)

    private fun accepted(ok: Boolean) = status(if (ok) "ok" else "not_accepted")

    private fun wordsRejected() = buildJsonObject { put("status", "rejected"); put("reason", "words_not_verified") }

    private fun status(value: String) = buildJsonObject { put("status", value) }
}
