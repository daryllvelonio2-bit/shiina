package com.example.shiina.core.agent

import org.junit.Assert.assertEquals
import org.junit.Test

/** How attachment lines are written: words first, one line per attachment after, and split back apart; old-conversation writing, and lines that only look like attachment lines. */
class AttachmentLinesTest {
    @Test fun composeWritesWhatParseReads() {
        val files = listOf("/workspace/inbox/a.png" to "3 KB", "/workspace/inbox/b.docx" to "1.0 MB")
        val text = AttachmentLines.compose("look it up", files)
        assertEquals("look it up\nAttachment:/workspace/inbox/a.png(3 KB)\nAttachment:/workspace/inbox/b.docx(1.0 MB)", text)
        assertEquals(AttachmentLines.Parsed(files, "look it up"), AttachmentLines.parse(text))
        assertEquals("Attachment:/workspace/inbox/a.png(3 KB)", AttachmentLines.compose("", listOf("/workspace/inbox/a.png" to "3 KB")))
    }

    // Writing stored in old conversations: names with parentheses, attachments only with no words, sizes in bytes
    @Test fun oldMessagesParseTheSameWay() {
        assertEquals(
            AttachmentLines.Parsed(listOf("/workspace/inbox/report (1).csv" to "2 KB", "/workspace/inbox/x" to "512 B"), ""),
            AttachmentLines.parse("Attachment:/workspace/inbox/report (1).csv(2 KB)\nAttachment:/workspace/inbox/x(512 B)"),
        )
    }

    @Test fun linesThatOnlyLookLikeAttachmentsStayInTheWords() {
        for (t in listOf("Attachment:/etc/passwd(1 KB)", "Attachment:/workspace/inbox/a.pdf", "Attachment:/workspace/inbox/a.pdf(very large)", "see Attachment:/workspace/inbox/a.pdf(1 KB)")) {
            assertEquals(t, AttachmentLines.Parsed(emptyList(), t), AttachmentLines.parse(t))
        }
        assertEquals(AttachmentLines.Parsed(emptyList(), "an ordinary sentence"), AttachmentLines.parse("  an ordinary sentence "))
    }

    // Sizes that would round to 1024 KB are written in MB instead, so "1024 KB" never appears
    @Test fun sizeLabelNeverShows1024Kb() {
        assertEquals("1023 KB", AttachmentLines.sizeLabel(1_048_063))
        assertEquals("1.0 MB", AttachmentLines.sizeLabel(1_048_064))
        assertEquals("1.0 MB", AttachmentLines.sizeLabel(1_048_500))
        assertEquals("1.0 MB", AttachmentLines.sizeLabel(1_048_575))
        assertEquals("1.0 MB", AttachmentLines.sizeLabel(1_048_576))
        assertEquals("1023 B", AttachmentLines.sizeLabel(1023))
        assertEquals("1 KB", AttachmentLines.sizeLabel(1024))
    }
}
