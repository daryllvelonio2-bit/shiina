package com.example.shiina.core.run.record

/**
 * Reads already-stored run records (read-only): the summary (run.json) and events (events.jsonl).
 * Records are redacted and truncated before they are written to disk, and read back as-is.
 * Returns null / an empty list (and never throws) when the record has been cleared, the id is
 * unknown, or it cannot be read. Implemented on the app side over the stored records.
 */
interface RunRecords {
    suspend fun summary(runId: String): RunSummary?
    suspend fun events(runId: String): List<RunEvent>
}
