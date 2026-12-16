package com.example.shiina.core.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The export warning codes are a single source: the emitter ([ExportDocumentBuilder]) and the text mapper
 * ([ExportLabels.line]) both read [ExportWarning.Code], and the JSON document and the manifest keep writing
 * [ExportWarning.Code.wire], so a renamed warning cannot drift between what was emitted and what is displayed.
 */
class ExportWarningTest {

    @Test fun everyCodeKeepsItsWireName() {
        assertEquals(
            listOf(
                "run_record_missing",
                "timestamp_unknown",
                "asset_missing",
                "asset_unreadable",
                "asset_too_large",
                "asset_total_too_large",
            ),
            ExportWarning.Code.entries.map { it.wire },
        )
    }

    @Test fun everyCodeHasALineInTheDocumentFooter() {
        val labels = ExportLabels.English
        for (code in ExportWarning.Code.entries) {
            val line = labels.line(ExportWarning(code, "detail"))
            assertTrue("$code produced an empty line", line.isNotBlank())
            assertTrue("$code leaked its wire name", !line.contains(code.wire))
        }
    }

    @Test fun lineUsesThePerCodeWording() {
        val labels = ExportLabels.English
        assertEquals(labels.runRecordMissing, labels.line(ExportWarning(ExportWarning.Code.RunRecordMissing, "turn 2")))
        assertEquals("Missing: photo.jpg", labels.line(ExportWarning(ExportWarning.Code.AssetMissing, "photo.jpg")))
        assertEquals("Missing: photo.jpg", labels.line(ExportWarning(ExportWarning.Code.AssetUnreadable, "photo.jpg")))
        assertEquals("Too large: clip.mp4", labels.line(ExportWarning(ExportWarning.Code.AssetTooLarge, "clip.mp4")))
        assertEquals("Too large: clip.mp4", labels.line(ExportWarning(ExportWarning.Code.AssetTotalTooLarge, "clip.mp4")))
        assertEquals("Unknown: turn 3", labels.line(ExportWarning(ExportWarning.Code.TimestampUnknown, "turn 3")))
    }

    @Test fun timeIsMinutePrecisionInTheDeviceZone() {
        assertTrue(ExportLabels.English.time(1_700_000_000_000L).matches(Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}""")))
    }
}