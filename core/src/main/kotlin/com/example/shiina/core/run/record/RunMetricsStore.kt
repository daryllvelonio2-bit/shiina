package com.example.shiina.core.run.record

import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * One summary ([RunMetrics]) per run, one JSON object per line in [file], most recent [keep] kept; run records keep only the last 30 runs,
 * summaries are not cleaned along with them, so statistics cover more runs. Written at run finish, and topped up after the post-answer outcome judgment ([update]).
 * Unreadable lines are skipped, a wholly corrupt file counts as empty; writes go to a temp file then replace, and a failed write loses only this once.
 *
 * One instance per file, held for the whole process (the app root owns it; callers ask for it by context instead of
 * constructing their own): reads and writes serialize on this instance's own lock. Two instances on the same file
 * would each keep their own lock, which is why nothing constructs one per page or per run any more.
 */
class RunMetricsStore(private val file: File, private val keep: Int = DEFAULT_KEEP) {
    init { require(keep > 0) { "keep must be positive" } }

    private val lock = Any()

    /** Oldest first. */
    fun all(): List<RunMetrics> = synchronized(lock) { read() }

    /**
     * Summaries for these runs, by run id; runs without one are absent. Only lines containing these ids are parsed (ids re-checked after parsing),
     * instead of parsing the whole file (at most [keep] entries).
     */
    fun byIds(runIds: Set<String>): Map<String, RunMetrics> = synchronized(lock) {
        val ids = runIds.filter { it.isNotEmpty() }
        if (ids.isEmpty() || !file.isFile) return@synchronized emptyMap()
        val lines = runCatching { file.readLines() }.getOrDefault(emptyList())
        lines.asSequence()
            .filter { line -> ids.any { line.contains(it) } }
            .mapNotNull { runCatching { JSON.decodeFromString(RunMetrics.serializer(), it) }.getOrNull() }
            .filter { it.runId in runIds }
            .associateBy { it.runId }
    }

    /** The most recent [n] (oldest first); all when [n] is null. */
    fun recent(n: Int?): List<RunMetrics> = all().let { if (n == null) it else it.takeLast(n) }

    /** Record one; an existing one for the same run is replaced. */
    fun append(m: RunMetrics) = synchronized(lock) {
        write(read().filter { m.runId.isEmpty() || it.runId != m.runId } + m)
    }

    /** Revise one run's summary; no-op when there is none. */
    fun update(runId: String, change: (RunMetrics) -> RunMetrics) = synchronized(lock) {
        val list = read()
        if (list.none { it.runId == runId }) return@synchronized
        write(list.map { if (it.runId == runId) change(it) else it })
    }

    private fun read(): List<RunMetrics> {
        if (!file.isFile) return emptyList()
        val lines = runCatching { file.readLines() }.getOrDefault(emptyList())
        return lines.filter { it.isNotBlank() }.mapNotNull { runCatching { JSON.decodeFromString(RunMetrics.serializer(), it) }.getOrNull() }
    }

    private fun write(list: List<RunMetrics>) {
        runCatching {
            file.parentFile?.mkdirs()
            AtomicFiles.write(file, list.takeLast(keep).joinToString("") { JSON.encodeToString(RunMetrics.serializer(), it) + "\n" }, durable = false)
        }
    }

    companion object {
        const val DEFAULT_KEEP = 500
        const val FILE_NAME = "run-metrics.jsonl"
        val JSON = ShiinaJson.lenientKeys

        /** Exported for human analysis: one JSON array, oldest first. */
        fun export(list: List<RunMetrics>): String = EXPORT.encodeToString(ListSerializer(RunMetrics.serializer()), list)

        private val EXPORT = ShiinaJson.encodeDefaults
    }
}
