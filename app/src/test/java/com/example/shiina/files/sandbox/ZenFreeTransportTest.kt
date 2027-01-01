package com.example.shiina.files.sandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMP-122 seams: forwarder allowlist + per-launch secret (pure helpers). */
class ZenFreeTransportTest {

    @Test
    fun targetAllowedAcceptsOpencodeHttps() {
        assertTrue(ZenFreeTransport.targetAllowed(null))
        assertTrue(ZenFreeTransport.targetAllowed(ZenFreeTransport.DEFAULT_TARGET))
        assertTrue(ZenFreeTransport.targetAllowed("https://opencode.ai/inference/openai/v1/chat/completions"))
        assertTrue(ZenFreeTransport.targetAllowed("https://api.opencode.ai/v1/chat/completions"))
    }

    @Test
    fun targetAllowedRejectsSsrfTargets() {
        assertFalse(ZenFreeTransport.targetAllowed("http://opencode.ai/v1/chat/completions"))
        assertFalse(ZenFreeTransport.targetAllowed("https://example.com/v1"))
        assertFalse(ZenFreeTransport.targetAllowed("https://127.0.0.1:8080/admin"))
        assertFalse(ZenFreeTransport.targetAllowed("https://10.0.0.5/"))
        assertFalse(ZenFreeTransport.targetAllowed("https://169.254.169.254/latest/meta-data/"))
        assertFalse(ZenFreeTransport.targetAllowed("https://opencode.ai.evil.com/v1"))
        assertFalse(ZenFreeTransport.targetAllowed("https://evilopencode.ai/v1"))
        assertFalse(ZenFreeTransport.targetAllowed("file:///etc/passwd"))
        assertFalse(ZenFreeTransport.targetAllowed("not a url"))
    }

    @Test
    fun secretMatchesIsExactAndNullSafe() {
        val s = ZenFreeTransport.newSecret()
        assertTrue(s.length == 64)
        assertTrue(ZenFreeTransport.secretMatches(s, s))
        val other = if (s.last() == '0') '1' else '0'
        assertFalse(ZenFreeTransport.secretMatches(s.dropLast(1) + other, s))
        assertFalse(ZenFreeTransport.secretMatches(s, s + "x"))
        assertFalse(ZenFreeTransport.secretMatches(null, s))
        assertFalse(ZenFreeTransport.secretMatches(s, null))
        assertFalse(ZenFreeTransport.secretMatches("", s))
        assertFalse(ZenFreeTransport.secretMatches(s, ""))
    }

    @Test
    fun newSecretIsFreshPerCall() {
        assertTrue(ZenFreeTransport.newSecret() != ZenFreeTransport.newSecret())
    }

    @Test
    fun allowlistPrefixMatchesDefaultTarget() {
        assertEquals("https://opencode.ai/", ZenFreeTransport.ALLOWED_TARGET_PREFIX)
        assertTrue(ZenFreeTransport.DEFAULT_TARGET.startsWith(ZenFreeTransport.ALLOWED_TARGET_PREFIX))
    }

    // ---- Automatic pinned install (selecting Free downloads resources) ----

    @Test
    fun pinnedCliPackageIsVersionedMuslArm64WithRealDigest() {
        assertEquals("2.7.0", ZenFreeTransport.CLI_PACKAGE_VERSION)
        assertEquals(
            "https://registry.npmjs.org/@opencode/cli-linux-arm64-musl/-/cli-linux-arm64-musl-2.7.0.tgz",
            ZenFreeTransport.CLI_PACKAGE_URL,
        )
        assertTrue(ZenFreeTransport.CLI_PACKAGE_URL.contains(ZenFreeTransport.CLI_PACKAGE_VERSION))
        // The pin must be a real 64-hex SHA-256, never the old blank "refuse" value.
        assertTrue(ZenFreeTransport.CLI_PACKAGE_SHA256.matches(Regex("[0-9a-f]{64}")))
        assertEquals(ZenFreeTransport.CLI_PACKAGE_SHA256, ZenFreeTransport.INSTALLER_SHA256)
    }

    @Test
    fun installScriptDownloadsVerifiesAndInstallsWithoutALaunchingShell() {
        val script = ZenFreeTransport.buildInstallScript()
        // Downloads exactly the pinned tarball …
        assertTrue(script.contains("curl -fsSL -o /tmp/shiina-cli/cli.tgz ${ZenFreeTransport.CLI_PACKAGE_URL}"))
        // … verifies it against the pin before unpacking …
        assertTrue(script.contains("'${ZenFreeTransport.CLI_PACKAGE_SHA256}' '/tmp/shiina-cli/cli.tgz' | sha256sum -c -"))
        assertTrue(script.indexOf("sha256sum -c") < script.indexOf("tar -xzf"))
        // … then installs the bundled binary where detectOpencode looks.
        assertTrue(script.contains("cp /tmp/shiina-cli/package/bin/opencode ~/.opencode/bin/opencode"))
        assertTrue(script.contains("chmod 755 ~/.opencode/bin/opencode"))
        // POSIX sh only (the sandbox rootfs has no bash): a single chained command.
        assertFalse(script.contains("bash"))
        assertFalse(script.contains("\n"))
    }

    @Test
    fun freeSetupStateCoversIdleDownloadingReadyFailed() {
        // The popup keys off this flow: idle until first start, downloading
        // during install, ready/failed afterwards (next attempt retries).
        assertEquals(
            listOf(
                FreeSetupState.Idle,
                FreeSetupState.Downloading,
                FreeSetupState.Ready,
                FreeSetupState.Failed,
            ),
            FreeSetupState.values().toList(),
        )
        assertEquals(FreeSetupState.Idle, ZenFreeTransport.setupState.value)
    }
}
