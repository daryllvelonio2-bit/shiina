package com.example.shiina.memory

import com.example.shiina.backup.PlainData
import com.example.shiina.core.learn.memory.ProfileBackend
import com.example.shiina.core.learn.memory.ProfileEntry
import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.settings.KeyCipher
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * A user profile file kept separate from ordinary memory; like memory and task summaries it is encrypted with the keystore key (A43) and replaced atomically in full,
 * keeping superseded entries. The file is wrapped in a [SecretEnvelope] (version + IV || ciphertext || auth tag),
 * an old file without an envelope (old ciphertext or plaintext from before A43) is rewritten as ciphertext the first time it is read, only once.
 *
 * If it cannot be read (key changed, content altered or corrupt), treat it as an empty profile and keep a copy of the original file as `.corrupt-<milliseconds>`,
 * so the next write does not silently overwrite unreadable content; if the keystore is temporarily unavailable the error propagates so the caller retries next time.
 */
class FileProfileBackend(private val file: File, private val cipher: KeyCipher) : ProfileBackend {
    private val codec = ListSerializer(ProfileEntry.serializer())

    @Synchronized
    override fun read(): List<ProfileEntry> {
        if (!file.exists()) return emptyList()
        val data = file.readBytes()
        val sealed = SecretEnvelope.isSealedBytes(data)
        val plain = if (sealed) {
            SecretEnvelope.openBytes(cipher, data) ?: run { keepAside(); return emptyList() }
        } else {
            PlainData.legacyPlain(data, cipher) ?: data
        }
        val entries = runCatching { Json.decodeFromString(codec, plain.toString(Charsets.UTF_8)) }.getOrNull()
            ?: run { keepAside(); return emptyList() }
        // An old file is rewritten as ciphertext after one read; a failed rewrite does not affect this read, try again next time
        if (!sealed) runCatching { write(entries) }
        return entries
    }

    @Synchronized
    override fun write(entries: List<ProfileEntry>) {
        file.parentFile.mkdirs()
        // If encryption fails, throw (never write plaintext to disk)
        val bytes = SecretEnvelope.sealBytes(cipher, Json.encodeToString(codec, entries).toByteArray(Charsets.UTF_8))
        AtomicFiles.write(file, bytes, durable = false)
    }

    /** Keep the unreadable copy as evidence: the original content is still there until the next write. */
    private fun keepAside() {
        runCatching { AtomicFiles.quarantine(file, AtomicFiles.Quarantine.CopyCorrupt) }
    }
}
