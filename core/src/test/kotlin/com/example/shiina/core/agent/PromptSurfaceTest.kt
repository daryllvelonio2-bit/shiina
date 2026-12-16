package com.example.shiina.core.agent

import com.example.shiina.core.model.TokenEstimate
import com.example.shiina.core.cap.root.RootPort
import com.example.shiina.core.cap.root.RootRun
import com.example.shiina.core.learn.knowledge.GuideCatalog
import com.example.shiina.core.learn.memory.MemoryItem
import com.example.shiina.core.learn.memory.MemoryPersistence
import com.example.shiina.core.learn.memory.MemoryStore
import com.example.shiina.core.learn.memory.UserUtterances
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.cap.sandbox.FakeSandbox
import com.example.shiina.core.cap.sandbox.SandboxStatus
import com.example.shiina.core.testing.PromptSurface
import com.example.shiina.core.tool.FakeScreen
import com.example.shiina.core.tool.ToolDispatcher
import com.example.shiina.core.screen.vision.JvmTestImageOps
import com.example.shiina.core.screen.vision.VisionService
import com.example.shiina.core.screen.vision.says
import com.example.shiina.core.cap.web.FakeWebPort
import kotlinx.coroutines.runBlocking
import org.junit.Test
import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.learn.knowledge.KnowledgeStore

/**
 * The whole prompt surface the model can see: the full system prompt for each capability combination, every tool definition (name, description, parameter schema),
 * and the prompts of the internal roles. The goldens live in core/src/test/resources/prompt-surface/ and must match word for word across refactors.
 * Regenerate: ./gradlew :core:test --tests '*PromptSurface*' -PupdateSnapshots
 */
class PromptSurfaceTest {
    private class Mem : MemoryPersistence {
        override fun load(): List<MemoryItem> = emptyList()
        override fun save(items: List<MemoryItem>) {}
    }

    /** Mini-app capability present but no mini-app exists: at the start only the miniapp_open entry is added. */
    private object NoMiniApps : com.example.shiina.core.miniapp.MiniAppPort {
        override fun list() = emptyList<com.example.shiina.core.miniapp.IndexApp>()
        override fun card(id: String): String? = null
        override fun file(id: String, path: String): String? = null
        override fun query(id: String, action: String?, sql: String?, params: kotlinx.serialization.json.JsonObject, forModel: Boolean) =
            com.example.shiina.core.miniapp.ActionResult.Rejected("no_app", id)
        override suspend fun run(id: String, action: String, params: kotlinx.serialization.json.JsonObject, source: String, allowAsk: Boolean, page: com.example.shiina.core.miniapp.PageCaller?) =
            com.example.shiina.core.miniapp.ActionResult.Rejected("no_app", id)
        override fun undo(id: String, batch: Long, source: String) = com.example.shiina.core.miniapp.ActionResult.Rejected("no_app", id)
        override fun batchOf(id: String, table: String, row: Long): Long? = null
        override suspend fun save(req: com.example.shiina.core.miniapp.SaveRequest) = com.example.shiina.core.miniapp.SaveOutcome.Invalid(listOf("not here"))
        override fun boundTo(conversationId: String): String? = null
        override fun signals(id: String, signals: Set<String>) {}
    }

    private class Combo(val tools: () -> ToolDispatcher, val flags: SpeedFlags = SpeedFlags.OFF, val memory: MemoryStore? = null)

