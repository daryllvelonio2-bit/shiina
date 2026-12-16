package com.example.shiina.settings

import java.net.URLEncoder

/** Shiina's public source repository. */
const val SOURCE_URL = "https://github.com/daryllvelonio2-bit/shiina"

/** Shiina is Apache-2.0 licensed. */
const val LICENSE_URL = "https://www.apache.org/licenses/LICENSE-2.0"

/** The Shiina README, used as the in-app guide. */
const val GUIDE_URL = "https://github.com/daryllvelonio2-bit/shiina#readme"

/** Shiina releases, used for release notes. */
const val RELEASES_URL = "https://github.com/daryllvelonio2-bit/shiina/releases"

/** Where model downloads originate (NVIDIA NIM catalogue). */
const val NIM_URL = "https://build.nvidia.com/explore/discover"

/** Feedback recipient and fixed subject. */
const val FEEDBACK_ADDRESS = "daryllvelonio2@gmail.com"
const val FEEDBACK_SUBJECT = "Shiina feedback"

/**
 * What a Settings row wants the host to do when tapped.
 *
 * Keeping this a sealed result (instead of building an Intent inside the settings
 * code) means the decision is pure and JVM-testable; the Activity layer turns the
 * result into an ACTION_VIEW / ACTION_SENDTO intent.
 */
sealed interface LinkResult {
    data class OpenUrl(val url: String) : LinkResult
    data class SendEmail(val address: String, val subject: String) : LinkResult
    data object Unavailable : LinkResult
}

/**
 * Real, honest targets for the About / Settings rows that used to be mocks.
 *
 * Every function is pure: it returns a [LinkResult] describing the action, and the
 * formatting helpers ([isHttpUrl], [mailto], [label]) are plain JVM string work so
 * they can be unit-tested without Android or a device.
 */
object SettingsLinks {

    // Expose the constants in the object namespace as well, for callers that
    // prefer `SettingsLinks.SOURCE_URL` over the package-level `SOURCE_URL`.
    const val SOURCE_URL = "https://github.com/daryllvelonio2-bit/shiina"
    const val LICENSE_URL = "https://www.apache.org/licenses/LICENSE-2.0"
    const val GUIDE_URL = "https://github.com/daryllvelonio2-bit/shiina#readme"
    const val RELEASES_URL = "https://github.com/daryllvelonio2-bit/shiina/releases"
    const val NIM_URL = "https://build.nvidia.com/explore/discover"
    const val FEEDBACK_ADDRESS = "daryllvelonio2@gmail.com"
    const val FEEDBACK_SUBJECT = "Shiina feedback"

    fun sourceCode(): LinkResult = LinkResult.OpenUrl(SOURCE_URL)

    fun guide(): LinkResult = LinkResult.OpenUrl(GUIDE_URL)

    fun releaseNotes(): LinkResult = LinkResult.OpenUrl(RELEASES_URL)

    fun downloadSources(): LinkResult = LinkResult.OpenUrl(NIM_URL)

    fun sendFeedback(): LinkResult = LinkResult.SendEmail(FEEDBACK_ADDRESS, FEEDBACK_SUBJECT)

    /** Pure: true for a non-blank http(s) URL with a non-empty remainder. */
    fun isHttpUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        val http = trimmed.startsWith("http://", ignoreCase = true)
        val https = trimmed.startsWith("https://", ignoreCase = true)
        if (!http && !https) return false
        return trimmed.substringAfter("://").isNotBlank()
    }

    /** Pure: build a mailto: URI, percent-encoding the subject as UTF-8 form data. */
    fun mailto(address: String, subject: String): String {
        val encoded = URLEncoder.encode(subject, Charsets.UTF_8.name())
        return "mailto:$address?subject=$encoded"
    }

    /** Pure: a short human-readable description of the action, for row subtitles. */
    fun label(result: LinkResult): String = when (result) {
        is LinkResult.OpenUrl -> result.url
        is LinkResult.SendEmail -> "Email ${result.address}"
        LinkResult.Unavailable -> "Unavailable"
    }
}
