package com.example.shiina.voice

import android.app.Application
import com.example.shiina.ShiinaApplication
import com.example.shiina.runrecords.RunEventsStore
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * M34/M35 — process-wide singletons held at the app root (Robolectric):
 *
 * - [ReadAloudHolder] hands every borrower (chat, voice call,
 *   read-aloud page) the *same* [ReadAloudController] instance, so
 *   the lazy TTS engine and provider player exist once per process.
 * - [RunEventsStore.metricsStore] delegates to the single instance
 *   owned by [ShiinaApplication]; a plain [Application] context falls
 *   back to the module-held instance. Either way the same file is
 *   never opened through two locks.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MediaAndMetricsHolderTest {

    @Test
    fun readAloudHolderReturnsTheSameControllerToEveryBorrower() {
        ReadAloudHolder.resetForTesting()
        try {
            val app = RuntimeEnvironment.getApplication()
            val first = ReadAloudHolder.controller(app)
            val second = ReadAloudHolder.controller(app)
            assertSame(first, second)
        } finally {
            ReadAloudHolder.resetForTesting()
        }
    }

    @Test
    fun metricsStoreFallbackIsModuleHeldNotPerCall() {
        val app = RuntimeEnvironment.getApplication()
        val first = RunEventsStore.metricsStore(app)
        val second = RunEventsStore.metricsStore(app)
        assertSame(first, second)
    }
}
