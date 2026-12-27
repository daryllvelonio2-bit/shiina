package com.example.shiina.capsule

import com.example.shiina.core.agent.RunProgress
import com.example.shiina.core.agent.SubStatus
import com.example.shiina.core.agent.TaskState
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * JVM tests for [CapsuleStateHolder] (P171–P180): visual-state publishing,
 * NeedsYou bookkeeping, thread publishing and the guarded dispatchers.
 * The holder is process-wide singleton state over StateFlows, so each test
 * resets it via the public publish/register APIs in setup/teardown.
 *
 * SharedPreferences-backed (Android-bound) except
 * for [CapsuleShortcutsPrefs.labelFor], the slot constants and
 * [CapsuleShortcutsPrefs.normaliseDockSlots]; those pure pieces are
 * asserted in [CapsuleShortcutsPrefsTest] (same package).
 */
class CapsuleStateHolderTest {

    @Before
    fun reset() = resetHolder()

    @After
    fun resetAfter() = resetHolder()

    private fun resetHolder() {
        CapsuleStateHolder.registerActions(null)
        CapsuleStateHolder.clearPendingImage()
        CapsuleStateHolder.publishThread(emptyList())
        CapsuleStateHolder.publishServiceRunning(false)
        CapsuleStateHolder.publishVisualState(CapsuleVisualState.Idle)
        CapsuleStateHolder.publishChipLabel("")
        CapsuleStateHolder.publishTitle("")
        CapsuleStateHolder.publishNeedsYou(null)
        CapsuleStateHolder.clearNeedsYou()
        CapsuleStateHolder.publishNote(null)
    }

    @Test
    fun defaultsAreIdleWithEmptyThreadAndNoActions() {
        assertEquals(CapsuleVisualState.Idle, CapsuleStateHolder.visualState.value)
        assertEquals("", CapsuleStateHolder.chipLabel.value)
        assertEquals(null, CapsuleStateHolder.needsYouReason.value)
        assertEquals("", CapsuleStateHolder.title.value)
        assertEquals(false, CapsuleStateHolder.serviceRunning.value)

        assertTrue(CapsuleStateHolder.thread.value.isEmpty())
        assertEquals(null, CapsuleStateHolder.actions.value)
        assertEquals(null, CapsuleStateHolder.lastNote.value)
    }

    @Test
    fun publishVisualStateChipAndTitleUpdateVerbatim() {
        CapsuleStateHolder.publishVisualState(CapsuleVisualState.Working("Reading mail"))
        assertEquals(CapsuleVisualState.Working("Reading mail"), CapsuleStateHolder.visualState.value)
        CapsuleStateHolder.publishChipLabel("Reading mail…")
        assertEquals("Reading mail…", CapsuleStateHolder.chipLabel.value)
        CapsuleStateHolder.publishTitle("Inbox")
        assertEquals("Inbox", CapsuleStateHolder.title.value)
        CapsuleStateHolder.publishVisualState(CapsuleVisualState.Dot)
        assertEquals(CapsuleVisualState.Dot, CapsuleStateHolder.visualState.value)
        CapsuleStateHolder.publishVisualState(CapsuleVisualState.Closed)
        assertEquals(CapsuleVisualState.Closed, CapsuleStateHolder.visualState.value)
    }

    @Test
    fun publishThreadCopiesAndAppendLineAppends() {
        val lines = mutableListOf(CapsuleLine("user", "hi"))
        CapsuleStateHolder.publishThread(lines)
        lines += CapsuleLine("shiina", "must not leak in")
        assertEquals(listOf(CapsuleLine("user", "hi")), CapsuleStateHolder.thread.value)

        CapsuleStateHolder.appendLine(CapsuleLine("shiina", "hello"))
        assertEquals(
            listOf(CapsuleLine("user", "hi"), CapsuleLine("shiina", "hello")),
            CapsuleStateHolder.thread.value,
        )
    }

