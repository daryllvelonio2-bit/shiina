package com.example.shiina.core.model

import okhttp3.Request
import java.util.UUID

/**
 * The session id a conversation shows to the outside: every request in the same conversation (main model, vision, lightweight, titling, verification, intent judging, post-stop summary) uses the same one,
 * so the provider routes requests to one place and reuses the prompt cache. Derived from the conversation id (UUID v3, irreversible); the conversation id itself is never sent out.
 * Requests belonging to no conversation (connection tests, listing models) each use a fresh id from [fresh].
 */
@JvmInline
value class ModelSession(val id: String) {
    companion object {
        fun of(conversationId: String): ModelSession =
            ModelSession(UUID.nameUUIDFromBytes("shiina-conversation:$conversationId".toByteArray()).toString())

        fun fresh(): ModelSession = ModelSession(UUID.randomUUID().toString())
    }
}

/** Headers sent with every request to a model service; each adapter adds the Key header itself. */
object ClientHeaders {
    /**
     * [userAgent] identifies the Shiina version (supplied by the App; core does not hardcode a version); [sessionHeader] is the header name the provider declares for the session id,
     * and when none is declared (null or empty) no session id is sent.
     */
    fun of(userAgent: String, sessionHeader: String?, session: ModelSession): Map<String, String> = buildMap {
        put("User-Agent", userAgent)
        if (!sessionHeader.isNullOrBlank()) put(sessionHeader.trim(), session.id)
    }
}

internal fun Request.Builder.withHeaders(headers: Map<String, String>): Request.Builder =
    apply { headers.forEach { (k, v) -> headerOrReject(k, v) } }
