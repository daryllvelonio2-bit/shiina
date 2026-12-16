package com.example.shiina.voice

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * JVM tests for the pure halves of [SherpaOfflineStt]: PCM scaling ([SherpaOfflineStt.toFloat])
 * and pack-shape detection ([SherpaOfflineStt.detectShape]) over temp directories.
 * No Android, and the sherpa native library is never touched: a supported pack is
 * only classified, never loaded; the one constructor test uses an unsupported pack,
 * which fails fast in `init` before any native recognizer is created.
 */
class SherpaOnnxBackendTest {

    private fun tempDir(): File = Files.createTempDirectory("sherpa-backend-test").toFile()

    private fun packDir(vararg names: String): File {
        val dir = tempDir()
        names.forEach { File(dir, it).writeBytes(byteArrayOf(1)) }
        return dir
    }

    private fun assertUnsupported(shape: SherpaOfflineStt.Shape, vararg needles: String): String {
        assertTrue("expected Unsupported but was $shape", shape is SherpaOfflineStt.Shape.Unsupported)
        val reason = (shape as SherpaOfflineStt.Shape.Unsupported).reason
        needles.forEach { needle -> assertTrue("reason '$reason' should contain '$needle'", needle in reason) }
        return reason
    }

    // ------------------------------------------------------------ toFloat

    @Test
    fun toFloatScalesPcmBy32768() {
        val f = SherpaOfflineStt.toFloat(shortArrayOf(0, 16384, -16384, Short.MIN_VALUE, Short.MAX_VALUE))
        assertEquals(0f, f[0], 0f)
        assertEquals(0.5f, f[1], 0f)
        assertEquals(-0.5f, f[2], 0f)
        assertEquals(-1f, f[3], 0f)
        assertEquals(32767f / 32768f, f[4], 0f)
        assertEquals(0, SherpaOfflineStt.toFloat(ShortArray(0)).size)
    }

    // ------------------------------------------------------------ SenseVoice shapes

    @Test
    fun detectShapeSenseVoiceModelOnnxAndTokens() {
        val pack = packDir("tokens.txt", "model.onnx")
        try {
            assertEquals(
                SherpaOfflineStt.Shape.SenseVoice(
                    tokens = File(pack, "tokens.txt"),
                    model = File(pack, "model.onnx"),
                ),
                SherpaOfflineStt.detectShape(pack),
            )
        } finally {
            pack.deleteRecursively()
        }
    }

    @Test
    fun detectShapeSenseVoiceModelInt8AndTokens() {
        // Shiina's sensevoice-small-int8 file names.
        val pack = packDir("tokens.txt", "model.int8.onnx")
        try {
            assertEquals(
                SherpaOfflineStt.Shape.SenseVoice(
                    tokens = File(pack, "tokens.txt"),
                    model = File(pack, "model.int8.onnx"),
                ),
                SherpaOfflineStt.detectShape(pack),
            )
        } finally {
            pack.deleteRecursively()
        }
    }

    // ------------------------------------------------------------ Whisper shapes

    @Test
    fun detectShapeWhisperEncoderDecoderTokens() {
        val pack = packDir("tiny.en-encoder.onnx", "tiny.en-decoder.onnx", "tiny.en-tokens.txt")
        try {
            assertEquals(
                SherpaOfflineStt.Shape.Whisper(
                    encoder = File(pack, "tiny.en-encoder.onnx"),
                    decoder = File(pack, "tiny.en-decoder.onnx"),
                    tokens = File(pack, "tiny.en-tokens.txt"),
                ),
                SherpaOfflineStt.detectShape(pack),
            )
        } finally {
            pack.deleteRecursively()
        }
    }

    @Test
    fun detectShapeWhisperInt8Names() {
        // Shiina's whisper-base-int8 file names.
        val pack = packDir("base-encoder.int8.onnx", "base-decoder.int8.onnx", "base-tokens.txt")
        try {
            assertEquals(
                SherpaOfflineStt.Shape.Whisper(
                    encoder = File(pack, "base-encoder.int8.onnx"),
                    decoder = File(pack, "base-decoder.int8.onnx"),
                    tokens = File(pack, "base-tokens.txt"),
                ),
                SherpaOfflineStt.detectShape(pack),
            )
        } finally {
            pack.deleteRecursively()
        }
    }

    @Test
    fun detectShapeWhisperWinsWhenBothShapesPresent() {
        val pack = packDir("model.onnx", "tokens.txt", "tiny.en-encoder.onnx", "tiny.en-decoder.onnx")
        try {
            val shape = SherpaOfflineStt.detectShape(pack)
            assertTrue("expected Whisper but was $shape", shape is SherpaOfflineStt.Shape.Whisper)
            val whisper = shape as SherpaOfflineStt.Shape.Whisper
            assertEquals(File(pack, "tiny.en-encoder.onnx"), whisper.encoder)
            assertEquals(File(pack, "tiny.en-decoder.onnx"), whisper.decoder)
            assertEquals(File(pack, "tokens.txt"), whisper.tokens)
        } finally {
            pack.deleteRecursively()
        }
    }

    // ------------------------------------------------------------ unsupported shapes

    @Test
    fun detectShapeEmptyDirIsUnsupported() {
        val pack = tempDir()
        try {
            assertUnsupported(SherpaOfflineStt.detectShape(pack), "tokens.txt", "model.onnx", "encoder", "decoder")
        } finally {
            pack.deleteRecursively()
        }
    }

    @Test
    fun detectShapeTokensOnlyIsUnsupported() {
        val pack = packDir("tokens.txt")
        try {
            assertUnsupported(SherpaOfflineStt.detectShape(pack), "model.onnx", "encoder", "decoder")
        } finally {
            pack.deleteRecursively()
        }
    }

    @Test
    fun detectShapeModelOnlyIsUnsupported() {
        // The shape of Shiina's single-file zipformer/paraformer catalog downloads.
        val pack = packDir("model.onnx")
        try {
            assertUnsupported(SherpaOfflineStt.detectShape(pack), "tokens.txt")
        } finally {
            pack.deleteRecursively()
        }
    }

    @Test
    fun detectShapeEncoderOnlyIsUnsupported() {
        // The shape of Shiina's single-file whisper-tiny catalog download.
        val pack = packDir("tiny.en-encoder.onnx")
        try {
            assertUnsupported(SherpaOfflineStt.detectShape(pack), "decoder", "tokens")
        } finally {
            pack.deleteRecursively()
        }
    }

    @Test
    fun detectShapeMissingDirIsUnsupported() {
        val base = tempDir()
        try {
            val missing = File(base, "does-not-exist")
            assertUnsupported(SherpaOfflineStt.detectShape(missing), "tokens.txt", "model.onnx")
        } finally {
            base.deleteRecursively()
        }
    }

    // ------------------------------------------------------------ constructor fail-fast

    @Test
    fun unsupportedPackFailsFastWithIllegalStateBeforeNativeLoad() {
        // Throws during shape detection in init, before OfflineRecognizer is created,
        // so this is safe on the JVM (no native library present).
        val pack = tempDir()
        try {
            try {
                SherpaOfflineStt(pack)
                fail("expected IllegalStateException for an empty pack directory")
            } catch (e: IllegalStateException) {
                assertTrue("message '${e.message}' should name the missing tokens file", "tokens.txt" in (e.message ?: ""))
                assertTrue("message '${e.message}' should name the missing model file", "model.onnx" in (e.message ?: ""))
            }
        } finally {
            pack.deleteRecursively()
        }
    }
}
