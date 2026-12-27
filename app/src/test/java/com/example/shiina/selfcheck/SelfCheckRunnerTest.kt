package com.example.shiina.selfcheck

import com.example.shiina.core.device.shell.KeyInjection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure halves of [SelfCheckRunner] (P233):
 * [SelfCheckRunner.reportText] rendering and the internal
 * [SelfCheckRunner.formatBytes].
 *
 * `run(context)` itself performs real PackageManager/Settings/StatFs/
 * ProviderStore calls and is device-bound; it is harness-only (see
 * .verify/eval-harness.md). Row/status data classes are plain data.
 *
 * JVM-safety: loading SelfCheckRunner must not call android.jar stubs;
 * the members tested here only use String building and Locale formatting.
 */
class SelfCheckRunnerTest {

    private fun row(title: String, status: SelfCheckStatus, detail: String) =
        SelfCheckRow(title, status, detail)

    @Test
    fun reportTextRendersHeaderOverallAndLowercaseStatuses() {
        val text = SelfCheckRunner.reportText(
            listOf(
                row("App version", SelfCheckStatus.PASS, "com.example.shiina versionName=0.1.0"),
                row("Notification listener", SelfCheckStatus.FAIL, "not listed"),
                row("Text-to-speech engines", SelfCheckStatus.UNKNOWN, "no live-state API"),
            ),
        )
        assertTrue(text.startsWith("Shiina self-check\n"))
        assertTrue(text.contains("Overall: partial (1 pass · 0 partial · 1 failed · 1 skipped)\n"))
        assertTrue(text.contains("[pass] App version — com.example.shiina versionName=0.1.0\n"))
        assertTrue(text.contains("[fail] Notification listener — not listed\n"))
        assertTrue(text.contains("[unknown] Text-to-speech engines — no live-state API\n"))
    }

    @Test
    fun reportTextRendersPartialAndSkippedStatuses() {
        val text = SelfCheckRunner.reportText(
            listOf(
                row("Storage", SelfCheckStatus.PARTIAL, "readable but low"),
                row("Default assistant", SelfCheckStatus.SKIPPED, "not supported on this device"),
            ),
        )
        assertTrue(text.contains("Overall: partial (0 pass · 1 partial · 0 failed · 1 skipped)\n"))
        assertTrue(text.contains("[partial] Storage — readable but low\n"))
        assertTrue(text.contains("[skipped] Default assistant — not supported on this device\n"))
    }

    @Test
    fun reportTextAppendsResourceStringCountOnlyWhenGiven() {
        val rows = listOf(row("App version", SelfCheckStatus.PASS, "v"))
        assertTrue(
            SelfCheckRunner.reportText(rows).endsWith("[pass] App version — v\n"),
        )
        assertTrue(
            SelfCheckRunner.reportText(rows, resStringCount = 2)
                .endsWith("strings.xml resource strings: 2\n"),
        )
    }

    @Test
    fun reportTextOfEmptyRowsIsHeaderPlusSkippedOverall() {
        assertEquals(
            "Shiina self-check\nOverall: skipped (0 pass · 0 partial · 0 failed · 0 skipped)\n",
            SelfCheckRunner.reportText(emptyList()),
        )
    }

    @Test
    fun verdictCoversPassPartialFailAndSkipped() {
        fun verdict(vararg statuses: SelfCheckStatus): SelfCheckVerdict =
            SelfCheckSummary.of(statuses.mapIndexed { i, s -> row("r$i", s, "d") }).verdict
        assertEquals(SelfCheckVerdict.PASS, verdict(SelfCheckStatus.PASS, SelfCheckStatus.PASS))
        assertEquals(SelfCheckVerdict.FAIL, verdict(SelfCheckStatus.FAIL, SelfCheckStatus.FAIL))
        assertEquals(SelfCheckVerdict.PARTIAL, verdict(SelfCheckStatus.PASS, SelfCheckStatus.FAIL))
        assertEquals(SelfCheckVerdict.PARTIAL, verdict(SelfCheckStatus.PASS, SelfCheckStatus.PARTIAL))
        assertEquals(SelfCheckVerdict.PARTIAL, verdict(SelfCheckStatus.PASS, SelfCheckStatus.SKIPPED))
        assertEquals(SelfCheckVerdict.PARTIAL, verdict(SelfCheckStatus.FAIL, SelfCheckStatus.SKIPPED))
        assertEquals(SelfCheckVerdict.SKIPPED, verdict())
        assertEquals(SelfCheckVerdict.SKIPPED, verdict(SelfCheckStatus.SKIPPED))
        assertEquals(SelfCheckVerdict.SKIPPED, verdict(SelfCheckStatus.UNKNOWN))
    }

    @Test
    fun summaryLineCountsUnknownAsSkipped() {
        val summary = SelfCheckSummary.of(
            listOf(
                row("a", SelfCheckStatus.PASS, "d"),
                row("b", SelfCheckStatus.PARTIAL, "d"),
                row("c", SelfCheckStatus.FAIL, "d"),
                row("d", SelfCheckStatus.SKIPPED, "d"),
                row("e", SelfCheckStatus.UNKNOWN, "d"),
            ),
        )
        assertEquals(5, summary.total)
        assertEquals("1 pass · 1 partial · 1 failed · 2 skipped", summary.line())
    }

