package com.example.shiina.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * JVM tests for the pure filesystem half of [VoicePacksStore]: [VoicePacksStore.modelFiles]
 * reads a plain [File] tree, so a temp directory exercises it honestly with
 * no Android. The Context-bound halves (root/scan/enabled marker, SAF import,
 * sherpa native-lib presence via ApplicationInfo) need Android and are
 * harness-only; [VoicePacksStore.PackAvailability] is a plain data holder.
 *
 * JVM-safety note: loading [VoicePacksStore] must not touch android.jar
 * stubs — its pure members only use java.io.File.
 */
class VoicePacksStoreTest {

    private fun tempDir(): File = Files.createTempDirectory("voice-pack-test").toFile()

    @Test
    fun modelFilesListsOnlyNonEmptyRegularFilesSortedByName() {
        val pack = tempDir()
        try {
            File(pack, "b-model.onnx").writeBytes(byteArrayOf(1))
            File(pack, "a-model.onnx").writeBytes(byteArrayOf(1, 2))
            File(pack, "empty.bin").writeBytes(ByteArray(0))
            File(pack, "nested").mkdir()
            File(pack, "nested/inner.onnx").writeBytes(byteArrayOf(9))

            val files = VoicePacksStore.modelFiles(pack)
            assertEquals(listOf("a-model.onnx", "b-model.onnx"), files.map { it.name })
        } finally {
            pack.deleteRecursively()
        }
    }

    @Test
    fun modelFilesIsEmptyForEmptyAndMissingDirs() {
        val pack = tempDir()
        try {
            assertTrue(VoicePacksStore.modelFiles(pack).isEmpty())
            assertTrue(VoicePacksStore.modelFiles(File(pack, "does-not-exist")).isEmpty())
        } finally {
            pack.deleteRecursively()
        }
    }

    @Test
    fun availabilityDataClassCarriesCountsVerbatim() {
        val ready = VoicePacksStore.PackAvailability(
            available = true,
            missing = emptyList(),
            modelCount = 3,
        )
        assertTrue(ready.available)
        assertEquals(3, ready.modelCount)

        val blocked = VoicePacksStore.PackAvailability(
            available = false,
            missing = listOf("sherpa runtime library is not in this build"),
            modelCount = 0,
        )
        assertEquals(false, blocked.available)
        assertEquals(1, blocked.missing.size)
    }
}