    @Test
    fun publishNeedsYouTrimsReasonAndClampsCountToAtLeastOne() {
        CapsuleStateHolder.publishNeedsYou("  Approve the send?  ", count = 3)
        assertEquals("Approve the send?", CapsuleStateHolder.needsYouReason.value)
        assertEquals(CapsuleVisualState.NeedsYou(3), CapsuleStateHolder.visualState.value)

        CapsuleStateHolder.publishNeedsYou("   ", count = 0)
        assertEquals(null, CapsuleStateHolder.needsYouReason.value)
        assertEquals(CapsuleVisualState.NeedsYou(1), CapsuleStateHolder.visualState.value)

        CapsuleStateHolder.publishNeedsYou(null, count = -5)
        assertEquals(CapsuleVisualState.NeedsYou(1), CapsuleStateHolder.visualState.value)
    }

    @Test
    fun clearNeedsYouReturnsToIdleOnlyFromNeedsYou() {
        CapsuleStateHolder.publishNeedsYou("needs you", count = 2)
        CapsuleStateHolder.clearNeedsYou()
        assertEquals(null, CapsuleStateHolder.needsYouReason.value)
        assertEquals(CapsuleVisualState.Idle, CapsuleStateHolder.visualState.value)

        CapsuleStateHolder.publishVisualState(CapsuleVisualState.Working("busy"))
        CapsuleStateHolder.clearNeedsYou()
        assertEquals(CapsuleVisualState.Working("busy"), CapsuleStateHolder.visualState.value)
    }

    @Test
    fun publishNoteTrimsAndClearsOnBlank() {
        CapsuleStateHolder.publishNote("  noted  ")
        assertEquals("noted", CapsuleStateHolder.lastNote.value)
        CapsuleStateHolder.publishNote("   ")
        assertEquals(null, CapsuleStateHolder.lastNote.value)
        CapsuleStateHolder.publishNote("again")
        CapsuleStateHolder.publishNote(null)
        assertEquals(null, CapsuleStateHolder.lastNote.value)
    }

    @Test
    fun unwiredDispatchersLeaveHonestNotesAndFireNothing() {
        CapsuleStateHolder.fireSlotAction("NEW_CHAT")
        assertEquals("Shortcut host not wired yet — nothing opened.", CapsuleStateHolder.lastNote.value)

        CapsuleStateHolder.fireSend("hello")
        assertEquals("Chat host not wired yet — message not sent.", CapsuleStateHolder.lastNote.value)

        CapsuleStateHolder.fireStop()
        assertEquals("Stop host not wired yet — nothing stopped.", CapsuleStateHolder.lastNote.value)

        CapsuleStateHolder.fireOpenFull()
        assertEquals("Open-full host not wired yet.", CapsuleStateHolder.lastNote.value)

        CapsuleStateHolder.fireOpenApp()
        assertEquals("Handoff host not wired yet — open Shiina from the launcher.", CapsuleStateHolder.lastNote.value)

        CapsuleStateHolder.fireSetEnabled(true)
        assertEquals("Capsule service start is not wired yet.", CapsuleStateHolder.lastNote.value)
        CapsuleStateHolder.fireSetEnabled(false)
        assertEquals("Capsule service stop is not wired yet.", CapsuleStateHolder.lastNote.value)
    }

    @Test
    fun fireSetEnabledReportsAcceptanceForHostRollback() {
        // IMP-131: no host callback -> not accepted (tile must not persist ON).
        assertEquals(false, CapsuleStateHolder.fireSetEnabled(true))
        assertEquals(false, CapsuleStateHolder.fireSetEnabled(false))

        val seen = mutableListOf<Boolean>()
        CapsuleStateHolder.registerActions(CapsuleActions(onSetEnabled = { seen += it }))
        assertEquals(true, CapsuleStateHolder.fireSetEnabled(true))
        assertEquals(true, CapsuleStateHolder.fireSetEnabled(false))
        assertEquals(listOf(true, false), seen)

        // A throwing host callback is a rejection, never a crash.
        CapsuleStateHolder.registerActions(
            CapsuleActions(onSetEnabled = { throw IllegalStateException("background start rejected") }),
        )
        assertEquals(false, CapsuleStateHolder.fireSetEnabled(true))
    }

