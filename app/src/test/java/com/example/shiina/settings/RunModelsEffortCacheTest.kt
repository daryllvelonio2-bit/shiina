package com.example.shiina.settings

import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.ToolSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMP-159: RunModels.fromSnapshot keys its build cache by reasoning effort too.
 * Polish (P4 residuals): the snapshot decision setting is carried through
 * to RunModels.decision when the runner builds it; a null decision stays null. */
class RunModelsEffortCacheTest {

    private class FakeModel(override val name: String) : ChatModel {
        override val capabilities = Capabilities(toolCalls = true, contextTokens = 64_000, reasoning = false)
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
            error("not called")
    }

    private fun pick(effort: String?) = RolePick(
        provider = StoredProvider(name = "p", baseUrl = "https://x", apiKey = "k", models = listOf("m")),
        model = "m",
        reasoningEffort = effort,
    )

    @Test fun sameModelDifferentEffortBuildsTwice() {
        var builds = 0
        val snapshot = TaskModelSnapshot(main = pick("low"), vision = null, light = pick("high"))
        val run = RunModels.fromSnapshot(snapshot, buildModel = { pick ->
            builds++
            FakeModel(pick.model)
        })
        assertEquals(2, builds)
        assertTrue(run != null)
        assertTrue(run!!.main !== run.light)
    }

    @Test fun sameModelSameEffortReusesOneBuild() {
        var builds = 0
        val snapshot = TaskModelSnapshot(main = pick("low"), vision = null, light = pick("low"))
        val run = RunModels.fromSnapshot(snapshot, buildModel = { pick ->
            builds++
            FakeModel(pick.model)
        })
        assertEquals(1, builds)
        assertTrue(run!!.main === run.light)
    }

    @Test fun decisionIsCarriedThroughWhenSupplied() {
        val decision = com.example.shiina.core.model.decision.DecisionModel { _, _, _, _ ->
            com.example.shiina.core.model.decision.DecisionChoice("a", 1.0)
        }
        val snapshot = TaskModelSnapshot(main = pick("low"), vision = null, light = null)
        val run = RunModels.fromSnapshot(snapshot, decision = decision, buildModel = { FakeModel(it.model) })
        assertSame(decision, run!!.decision)
    }

    @Test fun decisionStaysNullWhenNoneSupplied() {
        val snapshot = TaskModelSnapshot(main = pick("low"), vision = null, light = null)
        val run = RunModels.fromSnapshot(snapshot, buildModel = { FakeModel(it.model) })
        assertNull(run!!.decision)
    }
}
