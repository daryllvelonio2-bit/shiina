package com.example.shiina.backup

import android.content.Context
import android.util.Base64
import com.example.shiina.chat.ConversationStore
import com.example.shiina.core.chat.ConversationCodec
import com.example.shiina.core.chat.ConversationFile
import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.memory.MemoryRuntime
import com.example.shiina.settings.SettingsPrefs
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * One backup file in `filesDir/backups/`, with the real size and timestamp
 * read from disk — never a claimed value.
 */
data class BackupInfo(
    val name: String,
    val createdAtMs: Long,
    val sizeBytes: Long,
    val conversationCount: Int,
    val hasEncryptedMemory: Boolean,
)

/**
 * Local backup engine (A42): one JSON document per backup in
 * `filesDir/backups/`, holding
 *
 * - the conversations, read through [ConversationStore] (`list()`/`turns()`)
 *   and re-encoded with the core [ConversationCodec] — the same bytes the
 *   store itself writes;
 * - the settings snapshot ([SettingsPrefs.load], via its no-cipher JSON
 *   codec), omitted whole when it carries persona text, a proxy URL, or a
 *   channel account (P236 §F4 — that codec would write them plaintext;
 *   [import] tolerates the absent key, so older backups still restore);
 * - the sealed memory files (`memory/memory.bin`, `memory/profile.bin`,
 *   `task_memory/task_memory.bin` — [PlainData.FILES]) as base64 of the
 *   already-encrypted bytes. Per A43 the export never decrypts them: it
 *   copies ciphertext verbatim, and import writes ciphertext back verbatim,
 *   so a backup is only readable on a phone holding the same keystore key.
 *
 * Import replaces the current conversations file and settings; the memory
 * files are written back only when the backup carries them. Every write is
 * atomic ([AtomicFiles]); list/delete read the real directory. Confirming a
 * restore is the caller's job — [import] itself just does it.
 */
object BackupEngine {

    /** Directory under `filesDir` holding backup documents. */
    const val DIR = "backups"

    private const val FORMAT = 1

    fun backupsDir(context: Context): File =
        File(context.applicationContext.filesDir, DIR).apply { mkdirs() }

    /**
     * Writes a new backup document and returns its [BackupInfo]. The memory
     * store is flushed first so the sealed bytes on disk are current.
     */
    fun export(context: Context): BackupInfo? = runCatching {
        val app = context.applicationContext
        val store = ConversationStore.of(app)
        val records = store.list()
        val file = ConversationFile(lastOpenedId = store.lastOpened(), conversations = records)
        val conversationsJson = ConversationCodec.encode(file)

        runCatching { MemoryRuntime.of(app).store().reloadIfNeeded() }

        val sealed = JSONObject()
        PlainData.FILES.keys.forEach { rel ->
            val source = File(app.filesDir, rel)
            if (source.exists()) {
                val bytes = source.readBytes()
                // P236: only sealed ciphertext is copied (mirrors the zip
                // engine's isSealedBytes gate); a legacy plaintext memory
                // file is skipped rather than backed up in plaintext.
                if (SecretEnvelope.isSealedBytes(bytes)) {
                    sealed.put(rel, Base64.encodeToString(bytes, Base64.NO_WRAP))
                }
            }
        }

        val name = "shiina-backup-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) +
            "-" + UUID.randomUUID().toString().take(8) + ".json"
        val doc = JSONObject()
            .put("format", FORMAT)
            .put("createdAtMs", System.currentTimeMillis())
            .put("conversations", conversationsJson)
            .put("sealedFiles", sealed)
        // P236 §F4: the no-cipher codec writes persona text, proxy URLs and
        // channel accounts plaintext, so a secret-bearing snapshot's settings
        // entry is omitted whole (same gate as the zip engine's proxy
        // refusal, extended). Import already tolerates a blank/absent key.
        val snapshot = SettingsPrefs.load(app)
        if (BackupZipEngine.settingsExportRefusal(snapshot) == null) {
            doc.put("settings", com.example.shiina.settings.toJson(snapshot))
        }
        val target = File(backupsDir(app), name)
        AtomicFiles.write(target, doc.toString().toByteArray(Charsets.UTF_8), durable = true)
        infoOf(target)
    }.getOrNull()

    /** Every backup on disk, newest first, with real timestamps and sizes. */
    fun list(context: Context): List<BackupInfo> =
        backupsDir(context).listFiles()
            ?.filter { it.isFile && it.name.endsWith(".json") }
            ?.mapNotNull { infoOf(it) }
            ?.sortedByDescending { it.createdAtMs }
            ?: emptyList()

    /** Deletes the named backup file; true only when a file was removed. */
    fun delete(context: Context, name: String): Boolean {
        val safe = File(backupsDir(context), name.substringAfterLast('/'))
        return safe.isFile && safe.delete()
    }

    /**
     * Restores [name]: replaces the conversations file (through
     * [ConversationStore.persistNow] so the in-memory index matches), the
     * settings snapshot, and any sealed memory files the backup carries.
     * Returns false — changing nothing it can avoid — when the document is
     * unreadable or carries no conversations.
     */
    fun import(context: Context, name: String): Boolean {
        val app = context.applicationContext
        val source = File(backupsDir(app), name.substringAfterLast('/'))
        if (!source.isFile) return false
        val doc = runCatching { JSONObject(source.readText()) }.getOrNull() ?: return false
        if (doc.optInt("format", -1) != FORMAT) return false

        val conversationsJson = doc.optString("conversations")
        val decoded = ConversationCodec.decode(conversationsJson) ?: return false
        val target = File(File(app.filesDir, CONVERSATIONS_DIR), CONVERSATIONS_FILE)
        target.parentFile?.mkdirs()
        AtomicFiles.write(target, conversationsJson.toByteArray(Charsets.UTF_8), durable = true)

        val sealed = doc.optJSONObject("sealedFiles")
        if (sealed != null) {
            PlainData.FILES.keys.forEach { rel ->
                val encoded = sealed.optString(rel)
                if (encoded.isNotBlank()) {
                    val bytes = runCatching { Base64.decode(encoded, Base64.NO_WRAP) }.getOrNull() ?: return@forEach
                    val dest = File(app.filesDir, rel)
                    dest.parentFile?.mkdirs()
                    runCatching { AtomicFiles.write(dest, bytes, durable = true) }
                }
            }
        }

        val settingsJson = doc.optString("settings")
        if (settingsJson.isNotBlank()) {
            SettingsPrefs.save(app, com.example.shiina.settings.fromJson(settingsJson))
        }
        // The shared store already loaded its (pre-restore) index in memory and
        // would overwrite the restored file on its next persist, so reload it
        // from disk first, then let it write that same index back out.
        ConversationStore.of(app).reloadFromDiskForRestore()
        ConversationStore.of(app).persistNow()
        return true
    }

    private fun infoOf(file: File): BackupInfo? = runCatching {
        val doc = JSONObject(file.readText())
        val conversationsJson = doc.optString("conversations")
        val count = ConversationCodec.decode(conversationsJson)?.conversations?.size ?: 0
        BackupInfo(
            name = file.name,
            createdAtMs = doc.optLong("createdAtMs", file.lastModified()),
            sizeBytes = file.length(),
            conversationCount = count,
            hasEncryptedMemory = doc.optJSONObject("sealedFiles")?.length()?.let { it > 0 } ?: false,
        )
    }.getOrNull()

    private const val CONVERSATIONS_DIR = "conversations"
    private const val CONVERSATIONS_FILE = "shiina-chat.json"
}
