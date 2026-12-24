package com.example.shiina.capsule

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * JVM tests for the pure half of [CapsuleShortcutsPrefs]: the slot constants
 * and [CapsuleShortcutsPrefs.labelFor]. Slot load/save/move need
 * SharedPreferences (Android-bound); the pad/truncate normalisation inside
 * them is asserted through the instrumented harness instead — it is not
 * reachable without a Context fake, and faking Android is out of scope.
 *
 * JVM-safety note: [CapsuleShortcutsPrefs] object init only builds the
 * fixed-slot list; no android.jar stub is called by the members tested.
 *
 * #82 note: the capsule-enabled delegate ([SettingsPrefs.getFloatingCapsule]
 * -> capsule prefs + document mirror reconciliation) is Context-bound, so
 * it has no JVM test here; the pure mirror contract lives in
 * SettingsPrefsTest.floatingCapsuleMirrorRoundTripsAndDefaultsOff.
 */
class CapsuleShortcutsPrefsTest {

    @Test
    fun slotConstantsAreStableIds() {
        assertEquals(4, CapsuleShortcutsPrefs.SLOT_COUNT)
        assertEquals(4, CapsuleShortcutsPrefs.DOCK_SLOT_COUNT)
        assertEquals("SAVED_TASK:", CapsuleShortcutsPrefs.SAVED_TASK_PREFIX)
        assertEquals("NEW_CHAT", CapsuleShortcutsPrefs.SLOT_NEW_CHAT)
        assertEquals("VOICE_CALL", CapsuleShortcutsPrefs.SLOT_VOICE_CALL)
        assertEquals("VOICE_NOTE", CapsuleShortcutsPrefs.SLOT_VOICE_NOTE)
        assertEquals("STOP_TASK", CapsuleShortcutsPrefs.SLOT_STOP_TASK)
        assertEquals("TEACH", CapsuleShortcutsPrefs.SLOT_TEACH)
        assertEquals("OPEN_SHIINA", CapsuleShortcutsPrefs.SLOT_OPEN_SHIINA)
        assertEquals("ASK_SCREEN", CapsuleShortcutsPrefs.SLOT_ASK_SCREEN)
        assertEquals("CLIPBOARD_ASK", CapsuleShortcutsPrefs.SLOT_CLIPBOARD_ASK)
        assertEquals("HIDE", CapsuleShortcutsPrefs.SLOT_HIDE)
        assertEquals(
            listOf("NEW_CHAT", "VOICE_CALL", "VOICE_NOTE", "STOP_TASK", "TEACH", "OPEN_SHIINA", "ASK_SCREEN", "CLIPBOARD_ASK", "HIDE"),
            CapsuleShortcutsPrefs.FIXED_SLOT_IDS,
        )
    }

    @Test
    fun labelForFixedSlotsUsesHumanLabels() {
        assertEquals("New chat", CapsuleShortcutsPrefs.labelFor("NEW_CHAT"))
        assertEquals("Voice call", CapsuleShortcutsPrefs.labelFor("VOICE_CALL"))
        assertEquals("Voice note", CapsuleShortcutsPrefs.labelFor("VOICE_NOTE"))
        assertEquals("Stop task", CapsuleShortcutsPrefs.labelFor("STOP_TASK"))
        assertEquals("Teach", CapsuleShortcutsPrefs.labelFor("TEACH"))
        assertEquals("Open Shiina", CapsuleShortcutsPrefs.labelFor("OPEN_SHIINA"))
        assertEquals("Ask Screen", CapsuleShortcutsPrefs.labelFor("ASK_SCREEN"))
        assertEquals("Clipboard Ask", CapsuleShortcutsPrefs.labelFor("CLIPBOARD_ASK"))
        assertEquals("Hide", CapsuleShortcutsPrefs.labelFor("HIDE"))
    }

    @Test
    fun labelForSavedTaskShowsTheStoredTaskIdHonestly() {
        assertEquals(
            "task-123",
            CapsuleShortcutsPrefs.labelFor("SAVED_TASK:task-123"),
        )
        assertEquals(
            "Saved task",
            CapsuleShortcutsPrefs.labelFor("SAVED_TASK:"),
        )
        assertEquals(
            "Saved task",
            CapsuleShortcutsPrefs.labelFor("SAVED_TASK:   "),
        )
    }

    @Test
    fun labelForUnknownIdsEchoesThemVerbatim() {
        assertEquals("SOMETHING_ELSE", CapsuleShortcutsPrefs.labelFor("SOMETHING_ELSE"))
        assertEquals("", CapsuleShortcutsPrefs.labelFor(""))
    }
}
