package com.example.shiina.core.general

import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.run.ChildPhase
import com.example.shiina.core.run.RunId
import com.example.shiina.core.run.RunOrigin
import com.example.shiina.core.run.RunProvenance
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.screen.observation.ObsKind
import com.example.shiina.core.screen.observation.Observation
import com.example.shiina.core.screen.observation.Trust
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.ArgError
import com.example.shiina.core.tool.Args
import com.example.shiina.core.tool.Risk
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.ToolDef
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.tool.str
import com.example.shiina.core.miniapp.MINIAPP
import com.example.shiina.core.run.record.Redactor
import com.example.shiina.core.screen.observation.Untrusted
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

/**
 * Persistent workers, from the working task's side (docs/design-worker-sessions.md):
 *
 * - [SendWorker] hands a job to a named worker the user keeps. The worker
 *   remembers every earlier job. Permission comes first unless the worker
 *   is on "allow until I turn it off": the user picks one of three choices —
 *   "Allow this time", "Allow until I turn it off", or "Use temporary
 *   agent" — and nobody answering counts as no answer (nothing is sent).
 *   The temporary agent is a one-off child run (the [SpawnAgent] path):
 *   it does the job once, keeps no transcript, and is the default route
 *   unless the user said to use the named worker.
 * - [CreateWorker] creates a worker (name + description: when to use it).
 *   Creation is confirmed with the user in-tool (name + description shown,
 *   short fuse) before anything is recorded; the create-worker skill
 *   clarifies name/description with the user first, this is the backstop.
 *
 * Worker confirmation asks use a short capped wait ([WORKER_CONFIRM_TIMEOUT_MS])
 * instead of the generic 15-minute input timeout, so an unanswered worker
 * ask fails fast (nothing sent/created) rather than parking the loop.
 */
internal object SendWorker : AgentTool {
    override val verb = Verb.SendWorker
    override val label = "Send to a worker"
    override val risk = Risk.Write
    override val offScreen = true
    /** A worker job / temporary child runs the full task loop itself. */
    override val boundedInside = true
    override val def = ToolDef("send_to_worker",
        Prompts.tool("send_to_worker"), mapOf(
            "worker" to str("The worker's name, exactly as listed. Use the name, never the id. If unsure which worker fits, leave it out and the user is asked to choose."),
            "job" to str("The job for the worker, in the user's own words where possible. The worker remembers all its earlier jobs, so write follow-ups as continuations."),
        ), listOf("job"))

    override fun available(ctx: ToolContext) = ctx.config.workers != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val workers = ctx.config.workers ?: return failure("workers_unavailable", "Workers are not available in this task.")
        val job = a.str("job", max = 8000)?.trim().orEmpty()
        if (job.isBlank()) throw ArgError("job", "required")
        val asked = a.str("worker")?.trim().orEmpty()
        val all = workers.list()
        val named = when {
            asked.isBlank() -> null
            else -> all.firstOrNull { it.name.equals(asked, ignoreCase = true) }
                ?: all.firstOrNull { it.name.contains(asked, ignoreCase = true) }
        }
        if (asked.isNotBlank() && named == null) {
            return failure("unknown_worker", "No worker named \"$asked\". Workers: ${all.joinToString(", ") { it.name }.ifBlank { "(none yet)" }}.")
        }

        // Permission first, unless this worker is on "allow until I turn it off".
        // No answer (nobody there, timed out) is never consent: nothing is sent.
        // Short fuse: an unanswered worker ask fails fast instead of parking
        // the loop for the generic 15-minute input timeout.
        if (named != null && !named.allowAuto) {
            val ask = ctx.ask ?: return failure("cannot_ask", "Cannot ask the user here; nothing was sent.")
            val prompt = "Send this job to worker \"${named.name}\"?\n$job"
            val answer = ask.awaitAnswer(prompt, WORKER_CHOICES, WORKER_CONFIRM_TIMEOUT_MS)
                ?: return failure("no_answer", "The user did not answer; nothing was sent.")
            when (answer.trim().lowercase()) {
                ALLOW_UNTIL.lowercase() -> workers.setAllow(named.id, true)
                ALLOW_THIS_TIME.lowercase() -> Unit
                USE_TEMPORARY.lowercase() -> return temporary(ctx, job)
                else -> {
                    // IMP-160 fail-closed: only an explicit, unambiguous yes
                    // sends. Anything else — a refusal in any language
                    // (non-English "no" like 不要, 아니요, いいえ included),
                    // an unrecognized free-text reply, or an empty answer —
                    // sends nothing. The old free-text-as-allow default let
                    // a refusal in another language execute the job.
                    val said = answer.trim().lowercase()
                    if (isDecline(said)) {
                        return failure("declined", "The user declined; nothing was sent.")
                    }
                    when {
                        "temporary" in said -> return temporary(ctx, job)
                        "until" in said || "always" in said -> workers.setAllow(named.id, true)
                        else -> return failure("no_answer", "The user did not clearly allow this; nothing was sent.")
                    }
                }
            }
        }