    private val bundled = KnowledgeStore(KnowledgeStore.loadBundled())
    private val LAYERS = linkedMapOf("chat" to emptyList(), "phone" to listOf("phone"), "web" to listOf("web"), "all" to listOf("phone", "web", "sandbox"))
    private val combos: Map<String, Combo> = linkedMapOf(
        "phone" to Combo({ toolDispatcher(FakeScreen()) }),
        "phone-inline-batch" to Combo({ toolDispatcher(FakeScreen(), inlineScreen = true) }, SpeedFlags(inlineScreen = true, batchSteps = true)),
        "phone-web" to Combo({ toolDispatcher(FakeScreen(), web = FakeWebPort()) }),
        "phone-sandbox-offline" to Combo({ toolDispatcher(FakeScreen(), sandbox = FakeSandbox(), workspace = { "w" }) }),
        "phone-web-sandbox-online" to Combo({
            toolDispatcher(FakeScreen(), web = FakeWebPort(), sandbox = FakeSandbox(SandboxStatus.Ready(network = true)), workspace = { "w" })
        }),
        "phone-sandbox-preparing" to Combo({ toolDispatcher(FakeScreen(), sandbox = FakeSandbox(SandboxStatus.NotInstalled), workspace = { "w" }) }),
        // on a rooted phone the user turned on root commands
        "phone-root" to Combo({ toolDispatcher(FakeScreen(), root = object : RootPort {
            override suspend fun run(command: String, timeoutMs: Long): RootRun = RootRun.Unavailable
        }) }),
        "everything" to MemoryStore(Mem(), clock = { 1L }, ids = { "m" }).let { mem ->
            Combo({
                toolDispatcher(
                    FakeScreen(), visionEnabled = true, skills = GuideCatalog.loadBundled(), vision = VisionService(says(), JvmTestImageOps),
                    web = FakeWebPort(), inlineScreen = true, deepLinks = true,
                    memory = mem, utterances = UserUtterances(), sandbox = FakeSandbox(SandboxStatus.Ready(network = false)), workspace = { "w" },
                    personalSkills = com.example.shiina.core.learn.skills.InMemoryPersonalSkills(),
                    // subtasks and the records of earlier turns: history_read only exists once a previous turn was recorded
                    runSpec = com.example.shiina.core.run.RunSpec(com.example.shiina.core.run.RunId("t"), "t", "thread",
                        priorTurns = listOf(Turn("before", "ok", "succeeded", runId = "r1"))),
                    childHost = com.example.shiina.core.run.ChildRunHost { spec, _ ->
                        com.example.shiina.core.run.ChildResult(spec.id, com.example.shiina.core.run.ChildPhase.Completed, "") },
                    runRecords = NoRecords,
                    miniapps = NoMiniApps,
                )
            }, SpeedFlags(inlineScreen = true, batchSteps = true, deepLinks = true), mem)
        },
    )

    /** With [open] the three groups were used in the previous turn: at the start they are all expanded (as provided by this task); otherwise they are all collapsed, leaving only the entries. */
    private fun offered(c: Combo, open: Boolean = true): FakeRequestCapture = runBlocking {
        val m = FakeRequestCapture()
        AgentLoop(m, c.tools(), SystemPrompt.identity(), flags = c.flags, memory = c.memory)
            .run("t", if (open) listOf(Turn("before", "ok", "succeeded", groups = listOf("phone", "web", "sandbox"))) else emptyList())
        m
    }

    /** The system prompt of each combination with every group expanded (for the collapsed wording see layeredSurfaces). */
    @Test fun systemPromptPerCombination() {
        for ((name, c) in combos) {
            val m = offered(c)
            PromptSurface.check("system/$name", PromptSurface.system(m.system!!, m.tools))
        }
    }

    @Test fun toolDefinitions() {
        // a tool of the same name may have several definitions depending on how many screens this task has (one more surface parameter), and an entry tool has a short description while collapsed: list them all
        val all = combos.values.flatMap { offered(it).tools + offered(it, open = false).tools }
            .distinctBy { it.name + it.description + it.parametersJsonSchema }.sortedBy { it.name }
        PromptSurface.check("tools", PromptSurface.tools(all))
    }