    @Test
    fun serviceRunningDefaultsFalseUntilServicePublishes() {
        assertEquals(false, CapsuleStateHolder.serviceRunning.value)
        CapsuleStateHolder.publishServiceRunning(true)
        assertEquals(true, CapsuleStateHolder.serviceRunning.value)
        CapsuleStateHolder.publishServiceRunning(false)
        assertEquals(false, CapsuleStateHolder.serviceRunning.value)
    }

    @Test
    fun blankSendAndAnswerAreSilentNoOps() {
        var sent: String? = null
        CapsuleStateHolder.registerActions(CapsuleActions(onSend = { sent = it }, onAnswer = { sent = it }))
        CapsuleStateHolder.fireSend("   ")
        CapsuleStateHolder.fireAnswer("")
        assertEquals(null, sent)
        assertEquals(null, CapsuleStateHolder.lastNote.value)
    }

    @Test
    fun wiredDispatchersFireTrimmedTextAndAnswerClearsNeedsYou() {
        val seen = mutableListOf<String>()
        CapsuleStateHolder.registerActions(
            CapsuleActions(
                onSend = { seen += "send:$it" },
                onAnswer = { seen += "answer:$it" },
                onSlotAction = { seen += "slot:$it" },
            ),
        )
        CapsuleStateHolder.fireSend("  hello there ")
        CapsuleStateHolder.fireSlotAction("TEACH")
        CapsuleStateHolder.publishNeedsYou("which one?", count = 1)
        CapsuleStateHolder.fireAnswer("  the first ")
        assertEquals(listOf("send:hello there", "slot:TEACH", "answer:the first"), seen)
        assertEquals(CapsuleVisualState.Idle, CapsuleStateHolder.visualState.value)
        assertEquals(null, CapsuleStateHolder.needsYouReason.value)
    }

    @Test
    fun dismissNeedsYouUnwiredKeepsStateWiredClearsIt() {
        CapsuleStateHolder.publishNeedsYou("pick one")
        CapsuleStateHolder.fireDismissNeedsYou()
        assertEquals("Dismiss host not wired yet — still needs you.", CapsuleStateHolder.lastNote.value)
        assertEquals(CapsuleVisualState.NeedsYou(1), CapsuleStateHolder.visualState.value)

        var dismissed = false
        CapsuleStateHolder.registerActions(CapsuleActions(onDismissNeedsYou = { dismissed = true }))
        CapsuleStateHolder.fireDismissNeedsYou()
        assertTrue(dismissed)
        assertEquals(CapsuleVisualState.Idle, CapsuleStateHolder.visualState.value)
    }

    @Test
    fun openFullFallsBackToOnOpenApp() {
        var opened = 0
        CapsuleStateHolder.registerActions(CapsuleActions(onOpenApp = { opened++ }))
        CapsuleStateHolder.fireOpenFull()
        assertEquals(1, opened)

        CapsuleStateHolder.registerActions(
            CapsuleActions(onOpenFull = { opened += 10 }, onOpenApp = { opened += 100 }),
        )
        CapsuleStateHolder.fireOpenFull()
        assertEquals(11, opened)
    }

    @Test
    fun registerActionsNullUnwiresEverything() {
        var fired = false
        CapsuleStateHolder.registerActions(CapsuleActions(onStop = { fired = true }))
        CapsuleStateHolder.registerActions(null)
        assertNull(CapsuleStateHolder.actions.value)
        CapsuleStateHolder.fireStop()
        assertTrue(!fired)
    }

    @Test
    fun visualStateDataClassesCarryDefaults() {
        assertEquals("", CapsuleVisualState.Working().label)
        assertEquals(1, CapsuleVisualState.NeedsYou().count)
    }

    // --- P177/P178 capture seams ---

    @Test
    fun pendingImageDefaultsNullPublishesAndClears() {
        assertNull(CapsuleStateHolder.pendingImage.value)
        val staged = CapsulePendingImage(filePath = "/tmp/region-1.jpg", width = 640, height = 480, region = true)
        CapsuleStateHolder.publishPendingImage(staged)
        assertEquals(staged, CapsuleStateHolder.pendingImage.value)
        CapsuleStateHolder.publishPendingImage(CapsulePendingImage(filePath = "/tmp/screen-2.jpg"))
        assertEquals("/tmp/screen-2.jpg", CapsuleStateHolder.pendingImage.value?.filePath)
        CapsuleStateHolder.clearPendingImage()
        assertNull(CapsuleStateHolder.pendingImage.value)
        val blank = CapsulePendingImage()
        assertNull(blank.filePath)
        assertNull(blank.bitmap)
        assertEquals(0, blank.width)
        assertTrue(!blank.region)
    }

