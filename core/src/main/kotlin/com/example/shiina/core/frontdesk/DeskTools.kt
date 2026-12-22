package com.example.shiina.core.frontdesk

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Which set of tools the front desk uses: when speaking to the user directly it dispatches, adds to, relays answers for, cancels, and reads one task's full result; when speaking on the phone for the user it may only ask the owner.
 * The front desk has no lookup tools: task status and relevant memories are put into the context each turn by code (see [DeskBackground]), and anything needing research or the web is dispatched to the background.
 */
enum class DeskToolSet { User, Phone }

/** The front desk tool definitions (name, description, parameter JSON Schema), shaped like the real-time voice protocol tools so [LlmBrain.toolSpec] can convert them directly. */
object DeskTools {
    const val DISPATCH = "dispatch_task"
    const val ADD = "add_to_task"
    const val ANSWER = "answer_task"
    const val CANCEL = "cancel_task"
    const val READ_RESULT = "read_task_result"
    const val REMEMBER = "remember_memory"
    const val ASK_OWNER = "ask_owner"

    /** The user's own words, used verbatim. */
    private const val WORDS_DESCRIPTION = "the user's exact words, copied verbatim, not reworded"

    /** The parameter that hands over a finished task's full result along with the call (see [DeskToolExecutor]). */
    const val RESULT_OF = "result_of"
    private const val RESULT_OF_DESCRIPTION = "Optional. The task id of a finished task whose full result this work needs " +
        "(to continue from it or act on it). Its complete result is attached as is; never paste it into words or note."

    /**
     * What a dispatched task can actually do. The front desk holds only these tools, and without saying so the model assumes the whole environment has no execution ability (#1131).
     * Background task tools vary with settings, so this lists the ones every task has; the prompt `roles/front_desk.md` carries the same paragraph.
     */
    private const val WORK_CAN = "The work you start runs with far more tools than you have here: it operates apps " +
        "and the user's accounts on the phone, browses the web (search, read pages, download files), runs commands in " +
        "a Linux environment (shell, curl, Python, Node), reads, converts and writes files, and writes, runs and tests code."

    fun specs(set: DeskToolSet): List<JsonObject> = when (set) {
        DeskToolSet.User -> listOf(dispatch(), add(), answer(), cancel(), readResult(), remember())
        DeskToolSet.Phone -> listOf(askOwner())
    }

    private fun dispatch() = tool(
        DISPATCH,
        "Start doing something for the user. Use it for every request that needs anything done, never only talked about. " +
            "$WORK_CAN Not having a tool for it here never means it cannot be done: start it. " +
            "One message is one call, even when it asks for several things: the work gets the user's whole message " +
            "and does all of it. Never claim it is done until it reports finished.",
        required = listOf("words", "title"),
    ) {
        string("words", WORDS_DESCRIPTION)
        string("note", "Your own context for the task (what you understood, details agreed earlier). Kept apart from the user's words.")
        string("title", "A short label for the task, a few words, in the user's language: at most 24 characters if it has Chinese, Japanese or Korean, otherwise 60. Just the label, never a sentence or a reply.")
        string(RESULT_OF, RESULT_OF_DESCRIPTION)
    }

    private fun add() = tool(
        ADD,
        "Pass something more the user said to a task that is still running (an extra requirement or a correction).",
        required = listOf("task_id", "words"),
    ) {
        string("task_id", "The task id returned when the task was started.")
        string("words", WORDS_DESCRIPTION)
        string(RESULT_OF, RESULT_OF_DESCRIPTION)
    }

    private fun answer() = tool(
        ANSWER,
        "Answer the question a task is waiting on, with the user's reply. While a task is waiting on the user, " +
            "their next message is that reply, even when it reads like a new request; use this, not dispatch_task.",
        required = listOf("task_id", "words"),
    ) {
        string("task_id", "The task id of the task that asked.")
        string("words", WORDS_DESCRIPTION)
    }

    private fun cancel() = tool(
        CANCEL,
        "Stop a task, only when the user asks to stop it in what they just said.",
        required = listOf("task_id", "words"),
    ) {
        string("task_id", "The task id of the task to stop.")
        string("words", WORDS_DESCRIPTION)
    }

    private fun readResult() = tool(
        READ_RESULT,
        "Read a finished task's full result, a part at a time. A result shown to you cut short ends with a [truncated: …] " +
            "line that gives the offset to read on from.",
        required = listOf("task_id"),
    ) {
        string("task_id", "The task id of the finished task.")
        string("offset", "Where to start reading, as a number of characters from the start; 0 or empty reads from the beginning.")
    }

    private fun remember() = tool(
        REMEMBER,
        "Remember one durable detail the user just stated (a preference, a fact about them, or a standing instruction). " +
            "Call it with the user's exact words this is based on; the user is shown the detail and chooses where it goes — " +
            "this conversation, globally, or deny — and nothing is saved without that choice. " +
            "Use it directly instead of dispatch_task when the user asks you to remember something or states a lasting preference.",
        required = listOf("words", "quote"),
    ) {
        string("words", WORDS_DESCRIPTION)
        string("quote", "the user's exact words this detail is based on, copied verbatim")
    }

    private fun askOwner() = tool(
        ASK_OWNER,
        "Ask the phone's owner a question when you are not sure what to say on their behalf; wait for the answer before committing to anything.",
        required = listOf("question"),
    ) {
        string("question", "The question for the owner, short and self-contained.")
    }

    private fun tool(name: String, description: String, required: List<String>, properties: JsonObjectBuilder.() -> Unit) =
        buildJsonObject {
            put("type", "function")
            put("name", name)
            put("description", description)
            putJsonObject("parameters") {
                put("type", "object")
                putJsonObject("properties", properties)
                put("required", JsonArray(required.map { JsonPrimitive(it) }))
                put("additionalProperties", false)
            }
        }

    private fun JsonObjectBuilder.string(name: String, description: String) {
        putJsonObject(name) {
            put("type", "string")
            put("description", description)
        }
    }
}
