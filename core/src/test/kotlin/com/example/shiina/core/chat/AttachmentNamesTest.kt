package com.example.shiina.core.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pure half of the composer's attachments: what the picker reported is
 * only reformatted or left out, and the cap is stated rather than guessed.
 */
class AttachmentNamesTest {

    @Test fun kindComesFromTheRealMimeType() {
        assertEquals(AttachmentNames.KIND_IMAGE, AttachmentNames.kindOf("image/jpeg"))
        assertEquals(AttachmentNames.KIND_IMAGE, AttachmentNames.kindOf("IMAGE/PNG"))
        assertEquals(AttachmentNames.KIND_VIDEO, AttachmentNames.kindOf("video/mp4"))
        assertEquals(AttachmentNames.KIND_AUDIO, AttachmentNames.kindOf("audio/mpeg"))
        assertEquals(AttachmentNames.KIND_TEXT, AttachmentNames.kindOf("text/plain"))
        assertEquals(AttachmentNames.KIND_TEXT, AttachmentNames.kindOf("application/json"))
        assertEquals(AttachmentNames.KIND_FILE, AttachmentNames.kindOf("application/pdf"))
        // No type reported is a file we cannot place, never a guess.
        assertEquals(AttachmentNames.KIND_FILE, AttachmentNames.kindOf(null))
        assertEquals(AttachmentNames.KIND_FILE, AttachmentNames.kindOf("  "))
        assertTrue(AttachmentNames.isImage("image/webp"))
        assertFalse(AttachmentNames.isImage("application/pdf"))
        assertTrue(AttachmentNames.isText("text/csv"))
        assertFalse(AttachmentNames.isText("image/jpeg"))
    }

    @Test fun nameFromUriOnlyKeepsSomethingThatCanBeAName() {
        assertEquals("IMG_0001.jpg", AttachmentNames.nameFromUri("file:///sdcard/DCIM/IMG_0001.jpg"))
        assertEquals("notes.txt", AttachmentNames.nameFromUri("content://com.example.docs/root/notes.txt?x=1"))
        // MediaStore ids are numbers, not names.
        assertNull(AttachmentNames.nameFromUri("content://media/external/images/media/1234"))
        assertNull(AttachmentNames.nameFromUri("content://downloads/all_downloads/12"))
        assertNull(AttachmentNames.nameFromUri(""))
        assertNull(AttachmentNames.nameFromUri(null))
    }

    @Test fun mimeFromNameOnlyAnswersForKnownExtensions() {
        assertEquals("image/jpeg", AttachmentNames.mimeFromName("IMG_0001.JPG"))
        assertEquals("application/pdf", AttachmentNames.mimeFromName("report.pdf"))
        assertEquals("text/markdown", AttachmentNames.mimeFromName("deep-research.md"))
        assertEquals("video/mp4", AttachmentNames.mimeFromName("clip.MP4"))
        assertNull(AttachmentNames.mimeFromName("noextension"))
        assertNull(AttachmentNames.mimeFromName("weird.zzz"))
        assertNull(AttachmentNames.mimeFromName(null))
    }

    @Test fun detailLabelWritesOnlyWhatIsKnown() {
        assertEquals("2 KB · image/jpeg", AttachmentNames.detailLabel(2048L, "image/jpeg"))
        assertEquals("image/jpeg", AttachmentNames.detailLabel(null, "image/jpeg"))
        assertEquals("2 KB", AttachmentNames.detailLabel(2048L, null))
        // A provider that reported no type leaves the unknown marker out of the chip.
        assertEquals("2 KB", AttachmentNames.detailLabel(2048L, AttachmentNames.UNKNOWN_MIME))
        assertEquals("", AttachmentNames.detailLabel(null, null))
        assertEquals("", AttachmentNames.detailLabel(-1L, "  "))
    }

    @Test fun theCapIsNineAndTheNotesSayWhatHappened() {
        assertEquals(9, AttachmentNames.MAX_ATTACHMENTS)
        assertEquals(9, AttachmentNames.remaining(0))
        assertEquals(1, AttachmentNames.remaining(8))
        assertEquals(0, AttachmentNames.remaining(9))
        assertEquals(0, AttachmentNames.remaining(12))
        assertNull(AttachmentNames.overflowNote(added = 4, skipped = 0))
        assertEquals(
            "Only 9 files fit in one message — added 8, skipped 2.",
            AttachmentNames.overflowNote(added = 8, skipped = 2),
        )
    }
}
