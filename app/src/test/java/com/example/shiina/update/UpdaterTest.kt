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

    @Test
    fun cleartextMirrorsAreRefusedOrUpgraded() {
        // IMP-127: cleartext release fetches are refused; the one github.com
        // page form is upgraded to the https API endpoint instead.
        assertNull(Updater.apiUrlFor("http://mirror.example/releases/latest"))
        assertNull(Updater.apiUrlFor("http://api.github.com.evil.example/repos/o/r/releases/latest"))
        assertEquals(
            "https://api.github.com/repos/o/r/releases/latest",
            Updater.apiUrlFor("http://api.github.com/repos/o/r/releases/latest"),
        )
        assertEquals(
            "https://api.github.com/repos/o/r/releases/latest",
            Updater.apiUrlFor("http://github.com/o/r/releases"),
        )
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
        assertEquals("SHA-256 digest will be verified on download", Updater.verificationLabel(verified = false, hasDigest = true))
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

    // ------------------------------------------------------------ IMP-023 cooldown

    @Test
    fun autoCheckCooldownIsSixHoursAndDueRulesArePure() {
        assertEquals(6L * 60L * 60L * 1000L, UpdatePromptStore.AUTO_CHECK_COOLDOWN_MS)
        val now = 10_000_000_000L
        // Never checked: due.
        assertTrue(UpdatePromptStore.autoCheckDue(lastCheckMs = null, nowMs = now))
        // Checked just now: not due.
        assertTrue(!UpdatePromptStore.autoCheckDue(lastCheckMs = now, nowMs = now))
        // 5 foregrounds in a minute: only the first claims.
        assertTrue(!UpdatePromptStore.autoCheckDue(lastCheckMs = now, nowMs = now + 60_000L))
        // Exactly at the boundary: due again.
        assertTrue(
            UpdatePromptStore.autoCheckDue(
                lastCheckMs = now,
                nowMs = now + UpdatePromptStore.AUTO_CHECK_COOLDOWN_MS,
            ),
        )
        // One ms before the boundary: not due.
        assertTrue(
            !UpdatePromptStore.autoCheckDue(
                lastCheckMs = now,
                nowMs = now + UpdatePromptStore.AUTO_CHECK_COOLDOWN_MS - 1L,
            ),
        )
        // Clock moved backwards: not due (quota protection).
        assertTrue(!UpdatePromptStore.autoCheckDue(lastCheckMs = now, nowMs = now - 3_600_000L))
    }

    // ------------------------------------------------------------ IMP-023 prune + space

    @Test
    fun staleApksToPruneKeepsReadyAndNewestAndDropsTmps() {
        val dir = Files.createTempDirectory("shiina-prune-test").toFile()
        try {
            val old = File(dir, "shiina-v1.apk").apply { writeText("o"); setLastModified(1_000L) }
            val mid = File(dir, "shiina-v2.apk").apply { writeText("m"); setLastModified(2_000L) }
            val ready = File(dir, "shiina-v3.apk").apply { writeText("r"); setLastModified(3_000L) }
            val tmp = File(dir, "shiina-v4.123.tmp").apply { writeText("t") }
            val other = File(dir, "notes.txt").apply { writeText("n") }

            // Ready file kept, newest other (mid) kept, old + tmp pruned, txt untouched.
            val pruned = Updater.staleApksToPrune(listOf(old, mid, ready, tmp, other), keepPath = ready.absolutePath)
            assertEquals(setOf(old.absolutePath, tmp.absolutePath), pruned.map { it.absolutePath }.toSet())

            // No ready file: newest two kept (keepCount default 1 + ... no: ready absent → only newest kept).
            val pruned2 = Updater.staleApksToPrune(listOf(old, mid, ready), keepPath = null)
            assertEquals(setOf(old.absolutePath, mid.absolutePath), pruned2.map { it.absolutePath }.toSet())

            // Single APK only: nothing to prune.
            assertTrue(Updater.staleApksToPrune(listOf(ready), keepPath = ready.absolutePath).isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun hasEnoughSpaceNeedsSizePlusHeadroomAndIgnoresUnknownSizes() {
        val mb = 1024L * 1024L
        assertTrue(Updater.hasEnoughSpace(usableBytes = 200L * mb, neededBytes = 150L * mb))
        assertTrue(!Updater.hasEnoughSpace(usableBytes = 150L * mb, neededBytes = 150L * mb))
        assertTrue(!Updater.hasEnoughSpace(usableBytes = 0L, neededBytes = 150L * mb))
        // Unknown size never blocks.
        assertTrue(Updater.hasEnoughSpace(usableBytes = 0L, neededBytes = 0L))
        assertTrue(Updater.hasEnoughSpace(usableBytes = 0L, neededBytes = -1L))
    }

    // ------------------------------------------------------------ IMP-176

    @Test
    fun prereleaseFlagAndListParsing() {
        val listJson = """
            [
              {"tag_name":"v2.0.0-beta.1","name":"next","prerelease":true,"html_url":"https://example/beta","body":"beta notes","assets":[]},
              {"tag_name":"v1.9.0","name":"stable","prerelease":false,"html_url":"https://example/stable","body":"stable notes","assets":[]}
            ]
        """.trimIndent()
        val list = Updater.parseReleaseList(listJson)!!
        assertEquals(2, list.size)
        assertTrue(list[0].prerelease)
        assertEquals(false, list[1].prerelease)
        // Null / non-array / empty refuse cleanly.
        assertNull(Updater.parseReleaseList("not json"))
        assertNull(Updater.parseReleaseList("[]"))
        assertNull(Updater.parseReleaseList("{}"))
    }

    @Test
    fun channelAcceptanceAndNewestSelection() {
        val stable = ReleaseInfo("v1.2.0")
        val pre = ReleaseInfo("v1.3.0-beta", prerelease = true)
        assertTrue(Updater.channelAccepts(UpdateChannel.STABLE, stable))
        assertTrue(!Updater.channelAccepts(UpdateChannel.STABLE, pre))
        assertTrue(Updater.channelAccepts(UpdateChannel.PRERELEASE, pre))
        // Newer pre-release wins on the pre-release channel; the stable
        // channel stays on the older stable.
        val all = listOf(stable, pre)
        assertEquals("v1.2.0", Updater.newestForChannel(all, UpdateChannel.STABLE, "v1.0.0")?.tagName)
        assertEquals("v1.3.0-beta", Updater.newestForChannel(all, UpdateChannel.PRERELEASE, "v1.0.0")?.tagName)
        // Equal numeric versions: stable beats its own beta, in either list order.
        val sameVersion = listOf(ReleaseInfo("v1.3.0-beta", prerelease = true), ReleaseInfo("v1.3.0"))
        assertEquals("v1.3.0", Updater.newestForChannel(sameVersion, UpdateChannel.PRERELEASE, "v1.0.0")?.tagName)
        assertEquals("v1.3.0", Updater.newestForChannel(sameVersion.reversed(), UpdateChannel.PRERELEASE, "v1.0.0")?.tagName)
        // Nothing acceptable / nothing comparable → null.
        assertNull(Updater.newestForChannel(listOf(pre), UpdateChannel.STABLE, "v1.0.0"))
        assertNull(Updater.newestForChannel(listOf(ReleaseInfo("garbage")), UpdateChannel.PRERELEASE, "v1.0.0"))
    }

    @Test
    fun listUrlAndCachedBytesAndNotes() {
        assertEquals(
            "https://api.github.com/repos/o/r/releases",
            Updater.listApiUrlFor("https://api.github.com/repos/o/r/releases/latest"),
        )
        assertEquals("https://mirror.example/feed", Updater.listApiUrlFor("https://mirror.example/feed"))
        val dir = Files.createTempDirectory("upd176").toFile()
        try {
            val a = File(dir, "a.apk").apply { writeBytes(ByteArray(100)) }
            val b = File(dir, "b.APK").apply { writeBytes(ByteArray(50)) }
            File(dir, "c.txt").writeBytes(ByteArray(999))
            assertEquals(150L, Updater.cachedApkBytes(listOf(a, b)))
            assertEquals(0L, Updater.cachedApkBytes(emptyList()))
        } finally {
            dir.deleteRecursively()
        }
        assertEquals("line one\nline two", Updater.displayNotes("line one  \r\nline two\t\r\n"))
        assertTrue(Updater.displayNotes("x".repeat(50), maxChars = 10).endsWith("…"))
        assertEquals("", Updater.displayNotes("   \n\n"))
    }

    @Test
    fun cachedApkListMarksKeptAndPartialAndClearable() {
        val dir = Files.createTempDirectory("upd176list").toFile()
        try {
            val keep = File(dir, "shiina-v2.apk").apply { writeBytes(ByteArray(200)); setLastModified(3_000L) }
            val old = File(dir, "shiina-v1.apk").apply { writeBytes(ByteArray(100)); setLastModified(1_000L) }
            val tmp = File(dir, "shiina-v3.123.tmp").apply { writeBytes(ByteArray(50)); setLastModified(2_000L) }
            File(dir, "notes.txt").writeBytes(ByteArray(999))
            val list = Updater.cachedApkList(listOf(old, keep, tmp), keep.absolutePath)
            // Newest first, txt excluded, kept flagged, tmp flagged partial.
            assertEquals(listOf("shiina-v2.apk", "shiina-v3.123.tmp", "shiina-v1.apk"), list.map { it.name })
            assertTrue(list[0].isKept && !list[0].isPartial)
            assertTrue(list[1].isPartial && !list[1].isKept)
            assertTrue(Updater.clearableApkBytes(list) == 150L)
            assertTrue(Updater.cachedApkBytes(listOf(old, keep)) == 300L)
            // No ready file: nothing is kept, everything is clearable.
            val noKeep = Updater.cachedApkList(listOf(old, keep, tmp), null)
            assertTrue(noKeep.none { it.isKept })
            assertTrue(Updater.clearableApkBytes(noKeep) == 350L)
        } finally {
            dir.deleteRecursively()
        }
    }
}
