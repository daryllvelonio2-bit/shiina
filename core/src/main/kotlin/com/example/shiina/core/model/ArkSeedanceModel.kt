package com.example.shiina.core.model

import com.example.shiina.core.ShiinaJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.util.Base64

/**
 * Volcano Ark Seedance adapter (see the Ark docs "create / query / cancel or delete a video generation task"):
 * POST `/contents/generations/tasks` to submit (parameters in the body, strictly validated); GET `.../tasks/{id}` to poll,
 * statuses queued / running / succeeded / failed / cancelled / expired; on success `content.video_url` is a download URL valid for 24 hours, handed to the caller to download immediately.
 *
 * Billing safety:
 * - Submission is never automatically resent (OkHttp connect-failure retries are off); if the connection drops after the request was sent, throw [VideoModelError.Unconfirmed] so the caller does not treat it as unsubmitted.
 * - The request carries `execution_expires_after` (the documented minimum, 1 hour): a locally abandoned task that queues too long is terminated by the provider itself, not run days later.
 * - Polling has an overall limit [timeoutMs]; occasional network / 5xx / rate-limit failures are tolerated [MAX_POLL_ERRORS] times, so one blip does not abandon a task that is already billing.
 * - When we stop waiting after submission (cancelled, timed out, or errored), best-effort send one DELETE: the docs say only queued tasks can be cancelled (no longer billed),
 *   running ones run to completion at the provider; DELETE on a terminal task only removes the record. A failed DELETE does not change the original result.
 */
