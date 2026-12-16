package com.example.shiina.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * JVM tests for the pure halves added by the P152 hardening pass in
 * [VoicePacksStore]: the fail-closed enable gate ([VoicePacksStore.availabilityFor]),
 * untrusted-name sanitising ([VoicePacksStore.safeChildName]), separator-aware
 * containment ([VoicePacksStore.isInsideDir]) and the symlink-safe,
 * root-confined delete ([VoicePacksStore.deleteTreeInside]). No Android, no
 * sherpa runtime: the gate is exercised as a pure boolean matrix, which is
 * exactly how it fails closed when `app/libs/sherpa-onnx-2.0.3-static.aar`
 * and `com.k2fsa.sherpa.onnx.*` are absent from the build.
 */
class VoicePacksStoreGateTest {

    private fun tempDir(): File = Files.createTempDirectory("voice-pack-gate-test").toFile()

    // ------------------------------------------------------------ enable gate

    @Test
    fun gateOpensOnlyWithApiLibAndModelFiles() {
        val ready = VoicePacksStore.availabilityFor(libPresent = true, apiPresent = true, modelCount = 2)
        assertTrue(ready.available)
        assertTrue(ready.missing.isEmpty())
        assertEquals(2, ready.modelCount)
    }

    @Test
    fun gateStaysClosedAndNamesEachMissingSherpaPiece() {
        val noApi = VoicePacksStore.availabilityFor(libPresent = true, apiPresent = false, modelCount = 1)
        assertFalse(noApi.available)
        assertEquals(1, noApi.missing.size)
        assertTrue(noApi.missing.single().contains("com.k2fsa.sherpa.onnx.OfflineRecognizer"))
        assertTrue(noApi.missing.single().contains("app/libs/sherpa-onnx-2.0.3-static.aar"))

        val noLib = VoicePacksStore.availabilityFor(libPresent = false, apiPresent = true, modelCount = 1)
        assertFalse(noLib.available)
        assertEquals(1, noLib.missing.size)
        assertTrue(noLib.missing.single().contains("native library"))
        assertTrue(noLib.missing.single().contains("app/libs/sherpa-onnx-2.0.3-static.aar"))

        val neither = VoicePacksStore.availabilityFor(libPresent = false, apiPresent = false, modelCount = 1)
        assertFalse(neither.available)
        assertEquals(2, neither.missing.size)
    }

    @Test
    fun gateStaysClosedWithoutModelFilesEvenWhenSherpaPresent() {
        val empty = VoicePacksStore.availabilityFor(libPresent = true, apiPresent = true, modelCount = 0)
        assertFalse(empty.available)
        assertEquals(listOf("no model files in this pack folder"), empty.missing)

        val negative = VoicePacksStore.availabilityFor(libPresent = true, apiPresent = true, modelCount = -3)
        assertFalse(negative.available)
        assertEquals(0, negative.modelCount)
    }

    // ------------------------------------------------------------ name safety

    @Test
    fun safeChildNameStripsPathsAndTraversal() {
        assertEquals("model.onnx", VoicePacksStore.safeChildName("../../evil/model.onnx", "model.bin"))
        assertEquals("win.onnx", VoicePacksStore.safeChildName("..\\..\\win.onnx", "model.bin"))
        assertEquals("model.bin", VoicePacksStore.safeChildName("..", "model.bin"))
        assertEquals("model.bin", VoicePacksStore.safeChildName(".", "model.bin"))
        assertEquals("model.bin", VoicePacksStore.safeChildName("   ", "model.bin"))
        assertEquals("hidden", VoicePacksStore.safeChildName(".hidden", "model.bin"))
        assertEquals("my-model--1-.onnx", VoicePacksStore.safeChildName("my model (1).onnx", "model.bin"))
        assertEquals("model.onnx", VoicePacksStore.safeChildName("model.onnx", "model.bin"))
    }

    @Test
    fun isInsideDirIsSeparatorAwareAgainstSiblingPrefixes() {
        val base = tempDir()
        try {
            val root = File(base, "pack").apply { mkdirs() }
            assertTrue(VoicePacksStore.isInsideDir(root, File(root, "model.onnx")))
            assertTrue(VoicePacksStore.isInsideDir(root, File(root, "sub/model.onnx")))
            // The sibling-prefix case a plain startsWith(canonicalPath) passes:
            assertFalse(VoicePacksStore.isInsideDir(root, File(base, "pack-evil/model.onnx")))
            assertFalse(VoicePacksStore.isInsideDir(root, root))
            assertFalse(VoicePacksStore.isInsideDir(root, File(base, "outside.onnx")))
        } finally {
            base.deleteRecursively()
        }
    }

    // ------------------------------------------------------------ safe delete

    @Test
    fun deleteTreeInsideRemovesPackButNotSymlinkTarget() {
        val base = tempDir()
        try {
            val root = File(base, "voice-packs").apply { mkdirs() }
            val pack = File(root, "pack/sub").apply { mkdirs() }
            File(pack, "model.onnx").writeBytes(byteArrayOf(1))
            val outside = File(base, "outside").apply { mkdirs() }
            File(outside, "keep.txt").writeText("keep")
            val linked = runCatching {
                Files.createSymbolicLink(File(pack.parentFile, "link").toPath(), outside.toPath())
            }.isSuccess
            assumeTrue("symlinks unavailable in this environment", linked)

            assertTrue(VoicePacksStore.deleteTreeInside(root, File(root, "pack")))
            assertFalse(File(root, "pack").exists())
            assertTrue(File(outside, "keep.txt").isFile)
            assertEquals("keep", File(outside, "keep.txt").readText())
        } finally {
            runCatching { File(base, "outside").deleteRecursively() }
            base.deleteRecursively()
        }
    }

    @Test
    fun deleteTreeInsideRefusesOutsideRootAndRootItself() {
        val base = tempDir()
        try {
            val root = File(base, "voice-packs").apply { mkdirs() }
            val outside = File(base, "outside").apply { mkdirs() }
            File(outside, "keep.txt").writeText("keep")

            assertFalse(VoicePacksStore.deleteTreeInside(root, outside))
            assertTrue(File(outside, "keep.txt").isFile)

            assertFalse(VoicePacksStore.deleteTreeInside(root, root))
            assertTrue(root.isDirectory)
        } finally {
            base.deleteRecursively()
        }
    }
}
