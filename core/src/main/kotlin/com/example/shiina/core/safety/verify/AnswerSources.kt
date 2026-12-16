package com.example.shiina.core.safety.verify

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

/**
 * One source of an answer: points back to one observation in the evidence ledger([obsId], see [com.example.shiina.core.screen.observation.Observation.id]),
 * whatever it is (a screen, a page, a file, a chunk of command output, a reply).
 * [kind] is the observation's kind([com.example.shiina.core.screen.observation.ObsKind.wire];in old records it was screen / web / app_ai / output / fact);
 * [source] is the capability that provided it (absent in old records); [place] is where it was read (app package name, "site domain" or URL, command or file), [title] is that page's own title;
 * [step] is the step it was read at; [mediaIds] are the saved screen ids of that step (empty when none).
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class AnswerSource(
    @JsonNames("entryId") val obsId: Int, val kind: String, val place: String?, val title: String?, val step: Int,
    val mediaIds: List<Int> = emptyList(), val source: String? = null,
)

/** An answer's sources are found by code, not written by the model: the observations in the evidence ledger whose facts match the answer. */
object AnswerSources {
    /** At most this many sources are listed. */
    const val MAX = 6

    /**
     * [media] maps each step to its saved screen ids (step -> ids). When the answer has matching facts, list those observations;
     * when the answer has no checkable fact (e.g. "Bluetooth turned on"), use the last observation, where the result the answer speaks of was found. Empty when nothing was ever read.
     */
    fun of(ledger: EvidenceLedger, goal: String, answer: String, media: Map<Int, List<Int>>): List<AnswerSource> {
        val hits = ledger.supporting(goal, answer).ifEmpty { listOfNotNull(ledger.all.lastOrNull()) }
        return hits.map { AnswerSource(it.id, it.kind.wire, it.where, it.title, it.step, media[it.step].orEmpty(), it.source) }
            .takeLast(MAX)
    }
}
