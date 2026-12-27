package com.example.shiina.keepalive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for [AppMuter]'s policy over a fake [AudioMutePort] (P32):
 * pre-mute/restore on refused launch, main-screen protection, the
 * user-unmute latch and its explicit reverse, main-screen release, and
 * the two-check audible verification moving a key out of [AppMuter.silenced].
 * The shell-backed port itself is binder/Android-bound and harness-only.
 */
class AppMuterTest {

    private class FakeAudio : AudioMutePort {
        val mutedKeys = mutableSetOf<String>()
        val silencedKeys = mutableListOf<String>()
        var failMuteFor: Set<String> = emptySet()
        var failRestoreFor: Set<String> = emptySet()
        var silenceOk = true

        override fun mute(key: String): Boolean {
            if (key in failMuteFor) return false
            mutedKeys += key
            return true
        }

        override fun restore(key: String, force: Boolean): Boolean {
            if (key in failRestoreFor) return false
            mutedKeys -= key
            return true
        }

        override fun silence(key: String): Boolean {
            silencedKeys += key
            return silenceOk
        }
    }

    private class Fixture {
        val audio = FakeAudio()
        val failed = mutableListOf<String>()
        var onMain = false
        var enabled = true
        var heard: Set<String>? = null
        val muter = AppMuter(
            audio = audio,
            enabled = { enabled },
            mutable = { it != "com.android.systemui" },
            onMainScreen = { _, _ -> onMain },
            failed = { failed += it },
            audible = { _, _ -> heard },
        )
    }

    @Test
    fun beforeOpenMutesAndNotOpenedRestores() {
        val f = Fixture()
        f.muter.beforeOpen("com.example.player", null)
        assertTrue(f.muter.silenced.value.contains("com.example.player"))
        f.muter.notOpened("com.example.player", null)
        assertTrue(f.muter.silenced.value.isEmpty())
        assertTrue(f.audio.mutedKeys.isEmpty())
    }

    @Test
    fun openedMutesOnceAndFailureIsReported() {
        val f = Fixture()
        f.muter.opened("com.example.player", null)
        f.muter.opened("com.example.player", null)
        assertEquals(setOf("com.example.player"), f.audio.mutedKeys)

        f.audio.failMuteFor = setOf("com.example.noisy")
        f.muter.opened("com.example.noisy", null)
        assertEquals(listOf("com.example.noisy"), f.failed)
        assertFalse(f.audio.mutedKeys.contains("com.example.noisy"))
    }

    @Test
    fun openedOnMainScreenIsNeverMuted() {
        val f = Fixture()
        f.onMain = true
        f.muter.opened("com.example.player", null)
        assertTrue(f.audio.mutedKeys.isEmpty())
        assertEquals(listOf("com.example.player"), f.failed)
    }

    @Test
    fun unmutablePackageIsSkippedSilently() {
        val f = Fixture()
        f.muter.opened("com.android.systemui", null)
        assertTrue(f.audio.mutedKeys.isEmpty())
        assertTrue(f.failed.isEmpty())
    }

    @Test
    fun userUnmuteLatchesUntilExplicitMuteAgain() {
        val f = Fixture()
        f.muter.opened("com.example.player", null)
        assertTrue(f.muter.unmute("com.example.player", null))
        assertTrue(f.muter.userUnmuted.value.contains("com.example.player"))

        f.muter.opened("com.example.player", null) // latched: no auto re-mute
        assertFalse(f.audio.mutedKeys.contains("com.example.player"))

        assertTrue(f.muter.muteAgain("com.example.player", null))
        assertTrue(f.audio.mutedKeys.contains("com.example.player"))
        assertFalse(f.muter.userUnmuted.value.contains("com.example.player"))
        assertTrue(f.muter.silenced.value.contains("com.example.player"))
    }

    @Test
    fun failedUnmuteKeepsMutedAndRetryable() {
        val f = Fixture()
        f.muter.opened("com.example.player", null)
        f.audio.failRestoreFor = setOf("com.example.player")
        assertFalse(f.muter.unmute("com.example.player", null))
        assertTrue(f.audio.mutedKeys.contains("com.example.player"))
        assertFalse(f.muter.userUnmuted.value.contains("com.example.player"))

        f.audio.failRestoreFor = emptySet()
        assertTrue(f.muter.unmute("com.example.player", null))
    }

    @Test
    fun releaseShownOnMainReleasesUnlessForced() {
        val f = Fixture()
        f.muter.opened("com.example.auto", null)
        f.muter.opened("com.example.forced", null)
        assertTrue(f.muter.muteAgain("com.example.forced", null))

        f.onMain = true
        f.muter.releaseShownOnMain()
        assertFalse(f.audio.mutedKeys.contains("com.example.auto"))
        assertTrue(f.audio.mutedKeys.contains("com.example.forced"))
    }

    @Test
    fun checkTwiceAudibleDropsSilencedAndTriesSilencePath() {
        val f = Fixture()
        f.muter.opened("com.example.player", null)
        f.heard = setOf("com.example.player")

        f.muter.check(-1) // first hearing: still counted silenced
        assertTrue(f.muter.silenced.value.contains("com.example.player"))

        f.muter.check(-1) // second consecutive: PLAY_AUDIO did not hold
        assertFalse(f.muter.silenced.value.contains("com.example.player"))
        assertEquals(listOf("com.example.player"), f.audio.silencedKeys)
    }

    /**
     * IMP-145: the runner watchdog ticks [AppMuter.check] with the real
     * virtual-display id (not the port feed's -1), so an app audible on
     * the agent display without ever being opened through the muter is
     * discovered and muted on first hearing.
     */
    @Test
    fun checkWithDisplayIdMutesAudibleNewcomer() {
        val f = Fixture()
        // Nothing muted yet; the display reports a never-opened app audible.
        f.heard = setOf("com.example.newcomer@10")
        f.muter.check(7)
        assertTrue(f.audio.mutedKeys.contains("com.example.newcomer@10"))
        assertTrue(f.muter.silenced.value.contains("com.example.newcomer@10"))
    }

    @Test
    fun restoreAllRestoresEverythingLeft() {
        val f = Fixture()
        f.muter.opened("com.example.one", null)
        f.muter.opened("com.example.two", 10)
        assertTrue(f.muter.restoreAll())
        assertTrue(f.audio.mutedKeys.isEmpty())
        assertTrue(f.muter.silenced.value.isEmpty())
    }

    @Test
    fun disabledMutesNothing() {
        val f = Fixture()
        f.enabled = false
        f.muter.opened("com.example.player", null)
        assertTrue(f.audio.mutedKeys.isEmpty())
        assertTrue(f.failed.isEmpty())
    }
}