    @Test
    fun githubIssueUrlPrefillsTitleAndBody() {
        val report = "Shiina self-check\n[fail] Notification listener — not listed\n"
        val url = SelfCheckRunner.githubIssueUrl(report)
        assertTrue(url.startsWith("https://github.com/daryllvelonio2-bit/shiina/issues/new?title="))
        assertTrue(url.contains("title=Shiina+self-check+report"))
        assertTrue(url.contains("body=Shiina+self-check%0A"))
        assertTrue(url.contains("%5Bfail%5D"))
    }

    @Test
    fun githubIssueUrlTruncatesLongTitles() {
        val url = SelfCheckRunner.githubIssueUrl("body", title = "x".repeat(500))
        val titlePart = url.substringAfter("title=").substringBefore("&")
        assertEquals(120, titlePart.length)
    }

    @Test
    fun formatBytesRendersBytesAndBinaryUnits() {
        assertEquals("0 B", SelfCheckRunner.formatBytes(0))
        assertEquals("512 B", SelfCheckRunner.formatBytes(512))
        assertEquals("-1 B", SelfCheckRunner.formatBytes(-1))
        assertEquals("1.00 KiB", SelfCheckRunner.formatBytes(1024))
        assertEquals("1.50 KiB", SelfCheckRunner.formatBytes(1536))
        assertEquals("1.00 MiB", SelfCheckRunner.formatBytes(1024 * 1024))
        assertEquals("1.00 GiB", SelfCheckRunner.formatBytes(1024L * 1024 * 1024))
    }

    @Test
    fun showsFixOnlyForFailOrPartialWithIntent() {
        assertTrue(SelfCheckRunner.showsFix(SelfCheckStatus.FAIL, hasFixIntent = true))
        assertTrue(SelfCheckRunner.showsFix(SelfCheckStatus.PARTIAL, hasFixIntent = true))
        assertTrue(!SelfCheckRunner.showsFix(SelfCheckStatus.PASS, hasFixIntent = true))
        assertTrue(!SelfCheckRunner.showsFix(SelfCheckStatus.FAIL, hasFixIntent = false))
        assertTrue(!SelfCheckRunner.showsFix(SelfCheckStatus.PARTIAL, hasFixIntent = false))
        assertTrue(!SelfCheckRunner.showsFix(SelfCheckStatus.UNKNOWN, hasFixIntent = true))
        assertTrue(!SelfCheckRunner.showsFix(SelfCheckStatus.SKIPPED, hasFixIntent = true))
    }

    @Test
    fun fixForDropsIntentOutsideFailPartial() {
        // Intent instances are android stubs on the plain JVM, so pin the
        // null-candidate path; a non-null candidate needs a device intent.
        SelfCheckStatus.entries.forEach { status ->
            assertEquals(null, SelfCheckRunner.fixFor(status, candidate = null))
        }
        assertEquals(null, SelfCheckRow("t", SelfCheckStatus.FAIL, "d").fixIntent)
    }

    @Test
    fun exactAlarmStatusMapsSupportedAndGranted() {
        assertEquals(SelfCheckStatus.SKIPPED, SelfCheckRunner.exactAlarmStatus(supported = false, exact = true))
        assertEquals(SelfCheckStatus.SKIPPED, SelfCheckRunner.exactAlarmStatus(supported = false, exact = false))
        assertEquals(SelfCheckStatus.PASS, SelfCheckRunner.exactAlarmStatus(supported = true, exact = true))
        assertEquals(SelfCheckStatus.FAIL, SelfCheckRunner.exactAlarmStatus(supported = true, exact = false))
    }

    @Test
    fun keyInjectionStatusNeverPassesWithoutEvidence() {
        // IMP-147 regression: null (helper absent/unreadable) was PASS.
        assertEquals(SelfCheckStatus.SKIPPED, SelfCheckRunner.keyInjectionStatus(null))
        assertEquals(SelfCheckStatus.PASS, SelfCheckRunner.keyInjectionStatus(KeyInjection.OK))
        assertEquals(SelfCheckStatus.SKIPPED, SelfCheckRunner.keyInjectionStatus(KeyInjection.UNKNOWN))
        assertEquals(SelfCheckStatus.PARTIAL, SelfCheckRunner.keyInjectionStatus(KeyInjection.DENIED))
        assertEquals(SelfCheckStatus.PARTIAL, SelfCheckRunner.keyInjectionStatus(KeyInjection.NOT_GRANTED))
        // Any other held non-OK/non-UNKNOWN state is a refusal, not a guessed pass.
        assertEquals(SelfCheckStatus.PARTIAL, SelfCheckRunner.keyInjectionStatus(99))
        assertEquals(SelfCheckStatus.PARTIAL, SelfCheckRunner.keyInjectionStatus(-1))
    }

    @Test
    fun statusEnumNamesAreStable() {
        assertEquals(
            listOf("PASS", "FAIL", "PARTIAL", "UNKNOWN", "SKIPPED"),
            SelfCheckStatus.entries.map { it.name },
        )
        assertEquals(
            listOf("PASS", "PARTIAL", "FAIL", "SKIPPED"),
            SelfCheckVerdict.entries.map { it.name },
        )
    }
}
