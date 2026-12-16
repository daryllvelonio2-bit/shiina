package com.example.shiina.core.agent

import com.example.shiina.core.model.TokenEstimate
import com.example.shiina.core.learn.knowledge.KnowledgeStore
import com.example.shiina.core.learn.knowledge.GuideCatalog
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.tool.FakeScreen
import com.example.shiina.core.testing.FakeChatModel
import com.example.shiina.core.testing.FakeRequest
import com.example.shiina.core.testing.Screen
import com.example.shiina.core.testing.ScriptedScreen
import com.example.shiina.core.testing.button
import com.example.shiina.core.testing.fakeModel
import com.example.shiina.core.testing.label
import com.example.shiina.core.assembly.toolDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Profiling tool: a fake model drives the real AgentLoop through a typical multi-step phone task and prints, turn by turn, the token
 * structure of the input sent to the model (fixed overhead = system prompt + tool definitions; history = message list; image count).
 * The accounting matches ModelCaller exactly: overhead = TokenEstimate.of(system) + Σ TokenEstimate.of(name+desc+schema),
 * history = TokenEstimate.of(messages).
 * Note: the fake model has no vision, so history holds no screenshot images; a real device also attaches a ~1280px screenshot per screen read (about 983 tokens),
 * estimated separately at the end of the report. How to run: ./gradlew :core:test --tests '*TokenProfileTest' --info
 */
class TokenProfileTest {

    private fun overheadTokens(system: String, tools: List<ToolSpec>): Int =
        TokenEstimate.of(system) + tools.sumOf { TokenEstimate.of(it.name + it.description + it.parametersJsonSchema) }

    private fun historyTokens(req: FakeRequest): Int = TokenEstimate.of(req.messages)

    private fun imageCount(req: FakeRequest): Int =
        req.messages.sumOf { m -> m.parts.count { it is Part.Image } }

    @Test fun profileTypicalPhoneTask() = runTest {
        // A common "check the WLAN connection status" task: read screen → tap → read screen → tap → read screen → answer (3 screen reads).
        val screen = ScriptedScreen(listOf(
            Screen(SETTINGS, listOf(label("@e1", "Settings", 80), button("@e2", "WLAN", 300), button("@e3", "Bluetooth", 400))),
            Screen(SETTINGS, listOf(label("@e1", "WLAN", 80), label("@e2", "On", 200), label("@e3", "home-5G", 320), label("@e4", "Connected", 360))),
            Screen(SETTINGS, listOf(label("@e1", "home-5G", 80), label("@e2", "Connected", 200), label("@e3", "Strong signal", 300))),
        ))
        val main = fakeModel("main") {
            reply { thinking("look at the settings home screen first"); text("looking at the settings home screen"); call("phone_observe") }
            call("phone_tap", "ref" to "@e2", "snapshotId" to "s1")
            call("phone_observe")
            call("phone_tap", "ref" to "@e3", "snapshotId" to "s2")
            call("phone_observe")
            answer("The phone is connected to home-5G, connected, strong signal.")
        }
        val catalog by lazy { GuideCatalog.loadBundled() }
        val bundled by lazy { KnowledgeStore(KnowledgeStore.loadBundled()) }
        val loop = AgentLoop(
            main, toolDispatcher(screen, skills = catalog), SystemPrompt.identity(), maxSteps = 20,
            knowledge = bundled, skills = catalog,
        )
        val end = loop.run("see which WLAN the phone is on")
        assertTrue("$end", end is TaskState.Succeeded)

        val sb = StringBuilder()
        sb.append("=== token profile of a typical task (fake model driven, accounting = ModelCaller) ===\n")
        sb.append("task: see which WLAN the phone is on; ${main.requests.size} turns in all\n\n")
        sb.append("%-3s %8s %8s %8s %5s %8s\n".format("turn", "system", "tools", "history", "images", "total"))
        var totalInput = 0
        var totalSystem = 0
        var totalTools = 0
        var totalHistory = 0
        main.requests.forEachIndexed { i, req ->
            val sys = TokenEstimate.of(req.system)
            val tools = overheadTokens(req.system, req.tools) - sys
            val hist = historyTokens(req)
            val img = imageCount(req)
            val total = sys + tools + hist
            totalInput += total; totalSystem += sys; totalTools += tools; totalHistory += hist
            sb.append("%-3d %8d %8d %8d %5d %8d\n".format(i + 1, sys, tools, hist, img, total))
        }
        sb.append("\ntotal input tokens: $totalInput (system $totalSystem + tools $totalTools + history $totalHistory)\n")
        sb.append("fixed overhead (system+tools resent every turn): ${totalSystem + totalTools}, ${"%.1f".format((totalSystem + totalTools) * 100.0 / totalInput)}%%\n")

        // Real device images: every phone_observe attaches a screenshot, ModelImage scaled to 1280 on the long edge at JPEG 80, about 983 tokens each.
        val observesReal = main.requests.count { "phone_observe" in it.toolNames }
        val imageEstimate = observesReal * 983
        sb.append("real device screen reads: $observesReal ≈ images $imageEstimate tokens (estimate, not in the history column above)\n")
        sb.append("real device total (images included): ${totalInput + imageEstimate}\n")

        println(sb)
    }

    @Test fun toolCostAudit() {
        // The fully opened tool set of a phone-only task (same accounting as simplePhoneTask) = what is sent to the model from the second turn on.
        val dispatcher = toolDispatcher(FakeScreen())
        val specs = dispatcher.offeredNow(all = true)
        data class Row(val name: String, val nameT: Int, val descT: Int, val schemaT: Int, val total: Int)
        val rows = specs.map { s ->
            val nameT = TokenEstimate.of(s.name)
            val descT = TokenEstimate.of(s.description)
            val schemaT = TokenEstimate.of(s.parametersJsonSchema)
            Row(s.name, nameT, descT, schemaT, nameT + descT + schemaT)
        }.sortedByDescending { it.total }
        val total = rows.sumOf { it.total }
        val nameSum = rows.sumOf { it.nameT }
        val descSum = rows.sumOf { it.descT }
        val schemaSum = rows.sumOf { it.schemaT }

        val sb = StringBuilder()
        sb.append("=== tool definition cost audit (phone task fully opened, ${rows.size} tools) ===\n")
        sb.append("total ${total} tokens = names $nameSum + descriptions $descSum + schema $schemaSum\n\n")
        sb.append("the 15 fattest:\n")
        sb.append("%-24s %6s %6s %6s %6s\n".format("tool", "name", "description", "schema", "total"))
        rows.take(15).forEach { sb.append("%-24s %6d %6d %6d %6d\n".format(it.name, it.nameT, it.descT, it.schemaT, it.total)) }

        // Repetition cost of the reason field: every tool without ownReason carries a ~24-token note.
        val reasonTokens = TokenEstimate.of(com.example.shiina.core.tool.REASON_NOTE)
        val withReason = specs.count { "\"reason\"" in it.parametersJsonSchema }
        sb.append("\nreason note repeated in every tool: ${reasonTokens} tokens × $withReason tools ≈ ${reasonTokens * withReason} tokens/turn\n")
        println(sb)
    }

    private companion object { const val SETTINGS = "com.android.settings" }
}