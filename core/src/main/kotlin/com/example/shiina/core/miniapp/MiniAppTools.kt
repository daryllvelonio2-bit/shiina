package com.example.shiina.core.miniapp

import com.example.shiina.core.model.TokenEstimate
import com.example.shiina.core.model.takeWhole
import com.example.shiina.core.prompt.Feedback
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.screen.observation.Untrusted
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.ArgError
import com.example.shiina.core.tool.Args
import com.example.shiina.core.tool.Concurrency
import com.example.shiina.core.tool.Entry
import com.example.shiina.core.tool.Risk
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.ToolDef
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.tool.bool
import com.example.shiina.core.tool.fail
import com.example.shiina.core.tool.int
import com.example.shiina.core.tool.obj
import com.example.shiina.core.tool.objArray
import com.example.shiina.core.tool.ok
import com.example.shiina.core.tool.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put

internal object MiniAppGroup {
    val tools: List<AgentTool> = listOf(MiniAppOpen, MiniAppQuery, MiniAppRun, MiniAppUndo, MiniAppSave)
}

/** Reading one in-package file gives at most this many tokens; beyond that it is truncated with an explanation. */
private const val FILE_MAX_TOKENS = 8_000
/** In the opening index and lists, forShiina is truncated to this many characters (design doc section 10.2). */
private const val FOR_SHIINA_CHARS = 60

private const val ID_DESC = "Mini app id, e.g. ledger-3f9a (from miniapp_open without id)."

/** Lists everything, reads a card, reads one file; the entry point; calling it expands this set. */
internal object MiniAppOpen : AgentTool {
    override val capability: String get() = MINIAPP
    override val verb = Verb.MiniAppOpen
    override val label = "Open miniapp"
    override val risk = Risk.Read
    override val offScreen = true
    override val concurrency = Concurrency.ParallelSafe
    override val entry = Entry.Opens
    override val def = ToolDef("miniapp_open",
        Prompts.tool("miniapp_open"),
        mapOf(
            "id" to str("$ID_DESC Leave out to list all mini apps."),
            "file" to str("Path of one file in the app to read in full, e.g. ui/index.html or app.json. Needs id."),
        ))

    override fun available(ctx: ToolContext) = ctx[MiniAppCapability.KEY] != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val cap = ctx[MiniAppCapability.KEY]!!
        val id = a.str("id", max = 80)
        val file = a.str("file", max = 200)
        if (id == null) {
            if (file != null) throw ArgError("file", "needs id")
            val apps = cap.port.list().also(cap::remember).filter { cap.spec.miniappScope == null || it.id == cap.spec.miniappScope }
            return ok {
                put("count", apps.size)
                put("apps", apps.joinToString("\n", transform = ::line))
                if (apps.isEmpty()) put("note", Feedback["miniapp.none"])
            }
        }
        outOfScope(cap, id)?.let { return it }
        if (file == null) {
            val card = cap.port.card(id) ?: return noApp(id)
            return ok { put("id", id); put("card", foreign(cap, id, card)) }
        }
        val text = cap.port.file(id, file) ?: return if (cap.port.card(id) == null) noApp(id)
        else fail("miniapp_no_file", Feedback.format("miniapp.no_file", "id" to id, "path" to file))
        val shown = clip(text)
        return ok {
            put("id", id)
            put("path", file)
            put("content", foreign(cap, id, shown))
            put("truncated", shown.length < text.length)
            if (shown.length < text.length) put("note", Feedback.format("miniapp.file_truncated", "shown" to shown.length, "total" to text.length))
        }
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext): String? = (o["id"] as? JsonPrimitive)?.content

    /**
     * One line per miniapp: id . name . forShiina (truncated) . each table's row count.
     * Someone else's are marked imported, with name and forShiina moved below and wrapped in the untrusted marking (design doc section 4).
     */
    private fun line(app: IndexApp): String {
        val forShiina = app.forShiina.takeIf { it.isNotBlank() }?.let { if (it.length > FOR_SHIINA_CHARS) it.takeWhole(FOR_SHIINA_CHARS) + "…" else it }
        val tables = app.tables.entries.joinToString(", ") { (t, n) -> "$t $n" }.takeIf { it.isNotEmpty() }
        if (!app.foreign) return listOfNotNull(app.id, app.name, forShiina, tables).joinToString(" · ")
        return listOfNotNull(app.id, tables, "imported").joinToString(" · ") + "\n" +
            Untrusted.wrap(listOfNotNull(app.name, forShiina).joinToString(" · "), "miniapp:${app.id}")
    }

    /** Another person's miniapp: its card and file texts are wrapped in the untrusted marking; one's own is given as-is. */
    private fun foreign(cap: MiniAppCapability, id: String, text: String): String =
        if (cap.foreign(id)) Untrusted.wrap(text, "miniapp:$id") else text

    /** Over [FILE_MAX_TOKENS], truncates to the largest fitting prefix (surrogate pairs are not split). */
    private fun clip(text: String): String {
        val tokens = TokenEstimate.of(text)
        if (tokens <= FILE_MAX_TOKENS) return text
        var cut = (text.length.toLong() * FILE_MAX_TOKENS / tokens).toInt()
        while (cut > 0 && TokenEstimate.of(text.substring(0, cut)) > FILE_MAX_TOKENS) cut = cut * 9 / 10
        if (cut > 0 && text[cut - 1].isHighSurrogate()) cut--
        return text.substring(0, cut)
    }
}

