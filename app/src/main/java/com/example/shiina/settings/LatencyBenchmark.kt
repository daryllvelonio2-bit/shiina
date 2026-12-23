package com.example.shiina.settings

import com.example.shiina.core.model.Author
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.StreamingChatModel
import kotlinx.coroutines.CancellationException

/**
 * IMP-193 real TTFT probe over one saved provider/model. Uses streaming
 * when the adapter supports it (first visible text = TTFT); otherwise
 * times complete(). Failures carry ProviderModelFactory.probeReason,
 * never invented numbers. Nothing is saved by probing.
 */
object LatencyBenchmark {

    suspend fun measure(
        provider: StoredProvider,
        model: String,
        build: (StoredProvider, String) -> com.example.shiina.core.model.ChatModel =
            { p, m -> ProviderModelFactory.build(p, m) },
        nowMs: () -> Long = { System.currentTimeMillis() },
    ): FallbackChainBuilder.Measured {
        val m = model.trim()
        if (m.isBlank()) return FallbackChainBuilder.Measured(provider, model, error = "blank model")
        return try {
            val chat = build(provider, m)
            val messages = listOf(Message(Role.User, listOf(Part.Text("Reply with ok.")), Author.User))
            val started = nowMs()
            var firstAt: Long? = null
            if (chat is StreamingChatModel) {
                chat.completeStreaming("Reply with the single word ok.", messages, emptyList()) { text ->
                    if (firstAt == null && text.isNotBlank()) firstAt = nowMs()
                }
            } else {
                chat.complete("Reply with the single word ok.", messages, emptyList())
                firstAt = nowMs()
            }
            FallbackChainBuilder.Measured(provider, m, ttftMs = ((firstAt ?: nowMs()) - started).coerceAtLeast(0L))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            FallbackChainBuilder.Measured(provider, m, error = ProviderModelFactory.probeReason(e))
        }
    }

    suspend fun measureAll(
        picks: List<Pair<StoredProvider, String>>,
        build: (StoredProvider, String) -> com.example.shiina.core.model.ChatModel =
            { p, m -> ProviderModelFactory.build(p, m) },
    ): List<FallbackChainBuilder.Measured> = picks.map { (p, m) -> measure(p, m, build) }
}
