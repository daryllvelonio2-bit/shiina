package com.example.shiina.core.cap.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMP-170: PageDigest reader blocks (paragraphs/headings, folded nav omitted). */
class PageDigestReaderBlocksTest {

    private fun digest(parts: List<PageDigest.Part>, dialogs: List<List<String>> = emptyList()) =
        PageDigest.Digest(
            url = "https://example.com/a",
            title = "Example",
            dialogs = dialogs,
            parts = parts,
            links = emptyList(),
            images = emptyList(),
            signals = PageDigest.Signals(),
        )

    @Test fun linesBecomeParagraphAndHeadingBlocks() {
        val d = digest(
            listOf(
                PageDigest.Part.Line("A short heading"),
                PageDigest.Part.Line("This is a full sentence with punctuation."),
                PageDigest.Part.Line(""),
            ),
        )
        val blocks = PageDigest.readerBlocks(d, unfold = false)
        assertEquals(2, blocks.size)
        assertTrue(blocks[0].heading)
        assertFalse(blocks[1].heading)
        assertEquals(listOf("A short heading"), blocks[0].lines)
        assertFalse(blocks.any { it.folded })
    }

    @Test fun unfoldedGroupsKeepTheirLinesAsOneBlock() {
        val d = digest(
            listOf(
                PageDigest.Part.Group(
                    kind = "links", label = "",
                    lines = listOf("First related story", "Second related story"),
                    chars = 40, linkChars = 40, repeat = 0, links = 2,
                ),
            ),
        )
        // Small group against no outside text: folding must leave text, so
        // it stays unfolded and renders as one block.
        val blocks = PageDigest.readerBlocks(d, unfold = false)
        assertEquals(1, blocks.size)
        assertFalse(blocks[0].folded)
        assertEquals(listOf("First related story", "Second related story"), blocks[0].lines)
    }

    @Test fun foldedLandmarkGroupIsFlaggedFoldedAndDialogLeads() {
        val nav = PageDigest.Part.Group(
            kind = "navigation", label = "Main",
            lines = listOf("Home", "About"),
            chars = 100, linkChars = 90, repeat = 0, links = 9,
        )
        val d = digest(
            listOf(
                nav,
                PageDigest.Part.Line("Article body sentence one."),
                PageDigest.Part.Line("Article body sentence two."),
            ),
            dialogs = listOf(listOf("Sign-in prompt")),
        )
        val blocks = PageDigest.readerBlocks(d, unfold = false)
        // Dialog block first (folded), then the folded nav, then body.
        assertEquals("dialog", blocks.first().kind)
        assertTrue(blocks.first().folded)
        val navBlock = blocks.first { it.kind == "navigation" }
        assertTrue(navBlock.folded)
        assertTrue(navBlock.lines.single().startsWith("<<collapsed"))
        assertEquals(listOf("Article body sentence one.", "Article body sentence two."), blocks.filter { !it.folded }.map { it.lines.single() })
    }
}
