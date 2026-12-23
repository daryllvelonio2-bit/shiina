package com.example.shiina.core.tool

import com.example.shiina.core.learn.knowledge.Link
import com.example.shiina.core.miniapp.PageValues
import com.example.shiina.core.learn.knowledge.KnowledgeEntry
import com.example.shiina.core.screen.observation.CORE_SOURCE
import com.example.shiina.core.screen.observation.ObsKind
import com.example.shiina.core.screen.observation.Observation
import com.example.shiina.core.learn.knowledge.GuideCatalog
import com.example.shiina.core.learn.memory.Change
import com.example.shiina.core.learn.memory.UserUtterances
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.prompt.Feedback
import com.example.shiina.core.safety.gate.GateTarget
import com.example.shiina.core.run.SKIPPED_FOR_NEW_MESSAGE
import com.example.shiina.core.run.waitOrSteer
import com.example.shiina.core.safety.verify.Evidence
import com.example.shiina.core.screen.vision.ImageOps
import com.example.shiina.core.screen.vision.ModelImage
import com.example.shiina.core.screen.vision.VisionService
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.example.shiina.core.screen.visual.Shots
import com.example.shiina.core.capability.Capability
import com.example.shiina.core.capability.Paced
import com.example.shiina.core.capability.PromptEnv
import com.example.shiina.core.capability.PromptSections
import com.example.shiina.core.safety.guard.OffScreenGuard

/**
 * Entry point for tool calls: parse the arguments, find the tool by name in [ToolRegistry] and run it, then do
 * the finishing work all tools share (attach the screen after the action, clear the points learned from viewing
 * images, the action list, the verification evidence). Concrete tools live in their capabilities and are unknown here.
 *
 * Surface state for the surface-bearing capabilities (phone, web) is not here: the assembly layer hands in a [SurfaceLayer] that each call only
 * goes through before and after for surface work. Before each call [aim] records the surface being operated on; an id from the wrong surface is answered with which tool set to use.
 */
