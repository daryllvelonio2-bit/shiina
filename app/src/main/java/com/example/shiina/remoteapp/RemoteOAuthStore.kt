package com.example.shiina.remoteapp

import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.settings.KeyCipher
import java.io.File

/**
 * The web AIs' authorization records (the archive of
 * [com.example.shiina.core.remote.RemoteOAuth]) saved as one encrypted, atomic blob. The tokens
 * themselves are only ever stored as digests.
 */
class RemoteOAuthStore(private val dir: File, private val cipher: KeyCipher) {
    private val file = File(dir, "remote-oauth.bin")

    @Synchronized fun load(): String? = if (!file.exists()) null else cipher.decrypt(file.readBytes()).let { bytes ->
        try { bytes.toString(Charsets.UTF_8) } finally { bytes.fill(0) }
    }

    @Synchronized fun save(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        dir.mkdirs(); val tmp = File(dir, file.name + ".tmp")
        try { AtomicFiles.write(file, cipher.encrypt(bytes), durable = false, temp = tmp) } finally { bytes.fill(0); tmp.delete() }
    }
}
