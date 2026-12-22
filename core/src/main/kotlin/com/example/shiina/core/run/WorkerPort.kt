package com.example.shiina.core.run

/**
 * What background-task tools can do with persistent workers (see
 * docs/design-worker-sessions.md): list them (name, description, permission),
 * create one, and send a job to one. The app implements this over its
 * worker registry + job router; core tools only see these calls.
 *
 * Permission is the app's business too: [list] reports each worker's
 * "allow until I turn it off" flag, and [setAllow] flips it when the user
 * picks that choice at the prompt. A worker with the flag on may be used
 * without asking; otherwise the tool asks the user first (three choices,
 * temporary agent by default — see the worker tools).
 */
interface WorkerPort {
    /** One worker as the tools see it. */
    data class Info(
        val id: String,
        val name: String,
        val description: String,
        val allowAuto: Boolean,
    )

    /** Every worker, in registry order. */
    fun list(): List<Info>

    /** Create a worker with [name] and [description] (when to use it); returns it. */
    fun create(name: String, description: String): Info

    /** The "allow until I turn it off" flag for worker [workerId]. */
    fun setAllow(workerId: String, allow: Boolean)

    /**
     * Send [words] to worker [workerId] through the worker router (idle
     * starts, waiting answers, running steers, refused steers queue as the
     * next job). Returns a short honest status for the model: "started",
     * "answered", "steered", "queued", "no_model", or "not_found".
     */
    fun send(workerId: String, words: String): String
}
