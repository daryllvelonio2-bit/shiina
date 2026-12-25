package com.example.shiina.companion

import com.example.shiina.core.agent.DeskTurn
import com.example.shiina.core.agent.FailKind
import com.example.shiina.core.agent.GeneratedAudio
import com.example.shiina.core.agent.GeneratedPhoto
import com.example.shiina.core.agent.GeneratedVideo
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.agent.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test/**
 * IMP-153 JVM tests for the pure file/state seams of [ChatRemoteTasks]:
 * which stored-turn media belongs to a remote record, which workspace
 * out/ files are new vs the dispatch snapshot, and the terminal state
 * derived from stored turns. These are the paths that must keep working
 * after a chat switch (no live card, no open conversation).
 */
class ChatRemoteTasksPureTest {

    private fun turn(
        userText: String = "",
        outcome: String = "",
        status: String = DeskTurn.STATUS,
        remoteTaskId: String? = null,
        deskTasks: List<String> = emptyList(),
        outcomeSystemType: String? = null,
        note: String? = null,
        photos: List<GeneratedPhoto> = emptyList(),
        audios: List<GeneratedAudio> = emptyList(),
        videos: List<GeneratedVideo> = emptyList(),
    ) = Turn(
        userText = userText,
        outcome = outcome,
        status = status,
        note = note,
        remoteTaskId = remoteTaskId,
        deskTasks = deskTasks,
        outcomeSystemType = outcomeSystemType,
        photos = photos,
        audios = audios,
        videos = videos,
    )

    private val photoA = GeneratedPhoto("/workspace/out/images/a.jpg")
    private val photoB = GeneratedPhoto("/workspace/out/images/b.jpg")
    private val audioA = GeneratedAudio("/workspace/out/audio/a.mp3")
    private val videoA = GeneratedVideo("/workspace/out/video/a.mp4")

    @Test
    fun recordTurnPathsIncludesPhotosAudiosVideosOfDispatchedReportOnly() {
        val turns = listOf(
            // Desk turn that dispatched the task (stamped IMP-153).
            turn(
                userText = "make a cat picture",
                outcome = "on it",
                remoteTaskId = "rec-1",
                deskTasks = listOf("task-1"),
            ),
            // Report turn for that task carrying the generated media.
            turn(
                outcome = "here is your cat",
                status = DeskTurn.REPORT_STATUS,
                deskTasks = listOf("task-1"),
                outcomeSystemType = "succeeded",
                photos = listOf(photoA),
                audios = listOf(audioA),
                videos = listOf(videoA),
            ),
            // A neighbour's report (different task) must never leak in.
            turn(
                outcome = "unrelated",
                status = DeskTurn.REPORT_STATUS,
                deskTasks = listOf("task-9"),
                outcomeSystemType = "succeeded",
                photos = listOf(photoB),
            ),
        )
        assertEquals(
            listOf(photoA.path, audioA.path, videoA.path),
            ChatRemoteTasks.Pure.recordTurnPaths("rec-1", "task-1", turns),
        )
    }

    @Test
    fun recordTurnPathsMatchesByPinnedTaskEvenWithoutDeskStamp() {
        // Older turns written before the stamp existed: the pinned task id
        // on the report turn is enough (the deskTasks link).
        val turns = listOf(
            turn(
                outcome = "done",
                status = DeskTurn.REPORT_STATUS,
                deskTasks = listOf("task-7"),
                outcomeSystemType = "succeeded",
                photos = listOf(photoA),
            ),
        )
        assertEquals(
            listOf(photoA.path),
            ChatRemoteTasks.Pure.recordTurnPaths("rec-x", "task-7", turns),
        )
        // Wrong pinned id -> nothing (never another task's files).
        assertEquals(
            emptyList<String>(),
            ChatRemoteTasks.Pure.recordTurnPaths("rec-x", "task-8", turns),
        )
    }

    @Test
    fun recordTurnPathsDedupesAndKeepsStoredOrder() {
        val turns = listOf(
            turn(
                remoteTaskId = "rec-1",
                deskTasks = listOf("task-1"),
                photos = listOf(photoA),
            ),
            turn(
                status = DeskTurn.REPORT_STATUS,
                deskTasks = listOf("task-1"),
                outcomeSystemType = "succeeded",
                photos = listOf(photoA, photoB),
                audios = listOf(audioA),
            ),
        )
        assertEquals(
            listOf(photoA.path, photoB.path, audioA.path),
            ChatRemoteTasks.Pure.recordTurnPaths("rec-1", "task-1", turns),
        )
    }

