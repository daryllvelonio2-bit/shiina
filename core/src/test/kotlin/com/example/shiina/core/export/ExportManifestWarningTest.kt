package com.example.shiina.core.export

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M38 — export warning codes are enums with stable wire names: every code round-trips through the
 * manifest serializer to its old string, and every enum value has a label line.
 */
class ExportManifestWarningTest {

    private fun manifest(warnings: List<ManifestWarning>) = ExportManifest(
        appVersion = "test",
        exportedAt = "2026-12-24T00:00:00Z",
        conversation = ManifestConversation("c1", "Title"),
        selection = ManifestSelection(turns = 1, blocks = 1, allSelected = true),
        content = ManifestContent(
            toolSteps = false, attachments = true, screens = true,
            timestamps = false, model = false, redaction = "secrets",
        ),
        counts = ManifestCounts(blocks = 1, toolSteps = 0, assets = 0),
        entries = emptyList(),
        warnings = warnings,
    )

    @Test fun everyCodeRoundTripsToItsWireName() {
        val expected = mapOf(
            ExportWarning.Code.RunRecordMissing to "run_record_missing",
            ExportWarning.Code.TimestampUnknown to "timestamp_unknown",
            ExportWarning.Code.AssetMissing to "asset_missing",
            ExportWarning.Code.AssetUnreadable to "asset_unreadable",
            ExportWarning.Code.AssetTooLarge to "asset_too_large",
            ExportWarning.Code.AssetTotalTooLarge to "asset_total_too_large",
        )
        assertEquals(expected.keys, ExportWarning.Code.entries.toSet())
        for ((code, wire) in expected) {
            assertEquals(wire, code.wire)
            assertEquals(code, ExportWarning.Code.of(wire))
            val json = ExportManifestJson.encode(manifest(listOf(ManifestWarning(code, "d"))))
            assertTrue(wire, json.contains("\"$wire\""))
            val back = Json.decodeFromString<ExportManifest>(json)
            assertEquals(listOf(code), back.warnings.map { it.code })
        }
    }

    @Test fun everyCodeHasALabelLine() {
        val labels = ExportLabels.English
        for (code in ExportWarning.Code.entries) {
            assertTrue(code.name, labels.line(ExportWarning(code, "detail")).isNotBlank())
        }
    }

    @Test fun unknownWireIsRejectedNotSilentlyDropped() {
        val json = ExportManifestJson.encode(manifest(listOf(ManifestWarning(ExportWarning.Code.AssetMissing, "x"))))
        val replaced = json.replace("asset_missing", "asset_gone")
        val error = runCatching { Json.decodeFromString<ExportManifest>(replaced) }.exceptionOrNull()
        assertTrue(error.toString(), error != null)
    }
}
