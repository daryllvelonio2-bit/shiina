package com.example.shiina.core.general

import com.example.shiina.core.screen.observation.ObsKind
import com.example.shiina.core.screen.observation.Observation
import com.example.shiina.core.learn.memory.Change
import com.example.shiina.core.learn.memory.MemoryRecord
import com.example.shiina.core.learn.memory.RecordScope
import com.example.shiina.core.learn.memory.MemoryContext
import com.example.shiina.core.learn.memory.MemoryIndex
import com.example.shiina.core.learn.memory.MemoryKind
import com.example.shiina.core.learn.memory.MemoryRejected
import com.example.shiina.core.learn.memory.MemorySource
import com.example.shiina.core.learn.memory.MemoryStore
import com.example.shiina.core.prompt.Feedback
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.ArgError
import com.example.shiina.core.tool.Args
import com.example.shiina.core.tool.Concurrency
import com.example.shiina.core.tool.EvidenceLog
import com.example.shiina.core.tool.Risk
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.ToolDef
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.tool.argStr
import com.example.shiina.core.tool.fail
import com.example.shiina.core.tool.ok
import com.example.shiina.core.tool.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

private const val MEMORY_SEARCH_LIMIT = 8

/**
 * Rejected by rule (not said by the user, no explicit edit/delete request): this is the reply for this entry, not an operation failure. It does not count toward consecutive failures --
 * when the user asks to remember several entries at once, rejecting a few of them is normal; if the whole task were stopped for "consecutive operation failures" over that, the entries already stored would also count as failures.
 * Still marked unrecoverable: do not retry the same entry. Real faults like a full store or unreadable content do not go through here.
 *
 * Cap: the same entry (same parameters, same reason) is resubmitted as-is, or more than [com.example.shiina.core.tool.MAX_QUIET_MEMORY_REFUSALS] entries are rejected in one task,
 * then it is no longer marked "does not count as failure", and three in a row are stopped by the guard (see [ToolContext.noteMemoryRefusal]).
 */
private fun refused(ctx: ToolContext, a: Args, error: String, message: String): ToolExecution {
    val result = fail(error, message, recoverable = false)
    return if (ctx.noteMemoryRefusal("${a.tool.name}|$error|${a.o}")) ToolExecution(JsonObject(result.content + ("counts_as_failure" to JsonPrimitive(false))))
    else result
}

/** Provided only when memory and what the user said this time are both available. */
private fun memoryOn(ctx: ToolContext) = ctx.config.memory != null && ctx.config.utterances != null

/**
 * The P3 three-choice save gate (tasks): ask with 3 buttons; no answer =
 * deny. Exact-label match on the washed answer; free text containing
 * `global` → global, `session|folder` → session, `no|deny|don't` → deny;
 * anything else → deny (never auto-approve).
 */
internal enum class SaveScope { Session, Global, Denied }

internal object MemorySaveGate {
    internal val CHOICES = listOf("Save to this session", "Save globally", "Deny")

    internal suspend fun ask(ctx: ToolContext, subject: String, predicate: String, obj: String): SaveScope {
        val ask = ctx.ask ?: return SaveScope.Denied
        val answer = ask.awaitAnswer(
            "Shiina wants to remember: $subject.$predicate = $obj",
            CHOICES,
        ) ?: return SaveScope.Denied
        val a = answer.trim().lowercase()
        return when {
            a in CHOICES.map { it.lowercase() } -> when (a) {
                "save globally" -> SaveScope.Global
                "deny" -> SaveScope.Denied
                else -> SaveScope.Session
            }
            "global" in a -> SaveScope.Global
            "session" in a || "folder" in a -> SaveScope.Session
            "deny" in a || "don't" in a || a == "no" || a.startsWith("not ") -> SaveScope.Denied
            else -> SaveScope.Denied
        }
    }
}

internal object MemorySearch : AgentTool {
    override val verb = Verb.MemorySearch
    override val label = "Search memory"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("memory_search",
        Prompts.tool("memory_search"),
        mapOf("query" to str("Words to look for, 1-100 characters.")), listOf("query"))

