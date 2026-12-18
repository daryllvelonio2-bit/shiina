package com.example.shiina.channels

import com.example.shiina.chat.channelAssistantsFromTurns
import com.example.shiina.core.agent.Turn
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * JVM tests for [channelAssistantsFromTurns]: the stored-outcome derivation
 * behind background channel delivery. A channel turn that runs while its
 * conversation is NOT open produces no live bubbles — its reply reaches the
 * channel only through these stored outcomes, keyed stably so the baseline
 * captured at send time matches the settled read.
 */
class ChannelBackgroundSnapshotTest {

    @Test
    fun storedOutcomesInOrderKeyedByRunId() {
        val assistants = channelAssistantsFromTurns(
            listOf(
                Turn(userText = "hi", outcome = "Hello!", status = "succeeded", runId = "run-1", atMs = 10L),
                Turn(userText = "again", outcome = "Still here.", status = "succeeded", runId = "run-2", atMs = 20L),
            )
        )
        assertEquals(listOf("run-1" to "Hello!", "run-2" to "Still here."), assistants)
    }

    @Test
    fun pendingAndBlankOutcomeTurnsAreExcluded() {
        val assistants = channelAssistantsFromTurns(
            listOf(
                Turn(userText = "hi", outcome = "", status = "unverified", runId = null, atMs = 10L),
                Turn(userText = "", outcome = "  ", status = "succeeded", runId = "run-blank", atMs = 20L),
                Turn(userText = "", outcome = "Task answer.", status = "succeeded", runId = "run-3", atMs = 30L),
            )
        )
        assertEquals(listOf("run-3" to "Task answer."), assistants)
    }

    @Test
    fun missingRunIdFallsBackToIndexAndTimestamp() {
        val assistants = channelAssistantsFromTurns(
            listOf(
                Turn(userText = "hi", outcome = "", status = "unverified", runId = null, atMs = 10L),
                Turn(userText = "hi", outcome = "No run id.", status = "succeeded", runId = null, atMs = 42L),
                Turn(userText = "hi", outcome = "Blank run id.", status = "succeeded", runId = " ", atMs = 43L),
            )
        )
        assertEquals(
            listOf("turn-1-42" to "No run id.", "turn-2-43" to "Blank run id."),
            assistants,
        )
    }
}