        if (named == null) {
            // No worker named (or none fits): the user chooses, temporary agent included.
            val ask = ctx.ask ?: return failure("cannot_ask", "Cannot ask the user here; nothing was sent.")
            val options = all.map { it.name } + USE_TEMPORARY
            val prompt = if (all.isEmpty()) "No workers exist yet. Create one for repeated jobs like this, or use a temporary agent once?\n$job"
                else "Which worker should get this job?\n$job"
            // Empty registry: offer creation alongside the temporary agent,
            // so a first job can start a persistent worker instead of
            // dead-ending at "none yet". Picking create falls back to the
            // temporary agent if creation cannot be confirmed here.
            val useOptions = if (all.isEmpty()) listOf(CREATE_WORKER, USE_TEMPORARY) else options
            val answer = ask.awaitAnswer(prompt, useOptions, WORKER_CONFIRM_TIMEOUT_MS)
                ?: return failure("no_answer", "The user did not answer; nothing was sent.")
            // IMP-160 fail-closed (same rule as the named-worker ask above):
            // a refusal in any language, or an unclear free-text reply that
            // names neither a worker nor the temporary agent, sends nothing.
            // The old fall-through ran the temporary agent on any unmatched
            // answer, a refusal included.
            if (isDecline(answer.trim().lowercase())) {
                return failure("declined", "The user declined; nothing was sent.")
            }
            val picked = all.firstOrNull { it.name.equals(answer.trim(), ignoreCase = true) }
            if (picked == null) {
                if (answer.trim().equals(USE_TEMPORARY, ignoreCase = true)) return temporary(ctx, job)
                if (answer.trim().equals(CREATE_WORKER, ignoreCase = true)) {
                    return createForJob(ctx, workers, job)
                }
                return failure("no_answer", "The user did not clearly choose a worker; nothing was sent.")
            }
            // Chosen here, at the prompt, so asking again would be noise.
            return sendTo(workers, picked.id, picked.name, job)
        }

        return sendTo(workers, named.id, named.name, job)
    }


    /**
     * IMP-160: refusal detection across languages. English checks stay;
     * the common non-English refusals that previously fell through to
     * "allow this time" are listed explicitly (Chinese, Japanese, Korean,
     * Spanish, French, German). Anything not clearly a yes is handled by
     * the caller as no-answer, so this only needs to catch clear refusals.
     */
    internal fun isDecline(said: String): Boolean {
        if (said.isBlank()) return true
        val t = said.trim()
        return t.startsWith("no") || "don't" in t || "do not" in t || "cancel" in t ||
            t in DECLINES || DECLINES.any { it in t }
    }

    private val DECLINES = setOf(
        "不要", "别发", "不行", "不可以", "拒绝", "取消",
        "いいえ", "だめ", "キャンセル",
        "아니요", "안돼", "취소", "하지마",
        "noenvies", "cancelar", "non", "annuler", "nein", "abbrechen", "keine",
    )

    /**
     * Empty-registry "create one" route: confirm a name/description with
     * the user (free-text answer accepted here — the user just tapped
     * create, so the details are theirs), record the worker, then send
     * the job to it. Any missing piece falls back to the temporary agent
     * so the job still runs.
     */
    private suspend fun createForJob(
        ctx: ToolContext, workers: com.example.shiina.core.run.WorkerPort, job: String,
    ): ToolExecution {
        val ask = ctx.ask ?: return temporary(ctx, job)
        val answer = ask.awaitAnswer(
            "Create a worker for jobs like this? Reply with a name and what it's for, e.g. \"Coder — use when coding\".\n$job",
            null, WORKER_CONFIRM_TIMEOUT_MS,
        )
            ?: return temporary(ctx, job)
        val parts = answer.split("—", "-", ":").map { it.trim() }.filter { it.isNotBlank() }
        val name = parts.getOrNull(0)?.take(200)?.ifBlank { null }
            ?: return failure("no_answer", "No worker name was given; nothing was created or sent.")
        val description = parts.getOrNull(1)?.take(2000)?.ifBlank { null }
            ?: "Use for jobs like: ${job.take(200)}"
        val created = workers.create(name, description)
        return sendTo(workers, created.id, created.name, job)
    }

    private fun sendTo(
        workers: com.example.shiina.core.run.WorkerPort, workerId: String, workerName: String, job: String,
    ): ToolExecution {
        return when (val status = workers.send(workerId, job)) {
            "started" -> ok("worker", workerName, "started", "Job started on worker \"$workerName\". It runs in the background; the user can watch it on the Workers page.")
            "answered" -> ok("worker", workerName, "answered", "The job was waiting for an answer, so this was given as its answer.")
            "steered" -> ok("worker", workerName, "steered", "Sent into the running job on worker \"$workerName\" as a steer.")
            "queued" -> ok("worker", workerName, "queued", "Worker \"$workerName\" is busy; this is queued as its next job and starts when the current one finishes.")
            "no_model" -> failure("no_model", "No model provider is configured, so the job could not start. Nothing was sent.")
            else -> failure(status, "The job was not sent ($status).")
        }
    }

    /** The temporary agent: a one-off child run, no transcript kept (the default route). */
    private suspend fun temporary(ctx: ToolContext, job: String): ToolExecution {
        val parent = ctx.config.runSpec ?: return failure("no_parent", "No parent run; the temporary agent cannot start here.")
        val host = ctx.config.childHost ?: return failure("no_temporary_agent", "Temporary agents are not available in this task; nothing was sent.")
        val child = RunSpec(RunId(UUID.randomUUID().toString()), job, parent.threadId,
            provenance = RunProvenance(RunOrigin.Child, com.example.shiina.core.run.Attendance.Unattended,
                groupChat = parent.provenance.groupChat, ownerParent = parent.provenance.ownerTask),
            capabilities = setOf("phone", "web", "sandbox", MINIAPP),
            parent = parent.id, stepBudget = SpawnAgent.DEFAULT_STEPS)
        val result = host.spawn(child, null)
        val text = result.text.take(SpawnAgent.DEFAULT_RESULT_CHARS)
        return ToolExecution(buildJsonObject {
            put("ok", result.phase == ChildPhase.Completed)
            put("worker", "temporary agent")
            put("status", result.phase.name.lowercase())
            put("childRunId", result.id.value)
            put("result", Untrusted.wrap(text))
            if (result.text.length > text.length) put("truncated", true)
        }, observations = listOf(Observation(ObsKind.Reply, text, source = "temporary-worker", trust = Trust.Untrusted)))
    }

    private fun ok(kind: String, name: String, status: String, message: String) = ToolExecution(buildJsonObject {
        put("ok", true); put(kind, name); put("status", status); put("message", message)
    })

    internal fun failure(code: String, message: String) = ToolExecution(buildJsonObject {
        put("ok", false); put("error", code); put("message", Redactor.text(message))
    })

    const val ALLOW_THIS_TIME = "Allow this time"
    const val ALLOW_UNTIL = "Allow until I turn it off"
    const val USE_TEMPORARY = "Use temporary agent"
    const val CREATE_WORKER = "Create a worker"
    val WORKER_CHOICES = listOf(ALLOW_THIS_TIME, ALLOW_UNTIL, USE_TEMPORARY)

    /** Short fuse for worker confirmation asks: unanswered fails fast (fail-closed) instead of parking the loop. */
    const val WORKER_CONFIRM_TIMEOUT_MS = 2 * 60_000L
}

