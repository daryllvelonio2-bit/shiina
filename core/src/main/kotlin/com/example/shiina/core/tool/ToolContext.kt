package com.example.shiina.core.tool

import com.example.shiina.core.safety.gate.ConfirmationRequest
import java.util.concurrent.atomic.AtomicReference
import com.example.shiina.core.learn.knowledge.GuideCatalog
import com.example.shiina.core.learn.memory.Change
import com.example.shiina.core.learn.memory.MemoryStore
import com.example.shiina.core.learn.memory.MemoryStoreDb
import com.example.shiina.core.learn.memory.ProfileStore
import com.example.shiina.core.learn.memory.UserUtterances
import com.example.shiina.core.screen.vision.ImageOps
import com.example.shiina.core.screen.vision.VisionService
import com.example.shiina.core.screen.visual.Shots
import com.example.shiina.core.capability.CapabilityKey
import com.example.shiina.core.learn.knowledge.BundledScripts
import com.example.shiina.core.model.takeWhole
import com.example.shiina.core.trigger.Scheduled
import com.example.shiina.core.trigger.TriggerDefinition
import com.example.shiina.core.trigger.ScheduleAdmin
import com.example.shiina.core.run.ChildRunHost
import com.example.shiina.core.run.WorkerPort
import com.example.shiina.core.run.RunSpec

/** This task's configuration (model, skills, memory, switches); each capability's own ports and switches live in the capability. */
internal class ToolConfig(
    val skills: GuideCatalog?,
    val recordFrames: Boolean,
    val vision: VisionService?,
    val inlineScreen: Boolean,
    /** Elements first: readable pages send no screenshot to the main model, and a picture is added automatically when reading fails. */
    val adaptiveVision: Boolean,
    val memory: MemoryStore?,
    val profile: ProfileStore?,
    val utterances: UserUtterances?,
    val conversationId: String?,
    val imageOps: ImageOps?,
    /** Stores one scheduled job and says whether it can fire on time (see [Scheduled]). */
    val scheduleTrigger: ((TriggerDefinition) -> Scheduled)? = null,
    val scheduleAdmin: ScheduleAdmin? = null,
    val runSpec: RunSpec? = null,
    val childHost: ChildRunHost? = null,
    /** Persistent workers (send_to_worker / create_worker); absent = those tools are not offered at all. */
    val workers: WorkerPort? = null,
    /** Screens the user sent in this conversation; without it view_user_screen is not offered. */
    val userScreens: com.example.shiina.core.screen.user.UserScreenSource? = null,
    /** The user's personal skills; skill_save is offered only when this is given (and there is a skill catalog and something the user said this time). */
    val personalSkills: com.example.shiina.core.learn.skills.PersonalSkills? = null,
    /** Allowlisted entry into changing Shiina's own settings; when empty, settings_list and settings_set are not offered. */
    val selfConfig: com.example.shiina.core.self.SelfConfig? = null,
    /** Stored run records; history_read is offered when this is given and this conversation had runs recorded before. */
    val runRecords: com.example.shiina.core.run.record.RunRecords? = null,
    /** Web search the user configured and enabled; when empty, web_search is not offered. */
    val webSearch: com.example.shiina.core.search.WebSearch? = null,
    /** Reads Shiina's own state; given only to a main UI task on the phone with a user. */
    val self: com.example.shiina.core.self.SelfPort? = null,
    /** Operates Shiina's own interface, files, notifications, and clipboard; like [self], given only to a main UI task on the phone with a user. */
    val selfOperate: com.example.shiina.core.self.SelfPort? = null,
    /** Save a captured PNG in this task's workspace; screen tools do not depend on the sandbox capability. */
    val saveScreenshot: (suspend (String, ByteArray) -> String)? = null,
    /** Cross-session task summaries; only when given are task_memory_search / task_memory_timeline / task_memory_step offered. */
    val taskMemory: com.example.shiina.core.learn.memory.TaskMemoryStore? = null,
    /** Raw notifications from the last two days plus the stored daily, weekly, and monthly digests (gathered by the proactive capability); notices_read is offered only when given. */
    val notices: com.example.shiina.core.proactive.NoticeSource? = null,
    /** Downloads skills others shared (through Shiina's network proxy); skill_import is offered only when given. */
    val skillFetch: com.example.shiina.core.learn.skills.SkillFetch? = null,
    /** Fetches a page as text without opening the browser; when empty, web_fetch is not offered and pages can only be read in the browser. */
    val webFetch: com.example.shiina.core.search.WebFetch? = null,
    /** The SQLite store behind [memory] (P3): scoped, gated writes go here. Null = legacy global-only path. */
    val memoryDb: MemoryStoreDb? = null,
)

/** Memory writes a task declined per the rules; up to this many do not count as consecutive failures, beyond that they do (see [ToolContext.noteMemoryRefusal]). */
internal const val MAX_QUIET_MEMORY_REFUSALS = 12

/**
 * What tool runs share: the configuration, the verification material, whatever capabilities put in ([get]), and a little cross-tool
 * state (the declined payment declaration, the links that may be opened, ...). Tools themselves are stateless and take all of it from here.
 * The screen-read state of capabilities with a surface is one of those entries too, taken by the interface state side.
 * Long-running tools publish sub-status only through [publishSubStatus] (IMP-105).
 */
