package com.example.shiina.memory

import com.example.shiina.backup.PlainData
import com.example.shiina.core.learn.memory.MemoryItem
import com.example.shiina.core.learn.memory.MemoryPersistence
import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.core.ShiinaJson
import com.example.shiina.settings.KeyCipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The whole memory is stored as `memory/memory.bin`, encrypted with the keystore key before being written to disk (A43): the content is wrapped in an envelope
 * ([SecretEnvelope] = `SH1` magic + IV || ciphertext || auth tag), so there is no guessing whether a blob is ciphertext, nor
 * relying on whether JSON happens to parse. The key never leaves this device, so this file is also excluded from cloud backup
 * (`res/xml/data_extraction_rules.xml`).
 *
 * Old files are migrated only once: an old file without an envelope (older ciphertext, or plaintext from before A43) is read as the content,
 * then immediately rewritten as enveloped ciphertext; the envelope version guarantees it will never again be treated as an old file.
 * Write to a temp file then rename atomically, so the file is either complete ciphertext or unchanged.
 * If it cannot be decrypted (key lost, content altered/truncated) or the content is corrupt: do not overwrite, rename it aside and start empty, with [brokenNotice] for display in the UI;
 * if the keystore is temporarily unavailable (locked, busy) the error propagates as usual, and `MemoryStore` treats it as "temporarily unreadable" and reads again next time.
 */
class EncryptedMemoryFile(
    dir: File,
    private val cipher: KeyCipher,
    private val clock: () -> Long,
) : MemoryPersistence {
    private val memDir = File(dir, "memory")
    private val file = File(memDir, FILE)
    private val tmp = File(memDir, "$FILE.tmp")
    private val json = ShiinaJson.lenientKeys
    private val serializer = ListSerializer(MemoryItem.serializer())

    private val _brokenNotice = MutableStateFlow<String?>(null)
    /** Filename of the corrupt file set aside; null = no problem occurred. */
    val brokenNotice: StateFlow<String?> = _brokenNotice.asStateFlow()

    @Synchronized
    override fun load(): List<MemoryItem> {
        if (!file.exists()) return emptyList()
        val data = file.readBytes() // A read failure is an IO fault: propagate it as usual, do not treat it as a corrupt file
        val sealed = SecretEnvelope.isSealedBytes(data)
        val plain = if (sealed) {
            // The enveloped content cannot be decrypted (key changed, altered, truncated): it cannot be recovered, so set it aside and start empty
            SecretEnvelope.openBytes(cipher, data) ?: run { moveAside(); return emptyList() }
        } else {
            // Old file: there was no envelope then. If older ciphertext decrypts, use it; if not, it was plaintext to begin with
            PlainData.legacyPlain(data, cipher) ?: data
        }
        val items = try {
            json.decodeFromString(serializer, plain.toString(Charsets.UTF_8))
        } catch (e: Exception) {
            moveAside() // Content is corrupt: set it aside so the next write does not overwrite it
            return emptyList()
        }
        // A43:An old file is rewritten as ciphertext after one read. A failed rewrite (keystore busy) does not affect what was read this time; try again next read
        if (!sealed) runCatching { save(items) }
        return items
    }

    @Synchronized
    override fun save(items: List<MemoryItem>) {
        memDir.mkdirs()
        // If encryption fails, throw (never write plaintext to disk); the caller treats it as a "write failure": the memory is still in memory and the token can be retried
        val bytes = SecretEnvelope.sealBytes(cipher, json.encodeToString(serializer, items).toByteArray(Charsets.UTF_8))
        // Write to disk first, then rename: a power loss cannot leave a renamed but empty file
        AtomicFiles.write(file, bytes, durable = true, temp = tmp)
    }

    /** "Clear all": delete the memory file (including the corrupt file set aside). The caller rebuilds the key after deleting the alias. */
    @Synchronized
    fun wipe() {
        // Only this blob (and its temp/quarantined siblings) — the memory/
        // directory also holds memory.db and profile.bin; deleting those
        // here would corrupt the open SQLite handle (IMP-151).
        listOf(file, tmp).forEach { runCatching { it.delete() } }
        memDir.listFiles()?.filter { it.name.startsWith(FILE) }?.forEach { runCatching { it.delete() } }
        _brokenNotice.value = null
    }

    private fun moveAside() {
        _brokenNotice.value = AtomicFiles.quarantine(file, AtomicFiles.Quarantine.MoveBroken, now = clock())!!.name
    }

    private companion object {
        const val FILE = "memory.bin"
    }
}
