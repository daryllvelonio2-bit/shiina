package com.example.shiina.core.eval

/**
 * Barriers visible on screen: the wording of login walls and human verification (login boxes, verification code inputs, sign-in-again buttons, ...).
 * Evaluation only accepts a model-reported barrier ([RunFacts.takeoverBarrier]) when such wording is really on screen, not on the model's word alone.
 */
object BarrierSignals {
    private val SIGNALS = mapOf(
        "login" to listOf(
            "get verification code", "send verification code", "SMS verification code", "enter password", "password sign in", "verification code sign in", "phone sign in", "QR code sign in",
            "sign in again", "welcome sign in", "sign in to view", "sign in", "log in",
        ),
        "captcha" to listOf("human verification", "security verification", "slider verification", "drag the slider", "please complete verification", "verify you are human", "captcha", "verify you are human", "not a robot"),
    )

    /** [texts](Whether [texts] (one screen's element texts) contain the wording of a [kind] barrier; false for unknown barrier kinds. */
    fun shows(kind: String, texts: List<String>): Boolean {
        val words = SIGNALS[kind] ?: return false
        val text = texts.joinToString("\n").lowercase()
        return words.any { it in text }
    }
}