    @Test
    fun recordTurnPathsIncludesMediaOfFailedAndCancelledReports() {
        // IMP-153 (remainder): noticeReport / finishTaskFailed now persist
        // the session's generated media onto the failed report turn, so a
        // photo/audio/video from a run that ended failed/cancelled stays
        // downloadable after a chat switch (no live session needed).
        val failed = listOf(
            turn(
                userText = "draw a cat",
                outcome = "",
                remoteTaskId = "rec-1",
                deskTasks = listOf("task-1"),
            ),
            turn(
                outcome = "Not finished\nmodel down",
                status = DeskTurn.REPORT_STATUS,
                deskTasks = listOf("task-1"),
                outcomeSystemType = "failed",
                photos = listOf(photoA),
                audios = listOf(audioA),
                videos = listOf(videoA),
            ),
        )
        assertEquals(
            listOf(photoA.path, audioA.path, videoA.path),
            ChatRemoteTasks.Pure.recordTurnPaths("rec-1", "task-1", failed),
        )

        val cancelled = listOf(
            turn(
                outcome = "Cancelled",
                status = DeskTurn.REPORT_STATUS,
                deskTasks = listOf("task-1"),
                outcomeSystemType = "cancelled",
                photos = listOf(photoB),
            ),
        )
        assertEquals(
            listOf(photoB.path),
            ChatRemoteTasks.Pure.recordTurnPaths("rec-1", "task-1", cancelled),
        )
    }

    @Test
    fun newOutPathsReportsNewAndSizeChangedOnly() {
        val before = mapOf(
            "/workspace/out/images/old.jpg" to 100L,
            "/workspace/out/images/changed.png" to 10L,
            "/workspace/out/audio/gone.mp3" to 5L,
        )
        val current = mapOf(
            "/workspace/out/images/old.jpg" to 100L,
            "/workspace/out/images/changed.png" to 42L,
            "/workspace/out/images/new.jpg" to 7L,
        )
        assertEquals(
            listOf("/workspace/out/images/changed.png", "/workspace/out/images/new.jpg"),
            ChatRemoteTasks.Pure.newOutPaths(before, current),
        )
        // Empty snapshot (fresh conversation): everything currently out/ is new.
        assertEquals(
            current.keys.sorted(),
            ChatRemoteTasks.Pure.newOutPaths(emptyMap(), current),
        )
    }

    @Test
    fun terminalOfRecordSettlesDeskOnlySuccessAndFailure() {
        val ok = listOf(
            turn(userText = "hello", outcome = "hi there", remoteTaskId = "rec-1"),
        )
        assertEquals(
            TaskState.Succeeded(answer = "hi there"),
            ChatRemoteTasks.Pure.terminalOfRecord("rec-1", null, ok),
        )
        assertEquals(
            "hi there",
            ChatRemoteTasks.Pure.outcomeOfRecord("rec-1", null, ok),
        )

        val failed = listOf(
            turn(
                userText = "hello",
                outcome = "Not finished\nboom",
                note = "boom",
                remoteTaskId = "rec-1",
            ),
        )
        assertTrue(
            ChatRemoteTasks.Pure.terminalOfRecord("rec-1", null, failed) is TaskState.Failed,
        )
        assertNull(ChatRemoteTasks.Pure.outcomeOfRecord("rec-1", null, failed))
    }

    @Test
    fun terminalOfRecordWaitsForDispatchedTaskReport() {
        val running = listOf(
            turn(
                userText = "draw a cat",
                outcome = "",
                remoteTaskId = "rec-1",
                deskTasks = listOf("task-1"),
            ),
        )
        // Dispatched but no report yet: still unsettled (never a fake success).
        assertNull(ChatRemoteTasks.Pure.terminalOfRecord("rec-1", "task-1", running))

        val done = running + turn(
            outcome = "a cat, as requested",
            status = DeskTurn.REPORT_STATUS,
            deskTasks = listOf("task-1"),
            outcomeSystemType = "succeeded",
            photos = listOf(photoA),
        )
        assertEquals(
            TaskState.Succeeded(answer = "a cat, as requested"),
            ChatRemoteTasks.Pure.terminalOfRecord("rec-1", "task-1", done),
        )

        val failed = running + turn(
            outcome = "Not finished\nmodel down",
            status = DeskTurn.REPORT_STATUS,
            deskTasks = listOf("task-1"),
            outcomeSystemType = "failed",
        )
        val failedState = ChatRemoteTasks.Pure.terminalOfRecord("rec-1", "task-1", failed)
        assertTrue(failedState is TaskState.Failed)
        assertEquals(FailKind.Model, (failedState as TaskState.Failed).kind)

        val cancelled = running + turn(
            outcome = "Cancelled",
            status = DeskTurn.REPORT_STATUS,
            deskTasks = listOf("task-1"),
            outcomeSystemType = "cancelled",
        )
        assertEquals(
            TaskState.Cancelled,
            ChatRemoteTasks.Pure.terminalOfRecord("rec-1", "task-1", cancelled),
        )
    }

    @Test
    fun terminalOfRecordIgnoresOtherRecordsTurns() {
        val turns = listOf(
            turn(userText = "theirs", outcome = "their answer", remoteTaskId = "rec-9"),
        )
        assertNull(ChatRemoteTasks.Pure.terminalOfRecord("rec-1", null, turns))
        assertNull(ChatRemoteTasks.Pure.terminalOfRecord("rec-1", "task-1", turns))
    }
}
