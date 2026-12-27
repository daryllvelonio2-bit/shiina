package com.example.shiina.a11yregression

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import com.example.shiina.settings.LanguagePickerPage
import com.example.shiina.settings.SettingsState
import com.example.shiina.settings2.FreeDownloadRoot
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * IMP-198 instrumented screenshot regression (emulator CI job).
 *
 * Captures the rendered Compose tree via captureToImage, asserts the tree
 * is displayed (a11y smoke), then either writes the golden (update mode:
 * system property shiina.updateGoldens=true) or diffs against the checked-in
 * golden in assets/screenshots/. First run (no golden) captures one and
 * passes with a note — baselines are reviewed in the PR that adds them.
 */
@RunWith(AndroidJUnit4::class)
class A11yScreenshotRegressionTest {

    @get:Rule val composeRule = createComposeRule()

    /**
     * Seed any checked-in golden from assets/screenshots/ into filesDir
     * before the first test, so blessed baselines are actually compared.
     * (Previously the comment claimed this happened but no setUp existed,
     * so a checked-in golden would never be picked up.)
     */
    @Before
    fun seedCheckedInGoldens() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val assets = ctx.assets
        val names = runCatching { assets.list("screenshots") }.getOrNull() ?: return
        for (name in names) {
            val dest = File(ctx.filesDir, "screenshots/$name")
            if (dest.exists()) continue
            dest.parentFile?.mkdirs()
            runCatching {
                assets.open("screenshots/$name").use { input ->
                    dest.outputStream().use { input.copyTo(it) }
                }
            }
        }
    }

    @Test
    fun languagePicker_screenshotGolden() {
        composeRule.setContent {
            com.example.shiina.ui.theme.ShiinaTheme(darkTheme = false) {
                LanguagePickerPage(SettingsState(), onBack = {})
            }
        }
        composeRule.onRoot().assertIsDisplayed()
        assertScreenshot("language-picker.png")
    }

    @Test
    fun freeDownload_screenshotGolden() {
        composeRule.setContent {
            com.example.shiina.ui.theme.ShiinaTheme(darkTheme = false) {
                FreeDownloadRoot(onBack = {}, onSaved = {}, onDone = {})
            }
        }
        composeRule.onRoot().assertIsDisplayed()
        assertScreenshot("free-download.png")
    }

    private fun assertScreenshot(name: String) {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val update = InstrumentationRegistry.getArguments().getString("shiina.updateGoldens") == "true"
        val golden = File(ctx.filesDir, "screenshots/$name")
        val bitmap: Bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        if (update || !golden.exists()) {
            ScreenshotGolden.savePng(bitmap, golden)
            bitmap.recycle()
            return
        }
        val goldenBmp = android.graphics.BitmapFactory.decodeFile(golden.absolutePath)
        assertTrue("golden decoded: $golden", goldenBmp != null)
        assertTrue(
            "screenshot $name drifted beyond tolerance",
            ScreenshotGolden.matches(goldenBmp!!, bitmap),
        )
        goldenBmp.recycle()
        bitmap.recycle()
    }

    /** Solid-color bitmap helper for the pure diff test on device. */
    fun solid(color: Int, w: Int = 8, h: Int = 8): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(color)
        return b
    }

    @Test
    fun goldenDiffIdenticalIsZero() {
        val a = solid(Color.WHITE)
        val b = solid(Color.WHITE)
        val frac = ScreenshotGolden.diffFraction(a, b)
        assertTrue(frac == 0.0)
        a.recycle(); b.recycle()
    }
}
