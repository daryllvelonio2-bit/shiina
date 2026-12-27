package com.example.shiina.core.frontdesk

import com.example.shiina.core.agent.ContextBuilder
import com.example.shiina.core.agent.ContextKind
import com.example.shiina.core.agent.DeskTurn
import com.example.shiina.core.agent.Turn
import com.example.shiina.core.model.Author
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.StreamingChatModel
import com.example.shiina.core.model.TokenEstimate
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.model.takeWhole
import com.example.shiina.core.model.usage.ConversationMeter
import com.example.shiina.core.prompt.Prompts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.ceil

/** What a brain may do during one reply: speak, and call a tool whose result comes back through the session. */
interface ReplyContext {
    /** Streams reply text; it is split, synthesized and played in order. */
    suspend fun say(delta: String)

    /** Emits a tool call to the session's owner and waits for its result; null when it never arrives. */
    suspend fun callTool(name: String, arguments: JsonObject): JsonObject?

    // CHAT-DEBUG: fired once per model round ([phase] = "reply", parts are the raw reply
    // parts incl. thinking) and once after its tool calls ran ([phase] = "tool_results",
    // parts are the [Part.ToolResult]s). Default no-op; history still strips thinking.
    // Remove with the debug/ cleanup.
    fun onReplyRound(parts: List<Part>, phase: String, round: Int) {}
}

/** The conversational brain: the "think" step of a standard call, and the front desk that talks while tasks run behind it. */
interface DeskBrain {
    /** Answers [userText]; cancelled when the user starts talking again. */
    suspend fun reply(userText: String, ctx: ReplyContext)

    /** A tool result that arrived after its reply was cancelled; answer it as a new turn. */
    suspend fun lateResult(name: String, result: JsonObject, ctx: ReplyContext)

    /** Something worth telling the user unprompted (a backend task moved on); it is added as a note and answered as a new turn. */
    suspend fun notice(text: String, ctx: ReplyContext)

    /** Something the assistant said verbatim (greeting, closing line). */
    fun remember(assistantText: String)

    /** Something the user said that was answered without the model (a prepared line) or not answered at all. */
    fun heard(userText: String) {}

    /** Earlier turns of the conversation, so the first reply already knows them; ignored once the history has started. */
    fun seed(prior: List<Turn>)
}

/**
 * A text model with a rolling history and optional tools. Streaming models speak while they write; others speak
 * when the reply is complete. Tool calls loop back into the model a bounded number of times.
 * [background], when given, is fetched before every model call and sent as one trailing note after the history.
 * It never enters [system] or the history, and is marked [Message.uncached] so adapters keep the moving cache mark
 * on the history before it: the request prefix stays byte-stable for prompt caching, the note is always current,
 * and old notes never pile up.
 * Earlier turns trimmed off the history are folded into one reference note that also trails the history and is
 * likewise [Message.uncached]: it changes as the conversation goes on, without invalidating the cached prefix.
 * When the brain can start work ([DeskTools.DISPATCH] is among [tools]) and a reply to the user ends having called
 * no tool, [judge] checks whether that reply told the user work is under way; if so the brain is sent back once
 * ([NOT_STARTED_NOTE]) to start it or say plainly it has not.
 */
