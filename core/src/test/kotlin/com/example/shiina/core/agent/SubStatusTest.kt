package com.example.shiina.core.agent

import org.junit.Assert.assertEquals
import org.junit.Test

/** IMP-105: pure [SubStatusText] / [SubStatus] formatting. */
class SubStatusTest {

    @Test fun retryingReadsAttemptAndWait() {
        assertEquals("Retrying (1/3) in 2s…", SubStatus.Retrying(1, 3, 2000).text)
        assertEquals("Retrying (2/3) in 5s…", SubStatus.Retrying(attempt = 2, maxAttempts = 3, waitMs = 5000).text)
        // sub-second waits still read as at least 1s so the countdown never lies low
        assertEquals("Retrying (1/3) in 1s…", SubStatus.Retrying(1, 3, 400).text)
    }

    @Test fun retryingWaitShapeGrows() {
        assertEquals("59s", SubStatusText.fmtWait(59_000))
        assertEquals("1m 0s", SubStatusText.fmtWait(60_000))
        assertEquals("1m 5s", SubStatusText.fmtWait(65_000))
        // 0 wait settles to "now" (SubStatusText doc): never a fake "0s" countdown.
        assertEquals("now", SubStatusText.fmtWait(0))
        assertEquals("1s", SubStatusText.fmtWait(1))
    }

    @Test fun subtasksDoneReadsFraction() {
        assertEquals("2/4 subtasks done", SubStatus.SubtasksDone(2, 4).text)
        assertEquals("0/4 subtasks done", SubStatus.SubtasksDone(0, 4).text)
        // unknown total: count alone, never a fake denominator
        assertEquals("3 subtask(s) done", SubStatus.SubtasksDone(3, 0).text)
        assertEquals("3 subtask(s) done", SubStatus.SubtasksDone(3, -1).text)
    }

    @Test fun switchingModelNamesBothSides() {
        assertEquals("Switching to backup…", SubStatus.SwitchingModel("main", "backup").text)
        assertEquals("Switching model…", SubStatus.SwitchingModel("main", null).text)
        assertEquals("Switching model…", SubStatus.SwitchingModel(null, null).text)
    }

    @Test fun rawIsTrimmedOrEmpty() {
        assertEquals("looking…", SubStatus.Raw("looking…").text)
        assertEquals("", SubStatus.Raw("  ").text)
    }
}
