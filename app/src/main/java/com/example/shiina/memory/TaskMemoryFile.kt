package com.example.shiina.memory

import com.example.shiina.backup.PlainData
import com.example.shiina.core.learn.memory.TaskMemory
import com.example.shiina.core.learn.memory.TaskMemoryPersistence
import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.core.ShiinaJson
import com.example.shiina.settings.KeyCipher
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Cross-session task summaries are stored as `task_memory/task_memory.bin`, encrypted with the keystore key just like the memory file
 * ([SecretEnvelope] envelope: version + IV || ciphertext || auth tag), and likewise excluded from cloud backup.
 * An old file without an envelope (old ciphertext or plaintext from before A43) is rewritten as ciphertext after one read, only once.
 * Write to a temp file then rename atomically; if it cannot be decrypted (key lost) or the content is corrupt, do not overwrite it, rename it aside and start empty;
 * if the keystore is temporarily unavailable the error propagates, and `TaskMemoryStore` treats it as "temporarily unreadable".
 * This is a machine-written experience cache; if corrupt, silently start empty without showing a notice.
 */
class TaskMemoryFile(
    dir: File,
    private val cipher: KeyCipher,
    private val clock: () -> Long,
) : TaskMemoryPersistence {
    private val memDir = File(dir, "task_memory")
    private val file = File(memDir, FILE)
    private val tmp = File(memDir, "$FILE.tmp")
    private val json = ShiinaJson.lenientKeys
    private val serializer = ListSerializer(TaskMemory.serializer())

    @Synchronized
    override fun load(): List<TaskMemory> {
        if (!file.exists()) return emptyList()
        val data = file.readBytes()
        val sealed = SecretEnvelope.isSealedBytes(data)
        val plain = if (sealed) {
            SecretEnvelope.openBytes(cipher, data) ?: run { moveAside(); return emptyList() }
        } else {
            PlainData.legacyPlain(data, cipher) ?: data
        }
        val items = try {
            json.decodeFromString(serializer, plain.toString(Charsets.UTF_8))
        } catch (e: Exception) {
            moveAside()
            return emptyList()
        }
        if (!sealed) runCatching { save(items) }
        return items
    }

    @Synchronized
    override fun save(items: List<TaskMemory>) {
        memDir.mkdirs()
        // If encryption fails, throw: never write plaintext to disk
        val bytes = SecretEnvelope.sealBytes(cipher, json.encodeToString(serializer, items).toByteArray(Charsets.UTF_8))
        AtomicFiles.write(file, bytes, durable = true, temp = tmp)
    }

    /** "Clear all": delete the task summary file (including the corrupt file set aside). The caller rebuilds the key after deleting the alias. */
    @Synchronized
    fun wipe() {
        // Only this blob (+ temp/quarantined siblings), never the whole dir.
        listOf(file, tmp).forEach { runCatching { it.delete() } }
        memDir.listFiles()?.filter { it.name.startsWith(FILE) }?.forEach { runCatching { it.delete() } }
    }

    private fun moveAside() {
        AtomicFiles.quarantine(file, AtomicFiles.Quarantine.MoveBroken, now = clock())
    }

    private companion object {
        const val FILE = "task_memory.bin"
    }
}