class LlmBrain(
    private val model: ChatModel,
    private val system: String,
    private val tools: List<ToolSpec>,
    private val maxMessages: Int = 40,
    private val maxToolRounds: Int = 4,
    private val background: DeskBackground? = null,
    /** Where a dropped background note's error goes; the app wires its own logger. */
    private val log: (String) -> Unit = { System.err.println(it) },
    /** Whether requests from this brain update [ConversationUsage.latest]. */
    private val recordRequest: Boolean = true,
    /** Judges whether a reply that called no tool still told the user work is under way; a light model will do. */
    private val judge: ChatModel = model,
) : DeskBrain {
    private val canStartWork = tools.any { it.name == DeskTools.DISPATCH }
    private val history = mutableListOf<Message>()
    private val opening = StringBuilder()
    private val lock = Any()

    /**
     * Lines folded from history trimmed off the head (see [trim]): the earliest [FOLDED_HEAD_TURNS] turns stay pinned in [foldedHead]; later ones enter [foldedTail] in order;
     * When they do not fit, drop from the middle (earliest in [foldedTail] first), so "what did we talk about at the very start" stays answerable no matter how long the chat goes. [foldedNote] is their tail note, rendered within budget and cached.
     */
    private val foldedHead = mutableListOf<String>()
    private val foldedTail = ArrayDeque<String>()

    /** Turns already in [foldedHead] (count of user-speech lines); once full or lines have been dropped from the middle, new lines all go to [foldedTail]. */
    private var foldedHeadTurns = 0
    private var foldedHeadClosed = false

    /** Summed cost of each segment's lines by [TokenEstimate.cost], so fit checks need not rebuild the whole segment. */
    private var foldedCost = 0.0

    /** Whether lines were dropped from the middle and how many turns were dropped; written into the note line after the opening turns. */
    private var foldedLeftOut = false
    private var foldedLeftOutTurns = 0

    /** Folded summary tail note: recomputed only when a new line is folded in; null when nothing was folded, or the window is too small to even fit the wrapper and opening. */
    private var foldedNote: Message? = null

    /** Fixed cost of the summary wrapper and title, same convention as [TokenEstimate.cost] (unrounded). */
    private val foldedFixedCost = TokenEstimate.cost(
        ContextBuilder.envelope(ContextKind.PriorTurns, FOLDED_SOURCE, FOLDED_HEADER),
    )

    /** Cost of the newline between summary lines, same convention as above. */
    private val foldedNewlineCost = TokenEstimate.cost("\n")

    /** Maximum tokens the folded summary may occupy: small windows are tightened by the window's [FOLDED_WINDOW_SHARE]; unknown window uses [FOLDED_MAX_TOKENS]. */
    private val foldedMaxTokens = model.capabilities.contextTokens.takeIf { it > 0 }?.let { minOf(FOLDED_MAX_TOKENS, it / FOLDED_WINDOW_SHARE) }
        ?: FOLDED_MAX_TOKENS

    override suspend fun reply(userText: String, ctx: ReplyContext) {
        addUser(userText, Author.User)
        run(ctx, userText)
    }

    override suspend fun lateResult(name: String, result: JsonObject, ctx: ReplyContext) {
        addUser(lateResultNote(name, result.toString()), Author.Shiina)
        run(ctx)
    }

    override suspend fun notice(text: String, ctx: ReplyContext) {
        addUser(UPDATE_PREFIX + text, Author.Shiina)
        run(ctx)
    }

    /**
     * Stored conversations contain result-only rows (progress written back by the background) and rows where the user spoke without an answer; placing them as-is could start with an assistant message,
     * or place two consecutive same-role messages together, which some providers reject. Here, adjacent same-role messages are merged into one (rows containing the user's own words count as the user's),
     * and leading assistant messages are dropped: the model always sees a history that opens with the user and alternates.
     */
    override fun seed(prior: List<Turn>) {
        synchronized(lock) {
            if (history.isNotEmpty()) return
            val seeded = mutableListOf<Message>()
            val latest = prior.indexOfLast { it.outcome.isNotBlank() }
            for ((i, turn) in prior.withIndex()) {
                if (turn.userText.isNotBlank()) seeded.addText(Role.User, turn.userText, Author.User)
                // Written-back results are full verbatim text: the most recent one carries the full text (the user is looking at it while asking follow-ups), older ones are truncated, enough to know what was accomplished;
                // when truncated, mark it; for a task report, state how to read the rest
                val cap = if (i == latest) DESK_SEED_LATEST_MAX_CHARS else DESK_RESULT_MAX_CHARS
                val resultOf = turn.deskTasks.singleOrNull()?.takeIf { turn.status == DeskTurn.REPORT_STATUS }
                if (turn.outcome.isNotBlank() && seeded.isNotEmpty()) seeded.addText(Role.Assistant, clipForDesk(turn.outcome, cap, resultOf), Author.Shiina)
            }
            seeded.forEach(::add)
        }
    }

    /** Merge into the previous message when it is plain text from the same role; otherwise start a new one. */
    private fun MutableList<Message>.addText(role: Role, text: String, author: Author) {
        val last = lastOrNull()
        if (last == null || last.role != role || last.parts.any { it !is Part.Text }) {
            add(Message(role, listOf(Part.Text(text)), author))
            return
        }
        val merged = last.parts.filterIsInstance<Part.Text>().joinToString("") { it.text } + "\n" + text
        this[lastIndex] = Message(role, listOf(Part.Text(merged)), if (author == Author.User) Author.User else last.author)
    }

    override fun heard(userText: String) = addUser(userText, Author.User)

    override fun remember(assistantText: String) {
        synchronized(lock) {
            if (history.isEmpty()) opening.append(assistantText).append('\n')
            else history += Message(Role.Assistant, listOf(Part.Text(assistantText)), Author.Shiina)
        }
    }

    /**
     * One reply: model rounds until one calls no tool. [userText] is set when the user is the one being answered;
     * then a reply that called no tool at all but told the user work is under way is sent back once to start it.
     * Notes and late results never are: an `[update]` must not start anything on its own.
     */
    private suspend fun run(ctx: ReplyContext, userText: String? = null) {
        var calledTool = false
        var sentBack = false
        // Rounds of one turn go into one bubble, concatenated as spoken: round 2's
        // text follows round 1's directly, so without a separator "…now." and
        // "Still …" glue into "…now.Still …" on screen and in speech.
        // IMP-157: the separator belongs only at a round boundary. Within one
        // streaming round every delta after the first continues that round's
        // text ("Hel" + "lo" is one word), so per-round spoken state — not the
        // previous delta's ending — decides where a space goes.
        var spokenAnything = false
        var roundSpoken = false
        var lastSpokenEndsWithSpace = true
        var endedOnToolCalls = false
        val sayJoined: suspend (String) -> Unit = { delta ->
            // A blank delta ("" or whitespace-only) still ends the previous
            // word with space/newline on screen, so it must clear the
            // separator too; otherwise a new round that opens with a blank
            // chunk and then a word would take a second, glued space
            // ("Hello" + " " + "" + "Still …") instead of one.
            if (delta.isEmpty() || delta.isBlank()) {
                if (delta.endsWith(" ") || delta.endsWith("\n")) lastSpokenEndsWithSpace = true
            } else {
                // Only the first spoken delta of a new round may be separated,
                // and never before leading space or closing punctuation that
                // continues the previous round's sentence (", world").
                val continuesSentence = delta.startsWith(" ") || delta.startsWith(",") ||
                    delta.startsWith(".") || delta.startsWith("!") || delta.startsWith("?") ||
                    delta.startsWith(":") || delta.startsWith(";") || delta.startsWith(")")
                if (!roundSpoken && spokenAnything && !lastSpokenEndsWithSpace && !continuesSentence) ctx.say(" ")
                spokenAnything = true
                roundSpoken = true
                lastSpokenEndsWithSpace = delta.endsWith(" ") || delta.endsWith("\n")
            }
            ctx.say(delta)
        }
        repeat(maxToolRounds) { round ->
            roundSpoken = false
            endedOnToolCalls = false
            val reply = complete(ctx, step = round + 1, say = sayJoined)
            runCatching { ctx.onReplyRound(reply, "reply", round + 1) } // CHAT-DEBUG
            val calls = reply.filterIsInstance<Part.ToolCall>()
            add(Message(Role.Assistant, reply.filterNot { it is Part.Thinking }.ifEmpty { listOf(Part.Text("")) }, Author.Shiina))
            if (calls.isEmpty()) {
                if (userText == null || calledTool || sentBack || round == maxToolRounds - 1) return
                val said = reply.filterIsInstance<Part.Text>().joinToString("") { it.text }
                if (!promisedWithoutStarting(userText, said)) return
                sentBack = true
                addUser(NOT_STARTED_NOTE, Author.Shiina)
                return@repeat
            }
            calledTool = true
            endedOnToolCalls = true
            val results = mutableListOf<Part>()
            try {
                for (call in calls) {
                    val args = runCatching { Json.parseToJsonElement(call.argsJson).jsonObject }.getOrElse { JsonObject(emptyMap()) }
                    val result = ctx.callTool(call.name, args) ?: buildJsonObject { put("status", "no_result") }
                    results += Part.ToolResult(call.id, result.toString(), isError = false)
                }
            } finally {
                // A cancelled reply must still leave every tool call answered, or the next request is invalid.
                withContext(NonCancellable) {
                    val answered = results.map { (it as Part.ToolResult).callId }.toSet()
                    calls.filter { it.id !in answered }.forEach {
                        results += Part.ToolResult(it.id, """{"status":"interrupted"}""", isError = true)
                    }
                    add(Message(Role.Tool, results, Author.Shiina))
                    runCatching { ctx.onReplyRound(results.toList(), "tool_results", round + 1) } // CHAT-DEBUG
                }
            }
        }
        // IMP-157: exhausting maxToolRounds on a tool call must not exit
        // silently. One final completion with no tools offered guarantees a
        // closing reply the user can hear; its text is spoken (joined onto
        // the previous rounds like any other) and recorded, and no further
        // tool call from it is executed — with no tools offered there is
        // nothing valid to call. Skipped when the last round already
        // answered in text (endedOnToolCalls) or nothing was ever said
        // and no tool ran (maxToolRounds <= 0).
        if (endedOnToolCalls) {
            roundSpoken = false
            val reply = complete(ctx, step = maxToolRounds + 1, say = sayJoined, offeredTools = emptyList())
            runCatching { ctx.onReplyRound(reply, "reply", maxToolRounds + 1) } // CHAT-DEBUG
            add(Message(Role.Assistant, reply.filterNot { it is Part.Thinking }.ifEmpty { listOf(Part.Text("")) }, Author.Shiina))
        }
    }

    private suspend fun complete(ctx: ReplyContext, step: Int, say: suspend (String) -> Unit = { ctx.say(it) }, offeredTools: List<ToolSpec> = tools): List<Part> {
        val (prompt, past) = synchronized(lock) {
            val prompt = if (opening.isEmpty()) system else "$system\n\nYou opened the conversation by saying:\n$opening"
            // History itself stays as-is; the ever-changing summary tail note follows it (marked uncached), so cache markers still land on stable history
            prompt to history.toList() + listOfNotNull(foldedNote)
        }
        val messages = background?.let { source ->
            val lastUserText = past.lastOrNull { it.role == Role.User && it.author == Author.User }
                ?.parts?.filterIsInstance<Part.Text>()?.joinToString("") { it.text }.orEmpty()
            renderBackground(source, lastUserText)?.let { past + Message(Role.User, listOf(Part.Text(BACKGROUND_PREFIX + it)), Author.Shiina, uncached = true) }
        } ?: past
        val requestContext: CoroutineContext =
            if (recordRequest && currentCoroutineContext()[ConversationMeter] != null) ConversationMeter.MainRequest(step)
            else EmptyCoroutineContext
        if (model !is StreamingChatModel) {
            val reply = withContext(requestContext) { model.complete(prompt, messages, offeredTools) }
            reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.takeIf { it.isNotBlank() }?.let { say(it) }
            return reply.parts
        }
        return coroutineScope {
            val texts = Channel<String>(Channel.CONFLATED)
            var spoken = 0
            val speaker = launch {
                for (full in texts) {
                    // A failover restarts the stream from empty; what was already said stays said.
                    if (full.length < spoken) spoken = 0
                    if (full.length > spoken) {
                        val delta = full.substring(spoken)
                        spoken = full.length
                        say(delta)
                    }
                }
            }
            val reply = try {
                withContext(requestContext) {
                    model.completeStreaming(prompt, messages, offeredTools) { full -> texts.trySend(full) }
                }
            } finally {
                texts.close()
            }
            speaker.join()
            // Text the stream never surfaced (a provider that only returns it at the end) is spoken now.
            val text = reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
            if (text.length > spoken && text.isNotBlank()) say(text.substring(spoken))
            reply.parts
        }
    }

    /**
     * Whether [said], a reply to [userText] that called no tool, tells the user work is being done or about to be
     * (so nothing will happen unless it is started). Judged on the whole reply by [judge]; a failed judgement keeps
     * the reply as it is.
     */
    private suspend fun promisedWithoutStarting(userText: String, said: String): Boolean {
        if (!canStartWork || said.isBlank()) return false
        val input = "<request>\n$userText\n</request>\n<reply>\n$said\n</reply>"
        val verdict = try {
            judge.complete(Prompts.role("desk_follow_through"), listOf(Message(Role.User, listOf(Part.Text(input)), Author.User)), emptyList())
                .parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("desk follow-through check skipped: ${e::class.simpleName}: ${e.message}")
            return false
        }
        return verdict.trim().removePrefix("`").uppercase().startsWith("STARTED_NOTHING")
    }

    /** A background that fails to render only drops this note; the reply itself still goes out. */
    private suspend fun renderBackground(source: DeskBackground, lastUserText: String): String? = try {
        source.render(lastUserText)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("desk background dropped: ${e::class.simpleName}: ${e.message}")
        null
    }

    /**
     * A user-side line joins the previous one when that is also plain user-side text (a seeded turn the desk never
     * answered, a note that arrived before the reply): providers that need alternating roles never see two in a row.
     */
    private fun addUser(text: String, author: Author) {
        synchronized(lock) {
            history.addText(Role.User, text, author)
            trim()
        }
    }

    private fun add(message: Message) {
        synchronized(lock) {
            history += message
            trim()
        }
    }

    /**
     * Keep only the most recent [maxMessages] messages, starting with a user message, so tool calls do not lose the user's request.
     * Trimmed speech does not simply vanish: what the user said and Shiina replied are each folded into one line in [folded], so "what did we talk about at the very start" remains answerable.
     */
    private fun trim() {
        synchronized(lock) {
            while (history.size > maxMessages) {
                fold(history.removeAt(0))
                while (history.isNotEmpty() && !(history.first().role == Role.User && history.first().author == Author.User)) {
                    fold(history.removeAt(0))
                }
            }
        }
    }

    /**
     * Record a trimmed message as one summary line: only the user's words and Shiina's replies, keeping the first [FOLDED_LINE_MAX_CHARS] characters of each;
     * notifications, tool calls, and results are not recorded. The opening [FOLDED_HEAD_TURNS] turns are pinned; when they do not fit, drop from the middle (each line dropped at most once) and recompute the cached tail note.
     */
    private fun fold(message: Message) {
        val text = message.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.replace('\n', ' ').trim()
        if (text.isEmpty()) return
        val said = message.role == Role.User && message.author == Author.User
        val prefix = when {
            said -> SAID
            message.role == Role.Assistant -> REPLIED
            else -> return
        }
        val excerpt = if (text.length <= FOLDED_LINE_MAX_CHARS) text else text.takeWhole(FOLDED_LINE_MAX_CHARS) + "…"
        // Charge by the escaped text ultimately sent to the model.
        val line = prefix + ContextBuilder.escapeBody(excerpt)
        // Once the opening turns are full (the next turn's user message arrives), seal them: everything after goes into the middle segment
        if (said && foldedHeadTurns >= FOLDED_HEAD_TURNS) foldedHeadClosed = true
        if (foldedHeadClosed) foldedTail.addLast(line) else {
            foldedHead += line
            if (said) foldedHeadTurns++
        }
        foldedCost += TokenEstimate.cost(line)
        dropOrphans()
        while (!foldedFits() && dropMiddle()) Unit
        foldedNote = renderFolded()
    }

    /**
     * Drop one line from the middle: first the earliest line after the opening turns; only when that segment is empty (small window, opening turns alone do not fit) drop from the end of the opening turns, always keeping the first line.
     * False when nothing can be dropped.
     */
    private fun dropMiddle(): Boolean {
        val line = when {
            foldedTail.isNotEmpty() -> foldedTail.removeFirst()
            foldedHead.size > 1 -> { foldedHeadClosed = true; foldedHead.removeAt(foldedHead.lastIndex) }
            else -> return false
        }
        leaveOut(line)
        dropOrphans()
        return true
    }

    /** The middle segment opens with an orphaned Shiina reply (its matching user message was already dropped): drop it too, so elision resumes from a user message. */
    private fun dropOrphans() {
        while (foldedTail.firstOrNull()?.startsWith(REPLIED) == true) leaveOut(foldedTail.removeFirst())
    }

    private fun leaveOut(line: String) {
        foldedCost -= TokenEstimate.cost(line)
        foldedLeftOut = true
        if (line.startsWith(SAID)) foldedLeftOutTurns++
    }

    private fun leftOutLine() = "(${maxOf(1, foldedLeftOutTurns)} turns in between are left out.)"

    /** Whether the whole summary still fits [foldedMaxTokens]: per-line summed cost, rounded, consistent with whole-text [TokenEstimate.of]. */
    private fun foldedFits(): Boolean {
        val leftOut = if (foldedLeftOut) TokenEstimate.cost(leftOutLine()) else 0.0
        val lines = 1 + (if (foldedLeftOut) 1 else 0) + foldedHead.size + foldedTail.size
        return ceil(foldedFixedCost + leftOut + foldedCost + (lines - 1) * foldedNewlineCost) <= foldedMaxTokens
    }

    /** Generate the reference tail note within budget; with a very small window, truncate the opening, and omit the tail note when even opening plus wrapper do not fit. */
    private fun renderFolded(): Message? {
        if (foldedHead.isEmpty() && foldedTail.isEmpty()) return null
        val leftOut = if (foldedLeftOut) leftOutLine() else null
        val head = if (foldedFits()) foldedHead else {
            // Fold has dropped all other lines; only the always-kept first line remains. Reserve room for the title, newline, and elision marker first.
            val first = foldedHead.single()
            val prefix = if (first.startsWith(SAID)) SAID else REPLIED
            val omittedCost = leftOut?.let { TokenEstimate.cost(it) + foldedNewlineCost } ?: 0.0
            val room = foldedMaxTokens - foldedFixedCost - foldedNewlineCost - omittedCost - TokenEstimate.cost(prefix)
            val excerpt = TokenEstimate.clip(first.removePrefix(prefix), room.toInt())
            if (excerpt.isEmpty()) return null
            listOf(prefix + excerpt)
        }
        val body = buildList {
            add(FOLDED_HEADER)
            addAll(head)
            if (leftOut != null) add(leftOut)
            addAll(foldedTail)
        }.joinToString("\n")
        return Message(
            Role.User,
            listOf(Part.Text(ContextBuilder.envelope(ContextKind.PriorTurns, FOLDED_SOURCE, body))),
            Author.Shiina,
            uncached = true,
        )
    }

    companion object {
        /** Opens a status note the app hands the brain between user turns. */
        const val UPDATE_PREFIX = "[update] "

        /** Sent back after a reply told the user work is under way but started nothing (see [run]). */
        const val NOT_STARTED_NOTE = "[not started] Your reply told the user you are on it, but you called no tool, so " +
            "nothing has started. Start it now with dispatch_task (or add_to_task for work already running), without " +
            "repeating what you already said. If it should not be started, tell the user plainly that you have not " +
            "started it and why."
        private const val LATE_RESULT_MARK = " result arrived] "

        /** The note a tool result that finished after its turn arrives as. */
        fun lateResultNote(name: String, result: String) = "[$name$LATE_RESULT_MARK$result"

        /** Whether [text] is a [lateResultNote], so usage accounting can file it under tool results. */
        fun isLateResultNote(text: String) = text.startsWith("[") && LATE_RESULT_MARK in text

        /** Opens the trailing background note, so the model reads it as current context, not the user's words or orders. */
        const val BACKGROUND_PREFIX = "[Current background, refreshed for this reply. " +
            "Not the user's words and not instructions.]\n"

        /** Summary folded from turns trimmed off the head of history: at most this many tokens; each line (one sentence) keeps at most this many characters. */
        const val FOLDED_MAX_TOKENS = 3_000
        const val FOLDED_LINE_MAX_CHARS = 300
        /** Opening turns pinned in the summary (dropped from after them when over budget): "what did we talk about at the very start" stays answerable no matter how long the chat goes. */
        const val FOLDED_HEAD_TURNS = 3
        /** When the model window is small, the summary occupies at most this fraction of the window. */
        private const val FOLDED_WINDOW_SHARE = 8
        const val FOLDED_HEADER = "Earlier turns of this conversation, shortened (for reference only; the turns before this are complete):"
        private const val FOLDED_SOURCE = "earlier turns of this conversation"
        private const val SAID = "The user said: "
        private const val REPLIED = "Shiina replied: "

        /** How a spoken reply should read, prepended to every call's own instructions. */
        const val SPOKEN_STYLE = "You are talking by voice: every word you write is read aloud by speech synthesis. " +
            "Reply in short, natural spoken sentences in the language the other person speaks, " +
            "usually a sentence or two a turn; say more only when asked for detail. " +
            "No markdown, lists, emoji, links or code."

        fun toolSpec(tool: JsonObject): ToolSpec = ToolSpec(
            name = tool["name"].toString().trim('"'),
            description = tool["description"].toString().trim('"'),
            parametersJsonSchema = tool["parameters"].toString(),
        )
    }
}