class ToolDispatcher internal constructor(
    private val capabilities: List<Capability>,
    tools: List<AgentTool>,
    private val sections: List<PromptSections>,
    config: ToolConfig,
    /** The layer the surface-bearing capabilities share; built from this task's tool context (surface state goes into the context and the capabilities' tools take it from there). */
    surfaceLayer: (ToolContext) -> SurfaceLayer,
    /** How pre-rename tool names are recognized (see [LegacyNames]). */
    formerPrefix: Map<String, String> = emptyMap(),
    renamed: Map<String, String> = emptyMap(),
    /** Retired old names with no replacement tool → what to do now (see [LegacyNames]). */
    retired: Map<String, String> = emptyMap(),
    /** Old names that changed entirely → the names now (see [LegacyNames]). */
    moved: Map<String, List<String>> = emptyMap(),
    /** Capabilities whose availability an outside choice can change; only these tools are re-checked in the catalog and before execution. */
    dynamicCapabilities: Set<String> = emptySet(),
) {
    private val evidenceLog = EvidenceLog()
    private val shots = Shots()
    internal val ctx = ToolContext(
        config, evidenceLog, ToolIndex(tools), capabilities.firstNotNullOfOrNull { it.scripts }, shots,
    )
    /** The layer the surface-bearing capabilities (phone, web) share; everything on the surface goes through it. */
    private val surfaces = surfaceLayer(ctx)

    init {
        capabilities.forEach { it.onTaskStart(ctx) }
    }

    /** Groups opened only on use: one per folding capability, plus one for the shared generic tools of screen capabilities ([ToolGroups.SCREENS]; they are always there when no screen is folded). */
    private val folding: List<String> = capabilities.filter { it.folds }.map { it.id }
    private val screenGroups: Set<String> = capabilities.filter { it.folds && it.family != null }.map { it.id }.toSet()

    private fun groupOf(t: AgentTool): String? = when {
        t.capability in folding -> t.capability
        t.withScreens && screenGroups.isNotEmpty() -> ToolGroups.SCREENS
        else -> null
    }

    private val registry = ToolRegistry(ctx, tools, ::groupOf, dynamicCapabilities)

    /** Capability groups opened in this task, in the order they were opened. */
    private val opened = linkedSetOf<String>()
    /** Capability groups actually used in this task (a tool in the group was called; a standalone entry does not count): the next round preloads from this. */
    private val usedGroups = linkedSetOf<String>()

    /** Groups that were given tools but no entry at all (a read-only task runs no commands): not folded but opened from the start so the whole group stays visible. */
    private val entryless: Set<String> by lazy { folding.filter { registry.members(it).isNotEmpty() && !registry.hasEntry(it) }.toSet() }

    /** Opened capability groups (excluding [ToolGroups.SCREENS]). */
    val expanded: Set<String> get() = entryless + opened

    /** Capability groups actually used in this task. */
    val used: Set<String> get() = usedGroups.toSet()

    /** Opens [group] (only if this task offers its tools); returns true when newly opened. */
    fun expand(group: String): Boolean = group in folding && group !in entryless && registry.members(group).isNotEmpty() && opened.add(group)

    /**
     * Preload at start: the groups used in the previous round ([previous]) plus the ones a capability deems needed
     * from this wording (the sandbox when the workspace holds files, see [Capability.preload]). Returns the opened groups.
     */
    fun preload(task: String, previous: Collection<String>): List<String> {
        val words = PageValues.plain(task)
        return capabilities.filter { it.folds && (it.id in previous || it.preload(words)) }.map { it.id }.filter(::expand)
    }

    /** The user's sentence with each capability's wording removed (see [Capability.userWords]); the text he typed this time also drops quote and attachment lines, see [com.example.shiina.core.agent.UserWords.typed]. */
    fun userWords(text: String): String = capabilities.fold(text) { t, c -> c.userWords(t) }

    private fun openSet(): Set<String> = expanded.let { e -> if (e.any { it in screenGroups }) e + ToolGroups.SCREENS else e }

    /**
     * Tools sent to the model right now: always-present and opened groups in full, folded groups only their entry (short description),
     * fixed order (see [ToolGroups]). [screenExtra] are definitions the loop adds alongside the screen groups (several steps at once); [all] counts every group opened.
     */
    fun offeredNow(screenExtra: List<ToolSpec> = emptyList(), all: Boolean = false): List<ToolSpec> =
        registry.layered(if (all) folding.toSet() + ToolGroups.SCREENS else openSet(), if (screenGroups.isEmpty()) emptyMap() else mapOf(ToolGroups.SCREENS to screenExtra)).let {
            if (screenGroups.isEmpty()) it + screenExtra else it
        }

    /** Pre-rename tool names → the names now; used when reading old personal skills and recipes, and the new name is hinted when an old one is called. */
    val legacy = LegacyNames(ctx.tools, formerPrefix, renamed, retired, moved)

    /** The vision model; when null (no vision-capable model in settings) no vision tools are offered. */
    val vision: VisionService? get() = ctx.config.vision
    /** After a successful write, wait for the surface to settle and read one screen, putting the diff against the previous screen into the result's screen field. */
    val inlineScreen: Boolean get() = ctx.config.inlineScreen
    /** What the user said this run; memory_save / memory_edit quotes are checked against it; AgentLoop appends to it. */
    val utterances: UserUtterances? get() = ctx.config.utterances
    private val imageOps: ImageOps? get() = ctx.config.imageOps

    /** Used by the loop to build the "available channels" line (checks whether a skill has a web recipe). */
    internal val skillCatalog: GuideCatalog? get() = ctx.config.skills
    /** Id of the surface-bearing capability most recently used; at task start it is the first one (phone). */
    val surface: String get() = surfaces.current

    /** The version of the current place recorded in the run state (mobile or desktop web); null when absent or unreadable. */
    suspend fun placeMode(): String? = surfaces.mode()

    /** Whether this task offers the tool that runs skill scripts (the knowledge notes are worded from it). */
    fun scriptsOffered(): Boolean = ctx.scripts?.offered() == true

    /**
     * The capability and core sections of the system prompt, decided from the same tool list [specs] sent to the model; a folded
     * capability group gets its section only once opened. When [all], every group counts as opened (the prompt version is the full one).
     */
    fun promptSections(specs: List<ToolSpec>, all: Boolean = false): List<String> {
        val offered = specs.map { it.name }.toSet()
        val screens = capabilities.filter { it.family != null }.count { c -> offered.any { n -> ctx.tools[n]?.capability == c.id } }
        val open = if (all) null else capabilities.filter { !it.folds || it.id in expanded }.map { it.id }.toSet()
        val openScreens = capabilities.filter { it.family != null && (open == null || it.id in open) }
            .count { c -> offered.any { n -> ctx.tools[n]?.capability == c.id } }
        val env = PromptEnv(offered, inlineScreen, screens, open, openScreens)
        return sections.flatMap { it.sections(env) }
    }

    /** The guard for tools that do not touch the screen (one per task); null when absent. */
    fun offScreenGuard(): OffScreenGuard? = capabilities.firstNotNullOfOrNull { it.guard() }

    fun definitions(): List<ToolSpec> = registry.definitions()

    /** Changes the screen or the page state (must pass the lock/pause gate): derived from the risk the tool declares. */
    fun writesScreen(name: String): Boolean = registry.declared(name)?.writesScreen == true

    /** Tools that do not touch the screen (the sandbox kind): they skip the screen guard and are managed by their own; images in the result are files. */
    fun offScreen(name: String): Boolean = registry.declared(name)?.offScreen == true

    /** The intent the model wrote for this call (the extra reason argument); null when the tool has its own reason field, or when it is missing or blank. */
    fun callReason(name: String, args: JsonObject): String? {
        if (registry.declared(name)?.def?.ownReason == true) return null
        return (args["reason"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.ifEmpty { null }
    }

    /** Looks up a tool's declaration by name (verb, whether it batches, its surface wording, ...). */
    val index: ToolIndex get() = ctx.tools

    /** Tool names that can go into do_steps, in the order listed in the definition. */
    fun batchable(): List<String> = registry.batchable()

    /** The verb this tool performs; null for an unknown name. */
    fun verb(name: String?): Verb? = ctx.tools.verb(name)

    /** Which surface this tool acts on (the capability id of screen tools); null when it is not a screen tool. */
    fun surfaceOf(name: String): String? = surfaces.surfaceOf(registry.declared(name))

    /** Does not touch the surface itself; its inner actions each come back through the execution entry (page scripts). */
    fun composite(name: String): Boolean = registry.declared(name)?.composite == true

    /** See [AgentTool.boundedInside]. */
    fun boundedInside(name: String): Boolean = registry.declared(name)?.boundedInside == true

    /** What the irreversible check looks at as this tool's target; only tools declared External have one. */
    fun gateTarget(name: String): GateTarget? = registry.declared(name)?.takeIf { it.risk == Risk.External }?.gateTarget

    /** After every trim or compaction of the history the loop tells the dispatcher which reads (by id) the model can still see; when the diff base is not among them, send all of them. */
    fun setVisibleObservations(readIds: Set<String>) = surfaces.setVisible(readIds)

    /**
     * A call begins: record which surface it operates on (its own for screen tools, from the argument for generic tools that take
     * surface; otherwise the current one) until the matching [release]. The execution entry enters once before the decision and again at dispatch.
     */
    fun aim(name: String, args: JsonObject) {
        surfaces.enter(registry.declared(name)?.aimAt(args))
    }

    /** That call ended; only on success does its surface become the most recently operated one (a failed call leaves the default alone). */
    fun release(succeeded: Boolean) = surfaces.leave(succeeded)

    /**
     * A tool for this surface called with another surface's id: not handed to the port, the result is wrong_surface, saying which surface
     * the id belongs to and which tool to use. When the id cannot be traced to a surface (too old, mistyped) it is null and the call goes to the tool as usual.
     */
    fun misaimed(name: String, args: JsonObject): ToolExecution? = registry.declared(name)?.let { surfaces.misaimed(it, args, ctx.tools) }

    /** Read-only calls (reading the screen, reporting failures): tools that declare they change the screen, page or sandbox are refused, those may only go through the execution entry. */
    suspend fun executeRead(call: Part.ToolCall, step: Int? = null): ToolExecution {
        val tool = registry.declared(call.name)
        if (tool != null && (!tool.readOnly || !tool.readOnly(parseArgs(call.argsJson)))) {
            return fail("not_a_read", Feedback.format("not_a_read", "tool" to call.name), recoverable = false)
        }
        return dispatch(call, step, null)
    }

    /**
     * [pass] can only come from the execution entry (the guard, the gates, the irreversible check and the records all live there).
     * [step]: the loop's round number, matching "step N" in the folded summary; when not given, the count of executed calls.
     * [sub]: actions inside web_script come back to the loop through it (guard, gates, records as usual); when not given, no action inside a script runs.
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun execute(call: Part.ToolCall, pass: ActionPass, step: Int? = null, sub: SubActions? = null): ToolExecution = dispatch(call, step, sub)

    private var executed = 0

    /** The host may supply run-level manual control; the core does not depend on UI or device input to implement it. */
    var manualControl: com.example.shiina.core.run.ManualControl? = null
    private val manualObserver = com.example.shiina.core.run.ManualControl.Observer()

    private suspend fun dispatch(call: Part.ToolCall, step: Int?, sub: SubActions?): ToolExecution {
        return try { withScreenControl(call.name, successful = { it: ToolExecution -> it.content["ok"] != JsonPrimitive(false) }) {
            dispatchAutomatic(call, step, sub)
        } } catch (e: com.example.shiina.core.run.ManualControl.Interrupted) {
            fail(com.example.shiina.core.run.ManualControl.CHANGED, e.message.orEmpty(), recoverable = true)
        }
    }

    /** Locks a single screen operation only; the sub-steps of a composite script each pass through here, and non-screen tools hold no touch right. */
    internal suspend fun <T> withScreenControl(name: String, successful: (T) -> Boolean, block: suspend () -> T): T {
        val control = manualControl ?: return block()
        if (offScreen(name) || composite(name)) return block()
        val verb = verb(name)
        val observation = verb in setOf(Verb.Observe, Verb.ListElements, Verb.Screenshot, Verb.ReadPage)
        // A background page body cannot prove the current frame was seen; each dispatcher records its own observation generation.
        return control.automatic(observation, refresh = observation && verb != Verb.ReadPage,
            refreshed = successful, observer = manualObserver, block = block)
    }

    private suspend fun dispatchAutomatic(call: Part.ToolCall, step: Int?, sub: SubActions?): ToolExecution {
        surfaces.skip()
        val tool = registry[call.name] ?: return unknown(call.name, parseArgs(call.argsJson))
        // A tool in a folded group (an entry, or one the model called from memory without being shown it) runs anyway; its group opens right away, the result says so, and the next call sees the whole group
        val group = groupOf(tool)
        if (group != null && group != ToolGroups.SCREENS && tool.entry != Entry.Alone) usedGroups += group
        val opening = when {
            group == null || tool.entry == Entry.Alone -> null
            group == ToolGroups.SCREENS -> surfaces.current.takeIf { it in screenGroups }
            else -> group
        }?.takeIf(::expand)
        val result = dispatchTool(tool, call, step, sub)
        val nextGroups = result.followUpTools.mapNotNull { verb ->
            ctx.tools.nameOf(verb)?.let { registry[it] }?.let(::groupOf)
        }.distinct().filter(::expand)
        val openings = listOfNotNull(opening) + nextGroups
        return if (openings.isEmpty()) result else result.with(content = JsonObject(result.content + (MORE_TOOLS to JsonPrimitive(openings.joinToString("\n") { opened ->
            Feedback.format("group_opened", "group" to opened,
                "examples" to registry.members(opened).filter { registry[it]?.entry == null }.take(4).joinToString())
        }))))
    }

    private suspend fun dispatchTool(tool: AgentTool, call: Part.ToolCall, step: Int?, sub: SubActions?): ToolExecution {
        val args = try {
            val el = if (call.argsJson.isBlank()) JsonObject(emptyMap()) else Json.parseToJsonElement(call.argsJson)
            Args(tool.def(ctx), el as? JsonObject ?: throw ArgError("arguments", "must be a JSON object"))
        } catch (e: ArgError) {
            return invalid(e)
        } catch (e: kotlinx.serialization.SerializationException) {
            return invalid(ArgError("arguments", "not valid JSON"))
        }
        shots.idAsSnapshot(args.o)?.let { return it }
        misaimed(call.name, args.o)?.let { return it }
        aim(call.name, args.o)
        var ok = false
        try {
            return run(tool, args, call, step, sub).also { ok = it.content["ok"] == JsonPrimitive(true) }
        } finally {
            release(ok)
        }
    }

    private suspend fun run(tool: AgentTool, args: Args, call: Part.ToolCall, step: Int?, sub: SubActions?): ToolExecution {
        executed++
        ctx.currentStep = step ?: executed
        evidenceLog.step = ctx.currentStep
        ctx.callId = call.id
        ctx.sub = sub
        // Actions inside a page script pass through here too: each records its own wait, and the outer one still includes the inner
        val outerWait = ctx.pacedWaitMs
        val outerIdle = ctx.idleScrolls
        ctx.pacedWaitMs = 0
        ctx.idleScrolls = 0
        var mcpConnector: String? = null
        // Surface-side preparation (targets a route needs, a look before an action that changes the surface) and finishing both live on the surface side
        val result = surfaces.around(tool, args.o, inlineScreen) { reportsEffect ->
            // Nested call (an action inside a page script): the connector the inner layer used belongs to the inner call, the outer restores its own
            val outerMcpConnector = ctx.mcpConnector
            ctx.mcpConnector = null
            ctx.reportsEffect = reportsEffect
            try {
                if (!tool.yieldsToSteer) tool.execute(args, ctx)
                else waitOrSteer { tool.execute(args, ctx) } ?: failCode(SKIPPED_FOR_NEW_MESSAGE)
            } catch (e: com.example.shiina.core.device.access.AppAccessDenied) {
                throw e
            } catch (e: ArgError) {
                invalid(e)
            } catch (e: com.example.shiina.core.workspace.SandboxError) {
                // Sandbox domain errors keep their code verbatim (e.g. not_a_file, invalid_arguments); never mask them as a generic failure.
                fail(e.code, e.message ?: e.code, e.recoverable)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail("operation_failed", Feedback.format("operation_failed", "tool" to tool.name, "error" to (e.message ?: e::class.simpleName)))
            } finally {
                ctx.reportsEffect = false
                mcpConnector = ctx.mcpConnector
                ctx.mcpConnector = outerMcpConnector
            }
        }
        val waited = ctx.pacedWaitMs
        ctx.pacedWaitMs = outerWait + waited
        val idled = ctx.idleScrolls
        ctx.idleScrolls = outerIdle + idled
        val ok = result.content["ok"] == JsonPrimitive(true)
        if (tool.logged) evidenceLog.logAction(stepLabel(), tool.name, tool.logTarget(args.o, result, ctx), tool.logTyped(args.o, result), result, tool.wideTarget)
        // What was read (from the capability in the result, plus what the tool adds from it) goes into the ledger, and the result carries those entries instead
        val seen = remember(result.observations + tool.observations(args.o, result, evidenceLog), tool.capability)
        // Text typed into an input (the port states it is not a password field): a later screen read of the echo does not witness the answer
        if (tool.verb == Verb.TypeText && ok && result.content["secret"] == JsonPrimitive(false)) args.o.argStr("text")?.let(evidenceLog::noteTyped)
        // A light page scroll during a wait: only recorded in the run record, not given to the model; MCP connectors used are recorded the same way
        val record = if (idled == 0 && mcpConnector == null) result.record else JsonObject(buildMap {
            putAll(result.record)
            if (idled > 0) put("idleScrolls", JsonPrimitive(idled))
            mcpConnector?.let { put("mcpConnector", JsonPrimitive(it)) }
        })
        return result.with(observations = seen, place = placeAfter(tool.verb, result.content), waitMs = waited, record = record)
    }

    /** Records into the ledger; entries with no source use [capability] (core tools use core). Returns the entries stored, each also passed to [observer]. */
    private fun remember(observations: List<Observation>, capability: String?): List<Observation> =
        observations.mapNotNull { o -> evidenceLog.observe(if (o.source != null) o else o.copy(source = capability ?: CORE_SOURCE))?.also { observer?.invoke(it) } }

    /** Every observation recorded into the evidence ledger (the run record copies them as they are so evals can rebuild the ledger); set by the loop. */
    var observer: ((Observation) -> Unit)? = null

    /** Notification for the start/end of MCP calls (the loop marks the task status with which connector is being called). */
    fun observeMcpCalls(onStarted: (String) -> (() -> Unit)) {
        ctx.onMcpCallStarted = onStarted
    }

    /** Unknown tool; for a pre-rename name it states the current one (it does not run the new name in the model's place). */
    private fun unknown(name: String, args: JsonObject) = ToolExecution(buildJsonObject {
        put("ok", false); put("error", "unknown_tool"); put("tool", name)
        val now = legacy.replacements(name, args).filter { registry[it] != null }
        val instead = legacy.retiredAs(name)
        put("message", if (instead != null) Feedback.format("unknown_tool_retired", "name" to name, "instead" to instead)
            else if (now.isNotEmpty()) Feedback.format("unknown_tool_renamed", "name" to name, "tools" to now.joinToString(" or "))
            else Feedback.format("unknown_tool", "name" to name, "tools" to (registry.listedNames().joinToString())))
        put("recoverable", true)
    })

    /** Where the evidence ledger stands right now (see [EvidenceLedger.lastId]); taken before an action, then [readSince] shows whether the action was followed by a fresh read. */
    fun ledgerMark(): Int = evidenceLog.ledger.lastId

    fun readSince(mark: Int): Boolean = evidenceLog.ledger.readSince(mark)

    /** Finds a tool registered by this task by name; null when unknown. */
    internal fun declared(name: String): AgentTool? = registry.declared(name)

    /** The risk the tool declares; null for an unknown name. */
    fun declaredRisk(name: String): Risk? = registry.declared(name)?.risk
    /** The approval risk the tool declares for these arguments (only tools that are not on the screen have one); null when undeclared. */
    fun approvalRisk(name: String, args: JsonObject = JsonObject(emptyMap())): com.example.shiina.core.action.Risk? =
        registry.declared(name)?.approvalRisk(args)

    /** The user answer ask_user obtained; the verifier compares against the facts the user gave. */
    /** A screen the user sent (the text on it) is evidence too: screen content quoted in an answer comes from here. */
    fun noteUserScreen(screen: com.example.shiina.core.screen.user.UserScreen) {
        if (screen.blocked || screen.lines.isEmpty()) return
        evidenceLog.observe(Observation(ObsKind.Read, screen.lines.joinToString("\n") { it.text }, source = CORE_SOURCE,
            place = screen.packageName?.let(com.example.shiina.core.screen.observation.Place::app),
            trust = com.example.shiina.core.screen.observation.Trust.Untrusted))
    }

    /** Task end: each capability releases what it started during the task. */
    fun taskEnded() = capabilities.forEach { it.onTaskEnd(ctx) }

    fun noteUserAnswer(prompt: String, answer: String) {
        evidenceLog.observe(Observation(ObsKind.UserSaid, "asked the user '${prompt.take(200)}', the user answered: $answer", source = CORE_SOURCE))
        capabilities.forEach { it.onUserAnswered(ctx) }
    }

    /**
     * Evidence for the verifier: a fresh look from the most recently used capability ([Capability.freshLook], it does not affect what the model
     * holds) plus this task's evidence ledger and action list. When [withImage] the frame comes along; protected pages are not captured, and when [fresh] is false no look is taken.
     */
    suspend fun evidence(withImage: Boolean = false, fresh: Boolean = true): Evidence {
        val e = evidenceLog
        // What was read earlier is handed over even when the current frame is unreadable, the verifier decides
        val look = if (fresh) capabilities.firstOrNull { it.id == surface }?.freshLook(ctx, withImage) else null
        return Evidence(look?.observations.orEmpty(), look?.image, e.ledger.copy(), e.actionLog.toList(), look?.protected == true, ctx.appOpened,
            e.takeovers.toList(), userFacts = e.userFacts.toList())
    }

    /** When on, the target element and anchor are taken before a write runs (set by the loop while replay is enabled). */
    var captureTargets: Boolean
        get() = surfaces.captureTargets
        set(v) { surfaces.captureTargets = v }

    /** For the run record: the port id a model id maps to right now (given by the surface side; null when there is none). */
    fun portRecord(tool: String, args: JsonObject): JsonObject = surfaces.portRecord(registry.declared(tool), args)

    /** Waits for the current place to settle, at most [timeoutMs]; returns anyway when the state cannot be read. */
    suspend fun settle(timeoutMs: Long) = surfaces.settle(timeoutMs)

    /** The text visible at the current place (one entry per element, no ids recorded, nothing changed for the model); empty when unreadable. */
    suspend fun visibleText(): List<String> = surfaces.visibleText()

    /** Waits at the current place until [until] holds (or a surprise shows, the deadline passes, [interrupted]); see [SurfaceLayer.waitUntil]. */
    suspend fun waitUntil(until: Until, clock: () -> Long, interrupted: () -> Boolean): UntilOutcome = surfaces.waitUntil(until, clock, interrupted)

    /** An outward action (send, submit) is about to happen on this surface: handed to the surface's capability ([Capability.onOutwardStart]), always followed by [outwardEnd]. */
    fun outwardStart(site: String) {
        capabilities.firstOrNull { it.id == surface }?.onOutwardStart(ctx, site)
    }

    /** The outward action is done ([done]: it succeeded). */
    fun outwardEnd(site: String, done: Boolean) {
        capabilities.firstOrNull { it.id == surface }?.onOutwardEnd(ctx, site, done)
    }

    /** A screen-changing action is about to happen on this surface: pause at the pace of the surface's capability first ([Capability.beforeWrite]). */
    internal suspend fun beforeWrite(tool: String, outward: Boolean): Paced {
        suspend fun prepare() = capabilities.firstOrNull { it.id == surface }?.beforeWrite(ctx, verb(tool), outward) ?: Paced.NONE
        return manualControl?.automatic(observer = manualObserver) { prepare() } ?: prepare()
    }

    /** That action finished: handed to the surface's capability ([Capability.afterWrite]). */
    internal fun afterWrite(tool: String, result: JsonObject) {
        capabilities.firstOrNull { it.id == surface }?.afterWrite(ctx, verb(tool), result)
    }

    /** The takeover outcome is known only after the hand-back comes in, and the loop appends it to the action list (so the verifier knows whether the takeover really happened). */
    fun noteTakeover(reason: String, back: HandBack) {
        val effect = when (back.outcome) {
            HandBackOutcome.complete -> if (back.userFinished) "the user says they did it themselves (unverified)" else "the user handed back (unverified)"
            HandBackOutcome.skipped -> "takeover skipped"
            HandBackOutcome.timeout -> "takeover timed out, nobody handled it"
            HandBackOutcome.aborted -> "the task was cancelled"
        }
        evidenceLog.noteTakeover("${stepLabel()} ${ctx.tools.nameOf(Verb.HandToUser)}($reason) $effect")
        if (back.outcome == HandBackOutcome.complete) capabilities.forEach { it.onUserAnswered(ctx) }
    }

    /** "step N" in the action list matches the loop's round (several steps in one batch share a round); replay has no round. */
    private fun stepLabel() = if (ctx.currentStep > 0) "step ${ctx.currentStep}" else "replay"

    /** One image sent to the main model, encoded uniformly by [ModelImage]; [screenshotId] is the recall id of the screen frame. */
    fun modelImage(img: ByteArray, screenshotId: Int?): Part = ModelImage.part(img, imageOps, screenshotId)

    /**
     * When the main model can see images, the current place's frame and its id (recallable); not given on protected
     * pages or payment pages, and null when nothing is open or it cannot be taken. Used for the replay hand-back.
     */
    suspend fun imageNow(): Pair<ByteArray, Int>? = surfaces.imageNow()

    /** The current look: the content for the model ([content], ids recorded as for a read) together with the frame from the same moment ([image], null when there is none). */
    class Glance(val content: JsonObject, val image: ByteArray?, val imageId: Int, val observations: List<Observation> = emptyList())

    /** A look right after an action when the main model can see images: content and frame are from the same moment; null when nothing is open. What was read goes into the ledger. */
    suspend fun lookNow(): Glance? = surfaces.viewNow()?.let { v -> Glance(v.content, v.image, v.imageId, remember(v.observations, surface)) }

    /** Whether the open-link tool would let these arguments through right now (link rules and knowledge only, nothing is run). */
    fun linkAllowed(action: String?, uri: String?, pkg: String?): Boolean =
        LinkPolicy.check(action, uri, pkg) == null && (action != null || ctx.linkListed(uri, pkg))

    /** The loop registers these links when it hands link-bearing knowledge to the model. */
    fun allowLinks(links: List<Link>) {
        links.forEach { ctx.allowedLinks += it.uri to it.packageName }
    }

    /** Same as above for a whole knowledge entry: the links listed verbatim plus web links on this App's own sites (opened by its package). */
    fun allowLinks(e: KnowledgeEntry) {
        allowLinks(e.links)
        e.packages.forEach { p -> e.webDomains.forEach { d -> ctx.linkSites += p to d } }
    }

    /** What memory_save / memory_edit wrote in this task (result cards show the change and allow undo). */
    val savedChanges: List<Change> get() = ctx.savedChanges

    private companion object {
        /** The field the result uses to explain that a group was opened. */
        const val MORE_TOOLS = "moreTools"
    }

    /** For tests: whether the recall records keep images. */
    internal fun keepsRecallImages(): Boolean = shots.recalls.any { it.png != null }
}