/** Runs a declared query/aggregate action, or one read-only SQL statement; the result is an untrusted compact table. */
internal object MiniAppQuery : AgentTool {
    override val capability: String get() = MINIAPP
    override val verb = Verb.MiniAppQuery
    override val label = "Query miniapp"
    override val risk = Risk.Read
    override val offScreen = true
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("miniapp_query",
        Prompts.tool("miniapp_query"),
        mapOf(
            "id" to str(ID_DESC),
            "action" to str("A declared query or aggregate action. Give action or sql, not both."),
            "sql" to str("One read-only SELECT (or WITH … SELECT) on this app's tables. Give action or sql, not both."),
            "params" to obj("With action: the action's filter parameters. With sql: {\"args\": [values for each ?]}."),
        ), listOf("id"))

    override fun available(ctx: ToolContext) = ctx[MiniAppCapability.KEY] != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val cap = ctx[MiniAppCapability.KEY]!!
        val id = a.str("id", max = 80)!!
        val action = a.str("action", max = 40)
        val sql = a.str("sql", max = 4_000)
        if ((action == null) == (sql == null)) throw ArgError("action", "give either action or sql")
        val params = a.obj("params") ?: JsonObject(emptyMap())
        outOfScope(cap, id)?.let { return it }
        if (sql != null) cap.note(id, "raw_sql")
        return when (val r = cap.port.query(id, action, sql, params, forModel = true)) {
            is ActionResult.Rows -> rows(id, r)
            is ActionResult.Rejected -> rejected(id, r)
            else -> error("query returned $r")
        }
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext): String? = (o["id"] as? JsonPrimitive)?.content
}

/** Runs a declared action; writes return the undo number. */
internal object MiniAppRun : AgentTool {
    override val capability: String get() = MINIAPP
    override val verb = Verb.MiniAppRun
    override val label = "Use miniapp"
    override val risk = Risk.Write
    override val offScreen = true
    override val logged = true
    override val def = ToolDef("miniapp_run",
        Prompts.tool("miniapp_run"),
        mapOf(
            "id" to str(ID_DESC),
            "action" to str("Name of a declared action, as listed in the app's card."),
            "params" to obj("The action's parameters by name, e.g. {\"amount\": 30, \"note\": \"lunch\"}. Money in the main currency unit (12.5)."),
        ), listOf("id", "action"))

    override fun available(ctx: ToolContext) = ctx[MiniAppCapability.KEY] != null && ctx.config.runSpec?.readOnly != true

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val cap = ctx[MiniAppCapability.KEY]!!
        val id = a.str("id", max = 80)!!
        val action = a.str("action", max = 40)!!
        val params = a.obj("params") ?: JsonObject(emptyMap())
        outOfScope(cap, id)?.let { return it }
        val r = cap.port.run(id, action, params, cap.writer, allowAsk = false)
        if (r is ActionResult.Rejected && r.code == "bad_params") cap.note(id, "rejected_params")
        return outcome(cap, id, r)
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext): String? = target(o)
}

/** Undoes one batch by undo number; the undo itself is also a batch. */
internal object MiniAppUndo : AgentTool {
    override val capability: String get() = MINIAPP
    override val verb = Verb.MiniAppUndo
    override val label = "Undo changes in miniapp"
    override val risk = Risk.Write
    override val offScreen = true
    override val logged = true
    override val def = ToolDef("miniapp_undo",
        Prompts.tool("miniapp_undo"),
        mapOf(
            "id" to str(ID_DESC),
            "batch" to int("Undo number (batch) returned by the write to undo.", 1),
        ), listOf("id", "batch"))

    override fun available(ctx: ToolContext) = ctx[MiniAppCapability.KEY] != null && ctx.config.runSpec?.readOnly != true

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val cap = ctx[MiniAppCapability.KEY]!!
        val id = a.str("id", max = 80)!!
        val batch = a.int("batch", 1, Int.MAX_VALUE)!!
        outOfScope(cap, id)?.let { return it }
        return outcome(cap, id, cap.port.undo(id, batch.toLong(), cap.writer))
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext): String? = target(o)
}

