package com.example.shiina.core.assembly

import com.example.shiina.core.agent.CoreSections
import com.example.shiina.core.agent.DO_STEPS_TOOL
import com.example.shiina.core.cap.phone.AppPacing
import com.example.shiina.core.cap.phone.AppTempo
import com.example.shiina.core.cap.phone.PHONE
import com.example.shiina.core.cap.phone.PhoneCapability
import com.example.shiina.core.cap.root.RootCapability
import com.example.shiina.core.cap.root.RootGroup
import com.example.shiina.core.cap.root.RootPort
import com.example.shiina.core.cap.sandbox.SandboxCapability
import com.example.shiina.core.cap.sandbox.SANDBOX
import com.example.shiina.core.cap.sandbox.SANDBOX_BUDGET_MS
import com.example.shiina.core.cap.sandbox.SandboxGroup
import com.example.shiina.core.cap.sandbox.SandboxPort
import com.example.shiina.core.cap.sandbox.FolderFileImporter
import com.example.shiina.core.cap.devicefiles.DEVICE_FILES
import com.example.shiina.core.cap.devicefiles.DeviceFilesCapability
import com.example.shiina.core.cap.devicefiles.DeviceFilesGroup
import com.example.shiina.core.cap.web.WEB
import com.example.shiina.core.cap.web.WebCapability
import com.example.shiina.core.cap.web.WebGroup
import com.example.shiina.core.cap.web.WebPort
import com.example.shiina.core.screen.uistate.IdleScroll
import com.example.shiina.core.cap.web.PagePacing
import com.example.shiina.core.screen.uistate.PlacePace
import com.example.shiina.core.cap.mcp.McpConnection
import com.example.shiina.core.tool.PluginCapability
import com.example.shiina.core.tool.PluginScriptTool
import com.example.shiina.core.tool.PluginToolSpec
import com.example.shiina.core.tool.ScriptRunner
import com.example.shiina.core.general.GeneralGroup
import com.example.shiina.core.learn.knowledge.GuideCatalog
import com.example.shiina.core.learn.memory.MemoryStore
import com.example.shiina.core.run.record.RunRecords
import com.example.shiina.core.learn.memory.ProfileStore
import com.example.shiina.core.learn.memory.UserUtterances
import com.example.shiina.core.learn.skills.PersonalSkills
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.LegacyNames
import com.example.shiina.core.tool.ToolConfig
import com.example.shiina.core.tool.ToolDispatcher
import com.example.shiina.core.tool.ToolIndex
import com.example.shiina.core.screen.vision.ImageOps
import com.example.shiina.core.screen.vision.VisionService
import com.example.shiina.core.workspace.WorkspacePathCheck
import com.example.shiina.core.run.RunId
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.run.RunOrigin
import com.example.shiina.core.trigger.Scheduled
import com.example.shiina.core.trigger.TriggerDefinition
import com.example.shiina.core.trigger.ScheduleAdmin
import com.example.shiina.core.run.ChildRunHost
import com.example.shiina.core.screen.user.UserScreenSource
import java.io.File

private val helperFileTools = DeviceFilesGroup.withSearchAndCopy(searchAndCopyTools(DEVICE_FILES))

/**
 * A task's tools: installs the phone, web, and sandbox capabilities and the core tools. This is the only place that knows several capabilities at once.
 * A capability given no port is still installed (it provides no tools), and its tools are still found when declarations are looked up by name. Exception for root commands: with no port, it is not installed at all.
 */