    override fun available(ctx: ToolContext) = memoryOn(ctx)

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val q = a.str("query", max = 100)!!
        // Lookup, not relevance recall: the same word appearing in several memories is still listed, so a later edit/delete can find the entry the user means
        val found = MemoryIndex(ctx.config.memory!!.items.value).lookup(q, MEMORY_SEARCH_LIMIT)
        ctx.noteMemorySearch(found.map { (m, _) -> m.id })
        return ok {
            put("memories", JsonArray(found.map { (m, _) ->
                buildJsonObject {
                    put("id", m.id); put("kind", m.kind.name); put("content", m.content)
                    // Summarized by Shiina itself: not said by the user, mark it as such
                    if (m.source.type == MemoryContext.INFERRED) put("inferred", true)
                }
            }))
        }
    }

    /** Entries in memory are what the user said earlier: hand them to verification as user-given facts. Entries Shiina summarized itself were not said by the user, so give them as a separate tool-found fact. */
    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog): List<Observation> {
        if (r.content["ok"] != JsonPrimitive(true)) return emptyList()
        val (own, said) = (r.content["memories"] as? JsonArray).orEmpty().partition { (it as? JsonObject)?.get("inferred") == JsonPrimitive(true) }
        fun lines(list: List<JsonElement>, head: String) =
            list.joinToString("\n", head) { m -> ((m as? JsonObject)?.get("content") as? JsonPrimitive)?.contentOrNull.orEmpty() }
        return listOfNotNull(
            said.takeIf { it.isNotEmpty() }?.let { Observation(ObsKind.UserSaid, lines(it, "Memory search '${o.argStr("query")}':\n"), source = "memory") },
            // The summarized entries are tool-found material, not user-given facts: enter them in the ledger with their source stated
            own.takeIf { it.isNotEmpty() }?.let {
                Observation(ObsKind.Fact, lines(it, "Memory search '${o.argStr("query")}' findings that Shiina summarized earlier (not said by the user):\n"), source = "memory")
            },
        )
    }
}

/** Only changes Shiina's own memory; does not touch the screen or the outside world. */
internal object MemorySave : AgentTool {
    override val verb = Verb.MemorySave
    override val label = "Write memory"
    override val risk = Risk.Read
    override val def = ToolDef("memory_save",
        Prompts.tool("memory_save"),
        mapOf(
            "kind" to str("fact = about the user, preference = what the user likes, procedure = how the user wants a kind of task done.", listOf("fact", "preference", "procedure")),
            "content" to str("One sentence in the third person, at most 200 characters, e.g. the user does not want cilantro when ordering takeout."),
            "quote" to str("The user's exact words this is based on."),
            "keywords" to buildJsonObject {
                put("type", "array"); put("description", "Optional, up to 8 search words incl. synonyms.")
                put("items", buildJsonObject { put("type", "string") })
            },
        ), listOf("kind", "content", "quote"))

