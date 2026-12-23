package com.example.shiina.core.net

import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import java.io.IOException

/** Default cap for a successful JSON/MCP body read; larger bodies are rejected instead of buffered whole in memory. */
const val MAX_BODY_BYTES: Long = 4L * 1024 * 1024

/** Cap for an error-body read: enough for provider error JSON / Retry-After parsing, never a whole 20 MB error page. */
const val MAX_ERROR_BODY_BYTES: Long = 64L * 1024

/** Read at most [maxBytes] bytes as UTF-8; returns null when the body is larger (caller maps that to its own failure). The stream is not drained past the cap. */
internal fun ResponseBody?.readBoundedString(maxBytes: Long = MAX_BODY_BYTES): String? {
    val body = this ?: return ""
    if (body.contentLength() > maxBytes) return null
    val source = body.source()
    val buffer = Buffer()
    var total = 0L
    while (true) {
        val read = source.read(buffer, minOf(8192L, maxBytes + 1 - total))
        if (read == -1L) break
        total += read
        if (total > maxBytes) return null
    }
    return buffer.readUtf8()
}

/** Bounded variant of `body.string().orEmpty()` for non-2xx/error paths: never allocates past [MAX_ERROR_BODY_BYTES]. */
internal fun ResponseBody?.readBoundedErrorString(): String =
    readBoundedString(MAX_ERROR_BODY_BYTES) ?: ""

/** Bounded response-body read used by MCP transports: null body reads as empty, over-cap returns [TooLargeBodyException]. */
internal class TooLargeBodyException : IOException("response body too large")

internal fun Response.readBoundedBodyString(maxBytes: Long = MAX_BODY_BYTES): String {
    val body = this.body ?: return ""
    return body.readBoundedString(maxBytes) ?: throw TooLargeBodyException()
}
