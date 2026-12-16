package com.example.shiina.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure naming/id seams of the P203 remote files bridge:
 * inbox collision names, plain-name path safety, and stable file ids.
 * The copy/read IO itself needs Android workspace dirs (harness-only).
 */
class ChatRemoteTaskFilesTest {

    @Test
    fun inboxNameKeepsFreeName() {
        assertEquals("report.pdf", ChatRemoteTaskFiles.inboxName("report.pdf", emptySet()))
        assertEquals("report.pdf", ChatRemoteTaskFiles.inboxName("report.pdf", setOf("other.txt")))
    }

    @Test
    fun inboxNameSuffixesCollisions() {
        assertEquals("report_1.pdf", ChatRemoteTaskFiles.inboxName("report.pdf", setOf("report.pdf")))
        assertEquals(
            "report_2.pdf",
            ChatRemoteTaskFiles.inboxName("report.pdf", setOf("report.pdf", "report_1.pdf")),
        )
        assertEquals("README_1", ChatRemoteTaskFiles.inboxName("README", setOf("README")))
        assertEquals(
            "archive.tar_1.gz",
            ChatRemoteTaskFiles.inboxName("archive.tar.gz", setOf("archive.tar.gz")),
        )
    }

    @Test
    fun plainNamesRejectTraversal() {
        assertTrue(ChatRemoteTaskFiles.isPlainName("report (1).pdf"))
        assertFalse(ChatRemoteTaskFiles.isPlainName(""))
        assertFalse(ChatRemoteTaskFiles.isPlainName("."))
        assertFalse(ChatRemoteTaskFiles.isPlainName(".."))
        assertFalse(ChatRemoteTaskFiles.isPlainName("../x.txt"))
        assertFalse(ChatRemoteTaskFiles.isPlainName("a/b.txt"))
        assertFalse(ChatRemoteTaskFiles.isPlainName("a\\b.txt"))
    }

    @Test
    fun remoteFileIdsAreStableAndDistinct() {
        val a1 = remoteFileId("/workspace/out/audio/a.mp3")
        val a2 = remoteFileId("/workspace/out/audio/a.mp3")
        val b = remoteFileId("/workspace/out/audio/b.mp3")
        assertEquals(a1, a2)
        assertNotEquals(a1, b)
    }
}
