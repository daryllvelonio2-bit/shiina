package com.example.shiina.core.cap.phonedata

/**
 * Find a verification code in an SMS: first look for a 4-8 digit number beside words like "verification code/code/OTP" (either side);
 * SMS without such words does not count as a code SMS. phone_data_read kind=sms_code uses this to pick the newest code SMS.
 */
object VerificationCode {
    private const val WORDS = "verification code|security code|one-time code|passcode|code|OTP"
    private val keyword = Regex("(?:$WORDS)", RegexOption.IGNORE_CASE)
    private val after = Regex("(?:$WORDS)[^0-9]{0,12}?(?<![0-9])([0-9]{4,8})(?![0-9])", RegexOption.IGNORE_CASE)
    private val before = Regex("(?<![0-9])([0-9]{4,8})(?![0-9])[^0-9]{0,12}?(?:$WORDS)", RegexOption.IGNORE_CASE)
    private val number = Regex("(?<![0-9])([0-9]{4,8})(?![0-9])")

    fun find(body: String): String? {
        if (!keyword.containsMatchIn(body)) return null
        after.find(body)?.let { return it.groupValues[1] }
        before.find(body)?.let { return it.groupValues[1] }
        return number.find(body)?.groupValues?.get(1)
    }
}
