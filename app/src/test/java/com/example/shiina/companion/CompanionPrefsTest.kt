package com.example.shiina.companion

import android.app.Application
import com.example.shiina.settings.AesGcmKeyCipher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator

/**
 * JVM tests for the pure halves of P205 companion groundwork:
 * [CompanionProbe] early exits (no socket), [CompanionInstall] command
 * strings, [CompanionPrefs] token masking/generation shape, and
 * [CompanionConfig] defaults. File I/O + live probe need a Context/network.
 *
 * IMP-186: the historyEnabled round-trip below runs under Robolectric
 * (same harness as [CompanionMemo034Test]) because it exercises the real
 * sealed file save/load path through [CompanionPrefs.setHistoryEnabled];
 * the suite-level runner is Robolectric so that one test can use a real
 * Context, while the pure tests above remain plain JVM assertions.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CompanionPrefsTest {

    @Test
    fun configDefaultsAreLoopbackPortAndDisabled() {
        val c = CompanionConfig()
        assertFalse(c.lanEnabled)
        assertEquals(8765, c.port)
        assertEquals(null, c.token)
        assertEquals(null, c.lastProbeAtMs)
        assertEquals(null, c.lastProbeResult)
    }

    @Test
    fun probeRefusesBlankAndNonHttpWithoutNetwork() {
        assertEquals("No companion URL configured.", CompanionProbe.probe(""))
        assertEquals("No companion URL configured.", CompanionProbe.probe("   "))
        assertEquals(
            "Companion URL must be http:// or https://.",
            CompanionProbe.probe("ftp://phone.local"),
        )
        assertTrue(CompanionProbe.probe("ht tp://bad url").startsWith("Invalid companion URL:"))
    }

    @Test
    fun installCommandsCarryTagAndPackage() {
        assertEquals(
            "pipx install 'git+https://github.com/daryllvelonio2-bit/shiina.git@v0.1.0#subdirectory=companions/shiina'",
            CompanionInstall.cliInstall("v0.1.0"),
        )
        assertTrue(CompanionInstall.cliUpdate("v0.2.0").contains("--force"))
        assertTrue(CompanionInstall.cliUpdate("v0.2.0").contains("@v0.2.0"))
        assertEquals("pipx uninstall shiina-phone-cli", CompanionInstall.CLI_REMOVE)
        assertEquals("shiina-phone-cli", CompanionInstall.PIPX_PACKAGE)
        assertEquals("shiina --version", CompanionInstall.cliVersionCheck())
    }

    @Test
    fun skillLayoutAndScriptCheckNameBothFiles() {
        assertEquals(
            "<skills>/shiina/SKILL.md + <skills>/shiina/scripts/shiina_cli.py",
            CompanionInstall.skillLayout("<skills>"),
        )
        assertEquals(
            "python3 <skills>/shiina/scripts/shiina_cli.py --version",
            CompanionInstall.skillScriptCheck("<skills>"),
        )
    }

    @Test
    fun connectCommandsOmitOrIncludeSerial() {
        assertEquals(
            listOf("shiina devices --json", "shiina connect --json", "shiina doctor --json"),
            CompanionInstall.connectCommands(),
        )
        assertEquals(
            listOf(
                "shiina devices --json",
                "shiina connect --device SERIAL1 --json",
                "shiina doctor --device SERIAL1 --json",
            ),
            CompanionInstall.connectCommands("SERIAL1"),
        )
        assertEquals(CompanionInstall.connectCommands(), CompanionInstall.connectCommands("  "))
    }

    @Test
    fun connectCommandAndQrPayloadCarryLanUrlAndToken() {
        assertEquals(
            "shiina connect http://192.168.43.1:8765 --token abc123",
            CompanionInstall.connectCommand("192.168.43.1", 8765, "abc123"),
        )
        assertEquals(
            "shiina connect http://192.168.43.1:8765 --token ",
            CompanionInstall.connectCommand("192.168.43.1", 8765, null),
        )
        assertEquals(
            "shiina://connect?url=http%3A%2F%2F192.168.43.1%3A8765&token=abc123",
            CompanionInstall.qrPayload("192.168.43.1", 8765, "abc123"),
        )
        assertEquals(
            "shiina://connect?url=http%3A%2F%2F192.168.43.1%3A8765&token=",
            CompanionInstall.qrPayload("192.168.43.1", 8765, null),
        )
        assertEquals("https://github.com/daryllvelonio2-bit/shiina", CompanionInstall.REPO_URL)
    }

    @Test
    fun historyEnabledPersistsAcrossSetAndLoad() {
        // IMP-186: the "Allow history viewing" switch is a persisted pref:
        // default true (optBoolean default), off must survive save/load and
        // toggling back on must stick, without clobbering token/port. Runs
        // through the real sealed-save path (same in-memory AES-GCM cipher
        // tunnel as CompanionMemo034Test), restored in finally.
        val ctx = RuntimeEnvironment.getApplication()
        CompanionPrefs.file(ctx).delete()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        CompanionPrefs.testCipher = AesGcmKeyCipher { key }
        try {
            assertTrue(CompanionPrefs.save(ctx, CompanionConfig(token = "tok-imp186", port = 8801, historyEnabled = true)))
            assertTrue(CompanionPrefs.load(ctx).historyEnabled)

            assertTrue(CompanionPrefs.setHistoryEnabled(ctx, false))
            val off = CompanionPrefs.load(ctx)
            assertFalse(off.historyEnabled)
            assertEquals("tok-imp186", off.token)
            assertEquals(8801, off.port)

            assertTrue(CompanionPrefs.setHistoryEnabled(ctx, true))
            val on = CompanionPrefs.load(ctx)
            assertTrue(on.historyEnabled)
            assertEquals("tok-imp186", on.token)
            assertEquals(8801, on.port)
        } finally {
            CompanionPrefs.testCipher = null
        }
    }

    @Test
    fun tokenMaskingNeverRevealsMiddleOrShortTokens() {
        assertEquals("Not generated", CompanionPrefs.masked(null))
        assertEquals("Not generated", CompanionPrefs.masked(""))
        assertEquals("••••", CompanionPrefs.masked("short"))
        assertEquals("abcd…wxyz", CompanionPrefs.masked("abcdefghijklmnopqrstuvwxyz"))
        assertFalse(CompanionPrefs.masked("abcdefghijklmnopqrstuvwxyz").contains("mnop"))
    }

    @Test
    fun generatedTokenShapeIs48HexCharsAndUnique() {
        val a = CompanionPrefs.generateToken()
        val b = CompanionPrefs.generateToken()
        assertEquals(48, a.length)
        assertTrue(a.all { it in '0'..'9' || it in 'a'..'f' })
        assertFalse(a == b)
    }
}
