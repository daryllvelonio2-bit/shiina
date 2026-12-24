package com.example.shiina.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * M31/M33 — the single system-package constants and the one device-identity
 * read are the only spellings in app sources:
 * - system packages: the literals "com.android.systemui" and the framework
 *   package "android" (as a package name, not "android:id/...") survive
 *   only inside [SystemPackages] itself; every consumer names
 *   [SystemPackages.SYSTEM_UI] / [SystemPackages.FRAMEWORK]. The
 *   clipboard-overlay extra key derives from SYSTEM_UI.
 * - device identity: Build identity fields (model/brand/product/device/
 *   manufacturer/display/incremental, version string, supported ABIs) are
 *   read only in [DeviceProfiles]; consumers use identity/family/current.
 *   SDK-int gates (Build.VERSION.SDK_INT / VERSION_CODES) are platform
 *   checks, not identity, and are not policed here.
 * Source-scanning like core's SingleEntryTest: code lines only (whole-line
 * comments excluded); test sources are not scanned.
 */
class SystemPackagesSingleReadTest {

    private val mainRoot = File("src/main/java/com/example/shiina")
    private val systemPackages = File(mainRoot, "device/SystemPackages.kt").canonicalPath
    private val deviceProfiles = File(mainRoot, "device/DeviceProfiles.kt").canonicalPath

    /** Code lines in the source (whole-line comments do not count). */
    private fun codeLines(): List<Triple<File, Int, String>> {
        return mainRoot.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line ->
                val t = line.trim()
                if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) null else Triple(f, i + 1, line)
            }
        }.toList()
    }

    private fun offenders(predicate: (File, String) -> Boolean): List<String> = codeLines()
        .filter { (f, _, line) -> predicate(f, line) }
        .map { (f, n, line) -> "${f.path}:$n: ${line.trim()}" }

    @Test fun sourcesAreFound() {
        assertTrue("app main sources not found (working directory should be app/)", mainRoot.isDirectory)
        assertTrue(File(systemPackages).isFile)
        assertTrue(File(deviceProfiles).isFile)
        assertTrue(codeLines().any { (_, _, line) -> "SystemPackages.SYSTEM_UI" in line })
    }

    @Test fun systemUiLiteralLivesOnlyInSystemPackages() {
        val bad = offenders { f, line ->
            f.canonicalPath != systemPackages && "\"com.android.systemui\"" in line
        }
        assertTrue("system-UI literal outside SystemPackages (use SystemPackages.SYSTEM_UI):\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun clipboardOverlayExtraDerivesFromSystemUi() {
        val shellService = File(mainRoot, "cap/phone/shell/ShellService.kt")
        assertTrue(shellService.isFile)
        val extraLine = shellService.readLines().firstOrNull { "EXTRA_SUPPRESS_CLIPBOARD_OVERLAY" in it && "const val" in it }
        assertTrue("EXTRA_SUPPRESS_CLIPBOARD_OVERLAY not found in ShellService", extraLine != null)
        assertTrue(
            "clipboard-overlay extra must derive from SystemPackages.SYSTEM_UI: $extraLine",
            "SystemPackages.SYSTEM_UI" in extraLine!!,
        )
    }

    @Test fun frameworkPackageLiteralLivesOnlyInSystemPackages() {
        // The bare package name "android" (framework package), not resource ids like "android:id/...".
        val bad = offenders { f, line ->
            f.canonicalPath != systemPackages && Regex(""""android"""").containsMatchIn(line)
        }
        assertTrue("framework-package literal outside SystemPackages (use SystemPackages.FRAMEWORK):\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun buildIdentityFieldsAreReadOnlyInDeviceProfiles() {
        val identityField = Regex(
            """\bBuild\.(MODEL|BRAND|PRODUCT|DEVICE|MANUFACTURER|DISPLAY|FINGERPRINT|ID|HARDWARE|BOARD|BOOTLOADER|CPU_ABI|SUPPORTED_ABIS)\b""" +
                """|\bBuild\.VERSION\.(RELEASE|INCREMENTAL)\b"""
        )
        val bad = offenders { f, line ->
            f.canonicalPath != deviceProfiles && identityField.containsMatchIn(line)
        }
        assertTrue("device-identity Build read outside DeviceProfiles (use DeviceProfiles.identity/family/current):\n" + bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun identityModelNameSpelling() {
        // The one derived spelling every consumer shares (feedback, diagnostics,
        // self-check, update ABI): maker dropped when the model already has it.
        assertEquals("Google Pixel 7", DeviceIdentity.modelName("Google", "Pixel 7"))
        assertEquals("google Pixel 7", DeviceIdentity.modelName("Google", "google Pixel 7"))
        assertEquals("Xiaomi 2107113SG", DeviceIdentity.modelName("Xiaomi", "2107113SG"))
        val identity = DeviceIdentity("Google", "Pixel 7", "15", 35, listOf("arm64-v8a"))
        assertEquals("Google Pixel 7", identity.modelName)
    }
}
