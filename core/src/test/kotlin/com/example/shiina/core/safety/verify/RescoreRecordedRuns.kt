package com.example.shiina.core.safety.verify

import com.example.shiina.core.run.record.RunEvent
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId

/**
 * Offline rescore: re-check recorded runs with the current [Grounding] (no model call). Skipped when no directory is set.
 *
 *   SHIINA_RESCORE_DIR=/path/to/runs ./gradlew :core:test --tests '*RescoreRecordedRuns*' --rerun
 *
 * Walks the directory recursively for every events.jsonl; for each check (a verifier event) the answer is taken via [RecordedVerifications] from the finish it checked (either order),
 * the evidence is every screen text read before the check plus every string in the tool results (excluding that finish's own), and relative dates are converted at the moment of that check
 * (time zone from SHIINA_RESCORE_ZONE, the machine's own when unset). Results go to <dir>/rescore.tsv: the run, the verdict and reason then, the fallback verdict now, the facts not found.
 */
class RescoreRecordedRuns {
    @Test fun rescore() {
        val dir = (System.getenv("SHIINA_RESCORE_DIR") ?: System.getProperty("shiina.rescore.dir"))?.let(::File)
        assumeTrue("SHIINA_RESCORE_DIR not set", dir != null && dir.isDirectory)
        val zone = System.getenv("SHIINA_RESCORE_ZONE")?.let(ZoneId::of) ?: ZoneId.systemDefault()
        val rows = mutableListOf("run\tthen\tthen_reason\tnow\tnot_found")
        dir!!.walk().filter { it.name == "events.jsonl" }.sorted().forEach { f ->
            val events = f.readLines().mapNotNull { runCatching { RunEvent.decode(it) }.getOrNull() }
            val goal = events.filterIsInstance<RunEvent.TaskStarted>().firstOrNull()?.goal.orEmpty()
            for ((i, fi) in RecordedVerifications.pairs(events)) {
                val e = events[i] as RunEvent.Verifier
                val answer = RecordedVerifications.answer(events, fi) ?: continue
                val g = Grounding.check(goal, answer, RecordedVerifications.sources(events, i, fi),
                    java.time.Instant.ofEpochMilli(e.atMs).atZone(zone).toLocalDate())
                val now = when (g.found) { true -> "found"; false -> "not_found"; null -> "nothing_checkable" }
                val thenReason = RecordedVerifications.arg(e.detailJson, "reason").orEmpty()
                rows += listOf(f.parentFile.name, e.verdict, thenReason, now, g.unmatched.joinToString(" | ") { "${it.kind}:${it.text}" })
                    .joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') }
            }
        }
        File(dir, "rescore.tsv").writeText(rows.joinToString("\n") + "\n")
        println(rows.joinToString("\n"))
    }
}