fun toolDispatcher(
    screen: ScreenPort,
    /** Read-only knowledge and skill catalogs; when empty, knowledge_search / knowledge_read / skill_search / skill_read are not provided. */
    skills: GuideCatalog? = null,
    /** Screenshot another frame for the run record when reading the screen (a frame is kept even for models that cannot view images). */
    recordFrames: Boolean = false,
    /** Vision model; when empty (no model that can view images in settings), no vision tools are provided. */
    vision: VisionService? = null,
    /** Built-in browser; when empty, no web tools are provided, only the phone UI. */
    web: WebPort? = null,
    /** Workspace path checks for web uploads (normalization and symlink resolution are done on the app side). */
    workspacePath: ((String) -> WorkspacePathCheck)? = null,
    /** Pacing for reading the web page by page (make up the dwell time before changing pages, see [PagePacing]); no waiting by default. */
    webPacing: () -> PagePacing = { PagePacing.Off },
    /** A site's browsing-speed requirement (by hostname); by default, the pace of the site knowledge in [skills]. */
    webPlacePace: (String) -> PlacePace = { host -> PlacePace.of(skills?.sitePace(host)) },
    /** Gently scroll the page a few times while dwelling on a web page (see [IdleScroll]); no scrolling by default. */
    webIdleScroll: () -> IdleScroll? = { null },
    /** Pacing for operating step by step in an app (make up the dwell time before actions that change the screen, see [AppPacing]); no waiting by default. */
    appPacing: () -> AppPacing = { AppPacing.Off },
    /** App The actual operating pace in an app (by package name, see [AppTempo]); by default, the pace of the app knowledge in [skills]. */
    appTempo: (String) -> AppTempo = { pkg -> AppTempo.of(skills?.appPace(pkg)) },
    /** Which apps limit browsing speed (by package name, counted by screens and capped); by default the same as [appTempo], taking the apps marked careful in the app knowledge. */
    appCapped: (String) -> Boolean = { pkg -> PlacePace.of(skills?.appPace(pkg)) == PlacePace.CAREFUL },
    /** App Gently scroll a few times during the dwell on a new screen in an app (see [IdleScroll]); no scrolling by default. */
    appIdleScroll: () -> IdleScroll? = { null },
    /** Stable cross-read numbering: screen reads give the model numbers and s<N>, translated back to port numbers before an action. */
    stableRefs: Boolean = false,
    /** After a successful write, wait for the UI to settle and read a screen again, putting the diff from the previous screen into the result's screen field; implies [stableRefs]. */
    inlineScreen: Boolean = false,
    /** Give the model the element table first; attach an image automatically only when element information is clearly insufficient. Actions still carry back element changes. */
    adaptiveVision: Boolean = false,
    /** Speed-up switch deepLinks: provides the open-link tool. */
    deepLinks: Boolean = false,
    /** Memory; memory_search / memory_save / memory_edit are provided only when both this and [utterances] are given. */
    memory: MemoryStore? = null,
    /** The SQLite store behind [memory] (P3): scoped, gated writes. */
    memoryDb: com.example.shiina.core.learn.memory.MemoryStoreDb? = null,
    profile: ProfileStore? = null,
    /** What the user has said this time; quotes for memory_save / memory_edit are checked against it; AgentLoop adds to it. */
    utterances: UserUtterances? = null,
    /** The conversation this task belongs to; recorded as the provenance of memory entries. */
    conversationId: String? = null,
    /** Linux Linux sandbox; sandbox tools are provided when the device supports it (tool calls wait for it while it is not ready). */
    sandbox: SandboxPort? = null,
    /** This task's workspace (conversation ID). */
    workspace: () -> String = { "default" },
    /** Cross-workspace branch gate (consent + branch wires); null = own workspace only. */
    workspaceGate: com.example.shiina.core.cap.sandbox.WorkspaceGate? = null,
    /** Sibling workspace labels for the sandbox prompt discovery line. */
    workspaceSiblings: () -> List<String> = { emptyList() },
    /** When the sandbox starts running a command or script (the task card shows the sandbox command). */
    onSandboxCommand: (String) -> Unit = {},
    /** Progress reported by `shiina progress` in the sandbox. */
    onSandboxProgress: (String) -> Unit = {},
    /** Sandbox tools are waiting for the runtime to be ready (the task card shows it is preparing). */
    onSandboxPreparing: () -> Unit = {},
    /** When a skill script starts running; when not given, reports via [onSandboxCommand]. */
    onSandboxScript: ((String) -> Unit)? = null,
    /** How long sandbox commands in this task may run in total (settings > the work-time level); default [SANDBOX_BUDGET_MS]. */
    sandboxBudgetMs: Long = SANDBOX_BUDGET_MS,
    /** Uniform encoding for images sent to the main model; when empty, sent as-is. */
    imageOps: ImageOps? = vision?.ops,
    /** Capabilities allowed by the opening constraints; legacy callers that pass nothing still get today's tools. */
    runSpec: RunSpec = RunSpec(RunId("legacy"), "legacy", "legacy"),
    /** All external MCP endpoints connected for this task (of any source, assembled by the caller in one place); each becomes a capability, distinguished by serverId. */
    mcpServers: List<McpConnection> = emptyList(),
    /** Store a scheduled task, and say whether it can run on time (see [Scheduled]). */
    scheduleTrigger: ((TriggerDefinition) -> Scheduled)? = null,
    scheduleAdmin: ScheduleAdmin? = null,
    childHost: ChildRunHost? = null,
    /** Persistent workers (send_to_worker / create_worker), offered only on main UI tasks; absent everywhere else. */
    workers: com.example.shiina.core.run.WorkerPort? = null,
    /** Screens the user sent in this conversation; view_user_screen is provided when given and this message or an earlier turn carries a screen. */
    userScreens: UserScreenSource? = null,
    /** The user's personal skills; skill_save (write down or edit a personal skill at the user's request) is provided only when this, [skills], and [utterances] are all given. */
    personalSkills: PersonalSkills? = null,
    /** Whitelist entry for changing Shiina's own settings; when empty, settings_list and settings_set are not provided (see [SelfConfig]). */
    selfConfig: com.example.shiina.core.self.SelfConfig? = null,
    /** Stored run records; history_read (look up what earlier turns read) is provided when given and this conversation has recorded runs in earlier turns. */
    runRecords: RunRecords? = null,
    /** Voice generation/saving; when empty, the audio capability is not installed (no voice model configured or the user has not enabled it). */
    audio: com.example.shiina.core.cap.audio.AudioPort? = null,
    /** The user allows audio to be saved to the music library; off by default. */
    audioSaveEnabled: Boolean = false,
    /** Whether to ask the user before each save; asks by default. */
    audioAskBeforeSave: Boolean = true,
    /** The user allows the model to speak proactively; off by default. */
    audioSpeakTool: Boolean = false,
    /** Video viewing/saving; when empty, the video capability is not installed. */
    video: com.example.shiina.core.cap.video.VideoPort? = null,
    /** Video generation; when empty, video_generate is not provided. */
    videoGeneration: com.example.shiina.core.cap.video.VideoGenerationPort? = null,
    /** Maximum videos generated per task. */
    videoMaxPerTask: Int = 1,
    /** Default duration/aspect ratio/clarity for video generation when unspecified (from user settings). */
    videoDurationSec: Int = 5,
    videoAspect: String = "16:9",
    videoResolution: String = "720p",
    /** Fixed audio transcription port; when empty and [transcribeProvider] is not given, the transcription capability is not installed. */
    transcribe: com.example.shiina.core.cap.transcribe.TranscribePort? = null,
    /** Resolve the transcription port dynamically from the current STT choice; catalog and execution are rechecked, without rebuilding other in-task state. */
    transcribeProvider: (() -> com.example.shiina.core.cap.transcribe.TranscribePort?)? = null,
    /** Image generation/editing/saving to the album; when empty, the image capability is not installed (no image model configured or the user has not enabled it). */
    image: com.example.shiina.core.cap.image.ImagePort? = null,
    /** The user allows saving images to the album; off by default. */
    imageSaveEnabled: Boolean = false,
    /** Whether to ask the user before each save; asks by default. */
    imageAskBeforeSave: Boolean = true,
    /** Maximum images generated per task; beyond that the tool refuses, rather than spending the provider's money. */
    imageMaxPerTask: Int = 8,
    /** Run commands as root (given only on a rooted phone when the user enabled "Allow Shiina to run root commands"); when empty, root tools are not registered. */
    root: RootPort? = null,
    /** User-configured, enabled general web search; when empty, the existing browser search path is kept. */
    webSearch: com.example.shiina.core.search.WebSearch? = null,
    /** Read web pages without opening the browser (fetch directly; when web search selects Ollama, go through Ollama first); when empty, web_fetch is not provided and pages can only be read with the browser. */
    webFetch: com.example.shiina.core.search.WebFetch? = null,
    /** Read Shiina's own state; given only to the phone UI main task with a user present. */
    self: com.example.shiina.core.self.SelfPort? = null,
    /** Operate Shiina's own UI/files/notifications/clipboard; like [self], given only to the phone UI main task with a user present. */
    selfOperate: com.example.shiina.core.self.SelfPort? = null,
    phoneCalls: com.example.shiina.core.calls.PhoneCallPort? = null,
    /** Read and write phone data directly (SMS, call history, contacts, calendar, health, settings...); when empty, not registered. */
    phoneData: com.example.shiina.core.cap.phonedata.PhoneDataPort? = null,
    /** Copy files found in the album into the workspace; when empty, copy_media_to_workspace is not provided. */
    mediaImporter: com.example.shiina.core.cap.phonedata.MediaImporter? = null,
    /** Cross-session task summaries; when given, provides task_memory_search / task_memory_timeline / task_memory_step. */
    taskMemory: com.example.shiina.core.learn.memory.TaskMemoryStore? = null,
    /** The original text of the last two days' notifications and the stored daily, weekly, and monthly summaries (kept by proactive capabilities and qualified to bring into a task); when given, provides notices_read. */
    notices: com.example.shiina.core.proactive.NoticeSource? = null,
    /** Device files accessible when the user starts a task in the UI. */
    deviceFiles: com.example.shiina.core.cap.devicefiles.DeviceFilesPort? = null,
    /** Exit for delivering task results to the owner's bound channel; when empty (the task did not explicitly ask to send to a channel), channel_send_owner is not provided. When unbound, the exit is still present and sending honestly reports unavailable. */
    channelOwner: com.example.shiina.core.cap.channel.ChannelOwnerPort? = null,
    /** Enabled plugin tools (names already assembled as plugin_<id>_<name>); put into the task only when [pluginScriptRunner] is given. */
    pluginTools: List<PluginToolSpec> = emptyList(),
    /** Entry point for running plugin scripts in the app process; when empty, plugin tools are not registered. */
    pluginScriptRunner: ScriptRunner? = null,
    /** Where plugin script argument temp files go; the app uses cacheDir, JVM tests use java.io.tmpdir. */
    pluginArgsDir: File = File(System.getProperty("java.io.tmpdir"), "shiina-plugin-args"),
    /** Streams a document from a system-granted folder to this task's workspace. */
    folderFileImporter: FolderFileImporter? = null,
    /** Mini-apps; when empty (a condition-check Run, or no port available), the miniapp capability is not installed. */
    miniapps: com.example.shiina.core.miniapp.MiniAppPort? = null,
    /** Download skills shared by others; when given, provides skill_import. */
    skillFetch: com.example.shiina.core.learn.skills.SkillFetch? = null,
    /** GitHub chat sign-in port; when given, github_login is offered. The token never enters this layer. */
    githubLogin: com.example.shiina.core.cap.github.GithubLoginPort? = null,
): ToolDispatcher {
    // Device files and authorized folders: the owner's own tasks (on the phone, private-chat channels, scheduled) can all use them
    val ownerTask = runSpec.provenance.ownerTask
    val helper = deviceFiles?.takeIf { ownerTask && (runSpec.capabilities == null || DEVICE_FILES in runSpec.capabilities) }
    val screenshotStore = sandbox?.takeIf {
        it.status() !is com.example.shiina.core.cap.sandbox.SandboxStatus.Unsupported &&
            !runSpec.readOnly && runSpec.provenance.origin != com.example.shiina.core.run.RunOrigin.Child &&
            (runSpec.capabilities == null || "sandbox" in runSpec.capabilities)
    }?.let { com.example.shiina.core.cap.sandbox.WorkspaceScreenshots(it, workspace) }
    val config = ToolConfig(skills, recordFrames, vision, inlineScreen, adaptiveVision, memory, profile, utterances, conversationId,
        imageOps, scheduleTrigger, scheduleAdmin, runSpec, childHost, workers = workers, userScreens = userScreens, personalSkills = personalSkills, selfConfig = selfConfig, runRecords = runRecords, webSearch = webSearch, self = self, selfOperate = selfOperate,
        screenshotStore?.let { store -> { path, png -> store.save(path, png) } }, taskMemory = taskMemory, notices = notices, skillFetch = skillFetch, webFetch = webFetch, memoryDb = memoryDb)
    val providers: List<CapabilityProvider> = listOf(
        object : CapabilityProvider {
            override val id = PHONE
            override fun open(spec: RunSpec) = PhoneCapability(screen, deepLinks, appPacing(), appTempo, appCapped, appIdleScroll())
        },
        object : CapabilityProvider {
            override val id = WEB
            override fun open(spec: RunSpec) = WebCapability(web, workspacePath, webPacing(), webPlacePace, webIdleScroll())
        },
        object : CapabilityProvider {
            override val id = SANDBOX
            override fun open(spec: RunSpec) = SandboxCapability(sandbox, workspace,
                gate = workspaceGate, siblings = workspaceSiblings,
                onSandboxCommand, onSandboxProgress, onSandboxPreparing, onSandboxScript,
                folderAccess = ownerTask && !spec.readOnly,
                folderFileImporter = folderFileImporter,
                // When both sources are available, the helper group already registers the shared tools.
                folderTools = if (helper == null) searchAndCopyTools(SANDBOX) else emptyList(),
                budgetMs = sandboxBudgetMs)
        },
        // When the port is empty, the whole capability is not assembled (the task did not explicitly ask to send to a channel)
        object : CapabilityProvider {
            override val id = com.example.shiina.core.cap.channel.ChannelOwnerCapability.CHANNEL_OWNER
            override fun open(spec: RunSpec) =
                channelOwner?.let { com.example.shiina.core.cap.channel.ChannelOwnerCapability(it) }
        },
    ) + listOfNotNull(githubLogin?.let { port ->
        object : CapabilityProvider {
            override val id = com.example.shiina.core.cap.github.GITHUB
            override fun open(spec: RunSpec) = com.example.shiina.core.cap.github.GithubCapability(port)
        }
    }) + listOfNotNull(video?.let { port ->
        object : CapabilityProvider {
            override val id = com.example.shiina.core.cap.video.VIDEO
            override fun open(spec: RunSpec) = com.example.shiina.core.cap.video.VideoCapability(port, videoGeneration, videoMaxPerTask, videoDurationSec, videoAspect, videoResolution)
        }
    }) + listOfNotNull(if (transcribe != null || transcribeProvider != null) {
        object : CapabilityProvider {
            override val id = com.example.shiina.core.cap.transcribe.TRANSCRIBE
            override fun open(spec: RunSpec) = com.example.shiina.core.cap.transcribe.TranscribeCapability(transcribe, transcribeProvider)
        }
    } else null) + listOfNotNull(audio?.let { port ->
        object : CapabilityProvider {
            override val id = com.example.shiina.core.cap.audio.AUDIO
            override fun open(spec: RunSpec) = com.example.shiina.core.cap.audio.AudioCapability(port, audioSaveEnabled, audioAskBeforeSave, audioSpeakTool)
        }
    }) + listOfNotNull(image?.let { port ->
        object : CapabilityProvider {
            override val id = com.example.shiina.core.cap.image.IMAGE
            override fun open(spec: RunSpec) = com.example.shiina.core.cap.image.ImageCapability(
                port, imageSaveEnabled, imageAskBeforeSave, imageMaxPerTask,
            )
        }
    }) + listOfNotNull(root?.let { port ->
        object : CapabilityProvider {
            override val id = RootCapability.KEY.name
            override fun open(spec: RunSpec) = RootCapability(port)
        }
    }, phoneCalls?.let { port ->
        object : CapabilityProvider {
            override val id = "calls"
            override fun open(spec: RunSpec) = com.example.shiina.core.calls.PhoneCallsCapability(port, spec.threadId, spec.preauthorizedCallNumber)
        }
    }, phoneData?.let { port ->
        object : CapabilityProvider {
            override val id = com.example.shiina.core.cap.phonedata.PHONE_DATA
            override fun open(spec: RunSpec) = com.example.shiina.core.cap.phonedata.PhoneDataCapability(port, mediaImporter,
                if (mediaImporter != null) listOf(CopyMediaToWorkspace) else emptyList())
        }
    }, helper?.let { port ->
        object : CapabilityProvider {
            override val id = DEVICE_FILES
            override fun open(spec: RunSpec) = DeviceFilesCapability(port, workspace, helperFileTools)
        }
    }, miniapps?.let { port ->
        object : CapabilityProvider {
            override val id = com.example.shiina.core.miniapp.MINIAPP
            override fun open(spec: RunSpec) = com.example.shiina.core.miniapp.MiniAppCapability(port, spec) { name -> name in spec.goal }
        }
    }, pluginScriptRunner?.takeIf { pluginTools.isNotEmpty() }?.let { runner ->
        object : CapabilityProvider {
            override val id = "plugin"
            override fun open(spec: RunSpec) = PluginCapability(pluginTools.map { PluginScriptTool(it, runner, pluginArgsDir) })
        }
    }) + mcpServers.map(::McpClientProvider)
    return RunAssembler(providers).assemble(runSpec, config, stableRefs, FORMER_PREFIX, RENAMED, RETIRED, MOVED)
}