/** Creates a persistent worker (name + description). Creation is confirmed in-tool (short fuse, fail-closed) before recording; the create-worker skill clarifies both with the user first, this is the backstop. */
internal object CreateWorker : AgentTool {
    override val verb = Verb.CreateWorker
    override val label = "Create a worker"
    override val risk = Risk.Write
    override val offScreen = true
    /** Creation records a persistent worker the user keeps; confirm in-tool before recording. */
    override val boundedInside = true
    override val def = ToolDef("create_worker",
        Prompts.tool("create_worker"), mapOf(
            "name" to str("The worker's name, e.g. \"Shiina app coder\"."),
            "description" to str("When Shiina should use this worker, e.g. \"Use when coding the Shiina Kotlin app\". Shown to Shiina at the desk and on the Workers page."),
        ), listOf("name", "description"))

    override fun available(ctx: ToolContext) = ctx.config.workers != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val workers = ctx.config.workers ?: return SendWorker.failure("workers_unavailable", "Workers are not available in this task.")
        val name = a.str("name", max = 200)?.trim().orEmpty()
        if (name.isBlank()) throw ArgError("name", "required")
        val description = a.str("description", max = 2000)?.trim().orEmpty()
        if (description.isBlank()) throw ArgError("description", "required")
        // Proper confirmation: show exactly what will be recorded and wait
        // (short fuse). No answer / decline / unclear = nothing created.
        val ask = ctx.ask ?: return SendWorker.failure("cannot_ask", "Cannot ask the user here; nothing was created.")
        val prompt = "Create worker \"$name\"?\nUse it: $description\nIt will remember every job sent to it."
        val answer = ask.awaitAnswer(prompt, CREATE_CHOICES, SendWorker.WORKER_CONFIRM_TIMEOUT_MS)
            ?: return SendWorker.failure("no_answer", "The user did not answer; no worker was created.")
        val said = answer.trim().lowercase()
        when {
            said == CREATE_YES.lowercase() || said == "yes" || said == "create" -> Unit
            SendWorker.isDecline(said) -> return SendWorker.failure("declined", "The user declined; no worker was created.")
            else -> return SendWorker.failure("no_answer", "The user did not clearly confirm; no worker was created.")
        }
        val created = workers.create(name, description)
        return ToolExecution(buildJsonObject {
            put("ok", true)
            put("worker", created.name)
            put("id", created.id)
            put("description", created.description)
            put("message", "Worker \"${created.name}\" created. Shiina asks before using it unless the user turns on \"allow until I turn it off\" for it on the Workers page.")
        })
    }

    const val CREATE_YES = "Create this worker"
    val CREATE_CHOICES = listOf(CREATE_YES, "Don't create")
}
