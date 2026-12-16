package com.example.shiina.core.learn.teach

/**
 * How to continue using on-disk sessions after a process restart.
 *
 * Recording and paused sessions cannot continue recording after a restart; they become stopped.
 * A session already summarising whose draft was not yet stored must go back to summarising and be summarised again: only in the summarising phase may drafts and failure reasons be written,
 * stopping at summarised would leave this demonstration stuck at "could not be written as a draft", and even a written draft would not be shown.
 */
object TeachRecovery {
    fun afterLoad(session: TeachSession): TeachSession = when {
        session.phase == TeachPhase.Recording || session.phase == TeachPhase.Paused ->
            session.copy(phase = TeachPhase.Interrupted)
        session.phase == TeachPhase.Reviewing && session.draftId == null ->
            session.copy(phase = TeachPhase.Drafting)
        else -> session
    }
}
