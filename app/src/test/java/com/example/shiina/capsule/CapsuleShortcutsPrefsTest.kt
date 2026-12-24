package com.example.shiina.capsule

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * JVM tests for the pure half of [CapsuleShortcutsPrefs]: the slot constants,
 * [CapsuleShortcutsPrefs.labelFor] and the IMP-168 dock pad/truncate
 * normalisation. Slot load/save/move need SharedPreferences (Android-bound);
 * the normalisation inside them is funnelled through
 * [CapsuleShortcutsPrefs.normaliseDockSlots] so it is asserted here without
 * a Context fake — faking Android is out of scope.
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

    // IMP-168: dock normalisation is the pure pad/truncate funnel behind
    // loadDockSlots/setDockSlots; exactly DOCK_SLOT_COUNT ids out, blanks
    // dropped, short lists padded with OPEN_SHIINA, long lists truncated.
    // Duplicates are allowed (parking Hide twice is valid, as with the arc).
    @Test
    fun normaliseDockSlotsPadsTruncatesAndDropsBlanks() {
        assertEquals(
            listOf("OPEN_SHIINA", "OPEN_SHIINA", "OPEN_SHIINA", "OPEN_SHIINA"),
            CapsuleShortcutsPrefs.normaliseDockSlots(emptyList()),
        )
        assertEquals(
            listOf("ASK_SCREEN", "OPEN_SHIINA", "OPEN_SHIINA", "OPEN_SHIINA"),
            CapsuleShortcutsPrefs.normaliseDockSlots(listOf("ASK_SCREEN")),
        )
        assertEquals(
            listOf("ASK_SCREEN", "VOICE_NOTE", "NEW_CHAT", "CLIPBOARD_ASK"),
            CapsuleShortcutsPrefs.normaliseDockSlots(
                listOf("ASK_SCREEN", "VOICE_NOTE", "NEW_CHAT", "CLIPBOARD_ASK", "HIDE"),
            ),
        )
        assertEquals(
            listOf("NEW_CHAT", "ASK_SCREEN", "OPEN_SHIINA", "OPEN_SHIINA"),
            CapsuleShortcutsPrefs.normaliseDockSlots(
                listOf("  NEW_CHAT ", "", "   ", "ASK_SCREEN"),
            ),
        )
        assertEquals(
            listOf("HIDE", "HIDE", "OPEN_SHIINA", "OPEN_SHIINA"),
            CapsuleShortcutsPrefs.normaliseDockSlots(listOf("HIDE", "HIDE")),
        )
    }

    // IMP-168 verify: first-run dock defaults are exactly the four named
    // one-tap actions in expansion order (Ask Screen, Voice note,
    // New chat, Clipboard Ask); OPEN_SHIINA is only the pad value.
    @Test
    fun defaultDockSlotsAreTheFourNamedActions() {
        assertEquals(
            listOf("ASK_SCREEN", "VOICE_NOTE", "NEW_CHAT", "CLIPBOARD_ASK"),
            CapsuleShortcutsPrefs.DEFAULT_DOCK_SLOTS,
        )
        assertEquals(4, CapsuleShortcutsPrefs.DEFAULT_DOCK_SLOTS.size)
    }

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
