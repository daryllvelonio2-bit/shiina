package com.example.shiina.core.agent

import com.example.shiina.core.model.TokenEstimate
import com.example.shiina.core.learn.knowledge.GuideCatalog
import com.example.shiina.core.learn.knowledge.KnowledgeStore
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.testing.FakeRequest
import com.example.shiina.core.testing.Screen
import com.example.shiina.core.testing.ScriptedScreen
import com.example.shiina.core.testing.button
import com.example.shiina.core.testing.fakeModel
import com.example.shiina.core.testing.label
import com.example.shiina.core.assembly.toolDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * Cost breakdown: run the real AgentLoop to get the exact token structure of every turn, then apply a caching model to estimate where the "money" goes.
 * Accounting: overhead = system prompt + tool definitions (resent every turn, cacheable); history = message text (cacheable);
 * image = one ~1280px JPEG per screen look (983 tokens). The fake model has no vision, so frames are estimated at 983 each, landing in the turn where the observation result enters.
 * Caching model (Anthropic style): prefix hit x0.1, new write x1.25.
 * Run: ./gradlew :core:test --tests '*CostBreakdownTest' --info
 */
class CostBreakdownTest {

    private fun overheadTokens(system: String, tools: List<ToolSpec>): Int =
        TokenEstimate.of(system) + tools.sumOf { TokenEstimate.of(it.name + it.description + it.parametersJsonSchema) }

    private fun historyTokens(req: FakeRequest): Int = TokenEstimate.of(req.messages)

    /** A "look at the screen -> tap -> look at the screen ..." phone task: `cycles` taps, `cycles+1` screen looks, `2+2*cycles` turns. */
    private suspend fun phoneScenario(name: String, cycles: Int): List<FakeRequest> {
        val screens = (0..cycles).map { i ->
            Screen("com.android.settings", listOf(
                label("@e1", "title of page ${i + 1}", 120),
                button("@e2", "next page button $i", 420),
                label("@e3", "some explanatory text on this page ${i}", 280),
            ))
        }
        val main = fakeModel(name) {
            reply { thinking("first look at the current screen"); text("look at the current screen"); call("phone_observe") }
            repeat(cycles) { i ->
                call("phone_tap", "ref" to "@e2", "snapshotId" to "s${i + 1}")
                call("phone_observe")
            }
            answer("Done, looked at ${cycles + 1} pages in total.")
        }
        val catalog by lazy { GuideCatalog.loadBundled() }
        val bundled by lazy { KnowledgeStore(KnowledgeStore.loadBundled()) }
        val loop = AgentLoop(
            main, toolDispatcher(ScriptedScreen(screens), skills = catalog), SystemPrompt.identity(),
            maxSteps = 300, knowledge = bundled, skills = catalog,
        )
        loop.run("finish this multi-step phone task")
        return main.requests
    }

    @Test fun costAcrossScenarios() = runTest {
        val imgPerObserve = 983
        val scenarios = listOf(
            "simple (3 screen looks)" to 2,
            "medium (8 screen looks)" to 7,
            "long task (16 screen looks)" to 15,
        )

        val sb = StringBuilder()
        sb.append("=== Cost breakdown (token structure of the real AgentLoop + estimated caching cost) ===\n\n")
        sb.append("Caching model: Anthropic style — prefix hit x0.1, new write x1.25; an image is new content (x1.25 the first time, x0.1 when re-read with history).\n\n")

        for ((name, cycles) in scenarios) {
            val requests = phoneScenario(name, cycles)
            val turns = requests.size
            val observes = cycles + 1

            var prevOverhead = 0
            var prevHistory = 0
            var totalOverhead = 0
            var totalHistory = 0
            var cachedCost = 0.0
            var writtenCost = 0.0

            requests.forEachIndexed { i, req ->
                val overhead = overheadTokens(req.system, req.tools)
                val hist = historyTokens(req)
                val newImg = if (i % 2 == 1) imgPerObserve else 0 // the observation frame enters history on the next turn
                totalOverhead += overhead
                totalHistory += hist
                val overheadChanged = overhead != prevOverhead
                val cached = (if (overheadChanged) 0 else overhead) + prevHistory + (i / 2) * imgPerObserve
                val written = (if (overheadChanged) overhead else 0) + (hist - prevHistory).coerceAtLeast(0) + newImg
                cachedCost += 0.1 * cached
                writtenCost += 1.25 * written
                prevOverhead = overhead
                prevHistory = hist
            }
            val imageTokens = observes * imgPerObserve
            val totalTokens = totalOverhead + totalHistory + imageTokens
            val estCost = cachedCost + writtenCost

            sb.append("■ $name  —  $turns turns / $observes screen looks\n")
            sb.append("   token composition: fixed overhead (system+tools) %8d  (%.0f%%)\n".format(totalOverhead, totalOverhead * 100.0 / totalTokens))
            sb.append("                      history text                %8d  (%.0f%%)\n".format(totalHistory, totalHistory * 100.0 / totalTokens))
            sb.append("                      images                      %8d  (%.0f%%)\n".format(imageTokens, imageTokens * 100.0 / totalTokens))
            sb.append("                      total                       %8d tokens\n".format(totalTokens))
            sb.append("   estimated cost (after caching): ~%.0f price units  (no cache %.0f, cache saves %.0f%%)\n".format(
                estCost, totalTokens * 1.0, (1 - estCost / totalTokens) * 100))
            sb.append("   of which: cache reads ~%.0f (%.0f%%), new writes ~%.0f (%.0f%%)\n\n".format(
                cachedCost, cachedCost * 100.0 / estCost, writtenCost, writtenCost * 100.0 / estCost))
        }
        println(sb)
    }
}