    @Test
    fun captureRequestsWithoutHostCallbackNoteHonestlyAndEmitNothing() = kotlinx.coroutines.test.runTest {
        CapsuleStateHolder.requestRegionCapture()
        assertEquals("Screen capture is not wired yet — nothing captured.", CapsuleStateHolder.lastNote.value)
        CapsuleStateHolder.requestAskAboutScreen()
        assertEquals("Screen capture is not wired yet — nothing captured.", CapsuleStateHolder.lastNote.value)
        val emitted = mutableListOf<CapsuleCaptureKind>()
        val job = launch { CapsuleStateHolder.captureRequests.collect { emitted += it } }
        testScheduler.runCurrent()
        CapsuleStateHolder.requestRegionCapture()
        testScheduler.runCurrent()
        job.cancel()
        assertTrue(emitted.isEmpty())
        assertEquals(null, CapsuleStateHolder.captureScreen())
    }

    @Test
    fun captureRequestsWithHostCallbackEmitKindsAndInvokeShot() = kotlinx.coroutines.test.runTest {
        var shotCalls = 0
        CapsuleStateHolder.registerActions(
            CapsuleActions(
                onCaptureScreen = {
                    shotCalls++
                    CapsuleCaptureShot.Secure
                },
            ),
        )
        val emitted = mutableListOf<CapsuleCaptureKind>()
        val job = launch { CapsuleStateHolder.captureRequests.collect { emitted += it } }
        testScheduler.runCurrent()
        CapsuleStateHolder.requestRegionCapture()
        // Let the collector consume Region before the next request: the
        // holder's SharedFlow has buffer capacity 1 (CapsuleStateHolder.kt:174),
        // so a second tryEmit before consumption would be dropped.
        testScheduler.runCurrent()
        CapsuleStateHolder.requestAskAboutScreen()
        testScheduler.runCurrent()
        assertEquals(listOf(CapsuleCaptureKind.Region, CapsuleCaptureKind.FullScreen), emitted)
        assertEquals(CapsuleCaptureShot.Secure, CapsuleStateHolder.captureScreen())
        assertEquals(1, shotCalls)
        job.cancel()
    }

    @Test
    fun sendWithImageWithoutImageOrHostKeepsImageAndNotes() {
        assertTrue(!CapsuleStateHolder.fireSendWithImage("look"))
        assertEquals("No captured image to send.", CapsuleStateHolder.lastNote.value)

        val staged = CapsulePendingImage(filePath = "/tmp/region-1.jpg", width = 10, height = 20, region = true)
        CapsuleStateHolder.publishPendingImage(staged)
        assertTrue(!CapsuleStateHolder.fireSendWithImage("look"))
        assertEquals("Image send is not wired yet — image kept, nothing sent.", CapsuleStateHolder.lastNote.value)
        assertEquals(staged, CapsuleStateHolder.pendingImage.value)
    }

    // IMP-168: live ring fraction mapping. Replay uses (step-1)/total
    // (step N in flight = N-1 finished), Task uses done/total; anything
    // without an honest quantity (plain model step, Batch, Waiting,
    // non-Running states) maps to null so the ring spins, never guesses.
    @Test
    fun progressFractionMapsReplayAndTaskQuantities() {
        assertEquals(
            0.25f,
            CapsuleStateHolder.progressFraction(
                TaskState.Running(step = 2, note = "", progress = RunProgress.Replay(step = 2, total = 4)),
            ),
        )
        assertEquals(
            0.5f,
            CapsuleStateHolder.progressFraction(
                TaskState.Running(step = 1, note = "", progress = RunProgress.Task(name = "List", done = 1, total = 2, boundary = null)),
            ),
        )
        assertNull(
            CapsuleStateHolder.progressFraction(TaskState.Running(step = 1, note = "")),
        )
        assertNull(
            CapsuleStateHolder.progressFraction(
                TaskState.Running(step = 1, note = "", progress = RunProgress.Task(name = "List", done = null, total = null, boundary = null)),
            ),
        )
        assertNull(
            CapsuleStateHolder.progressFraction(
                TaskState.Running(step = 1, note = "", progress = RunProgress.Batch(steps = 3)),
            ),
        )
        assertNull(CapsuleStateHolder.progressFraction(TaskState.Idle))
    }

