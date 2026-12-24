package com.example.shiina.core.remote

import kotlinx.serialization.json.JsonObject

/**
 * Read-only projections of the phone's saved conversations and runs, separately enabled by its owner.
 *
 * IMP-186: served under the API root (the history routes in [RemoteTaskApi]) and the top-level
 * alias (the history paths, itself lists conversations; see [RemoteEndpoints.handle]). Every
 * answer passes the phone-side enabled switch ([enabled]) and the redaction in the app-side
 * implementation; a disabled switch answers 403, an unknown id 404, and nothing is written.
 */
interface RemoteHistory {
    val enabled: Boolean
    fun conversations(offset: Int, limit: Int): JsonObject
    fun turns(conversation: String, offset: Int, limit: Int): JsonObject?
    fun run(conversation: String, runId: String, offset: Int, limit: Int): JsonObject?
    fun body(conversation: String, runId: String, spanId: String, offset: Int, limit: Int): JsonObject?
}