/** Prefixes of each capability's tool names before the rename: the phone's have no prefix, the web's is browser_. */
private val FORMER_PREFIX = mapOf(PHONE to "", WEB to "browser_")
/** Verb-part changes in the screen tools' second rename (before -> now), the same for the phone and web sets. */
private val SCREEN_VERBS_MOVED = mapOf(
    "dump_elements" to "list_elements", "locate_on_screen" to "find_visually",
    "screen_description" to "describe", "check_screen" to "diagnose",
)

/** Those whose rest also changed besides the prefix (current name -> earliest name; in the second rename, the screen tools' earliest name was the one shared by several screens). */
private val RENAMED = mapOf("web_wait_for" to "browser_wait") +
    SCREEN_VERBS_MOVED.flatMap { (old, now) -> listOf(PHONE, WEB).map { "${it}_$now" to old } }

/**
 * Tools renamed wholesale (before name -> current name). One split into knowledge and skill lists two: when the model calls the old name, pick by parameter (see [LegacyNames.replacements]),
 * both old names are written in the text.
 */
private val MOVED: Map<String, List<String>> = mapOf(
    "find_skills" to listOf("knowledge_search", "skill_search"),
    "skill_view" to listOf("knowledge_read", "skill_read"),
    "run_script" to listOf("run_bundled_script"),
    "report_barrier" to listOf("handle_obstacle"),
    "report_failure" to listOf("end_not_done"),
    "request_input" to listOf("ask_user"),
    "user_takeover" to listOf("hand_to_user"),
    "recall_screenshot" to listOf("view_past_screens"),
    "wechat_send_owner" to listOf("channel_send_owner"),
) + SCREEN_VERBS_MOVED.flatMap { (old, now) -> listOf(PHONE, WEB).map { "${it}_$old" to listOf("${it}_$now") } }