class ArkSeedanceModel(
    baseUrl: String,
    private val apiKey: String,
    private val model: String,
    override val capabilities: VideoCapabilities,
    private val http: OkHttpClient,
    private val headers: Map<String, String> = emptyMap(),
    private val pollMs: Long = 5_000,
    private val timeoutMs: Long = 30 * 60_000,
    private val keySupplier: (() -> String?)? = null,
    /** Each key's result is reported to the key pool for accounting: rejections (429/401/403) carry the HTTP status code, a success is reported too (see [KeyLedger]). */
    private val keyLedger: KeyLedger? = null,
) : VideoModel {
    override val name: String get() = model
    private val root = baseUrl.trimEnd('/')
    private val json = ShiinaJson.lenientKeys
    private val jsonType = "application/json".toMediaType()

    private fun resolveKey(): String = keySupplier?.invoke()?.takeIf { it.isNotBlank() } ?: apiKey

    /** Client used for submission: OkHttp must not silently retry connect failures, or one generation could create two paid tasks. */
    private val submitHttp = http.newBuilder().retryOnConnectionFailure(false).build()

    override suspend fun generate(request: VideoRequest, onProgress: suspend (VideoJobStage) -> Unit): VideoOutput {
        check(request)
        // Query and cancel a created task with the same key that submitted it: another key would not be recognized as the same task by the provider
        val submitted = submit(request)
        val jobId = submitted.jobId
        val outcome = try {
            onProgress(VideoJobStage.Submitted)
            withTimeoutOrNull(timeoutMs) { poll(jobId, submitted.key, onProgress) }
        } catch (e: CancellationException) {
            abandon(jobId, submitted.key)
            throw e
        } catch (e: Exception) {
            if (!e.isTerminal()) abandon(jobId, submitted.key)
            throw e
        }
        if (outcome == null) {
            abandon(jobId, submitted.key)
            throw VideoModelError.Timeout("video job did not finish within ${timeoutMs / 60_000} minutes")
        }
        return VideoOutput(
            url = outcome.url, jobId = jobId,
            durationMs = (outcome.durationSec ?: request.durationSec).toLong() * 1000L,
        )
    }

    /** Build the submission request in the documented body shape; unit tests check it directly. */
    internal fun submitBody(request: VideoRequest): JsonObject = buildJsonObject {
        put("model", model)
        putJsonArray("content") {
            add(buildJsonObject { put("type", "text"); put("text", request.prompt) })
            request.firstFrame?.let { bytes ->
                add(buildJsonObject {
                    put("type", "image_url")
                    putJsonObject("image_url") {
                        val mime = (request.firstFrameMime ?: "image/jpeg").lowercase()
                        put("url", "data:$mime;base64,${Base64.getEncoder().encodeToString(bytes)}")
                    }
                    put("role", "first_frame")
                })
            }
        }
        put("ratio", if (request.firstFrame != null && capabilities.firstFrameKeepsAspect) ADAPTIVE else request.aspect)
        put("duration", request.durationSec)
        put("resolution", request.resolution)
        if (capabilities.supportsAudio) put("generate_audio", true)
        put("execution_expires_after", EXPIRES_AFTER_SEC)
    }

    /**
     * Submit: when a key from the pool is rejected (429/401/403), record it and resend with the next key; a dropped connection or uncertain submission ([VideoModelError.Unconfirmed])
     * is not the key's fault, so it is thrown as-is, rather than letting the caller treat it as unsubmitted and resend.
     */
    private suspend fun submit(request: VideoRequest): Submitted = withKeyRotationOnFailure(::resolveKey, keyLedger) { key ->
        val req = Request.Builder().url("$root/contents/generations/tasks")
            .withHeaders(headers)
            .headerOrReject("Authorization", "Bearer ${key.orEmpty()}")
            .post(submitBody(request).toString().toRequestBody(jsonType))
            .build()
        val submitted = try {
            HttpSupport.execute(submitHttp, req)
        } catch (e: ModelError.Network) {
            // Cannot connect (DNS, connection refused, no route) means the request never went out; any other drop (timeout, mid-read) leaves it unknown whether the provider created the task
            if (e.cause.isNotSent()) throw e
            throw VideoModelError.Unconfirmed(e)
        }
        if (submitted.status !in 200..299) throw ModelHttp.openAiError(submitted.status, submitted.retryAfter, submitted.body, model)
        Submitted(parseJobId(submitted.body), key.orEmpty())
    }

    /** The created task and the key used to create it. */
    private class Submitted(val jobId: String, val key: String)

    private class Done(val url: String, val durationSec: Int?)

    private suspend fun poll(jobId: String, key: String, onProgress: suspend (VideoJobStage) -> Unit): Done {
        var last: VideoJobStage = VideoJobStage.Submitted
        var errors = 0
        while (true) {
            delay(pollMs)
            val r = try {
                HttpSupport.execute(http, task(jobId, key).get().build())
            } catch (e: ModelError) {
                if (e.isTransient() && ++errors <= MAX_POLL_ERRORS) continue
                throw e
            }
            if (r.status !in 200..299) {
                val error = ModelHttp.openAiError(r.status, r.retryAfter, r.body, model)
                if (error.isTransient() && ++errors <= MAX_POLL_ERRORS) continue
                throw error
            }
            errors = 0
            val task = parseTask(r.body)
            when (val status = (task["status"] as? JsonPrimitive)?.contentOrNull) {
                "succeeded" -> {
                    val url = ((task["content"] as? JsonObject)?.get("video_url") as? JsonPrimitive)?.contentOrNull
                        ?: throw VideoModelError.BadResponse("no content.video_url")
                    return Done(url, (task["duration"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 })
                }
                "failed" -> throw VideoModelError.Failed(parseError(task))
                "cancelled" -> throw VideoModelError.Failed("video task was cancelled")
                "expired" -> throw VideoModelError.Timeout("video task expired")
                else -> {
                    val stage = status?.let(::stageOf)
                    if (stage != null && stage != last) {
                        last = stage
                        onProgress(stage)
                    }
                }
            }
        }
    }

    /** Best-effort cancel: do not wait long, do not let cancellation interrupt it, and do not throw on failure. */
    private suspend fun abandon(jobId: String, key: String) {
        withContext(NonCancellable) {
            withTimeoutOrNull(CANCEL_TIMEOUT_MS) { runCatching { HttpSupport.execute(http, task(jobId, key).delete().build()) } }
        }
    }

    private fun task(jobId: String, key: String): Request.Builder = Request.Builder().url("$root/contents/generations/tasks/$jobId")
        .withHeaders(headers)
        .headerOrReject("Authorization", "Bearer $key")

    private fun check(request: VideoRequest) {
        if (request.prompt.isBlank()) throw VideoModelError.Unsupported("prompt is empty")
        if (request.durationSec !in capabilities.durations) throw VideoModelError.Unsupported("duration ${request.durationSec}s is not supported")
        if (request.aspect !in capabilities.aspects) throw VideoModelError.Unsupported("aspect ${request.aspect} is not supported")
        if (request.resolution !in capabilities.resolutions) throw VideoModelError.Unsupported("resolution ${request.resolution} is not supported")
        if (request.firstFrame != null && !capabilities.supportsFirstFrame) throw VideoModelError.Unsupported("this model does not support a first frame")
    }

    private fun parseJobId(body: String): String {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrElse { throw VideoModelError.BadResponse("bad submit response") }
        return (root["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: throw VideoModelError.BadResponse("no task id")
    }

    private fun parseTask(body: String): JsonObject =
        runCatching { json.parseToJsonElement(body).jsonObject }.getOrElse { throw VideoModelError.BadResponse("bad poll response") }

    private fun parseError(task: JsonObject): String {
        val error = task["error"] as? JsonObject
        val message = (error?.get("message") as? JsonPrimitive)?.contentOrNull
        val code = (error?.get("code") as? JsonPrimitive)?.contentOrNull
        return listOfNotNull(code, message).joinToString(": ").take(300).ifBlank { "video task failed" }
    }

    companion object {
        private const val CANCEL_TIMEOUT_MS = 5_000L
        private const val MAX_POLL_ERRORS = 5
        private const val ADAPTIVE = "adaptive"

        /** `execution_expires_after` ranges over [3600, 259200] seconds (default 48 hours); take the minimum. */
        internal const val EXPIRES_AFTER_SEC = 3_600

        /** Ark task status -> progress; terminal and unknown statuses are null. */
        internal fun stageOf(status: String): VideoJobStage? = when (status) {
            "queued" -> VideoJobStage.Queued
            "running" -> VideoJobStage.Running
            else -> null
        }

        private fun Throwable?.isNotSent(): Boolean =
            this is UnknownHostException || this is ConnectException || this is NoRouteToHostException

        /** The provider has given a terminal state: the task will not run again, so no cancel is needed. */
        private fun Exception.isTerminal(): Boolean = this is VideoModelError.Failed || this is VideoModelError.Timeout

        private fun ModelError.isTransient(): Boolean =
            this is ModelError.Network || this is ModelError.RateLimited || (this is ModelError.Server && status >= 500)
    }
}
