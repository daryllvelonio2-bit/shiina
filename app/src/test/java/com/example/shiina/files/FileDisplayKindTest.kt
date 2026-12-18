package com.example.shiina.files

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Row visuals: images by extension/mime, folders, and one glyph per type
 * family. Pure name/mime classification only (no Android APIs).
 */
class FileDisplayKindTest {

    @Test
    fun imagesByExtension() {
        assertEquals(FileDisplayKind.Image, fileDisplayKindFor("photo.jpg"))
        assertEquals(FileDisplayKind.Image, fileDisplayKindFor("shot.PNG"))
        assertEquals(FileDisplayKind.Image, fileDisplayKindFor("anim.gif"))
        assertEquals(FileDisplayKind.Image, fileDisplayKindFor("pic.webp"))
    }

    @Test
    fun imagesByMime() {
        assertEquals(FileDisplayKind.Image, fileDisplayKindFor("blob", "image/png"))
        assertEquals(FileDisplayKind.Image, fileDisplayKindFor("blob", "image/jpeg; charset=binary"))
    }

    @Test
    fun mediaKinds() {
        assertEquals(FileDisplayKind.Video, fileDisplayKindFor("clip.mp4"))
        assertEquals(FileDisplayKind.Video, fileDisplayKindFor("movie.mkv"))
        assertEquals(FileDisplayKind.Video, fileDisplayKindFor("blob", "video/webm"))
        assertEquals(FileDisplayKind.Audio, fileDisplayKindFor("song.mp3"))
        assertEquals(FileDisplayKind.Audio, fileDisplayKindFor("voice.ogg"))
        assertEquals(FileDisplayKind.Audio, fileDisplayKindFor("blob", "audio/mpeg"))
    }

    @Test
    fun documents() {
        assertEquals(FileDisplayKind.Pdf, fileDisplayKindFor("report.pdf"))
        assertEquals(FileDisplayKind.Pdf, fileDisplayKindFor("blob", "application/pdf"))
        assertEquals(FileDisplayKind.Markdown, fileDisplayKindFor("notes.md"))
        assertEquals(FileDisplayKind.Html, fileDisplayKindFor("page.html"))
        assertEquals(FileDisplayKind.Html, fileDisplayKindFor("blob", "text/html"))
        assertEquals(FileDisplayKind.Text, fileDisplayKindFor("readme.txt"))
        assertEquals(FileDisplayKind.Text, fileDisplayKindFor("app.log"))
    }

    @Test
    fun codeDataArchive() {
        assertEquals(FileDisplayKind.Code, fileDisplayKindFor("Main.kt"))
        assertEquals(FileDisplayKind.Code, fileDisplayKindFor("script.py"))
        assertEquals(FileDisplayKind.Code, fileDisplayKindFor("app.ts"))
        assertEquals(FileDisplayKind.Data, fileDisplayKindFor("data.json"))
        assertEquals(FileDisplayKind.Data, fileDisplayKindFor("sheet.csv"))
        assertEquals(FileDisplayKind.Data, fileDisplayKindFor("blob", "application/json"))
        assertEquals(FileDisplayKind.Archive, fileDisplayKindFor("backup.zip"))
        assertEquals(FileDisplayKind.Archive, fileDisplayKindFor("blob", "application/zip"))
    }

    @Test
    fun folderAndGeneric() {
        assertEquals(FileDisplayKind.Folder, fileDisplayKindFor("anything", isDirectory = true))
        assertEquals(FileDisplayKind.Folder, fileDisplayKindFor("photos.jpg", isDirectory = true))
        assertEquals(FileDisplayKind.Generic, fileDisplayKindFor("unknown.bin"))
        assertEquals(FileDisplayKind.Generic, fileDisplayKindFor("noext"))
        assertEquals(FileDisplayKind.Generic, fileDisplayKindFor(".gitignore"))
    }
}
