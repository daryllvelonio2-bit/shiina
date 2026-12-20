package com.example.shiina.assistant

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure holder half of the assistant package (P235):
 * [AssistPanelHolder] registration/visibility bookkeeping with host
 * callbacks replaced by recording lambdas, and the
 * [ShiinaRecognitionService] honest-stub constants.
 *
 * The system Service/Session classes themselves (VoiceInteractionService,
 * RecognitionService, AssistSession callbacks) are Android-bound and are
 * harness-only; [AssistPanelHolder.onSessionShown] with a null host back
 * action launches an Intent, so it is not invoked on the JVM — only the
 * register/visible state machine around it is.
 *
 * JVM-safety: `RecognizerIntent.RESULT_CLIENT_ERROR` is a compile-time
 * constant in android.jar and is inlined; asserting the stub's mirror
 * constant does not call stubbed methods.
 */
class AssistPanelHolderTest {

    @After
    fun unregister() {
        AssistPanelHolder.register()
    }

    @Test
    fun holderDefaultsToHiddenWithNoHostCallbacks() {
        AssistPanelHolder.register()
        assertFalse(AssistPanelHolder.visible.value)
        assertNull(AssistPanelHolder.screenTextProvider)
        assertNull(AssistPanelHolder.onSendToChat)
        assertNull(AssistPanelHolder.onBack)
    }

    @Test
    fun registerStoresHostCallbacksVerbatim() {
        var backCalled = false
        AssistPanelHolder.register(
            screenTextProvider = { "current screen text" },
            onSendToChat = { text -> "reply to: $text" },
            onBack = { backCalled = true },
        )
        assertEquals("current screen text", AssistPanelHolder.screenTextProvider?.invoke())
        assertEquals("reply to: hello", AssistPanelHolder.onSendToChat?.invoke("hello"))
        AssistPanelHolder.onBack?.invoke()
        assertTrue(backCalled)
    }

    @Test
    fun registerWithDefaultsUnwiresPreviousCallbacks() {
        AssistPanelHolder.register(screenTextProvider = { "x" }, onSendToChat = { "y" }, onBack = {})
        AssistPanelHolder.register()
        assertNull(AssistPanelHolder.screenTextProvider)
        assertNull(AssistPanelHolder.onSendToChat)
        assertNull(AssistPanelHolder.onBack)
    }

    @Test
    fun assistPanelExtraKeyIsStable() {
        assertEquals("com.example.shiina.assist.PANEL", AssistPanelHolder.EXTRA_ASSIST_PANEL)
    }

    @Test
    fun recognitionStubReportsNotWiredHonestly() {
        assertEquals(
            "No speech recognition engine is wired in Shiina yet — this service cannot transcribe audio.",
            ShiinaRecognitionService.UNSUPPORTED_MESSAGE,
        )
        // RESULT_CLIENT_ERROR == 5 in the platform API; the stub mirrors it
        // as a constant, so no stubbed method runs on the JVM.
        assertEquals(5, ShiinaRecognitionService.ERROR_NOT_WIRED)
    }

    @Test
    fun engineWiredFlagTogglesOnlyThroughItsHostHook() {
        ShiinaRecognitionService.markEngineWired(false)
        assertFalse(ShiinaRecognitionService.engineWired)
        ShiinaRecognitionService.markEngineWired(true)
        assertTrue(ShiinaRecognitionService.engineWired)
        // Always restore: other tests and the harness assume the shipped
        // unwired state.
        ShiinaRecognitionService.markEngineWired(false)
        assertFalse(ShiinaRecognitionService.engineWired)
    }
}