/** Removed, with no replacement tool (before name -> what to do now): results were handed in with a tool before; now a reply without a call is the answer. */
private val RETIRED = mapOf(
    "finish" to "reply to the user with your answer as text, without calling any tool",
    "phone_ask_app_ai" to "read the app's own screens yourself (asking an app's built-in AI assistant is no longer available)",
)

/** Tool names before the rename -> current names (for reading old routes, run records, and personal skills). */
fun legacyNames(): LegacyNames =
    LegacyNames(knownTools(), FORMER_PREFIX, RENAMED, retired = RETIRED, moved = MOVED)

/** Tool declarations for reading run records: old names recorded before the rename are also recognized as the current tool (same action and capability), so old records score the same as new ones. */
fun recordedTools(): ToolIndex = legacyNames().let { legacy -> ToolIndex(allTools()) { legacy.resolve(it) } }

/** Shiina All tools Shiina may provide, in the order sent to the model. */
internal fun allTools(): List<AgentTool> =
    GeneralGroup.tools + PhoneCapability.tools() + WebGroup.tools + SandboxGroup.tools + com.example.shiina.core.cap.audio.AudioGroup.tools + com.example.shiina.core.cap.transcribe.TranscribeGroup.tools + com.example.shiina.core.cap.image.ImageGroup.tools + com.example.shiina.core.cap.video.VideoGroup.tools + com.example.shiina.core.miniapp.MiniAppGroup.tools + RootGroup.tools + com.example.shiina.core.calls.callAgentTools + com.example.shiina.core.cap.phonedata.PhoneDataGroup.tools + CopyMediaToWorkspace + helperFileTools + com.example.shiina.core.cap.channel.channelOwnerAgentTools + com.example.shiina.core.cap.github.GithubGroup.tools

/** Shiina Declarations of all tools Shiina may provide. */
fun knownTools(): ToolIndex = ToolIndex(allTools())

/** Shiina Names of all tools Shiina may provide (tool names mentioned in skill docs are checked against this). */
fun knownToolNames(): Set<String> = knownTools().names + DO_STEPS_TOOL

/** Dwell when reading the web page by page: when the global operating pace is "fast", do not dwell separately (only wait for the page to load); slower pace levels still make up the dwell as before. Sites have no per-app override. */
fun com.example.shiina.core.cap.phone.AppPacePlan.pagePacing(random: kotlin.random.Random = kotlin.random.Random.Default): PagePacing =
    if (global == com.example.shiina.core.cap.phone.OperatingPace.FAST) PagePacing.Off else PagePacing.human(random)
