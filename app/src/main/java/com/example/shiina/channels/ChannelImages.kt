package com.example.shiina.channels

import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.Delivery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * P199 app-side inbound-image rules shared by all four channels (Shiina
 * `ChannelImagePolicy`): at most [MAX_IMAGES] per message; any image that
 * fails to download, is empty, or exceeds the size limit fails the whole
 * message with one notice — never a task silently missing an attachment.
 */
object ChannelImagePolicy {
    const val MAX_IMAGES = 10

    fun byteLimit(settingBytes: Long, protocolCap: Long): Long = minOf(settingBytes, protocolCap).coerceAtLeast(1L)

    fun checkCount(count: Int) {
        if (count == 0 || count > MAX_IMAGES) throw IOException("Image count limit exceeded")
    }

    fun checkBytes(bytes: ByteArray, limit: Long) {
        if (bytes.isEmpty() || bytes.size.toLong() > limit) throw IOException("Image is empty or over the size limit")
    }

    fun <T> withQuoted(direct: List<T>, quoted: () -> List<T>): List<T> = direct.ifEmpty(quoted)
}

internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/** One inbound image to fetch; [name] gets the resolved extension. */
class RemoteImage(
    val contentType: String?,
    val filename: String,
    val name: (extension: String) -> String,
    val fetch: suspend (limitBytes: Long) -> ByteArray,
)

data class SavedChannelImage(
    /** Workspace-relative path (`inbox/<name>`), as AttachmentLines carries it. */
    val workspacePath: String,
    val bytes: Long,
)

/**
 * P199 app-side: inbound image landing + outbound image readback for
 * channels (Shiina `StoredRemoteImages`, adapted for Shiina's layout):
 * - Inbound bytes land in the task workspace inbox
 *   (`filesDir/workspace/<threadId>/inbox/`), checked against
 *   [ChannelImagePolicy], named `${channelId}-<n>.<ext>` with collision
 *   suffixes. The path handed to the task is `/workspace/inbox/...`
 *   (AttachmentLines form), matching what chat attachments use.
 * - Outbound [Delivery.Image] verification follows the core contract:
 *   only files this task exported (inbox files whose size — and sha256
 *   when the delivery carries one — match, or size>0 content:// URIs the
 *   task screen exported) may leave the device. Anything else is refused
 *   before a byte is read for sending.
 *
 * No image resizing here: Shiina's read_file prepares images for the
 * model on demand (core), unlike Shiina's ingest-time downscale. Named for
 * the host if a downscale-at-ingest is ever wanted.
 */
