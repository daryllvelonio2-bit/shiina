package com.example.shiina.core.run

/**
 * P25 — the single authoritative declaration of Shiina's staged run
 * pipeline: stage order, the Shiina stage name each Shiina stage replaces,
 * and the file(s) that actually execute it today.
 *
 * No separate `Run*Stage` classes are ported (honest class-parity gap,
 * see docs/shiina-parity-todo.md P25): execution stays where it already
 * lives — the host `ChatLoopRunner` (prep reads, tool assembly, terminal
 * learning/teardown) and core `AgentLoop` (`AgentLoopPrep` /
 * `AgentLoopFinish` / `AgentLoopBatch`, with `RunAssembler` supplying the
 * tools). This object exists so those two executors cannot drift into
 * two different pipelines: a candidate ordering is checked by [validate],
 * and hosts that stage their own per-run blocks can run them through
 * [executePerRun], which refuses missing stages and process-level stages
 * instead of silently skipping or inventing them.
 *
 * Order notes (supply/dependency order, verified against the executors):
 * - [RunStage.PREP] runs first: host prep reads in `ChatLoopRunner.start`,
 *   then `AgentLoop.prepareOpening`/`prepareHistory` inside the loop.
 * - [RunStage.ASSEMBLY] opens the run's capabilities for its `RunSpec`
 *   second; [RunStage.PHONE] is the phone capability opened there plus
 *   the `AgentLoop` gate (phone seat) exercised before the first gated
 *   write. Neither is a separate pass in Shiina.
 * - [RunStage.TOOL] and [RunStage.AGENT] are interleaved inside the loop,
 *   not sequential passes: single tools run through `ActionExecutor`,
 *   `do_steps` batches through `AgentLoopBatch.batch`, answers/closeout
 *   through `AgentLoopFinish.conclude`/`finalTurn`.
 * - [RunStage.LEARNING] runs at the terminal state, before
 *   [RunStage.TEARDOWN] persists/releases/notifies and before the host's
 *   `onFinished` fires (memory extraction, skill outcomes, task-memory
 *   summary in `ChatLoopRunner`). Route recording sits in teardown
 *   (`RunTeardown.saveRoute` in the host's own terminology).
 * - [RunStage.RECOVERY] is process-level, not per-run: `RunRecovery` is
 *   driven by the host's task service on create/destroy, never as one
 *   step of a live run (`perRun = false`; [executePerRun] rejects it).
 */
enum class RunStage(
    /** Shiina's stage class name this Shiina stage replaces. */
    val shiinaName: String,
    /** The Shiina file(s) that execute this stage today. */
    val owner: String,
    /** True when the stage runs once per run; false for process-level stages. */
    val perRun: Boolean,
) {
    PREP(
        shiinaName = "RunPrepStages",
        owner = "app chat/ChatLoopRunner.start prep reads + core/agent/AgentLoopPrep.kt (prepareOpening/prepareHistory)",
        perRun = true,
    ),
    ASSEMBLY(
        shiinaName = "RunAssembly",
        owner = "core/assembly/TaskTools.kt toolDispatcher -> RunAssembler.assemble(RunSpec)",
        perRun = true,
    ),
    PHONE(
        shiinaName = "RunPhoneStage",
        owner = "phone capability opened by assembly (app PhoneScreenPort) + core AgentLoop gate (phone seat, host-supplied)",
        perRun = true,
    ),
    TOOL(
        shiinaName = "RunToolStage",
        owner = "core/agent/AgentLoop.kt handleTool via ActionExecutor + core/agent/AgentLoopBatch.kt batch (BatchRunner)",
        perRun = true,
    ),
    AGENT(
        shiinaName = "RunAgentStage",
        owner = "core/agent/AgentLoop.kt loop/LoopSession + core/agent/AgentLoopFinish.kt (conclude/finalTurn)",
        perRun = true,
    ),
    LEARNING(
        shiinaName = "RunLearning",
        owner = "app chat/ChatLoopRunner.kt learnAftermath + terminal skill-outcome/task-memory block",
        perRun = true,
    ),
    TEARDOWN(
        shiinaName = "RunTeardown",
        owner = "app chat/ChatLoopRunner.kt terminal persist/release (incl. RouteRecorder.saveRoute) + core AgentLoop.runInternal finally + app task/TaskService onRunFinished marks/delivery",
        perRun = true,
    ),
    RECOVERY(
        shiinaName = "RunRecovery",
        owner = "core/run/RunRecovery.kt driven by app task/TaskService onCreate/onDestroy",
        perRun = false,
    ),
}

/** The one declared staged pipeline (see [RunStage] for order notes). */
object StagedPipeline {

    /** Every stage, in declared order (per-run stages first, process-level last). */
    val stages: List<RunStage> = RunStage.entries.toList()

    /** The stages that run once per run, in declared order. */
    val perRunStages: List<RunStage> = stages.filter { it.perRun }

    /**
     * Checks [candidate] against this declaration: every stage present
     * exactly once, per-run stages in declared relative order, and
     * process-level stages not interleaved between per-run stages.
     * Returns human-readable errors; empty means the ordering matches.
     */
    fun validate(candidate: List<RunStage>): List<String> {
        val errors = mutableListOf<String>()
        val seen = mutableSetOf<RunStage>()
        for (stage in candidate) {
            if (!seen.add(stage)) errors += "duplicate stage ${stage.name} (${stage.shiinaName})"
        }
        for (stage in stages) {
            if (stage !in seen) errors += "missing stage ${stage.name} (${stage.shiinaName})"
        }
        val expectedPerRun = perRunStages.filter { it in seen }
        val actualPerRun = candidate.filter { it.perRun }.distinct()
        if (actualPerRun != expectedPerRun) {
            errors += "per-run stages out of order: expected ${expectedPerRun.map { it.name }}, got ${actualPerRun.map { it.name }}"
        }
        val lastPerRun = candidate.indexOfLast { it.perRun }
        if (lastPerRun >= 0) {
            candidate.forEachIndexed { index, stage ->
                if (!stage.perRun && index < lastPerRun) {
                    errors += "process-level stage ${stage.name} (${stage.shiinaName}) must not be interleaved between per-run stages"
                }
            }
        }
        return errors
    }

    /**
     * Runs the per-run [blocks] in declared order, threading [context]
     * through each. Every per-run stage must supply a block — a missing
     * stage is an error, never a silent skip — and process-level stages
     * (currently [RunStage.RECOVERY]) are rejected: they are driven by
     * the host lifecycle, not by a live run. A block that throws aborts
     * the remaining stages and propagates; hosts that need teardown on
     * the failure path keep their own try/catch/finally (as
     * `ChatLoopRunner` does today) until they adopt this executor.
     */
    suspend fun <C> executePerRun(
        context: C,
        blocks: Map<RunStage, suspend (C) -> C>,
    ): C {
        val processLevel = blocks.keys.filter { !it.perRun }
        require(processLevel.isEmpty()) {
            "process-level stages are not per-run blocks: ${processLevel.map { it.name }}"
        }
        val missing = perRunStages.filter { it !in blocks }
        require(missing.isEmpty()) {
            "missing per-run stage blocks: ${missing.map { it.name }}"
        }
        var current = context
        for (stage in perRunStages) {
            current = blocks.getValue(stage)(current)
        }
        return current
    }
}
