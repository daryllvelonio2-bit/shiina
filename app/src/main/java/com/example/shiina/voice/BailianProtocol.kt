package com.example.shiina.voice

import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * The WebSocket protocol for real-time voice recognition (fun-asr-realtime, paraformer-realtime-v2 equivalent to the same run-task command):
 * (b) Company-backed `run-task`, waiting for `task-started` to send 16 kHz monochannel PCM16 binary frames;
 * `sentence` in `result-generated` was replaced by `sentence_id` as a whole and `sentence_end` was defined as true time;
 * After the audio distribution `finish-task`, waiting for `task-finished` to be finished. `task-failed` was an error and the connection was closed.
 */
internal class BailianProtocol(private val model: String, private val language: AsrLanguage = AsrLanguage.Auto) : LiveAsrProtocol {
    private val taskId = UUID.randomUUID().toString().replace("-", "")
    private val sentences = sortedMapOf<Int, String>()
    private val ended = mutableSetOf<Int>()

    // Official example: 100 ms, one pack, 100 ms, one round, two times as fast as the audio from the top.
    override val packetGapMs = 50L

    override fun opening() = listOf(buildJsonObject {
        putJsonObject("header") {
            put("action", "run-task"); put("task_id", taskId); put("streaming", "duplex")
        }
        putJsonObject("payload") {
            put("task_group", "audio"); put("task", "asr"); put("function", "recognition"); put("model", model)
            putJsonObject("parameters") {
                put("format", "pcm"); put("sample_rate", 16000)
                // Give only one language (fun-asr-realtime only)
                if (language != AsrLanguage.Auto) put("language_hints", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(language.code)) })
                // If you want to open it, you'll have to read it.
                if (model.startsWith("qwen-audio")) put("intermediate_result_enabled", true)
                // Hold your tongue to the top, stop and think for a while: happy jumps, the service does not break for long periods of silence (heart beats in read)
                else put("heartbeat", true)
            }
            putJsonObject("input") {}
        }
    }.toString())

    override fun closing() = listOf(buildJsonObject {
        putJsonObject("header") {
            put("action", "finish-task"); put("task_id", taskId); put("streaming", "duplex")
        }
        putJsonObject("payload") { putJsonObject("input") {} }
    }.toString())

    override fun read(message: String): LiveAsrUpdate {
        val root = Json.parseToJsonElement(message).jsonObject
        val header = root["header"] as? JsonObject ?: return LiveAsrUpdate.None
        return when (header["event"]?.jsonPrimitive?.contentOrNull) {
            "task-started" -> LiveAsrUpdate.Started
            "task-finished" -> LiveAsrUpdate.Ended(joinAsr(sentences.values.toList()))
            "task-failed" -> {
                val code = header["error_code"]?.jsonPrimitive?.contentOrNull ?: "unknown"
                // Leave only the error code: what the original message of the service might have with it
                throw LiveAsrError(code, auth = AUTH_CODES.any { code.contains(it, ignoreCase = true) })
            }
            "result-generated" -> sentence(root)
            else -> LiveAsrUpdate.None
        }
    }

    private fun sentence(root: JsonObject): LiveAsrUpdate {
        val s = root["payload"]?.jsonObject?.get("output")?.jsonObject?.get("sentence") as? JsonObject ?: return LiveAsrUpdate.None
        if (s["heartbeat"]?.jsonPrimitive?.booleanOrNull == true) return LiveAsrUpdate.None
        val text = s["text"]?.jsonPrimitive?.contentOrNull?.trim() ?: return LiveAsrUpdate.None
        // The one that didn't give the number is on the last sentence.
        val id = s["sentence_id"]?.jsonPrimitive?.intOrNull ?: (sentences.keys.lastOrNull() ?: 1)
        if (id in ended && s["sentence_end"]?.jsonPrimitive?.booleanOrNull != true) return LiveAsrUpdate.None
        sentences[id] = text
        if (s["sentence_end"]?.jsonPrimitive?.booleanOrNull == true) ended += id
        val open = sentences.keys.filter { it !in ended }
        return LiveAsrUpdate.Text(
            joinAsr(sentences.filterKeys { it in ended }.values.toList()),
            joinAsr(open.map { sentences.getValue(it) }),
        )
    }

    companion object {
        const val DEFAULT_MODEL = "fun-asr-realtime"

        /** Setup page lists; you can also fill out a different co-agreement model by hand. */
        val MODELS = listOf("fun-asr-realtime", "paraformer-realtime-v2", "qwen-audio-3.1-asr-flash-message")

        private val AUTH_CODES = listOf("ApiKey", "Access", "Arrearage", "Unauthorized", "Forbidden", "Permission")

        /**
         * The section in the host name of the operational space ID: removes two blanks, changes lowercases, without the `llm-` prefix and fills it with it (space in the control table ID)
         * Only the second half can be copied; empty string means no business space... only letters, numbers and hyphens, otherwise return null.
         */
        fun workspace(input: String): String? {
            val raw = input.trim().lowercase()
            if (raw.isEmpty()) return ""
            if (!raw.matches(Regex("[a-z0-9-]{1,63}")) || raw.startsWith("-") || raw.endsWith("-")) return null
            val id = if (raw.startsWith("llm-")) raw else "llm-$raw"
            return id.takeIf { it.length <= 63 && it != "llm-" }
        }

        /** Model name in JSON with only common characters. */
        fun validModel(model: String): Boolean = model.trim().matches(Regex("[A-Za-z0-9._-]{1,80}"))
    }
}

/**
 * A 100-smelling territory: Beijing, Singapore API Key is not common and shares the same geographical area as the access point.
 * [endpoint] is a generic access point (for which no operational space ID has been filled); [maas] is a geographical section of an exclusive access point in the operational space.
 */
enum class BailianRegion(val endpoint: String, val maas: String) {
    Beijing("wss://dashscope.aliyuncs.com/api-ws/v1/inference", "cn-beijing"),
    Singapore("wss://dashscope-intl.aliyuncs.com/api-ws/v1/inference", "ap-southeast-1");

    /**
     * This company: has filled out the operational space ID with its exclusive access point `wss://<space.<geographic>.maas.aliyuncs.com/api-ws/v1/inference` (recommended document)
     * General access point not filled (still available). [workspace] by [BailianProtocol.workspace].
     */
    fun endpoint(workspace: String): String =
        if (workspace.isEmpty()) endpoint else "wss://$workspace.$maas.maas.aliyuncs.com/api-ws/v1/inference"
}
