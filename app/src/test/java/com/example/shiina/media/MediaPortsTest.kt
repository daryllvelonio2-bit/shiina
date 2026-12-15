package com.example.shiina.media

import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.GeneratedImage
import com.example.shiina.core.model.VideoJobStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure halves of the media ports (P216–P218):
 * [MutableVideoGenStagePort] stage mapping, [VideoGenResult] equality over
 * poster bytes, [ImageGenResult] mapping from core [GeneratedImage], and
 * the pure [routeVision] decision + [hostVisionModels] projection.
 *
 * Android-bound pieces (BitmapFactory decode, MediaStore saves, FileProvider
 * URIs, ProviderStore-backed model enumeration, the Compose roots) are
 * harness-only. [GeneratedImage]/[VideoCapabilities] are plain core data
 * classes, so constructing them here is honest construction, not a fake.
 */
class MediaPortsTest {

    private fun capabilities(vision: Boolean) = Capabilities(
        toolCalls = true,
        vision = vision,
        contextTokens = 128_000,
        reasoning = false,
    )

    // ------------------------------------------------------------ video stage

    @Test
    fun mutableStagePortStartsQueuedAndMapsEveryCoreStage() {
        val port = MutableVideoGenStagePort()
        assertEquals(VideoGenStage.Queued, port.stage.value)
        port.onCoreStage(VideoJobStage.Submitted)
        assertEquals(VideoGenStage.Submitted, port.stage.value)
        port.onCoreStage(VideoJobStage.Running)
        assertEquals(VideoGenStage.Running, port.stage.value)
        port.onCoreStage(VideoJobStage.Queued)
        assertEquals(VideoGenStage.Queued, port.stage.value)
    }

    @Test
    fun mutableStagePortMarksTerminalStatesOnlyViaItsHooks() {
        val port = MutableVideoGenStagePort()
        port.markDone()
        assertEquals(VideoGenStage.Done, port.stage.value)
        port.markFailed()
        assertEquals(VideoGenStage.Failed, port.stage.value)
        // The holder advertises no model/capabilities of its own.
        assertEquals("", port.modelName)
    }

    @Test
    fun videoGenResultEqualityCoversPosterBytes() {
        val a = VideoGenResult(durationMs = 4000L, width = 640, posterJpeg = byteArrayOf(1, 2, 3))
        val same = VideoGenResult(durationMs = 4000L, width = 640, posterJpeg = byteArrayOf(1, 2, 3))
        val differentPoster = VideoGenResult(durationMs = 4000L, width = 640, posterJpeg = byteArrayOf(1, 2, 4))
        assertEquals(a, same)
        assertEquals(a.hashCode(), same.hashCode())
        assertFalse(a == differentPoster)
        assertFalse(a == VideoGenResult(durationMs = 4001L, width = 640, posterJpeg = byteArrayOf(1, 2, 3)))
        // Note: poster-vs-null deliberately not asserted — VideoGenResult.equals
        // treats a missing poster as equal to any poster when other fields
        // match (pinned curiously as-is; changing it is a source decision).
    }

    @Test
    fun imageGenResultOfMapsCoreFieldsWithoutInventingBitmap() {
        val image = GeneratedImage(
            bytes = byteArrayOf(1, 2, 3),
            mime = "image/jpeg",
            width = 800,
            height = 600,
            revisedPrompt = "a cat",
        )
        val mapped = imageGenResultOf(image)
        assertEquals(null, mapped.bitmap)
        assertEquals(null, mapped.file)
        assertEquals("image/jpeg", mapped.mime)
        assertEquals(800, mapped.width)
        assertEquals(600, mapped.height)
        assertEquals("a cat", mapped.revisedPrompt)
    }

    // ------------------------------------------------------------ vision route

    @Test
    fun routeVisionWithoutImageNeverPicksAModel() {
        val decision = routeVision(
            group = VisionGroupAssignment("main", primaryModelId = "vision-1"),
            hasImage = false,
            availableVisionModels = listOf(AvailableVisionModel("vision-1", true)),
        )
        assertEquals(null, decision.modelId)
        assertTrue(decision.reason.contains("No image in this request"))
    }

