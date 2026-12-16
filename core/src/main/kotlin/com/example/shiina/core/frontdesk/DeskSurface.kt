package com.example.shiina.core.frontdesk

/** A report the front desk should speak: [event] is the background task's change, [title] is the short name given to the task at dispatch. */
data class DeskReport(val event: DeskEvent, val title: String)

/**
 * The entry currently connected to the front desk (chat page, voice call, phone call, ...), speaks the report in its own way.
 * Returns false when the entry is offline and nothing was said; throws [kotlinx.coroutines.CancellationException] when interrupted by the user mid-speech.
 */
interface DeskSurface {
    suspend fun deliver(report: DeskReport): Boolean
}

/** Fallback when no entry is online: write back to this conversation and post a notification; implemented by the app layer. */
interface DeskSink {
    suspend fun record(conversationId: String, report: DeskReport)
}
