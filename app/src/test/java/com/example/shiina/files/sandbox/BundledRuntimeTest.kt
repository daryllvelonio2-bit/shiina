package com.example.shiina.files.sandbox

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * IMP-018: assets/runtime/packages.json must describe the exact
 * rootfs.tar.xz build pinned by [BundledRuntime] (its version suffix is the
 * first 12 hex chars of the archive's SHA-256), and the dead xterm.js
 * assets/terminal/ bundle must stay deleted.
 */
class BundledRuntimeTest {

    private fun packagesJson(): File {
        val rel = "src/main/assets/runtime/packages.json"
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            val direct = File(dir, rel)
            if (direct.isFile) return direct
            val nested = File(dir, "app/$rel")
            if (nested.isFile) return nested
            dir = dir.parentFile
        }
        error("packages.json not found walking up from ${System.getProperty("user.dir")}")
    }

    @Test fun packagesJsonVersionMatchesBundledRuntimeVersion() {
        val parsed = JSONObject(packagesJson().readText(Charsets.UTF_8))
        assertEquals(BundledRuntime.VERSION, parsed.getString("version"))
        assertTrue(
            "version suffix must be the rootfs SHA-256 prefix",
            BundledRuntime.VERSION.endsWith(BundledRuntime.SHA256.take(12)),
        )
    }

    @Test fun deadTerminalAssetBundleIsAbsent() {
        val assetsDir = packagesJson().parentFile.parentFile
        assertFalse("assets/terminal/ is dead (IMP-018)", File(assetsDir, "terminal").exists())
    }
}