/** Creates a miniapp, or saves a new version of an existing one (design doc section 11); not offered inside a feed Run. */
internal object MiniAppSave : AgentTool {
    override val capability: String get() = MINIAPP
    override val verb = Verb.MiniAppSave
    override val label = "Save miniapp"
    override val risk = Risk.Write
    override val offScreen = true
    override val logged = true
    override val def = ToolDef("miniapp_save",
        Prompts.tool("miniapp_save"),
        mapOf(
            "id" to str("Id of the mini app to change. Leave out to create a new one."),
            "baseVersion" to int("The version you opened (from the card); required when changing an app.", 1),
            "manifest" to obj("The whole app.json manifest. Required when creating; when changing, give this or manifestPatch."),
            "manifestPatch" to objArray("JSON Patch ops (add, replace, remove, move) on the opened app.json.", 200),
            "files" to objArray("File changes: {path, content} for a new or rewritten file, {path, edits: [{find, replace, expect}]} for find-and-replace, {path, delete: true}.", 200),
            "note" to str("One line saying what changed, shown in the version list."),
            "confirmDestructive" to bool("true only after the user agreed (via ask_user) to the data loss the previous save reported."),
        ), listOf("note"))

    override fun available(ctx: ToolContext): Boolean {
        val cap = ctx[MiniAppCapability.KEY] ?: return false
        return ctx.config.runSpec?.readOnly != true && cap.spec.miniappScope == null
    }

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val cap = ctx[MiniAppCapability.KEY]!!
        // Design doc section 11.3: confirmDestructive counts only when a data-deleting save was rejected and the user answered afterwards; included without asking does not count and is still rejected
        val claimed = a.bool("confirmDestructive", false)
        val agreed = claimed && cap.lossAgreed()
        val req = SaveRequest(
            id = a.str("id", max = 80),
            baseVersion = a.int("baseVersion", 1, Int.MAX_VALUE),
            manifest = a.obj("manifest"),
            manifestPatch = a.arr("manifestPatch"),
            files = a.arr("files")?.let(::fileChanges).orEmpty(),
            note = a.str("note", max = 500)!!,
            confirmDestructive = agreed,
            conversationId = cap.spec.threadId,
        )
        val r = cap.port.save(req)
        // The result shape is shared with MCP's shiina_miniapp_save ([MiniAppResults.save]); here only this task's affairs are additionally recorded
        val result = ToolExecution(MiniAppResults.save(r, cap.port, claimed))
        return when (r) {
            is SaveOutcome.Saved -> result.committing().also {
                cap.named(r.entry.id, r.entry.name, foreign = r.entry.origin != AppOrigin.Own)
                if (agreed) cap.lossSaved()
            }
            is SaveOutcome.NeedsConfirm -> result.also { cap.lossRefused() }
            else -> result
        }
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext): String? =
        target(o) ?: (r.content["id"] as? JsonPrimitive)?.content

    /** Each item of files is read per [FileChange]; a wrong field name or type names which item it is. */
    private fun fileChanges(arr: JsonArray): List<FileChange> = arr.mapIndexed { i, e ->
        try {
            MiniAppJson.decodeFromJsonElement(FileChange.serializer(), e)
        } catch (x: IllegalArgumentException) {
            // SerializationException is also an IllegalArgumentException
            throw ArgError("files", "item $i: " + (x.message?.lineSequence()?.first() ?: "cannot be read"))
        }
    }
}

// ---- Shared by several tools ----

/** A feed Run recognizes only its own miniapp. */
private fun outOfScope(cap: MiniAppCapability, id: String): ToolExecution? =
    cap.spec.miniappScope?.takeIf { it != id }?.let { scope ->
        fail("miniapp_out_of_scope", Feedback.format("miniapp.out_of_scope", "scope" to scope, "id" to id))
    }

/** The shape of write and query results for the model (the same shape as MCP; see [MiniAppResults]). */
/** Only landing as a batch ([ActionResult.Wrote]) counts as settling a change; reads, refusals and deferrals do not. */
private fun outcome(cap: MiniAppCapability, id: String, r: ActionResult): ToolExecution =
    ToolExecution(MiniAppResults.outcome(id, r, { cap.nameOf(id) }, untrusted(id)), committed = r is ActionResult.Wrote)

/** The compact table, wrapped in a sourced untrusted marking. */
private fun rows(id: String, r: ActionResult.Rows): ToolExecution = ToolExecution(MiniAppResults.rows(r, null, untrusted(id)))

private fun untrusted(id: String): (String) -> String = { Untrusted.wrap(it, "miniapp:$id") }

private fun noApp(id: String) = ToolExecution(MiniAppResults.noApp(id))

private fun rejected(id: String, r: ActionResult.Rejected): ToolExecution = ToolExecution(MiniAppResults.rejected(id, r))

private fun target(o: JsonObject): String? = (o["id"] as? JsonPrimitive)?.content
