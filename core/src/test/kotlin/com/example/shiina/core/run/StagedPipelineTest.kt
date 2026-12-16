package com.example.shiina.core.run

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * P25 — [StagedPipeline] is the single declared staged-pipeline order:
 * every Shiina `Run*Stage` maps to exactly one Shiina stage with a real
 * owner, per-run stages validate in declared order, process-level
 * recovery is never a per-run step, and [StagedPipeline.executePerRun]
 * runs blocks in that order without silently skipping a stage.
 */
class StagedPipelineTest {

    @Test fun declaredPipelineCoversEveryShiinaStageExactlyOnce() {
        assertEquals(
            listOf(
                "RunPrepStages", "RunPhoneStage", "RunToolStage", "RunAgentStage",
                "RunTeardown", "RunAssembly", "RunRecovery", "RunLearning",
            ).sorted(),
            StagedPipeline.stages.map { it.shiinaName }.sorted(),
        )
        assertEquals(RunStage.entries.toList(), StagedPipeline.stages)
        assertTrue(StagedPipeline.stages.all { it.owner.isNotBlank() })
        assertEquals(
            listOf(RunStage.PREP, RunStage.ASSEMBLY, RunStage.PHONE, RunStage.TOOL, RunStage.AGENT, RunStage.LEARNING, RunStage.TEARDOWN),
            StagedPipeline.perRunStages,
        )
        assertEquals(listOf(RunStage.RECOVERY), StagedPipeline.stages.filter { !it.perRun })
    }

    @Test fun declaredOrderValidatesClean() {
        assertEquals(emptyList<String>(), StagedPipeline.validate(StagedPipeline.stages))
    }

    @Test fun validationReportsMissingDuplicateAndMisorderedStages() {
        val missing = StagedPipeline.validate(StagedPipeline.stages - RunStage.TOOL)
        assertTrue(missing.any { it.contains("missing stage TOOL") })

        val duplicate = StagedPipeline.validate(StagedPipeline.stages + RunStage.AGENT)
        assertTrue(duplicate.any { it.contains("duplicate stage AGENT") })

        val swapped = StagedPipeline.stages.toMutableList().also {
            val prep = it.indexOf(RunStage.PREP)
            val agent = it.indexOf(RunStage.AGENT)
            it[prep] = RunStage.AGENT
            it[agent] = RunStage.PREP
        }
        assertTrue(StagedPipeline.validate(swapped).any { it.contains("per-run stages out of order") })
    }

    @Test fun validationRejectsRecoveryInterleavedBetweenPerRunStages() {
        val interleaved = StagedPipeline.perRunStages.toMutableList()
            .apply { add(2, RunStage.RECOVERY) }
        assertTrue(
            StagedPipeline.validate(interleaved).any {
                it.contains("process-level stage RECOVERY")
            }
        )
    }

    @Test fun executePerRunThreadsContextInDeclaredOrder() = runBlocking {
        val visited = mutableListOf<RunStage>()
        val blocks: Map<RunStage, suspend (List<RunStage>) -> List<RunStage>> =
            StagedPipeline.perRunStages.associateWith { stage ->
                { ctx -> visited += stage; ctx + stage }
            }
        // Map iteration order must not matter: feed blocks reversed.
        val result = StagedPipeline.executePerRun(emptyList(), blocks.toList().reversed().toMap())
        assertEquals(StagedPipeline.perRunStages, visited)
        assertEquals(StagedPipeline.perRunStages, result)
    }

    @Test fun executePerRunRefusesMissingStageInsteadOfSkippingIt() = runBlocking {
        val blocks: Map<RunStage, suspend (Unit) -> Unit> = StagedPipeline.perRunStages
            .filter { it != RunStage.LEARNING }
            .associateWith { _ -> { ctx -> ctx } }
        try {
            StagedPipeline.executePerRun(Unit, blocks)
            fail("missing LEARNING block must be refused, not skipped")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("LEARNING"))
        }
        Unit
    }

    @Test fun executePerRunRejectsProcessLevelRecoveryBlock() = runBlocking {
        val blocks: Map<RunStage, suspend (Unit) -> Unit> = buildMap {
            StagedPipeline.perRunStages.forEach { stage -> put(stage) { _: Unit -> } }
            put(RunStage.RECOVERY) { _: Unit -> }
        }
        try {
            StagedPipeline.executePerRun(Unit, blocks)
            fail("RECOVERY is process-level and must not run as a per-run block")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("RECOVERY"))
        }
        Unit
    }

    @Test fun executePerRunAbortsRemainingStagesWhenABlockThrows() = runBlocking {
        val visited = mutableListOf<RunStage>()
        val blocks: Map<RunStage, suspend (Unit) -> Unit> =
            StagedPipeline.perRunStages.associateWith { stage ->
                { ctx ->
                    visited += stage
                    if (stage == RunStage.AGENT) throw IllegalStateException("agent failed")
                    ctx
                }
            }
        try {
            StagedPipeline.executePerRun(Unit, blocks)
            fail("stage failure must propagate")
        } catch (e: IllegalStateException) {
            assertEquals("agent failed", e.message)
        }
        // Stages after AGENT (LEARNING, TEARDOWN) did not run: the host's
        // catch/finally teardown paths remain the failure-path owners.
        assertEquals(
            listOf(RunStage.PREP, RunStage.ASSEMBLY, RunStage.PHONE, RunStage.TOOL, RunStage.AGENT),
            visited,
        )
        Unit
    }
}
