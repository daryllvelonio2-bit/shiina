package com.example.shiina.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * JVM-only tests: every case below calls a pure function in AppFacts.kt, so no
 * Android runtime (Robolectric) and no device are involved. The Context-taking
 * wrappers (appVersion, internalStorage, appDataUsage) are deliberately not
 * called here — they read PackageManager/StatFs and are covered by the typed
 * fallbacks that the pure functions take.
 */
class AppFactsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ---------------------------------------------------------- version

    @Test
    fun resolveVersionKeepsRealValues() {
        val resolved = AppFacts.resolveVersion("0.1.0", 7L, AppFacts.fallbackVersion())
        assertEquals("0.1.0", resolved.versionName)
        assertEquals(7L, resolved.versionCode)
    }

    @Test
    fun resolveVersionFallsBackOnBlankNameAndNonPositiveCode() {
        val fallback = AppVersionInfo(versionName = "0.1.0", versionCode = 1L)
        assertEquals(fallback, AppFacts.resolveVersion(null, 0L, fallback))
        assertEquals(fallback, AppFacts.resolveVersion("   ", -3L, fallback))
        // partial values fall back field by field
        assertEquals(
            AppVersionInfo("0.1.0", 42L),
            AppFacts.resolveVersion("", 42L, fallback),
        )
        assertEquals(
            AppVersionInfo("2.0.1", 1L),
            AppFacts.resolveVersion("2.0.1", 0L, fallback),
        )
    }

    @Test
    fun versionLabelIsNamePlusCode() {
        assertEquals("0.1.0 (1)", AppFacts.versionLabel(AppVersionInfo("0.1.0", 1L)))
        assertEquals("2.0.1 (57)", AppFacts.versionLabel(AppVersionInfo("2.0.1", 57L)))
    }

    @Test
    fun fallbackVersionDefaultsMatchGradle() {
        val fallback = AppFacts.fallbackVersion()
        assertEquals("0.1.0", fallback.versionName)
        assertEquals(1L, fallback.versionCode)
        assertEquals("0.1.0 (1)", AppFacts.versionLabel(fallback))
    }

    // --------------------------------------------------------------- os

    @Test
    fun androidCodenameMapsKnownSdkLevels() {
        assertEquals("Android 10 (Quince Tart)", AppFacts.androidCodename(29))
        assertEquals("Android 11 (Red Velvet Cake)", AppFacts.androidCodename(30))
        assertEquals("Android 12 (Snow Cone)", AppFacts.androidCodename(31))
        assertEquals("Android 12L (Snow Cone v2)", AppFacts.androidCodename(32))
        assertEquals("Android 13 (Tiramisu)", AppFacts.androidCodename(33))
        assertEquals("Android 14 (Upside Down Cake)", AppFacts.androidCodename(34))
        assertEquals("Android 15 (Vanilla Ice Cream)", AppFacts.androidCodename(35))
        assertEquals("Android 16 (Baklava)", AppFacts.androidCodename(36))
    }

    @Test
    fun androidCodenameHandlesEdges() {
        assertEquals("Older than Android 10", AppFacts.androidCodename(28))
        assertEquals("Newer than Android 16", AppFacts.androidCodename(99))
        assertEquals("Unknown Android version", AppFacts.androidCodename(0))
    }

    @Test
    fun osLabelJoinsReleaseCodenameAndApi() {
        val facts = OsFacts(release = "14", sdkInt = 34, codename = AppFacts.androidCodename(34))
        assertEquals("Android 14 · Android 14 (Upside Down Cake) · API 34", AppFacts.osLabel(facts))
    }

    @Test
    fun osLabelSkipsBlankRelease() {
        val facts = OsFacts(release = "", sdkInt = 0, codename = AppFacts.androidCodename(0))
        assertEquals("Unknown Android version · API 0", AppFacts.osLabel(facts))
    }

    // ----------------------------------------------------------- device

    @Test
    fun deviceLabelAddsMakerOnlyWhenModelLacksIt() {
        assertEquals("Google Pixel 7", AppFacts.deviceLabel(DeviceFacts("Google", "Pixel 7")))
        // Model that already carries the maker is left verbatim (no case rewriting).
        assertEquals("google Pixel 7", AppFacts.deviceLabel(DeviceFacts("Google", "google Pixel 7")))
        assertEquals("Xiaomi 2107113SG", AppFacts.deviceLabel(DeviceFacts("Xiaomi", "2107113SG")))
    }

    @Test
    fun deviceLabelHandlesMissingHalves() {
        assertEquals("Pixel 7", AppFacts.deviceLabel(DeviceFacts("", "Pixel 7")))
        assertEquals("Google", AppFacts.deviceLabel(DeviceFacts("Google", "")))
        assertEquals("", AppFacts.deviceLabel(DeviceFacts("", "")))
        assertEquals("Pixel 7", AppFacts.deviceLabel(DeviceFacts("  ", " Pixel 7 ")))
    }

    // -------------------------------------------------------- formatting

    @Test
    fun formatBytesUsesMiBMathWithOneDecimal() {
        assertEquals("12.3 MB", AppFacts.formatBytes(12_897_484L)) // 12.3 MiB
        assertEquals("512.0 KB", AppFacts.formatBytes(512L * 1024L))
        assertEquals("1.0 MB", AppFacts.formatBytes(AppFacts.BYTES_PER_MIB))
        assertEquals("512.0 MB", AppFacts.formatBytes(AppFacts.BYTES_PER_MIB * 512L))
        // One decimal rounds the top of a unit up rather than switching units early.
        assertEquals("1024.0 MB", AppFacts.formatBytes(AppFacts.BYTES_PER_MIB * 1024L - 1L))
        assertEquals("2.5 GB", AppFacts.formatBytes((AppFacts.BYTES_PER_MIB * 1024L) * 5L / 2L))
    }

    @Test
    fun formatBytesHandlesSmallAndUnknownValues() {
        assertEquals("0 B", AppFacts.formatBytes(0L))
        assertEquals("900 B", AppFacts.formatBytes(900L))
        assertEquals("1.0 KB", AppFacts.formatBytes(1024L))
        assertEquals(AppFacts.UNKNOWN, AppFacts.formatBytes(-1L))
    }

    @Test
    fun formatMiBIsPinnedToMB() {
        assertEquals("1.5 MB", AppFacts.formatMiB(1_572_864L))
        assertEquals("2048.0 MB", AppFacts.formatMiB(AppFacts.BYTES_PER_MIB * 2048L))
        assertEquals(AppFacts.UNKNOWN, AppFacts.formatMiB(-5L))
    }

    @Test
    fun bytesToMiBUsesBinaryUnits() {
        assertEquals(1.0, AppFacts.bytesToMiB(AppFacts.BYTES_PER_MIB), 0.0)
        assertEquals(12.3, AppFacts.bytesToMiB(12_897_484L), 0.001)
    }

    // ------------------------------------------------------------ storage

    @Test
    fun storageFromBlocksMultipliesByBlockSize() {
        val facts = AppFacts.storageFromBlocks(blockCount = 1_000_000L, freeBlocks = 250_000L, blockSize = 4096L)
        assertEquals(4_096_000_000L, facts.totalBytes)
        assertEquals(1_024_000_000L, facts.freeBytes)
        assertEquals(3_072_000_000L, facts.usedBytes)
    }

    @Test
    fun storageFromBlocksClampsNegatives() {
        val facts = AppFacts.storageFromBlocks(blockCount = -1L, freeBlocks = -1L, blockSize = -4096L)
        assertEquals(0L, facts.totalBytes)
        assertEquals(0L, facts.freeBytes)
        assertEquals(0L, facts.usedBytes)
    }

    @Test
    fun storageLabelReadsFreeOfTotal() {
        val facts = StorageFacts(totalBytes = AppFacts.BYTES_PER_MIB * 1024L, freeBytes = 512L * 1024L * 1024L)
        assertEquals("512.0 MB free of 1.0 GB", AppFacts.storageLabel(facts))
    }

    // ----------------------------------------------------------- app data

    @Test
    fun dirSizeSumsFilesRecursively() {
        val root = tmp.newFolder("files")
        File(root, "a.bin").writeBytes(ByteArray(1000))
        val cache = File(root, "cache").apply { mkdirs() }
        File(cache, "b.bin").writeBytes(ByteArray(500))
        File(cache, "c.bin").writeBytes(ByteArray(24))

        assertEquals(1524L, AppFacts.dirSize(root))
        assertEquals(524L, AppFacts.dirSize(cache))
    }

    @Test
    fun dirSizeTreatsMissingDirectoryAsZero() {
        assertEquals(0L, AppFacts.dirSize(null))
        assertEquals(0L, AppFacts.dirSize(File(tmp.root, "does-not-exist")))
    }

    @Test
    fun appDataLabelCombinesFilesAndCacheWithTheSameFormatter() {
        val usage = AppDataUsage(filesBytes = 11_010_048L, cacheBytes = 1_258_291L)
        assertEquals(12_268_339L, usage.totalBytes)
        assertEquals("11.7 MB (files 10.5 MB · cache 1.2 MB)", AppFacts.appDataLabel(usage))
    }

    // -------------------------------------------------------- update check

    @Test
    fun updateCheckReportsNoChannelAndDoesNotPretend() {
        val result = AppFacts.checkForUpdates()
        assertEquals(UpdateCheckResult.NoSelfUpdateChannel, result)
        assertFalse(AppFacts.HAS_SELF_UPDATE_CHANNEL)

        val label = AppFacts.updateCheckLabel(result)
        assertTrue(label.contains("No self-update channel"))
        assertFalse("must not claim a check happened", label.contains("up to date", ignoreCase = true))
        assertFalse("must not claim a check happened", label.contains("checking", ignoreCase = true))
    }
}
