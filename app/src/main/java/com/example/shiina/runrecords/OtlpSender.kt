package com.example.shiina.runrecords

import android.content.Context
import com.example.shiina.core.net.LocalHosts
import com.example.shiina.core.net.NetProxy
import com.example.shiina.core.run.trace.TraceArchive
import com.example.shiina.core.run.trace.TraceStore
import com.example.shiina.diagnostics.DevOptionsStore
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * P238 — OTLP export sender, mirrored from Shiina's
 * `app/.../record/OtlpSender.kt` (same endpoint/header validation, same
 * no-redirect/no-retry 15s POST, same acknowledgement parsing).
 *
 * BYTE SHAPE: Shiina does NOT wrap anything app-side. Core
 * `TraceArchive.save(output, includeBody)` already serializes a full
 * `ExportTraceServiceRequest` protobuf (core TraceFiles.payload()), so the
 * app sender POSTs those bytes verbatim as `application/x-protobuf`. The
 * only protobuf type named here is `ExportTraceServiceResponse`, to parse
 * the receiver's acknowledgement — those generated lite classes ship in
 * `:core`, and `:app` now depends on `libs.protobuf.lite` for them, exactly
 * Shiina's app dep (Shiina app/build.gradle.kts:124; `libs.otel.proto` schemas
 * stay build-time-only in :core via traceSchemas).
 *
 * includeBody: Shiina hardcodes `includeBody = false` (OtlpSender.kt:60) —
 * chosen here too, deliberately. No prompt/response bodies leave the
 * device on the OTLP path; only span protobufs are sent.
 *
 * CLIENT: Shiina deliberately bypasses its NetProxy for OTLP (plain client;
 * architecture.md:620). Shiina routes through
 * `NetProxy.shared.client(...)` like ProviderModelFactory, per P238 task
 * spec. Local/private hosts bypass the proxy in NetProxy's selector, and
 * the non-https branch additionally pins `Proxy.NO_PROXY` plus Shiina's
 * local-only DNS filter, so an http-local endpoint still goes direct and
 * can never resolve to a public address.
 *
 * HONESTY: a blank endpoint returns [OtlpReceipt.NotConfigured] and sends
 * nothing. An invalid endpoint/header throws IllegalArgumentException
 * (Shiina's `require` behaviour, surfaced by the UI as send-failed). Network
 * and acknowledgement failures propagate as IOException. Success is only
 * reported from a parsed 200 acknowledgement — never assumed.
 */
internal sealed interface OtlpReceipt {
    data object Accepted : OtlpReceipt
    data object AcceptedWithWarning : OtlpReceipt
    data class Rejected(val spans: Long) : OtlpReceipt
    data class HttpError(val code: Int) : OtlpReceipt

    /** No traces endpoint configured ([DevOptionsStore] blank): nothing was sent. */
    data object NotConfigured : OtlpReceipt
}

internal object OtlpSender {
    private val protobuf = "application/x-protobuf".toMediaType()

    private fun builder() = NetProxy.shared.base().newBuilder()
        .followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(15, TimeUnit.SECONDS)

    private val client: OkHttpClient by lazy { NetProxy.shared.client(builder()) }
    private val localClient: OkHttpClient by lazy {
        NetProxy.shared.client(
            builder().proxy(Proxy.NO_PROXY).dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    Dns.SYSTEM.lookup(hostname).filter { it.isLoopbackAddress || LocalHosts.isLocal(it.hostAddress.orEmpty().substringBefore('%')) }
                        .ifEmpty { throw UnknownHostException("Local address required") }
            }),
        )
    }

    private val headerName = Regex("[!#$%&'*+.^_`|~0-9a-zA-Z-]+")
    private val reserved = setOf(
        "host", "content-length", "content-type", "content-encoding", "transfer-encoding",
        "connection", "proxy-connection", "proxy-authorization", "accept", "accept-encoding", "te", "trailer", "upgrade", "expect", "cookie",
    )

    /** Shiina's rule verbatim: https anywhere, or http only to a localhost/private/`.local` host; no credentials, no fragment. */
    fun endpoint(text: String): HttpUrl? = text.trim().toHttpUrlOrNull()?.takeIf {
        it.username.isEmpty() && it.password.isEmpty() && it.fragment == null && (it.isHttps || LocalHosts.isLocal(it.host))
    }

    /** Shiina's rule verbatim: empty value = no header; otherwise token-shaped, non-reserved name and printable ASCII value. */
    fun validHeader(name: String, value: String): Boolean = value.isEmpty() ||
        (headerName.matches(name) && name.lowercase() !in reserved && value.isNotBlank() && value.all { it.code in 32..126 || it == '\t' })

    /**
     * Sends [archive]'s spans (includeBody=false, Shiina's default) to
     * [address] with the optional single custom header ([name]/[value]
     * applied only when [value] is non-empty).
     *
     * @return the receiver's honest receipt; [OtlpReceipt.NotConfigured]
     *   when [address] is blank (nothing sent).
     * @throws IllegalArgumentException on a non-blank invalid endpoint or header.
     * @throws IOException on transport or acknowledgement-parse failure.
     */
    suspend fun send(archive: TraceArchive, address: String, name: String, value: String): OtlpReceipt = withContext<OtlpReceipt>(Dispatchers.IO) {
        if (address.isBlank()) return@withContext OtlpReceipt.NotConfigured
        val url = requireNotNull(endpoint(address)) { "Invalid traces endpoint" }
        require(validHeader(name, value)) { "Invalid authentication header" }
        // Materialize the bytes first (as Shiina does) so the archive's reader
        // claim is released before waiting on the receiver.
        val bytes = ByteArrayOutputStream().also { archive.save(it, includeBody = false) }.toByteArray()
        val body = object : RequestBody() {
            override fun contentType() = protobuf
            override fun contentLength() = bytes.size.toLong()
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) { sink.write(bytes) }
        }
        val request = Request.Builder().url(url).header("Accept", protobuf.toString())
            .apply { if (value.isNotEmpty()) header(name, value) }
            .post(body).build()
        val call = (if (url.isHttps) client else localClient).newCall(request)
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }
                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        try {
                            val result = receipt(it)
                            if (continuation.isActive) continuation.resume(result)
                        } catch (e: IOException) {
                            if (continuation.isActive) continuation.resumeWithException(e)
                        }
                    }
                }
            })
        }
    }

    /**
     * Shiina entry point used by the run-records screen: endpoint + header
     * come from [DevOptionsStore] (`diag/dev-options.json`), the archive is
     * read back through a read-side core [TraceStore] over
     * [OtlpExport.traceDirectory] (`TraceStore.archive(runId)`; the
     * producer store in ChatLoopRunner is per-run and not retained).
     *
     * @return [OtlpReceipt.NotConfigured] (nothing sent) when no endpoint
     *   is configured — checked before any archive lookup.
     * @throws IllegalStateException when no trace archive exists for [runId].
     */
    suspend fun send(context: Context, runId: String): OtlpReceipt = withContext(Dispatchers.IO) {
        // IMP-015: DevOptionsStore load (file read) + archive lookup run off Main.
        val options = DevOptionsStore.load(context)
        if (options.tracesEndpoint.isBlank()) return@withContext OtlpReceipt.NotConfigured
        val archive = TraceStore(OtlpExport.traceDirectory(context)).archive(runId)
            ?: throw IllegalStateException("No trace archive for run $runId (traces/$runId/root.pb missing)")
        send(archive, options.tracesEndpoint, options.tracesHeaderName, options.tracesHeaderValue)
    }

    private fun receipt(response: Response): OtlpReceipt {
        if (response.code != 200) return OtlpReceipt.HttpError(response.code)
        val body = response.body ?: throw IOException("Missing acknowledgement")
        val type = body.contentType()
        if (type?.type != protobuf.type || type.subtype != protobuf.subtype)
            throw IOException("Invalid acknowledgement type")
        val source = body.source()
        if (source.request(65_537)) throw IOException("Oversized acknowledgement")
        val ack = ExportTraceServiceResponse.parseFrom(source.readByteArray())
        val rejected = ack.partialSuccess.rejectedSpans
        if (rejected < 0) throw IOException("Invalid acknowledgement")
        return when {
            rejected > 0 -> OtlpReceipt.Rejected(rejected)
            ack.partialSuccess.errorMessage.isNotEmpty() -> OtlpReceipt.AcceptedWithWarning
            else -> OtlpReceipt.Accepted
        }
    }
}
