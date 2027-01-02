package com.example.shiina.core.tool

import com.example.shiina.core.screen.observation.Observation
import com.example.shiina.core.safety.gate.GateTarget
import com.example.shiina.core.action.Risk as ApprovalRisk
import kotlinx.serialization.json.JsonObject

/**
 * What a tool declares it does to the outside world.
 * Read: read-only (reading the screen, reading a web page, looking up memory, reporting a failure); read-only calls can be done directly;
 * Write: changes the screen, a page or the sandbox, and may only go through the execution entry point;
 * External: besides changing the interface it may also send, pay or submit to a target element (the irreversibility judgement looks at its target).
 */
enum class Risk { Read, Write, External }

/** Entry tools: [Opens] expands that group when called; [Alone] is enough on its own (listing apps, reading one URL's text) and does not expand when called. */
enum class Entry { Opens, Alone }

/** Whether it can run at the same time as other calls; one at a time by default. */
enum class Concurrency { Serial, ParallelSafe }

/**
 * What action a tool performs. Everything that decides by action (guards, trimming, routes, batches, model split ...) looks at this, not at the tool name;
 * on-screen actions and screen reads each have one tool per surface under the same verb.
 */
enum class Verb {
    Observe, ListElements, Query, Collect, PhoneRun, DoEach, PhoneFind, PhoneExtract, PhoneDialog, PhoneEvent, PhoneGesture, PhoneCommand, Screenshot, ViewPastScreens, ViewUserScreen, Describe, FindVisually, Diagnose,
    Tap, TypeText, ClearText, Scroll, Swipe, Back, PressKey,
    ListApps, LaunchApp, OpenLink, ShareText, ShareAudio, ShareImage, ShareVideo, AppAfterTask, TakeUserApp, PresentToUser,
    SetAlarm, SetTimer, ShowAlarms, AddCalendarEvent, BulkAddCalendarEvents, SetWheel,
    Navigate, ReadPage, EvaluateJs, SiteCommand, Tabs, Downloads, Upload, SiteMode, Script, Interact, Capture, WaitFor, KeepOpen,
    RunCommand, RunBundledScript, PluginScript, ReadFile, WriteFile, SearchFiles, ShareFile, ViewImage, ListFolderFiles,
    EditFile, ListFiles, JobStatus, JobOutput, JobStop,
    ListDeviceFiles, CopyDeviceFile, CopyMediaToWorkspace, SearchDeviceFiles, ListDeviceDirectoryHints, UpdateDeviceDirectoryDescription,
    AudioGenerate, AudioSave, AudioTranscribe, Speak,
    ImageGenerate, ImageEdit, ImageSave,
    VideoFrames, VideoInfo, VideoSave, VideoGenerate,
    MiniAppOpen, MiniAppQuery, MiniAppRun, MiniAppUndo, MiniAppSave,
    RootCommand,
    CallState, CallDial, CallAnswer, CallHangup, CallTakeover,
    Wait, AskUser, RequestConfirmation, HandToUser, HandleObstacle, EndNotDone,
    KnowledgeSearch, KnowledgeRead, SkillSearch, SkillRead, SkillSave, SkillImport, MemorySearch, MemorySave, MemoryEdit, ProfileEdit, HistoryRead, NoticesRead, WebSearch, WebFetch, ChannelSendOwner,
    TaskMemorySearch, TaskMemoryTimeline, TaskMemoryStep,
    ScheduleTask,
    PhoneDataRead, PhoneDataWrite, SmsSend,
    SpawnAgent, SettingsList, SettingsSet,
    SendWorker, CreateWorker,
    SelfStatus, SelfOpenScreen, SelfOpenFile, SelfNotify, SelfCopy,
    SelfOpenBrowser, SelfSearch, SelfSites, SelfLogin, SelfConfirmLogin, SelfFavorites, SelfUserPage,
    GithubLogin,
}

/** A tool declaration that can be looked up by name. */
interface ToolInfo {
    val name: String
    val verb: Verb
    /** Id of the capability it belongs to; null for core's own tools. */
    val capability: String?
    /** Can go into one multi-step call (do_steps). */
    val batchable: Boolean
    /** Experience routes record it and replay it. */
    val routable: Boolean
    /** Wording shown in the interface; the tool name when absent. */
    val label: String?
    /** The sandbox's `shiina phone <action>` can call it (phone capability, text result); everything else is refused. */
    val sandboxCallable: Boolean get() = false
}

/**
 * Looks up tool declarations by name; an unknown name is null. [former] recognises the pre-rename name as the current one (used when reading old run records, see LegacyNames);
 * [names] holds only the names registered now.
 */
class ToolIndex(tools: Collection<ToolInfo>, private val former: (String) -> String? = { null }) {
    private val byName: Map<String, ToolInfo> = tools.associateBy { it.name }

    val names: Set<String> get() = byName.keys

    operator fun get(name: String?): ToolInfo? = name?.let { byName[it] ?: former(it)?.let(byName::get) }

    fun verb(name: String?): Verb? = get(name)?.verb

    /** Name of the tool doing this action: with [capability] given, only that capability's (the group whose core tools are null); without it, the first registered. */
    fun nameOf(verb: Verb, capability: String? = null): String? =
        byName.values.firstOrNull { it.verb == verb && (capability == null || it.capability == capability) }?.name

    /** What the tool doing the same action in screen capability set [from] is called in set [to]; null when there is none. */
    fun counterpart(name: String, to: String): String? = get(name)?.let { nameOf(it.verb, to) }
}

