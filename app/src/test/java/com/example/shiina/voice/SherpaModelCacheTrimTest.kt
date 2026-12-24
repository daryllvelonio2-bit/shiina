package com.example.shiina.voice

import android.content.ComponentCallbacks2
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the IMP-024 warm-cache trim gate in `SpeechModels.kt`:
 * [shouldReleaseSherpaForTrim] must drop the warm sherpa model only on
 * genuine memory pressure, never on a normal Home press (UI_HIDDEN=20 is
 * numerically larger than RUNNING_CRITICAL=15, so an exact-level match —
 * not a `>=` comparison — is the contract).
 *
 * The cache itself is native-bound (`SherpaOfflineStt` loads ONNX graphs)
 * and harness-only; the pure trim predicate is the JVM-safe seam, same
 * pattern as `KeepAliveServiceTest.uiHiddenDoesNotStopKeepAlive` (IMP-138).
 */
class SherpaModelCacheTrimTest {

    @Test
    fun genuinePressureReleasesWarmModel() {
        assertTrue(shouldReleaseSherpaForTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertTrue(shouldReleaseSherpaForTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertTrue(shouldReleaseSherpaForTrim(ComponentCallbacks2.TRIM_MEMORY_COMPLETE))
    }

    @Test
    fun homePressAndBackgroundTrimsKeepModelWarm() {
        // UI_HIDDEN fires on every Home press; MODERATE/BACKGROUND are the
        // system's "you are in the background" notices, not pressure to
        // throw away a 150-230MB warm model and pay the reload next time.
        assertFalse(shouldReleaseSherpaForTrim(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertFalse(shouldReleaseSherpaForTrim(ComponentCallbacks2.TRIM_MEMORY_MODERATE))
        assertFalse(shouldReleaseSherpaForTrim(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
        assertFalse(shouldReleaseSherpaForTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
    }
}
