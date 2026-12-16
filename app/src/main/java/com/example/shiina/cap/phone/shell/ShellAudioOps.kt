package com.example.shiina.cap.phone.shell

import android.os.Binder
import com.example.shiina.cap.phone.shell.ShellService.Companion.MODE_RE
import com.example.shiina.cap.phone.shell.ShellService.Companion.parsePlayAudioMode

// Helper service: muting, audio modes, and call-audio identity
internal fun ShellService.audioMuted(packageName: String, user: Int?, muted: Boolean): Boolean = synchronized(this.muted) {
    val key = AppAudioKey.of(packageName, user)
    if (muted) {
        if (!this.muted.contains(key)) {
            val (code, out) = appops("get", packageName, user)
            if (code != 0) return false
            this.muted.put(key, parsePlayAudioMode(out))
        }
        appops("set", packageName, user, AudioMuteLedger.MUTED_MODE).first == 0
    } else {
        val ok = restoreAudioMode(packageName, user, AudioMuteLedger.restoreMode(this.muted[key]))
        if (ok) this.muted.remove(key)
        ok
    }
}

/** Write back one entry by its recorded key; a malformed key counts as already handled so it cannot linger forever. */
internal fun ShellService.writeRecorded(key: String, mode: String): Boolean {
    val (pkg, user) = AppAudioKey.parse(key) ?: return true
    return restoreAudioMode(pkg, user, mode)
}

internal fun ShellService.restoreAudioMode(packageName: String, user: Int?, mode: String): Boolean {
    val ok = appops("set", packageName, user, mode).first == 0 || run {
        // Some systems forbid shell writing AppOps. When muting took no effect, a read-back confirming the original value is still there allows clearing the record.
        val (code, output) = appops("get", packageName, user)
        code == 0 && AudioMuteLedger.readMode(output) == mode
    }
    // Give the sound back: also remove the mute curve layered on when PLAY_AUDIO could not block it
    if (ok) unsilence(packageName, user)
    return ok
}

/** Empty [user] is Shiina's own user. */
internal fun ShellService.appops(verb: String, packageName: String, user: Int?, mode: String? = null): Pair<Int, String> {
    val u = (user ?: myUser).toString()
    return if (mode == null) sh("appops", verb, "--user", u, packageName, "PLAY_AUDIO")
    else sh("appops", verb, "--user", u, packageName, "PLAY_AUDIO", mode)
}

/** Other user ids pass through unchanged; Shiina's own user gives null (treated as the primary copy); an invalid id also gives null, and the caller refuses on that basis. */
internal fun ShellService.otherUser(userId: Int): Int? = userId.takeIf { it >= 0 && it != myUser }

internal fun ShellService.audioMode(packageName: String, user: Int?): String? {
    val (code, out) = appops("get", packageName, user)
    return if (code == 0) parsePlayAudioMode(out) else null
}

internal fun ShellService.audioMode(packageName: String, user: Int?, mode: String): Boolean {
    if (!MODE_RE.matches(mode)) return false
    val ok = restoreAudioMode(packageName, user, AudioMuteLedger.restoreMode(mode))
    if (ok) synchronized(muted) { muted.remove(AppAudioKey.of(packageName, user)) }
    return ok
}

internal inline fun <T> ShellService.asCallAudioShell(block: () -> T): T {
    val identity = Binder.clearCallingIdentity()
    return try { block() } finally { Binder.restoreCallingIdentity(identity) }
}
