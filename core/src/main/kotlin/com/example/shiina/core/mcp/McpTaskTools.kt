package com.example.shiina.core.mcp

import com.example.shiina.core.remote.RemoteStatus
import com.example.shiina.core.remote.RemoteTasks
import com.example.shiina.core.remote.RemoteTask
import com.example.shiina.core.remote.RemoteTaskService
import com.example.shiina.core.remote.RemoteTaskError
import com.example.shiina.core.remote.PendingUploads
import com.example.shiina.core.remote.PhoneTools
import com.example.shiina.core.remote.RemoteTool
import com.example.shiina.core.remote.RemoteToolError
import com.example.shiina.core.device.DeviceAccess
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The tools a computer can use: only the high-level "hand this to Shiina", leaving how to do it to Shiina on the phone.
 * Tasks, attachments, result files and exports call [RemoteTaskService], while waking the screen, calls and mini apps call [PhoneTools]; the HTTP interface (CLI) calls the same ones.
 */
class McpTaskTools(
    private val service: RemoteTaskService,
    private val phone: PhoneTools,
) : McpTools {
    constructor(
        service: RemoteTaskService,
        device: DeviceAccess? = null,
        calls: com.example.shiina.core.calls.PhoneCallPort? = null,
        miniapps: com.example.shiina.core.miniapp.MiniAppPort? = null,
        /** Installs a .shiinaapp (the same path as the import page); when null there is no shiina_miniapp_import. */
        miniappInstall: (suspend (com.example.shiina.core.miniapp.PackageContent) -> com.example.shiina.core.miniapp.InstallResult)? = null,
    ) : this(service, PhoneTools(device, calls, miniapps, miniappInstall))

    constructor(tasks: RemoteTasks, pollMs: Long = 250, device: DeviceAccess? = null) :
        this(RemoteTaskService(tasks, pollMs), device)

    /** Wrong arguments for one of these tools; also what the phone tools raise, so a protocol layer catches one type. */
    class ToolError(message: String) : RemoteToolError(message)

    /** The instructions this tool set hands to a connected AI; the desk tool set has its own. */
    override val instructions: String = INSTRUCTIONS

    val tools: List<RemoteTool> = listOf(
        RemoteTool(RUN, "Hand Shiina a task to do on the Android phone. Shiina runs its own agent on the phone (apps, web, files) " +
            "and records the task in a conversation the user can see in the app. Returns a task_id right away; " +
            "follow it with shiina_wait_task. Payments and confirmations are never approved over MCP.",
            schema(required = listOf("goal")) {
                putJsonObject("goal") { put("type", "string"); put("description", "What to get done, in plain words, as you would tell a person.") }
                putJsonObject("request_id") {
                    put("type", "string"); put("format", "uuid")
                    put("description", "Choose a lowercase UUID before submitting. It is also the task_id for status after a lost reply. Reuse only for the same request.")
                }
                putJsonObject("conversation") {
                    put("type", "string")
                    put("description", "Optional: continue a conversation returned by an earlier task so Shiina keeps its context.")
                }
                if (service.fileAccess != null) putJsonObject("attachments") {
                    put("type", "array"); put("maxItems", MAX_ATTACHMENTS)
                    put("items", buildJsonObject { put("type", "string") })
                    put("description", "Optional: upload_ids from $UPLOAD, completely sent, in the order to attach. goal may then be empty.")
                }
            }, readOnly = false),
        RemoteTool(STATUS, "Current state of a task: status, latest progress note, the question it is waiting on, or the final answer.",
            schema(required = listOf("task_id")) { taskIdProp() }, readOnly = true),
        RemoteTool(WAIT, "Wait until the task's status changes or it finishes, up to timeout_s seconds " +
            "(default $DEFAULT_WAIT_S, at most $MAX_WAIT_S), then return its state. Call again to keep waiting.",
            schema(required = listOf("task_id")) {
                taskIdProp()
                putJsonObject("timeout_s") {
                    put("type", "integer"); put("minimum", 1); put("maximum", MAX_WAIT_S)
                    put("description", "Longest wait in seconds.")
                }
            }, readOnly = true),
        RemoteTool(ANSWER, "Answer the question Shiina asked in this task (status waiting_for_answer). " +
            "Cannot approve payments, confirmations or steps handed to the user; those stay on the phone.",
            schema(required = listOf("task_id", "text")) {
                taskIdProp()
                putJsonObject("text") { put("type", "string"); put("description", "The answer.") }
            }, readOnly = false),
        RemoteTool(STEER, "Add instructions to a running remote task, keeping its task_id and context. " +
            "Accepted means queued, not executed; check steers in shiina_task_status for the message_id. " +
            "Does not answer questions, approve payments, resume paused tasks, or start a new task.",
            schema(required = listOf("task_id", "text")) {
                taskIdProp()
                putJsonObject("text") { put("type", "string"); put("minLength", 1); put("maxLength", RemoteTaskService.MAX_STEER) }
            }, readOnly = false),
        RemoteTool(CANCEL, "Ask Shiina to stop a remote task. accepted=true means the stop request reached the task, not that it has stopped; " +
            "check shiina_task_status for status cancelled. accepted=false with status means the task had already finished.",
            schema(required = listOf("task_id")) { taskIdProp() }, readOnly = false),
        RemoteTool(LIST, "Recent remote tasks, newest first.",
            schema(required = emptyList()) {
                putJsonObject("limit") { put("type", "integer"); put("minimum", 1); put("maximum", MAX_LIST); put("description", "How many (default $DEFAULT_LIST).") }
                putJsonObject("before") { put("type", "string"); put("description", "next_before from the previous page, for older tasks.") }
            }, readOnly = true),
    ) + fileTools() + exportTools() + phone.tools

    private fun fileTools(): List<RemoteTool> = if (service.fileAccess == null) emptyList() else listOf(
        RemoteTool(UPLOAD, "Send a file from this computer so a task can use it, in order, in base64 chunks of at most " +
            "${PendingUploads.CHUNK_BYTES / 1024} KiB raw. First call with name and size to get an upload_id; then call with upload_id, " +
            "offset and data until next_offset equals size; then pass the upload_id in shiina_run_task attachments " +
            "(at most ${PendingUploads.MAX_FILES} files, ${PendingUploads.MAX_BYTES shr 20} MiB in all). discard=true drops an unused upload; " +
            "unused uploads expire after 30 idle minutes.",
            schema(required = emptyList()) {
                putJsonObject("name") { put("type", "string"); put("maxLength", 255); put("description", "File name, to start an upload.") }
                putJsonObject("size") { put("type", "integer"); put("minimum", 0); put("description", "Total bytes, to start an upload.") }
                putJsonObject("upload_id") { put("type", "string"); put("description", "The upload to continue or discard.") }
                putJsonObject("offset") { put("type", "integer"); put("minimum", 0); put("description", "Byte offset of this chunk: the last next_offset.") }
                putJsonObject("data") { put("type", "string"); put("description", "This chunk, base64.") }
                putJsonObject("discard") { put("type", "boolean"); put("description", "true to drop this upload.") }
            }, readOnly = false),
        RemoteTool(DOWNLOAD, "Read one file a task exported (listed in files of shiina_task_status), one chunk at a time from offset. " +
            "Returns base64 data, the file's size, and next_offset (null when this chunk reaches the end). Check the file's sha256 after the last chunk.",
            schema(required = listOf("task_id", "file_id")) {
                taskIdProp()
                putJsonObject("file_id") { put("type", "string"); put("description", "id from the task's files.") }
                putJsonObject("offset") { put("type", "integer"); put("minimum", 0); put("description", "Byte offset (default 0).") }
            }, readOnly = true),
    )

    private fun exportTools(): List<RemoteTool> = if (!service.exportEnabled) emptyList() else listOf(
        RemoteTool(EXPORT, "Export the redacted run record of a remote task (by task_id or run_id) for troubleshooting: a header " +
            "(exportFormat, partial, task_id, conversation_id, run_id, run) and the run's events, without screenshots. " +
            "events=jsonl gives the header line followed by one event per line as text. Large records: pass offset (start at 0) " +
            "to read the UTF-8 text in base64 chunks of at most ${RemoteTaskService.EXPORT_CHUNK_BYTES / 1024} KiB; follow next_offset until null " +
            "and concatenate. sha256 is the digest of the whole record; if it changes between chunks the record grew, start again from 0.",
            schema(required = listOf("task_id")) {
                putJsonObject("task_id") { put("type", "string"); put("description", "A task_id from shiina_run_task, or a run_id.") }
                putJsonObject("events") { put("type", "string"); put("enum", buildJsonArray { add("jsonl") }); put("description", "jsonl for line-delimited text.") }
                putJsonObject("offset") { put("type", "integer"); put("minimum", 0); put("description", "Byte offset for chunked reading (next_offset of the previous chunk).") }
            }, readOnly = true),
    )

    /** An MCP tool definition (one entry of tools/list). */
    override fun definitions(): JsonArray = buildJsonArray {
        tools.forEach { t ->
            add(buildJsonObject {
                put("name", t.name)
                put("description", t.description)
                put("inputSchema", t.schema)
                putJsonObject("annotations") {
                    put("readOnlyHint", t.readOnly)
                    if (!t.readOnly) put("destructiveHint", t.name != ANSWER)
                    put("openWorldHint", t.name == RUN || t.name == STEER)
                }
            })
        }
    }

    override fun has(name: String) = tools.any { it.name == name }

    /** The tool set interface: the wide task tools ignore the reported client name. */
    override suspend fun call(name: String, args: JsonObject, client: String?): McpToolOutput = McpToolOutput(call(name, args))

    /** Only converts protocol parameters and formats MCP output; the business rules are carried out by the service both entry points share. */
    suspend fun call(name: String, args: JsonObject): JsonObject = try {
        when (name) {
            RUN -> {
                val requestId = if ("request_id" in args) string(args, "request_id").orEmpty() else null
                describe(service.start(string(args, "goal").orEmpty(), optString(args, "conversation"), requestId, attachments(args)))
            }
            UPLOAD -> upload(args)
            DOWNLOAD -> com.example.shiina.core.remote.RemoteTaskApi.fileChunk(
                service.readFile(taskId(args), string(args, "file_id").orEmpty(), (optInt(args, "offset") ?: 0).toLong()))
            EXPORT -> {
                val jsonl = when (optString(args, "events")) { null -> false; "jsonl" -> true; else -> throw ToolError("events must be jsonl") }
                val offset = optInt(args, "offset")
                if (offset != null) com.example.shiina.core.remote.RemoteTaskApi.exportChunk(service.exportChunk(taskId(args), jsonl, offset.toLong()))
                else service.export(taskId(args)).let { if (jsonl) buildJsonObject { put("text", it.jsonl) } else it.json }
            }
            STATUS -> describe(service.get(taskId(args)))
            WAIT -> service.wait(taskId(args), optInt(args, "timeout_s") ?: DEFAULT_WAIT_S).let { r ->
                buildJsonObject {
                    describe(r.task).forEach { (k, v) -> put(k, v) }
                    put("changed", r.changed)
                }
            }
            ANSWER -> buildJsonObject {
                put("task_id", service.answer(taskId(args), string(args, "text").orEmpty()))
                put("accepted", true)
            }
            STEER -> service.steer(taskId(args), string(args, "text").orEmpty()).let { r -> buildJsonObject {
                put("task_id", r.taskId); put("message_id", r.messageId); put("accepted", true)
            } }
            CANCEL -> service.cancel(taskId(args)).let { r -> buildJsonObject {
                put("task_id", r.taskId); put("accepted", r.accepted)
                r.status?.let { put("status", it) }
            } }
            // The same service method, task description and page cursor as HTTP GET /tasks
            LIST -> service.page(optInt(args, "limit") ?: DEFAULT_LIST, optString(args, "before")).let { page -> buildJsonObject {
                putJsonArray("tasks") { page.tasks.forEach { add(describe(it)) } }
                page.nextBefore?.let { put("next_before", it) }
            } }
            else -> if (phone.has(name)) phone.call(name, args) else throw ToolError("Unknown tool: $name")
        }
    } catch (e: RemoteTaskError) {
        // By error type, convert back to the wording the MCP client saw (with MCP tool names); the shared service does not carry MCP command names.
        throw ToolError(when (e) {
            is RemoteTaskError.NoSuchTask -> "No MCP task with id ${e.id}"
            is RemoteTaskError.NoSuchRecord -> e.message.orEmpty()
            is RemoteTaskError.BadConversation -> "conversation must be one returned by an earlier MCP task (looks like mcp-<uuid>)"
            is RemoteTaskError.NeedsPhone -> ON_PHONE_NOTE
            is RemoteTaskError.QuestionClosed -> "The question is no longer open; check shiina_task_status."
            is RemoteTaskError.General -> e.message.orEmpty()
        })
    }

    private fun taskId(args: JsonObject) = string(args, "task_id").orEmpty()

    private fun attachments(args: JsonObject): List<String> = when (val v = args["attachments"]) {
        null, JsonNull -> emptyList()
        is JsonArray -> v.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: throw ToolError("attachments must be upload_ids") }
        else -> throw ToolError("attachments must be an array of upload_ids")
    }

    /** Three steps matching HTTP: POST /uploads, POST /uploads/ID and POST /uploads/ID/discard all call the same service method. */
    private fun upload(args: JsonObject): JsonObject {
        val id = optString(args, "upload_id")
        if (id == null) {
            val name = string(args, "name") ?: throw ToolError("Give name and size to start an upload, or upload_id to continue one")
            val size = optInt(args, "size") ?: throw ToolError("size is required")
            return buildJsonObject { put("upload_id", service.createUpload(name, size.toLong())) }
        }
        if ((args["discard"] as? JsonPrimitive)?.contentOrNull == "true") {
            service.discardUpload(id)
            return buildJsonObject { put("discarded", true) }
        }
        val offset = optInt(args, "offset") ?: throw ToolError("offset is required")
        val data = string(args, "data") ?: throw ToolError("data is required")
        val bytes = try { java.util.Base64.getDecoder().decode(data) } catch (_: IllegalArgumentException) { throw ToolError("data must be base64") }
        return buildJsonObject { put("next_offset", service.appendUpload(id, offset.toLong(), bytes)) }
    }

    private fun describe(task: RemoteTask): JsonObject = buildJsonObject {
        RemoteStatus.describe(task).forEach { (k, v) -> put(k, v) }
        when (RemoteStatus.of(task.state)) {
            RemoteStatus.WAITING_ON_PHONE -> put("note", ON_PHONE_NOTE)
            RemoteStatus.WAITING_FOR_ANSWER -> put("note", "Shiina is asking a question. Reply with shiina_answer; the user can also answer on the phone.")
        }
    }

    private fun string(args: JsonObject, key: String): String? = when (val v = args[key]) {
        null, JsonNull -> null
        is JsonPrimitive -> if (v.isString) v.content else throw ToolError("$key must be a string")
        else -> throw ToolError("$key must be a string")
    }

    private fun optString(args: JsonObject, key: String) = string(args, key)

    private fun optInt(args: JsonObject, key: String): Int? = when (val v = args[key]) {
        null, JsonNull -> null
        is JsonPrimitive -> if (v.isString) throw ToolError("$key must be an integer")
            else v.intOrNull ?: v.contentOrNull?.toDoubleOrNull()?.takeIf { it % 1.0 == 0.0 && it in -1e9..1e9 }?.toInt()
                ?: throw ToolError("$key must be an integer")
        else -> throw ToolError("$key must be an integer")
    }

    companion object {
        const val UPLOAD = "shiina_upload_file"
        const val DOWNLOAD = "shiina_download_file"
        const val EXPORT = "shiina_export_task"
        private const val MAX_ATTACHMENTS = PendingUploads.MAX_FILES
        const val RUN = "shiina_run_task"
        const val STEER = "shiina_steer_task"
        const val STATUS = "shiina_task_status"
        const val WAIT = "shiina_wait_task"
        const val ANSWER = "shiina_answer"
        const val CANCEL = "shiina_cancel_task"
        const val LIST = "shiina_list_tasks"
        const val DEFAULT_WAIT_S = RemoteTaskService.DEFAULT_WAIT_S
        const val MAX_WAIT_S = RemoteTaskService.MAX_WAIT_S
        const val DEFAULT_LIST = RemoteTaskService.DEFAULT_LIST
        const val MAX_LIST = RemoteTaskService.MAX_LIST
        const val MAX_GOAL = RemoteTaskService.MAX_GOAL
        const val MAX_ANSWER = RemoteTaskService.MAX_ANSWER
        private const val ON_PHONE_NOTE = "This step needs the user on the phone and cannot be answered over MCP. " +
            "Shiina has shown its usual notification there; keep waiting with shiina_wait_task or cancel the task."

        fun newConversation(): String = RemoteTaskService.newConversation()
        fun isConversation(id: String): Boolean = RemoteTaskService.isConversation(id)

        /** The instructions this tool set hands to a connected AI: whole tasks, follow-ups, answers, and what still has to happen on the phone. */
        const val INSTRUCTIONS = "Shiina is an AI agent running on the user's Android phone. Hand it whole tasks with shiina_run_task " +
            "(it operates the phone's apps and browser itself), then follow them with shiina_wait_task. Answer its questions with shiina_answer. " +
            "Payments, confirmations and steps handed to the user can only be done by the user on the phone."

        private fun schema(required: List<String>, props: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) = buildJsonObject {
            put("type", "object")
            putJsonObject("properties", props)
            putJsonArray("required") { required.forEach { add(it) } }
            put("additionalProperties", false)
        }

        private fun kotlinx.serialization.json.JsonObjectBuilder.taskIdProp() =
            putJsonObject("task_id") { put("type", "string"); put("description", "The task_id returned by shiina_run_task.") }
    }
}
