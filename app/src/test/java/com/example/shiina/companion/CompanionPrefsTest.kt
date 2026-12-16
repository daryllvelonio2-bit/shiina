package com.example.shiina.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure halves of P205 companion groundwork:
 * [CompanionProbe] early exits (no socket), [CompanionInstall] command
 * strings, [CompanionPrefs] token masking/generation shape, and
 * [CompanionConfig] defaults. File I/O + live probe need a Context/network.
 */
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
            "pipx install 'git+https://github.com/wangzan101/Mika.git@v0.1.0#subdirectory=companions/mika'",
            CompanionInstall.cliInstall("v0.1.0"),
        )
        assertTrue(CompanionInstall.cliUpdate("v0.2.0").contains("--force"))
        assertTrue(CompanionInstall.cliUpdate("v0.2.0").contains("@v0.2.0"))
        assertEquals("pipx uninstall mika-phone-cli", CompanionInstall.CLI_REMOVE)
        assertEquals("mika-phone-cli", CompanionInstall.PIPX_PACKAGE)
        assertEquals("mika --version", CompanionInstall.cliVersionCheck())
    }

    @Test
    fun skillLayoutAndScriptCheckNameBothFiles() {
        assertEquals(
            "<skills>/mika/SKILL.md + <skills>/mika/scripts/mika_cli.py",
            CompanionInstall.skillLayout("<skills>"),
        )
        assertEquals(
            "python3 <skills>/mika/scripts/mika_cli.py --version",
            CompanionInstall.skillScriptCheck("<skills>"),
        )
    }

    @Test
    fun connectCommandsOmitOrIncludeSerial() {
        assertEquals(
            listOf("mika devices --json", "mika connect --json", "mika doctor --json"),
            CompanionInstall.connectCommands(),
        )
        assertEquals(
            listOf(
                "mika devices --json",
                "mika connect --device SERIAL1 --json",
                "mika doctor --device SERIAL1 --json",
            ),
            CompanionInstall.connectCommands("SERIAL1"),
        )
        assertEquals(CompanionInstall.connectCommands(), CompanionInstall.connectCommands("  "))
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
