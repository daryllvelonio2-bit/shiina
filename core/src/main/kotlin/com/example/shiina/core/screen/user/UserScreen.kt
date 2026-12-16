package com.example.shiina.core.screen.user

/** One line of on-screen text: [x]/[y] is its centre, in the same 0-999 coordinates as taps (top-left 0,0). */
data class ScreenLine(val text: String, val x: Int, val y: Int)

/**
 * "The screen right now" sent by the user: the screen the user is looking at on their main screen when double-tapping the capsule or tapping a card's screenshot button.
 * Not the same as an image picked from the gallery or files: it says "this is what I am looking at now", carrying the foreground app, the capture time and the on-screen text.
 * [packageName]/[appLabel] are the foreground app (null when unreadable); when [blocked] the page forbids screenshots (screenshot blocking), there is no picture and [lines] is empty too;
 * [lines] is the on-screen text (from the accessibility tree, supplemented with recognised text when the tree is inadequate), containing recognised text when [fromOcr].
 */
data class UserScreen(
    val id: String,
    val takenAt: Long,
    val packageName: String?,
    val appLabel: String?,
    val blocked: Boolean = false,
    val lines: List<ScreenLine> = emptyList(),
    val fromOcr: Boolean = false,
) {
    /** How to refer to that app: by name when it has one, otherwise by package name. */
    val app: String get() = appLabel?.takeIf(String::isNotBlank) ?: packageName ?: UNKNOWN_APP

    companion object {
        const val UNKNOWN_APP = "some app"
    }
}

/** Fetch a user-sent screen in this conversation by id: the description and screenshot may already be gone (null when unreadable). */
interface UserScreenSource {
    suspend fun screen(id: String): UserScreen?

    /** The captured picture (JPEG or PNG); null for screenshot-forbidden pages and when unreadable. */
    suspend fun image(id: String): ByteArray?
}

/** A captured, not-yet-sent screen: the picture ([jpeg], null when screenshots are forbidden) and the description ([screen], whose id is assigned only when stored into the conversation). */
class CapturedScreen(val jpeg: ByteArray?, val screen: UserScreen, val sourcePackages: Set<String> = setOfNotNull(screen.packageName))