    override fun available(ctx: ToolContext) = memoryOn(ctx)

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val kind = a.str("kind")!!.let { k -> MemoryKind.entries.find { it.name == k } ?: throw ArgError("kind", "must be fact, preference or procedure") }
        val content = a.str("content", max = MemoryStore.MAX_CONTENT)!!
        val quote = a.str("quote", max = 1000)!!
        val keywords = a.strList("keywords", 0, MemoryStore.MAX_KEYWORDS, itemMax = 30) ?: emptyList()
        val utterances = ctx.config.utterances!!
        // The quote comes from the user's own words this turn, or a strictly recorded explicit confirmation in the previous turn; screen, web page, and assistant suggestions themselves do not count
        if (!utterances.containsMemoryQuote(quote)) return refused(ctx, a, "quote_not_from_user", Feedback["memory.quote_not_from_user"])
        val store = ctx.config.memory!!
        // Even if the quote matches, concrete values in the content (addresses, numbers, names) must also have been said by the user; they cannot be filled in from the screen.
        // When the user has enabled "let Shiina summarize and remember on its own" and this turn explicitly asked it to remember, do not reject: store it, but record the source as Shiina-summarized, not pretending the user said it
        val inferred = (listOf(content) + keywords).any { utterances.unsupportedMemorySpecifics(it, quote).isNotEmpty() }
        if (inferred) {
            if (!store.inferenceAllowed()) return refused(ctx, a, "content_not_from_user", Feedback["memory.content_not_from_user"])
            // Even then it is not anything-goes: the quote must fall in the half-sentence the user themselves said this turn asking it to remember.
            // Otherwise any sentence like "look at this web page for me" could be used as a quote to store screen and web text;
            // quoting the first half of "don't remember my address, remember I like tea" is also not allowed -- the remember-request is in the second half
            if (utterances.quotedClauses(quote).none { clauses -> clauses.any(MemoryRequests::asksToRemember) }) {
                return refused(ctx, a, "inference_not_requested", Feedback["memory.inference_not_requested"])
            }
        }
        // When the user asked to remember and the content comes from their own words: store it as is, passwords and numbers included ("remember my home wifi password is ..."); the user's request is the basis.
        // Shiina-summarized content (whose concrete values were not said by the user) still goes through the sensitive-information check
        val db = ctx.config.memoryDb
        if (db != null) {
            val subject = when (kind) {
                MemoryKind.procedure -> "workflow"
                else -> "user"
            }
            val predicate = when (kind) {
                MemoryKind.preference -> "preference"
                MemoryKind.procedure -> "procedure"
                else -> "fact"
            }
            val obj = content.trim().take(240)
            // Single-writer dedupe: if any writer (talker direct, saver,
            // manual, or an earlier task) already stored this normalized
            // fact — or the user denied it — never prompt again.
            val thread = ctx.config.conversationId
            val dupScopes = listOfNotNull(
                RecordScope.Global,
                thread?.let { RecordScope.Session(it) },
            )
            db.findDuplicate(dupScopes, subject, predicate, obj)?.let { existing ->
                return ok {
                    put("id", existing.id); put("kind", kind.name); put("status", "already_saved")
                    put("scope", if (existing.scope == RecordScope.Global) "global" else "session")
                }.committing()
            }
            if (db.isDeniedAny(dupScopes, subject, predicate, obj)) {
                return refused(ctx, a, "denied_memory", "This was denied before; nothing was written.")
            }
            // P3: gated scoped write. Deny (or no answer) writes the
            // fingerprint so the same proposal is not re-asked for 30 days.
            when (MemorySaveGate.ask(ctx, subject, predicate, obj)) {
                SaveScope.Denied -> {
                    if (thread != null) {
                        db.deny(RecordScope.Session(thread), subject, predicate, obj)
                    }
                    return refused(ctx, a, "save_denied", "The user declined this memory save; nothing was written.")
                }
                SaveScope.Session -> {
                    if (thread == null) return fail("no_session", "This task has no session to save into; save globally instead.", recoverable = true)
                    if (db.isDenied(RecordScope.Session(thread), subject, predicate, obj)) {
                        return refused(ctx, a, "denied_memory", "This was denied before; nothing was written.")
                    }
                    val stored = db.put(
                        RecordScope.Session(thread),
                        MemoryRecord(
                            id = "", subject = subject, predicate = predicate, obj = obj,
                            category = when (kind) {
                                MemoryKind.preference -> "user_profile"
                                MemoryKind.procedure -> "procedure"
                                else -> "fact"
                            },
                            sourceType = if (inferred) MemoryContext.INFERRED else "user_said",
                            quote = quote.trim(), conversationId = thread, body = content.trim(),
                            tags = keywords,
                        ),
                    )
                    return ok {
                        put("id", stored.id); put("kind", kind.name); put("status", "active")
                        put("scope", "session")
                        if (inferred) { put("inferred", true); put("note", Feedback["memory.saved_as_inferred"]) }
                    }.committing()
                }
                SaveScope.Global -> {
                    if (db.isDenied(RecordScope.Global, subject, predicate, obj)) {
                        return refused(ctx, a, "denied_memory", "This was denied before; nothing was written.")
                    }
                    val stored = db.put(
                        RecordScope.Global,
                        MemoryRecord(
                            id = "", subject = subject, predicate = predicate, obj = obj,
                            category = when (kind) {
                                MemoryKind.preference -> "user_profile"
                                MemoryKind.procedure -> "procedure"
                                else -> "fact"
                            },
                            sourceType = if (inferred) MemoryContext.INFERRED else "user_said",
                            quote = quote.trim(), conversationId = thread, body = content.trim(),
                            tags = keywords,
                        ),
                    )
                    return ok {
                        put("id", stored.id); put("kind", kind.name); put("status", "active")
                        put("scope", "global")
                        if (inferred) { put("inferred", true); put("note", Feedback["memory.saved_as_inferred"]) }
                    }.committing()
                }
            }
        }
        val added = store.add(kind, content, keywords, MemorySource(if (inferred) MemoryContext.INFERRED else "user_said", quote.trim(),
            ctx.config.conversationId, store.clock(), ctx.config.runSpec?.provenance?.origin?.name), userAsked = !inferred)
        added.getOrNull()?.let(ctx::noteSaved)
        return added.fold(
            onSuccess = { c ->
                ok {
                    put("id", c.item.id); put("kind", c.item.kind.name); put("status", c.item.status.name)
                    if (inferred) { put("inferred", true); put("note", Feedback["memory.saved_as_inferred"]) }
                }.committing()
            },
            onFailure = { e ->
                when ((e as? MemoryRejected)?.code) {
                    "sensitive" -> refused(ctx, a, "sensitive", Feedback["memory.sensitive"])
                    "memory_full" -> fail("memory_full", Feedback["memory.full"], recoverable = false)
                    "unavailable" -> fail("memory_unavailable", Feedback["memory.unavailable"], recoverable = false)
                    "too_long" -> throw ArgError("content", "must be 1-${MemoryStore.MAX_CONTENT} characters")
                    else -> throw e
                }
            },
        )
    }
}

