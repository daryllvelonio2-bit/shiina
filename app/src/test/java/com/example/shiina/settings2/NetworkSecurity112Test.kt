package com.example.shiina.settings2

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * IMP-112 — source-scan guard (pure JVM, no Android): the global
 * `usesCleartextTraffic="true"` stays gone, the network security config
 * permits cleartext only for loopback hosts, and every secret input
 * named by the item stays masked ([PasswordVisualTransformation] via
 * `secret =` / [com.example.shiina.ui.components.SecretField], plus a
 * Password keyboard type).
 *
 * Working directory is the app module (`src/main/...`), like
 * SystemPackagesSingleReadTest. Code lines only (whole-line comments
 * excluded) so the explanatory comments quoting the old attribute
 * cannot false-positive.
 */
class NetworkSecurity112Test {

    private val manifest = File("src/main/AndroidManifest.xml")
    private val nsc = File("src/main/res/xml/network_security_config.xml")
    private val mainRoot = File("src/main/java/com/example/shiina")

    private fun codeText(f: File): String = f.readLines()
        .filterNot { val t = it.trim(); t.startsWith("//") || t.startsWith("*") || t.startsWith("/*") || t.startsWith("<!--") }
        .joinToString("\n")

    private fun fileOf(vararg parts: String): File = parts.fold(mainRoot) { acc, p -> File(acc, p) }

    @Test
    fun sourcesAreFound() {
        assertTrue("app main sources not found (working directory should be app/)", mainRoot.isDirectory)
        assertTrue(manifest.isFile)
        assertTrue(nsc.isFile)
    }

    @Test
    fun manifestUsesNetworkSecurityConfigNotGlobalCleartext() {
        val text = codeText(manifest)
        assertTrue("manifest must reference @xml/network_security_config", text.contains("android:networkSecurityConfig=\"@xml/network_security_config\""))
        assertFalse("global usesCleartextTraffic must stay removed", text.contains("usesCleartextTraffic=\"true\""))
    }

    @Test
    fun networkConfigAllowsCleartextOnlyForLoopback() {
        val text = codeText(nsc)
        assertTrue(text.contains("<base-config cleartextTrafficPermitted=\"false\""))
        assertTrue(text.contains(">localhost</domain>"))
        assertTrue(text.contains(">127.0.0.1</domain>"))
        // No public host and no CIDR pseudo-domain may ride the true block.
        assertFalse(text.contains("192.168.0.0/16"))
        assertFalse(text.contains("example.com"))
        assertFalse(text.contains("<domain includeSubdomains=\"true\""))
    }

    @Test
    fun secretFieldsAreMaskedWithPasswordKeyboard() {
        val controls = codeText(fileOf("ui", "components", "Controls.kt"))
        // SecretField masks and requests the password keyboard.
        assertTrue("SecretField must pass secret (PasswordVisualTransformation)", controls.contains("secret = !showValue"))
        assertTrue("SecretField must use KeyboardType.Password", controls.contains("KeyboardType.Password"))
        assertTrue("ShiinaTextField secret branch must mask", controls.contains("PasswordVisualTransformation()"))

        val pooledAndDecision = codeText(fileOf("settings2", "ModelsParityRoot.kt"))
        assertTrue("pooled key must use SecretField", pooledAndDecision.contains("SecretField(\"Add pooled key\""))
        assertTrue("decision key must use SecretField", pooledAndDecision.contains("SecretField(\"API key\""))

        val webSearch = codeText(fileOf("settings2", "WebSearchRoot.kt"))
        assertTrue("WebSearch API key must stay secret-masked", webSearch.contains("secret = !showKey"))
        assertTrue("WebSearch API key must use KeyboardType.Password", webSearch.contains("KeyboardType.Password"))

        val unlock = codeText(fileOf("phoneops", "PhoneSplashAndScreenOffSection.kt"))
        assertTrue("auto-unlock credential must use PasswordVisualTransformation", unlock.contains("PasswordVisualTransformation()"))
        assertTrue("PIN kind must use NumberPassword", unlock.contains("KeyboardType.NumberPassword"))
        assertTrue("password kind must use KeyboardType.Password", unlock.contains("KeyboardType.Password"))
    }
}
