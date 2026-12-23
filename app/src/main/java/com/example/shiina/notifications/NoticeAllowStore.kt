package com.example.shiina.notifications

import com.example.shiina.core.proactive.NoticeFilter
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.core.ShiinaJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * P191/P193 app-side: which apps' notifications proactive reading may read —
 * a package-name whitelist in `filesDir/notifications/proactive-allow.json`,
 * whole-file atomic replacement, default empty (read nothing).
 *
 * Shiina's `NoticeAllowStore` (same semantics):
 * - A file that cannot be read (corrupt, a newer format) counts as empty but
 *   NOT as "the user chose nobody" ([readable] = false); callers must not
 *   purge stored data on the strength of an unreadable list.
 * - A write that fails (storage full) fails toward reading less: removing an
 *   app takes effect in memory immediately and is reported unsaved (the
 *   runtime records it in [ProactivePrefs.allowRevoked] and replays it at
 *   start); adding an app does not take effect until it is stored.
 */
class NoticeAllowStore(private val file: File) {

    @Serializable
    private data class AllowFile(val version: Int = 1, val allowed: List<String> = emptyList())

    private val json = ShiinaJson.lenientKeys

    /** True when the list was really read (no file counts as read: it is empty). */
    @Volatile var readable: Boolean = true
        private set

    private val mutable = MutableStateFlow(load())
    val state: StateFlow<Set<String>> = mutable.asStateFlow()

    fun current(): Set<String> = mutable.value

    /** In-memory list is behind the file (a removal unsaved); the UI says "choose again". */
    @Volatile var dirty: Boolean = false
        private set

    @Synchronized
    fun setAllowed(pkg: String, allowed: Boolean): Boolean {
        val now = current()
        val next = if (allowed) now + pkg else now - pkg
        if (next == now && !dirty) return true
        if (persist(next)) return true
        if (!allowed) {
            mutable.value = next
            dirty = true
            return false
        }
        // The unsaved write was only re-writing some other removal: this app
        // was already in the list and in the file, so it still counts as saved.
        return next == now
    }

    @Synchronized
    fun clear(): Boolean {
        if (persist(emptySet())) return true
        mutable.value = emptySet()
        dirty = true
        return false
    }

    private fun persist(next: Set<String>): Boolean {
        try {
            file.parentFile?.mkdirs()
            val text = json.encodeToString(AllowFile.serializer(), AllowFile(allowed = next.sorted()))
            AtomicFiles.write(file, text, durable = true)
        } catch (e: Exception) {
            return false
        }
        readable = true
        dirty = false
        mutable.value = next
        return true
    }

    private fun load(): Set<String> {
        if (!file.exists()) return emptySet()
        return runCatching {
            val parsed = json.decodeFromString(AllowFile.serializer(), file.readText())
            require(parsed.version == 1)
            parsed.allowed.filter { it.isNotBlank() }.toSet()
        }.getOrElse {
            readable = false
            emptySet()
        }
    }

    companion object {
        fun fileIn(filesDir: File): File = File(File(filesDir, "notifications"), "proactive-allow.json")
    }
}

/**
 * P191 app-side: the automatic app picking Shiina does while the user has
 * never edited the list (Shiina `AppAutoPick`): on first enable, preselect the
 * default SMS app; afterwards, apps posting message-class notifications join
 * the list automatically until the user edits it.
 */
object AppAutoPick {

    /** On enable: only when never edited and the list is empty; returns the preselected set or null. */
    fun onEnable(edited: Boolean, current: Set<String>, defaultSms: String?): Set<String>? =
        if (edited || current.isNotEmpty()) null
        else setOfNotNull(defaultSms?.takeUnless(NoticeFilter::isSelf))

    /** A notification counts as a message by Android category or MessagingStyle template (no text read). */
    fun isMessage(category: String?, template: String?): Boolean =
        category == android.app.Notification.CATEGORY_MESSAGE || template == MESSAGING_TEMPLATE

    fun adds(auto: Boolean, pkg: String, allowed: Set<String>, message: Boolean): Boolean =
        auto && message && pkg !in allowed && !NoticeFilter.isSelf(pkg)

    private const val MESSAGING_TEMPLATE = "android.app.Notification\$MessagingStyle"
}
