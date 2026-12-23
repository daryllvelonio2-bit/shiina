package com.example.shiina.files

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Viewer routing: one kind per file, honest Unsupported fallback. Pure
 * extension/mime classification via [viewerKindFor] (needs no on-disk file).
 */
class ViewerKindTest {

    @Test
    fun markdown() {
        assertEquals(ViewerKind.Markdown, viewerKindFor(File("notes.md")))
        assertEquals(ViewerKind.Markdown, viewerKindFor(File("notes.markdown")))
        assertEquals(ViewerKind.Markdown, viewerKindFor(File("NOTES.MD")))
    }

    @Test
    fun html() {
        assertEquals(ViewerKind.Html, viewerKindFor(File("page.html")))
        assertEquals(ViewerKind.Html, viewerKindFor(File("page.htm")))
        assertEquals(ViewerKind.Html, viewerKindFor(File("PAGE.HTML")))
    }

    @Test
    fun pdf() {
        assertEquals(ViewerKind.Pdf, viewerKindFor(File("report.pdf")))
        assertEquals(ViewerKind.Pdf, viewerKindFor(File("REPORT.PDF")))
    }

    @Test
    fun images() {
        assertEquals(ViewerKind.Image, viewerKindFor(File("photo.jpg")))
        assertEquals(ViewerKind.Image, viewerKindFor(File("shot.PNG")))
        assertEquals(ViewerKind.Image, viewerKindFor(File("anim.gif")))
        assertEquals(ViewerKind.Image, viewerKindFor(File("pic.webp")))
        assertEquals(ViewerKind.Image, viewerKindFor(File("pic.bmp")))
    }

    @Test
    fun textFamily() {
        assertEquals(ViewerKind.Text, viewerKindFor(File("readme.txt")))
        assertEquals(ViewerKind.Text, viewerKindFor(File("app.log")))
        assertEquals(ViewerKind.Text, viewerKindFor(File("data.json")))
        assertEquals(ViewerKind.Text, viewerKindFor(File("sheet.csv")))
        assertEquals(ViewerKind.Text, viewerKindFor(File("config.yaml")))
        assertEquals(ViewerKind.Text, viewerKindFor(File("Main.kt")))
        assertEquals(ViewerKind.Text, viewerKindFor(File("script.py")))
    }

    @Test
    fun unsupportedFallback() {
        assertEquals(ViewerKind.Unsupported, viewerKindFor(File("archive.zip")))
        assertEquals(ViewerKind.Unsupported, viewerKindFor(File("clip.mp4")))
        assertEquals(ViewerKind.Unsupported, viewerKindFor(File("song.mp3")))
        assertEquals(ViewerKind.Unsupported, viewerKindFor(File("unknown.bin")))
        assertEquals(ViewerKind.Unsupported, viewerKindFor(File("noext")))
    }
}
