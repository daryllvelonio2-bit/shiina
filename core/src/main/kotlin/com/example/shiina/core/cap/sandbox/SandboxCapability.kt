package com.example.shiina.core.cap.sandbox

import com.example.shiina.core.capability.Capability
import com.example.shiina.core.capability.CapabilityKey
import com.example.shiina.core.capability.CapabilityStatus
import com.example.shiina.core.capability.PromptEnv
import com.example.shiina.core.safety.guard.OffScreenGuard
import com.example.shiina.core.learn.knowledge.ScriptManifest
import com.example.shiina.core.learn.knowledge.ScriptState
import com.example.shiina.core.learn.knowledge.BundledScripts
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.workspace.SandboxPaths

/**
 * Linux sandbox: commands, skill scripts, workspace files. Tools are offered when the device supports it (calls wait while the runtime prepares);
 * not screen operations: no lock-screen gate and no screen guard; [SandboxGuard] governs them separately.
 */
internal class SandboxCapability(
    private val port: SandboxPort?,
    /** This task's workspace (conversation id or `p:<projectId>`). */
    private val workspace: () -> String,
    /** Branch-gate resolver (cross-workspace consent + branch wires); null = own workspace only. */
    private val gate: WorkspaceGate? = null,
    /** Sibling workspace labels for the prompt discovery line (wire + title). */
    private val siblings: () -> List<String> = { emptyList() },
    onCommand: (String) -> Unit,
    onProgress: (String) -> Unit,
    onPreparing: () -> Unit,
    onScript: ((String) -> Unit)?,
    folderAccess: Boolean = false,
    /** Total sandbox-command runtime cap for this task (the tier under Settings > While working); 30 minutes by default. */
    private val budgetMs: Long = SANDBOX_BUDGET_MS,
    folderFileImporter: FolderFileImporter? = null,
    private val folderTools: List<AgentTool> = emptyList(),
) : Capability {
    override val id = SANDBOX

    val runner = port?.let { SandboxTools(it, workspace, gate = gate, onCommand = onCommand, onProgress = onProgress, onPreparing = onPreparing, onScript = onScript, folderAccess = folderAccess, folderFileImporter = folderFileImporter) }

    /** The device supports the sandbox (tools offered, possibly still preparing). */
    fun available(): Boolean = runner?.available() == true

    override val folds = true

    /** Device support is read live (status can change from preparing to ready mid-task), so the registry re-checks sandbox tools on every call instead of freezing the opening catalogue. */
    override val dynamicAvailability: Boolean get() = true

    override fun status(): CapabilityStatus = when (val s = port?.status()) {
        null -> CapabilityStatus.Unavailable("no sandbox")
        is SandboxStatus.Ready -> CapabilityStatus.Available
        is SandboxStatus.NotInstalled -> CapabilityStatus.Degraded("not installed")
        is SandboxStatus.Installing -> CapabilityStatus.Degraded(s.step)
        is SandboxStatus.Unsupported -> CapabilityStatus.Unavailable(s.reason)
        is SandboxStatus.Broken -> CapabilityStatus.Unavailable(s.reason)
    }

    override fun tools(): List<AgentTool> = if (runner?.foldersAvailable == true) SandboxGroup.tools + folderTools else SandboxGroup.tools

    /** This message carries workspace files (an attachment line naming /workspace/ paths): expand the sandbox group at start. */
    override fun preload(task: String): Boolean = available() && "${SandboxPaths.WORKSPACE}/" in task

    /** Withheld while the sandbox group is withheld. */
    override fun sections(env: PromptEnv): List<String> {
        if (!env.isOpen(id) || SandboxGroup.tools.none { it.name in env.offered }) return emptyList()
        val p = port?.takeIf { available() }
        val shared = workspace().startsWith(PROJECT_WORKSPACE_PREFIX)
        return listOf(env.gate(section(p?.status() ?: SandboxStatus.NotInstalled, p?.networkAllowed() == true, sharedWorkspace = shared, siblings = siblings())))
    }

    override val scripts = object : BundledScripts {
        override fun offered() = available()

        override suspend fun ready(): Boolean {
            val p = port ?: return false
            if (p.status() !is SandboxStatus.Ready) return false
            p.prepare()
            return true
        }

        override fun scripts(skillDir: String): List<ScriptState> {
            val network = (port?.status() as? SandboxStatus.Ready)?.network == true
            return port?.scriptManifest(skillDir).orEmpty().map { e ->
                val (run, reason) = ScriptManifest.effectiveRunnable(e, network)
                ScriptState(e.file, run, reason)
            }
        }
    }

    override fun onTaskStart(ctx: ToolContext) {
        ctx[KEY] = this
    }

    /** Task end: stop this task's background commands. */
    override fun onTaskEnd(ctx: ToolContext) {
        runner?.jobs?.stopAll()
    }

    override fun guard(): OffScreenGuard = SandboxGuard(budgetMs)

    companion object {
        val KEY = CapabilityKey<SandboxCapability>(SANDBOX)

        /** Sandbox paragraph: states current networking ([network]: the user's networking setting); adds one line each when the shared project workspace or runtime is not ready. */
        fun section(status: SandboxStatus, network: Boolean, sharedWorkspace: Boolean = false, siblings: List<String> = emptyList()): String = buildString {
            append(Prompts.capability(SANDBOX).replace("{{network}}", if (network) NETWORK_ON else NETWORK_OFF))
            if (sharedWorkspace) append("\n- ").append(SHARED_WORKSPACE)
            if (siblings.isNotEmpty()) {
                append("\n- Other workspaces on this phone (pass one as the `workspace` argument to look inside; working inside needs the user's permission, changes go to a branch for review): ")
                append(siblings.joinToString("; "))
            }
            if (status !is SandboxStatus.Ready) append("\n- ").append(PREPARING)
        }

        private const val PROJECT_WORKSPACE_PREFIX = "p:"

        const val SHARED_WORKSPACE = "This conversation belongs to a project: all conversations in the same project share /workspace, so files created or updated by other conversations in this project may already be present."
        const val PREPARING = "The environment is still being set up in the background. The first tool call waits for it (up to about two minutes); if it is still not ready, the tool says so."

        const val NETWORK_ON = "on. The user allowed the sandbox to use the network; anything you send out leaves the phone, so only fetch what the task needs."
        const val NETWORK_OFF = "off. Commands cannot reach the internet (no pip/npm/apk installs, no downloads). If the task really needs the network, tell the user they can turn on \"Allow scripts to go online\" in Shiina's settings."
    }
}

/** This task's sandbox execution; null without a sandbox. */
internal val ToolContext.sandboxRunner: SandboxTools? get() = this[SandboxCapability.KEY]?.runner

internal fun ToolContext.sandboxAvailable(): Boolean = this[SandboxCapability.KEY]?.available() == true
