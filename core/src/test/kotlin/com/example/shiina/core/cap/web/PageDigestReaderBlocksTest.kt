package com.example.shiina.core.cap.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test fun readerSegmentSlicesWholeBlocksWithoutRepeating() {
        // Three short lines: under the fold threshold each is its own
        // block, so a small budget straddles blocks whole.
        val d = digest(
            listOf(
                PageDigest.Part.Line("Alpha one."),
                PageDigest.Part.Line("Beta two."),
                PageDigest.Part.Line("Gamma three."),
            ),
        )
        // Budget covers only the first block (incl. its newline): the
        // second slice must start at Beta, not repeat Alpha.
        val (first, next1) = PageDigest.readerSegment(d, unfold = false, maxChars = 12, offset = 0)
        assertEquals(listOf("Alpha one."), first.flatMap { it.lines })
        assertEquals(11, next1)
        val (second, _) = PageDigest.readerSegment(d, unfold = false, maxChars = 12, offset = next1!!)
        assertEquals(listOf("Beta two."), second.flatMap { it.lines })
        // Whole page in one read: everything, no next offset.
        val (all, nextAll) = PageDigest.readerSegment(d, unfold = false, maxChars = 10_000, offset = 0)
        assertEquals(3, all.size)
        assertNull(nextAll)
    }

    @Test fun readerSegmentStraddlingBlockStaysWholeAndAdvancesPastIt() {
        val d = digest(
            listOf(
                PageDigest.Part.Line("Alpha one."),
                PageDigest.Part.Line("Beta two."), // 9 chars + newline = 10 units past Alpha's 11
                PageDigest.Part.Line("Gamma three."),
            ),
        )
        // Budget 15 covers Alpha (11) and only part of Beta: Beta is
        // deferred whole to the next slice (next = its start, 11), so
        // chaining by next neither repeats Beta nor drops Gamma.
        val (first, next) = PageDigest.readerSegment(d, unfold = false, maxChars = 15, offset = 0)
        assertEquals(listOf("Alpha one."), first.flatMap { it.lines })
        assertEquals(11, next)
        val (rest, nextRest) = PageDigest.readerSegment(d, unfold = false, maxChars = 15, offset = next!!)
        assertEquals(listOf("Beta two."), rest.flatMap { it.lines })
        assertEquals(21, nextRest)
        val (last, nextLast) = PageDigest.readerSegment(d, unfold = false, maxChars = 15, offset = nextRest!!)
        assertEquals(listOf("Gamma three."), last.flatMap { it.lines })
        assertNull(nextLast)
    }

    @Test fun readerSegmentChainingByBlockNextCoversAllBlocksOnce() {
        // IMP-170 verify: Continue chains blocks by blockNextOffset, so
        // concatenating every slice yields each block exactly once for
        // any budget, including budgets smaller than one block.
        val d = digest(
            listOf(
                PageDigest.Part.Line("Alpha one."),
                PageDigest.Part.Line("Beta two."),
                PageDigest.Part.Line("Gamma three."),
            ),
        )
        for (budget in listOf(1, 5, 10, 12, 15, 21, 100)) {
            var offset = 0
            val seen = mutableListOf<String>()
            var guard = 0
            while (true) {
                val (slice, next) = PageDigest.readerSegment(d, unfold = false, maxChars = budget, offset = offset)
                seen += slice.flatMap { it.lines }
                offset = next ?: break
                if (++guard > 50) break
            }
            assertEquals("budget=$budget", listOf("Alpha one.", "Beta two.", "Gamma three."), seen)
        }
    }

    @Test fun readerSegmentDialogBlockCountsRenderMarkerLines() {
        // IMP-170 verify: the leading dialog block must occupy the
        // <<dialog>> / <<end of dialog>> lines render() adds, or block
        // positions drift from text positions by 29 per dialog.
        val d = digest(
            listOf(
                PageDigest.Part.Line("Body sentence one."),
                PageDigest.Part.Line("Body sentence two."),
            ),
            dialogs = listOf(listOf("Sign-in prompt")),
        )
        // Dialog block: 14 + 1 newline + (10 + 1) + (17 + 1) = 44 units.
        val (first, next) = PageDigest.readerSegment(d, unfold = false, maxChars = 44, offset = 0)
        assertEquals(listOf("Sign-in prompt"), first.flatMap { it.lines })
        assertEquals(44, next)
        val (rest, _) = PageDigest.readerSegment(d, unfold = false, maxChars = 10_000, offset = next!!)
        assertEquals(listOf("Body sentence one.", "Body sentence two."), rest.filter { !it.folded }.flatMap { it.lines })
    }

    @Test fun readerSegmentMatchesRenderSegmentationOnFoldedPage() {
        // Folded nav must not shift block offsets relative to the text
        // segment boundaries: concatenating block slices (non-folded)
        // yields exactly the non-folded reader blocks, in order.
        val nav = PageDigest.Part.Group(
            kind = "navigation", label = "Main",
            lines = listOf("Home", "About"),
            chars = 100, linkChars = 90, repeat = 0, links = 9,
        )
        val d = digest(listOf(nav, PageDigest.Part.Line("Body sentence one."), PageDigest.Part.Line("Body sentence two.")))
        val whole = PageDigest.readerBlocks(d, unfold = false).filter { !it.folded }
        var offset = 0
        val seen = mutableListOf<String>()
        var guard = 0
        while (true) {
            val (slice, next) = PageDigest.readerSegment(d, unfold = false, maxChars = 10, offset = offset)
            seen += slice.filter { !it.folded }.flatMap { it.lines }
            offset = next ?: break
            if (++guard > 50) break
        }
        assertEquals(whole.flatMap { it.lines }, seen)
    }
}