internal class ToolContext(
    val config: ToolConfig,
    val evidence: EvidenceLog,
    /** Declarations of every tool this task may offer (page scripts look tools up by action). */
    val tools: ToolIndex,
    /** The capability that runs skill scripts; null when absent. */
    val scripts: BundledScripts?,
    val shots: Shots,
) {
    private val parts = HashMap<CapabilityKey<*>, Any>()

    /** What a capability put in when the task started; null when it put nothing. */
    @Suppress("UNCHECKED_CAST")
    operator fun <T : Any> get(key: CapabilityKey<T>): T? = parts[key] as T?

    operator fun <T : Any> set(key: CapabilityKey<T>, value: T) { parts[key] = value }

    /** The most recently declined payment declaration; taking over the payment fills in the item and amount the model left out. */
    var refusedPay: ConfirmationRequest? = null
    /** Whether an app was opened successfully in this task; when not, the verifier knows there is no screen to compare against. */
    var appOpened = false
    /** This call's id; actions inside page scripts are numbered by it. */
    var callId = ""
    /** Which external MCP connector (the configured name) this call reached; non-null only while dispatch is inside an MCP operation, and recorded in run records. */
    var mcpConnector: String? = null
    /** Notified once when an MCP call starts (the UI marks the task "calling X MCP"); the returned closure is called back when the call ends. */
    var onMcpCallStarted: ((String) -> (() -> Unit))? = null
    /**
     * IMP-105: live sub-status hook for long-running tools (spawn_agent batch drain).
     * The loop publishes a [com.example.shiina.core.agent.SubStatus] onto
     * [com.example.shiina.core.agent.TaskState.Running]; [setSubStatus] is thread-safe
     * and null-safe (clearing is a no-op without a loop).
     * Producers must pair set/clear in try/finally; producers in bg coroutines stay safe
     * because the loop only applies while the published Running is the current step.
     */
    var setSubStatus: ((com.example.shiina.core.agent.SubStatus?) -> Unit)? = null
    /** The latest sub-status this context published (IMP-105, test seam + race-free dedupe aid). */
    private val subStatusRef = AtomicReference<com.example.shiina.core.agent.SubStatus?>(null)
    /** Publish (or clear, with null) the live sub-status for the current tool call. */
    fun publishSubStatus(status: com.example.shiina.core.agent.SubStatus?) {
        subStatusRef.set(status)
        setSubStatus?.invoke(status)
    }
    /** The latest sub-status published through this context, or null. */
    fun currentSubStatus(): com.example.shiina.core.agent.SubStatus? = subStatusRef.get()
    /** Actions inside tools that do not touch the interface themselves (page scripts) come back to the run entry through this; when absent, as in read-only calls and tests, those actions are all skipped. */
    var sub: SubActions? = null
    /** The current consent for self tools; AgentLoop wires in the path that waits for the user's answer, tests swap in a fake. */
    var ask: AskPort? = null
    /** How many self notifications this task has sent (limit 3 per task). */
    var selfNotifies = 0
    /** How many user-browser actions this task has done (open, search, sign in on the user's behalf; limit 5 per task). */
    /** The round this call is in (the loop's "step N"). */
    var currentStep: Int
        get() = shots.step
        set(v) { shots.step = v }

    /** Links the reference material gave the model; open_link without an action may open only these (both uri and package must match). */
    val allowedLinks = mutableSetOf<Pair<String, String?>>()

    /** (package, domain) pairs the reference material gave the model: https links on these domains may be opened by that app (see [LinkPolicy.onSite]). */
    val linkSites = mutableSetOf<Pair<String, String>>()

    /** Whether a link without an action is within the range the reference material gave: listed verbatim, or a page on the site of an app that was given. */
    fun linkListed(uri: String?, pkg: String?): Boolean =
        (uri to pkg) in allowedLinks || LinkPolicy.onSite(uri, pkg, linkSites)

    private val saved = mutableListOf<Change>()
    val savedChanges: List<Change> get() = synchronized(saved) { saved.toList() }
    fun noteSaved(c: Change) = synchronized(saved) { saved += c }

    /** The stable ids the last memory_search returned; null means this task has not searched yet, an empty list that the last search found nothing. */
    @Volatile private var memoryCandidates: List<String>? = null
    fun noteMemorySearch(ids: List<String>) { memoryCandidates = ids }
    fun memorySearchCandidates(): List<String>? = memoryCandidates

    private val memoryRefusals = mutableSetOf<String>()
    /**
     * Records one memory write declined per the rules; returns whether this one still counts as "just answering, not a consecutive failure":
     * it is the first refusal of this entry and the task's refusals are still within [MAX_QUIET_MEMORY_REFUSALS]. When the same entry is
     * resubmitted unchanged (the answer said not to retry), or too many refusals pile up, it counts as a failure as usual and the
     * consecutive-failure guard stops the task — on the phone steps are unlimited by default, so the step cap cannot be relied on.
     */
    fun noteMemoryRefusal(key: String): Boolean =
        synchronized(memoryRefusals) { memoryRefusals.add(key) && memoryRefusals.size <= MAX_QUIET_MEMORY_REFUSALS }

    /** The dispatcher reports the real effect for this call's tool: "no change" comes from the effect, so nothing extra is said here. */
    var reportsEffect = false

    /** Time the capability paused on purpose for pacing during this call (see [ToolExecution.waitMs]); capabilities add to it while paused, the dispatcher zeroes it each call and passes it into the result. */
    var pacedWaitMs = 0L

    /** How many gentle page scrolls happened while idling during this call (see [com.example.shiina.core.screen.uistate.IdleScroll]); zeroed each call like [pacedWaitMs], and only recorded in run records. */
    var idleScrolls = 0
}

/** Truncates a declaration field the model wrote so the interface can show it verbatim. */
internal fun capField(s: String): String = s.trim().let { if (it.length <= CONFIRM_FIELD_MAX) it else it.takeWhole(CONFIRM_FIELD_MAX - 1) + "…" }
