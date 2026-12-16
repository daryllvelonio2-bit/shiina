package com.example.shiina.companion

import android.content.Context
import com.example.shiina.channels.ThreadConversationMap
import com.example.shiina.core.agent.AttachmentLines
import com.example.shiina.core.remote.PendingUploads
import com.example.shiina.core.remote.RemoteTask
import com.example.shiina.core.remote.RemoteTaskError
import com.example.shiina.core.remote.RemoteTaskFiles
import com.example.shiina.core.remote.RemoteUploads
import com.example.shiina.core.remote.TaskFile
import com.example.shiina.core.remote.Upload
import com.example.shiina.files.SandboxWorkspaceDirs
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID

/**
 * P203 — one file a remote task produced that the computer may download:
 * a generated-media workspace path (/workspace/out/...) plus its resolved
 * host file. [id] is Shiina's stable name-UUID of the path, so the same file
 * keeps the same id across polls while its conversation is active.
 */
data class ExportedRemoteFile(val workspacePath: String, val file: File) {
    val id: String = remoteFileId(workspacePath)
    fun taskFile(): TaskFile = TaskFile(id, workspacePath.substringAfterLast('/'), file.length())
}

internal fun remoteFileId(workspacePath: String): String =
    UUID.nameUUIDFromBytes(workspacePath.toByteArray(Charsets.UTF_8)).toString()

/**
 * P203 — app-side [RemoteTaskFiles] for [ChatRemoteTasks] (Shiina
 * PhoneTaskFiles mirror, adapted for Shiina's workspace inbox):
 * - uploads: core [PendingUploads] in cache (single-use ids, owner-scoped
 *   by the bridge instance's token slot; core expires them after 30 idle
 *   minutes and wipes the directory on process start).
 * - [start]: copies each upload into the target conversation's workspace
 *   `inbox/` under a collision-free name and launches the goal with
 *   [AttachmentLines] appended — the same lines a chat attachment send
 *   produces, so the task receives the files exactly like picked ones.
 *   The copy runs synchronously inside `uploads.consume`, before the
 *   consume cleanup deletes the upload temp files.
 * - [read]: downloads resolve only through [exported] (generated media of
 *   that task, supplied by the bridge); a file whose size changed since
 *   it was listed fails as IOException instead of serving a torn chunk.
 */
class ChatRemoteTaskFiles(
    context: Context,
    private val threads: ThreadConversationMap,
    private val sharedUploads: RemoteUploads,
    /** Owner slot stamped at bridge construction; null = the unscoped local view. */
    private val owner: String? = null,
    private val exported: (taskId: String) -> List<ExportedRemoteFile>,
) : RemoteTaskFiles {

    private val app = context.applicationContext

    override val uploads: RemoteUploads =
        if (owner == null) sharedUploads else sharedUploads.scope(owner)

    override fun start(
        conversation: String,
        goal: String,
        files: List<Upload>,
        launch: (String) -> RemoteTask,
    ): RemoteTask {
        val conversationId = threads.conversationOf(conversation)
            ?: threads.assign(conversation, "Remote task")
        val inbox = File(SandboxWorkspaceDirs.dirFor(app, conversationId), "inbox")
            .apply { mkdirs() }
        val stored = files.map { upload ->
            if (!isPlainName(upload.name)) {
                throw IOException("Invalid attachment name: ${upload.name}")
            }
            val dest = File(inbox, inboxName(upload.name, inbox.listFiles()?.map { it.name }?.toSet().orEmpty()))
            upload.path.copyTo(dest, overwrite = false)
            "/workspace/inbox/${dest.name}" to dest.length()
        }
        return launch(AttachmentLines.composeBytes(goal, stored))
    }

    override fun read(taskId: String, file: TaskFile, offset: Long): ByteArray {
        val item = exported(taskId).firstOrNull { it.id == file.id }
            ?: throw RemoteTaskError.General(
                RemoteTaskError.Code.NOT_FOUND, "No such result file", "file_not_found",
            )
        if (!item.file.isFile || item.file.length() != file.size) {
            throw IOException("Export size changed")
        }
        val count = minOf(file.size - offset, PendingUploads.CHUNK_BYTES.toLong()).toInt()
        if (count <= 0) return ByteArray(0)
        return RandomAccessFile(item.file, "r").use { raf ->
            raf.seek(offset)
            ByteArray(count).also { raf.readFully(it) }
        }
    }

    companion object {
        /** Plain file names only (upload temp names were validated at create; re-check before joining paths). */
        internal fun isPlainName(name: String): Boolean =
            name.isNotBlank() && name != "." && name != ".." &&
                '/' !in name && '\\' !in name && '\u0000' !in name

        /** A free inbox name: [name], or `stem_1.ext`, `stem_2.ext`, … (mirrors ChatModels inboxDest). Pure. */
        internal fun inboxName(name: String, existing: Set<String>): String {
            if (name !in existing) return name
            val stem = name.substringBeforeLast('.', name)
            val ext = name.substringAfterLast('.', "")
            var n = 1
            while (true) {
                val candidate = if (ext.isEmpty()) "${stem}_$n" else "${stem}_$n.$ext"
                if (candidate !in existing) return candidate
                n++
            }
        }
    }
}