class ChannelImages(
    private val filesDir: File,
    exportOpener: ((String) -> InputStream?)? = null,
) {
    /** filesDir/workspace/<threadId>/inbox — threadIds are channel-scoped and filesystem-safe by construction. */
    fun inboxDir(threadId: String): File = File(File(File(filesDir, "workspace"), threadId), "inbox")

    suspend fun saveIncoming(
        images: List<RemoteImage>,
        peer: ChannelPeer,
        channelId: String,
        maxBytes: Long,
    ): List<SavedChannelImage> = withContext(Dispatchers.IO) {
        if (images.isEmpty()) return@withContext emptyList()
        ChannelImagePolicy.checkCount(images.size)
        val dir = inboxDir(peer.threadId).apply { mkdirs() }
        val batch = File(dir, ".receive-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val saved = mutableListOf<SavedChannelImage>()
            images.forEachIndexed { index, image ->
                currentCoroutineContext().ensureActive()
                val bytes = image.fetch(maxBytes)
                ChannelImagePolicy.checkBytes(bytes, maxBytes)
                val ext = inboundImageExtension(image.contentType, image.filename)
                val wanted = safeName(image.name(ext))
                val target = uniqueFile(dir, channelId, index, wanted)
                File(batch, "img_$index").writeBytes(bytes)
                target.writeBytes(File(batch, "img_$index").readBytes())
                saved += SavedChannelImage("/workspace/inbox/${target.name}", target.length())
            }
            saved
        } finally {
            batch.deleteRecursively()
        }
    }

    /** Outbound gate: the delivery must name a real exported file, verified before upload. */
    suspend fun verify(peer: ChannelPeer, image: Delivery.Image): Boolean = withContext(Dispatchers.IO) {
        val relative = image.uri.removePrefix("/workspace/").trimStart('/')
        if (relative.startsWith("inbox/")) {
            val f = File(inboxDir(peer.threadId), relative.removePrefix("inbox/"))
            if (!f.isFile || f.length() != image.size) return@withContext false
            if (image.sha256 == null) return@withContext true
            sha256Hex(f.readBytes()).equals(image.sha256, ignoreCase = true)
        } else {
            // Task-exported content:// images: size>0 is the export contract.
            image.uri.startsWith("content://") && image.size > 0L
        }
    }

    suspend fun read(peer: ChannelPeer, image: Delivery.Image): ByteArray = withContext(Dispatchers.IO) {
        if (image.uri.startsWith("content://")) {
            throw IOException("content:// exports must go through readWithExport (ContentResolver opener wired by the channel runtimes): ${image.uri}")
        }
        val relative = image.uri.removePrefix("/workspace/").trimStart('/')
        require(relative.startsWith("inbox/")) { "Outbound image outside inbox: ${image.uri}" }
        val f = File(inboxDir(peer.threadId), relative.removePrefix("inbox/"))
        require(f.isFile) { "Outbound image missing: ${image.uri}" }
        f.readBytes()
    }

    /**
     * content:// export opener. The channel runtimes wire this to the
     * ContentResolver ([contentResolverOpener]); a host/test may override the
     * instance var. Null = refused honestly (never read directly).
     */
    @Volatile var openExport: ((String) -> InputStream?)? = exportOpener

    suspend fun readWithExport(peer: ChannelPeer, image: Delivery.Image): ByteArray {
        if (!image.uri.startsWith("content://")) return read(peer, image)
        val opener = openExport ?: throw IOException("No content:// export opener wired; refusing: ${image.uri}")
        return withContext(Dispatchers.IO) {
            opener(image.uri)?.use { input ->
                if (image.size > 0) {
                    // Bounded by the verified declared size (Shiina readBounded):
                    // a stream longer than declared is not the verified image.
                    val cap = minOf(image.size, Int.MAX_VALUE - 1L) + 1
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0L
                    while (total < cap) {
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), cap - total).toInt())
                        if (n < 0) break
                        out.write(buf, 0, n)
                        total += n
                    }
                    if (total > image.size) {
                        throw IOException("Exported image larger than its declared size: ${image.uri}")
                    }
                    out.toByteArray()
                } else {
                    input.readBytes()
                }
            } ?: throw IOException("Cannot read exported image: ${image.uri}")
        }
    }

    private fun uniqueFile(dir: File, channelId: String, index: Int, wanted: String): File {
        var candidate = File(dir, wanted)
        var n = 0
        while (candidate.exists()) {
            n++
            val dot = wanted.lastIndexOf('.')
            val base = if (dot > 0) wanted.substring(0, dot) else wanted
            val ext = if (dot > 0) wanted.substring(dot) else ""
            candidate = File(dir, "$base ($n)$ext")
        }
        return candidate
    }

    companion object {
        /**
         * The ContentResolver opener the channel runtimes wire in
         * (Shiina `ChannelImages` factory parity): task-exported content://
         * images resolve through the platform resolver, nothing else.
         */
        fun contentResolverOpener(context: android.content.Context): (String) -> InputStream? {
            val resolver = context.applicationContext.contentResolver
            return { uri -> runCatching { resolver.openInputStream(android.net.Uri.parse(uri)) }.getOrNull() }
        }

        /** Only filename-safe characters, no leading dots; [fallback] when nothing survives. */
        fun safeName(raw: String, fallback: String = "image.jpg"): String =
            raw.replace(Regex("[^A-Za-z0-9._-]"), "_").trimStart('.').ifBlank { fallback }

        fun inboundImageExtension(contentType: String?, filename: String?): String {
            val ct = contentType?.lowercase().orEmpty()
            val fromCt = when {
                ct.contains("png") -> "png"
                ct.contains("webp") -> "webp"
                ct.contains("gif") -> "gif"
                ct.contains("jpeg") || ct.contains("jpg") -> "jpg"
                else -> null
            }
            if (fromCt != null) return fromCt
            val lower = filename?.lowercase().orEmpty()
            return when {
                lower.endsWith(".png") -> "png"
                lower.endsWith(".webp") -> "webp"
                lower.endsWith(".gif") -> "gif"
                lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "jpg"
                else -> "jpg"
            }
        }
    }
}
