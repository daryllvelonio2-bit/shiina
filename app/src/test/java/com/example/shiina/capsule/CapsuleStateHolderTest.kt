package com.example.shiina.capsule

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
 * [CapsuleShortcutsPrefs] is SharedPreferences-backed (Android-bound) except
 * for [CapsuleShortcutsPrefs.labelFor] and the slot constants; those pure
 * pieces are asserted in [CapsuleShortcutsPrefsTest] (same package).
 */
class CapsuleStateHolderTest {

    @Before
    fun reset() = resetHolder()

    @After
    fun resetAfter() = resetHolder()

    private fun resetHolder() {
        CapsuleStateHolder.registerActions(null)
        CapsuleStateHolder.publishThread(emptyList())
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
}
