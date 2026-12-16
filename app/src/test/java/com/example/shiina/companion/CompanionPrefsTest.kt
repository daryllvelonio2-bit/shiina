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
