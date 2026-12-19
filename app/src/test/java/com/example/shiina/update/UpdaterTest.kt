package com.example.shiina.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * P230/P231 — JVM tests for the pure halves of [Updater]: mirror→API URL
 * conversion, release JSON parsing, version comparison, APK choice,
 * verification labels and SHA-256 hexing. The network/install paths need
 * a device and are exercised on-device only.
 */
class UpdaterTest {

    // ------------------------------------------------------------ apiUrlFor

    @Test
    fun githubReleasePageBecomesLatestApiUrl() {
        assertEquals(
            "https://api.github.com/repos/daryllvelonio2-bit/shiina/releases/latest",
            Updater.apiUrlFor("https://github.com/daryllvelonio2-bit/shiina/releases"),
        )
        assertEquals(
            "https://api.github.com/repos/o/r/releases/latest",
            Updater.apiUrlFor("github.com/o/r/releases"),
        )
        assertEquals(
            "https://api.github.com/repos/o/r/releases/latest",
            Updater.apiUrlFor("https://www.github.com/o/r/"),
        )
    }

    @Test
    fun apiUrlsAndLatestEndpointsPassThrough() {
        assertEquals(
            "https://api.github.com/repos/o/r/releases/latest",
            Updater.apiUrlFor("https://api.github.com/repos/o/r/releases/latest"),
        )
        assertEquals(
            "https://mirror.example/releases/latest",
            Updater.apiUrlFor("https://mirror.example/releases/latest"),
        )
    }

    @Test
    fun unrecognisedMirrorsReturnNull() {
        assertNull(Updater.apiUrlFor(""))
        assertNull(Updater.apiUrlFor("  "))
        assertNull(Updater.apiUrlFor("https://example.com/"))
        assertNull(Updater.apiUrlFor("https://github.com/onlyowner"))
    }

    // ------------------------------------------------------------ parseRelease

    @Test
    fun parseReleaseReadsTagAndAssets() {
        val json = """
            {"tag_name":"v1.2.0","name":"Shiina 1.2","html_url":"https://example.test/r",
             "assets":[
               {"name":"notes.txt","browser_download_url":"https://example.test/n","size":3},
               {"name":"shiina-1.2.apk","browser_download_url":"https://example.test/a.apk","digest":"sha256:abc","size":42}
             ]}
        """.trimIndent()
        val release = Updater.parseRelease(json)!!
        assertEquals("v1.2.0", release.tagName)
        assertEquals(2, release.assets.size)
        val apk = release.assets[1]
        assertEquals("sha256:abc", apk.digest)
        assertEquals(42L, apk.sizeBytes)
        assertEquals(apk, Updater.preferredApk(release))
    }

    @Test
    fun parseReleaseRejectsGarbageAndTagless() {
        assertNull(Updater.parseRelease("not json"))
        assertNull(Updater.parseRelease("{}"))
        assertNull(Updater.parseRelease("""{"tag_name":"  "}"""))
    }

    @Test
    fun preferredApkFallsBackToFirstApkThenNull() {
        val other = ReleaseInfo("v1", assets = listOf(ReleaseAsset("other.apk", "u")))
        assertEquals("other.apk", Updater.preferredApk(other)?.name)
        assertNull(Updater.preferredApk(ReleaseInfo("v1")))
    }

    // ------------------------------------------------------------ versions

    @Test
    fun compareVersionNamesUsesNumericPrefix() {
        assertTrue(Updater.compareVersionNames("v1.2.0", "1.1.9")!! > 0)
        assertTrue(Updater.compareVersionNames("1.0", "v1.0.1")!! < 0)
        assertEquals(0, Updater.compareVersionNames("v2", "2.0.0"))
        assertNull(Updater.compareVersionNames("nightly", "1.0"))
        assertNull(Updater.compareVersionNames("1.0", ""))
    }

    // ------------------------------------------------------------ labels + hash

    @Test
    fun verificationLabelsAreHonest() {
        assertTrue(Updater.verificationLabel(verified = true, hasDigest = true).startsWith("Verified"))
        assertEquals("Digest present but not matched", Updater.verificationLabel(verified = false, hasDigest = true))
        assertTrue(Updater.verificationLabel(verified = false, hasDigest = false).contains("not verified"))
    }

    @Test
    fun sha256HexMatchesKnownDigest() {
        val file: File = Files.createTempFile("shiina-updater-test", ".apk").toFile().apply {
            writeText("abc")
        }
        try {
            // SHA-256("abc") — the well-known NIST example digest.
            assertEquals(
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                Updater.sha256Hex(file),
            )
        } finally {
            file.delete()
        }
    }

    @Test
    fun parseReleaseReadsBodyAndPublishedAt() {
        val json = "{\"tag_name\":\"v2\",\"body\":\"Line one\\nLine two\"," +
            "\"published_at\":\"2026-12-20T00:00:00Z\",\"assets\":[]}"
        val release = Updater.parseRelease(json)!!
        assertEquals("Line one\nLine two", release.body)
        assertEquals("2026-12-20T00:00:00Z", release.publishedAt)
        val bare = Updater.parseRelease("{\"tag_name\":\"v2\"}")!!
        assertEquals("", bare.body)
        assertEquals("", bare.publishedAt)
    }

    @Test
    fun shouldPromptRespectsSnoozeUntilNewerVersion() {
        assertTrue(UpdatePromptStore.shouldPrompt(null, "v1.0.1"))
        assertTrue(UpdatePromptStore.shouldPrompt("", "v1.0.1"))
        assertTrue(!UpdatePromptStore.shouldPrompt("v1.0.1", "v1.0.1"))
        assertTrue(!UpdatePromptStore.shouldPrompt("v1.0.2", "v1.0.1"))
        assertTrue(UpdatePromptStore.shouldPrompt("v1.0.1", "v1.0.2"))
    }
}
