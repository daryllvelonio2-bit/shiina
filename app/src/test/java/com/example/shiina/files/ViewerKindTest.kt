package com.example.shiina.files

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Viewer routing: one kind per file, honest Unsupported fallback. Pure
 * extension/mime classification via the pure [viewerKindFor] overload (no Android APIs).
 */
class ViewerKindTest {

    @Test
    fun markdown() {
        assertEquals(ViewerKind.Markdown, viewerKindFor("md", ""))
        assertEquals(ViewerKind.Markdown, viewerKindFor("markdown", ""))
        assertEquals(ViewerKind.Markdown, viewerKindFor("md", ""))
    }

    @Test
    fun html() {
        assertEquals(ViewerKind.Html, viewerKindFor("html", ""))
        assertEquals(ViewerKind.Html, viewerKindFor("htm", ""))
        assertEquals(ViewerKind.Html, viewerKindFor("html", ""))
    }

    @Test
    fun pdf() {
        assertEquals(ViewerKind.Pdf, viewerKindFor("pdf", ""))
        assertEquals(ViewerKind.Pdf, viewerKindFor("pdf", ""))
    }

    @Test
    fun images() {
        assertEquals(ViewerKind.Image, viewerKindFor("jpg", ""))
        assertEquals(ViewerKind.Image, viewerKindFor("png", ""))
        assertEquals(ViewerKind.Image, viewerKindFor("gif", ""))
        assertEquals(ViewerKind.Image, viewerKindFor("webp", ""))
        assertEquals(ViewerKind.Image, viewerKindFor("bmp", ""))
    }

    @Test
    fun textFamily() {
        assertEquals(ViewerKind.Text, viewerKindFor("txt", ""))
        assertEquals(ViewerKind.Text, viewerKindFor("log", ""))
        assertEquals(ViewerKind.Text, viewerKindFor("json", ""))
        assertEquals(ViewerKind.Text, viewerKindFor("csv", ""))
        assertEquals(ViewerKind.Text, viewerKindFor("yaml", ""))
        assertEquals(ViewerKind.Text, viewerKindFor("kt", ""))
        assertEquals(ViewerKind.Text, viewerKindFor("py", ""))
    }

    @Test
    fun unsupportedFallback() {
        assertEquals(ViewerKind.Unsupported, viewerKindFor("zip", ""))
        assertEquals(ViewerKind.Unsupported, viewerKindFor("mp4", ""))
        assertEquals(ViewerKind.Unsupported, viewerKindFor("mp3", ""))
        assertEquals(ViewerKind.Unsupported, viewerKindFor("bin", ""))
        assertEquals(ViewerKind.Unsupported, viewerKindFor("", ""))
    }
}