/** When the user explicitly requested it this turn, edit or delete one entry by the stable id returned from memory_search; changes go through the existing result-notice and undo mechanism. */
internal object MemoryEdit : AgentTool {
    override val verb = Verb.MemoryEdit
    override val label = "Edit memory"
    override val risk = Risk.Read
    override val def = ToolDef("memory_edit",
        Prompts.tool("memory_edit"),
        mapOf(
            "op" to str("update = replace content and optionally keywords; delete = forget the entry.", listOf("update", "delete")),
            "id" to str("Exact stable id returned by memory_search. Never guess an id or choose between multiple plausible entries."),
            "content" to str("For update: the replacement sentence, at most 200 characters."),
            "quote" to str("The current user message explicitly requesting this update or deletion."),
            "keywords" to buildJsonObject {
                put("type", "array"); put("description", "For update: optional replacement search words, up to 8.")
                put("items", buildJsonObject { put("type", "string") })
            },
        ), listOf("op", "id", "quote"))

    override fun available(ctx: ToolContext) = memoryOn(ctx)

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val op = a.str("op")!!
        val id = a.str("id", max = 200)!!
        val quote = a.str("quote", max = 1000)!!
        val content = a.str("content", max = MemoryStore.MAX_CONTENT)
        val keywords = a.strList("keywords", 0, MemoryStore.MAX_KEYWORDS, itemMax = 30)
        if (op == "update" && content == null) throw ArgError("content", "required for update")
        val utterances = ctx.config.utterances!!
        // Judge negation from the full original wording including the quote, so the model does not extract only "delete" from "do not delete".
        val messages = utterances.matchingCurrentMessages(quote)
        if (messages.isEmpty()) return refused(ctx, a, "quote_not_from_user", Feedback["memory.edit_quote_not_from_user"])
        if (op != "update" && op != "delete") throw ArgError("op", "must be update or delete")
        // The words explicitly say to edit (delete), do not say not to, and are not a mere question like "if I said ... what would you do"; phrasings for each language are in MemoryRequests
        if (!MemoryRequests.requested(op, quote, messages)) return refused(ctx, a, "edit_not_requested", Feedback["memory.edit_not_requested"])
        val candidates = ctx.memorySearchCandidates()
        if (candidates == null || id !in candidates) {
            return fail("not_found", Feedback["memory.not_found"], recoverable = true)
        }
        if (candidates.size > 1 && !quotesExactId(quote, id)) {
            return fail("ambiguous_target", Feedback["memory.ambiguous_target"], recoverable = false)
        }
        val store = ctx.config.memory!!
        // This entry as it originally was: concrete values already in it (addresses, numbers, names) carried over do not count as newly added
        val before = store.items.value.firstOrNull { it.id == id }
        var carried = false
        if (op == "update") {
            val texts = listOf(content!!) + keywords.orEmpty()
            val known = before?.let { listOf(it.content) + it.keywords }.orEmpty()
            if (texts.any { utterances.unsupportedEditSpecifics(it, quote, known).isNotEmpty() }) {
                return refused(ctx, a, "content_not_from_user", Feedback["memory.edit_content_not_from_user"])
            }
            // The new content contains concrete values that only stand because of the original entry (not said by the user this turn)
            carried = texts.any { utterances.unsupportedSpecifics(it, quote).isNotEmpty() }
        }
        // An entry Shiina summarized itself is still its summary after rewriting: its concrete values still were not said by the user. Only when the user said all the content themselves this turn is it re-recorded as user-said
        val type = if (carried && before?.source?.type == MemoryContext.INFERRED) MemoryContext.INFERRED else "user_said"
        val changed: Result<Change> = when (op) {
            "update" -> store.update(id, content!!, keywords,
                MemorySource(type, quote.trim(), ctx.config.conversationId, store.clock(), ctx.config.runSpec?.provenance?.origin?.name), userAsked = true)
            "delete" -> store.forget(id)
            else -> throw ArgError("op", "must be update or delete")
        }
        changed.getOrNull()?.let(ctx::noteSaved)
        return changed.fold(
            onSuccess = { c ->
                ok {
                    put("op", op); put("id", id)
                    when (c) {
                        is Change.Updated -> { put("kind", c.item.kind.name); put("status", c.item.status.name) }
                        is Change.Forgot -> put("deleted", true)
                        else -> Unit
                    }
                }.committing()
            },
            onFailure = { e ->
                when ((e as? MemoryRejected)?.code) {
                    "unavailable" -> fail("memory_unavailable", Feedback["memory.unavailable"], recoverable = false)
                    "not_found" -> fail("not_found", Feedback["memory.not_found"], recoverable = true)
                    "duplicate_id" -> fail("ambiguous_target", Feedback["memory.ambiguous_target"], recoverable = false)
                    "too_long" -> throw ArgError("content", "must be 1-${MemoryStore.MAX_CONTENT} characters")
                    else -> throw e
                }
            },
        )
    }

    private fun quotesExactId(quote: String, id: String): Boolean =
        Regex("(?<![A-Za-z0-9_-])" + Regex.escape(id) + "(?![A-Za-z0-9_-])").containsMatchIn(quote)
}
