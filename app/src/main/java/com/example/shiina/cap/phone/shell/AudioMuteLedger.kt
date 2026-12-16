package com.example.shiina.cap.phone.shell

import com.example.shiina.core.workspace.AtomicFiles
import java.io.File

/**
 * Apps muted by Shiina map to their pre-mute PLAY_AUDIO mode, kept both in memory and on disk: if the built-in helper is killed while muted or the phone reboots,
 * the next start uses this record to give the sound back. Recorded at mute time, deleted after a successful restore; on file read/write failure, fall back to memory only.
 * Only packages in the record are restored; values set by anyone else are never touched. Record keys: see [AppAudioKey]; another user's copy is its own entry.
 */
class AudioMuteLedger(private val file: File?) {
    private val modes = LinkedHashMap<String, String>()

    init {
        val text = runCatching { file?.takeIf { it.isFile }?.readText() }.getOrNull().orEmpty()
        modes.putAll(parse(text))
    }

    fun contains(packageName: String): Boolean = packageName in modes
    operator fun get(packageName: String): String? = modes[packageName]
    fun packages(): List<String> = modes.keys.toList()

    fun put(packageName: String, mode: String) {
        modes[packageName] = mode
        save()
    }

    fun remove(packageName: String) {
        if (modes.remove(packageName) != null) save()
    }

    /** Restore every recorded package to [restoreMode]; the record is deleted only when [write] returns true, failures stay for the next try. Returns whether all were restored. */
    fun restoreAll(write: (packageName: String, mode: String) -> Boolean): Boolean {
        packages().forEach { pkg -> if (write(pkg, restoreMode(modes.getValue(pkg)))) remove(pkg) }
        return modes.isEmpty()
    }

    private fun save() {
        val f = file ?: return
        runCatching {
            if (modes.isEmpty()) {
                f.delete()
            } else {
                if (!AtomicFiles.write(f, format(modes), durable = false, move = AtomicFiles.Move.Rename)) error("rename failed")
            }
        }
    }

    companion object {
        private val LINE = Regex("""([A-Za-z0-9_.]+(?:@[0-9]+)?) ([a-z_]+)""")

        /**
         * The PLAY_AUDIO mode written when muting. Use deny, not ignore: ignore only suppresses sound, the app still counts as 'playing' and still holds audio focus,
         * stealing the foreground app's sound (#483/#228); deny prevents its audio from starting at all. Tests assert against this value instead of hardcoding a literal.
         */
        const val MUTED_MODE = "deny"

        /**
         * The mode written back on restore. Explicit allow/ignore/deny and the like are written back unchanged; unset (parsed as default) writes allow:
         * Android's audio system only plays sound when PLAY_AUDIO is allow, and an explicit default would leave the app silent forever,
         * while unset already defaults to allow system-side, and writing allow makes `appops get` return to 'unset' as well.
         * A default in the record has only two sources: never set before muting, or an old version wrote it badly and it was recorded again; turning either into allow harms nothing.
         */
        fun restoreMode(prior: String?): String = if (prior.isNullOrEmpty() || prior == "default") "allow" else prior

        /** Output of `appops get <pkg> PLAY_AUDIO`: "PLAY_AUDIO: ignore; time=..." -> "ignore"; "No operations." -> null (never set). */
        fun parseSetMode(output: String): String? = Regex("""PLAY_AUDIO:\s*([a-z_]+)""").find(output)?.groupValues?.get(1)

        /** On read-back, tell unset (defaults to allow) apart from an explicit default. */
        internal fun readMode(output: String): String? = parseSetMode(output)
            ?: Regex("""(?m)^Default mode: ([a-z_]+)$""").find(output)?.groupValues?.get(1)
            ?: "allow".takeIf { output.trim() == "No operations." }

        internal fun format(modes: Map<String, String>): String = modes.entries.joinToString("") { "${it.key} ${it.value}\n" }

        internal fun parse(text: String): Map<String, String> =
            text.lineSequence().mapNotNull { LINE.matchEntire(it.trim())?.destructured }
                .associate { (pkg, mode) -> pkg to mode }
    }
}

/**
 * The key of one mute entry. PLAY_AUDIO is set per 'package + user': the primary copy (in Shiina's user) is just the package name,
 * the copy in another user (clone, work profile) is 'package@userId'; each records its own original value and is restored separately.
 */
object AppAudioKey {
    private val KEY = Regex("""([A-Za-z0-9_.]+)(?:@([0-9]+))?""")

    /** Empty [user] means the primary copy. */
    fun of(packageName: String, user: Int?): String = if (user == null) packageName else "$packageName@$user"

    /** Split back into (package, user); the primary copy has an empty user. Malformed keys give null. */
    fun parse(key: String): Pair<String, Int?>? =
        KEY.matchEntire(key)?.destructured?.let { (pkg, user) -> pkg to user.takeIf { it.isNotEmpty() }?.toIntOrNull() }
}
