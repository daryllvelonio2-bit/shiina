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
 *   The user asks for creation through the create-worker skill, which
 *   clarifies name/description first; this tool only records the result.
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
        if (named != null && !named.allowAuto) {
            val ask = ctx.ask ?: return failure("cannot_ask", "Cannot ask the user here; nothing was sent.")
            val prompt = "Send this job to worker \"${named.name}\"?\n$job"
            val answer = ask.awaitAnswer(prompt, WORKER_CHOICES)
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
            val prompt = if (all.isEmpty()) "No workers exist yet. Use a temporary agent for this job?"
                else "Which worker should get this job?\n$job"
            val useOptions = if (all.isEmpty()) listOf(USE_TEMPORARY) else options
            val answer = ask.awaitAnswer(prompt, useOptions)
                ?: return failure("no_answer", "The user did not answer; nothing was sent.")
            val picked = all.firstOrNull { it.name.equals(answer.trim(), ignoreCase = true) }
            if (picked == null) return temporary(ctx, job)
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
    val WORKER_CHOICES = listOf(ALLOW_THIS_TIME, ALLOW_UNTIL, USE_TEMPORARY)
}

/** Creates a persistent worker (name + description). The create-worker skill clarifies both with the user first. */
internal object CreateWorker : AgentTool {
    override val verb = Verb.CreateWorker
    override val label = "Create a worker"
    override val risk = Risk.Write
    override val offScreen = true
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
        val created = workers.create(name, description)
        return ToolExecution(buildJsonObject {
            put("ok", true)
            put("worker", created.name)
            put("id", created.id)
            put("description", created.description)
            put("message", "Worker \"${created.name}\" created. Shiina asks before using it unless the user turns on \"allow until I turn it off\" for it on the Workers page.")
        })
    }
}
