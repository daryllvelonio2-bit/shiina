package com.example.shiina.core.screen.uistate

enum class ScreenState(val wire: String) {
    NORMAL("normal"),
    /** No window, or no readable elements. */
    BLANK("blank"),
    /** The UI keeps changing; still loading. */
    LOADING("loading"),
    /** A screen-protection page identified on clear evidence. */
    PROTECTED("protected"),
    /** The picture stays unavailable; black pixels alone prove neither a
     * protected window nor a virtual display that failed to composite. */
    CAPTURE_UNAVAILABLE("capture_unavailable"),
    /** A page the user must handle personally: sign-in, captcha, payment. */
    NEEDS_HUMAN("needs_human"),
}

/**
 * [takeoverReason] is the reason suggested for hand_to_user; [cause] is the
 * short evidence behind the decision.
 * Exception: [ScreenDiagnosis.UNSUPPORTED_BROWSER] (the site refuses the
 * built-in browser) needs no human: state NORMAL, needsHuman false; switch route.
 */
data class ScreenCheck(
    val state: ScreenState,
    val currentApp: String?,
    val needsHuman: Boolean,
    val takeoverReason: String? = null,
    val cause: String? = null,
)

/**
 * Facts collected by the port. [blackFrames] is the all-black result each
 * time the UI went quiet, in order; empty when no picture was available.
 * [hasWindow] is an app window with a readable root node; [anyWindow] is any
 * app window (an unreadable root still counts).
 * [foregroundApp] is the foreground app learned from the focus window or the
 * top task when the window itself is unreadable; null when unknown.
 */
data class ScreenFacts(
    val currentApp: String?,
    val hasWindow: Boolean,
    val readableElements: Int,
    val changing: Boolean,
    val blackFrames: List<Boolean>,
    val texts: List<String>,
    val passwordField: Boolean,
    val anyWindow: Boolean = hasWindow,
    val foregroundApp: String? = null,
)

object ScreenDiagnosis {
    /** No app window on screen at all (true right after a virtual display is created). */
    const val NO_WINDOW = "no window"
    const val UNREADABLE_WINDOW = "unreadable window"
    const val DISPLAY_CAPTURE_UNAVAILABLE = "display_capture_unavailable"
    const val DISPLAY_CAPTURE = "display_capture"
    /** Web page: the site does not support the built-in browser (switch browser or download the app). */
    const val UNSUPPORTED_BROWSER = "unsupported_browser"

    private val CAPTCHA = listOf(
        "captcha", "human verification", "security verification", "slider verification",
        "drag the slider", "slide right to complete", "complete the verification",
        "verify you are human", "not a robot",
    )
    private val PAYMENT = listOf(
        "payment password", "confirm payment", "pay now", "enter password to pay",
    )
    private val SMS_CODE = listOf(
        "get verification code", "send verification code", "sms verification code",
        "get code", "send code", "verification code",
    )

    /** The first payment wording on screen (confirm payment, payment password, ...); null when absent. */
    fun paymentText(texts: List<String>): String? {
        val text = Hant.fold(texts.joinToString("\n")).lowercase()
        return PAYMENT.firstOrNull { it in text }
    }

    fun classify(f: ScreenFacts): ScreenCheck {
        val text = Hant.fold(f.texts.joinToString("\n")).lowercase()
        fun hit(words: List<String>) = words.firstOrNull { it in text }
        fun human(reason: String, cause: String) = ScreenCheck(ScreenState.NEEDS_HUMAN, f.currentApp, true, reason, cause)

        // The picture may also flicker black while pages swap: while the UI is
        // still changing, treat it as loading.
        if (f.changing && f.blackFrames.any { it }) {
            return ScreenCheck(ScreenState.LOADING, f.currentApp, false, cause = "black frame while the screen keeps changing")
        }
        val human = when {
            hit(CAPTCHA) != null -> "captcha" to "captcha text: ${hit(CAPTCHA)}"
            hit(PAYMENT) != null -> "payment" to "payment text: ${hit(PAYMENT)}"
            f.passwordField -> "login" to "password field"
            hit(SMS_CODE) != null -> "login" to "verification code text: ${hit(SMS_CODE)}"
            else -> null
        }
        // Black at two quiet moments only proves the picture is unusable.
        // Black pixels cannot tell a secure window from a display compositing
        // failure. Downgrade to driving the tree when the tree suffices; only
        // hand over to the user on their own screen when the tree has nothing.
        if ((f.hasWindow || f.anyWindow || f.foregroundApp != null) && f.blackFrames.size >= 2 && f.blackFrames.all { it }) {
            val needsHuman = human != null || f.readableElements == 0
            return ScreenCheck(
                ScreenState.CAPTURE_UNAVAILABLE,
                f.currentApp ?: f.foregroundApp,
                needsHuman,
                if (needsHuman) human?.first ?: DISPLAY_CAPTURE else null,
                "frames stay black; secure window and display rendering failure cannot be distinguished",
            )
        }
        human?.let { (reason, cause) -> return human(reason, cause) }
        // Event activity alone is not evidence that usable content is still loading:
        // animations, timers and video can keep emitting events indefinitely.
        if (f.changing && (!f.hasWindow || f.readableElements == 0)) {
            return ScreenCheck(ScreenState.LOADING, f.currentApp, false, cause = "screen keeps changing without readable content")
        }
        if (!f.hasWindow || f.readableElements == 0) {
            val cause = when {
                f.hasWindow -> "no readable elements"
                f.anyWindow || f.foregroundApp != null -> UNREADABLE_WINDOW
                else -> NO_WINDOW
            }
            return ScreenCheck(ScreenState.BLANK, f.currentApp ?: f.foregroundApp, false, cause = cause)
        }
        return ScreenCheck(ScreenState.NORMAL, f.currentApp, false)
    }
}
