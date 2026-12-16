package com.example.shiina.chat

import com.example.shiina.core.screen.uistate.UiElement
import com.example.shiina.core.screen.user.CapturedScreen
import com.example.shiina.core.screen.user.ScreenLine
import com.example.shiina.core.screen.user.UserScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * JVM tests for the P14 pure store (no Android): save/lookup round-trips,
 * unknown/unsafe id misses, blocked-line dropping, staged-file registration
 * (JPEG/PNG by magic), and the pixel→0–999 line mapping seam
 * ([screenLinesFromElements] over core `UserScreenText`).
 */
class UserScreenFilesTest {

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1, 2, 3)
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 4, 5, 6)

    private fun newStore(): Pair<UserScreenFiles, File> {
        val root = Files.createTempDirectory("user-screen-files").toFile()
        val screensDir = File(root, "screens") // intentionally not created yet
        return UserScreenFiles(screensDir) to screensDir
    }

    private fun element(name: String, cx: Int, cy: Int, secret: Boolean = false): UiElement =
        UiElement(
            ref = "e-$name-$cx-$cy",
            role = "text",
            name = name,
            centerX = cx,
            centerY = cy,
            bounds = listOf(
                (cx - 10).coerceAtLeast(0), (cy - 10).coerceAtLeast(0), cx + 10, cy + 10,
            ),
            resourceId = null,
            clickable = false,
            editable = false,
            scrollable = false,
            secret = secret,
        )

    @Test
    fun saveThenScreenAndImageRoundTrip() = runBlocking {
        val (store, screensDir) = newStore()
        val saved = store.save(
            CapturedScreen(
                jpeg = jpeg,
                screen = UserScreen(
                    id = "",
                    takenAt = 123L,
                    packageName = "com.example.chat",
                    appLabel = "Chat",
                    lines = listOf(ScreenLine("hello", 300, 200)),
                ),
            ),
        )

        assertTrue("minted id is s+12hex", saved.id.matches(Regex("^s[0-9a-f]{12}$")))
        assertEquals(123L, saved.takenAt)
        assertEquals(saved, store.screen(saved.id))
        assertArrayEquals(jpeg, store.image(saved.id))
        // The layout ChatTurns.screenNote/ScreenThumb already read.
        assertTrue(File(screensDir, "${saved.id}.json").isFile)
        assertTrue(File(screensDir, "${saved.id}.jpg").isFile)
    }

    @Test
    fun unknownAndUnsafeIdsMiss() = runBlocking {
        val (store, _) = newStore()
        store.save(
            CapturedScreen(
                jpeg = jpeg,
                screen = UserScreen("", 1L, "com.example.chat", "Chat"),
            ),
        )

        assertNull(store.screen("s000000000000"))
        assertNull(store.image("s000000000000"))
        for (bad in listOf("", "../secret", "a/b", "a\\b", "a.json", ".hidden", "a".repeat(65))) {
            assertNull("unsafe id must miss: '$bad'", store.screen(bad))
            assertNull("unsafe id must miss image: '$bad'", store.image(bad))
            assertFalse(isSafeUserScreenId(bad))
        }
        assertTrue(isSafeUserScreenId("s123abcDEF_-"))
    }

    @Test
    fun blockedScreenDropsLinesAndHasNoImage() = runBlocking {
        val (store, _) = newStore()
        val saved = store.save(
            CapturedScreen(
                jpeg = null,
                screen = UserScreen(
                    id = "",
                    takenAt = 7L,
                    packageName = "com.example.bank",
                    appLabel = "Bank",
                    blocked = true,
                    lines = listOf(ScreenLine("must be dropped", 1, 2)),
                ),
            ),
        )

        assertTrue(saved.blocked)
        assertEquals(emptyList<ScreenLine>(), saved.lines)
        val loaded = store.screen(saved.id)
        assertNotNull(loaded)
        assertTrue(loaded!!.blocked)
        assertTrue(loaded.lines.isEmpty())
        assertNull(store.image(saved.id))
    }

    @Test
    fun registerStagedPngKeepsPngTypeAndMetadata() = runBlocking {
        val (store, screensDir) = newStore()
        val root = screensDir.parentFile!!
        val staged = File(root, "region-42.png").apply { writeBytes(png) }

        val saved = store.registerStagedImage(
            staged,
            UserScreen(
                id = "",
                takenAt = 999L,
                packageName = "com.example.chat",
                appLabel = "Chat",
                lines = listOf(ScreenLine("balance", 500, 500)),
            ),
        )

        assertNotNull(saved)
        saved!!
        assertEquals(999L, saved.takenAt)
        assertEquals("com.example.chat", saved.packageName)
        assertEquals(listOf(ScreenLine("balance", 500, 500)), saved.lines)
        assertArrayEquals(png, store.image(saved.id))
        assertTrue(File(screensDir, "${saved.id}.png").isFile)
        assertFalse(File(screensDir, "${saved.id}.jpg").isFile)
        assertEquals(saved, store.screen(saved.id))
        // Staged source untouched (the capsule pending slot still owns it).
        assertArrayEquals(png, staged.readBytes())
    }

    @Test
    fun registerStagedMissingOrEmptyFileMisses() = runBlocking {
        val (store, _) = newStore()
        val meta = UserScreen("", 1L, null, null)
        assertNull(store.registerStagedImage(File("no-such-staged-file.jpg"), meta))
        val empty = Files.createTempDirectory("staged-empty").toFile()
            .resolve("region-empty.jpg")
            .apply { writeBytes(ByteArray(0)) }
        assertNull(store.registerStagedImage(empty, meta))
    }

    @Test
    fun imageExtensionByMagic() {
        assertEquals("jpg", userScreenImageExtension(jpeg))
        assertEquals("png", userScreenImageExtension(png))
        assertEquals("jpg", userScreenImageExtension(byteArrayOf(9, 9, 9)))
        assertEquals("jpg", userScreenImageExtension(ByteArray(0)))
    }

    @Test
    fun coordinateMappingTo0To999AndRowOrder() {
        val lines = screenLinesFromElements(
            elements = listOf(
                element("bottom-right", cx = 1079, cy = 2399),
                element("middle", cx = 540, cy = 1200),
                element("top-left", cx = 0, cy = 0),
            ),
            widthPx = 1080,
            heightPx = 2400,
            packageName = "com.example.chat",
        )

        assertEquals(
            listOf(
                ScreenLine("top-left", 0, 0),
                ScreenLine("middle", 500, 500),
                ScreenLine("bottom-right", 999, 999),
            ),
            lines,
        )
        assertTrue(lines.all { it.x in 0..999 && it.y in 0..999 })
    }

    @Test
    fun secretAndBlankElementsNeverBecomeLines() {
        val lines = screenLinesFromElements(
            elements = listOf(
                element("hunter2", cx = 540, cy = 1200, secret = true),
                element("   ", cx = 100, cy = 100),
                element("visible", cx = 200, cy = 300),
            ),
            widthPx = 1080,
            heightPx = 2400,
            packageName = "com.example.chat",
        )

        assertEquals(listOf("visible"), lines.map { it.text })
    }

    @Test
    fun degenerateSizeYieldsNoLines() {
        assertTrue(
            screenLinesFromElements(listOf(element("a", 1, 1)), 0, 2400, "p").isEmpty(),
        )
        assertTrue(
            screenLinesFromElements(listOf(element("a", 1, 1)), 1080, 0, "p").isEmpty(),
        )
    }
}
