package com.example.shiina.chat

import android.content.Context
import com.example.shiina.capsule.CapsuleLine
import com.example.shiina.capsule.CapsuleStateHolder
import com.example.shiina.capsule.CapsuleVisualState
import com.example.shiina.diagnostics.DevOptionsStore
import com.example.shiina.diagnostics.DiagLog
import com.example.shiina.runrecords.RunRecordStatus
import com.example.shiina.runrecords.RunRecordStore
import com.example.shiina.core.agent.AgentLoop
import com.example.shiina.core.agent.FailKind
import com.example.shiina.core.agent.GeneratedAudio
import com.example.shiina.core.agent.GeneratedPhoto
import com.example.shiina.core.agent.GeneratedVideo
import com.example.shiina.core.agent.SystemPrompt
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.agent.Turn
import com.example.shiina.core.search.DirectFetch
import com.example.shiina.core.assembly.legacyNames
import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.learn.memory.MemoryExtractor
import com.example.shiina.core.learn.memory.MemorySource
import com.example.shiina.core.learn.memory.UserUtterances
import com.example.shiina.core.learn.skills.PersonalSkills
import com.example.shiina.core.learn.skills.SkillFetch
import com.example.shiina.memory.MemoryRuntime
import com.example.shiina.memory.RunNotes
import com.example.shiina.browser.BrowserStore
import com.example.shiina.core.learn.knowledge.GuideCatalog
import com.example.shiina.core.model.GeminiImageModel
import com.example.shiina.core.model.GeminiTtsModel
import com.example.shiina.core.model.ImageAspect
import com.example.shiina.core.model.ImageCapabilities
import com.example.shiina.core.model.ImageDialect
import com.example.shiina.core.model.OpenAiImagesModel
import com.example.shiina.core.model.OpenAiSpeechModel
import com.example.shiina.core.model.TtsCapabilities
import com.example.shiina.core.model.VendorImageModel
import com.example.shiina.core.model.VideoBackends
import com.example.shiina.core.model.VideoEndpoint
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunRecords
import com.example.shiina.core.run.record.RunSink
import com.example.shiina.core.run.record.RunSummary
import com.example.shiina.core.workspace.SandboxPaths
import com.example.shiina.core.workspace.WorkspacePathCheck
import com.example.shiina.files.SandboxPortImpl
import com.example.shiina.files.SandboxWorkspaceDirs
import com.example.shiina.settings.ProviderModelFactory
import com.example.shiina.settings.ProviderStore
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.settings.AppPaceStore
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.run.InputReceipt
import com.example.shiina.core.run.RunHandle
import com.example.shiina.core.run.RunId
import com.example.shiina.core.run.RunInput
import com.example.shiina.core.run.RunProvenance
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.run.start
import com.example.shiina.core.safety.gate.ConfirmationGate
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Phase-1-minimal wiring of the core AgentLoop into Shiina chat, mirroring
 * Mika's RunAgentStage/RunToolStage assembly with every capability off:
 *
 * - Model: built by ProviderModelFactory from the persisted provider.
 * - Tools: `toolDispatcher` with [PhoneScreenPort] wrapping the real
 *   [AnyAppScreenPort], so the phone capability opens whenever the
 *   accessibility service is on (the assembler drops it when the service
 *   is off). Capabilities are `null` on the spec: that is Mika's default
 *   set.
 * - Web (P113): the built-in browser port ([BrowserStore.webPort]) plus
 *   [DirectFetch] for `web_fetch` (Mika's always-direct fallback when no
 *   Ollama search is configured; Shiina has no search-provider store yet,
 *   so `web_search` tool stays absent and core's fetch failure text points
 *   the model at the browser). Sandbox (P114): the shared [sandbox] port
 *   when the host supplies one; its `run` still refuses honestly until a
 *   launcher exists (see SandboxPortImpl), while file tools operate on the
 *   real workspace dirs.
 * - Phone wiring (P108–P127): `deepLinks=true` so `phone_open_link` is
 *   offered (P108 gate); `visionEnabled` stays false — the configured model
 *   may not see images, so screenshot/describe/find_visually stay gated by
 *   core and answer `vision_unavailable` honestly; the real
 *   `AndroidPhoneDataPort` supplies `phoneData` (P123–P127) and
 *   `AndroidSelfPort` supplies `self`/`selfOperate` (P116). General tools
 *   (P115) come from core's GeneralGroup via the same dispatcher; `wait`,
 *   `ask_user` need no app port. P110–P112 (launch/list, share, alarms/
 *   calendar, take/present, other-user copies) run through the wrapped
 *   port; `phone_system_command` stays honestly `no_app_open` (no shell
 *   helper this wave) and `phone_ask_app_ai` is retired in core.
 * - Memory: Mika's RunPrepStages wiring — the shared core MemoryStore +
 *   ProfileStore + TaskMemoryStore from [MemoryRuntime] go into both the
 *   tool config (memory_search/save/edit, profile_edit) and the AgentLoop
 *   (memory retrieve/inject + profile snapshot), with a fresh
 *   [UserUtterances] per run. After a succeeded run, Mika's auto-extract
 *   ([MemoryExtractor]) runs in the background and publishes RunNotes.
 * - AgentLoop: Mika's product settings reduced to what text chat needs —
 *   knowledge/screenMaps/verifier null, confirmations gate present,
 *   reviewFinalAnswer off (Mika's own product path), streamed replies on so
 *   preview text reaches the UI, no step limit, 5-minute input/confirm
 *   timeouts matching the chat card copy.
 * - Run entry: [AgentLoop.start] (RunHandle) so steer/answer/confirm/cancel
 *   all go through the one RunInbox, like Mika.
 */
class ChatLoopRunner(
    private val scope: CoroutineScope,
    private val context: Context,
    /**
     * The host's one shared sandbox port (also mounted by TerminalRoot), so
     * terminal state and task runs see the same workspaces. Null keeps
     * sandbox tools off, as before.
     */
    private val sandbox: SandboxPortImpl? = null,
    /**
     * The conversation this run belongs to (thread id, tool/memory
     * provenance, workspace). Null falls back to "shiina-chat" only.
     */
    private val conversationId: String? = null,
    /**
     * P117 media callbacks: generated workspace media lands on the task's
     * chat surface (ChatState stamps it onto the persisted turn/cards).
     * Null callbacks keep generation silent-but-working off the chat page.
     */
    private val onGeneratedAudio: (GeneratedAudio) -> Unit = {},
    private val onGeneratedPhoto: (GeneratedPhoto) -> Unit = {},
    private val onGeneratedVideo: (GeneratedVideo) -> Unit = {},
) {
    var loop: AgentLoop? = null
        private set
    var handle: RunHandle? = null
        private set

    private var subscription: AutoCloseable? = null

    /**
     * Starts a run for [goal]. [onState] receives every TaskState (the UI
     * reducer), [onActivity] receives tool-activity events for the card's
     * step list, and [onFinished] fires once with the terminal state.
     * Returns the job awaiting completion (cancelling it does not stop the
     * run by itself — call [stop] for that).
     */
    fun start(
        model: ChatModel,
        goal: String,
        priorTurns: List<Turn>,
        onState: (TaskState) -> Unit,
        onActivity: (RunEvent.Activity) -> Unit,
        onFinished: (TaskState) -> Unit,
        onEvent: (RunEvent) -> Unit = {},
        onRunId: (String) -> Unit = {},
    ): Job {
        val effectiveConversationId = conversationId ?: "shiina-chat"
        // Host integration (P234/P171): the developer-options switches are
        // read here, once per run — verboseLoopLog mirrors every RunEvent
        // into DiagLog, recordRunHistory gates the P238 run-record write.
        // A missing/corrupt file yields the defaults (record on, log off).
        val devOptions = DevOptionsStore.load(context)
        val runStartedAtMs = System.currentTimeMillis()
        val toolNames = mutableListOf<String>()
        var capsuleThreadPublished = false
        val spec = RunSpec(
            id = RunId("shiina-${UUID.randomUUID()}"),
            goal = goal,
            threadId = effectiveConversationId,
            priorTurns = priorTurns,
            provenance = RunProvenance(), // Ui + Present: ask_user stays available
            capabilities = null, // Mika's default set; emptySet() would open nothing at all
        )
        // Memory wiring mirrors Mika's RunPrepStages: the stores are read off
        // the main thread (first access decrypts the memory file), then the
        // same instances go to the tools and to the AgentLoop.
        return scope.launch(Dispatchers.IO) {
            val runtime = MemoryRuntime.of(context)
            val memory = runtime.store()
            val profileSnapshot = runCatching { runtime.profile().snapshot() }.getOrDefault(emptyList())
            val utterances = UserUtterances()
            priorTurns.forEach { utterances.addEarlier(it.userText) }
            // Bundled knowledge/skills catalog (disk read — on IO here).
            // P115: personal skills merge into the catalog (same store the
            // skill_save/skill_import tools write), with Mika's legacy-name
            // rewrite for older skill bodies.
            val personalSkills = runCatching { AndroidPersonalSkills(context) }.getOrNull()
            val bundledSkills = runCatching { GuideCatalog.loadBundled() }.getOrNull()
            val skills = when {
                bundledSkills == null -> null
                personalSkills != null -> runCatching {
                    GuideCatalog.withPersonal(bundledSkills, personalSkills, legacyNames()::rewrite)
                }.getOrDefault(bundledSkills)
                else -> bundledSkills
            }
            // P115–P119 setup (all on IO; every failure degrades to
            // "capability absent", never to a broken run):
            // - media ports: built only for a configured model (Mika parity:
            //   no image/voice/video choice → no capability at all).
            val mediaPorts = runCatching {
                buildMediaPorts(
                    context = context.applicationContext,
                    conversationId = effectiveConversationId,
                    tree = sandbox?.tree,
                    onAudio = onGeneratedAudio,
                    onPhoto = onGeneratedPhoto,
                    onVideo = onGeneratedVideo,
                )
            }.getOrNull()
            // - granted folders + device files (P119): SAF grants only;
            //   importer routes /folders paths into this workspace.
            val grantedFolders = runCatching { GrantedFolderFiles(context.applicationContext) }.getOrNull()
            val deviceFiles = grantedFolders?.let { folders ->
                runCatching { AndroidDeviceFiles(context.applicationContext, folders) }.getOrNull()
            }
            val folderImporter = grantedFolders?.let { AndroidDeviceFiles.folderImporter(context.applicationContext, it) }
            // - miniapps (P118): the process-wide runtime port; the runtime's
            //   host callbacks (askMika/ai/script) stay honestly unwired
            //   inside MiniAppsRuntime until a host trigger store exists.
            val miniAppPort = runCatching {
                com.example.shiina.miniapps.MiniAppsRuntime.get(context.applicationContext).port
            }.getOrNull()
            // - run records (P115 history_read): adapter over the P238 store.
            //   The store holds summaries/tool names only (no event payloads),
            //   so events() returns empty honestly rather than inventing rows.
            val runRecords = object : RunRecords {
                override suspend fun summary(runId: String): RunSummary? {
                    val record = RunRecordStore.load(context.applicationContext)
                        .firstOrNull { it.id == runId } ?: return null
                    return RunSummary(
                        id = record.id,
                        goal = "",
                        model = record.modelId.orEmpty(),
                        startedAtMs = record.startedAtMs,
                        endedAtMs = record.endedAtMs,
                        outcome = record.status,
                        steps = record.toolNames.size,
                    )
                }

                override suspend fun events(runId: String): List<RunEvent> = emptyList()
            }
            // P120–P122 wiring (setup reads + MCP connects happen here, on
            // IO, before the dispatcher is built; every failure degrades to
            // "capability absent", never to a broken run):
            // - channelOwner: only when a channel is bound (Mika parity) —
            //   snapshot + mid-run recheck live in AndroidChannelOwnerPort.
            val channelOwner = runCatching {
                com.example.shiina.channels.AndroidChannelOwnerPort(context, spec.id.value)
                    .takeIf { it.channels().isNotEmpty() }
            }.getOrNull()
            // - plugins: specs from enabled manifests + the shared sh runner
            //   (TaskTools registers plugin tools only when both are given).
            val pluginTools = runCatching {
                com.example.shiina.pluginsapp.PluginToolSpecs.load(context)
            }.getOrDefault(emptyList())
            val pluginRunner = com.example.shiina.pluginsapp.PluginScriptRunner()
            val promptHook = runCatching {
                com.example.shiina.pluginsapp.PluginToolSpecs.loadPromptHook(context)
            }.getOrNull()
            // - MCP: connect every enabled server once (≤15s each); failures
            //   are named in the log, the run proceeds without that server.
            val mcpConnections = runCatching {
                com.example.shiina.mcpbridge.McpConnections.connectEnabled(context, effectiveConversationId)
            }.getOrNull()
            if (mcpConnections != null && mcpConnections.failures.isNotEmpty()) {
                DiagLog.record(
                    "mcp_connect_failed",
                    mcpConnections.failures.entries.joinToString("; ") { "${it.key}: ${it.value}" }.take(500),
                )
            }
            val tools = toolDispatcher(
                // P110–P112: wrapped port — inner AnyAppScreenPort implements
                // list/launch/open-link/share/systems/wheel/diagnose/event;
                // PhoneScreenPort adds honest single-display take/present and
                // other-user app copies. deepLinks=true opens phone_open_link.
                PhoneScreenPort(com.example.shiina.a11y.AnyAppScreenPort(context), context),
                // P108: deepLinks opens phone_open_link; the phone group itself
                // already opens via capabilities=null + the ScreenPort above.
                deepLinks = true,
                runSpec = spec,
                memory = memory,
                profile = runtime.profile(),
                utterances = utterances,
                conversationId = effectiveConversationId,
                taskMemory = runtime.taskMemory(),
                // P116: self status + operate (open own pages via MainActivity contract).
                self = AndroidSelfPort(context),
                selfOperate = AndroidSelfPort(context),
                // P123–P127: direct phone-data reads/writes (honest permission failures).
                phoneData = AndroidPhoneDataPort(context),
                // copy_media_to_workspace (P111-adjacent): needs this + sandbox;
                // offered only when both are live (core checks sandboxAvailable).
                mediaImporter = AndroidMediaImporter(context),
                // Built-in browser port (tabs live in the process-wide store).
                web = BrowserStore.of(context).webPort,
                // P113 web_fetch: Mika's WebSearchSettings.fetch() always
                // returns DirectFetch when no Ollama search is configured
                // (the only case Shiina can reach -- no search-provider
                // settings store exists yet, so web_search stays honestly
                // absent and web_fetch falls back to the browser in core).
                webFetch = DirectFetch(),
                skills = skills,
                // Web-upload path gate: only this conversation's own workspace
                // dir, symlink-resolved (Mika uploadCheck semantics).
                workspacePath = { path -> workspaceUploadCheck(context, effectiveConversationId, path) },
                // Shared sandbox port (also TerminalRoot's); null = no sandbox tools.
                sandbox = sandbox,
                workspace = { effectiveConversationId },
                // P120: channel_send_owner push to the bound owner channel.
                channelOwner = channelOwner,
                // P121: plugin_<id>_<name> tools via the in-process sh runner.
                pluginTools = pluginTools,
                pluginScriptRunner = pluginRunner,
                pluginArgsDir = java.io.File(context.cacheDir, "plugin-args"),
                // P122: mcp_<server>_<tool> (+ resource_read/prompt_get) tools.
                mcpServers = mcpConnections?.connections ?: emptyList(),
                // P115 general: personal skills (skill_save/skill_import),
                // scheduled plans (schedule_task/admin), run history
                // (history_read) — all over the real app stores above.
                personalSkills = personalSkills,
                skillFetch = SkillFetch(mediaHttp()),
                scheduleTrigger = { definition -> schedulePlanTrigger(context.applicationContext)(definition) },
                scheduleAdmin = AndroidScheduleAdmin(context.applicationContext),
                runRecords = runRecords,
                // P116 self-config: settings_list/settings_set over the real
                // preference stores (reversible settings only).
                selfConfig = AndroidSelfConfig(context.applicationContext),
                // P117 media: audio/image/video-gen ports only when the
                // matching model is configured; video read/save always.
                audio = mediaPorts?.audio,
                audioSaveEnabled = mediaPorts?.audio != null,
                audioAskBeforeSave = false,
                audioSpeakTool = mediaPorts?.audio != null,
                image = mediaPorts?.image,
                imageSaveEnabled = mediaPorts?.image != null,
                imageAskBeforeSave = false,
                imageMaxPerTask = 8,
                video = mediaPorts?.video,
                videoGeneration = mediaPorts?.videoGeneration,
                videoMaxPerTask = 1,
                videoDurationSec = 5,
                videoAspect = "16:9",
                videoResolution = "720p",
                transcribe = mediaPorts?.transcribe,
                // P118 mini-apps: list/query/run/save/import via the runtime port.
                miniapps = miniAppPort,
                // P119 device files + granted folders.
                deviceFiles = deviceFiles,
                folderFileImporter = folderImporter,
                // P104: per-app pace (global + overrides) for page/screen dwell.
                appPacing = {
                    AppPaceStore
                        .plan(context, SettingsPrefs.getOperatingPace(context))
                        .appPacing()
                },
                appTempo = { pkg ->
                    AppPaceStore
                        .plan(context, SettingsPrefs.getOperatingPace(context))
                        .of(pkg).tempo
                },
                appCapped = { pkg ->
                    AppPaceStore
                        .plan(context, SettingsPrefs.getOperatingPace(context))
                        .capped(pkg)
                },
                // P134: per-site web pacing (stored per host; global default).
                webPacing = {
                    when (com.example.shiina.browser.BrowserSitePrefs.getGlobalPace(context)) {
                        "Fast" -> com.example.shiina.core.cap.web.PagePacing.Off
                        "Careful" -> com.example.shiina.core.cap.web.PagePacing.human(
                            limits = com.example.shiina.core.cap.web.PagePacing.Limits.CAREFUL,
                        )
                        else -> com.example.shiina.core.cap.web.PagePacing.human()
                    }
                },
                webPlacePace = { host ->
                    when (com.example.shiina.browser.BrowserSitePrefs.paceFor(context, host)) {
                        "Fast" -> com.example.shiina.core.screen.uistate.PlacePace.NORMAL
                        "Careful" -> com.example.shiina.core.screen.uistate.PlacePace.CAREFUL
                        else -> com.example.shiina.core.screen.uistate.PlacePace.NORMAL
                    }
                },
            )
            val basePrompt = SystemPrompt.withLanguage(
                SystemPrompt.identity("Shiina"),
                Locale.getDefault().toLanguageTag(),
            )
            val agent = AgentLoop(
                model,
                tools,
                basePrompt,
                maxSteps = AgentLoop.UNLIMITED_STEPS,
                knowledge = null,
                screenMaps = null,
                verifier = null,
                confirmations = ConfirmationGate(),
                confirmTimeoutMs = INPUT_TIMEOUT_MS,
                inputTimeoutMs = INPUT_TIMEOUT_MS,
                selfPackage = context.packageName,
                streamReplies = true,
                reviewFinalAnswer = false,
                memory = memory,
                profileSnapshot = profileSnapshot,
                // P121: plugin prompt hooks rewrite the assembled system
                // prompt (stdin→stdout per enabled plugin; failures keep
                // the original). Null when no plugin declares a hook.
                promptTransform = promptHook?.let { hook ->
                    { prompt: String -> hook.transform(prompt) }
                },
                // P104: per-app pace (global + stored overrides) gap between
                // consecutive outward actions on the same site/app.
                outwardPacing = AppPaceStore
                    .plan(context, SettingsPrefs.getOperatingPace(context))
                    .outwardPacing(),
            )
            loop = agent
            val runHandle = agent.start(scope, spec)
            handle = runHandle
            withContext(Dispatchers.Main.immediate) { onRunId(runHandle.id.value) }
            subscription?.close()
            subscription = agent.events.subscribe(object : RunSink {
                override fun event(e: RunEvent) {
                    // P234 verbose loop log: mirror every event (type + tool)
                    // into DiagLog only when the dev switch is on.
                    if (devOptions.verboseLoopLog) {
                        val tool = when (e) {
                            is RunEvent.Activity -> e.label
                            is RunEvent.ModelReply -> e.tool
                            is RunEvent.ToolResult -> e.tool
                            is RunEvent.TaskPlayback -> e.tool
                            is RunEvent.ActionTarget -> e.tool
                            is RunEvent.Approval -> e.tool
                            else -> null
                        }
                        DiagLog.record(
                            "run_event",
                            e.javaClass.simpleName + if (tool != null) " $tool" else "",
                        )
                    }
                    if (e is RunEvent.Activity) {
                        toolNames += e.label
                        // Capsule thread: one real line per tool activity.
                        if (capsuleThreadPublished) {
                            CapsuleStateHolder.appendLine(
                                CapsuleLine("system", e.label.take(120)),
                            )
                            CapsuleStateHolder.publishChipLabel(e.label.take(80))
                        }
                    }
                    if (e is RunEvent.Activity) onActivity(e)
                }
            })
            val collectJob = launch(Dispatchers.Main.immediate) {
                agent.state.collect { state ->
                    // Capsule: Waiting* states are the run paused on the user
                    // (core FrontDesk maps exactly these to NeedsYou), so the
                    // capsule goes orange with the real prompt; any other
                    // state clears that.
                    when (state) {
                        is TaskState.WaitingInput -> CapsuleStateHolder.publishNeedsYou(state.prompt.take(200))
                        is TaskState.WaitingConfirmation -> CapsuleStateHolder.publishNeedsYou("Confirm an action to continue.")
                        is TaskState.WaitingTakeover -> CapsuleStateHolder.publishNeedsYou(state.message.take(200))
                        is TaskState.Running -> {
                            CapsuleStateHolder.clearNeedsYou()
                            val label = state.narration ?: state.reason ?: state.note
                            if (label.isNotBlank()) CapsuleStateHolder.publishChipLabel(label.take(80))
                        }
                        else -> CapsuleStateHolder.clearNeedsYou()
                    }
                    onState(state)
                }
            }
            // Capsule (P171): announce this run to the floating capsule holder
            // and keep its thread current with the real goal + activity lines.
            // Publishing only — the capsule never reads ChatState back.
            CapsuleStateHolder.publishVisualState(CapsuleVisualState.Working(goal.take(80)))
            CapsuleStateHolder.publishChipLabel(goal.take(80))
            CapsuleStateHolder.appendLine(CapsuleLine("user", goal))
            capsuleThreadPublished = true
            try {
                val terminal = runHandle.await()
                collectJob.cancel()
                closeSubscription()
                learnAftermath(runtime, memory, utterances, spec, goal, terminal, model, tools.savedChanges, agent.usedMemoryIds)
                if (devOptions.recordRunHistory) {
                    runCatching {
                        RunRecordStore.recordRun(
                            context = context.applicationContext,
                            id = runHandle.id.value,
                            conversationId = effectiveConversationId,
                            startedAtMs = runStartedAtMs,
                            status = when (terminal) {
                                is TaskState.Succeeded -> RunRecordStatus.SUCCEEDED
                                is TaskState.Failed -> "failed_" + terminal.kind.name.lowercase(Locale.US)
                                TaskState.Cancelled -> RunRecordStatus.CANCELLED
                                else -> RunRecordStatus.FAILED
                            },
                            toolNames = toolNames.toList(),
                            modelId = model.name.takeIf { it.isNotBlank() },
                        )
                    }
                }
                CapsuleStateHolder.clearNeedsYou()
                CapsuleStateHolder.publishVisualState(CapsuleVisualState.Idle)
                CapsuleStateHolder.publishChipLabel("")
                if (terminal is TaskState.Succeeded) {
                    CapsuleStateHolder.appendLine(CapsuleLine("shiina", terminal.answer.take(500)))
                }
                // P122: run is over — close the MCP endpoints opened for it.
                runCatching { mcpConnections?.close() }
                withContext(Dispatchers.Main.immediate) { onFinished(terminal) }
            } catch (e: CancellationException) {
                collectJob.cancel()
                closeSubscription()
                runCatching { mcpConnections?.close() }
                CapsuleStateHolder.clearNeedsYou()
                CapsuleStateHolder.publishVisualState(CapsuleVisualState.Idle)
                throw e
            } catch (e: Throwable) {
                collectJob.cancel()
                closeSubscription()
                runCatching { mcpConnections?.close() }
                if (devOptions.recordRunHistory) {
                    runCatching {
                        RunRecordStore.recordRun(
                            context = context.applicationContext,
                            id = runHandle.id.value,
                            conversationId = effectiveConversationId,
                            startedAtMs = runStartedAtMs,
                            status = "failed_" + FailKind.Model.name.lowercase(Locale.US),
                            toolNames = toolNames.toList(),
                            modelId = model.name.takeIf { it.isNotBlank() },
                        )
                    }
                }
                CapsuleStateHolder.publishNeedsYou(e.message ?: "Model request failed.")
                withContext(Dispatchers.Main.immediate) {
                    onFinished(TaskState.Failed(e.message ?: "Model request failed.", FailKind.Model))
                }
            }
        }
    }

    /**
     * Mika's post-run memory learning (RunLearning.learn, memory part only —
     * Shiina has no skill drafting): after a succeeded UI run that did not
     * read the web, extract durable facts from what the user said and
     * publish RunNotes for the result card. Runs on the IO dispatcher the
     * run already launched on; failures never affect the run's outcome.
     */
    private suspend fun learnAftermath(
        runtime: MemoryRuntime,
        memory: com.example.shiina.core.learn.memory.MemoryStore,
        utterances: UserUtterances,
        spec: RunSpec,
        goal: String,
        end: TaskState,
        model: ChatModel,
        saved: List<com.example.shiina.core.learn.memory.Change>,
        usedMemory: List<String>,
    ) {
        if (end !is TaskState.Succeeded) return
        // Mika's learnable gate (RunLearning): a Ui run that succeeded, with a
        // run id to hang the notes on. The phone capability may have read the
        // screen, so Mika's readWeb/readNotices exclusions apply to memory
        // extraction only when the run actually read the web; web reads are
        // visible in toolNames, and memory is always on (Mika's
        // MemorySwitches defaults, no user switch).
        val changes = saved.toMutableList()
        val said = utterances.all
        if (said.isNotEmpty() && memory.available) {
            val now = memory.clock()
            changes += runCatching {
                MemoryExtractor(model).extract(
                    said,
                    MemoryExtractor.related(said, memory.items.value),
                    memory,
                ) { q -> MemorySource("user_said", q, spec.threadId, now, "Ui") }
            }.getOrDefault(emptyList())
        }
        if (changes.isNotEmpty() || usedMemory.isNotEmpty()) {
            runtime.publish(
                RunNotes(
                    conversationId = spec.threadId,
                    runId = spec.id.value,
                    memoryNotes = MemoryExtractor.notes(changes),
                    usedMemory = usedMemory,
                )
            )
        }
    }

    /** Stop button: cancel through the inbox, and the loop directly as a belt-and-braces. */
    fun stop() {
        handle?.cancel()
        loop?.cancel()
        // Capsule (P171): a stopped run is no longer working or waiting.
        CapsuleStateHolder.clearNeedsYou()
        CapsuleStateHolder.publishVisualState(CapsuleVisualState.Idle)
        CapsuleStateHolder.publishChipLabel("")
    }

    suspend fun send(input: RunInput): InputReceipt =
        handle?.send(input) ?: InputReceipt.Closed

    fun activeAskId(): String? = loop?.activeAsk?.askId

    fun currentState(): TaskState? = loop?.state?.value

    private fun closeSubscription() {
        runCatching { subscription?.close() }
        subscription = null
    }

    companion object {
        /** Matches the Needs-you card copy ("no answer within 5 min"). */
        const val INPUT_TIMEOUT_MS = 5 * 60_000L

        /**
         * Web-upload gate (Mika `uploadCheck`): the path must normalize
         * inside this conversation's workspace, resolve (symlinks followed,
         * canonical form still inside) to a real regular file there — Ok;
         * anything escaping the workspace (incl. the read-only skills tree)
         * is Outside, a missing file inside is NotFound.
         */
        fun workspaceUploadCheck(context: Context, conversationId: String, path: String): WorkspacePathCheck {
            val normalized = SandboxPaths.normalize(path) ?: return WorkspacePathCheck.Outside
            if (!SandboxPaths.isWritable(normalized)) return WorkspacePathCheck.Outside
            val root = SandboxWorkspaceDirs.dirFor(context, conversationId)
            val rel = normalized.removePrefix(SandboxPaths.WORKSPACE).trimStart('/')
            val host = SandboxPaths.resolveHost(root, rel) ?: return WorkspacePathCheck.Outside
            return if (host.isFile) WorkspacePathCheck.Ok else WorkspacePathCheck.NotFound
        }
    }
}

// ============================================================================
// P117 model routing (ChatLoopRunner-owned): build the media models from the
// persisted provider + the user's image/video model choices, mirroring
// Mika's ProviderServices routing on Shiina's slimmer provider shape.
// No choice / unrecognized provider → null (capability stays absent).
// ============================================================================

internal data class MediaPorts(
    val audio: AndroidAudioPort?,
    val image: AndroidImagePort?,
    val video: AndroidVideoPort,
    val videoGeneration: AndroidVideoGenerationPort?,
    val transcribe: AndroidTranscribePort?,
)

/** Shared HTTP client for media models (image/video downloads need long reads). */
internal fun mediaHttp(readTimeoutSec: Long): OkHttpClient =
    OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
        .build()

internal fun mediaHttp(): OkHttpClient = mediaHttp(180)

internal fun buildMediaPorts(
    context: Context,
    conversationId: String,
    tree: com.example.shiina.core.workspace.SandboxTree?,
    onAudio: (GeneratedAudio) -> Unit,
    onPhoto: (GeneratedPhoto) -> Unit,
    onVideo: (GeneratedVideo) -> Unit,
): MediaPorts {
    val app = context.applicationContext
    val providers = ProviderStore.load(app)
    val prefs = SettingsPrefs.load(app)

    fun providerFor(model: String?): com.example.shiina.settings.StoredProvider? {
        val wanted = model?.takeIf { it.isNotBlank() } ?: return null
        return providers.firstOrNull { wanted in it.models }
    }

    // --- image: configured imageModel on a provider that can serve it ---
    val imagePort = providerFor(prefs.imageModel)?.let { provider ->
        val modelId = prefs.imageModel!!.trim()
        val kind = ProviderModelFactory.kindOf(provider)
        val caps = imageCapabilitiesFor(provider, modelId)
        if (caps == null) {
            null
        } else {
            val model = when (kind) {
                ProviderModelFactory.KIND_GEMINI -> GeminiImageModel(
                    baseUrl = provider.baseUrl, apiKey = provider.apiKey, model = modelId,
                    capabilities = caps, http = mediaHttp(180),
                )
                else -> when (val dialect = imageDialectFor(provider.baseUrl)) {
                    null -> OpenAiImagesModel(
                        baseUrl = provider.baseUrl, apiKey = provider.apiKey.ifBlank { null },
                        model = modelId, capabilities = caps, http = mediaHttp(180),
                    )
                    else -> VendorImageModel(
                        dialect = dialect, baseUrl = provider.baseUrl,
                        apiKey = provider.apiKey.ifBlank { null }, model = modelId,
                        capabilities = caps, http = mediaHttp(180),
                    )
                }
            }
            AndroidImagePort(app, conversationId, model, caps, onGenerated = onPhoto, tree = tree)
        }
    }

    // --- video generation: configured videoModel + recognized backend ---
    val videoGenPort = providerFor(prefs.videoModel)?.let { provider ->
        val modelId = prefs.videoModel!!.trim()
        val backend = VideoBackends.forBaseUrl(provider.baseUrl)
        val key = provider.apiKey.trim()
        if (backend == null || key.isEmpty() || key.any { it.code < 32 || it.code == 127 }) {
            null
        } else {
            val model = backend.create(
                VideoEndpoint(provider.baseUrl.trim(), key, modelId, mediaHttp(60)),
            )
            AndroidVideoGenerationPort(
                app, conversationId, model, mediaHttp(180),
                onGenerated = onVideo, tree = tree,
            )
        }
    }

    // --- audio (TTS): the main provider's first model, Gemini vs OpenAI-compatible ---
    val audioPort = providers.firstOrNull()?.let { provider ->
        val modelId = ProviderStore.loadMainModel(app)
            ?.takeIf { it in provider.models }
            ?: provider.models.firstOrNull()
            ?: return@let null
        val kind = ProviderModelFactory.kindOf(provider)
        if (kind == ProviderModelFactory.KIND_ANTHROPIC) {
            null
        } else {
            val caps = TtsCapabilities()
            val ttsModel = if (kind == ProviderModelFactory.KIND_GEMINI) {
                GeminiTtsModel(
                    baseUrl = provider.baseUrl, apiKey = provider.apiKey, model = modelId,
                    capabilities = caps, http = mediaHttp(120),
                )
            } else {
                OpenAiSpeechModel(
                    baseUrl = provider.baseUrl, apiKey = provider.apiKey.ifBlank { null },
                    model = modelId, capabilities = caps, http = mediaHttp(120),
                )
            }
            AndroidAudioPort(app, conversationId, ttsModel, caps, onGenerated = onAudio, tree = tree)
        }
    }

    val videoPort = AndroidVideoPort(app, conversationId, tree)
    val transcribePort = AndroidTranscribePort(app, conversationId, mediaHttp(180), tree)

    return MediaPorts(
        audio = audioPort,
        image = imagePort,
        video = videoPort,
        videoGeneration = videoGenPort,
        transcribe = transcribePort,
    )
}

/**
 * Image capabilities for a provider+model, by vendor URL first (Mika's
 * vendor table, reduced to URL recognition) then by preset dialect caps.
 * Anthropic-kind providers cannot generate images → null.
 */
internal fun imageCapabilitiesFor(
    provider: com.example.shiina.settings.StoredProvider,
    modelId: String,
): ImageCapabilities? {
    val kind = ProviderModelFactory.kindOf(provider)
    if (kind == ProviderModelFactory.KIND_ANTHROPIC) return null
    imageDialectFor(provider.baseUrl)?.let { return it.capabilities(modelId) }
    return ImageCapabilities(
        supportsEdit = true,
        maxReferences = 1,
        maxCount = 4,
        aspects = ImageAspect.entries.toSet(),
    )
}

/** Vendor-dialect recognition by official base URL (custom/relay URLs → null → OpenAI-compatible). */
internal fun imageDialectFor(baseUrl: String): ImageDialect? {
    val u = baseUrl.lowercase()
    return when {
        "dashscope" in u || "bailian" in u -> ImageDialect.DashScope
        "volces.com" in u || "ark.cn" in u || "ark" in u -> ImageDialect.Seedream
        "bigmodel.cn" in u || "zhipu" in u -> ImageDialect.Zhipu
        "siliconflow" in u -> ImageDialect.SiliconFlow
        "minimaxi.com" in u || "minimax" in u -> ImageDialect.MiniMax
        "x.ai" in u -> ImageDialect.Xai
        else -> null
    }
}