/**
 * One tool: definition (name, description, parameters) + declared risk + execution. A new tool is a new implementation registered in its capability; the dispatcher does not know concrete tools.
 * All state lives in [ToolContext]; tools themselves are stateless.
 */
internal interface AgentTool : ToolInfo {
    val def: ToolDef
    override val capability: String? get() = null
    override val batchable: Boolean get() = false
    override val routable: Boolean get() = false
    override val label: String? get() = null
    /** Does not touch the screen (sandbox and such): skips the lock-screen gate and the screen guard, and images in the result are files, not the screen. */
    val offScreen: Boolean get() = false
    val risk: Risk
    /** A read tool may have an optional write mode; that invocation must use the execution entry point. */
    fun readOnly(args: JsonObject): Boolean = readOnly
    /** Capabilities that are not the interface may declare approval risk directly; interface tools are still judged by target and current observation. */
    val approvalRisk: ApprovalRisk? get() = null
    /** Approval risk declared by this call's arguments (the same tool may prompt for some calls and not others, e.g. root commands); [approvalRisk] by default. */
    fun approvalRisk(args: JsonObject): ApprovalRisk? = approvalRisk
    val concurrency: Concurrency get() = Concurrency.Serial
    /** What the irreversibility judgement reads as this call's target; External tools must give it, others are null (not judged). */
    val gateTarget: GateTarget? get() = null
    /** Does not touch the interface itself; its actions each come back through the execution entry point (page scripts): skips the lock-screen gate and cannot be a read-only call. */
    val composite: Boolean get() = false
    /**
     * Either its actions each go through the execution entry point with their own time limit (page scripts, do_each, sandbox commands), or the inside is another complete task loop (subagent):
     * the outer layer then no longer applies the single-step action cap ([com.example.shiina.core.action.OriginPolicy.actionCapMs]), or a normal long container would be cut off.
     */
    val boundedInside: Boolean get() = composite
    /**
     * Entry offered even while that capability's group is collapsed (see [ToolGroups]): collapsed it uses the short description (prompts/entries/<tool name>.md), expanded it goes back to the full text.
     * Non-entries are null.
     */
    val entry: Entry? get() = null
    /** General tools that belong to no capability and are offered only when a screen-bearing group is expanded (takeover, report obstacle, replay past screens). */
    val withScreens: Boolean get() = false
    /**
     * A call that loses nothing when withdrawn (only waiting, or only asking the vision model, without touching the interface): withdrawn as soon as the user interjects,
     * the result reports [com.example.shiina.core.run.SKIPPED_FOR_NEW_MESSAGE], the model reads that line first and calls it again if it still wants it.
     */
    val yieldsToSteer: Boolean get() = false

    override val name: String get() = def.name
    /** The definition sent to the model; tools that add parameters by how many screens this task has (surface) override it. */
    fun def(ctx: ToolContext): ToolDef = def
    /** Which file the description comes from (prompts/tools/<file>.md); the same name by default, written out separately when several tools share one template. */
    val promptFile: String get() = name
    val description: String get() = def.description
    /** The parameter JSON schema (the one sent to the model). */
    val params: String get() = def.spec().parametersJsonSchema

    /**
     * Which screen this call acts on (the screen capability id): a screen tool uses its own; a general tool that decides by argument reads the arguments; others are null (unchanged).
     * The dispatcher uses this to record which screen was being operated before the call.
     */
    fun aimAt(o: JsonObject): String? = capability

    /** Whether this task can call it (reads the configuration: vision model, skill directory, web port ...). */
    fun available(ctx: ToolContext): Boolean = true

    /** Whether it goes into the tool list sent to the model right now; the same as [available] by default. */
    fun offered(ctx: ToolContext): Boolean = available(ctx)

    suspend fun execute(a: Args, ctx: ToolContext): ToolExecution

    /** On success the result carries the screen after the action (when the action opens its own screen), and a vision-capable main model gets one more frame. */
    val showsScreenAfter: Boolean get() = false

    /**
     * Actions that change the interface (tap, type, clear, key press, back, swipe ...): the dispatcher looks at the screen (element list + frame) before and after the action
     * and writes the actual effect into the result's effect field (ActionEffect on the interface-state side). Screen reads only; no extra action.
     */
    val reportsEffect: Boolean get() = false

    /** Goes into the action log (actions that change something or go somewhere in the phone, the web or the sandbox); with [wideTarget] the target is kept longer. */
    val logged: Boolean get() = false
    val wideTarget: Boolean get() = false
    /** The target written in the action log; when an element name must be written by index, take this screen's latest screen read from [ctx]. */
    fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext): String? = null
    /** The typed text written in the action log (only when it is certainly not a password field). */
    fun logTyped(o: JsonObject, r: ToolExecution): String? = null

    /**
     * Observations the model may cite in its final answer and that execution did not supply separately (which page was opened, command output ...); the dispatcher records them into the verification material
     * together with [ToolExecution.observations]. [log] holds the small cross-tool state (app names listed, files written).
     */
    fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog): List<Observation> = emptyList()
}

/** Tools that change the screen or page state: they must pass the lock-screen/pause gate. Derived from the declared risk; off-screen tools and page scripts are not among them. */
internal val AgentTool.writesScreen: Boolean get() = risk != Risk.Read && !offScreen && !composite

/** Whether a read-only call can run: read-only, touches the screen (off-screen tools have their own guard), not a page script. */
internal val AgentTool.readOnly: Boolean get() = risk == Risk.Read && !offScreen && !composite
