package com.example.shiina.core.export

import com.example.shiina.core.run.record.Redactor

/**
 * Redaction before export. Secret-shaped text always follows the run-record rules ([Redactor.text]);
 * phone numbers, emails and private paths are handled only when the user selects [RedactionLevel.SecretsAndPii], avoiding default collateral damage to body text.
 */
object ExportRedactor {
    private const val MASK = "***"

    private val EMAIL = Regex("""\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b""")
    private val PHONE_CN = Regex("""(?<!\d)1[3-9]\d{9}(?!\d)""")
    private val PHONE_INTL = Regex("""\+\d[\d ()-]{7,}\d""")
    private val PRIVATE_PATH = Regex("""(?<![\w])(?:/data/user/\d+/|/storage/emulated/\d+/|/sdcard/)[^\s"'<>]+""")

    fun apply(text: String, level: RedactionLevel): String {
        var out = Redactor.text(text)
        if (level == RedactionLevel.SecretsAndPii) {
            out = EMAIL.replace(out, MASK)
            out = PHONE_CN.replace(out, MASK)
            out = PHONE_INTL.replace(out, MASK)
            out = PRIVATE_PATH.replace(out, MASK)
        }
        return out
    }
}