    @Test
    fun routeVisionPicksPrimaryWhenAvailableAndVisionCapable() {
        val decision = routeVision(
            group = VisionGroupAssignment("main", primaryModelId = "vision-1", fallbackModelIds = listOf("vision-2")),
            hasImage = true,
            availableVisionModels = listOf(
                AvailableVisionModel("vision-1", true),
                AvailableVisionModel("vision-2", true),
            ),
        )
        assertEquals("vision-1", decision.modelId)
    }

    @Test
    fun routeVisionSkipsUnavailableAndKnownNonVisionToFallbacks() {
        val decision = routeVision(
            group = VisionGroupAssignment(
                "main",
                primaryModelId = "missing-model",
                fallbackModelIds = listOf("text-only", "vision-2"),
            ),
            hasImage = true,
            availableVisionModels = listOf(
                AvailableVisionModel("text-only", false),
                AvailableVisionModel("vision-2", true),
            ),
        )
        assertEquals("vision-2", decision.modelId)
    }

    @Test
    fun routeVisionAllowsUnknownVisionButFlagsIt() {
        val decision = routeVision(
            group = VisionGroupAssignment("main", primaryModelId = "mystery-1"),
            hasImage = true,
            availableVisionModels = listOf(AvailableVisionModel("mystery-1", null)),
        )
        assertEquals("mystery-1", decision.modelId)
        assertTrue(decision.reason.contains("vision capability unknown"))
    }

    @Test
    fun routeVisionWithNoHostModelListChoosesNothing() {
        val decision = routeVision(
            group = VisionGroupAssignment("main", primaryModelId = "vision-1"),
            hasImage = true,
            availableVisionModels = emptyList(),
        )
        assertEquals(null, decision.modelId)
        assertTrue(decision.reason.contains("No vision model list was shared by the host"))
    }

    @Test
    fun routeVisionWithNoVisionModelsSaysSo() {
        val decision = routeVision(
            group = VisionGroupAssignment("main", primaryModelId = "text-1"),
            hasImage = true,
            availableVisionModels = listOf(AvailableVisionModel("text-1", false)),
        )
        assertEquals(null, decision.modelId)
        assertTrue(decision.reason.contains("known to support images"))
    }

    @Test
    fun routeVisionWithUnassignedGroupNamesTheBlocker() {
        val decision = routeVision(
            group = VisionGroupAssignment("main"),
            hasImage = true,
            availableVisionModels = listOf(AvailableVisionModel("vision-1", true)),
        )
        assertEquals(null, decision.modelId)
        assertTrue(decision.reason.contains("no assignment"))
    }

    @Test
    fun routeVisionSkipsBlankCandidateIds() {
        val decision = routeVision(
            group = VisionGroupAssignment("main", primaryModelId = "", fallbackModelIds = listOf("", "vision-1")),
            hasImage = true,
            availableVisionModels = listOf(AvailableVisionModel("vision-1", true)),
        )
        assertEquals("vision-1", decision.modelId)
    }

    // ------------------------------------------------------- host model mapping

    @Test
    fun hostVisionModelsProjectCapabilitiesVisionFlag() {
        val models = hostVisionModels(
            listOf(
                HostVisionModel("sees", capabilities(vision = true)),
                HostVisionModel("blind", capabilities(vision = false)),
                HostVisionModel("unknown", null),
            ),
        )
        assertEquals(
            listOf(
                AvailableVisionModel("sees", true),
                AvailableVisionModel("blind", false),
                AvailableVisionModel("unknown", null),
            ),
            models,
        )
        assertTrue(hostVisionModels(emptyList()).isEmpty())
    }

    @Test
    fun historyRowsCarryTheirFieldsVerbatim() {
        val image = ImageHistoryRow(id = "i1", prompt = "a cat", path = "/tmp/cat.png", createdAtMs = 42L)
        assertEquals("a cat", image.prompt)
        assertEquals(42L, image.createdAtMs)
        val video = VideoHistoryRow(
            id = "v1", prompt = "waves", path = "/tmp/w.mp4",
            durationSec = 5, aspect = "16:9", resolution = "720p", createdAtMs = 43L,
        )
        assertEquals(5, video.durationSec)
        assertEquals("16:9", video.aspect)
        assertEquals("720p", video.resolution)
    }

    @Test
    fun videoGenStageEnumHasNoPercentStage() {
        assertEquals(
            listOf("Submitted", "Queued", "Running", "Done", "Failed"),
            VideoGenStage.entries.map { it.name },
        )
    }
}
