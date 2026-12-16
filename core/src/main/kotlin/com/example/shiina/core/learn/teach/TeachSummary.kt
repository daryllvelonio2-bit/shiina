package com.example.shiina.core.learn.teach

import com.example.shiina.core.learn.skills.PersonalSkill
import kotlinx.coroutines.CancellationException

/**
 * Orchestration of one summarisation: summarise into a skill, write it into awaiting-confirmation.
 *
 * If the user discards this demonstration during summarisation, or has already started a new one, nothing is written -- even a draft the model has returned must not land in awaiting-confirmation,
 * otherwise an unclaimed draft appears in the skill list. The write itself is re-checked by the caller under the same lock against the session,
 * so the two [current] checks here only discover "no need to go further" early (a model call is a cost too).
 */
object TeachSummary {
    sealed interface Outcome {
        /** The draft was written into awaiting-confirmation; [byModel] says whether the body was written by the model. */
        data class Drafted(val draftId: String, val skill: PersonalSkill, val byModel: Boolean) : Outcome

        /** This demonstration still exists, but no usable draft was produced. */
        data object Failed : Outcome

        /** The session was discarded or replaced by a new one; nothing was written. */
        data object Abandoned : Outcome
    }

    /**
     * @param current whether it is still this same demonstration now
     * @param build summarise with the model or locally
     * @param store write into awaiting-confirmation and record in the session; must return false when the session is no longer this one
     * @param newId the new draft's id
     */
    suspend fun run(
        current: () -> Boolean,
        build: suspend () -> TeachDraft.Result?,
        store: (String, TeachDraft.Result) -> Boolean,
        newId: () -> String,
    ): Outcome {
        if (!current()) return Outcome.Abandoned
        val result = try {
            build()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (result == null) return if (current()) Outcome.Failed else Outcome.Abandoned
        if (!current()) return Outcome.Abandoned
        val id = newId()
        val stored = try {
            store(id, result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        return when {
            stored -> Outcome.Drafted(id, result.skill, result.byModel)
            current() -> Outcome.Failed
            else -> Outcome.Abandoned
        }
    }
}