    // IMP-168 verify: IMP-105 subtask drain is an honest fraction,
    // zero-total Replay and over-100% Task quantities clamp/null honestly.
    @Test
    fun progressFractionMapsSubtasksAndClamps() {
        assertEquals(
            0.5f,
            CapsuleStateHolder.progressFraction(
                TaskState.Running(step = 1, note = "", subStatus = SubStatus.SubtasksDone(done = 1, total = 2)),
            ),
        )
        assertNull(
            CapsuleStateHolder.progressFraction(
                TaskState.Running(step = 1, note = "", subStatus = SubStatus.SubtasksDone(done = 1, total = 0)),
            ),
        )
        assertNull(
            CapsuleStateHolder.progressFraction(
                TaskState.Running(step = 1, note = "", progress = RunProgress.Replay(step = 1, total = 0)),
            ),
        )
        assertEquals(
            1f,
            CapsuleStateHolder.progressFraction(
                TaskState.Running(step = 1, note = "", progress = RunProgress.Task(name = "List", done = 3, total = 2, boundary = null)),
            ),
        )
        assertEquals(
            0f,
            CapsuleStateHolder.progressFraction(
                TaskState.Running(step = 1, note = "", progress = RunProgress.Task(name = "List", done = -1, total = 2, boundary = null)),
            ),
        )
        assertEquals(
            0f,
            CapsuleStateHolder.progressFraction(
                TaskState.Running(step = 1, note = "", progress = RunProgress.Replay(step = 1, total = 4)),
            ),
        )
    }

    @Test
    fun sendWithImageWiredConsumesImageAndPassesTrimmedText() {
        val staged = CapsulePendingImage(filePath = "/tmp/screen-1.jpg", width = 30, height = 40)
        CapsuleStateHolder.publishPendingImage(staged)
        var seenText: String? = null
        var seenImage: CapsulePendingImage? = null
        CapsuleStateHolder.registerActions(
            CapsuleActions(onSendImage = { text, image -> seenText = text; seenImage = image }),
        )
        assertTrue(CapsuleStateHolder.fireSendWithImage("  what is this? "))
        assertEquals("what is this?", seenText)
        assertEquals(staged, seenImage)
        assertNull(CapsuleStateHolder.pendingImage.value)

        // Empty text is a deliberate image-only send.
        CapsuleStateHolder.publishPendingImage(staged)
        assertTrue(CapsuleStateHolder.fireSendWithImage("   "))
        assertEquals("", seenText)
        assertNull(CapsuleStateHolder.pendingImage.value)
    }

    // IMP-137: on an unhandled run exception the capsule returns to
    // Idle with the error as a note — never stuck orange in NeedsYou.
    // (ChatLoopRunner catch path: clearNeedsYou + Idle + publishNote;
    // teardownRun clears NeedsYou again unconditionally.)
    @Test
    fun exceptionDowngradeReturnsToIdleWithErrorNote() {
        CapsuleStateHolder.publishNeedsYou("Confirm an action to continue.")
        assertEquals(CapsuleVisualState.NeedsYou(1), CapsuleStateHolder.visualState.value)
        // The exception-path sequence.
        CapsuleStateHolder.clearNeedsYou()
        CapsuleStateHolder.publishVisualState(CapsuleVisualState.Idle)
        CapsuleStateHolder.publishNote("Model request failed.")
        // Teardown re-clears (idempotent): still Idle, note preserved.
        CapsuleStateHolder.clearNeedsYou()
        assertEquals(CapsuleVisualState.Idle, CapsuleStateHolder.visualState.value)
        assertNull(CapsuleStateHolder.needsYouReason.value)
        assertEquals("Model request failed.", CapsuleStateHolder.lastNote.value)
    }
}
