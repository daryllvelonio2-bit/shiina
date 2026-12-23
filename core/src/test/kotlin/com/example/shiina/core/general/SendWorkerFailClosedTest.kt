package com.example.shiina.core.general

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMP-160: SendWorker permission is fail-closed — refusals in any language, and unclear answers, send nothing. */
class SendWorkerFailClosedTest {

    @Test fun nonEnglishRefusalsAreDeclines() {
        assertTrue(SendWorker.isDecline("不要"))
        assertTrue(SendWorker.isDecline("别发"))
        assertTrue(SendWorker.isDecline("いいえ"))
        assertTrue(SendWorker.isDecline("아니요"))
        assertTrue(SendWorker.isDecline("non"))
    }

    @Test fun englishRefusalsStayDeclines() {
        assertTrue(SendWorker.isDecline("no"))
        assertTrue(SendWorker.isDecline("do not send"))
        assertTrue(SendWorker.isDecline(""))
    }

    @Test fun explicitYesIsNotADecline() {
        assertFalse(SendWorker.isDecline(SendWorker.ALLOW_THIS_TIME.lowercase()))
        assertFalse(SendWorker.isDecline(SendWorker.USE_TEMPORARY.lowercase()))
    }
}
