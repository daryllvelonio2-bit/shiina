package com.example.shiina.core.run.record

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMP-160: xAI keys, Telegram bot tokens, and CJK OTPs are redacted. */
class RedactorImp160Test {

    @Test fun xaiKeysAreMasked() {
        val out = Redactor.text("key xai-AbCdEfGhIjKlMnOpQrStUvWxYz0123456789 end")
        assertFalse(out.contains("xai-AbCd"))
        assertTrue(out.contains(Redactor.MASK))
    }

    @Test fun telegramBotTokensAreMasked() {
        val token = "110201543:AAHdqTcvCH1vGWJxfSeofSAs0K5PALDsaw"
        val out = Redactor.text("bot $token here")
        assertFalse(out.contains(token))
        assertTrue(out.contains(Redactor.MASK))
    }

    @Test fun chineseOtpIsMaskedInEvidence() {
        val out = Redactor.evidence("您的验证码是 482913，请勿泄露")
        assertFalse("482913", out.contains("482913"))
        assertTrue(out.contains(Redactor.MASK))
    }

    @Test fun koreanOtpLabelMasksDigits() {
        val out = Redactor.evidence("인증번호 731902 입니다")
        assertFalse(out.contains("731902"))
    }

    @Test fun bareNumbersWithoutCodeWordsStay() {
        assertEquals("Order 482913 shipped", Redactor.evidence("Order 482913 shipped"))
    }
}