    /**
     * The whole first request in each case after layering (system prompt + the full text of every tool definition), with the everything combination and no confirmation tools on the product path:
     * chat talks only (all collapsed), phone / web the group used in the previous turn (expanded at the start), all all three expanded. Sizes are written separately to layers/sizes.
     */
    @Test fun layeredSurfaces() {
        val c = combos.getValue("everything")
        val sizes = StringBuilder()
        for ((name, groups) in LAYERS) {
            val m = FakeRequestCapture()
            val prior = if (groups.isEmpty()) emptyList() else listOf(Turn("before", "ok", "succeeded", groups = groups))
            runBlocking { AgentLoop(m, c.tools(), SystemPrompt.identity(), flags = c.flags, memory = c.memory, confirmations = null).run("t", prior) }
            PromptSurface.check("layers/$name", PromptSurface.layer(m.system!!, m.tools))
            val system = m.system!!.toByteArray().size
            val tools = m.tools.sumOf { (it.name + it.description + it.parametersJsonSchema).toByteArray().size }
            val tokens = TokenEstimate.of(listOf(com.example.shiina.core.model.Message(com.example.shiina.core.model.Role.User,
                listOf(Part.Text(m.system!! + m.tools.joinToString("") { it.name + it.description + it.parametersJsonSchema })), com.example.shiina.core.model.Author.Shiina)))
            sizes.appendLine("$name: system $system bytes, ${m.tools.size} tools $tools bytes, total ${system + tools} bytes, ~$tokens tokens")
        }
        print(sizes)
        PromptSurface.check("layers/sizes", sizes.toString())
    }

    @Test fun rolePrompts() {
        PromptSurface.check("roles", PromptSurface.roles())
    }

    /** The persona layer: the full text of the fixed head and tail plus the body, so a change can be seen directly when reviewing. With no persona the other goldens are unaffected. */
    @Test fun personaLayer() {
        PromptSurface.check("persona/layer", com.example.shiina.core.prompt.PersonaPrompt.layer("Test persona", "lead with the conclusion, then expand; use few exclamation marks")!!)
    }

    /** The sections the model sees more of, or differently, after the assistant is renamed: the identity section, the note that "Shiina is the app's name", and the persona layer's fixed head. */
    @Test fun personaRenamed() {
        val identity = SystemPrompt.identity("Kaguya").substringBefore("\n\nPrinciples:")
        val layer = com.example.shiina.core.prompt.PersonaPrompt.layer("Test persona", "lead with the conclusion.", assistant = "Kaguya")!!.substringBefore("\n\nWhat the persona may change")
        PromptSurface.check("persona/renamed", identity + "\n\n---\n\n" + layer)
    }

    /** The persona layer with options: fixed head and tail + the option sentences + what the user wrote. */
    @Test fun personaLayerWithOptions() {
        val style = com.example.shiina.core.prompt.PersonaStyle(
            base = com.example.shiina.core.prompt.PersonaStyle.Base.Crisp,
            emoji = com.example.shiina.core.prompt.PersonaStyle.Level.Less,
            length = com.example.shiina.core.prompt.PersonaStyle.Level.Less,
            progress = com.example.shiina.core.prompt.PersonaStyle.Level.Less,
        )
        PromptSurface.check("persona/layer-options", com.example.shiina.core.prompt.PersonaPrompt.layer("Test persona", "lead with the conclusion, then expand; use few exclamation marks", style)!!)
    }

    @Test fun feedbackFromTools() {
        PromptSurface.check("feedback-tools", runBlocking { PromptSurfaceFeedback.tools() })
    }

    @Test fun feedbackFromLoop() {
        PromptSurface.check("feedback-loop", PromptSurfaceFeedback.loop())
    }

    private object NoRecords : com.example.shiina.core.run.record.RunRecords {
        override suspend fun summary(runId: String): com.example.shiina.core.run.record.RunSummary? = null
        override suspend fun events(runId: String) = emptyList<com.example.shiina.core.run.record.RunEvent>()
    }

    /** Answers only with a finish: records the system prompt and tools of the request that started the run. */
    private class FakeRequestCapture : com.example.shiina.core.model.ChatModel {
        override val capabilities = com.example.shiina.core.model.Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
        var system: String? = null
        var tools: List<com.example.shiina.core.model.ToolSpec> = emptyList()
        override suspend fun complete(system: String, messages: List<com.example.shiina.core.model.Message>, tools: List<com.example.shiina.core.model.ToolSpec>): ModelReply {
            if (this.system == null) { this.system = system; this.tools = tools }
            return com.example.shiina.core.testing.answerReply("ok")
        }
    }
}
