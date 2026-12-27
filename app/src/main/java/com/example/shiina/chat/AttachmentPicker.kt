package com.example.shiina.chat

import android.Manifest
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.example.shiina.core.chat.AttachmentNames
import java.io.File
import java.io.FileNotFoundException
import java.util.IdentityHashMap

/**
 * One file the user really picked. Every field is read from the content
 * resolver (or from the URI itself when the provider reports no name); nothing
 * here is a placeholder name like "Photo.jpg".
 */
data class PickedFile(
    val uri: Uri,
    /** The provider's display name, or the URI's own file name when it has one. */
    val name: String,
    /** The provider's type, or the one the file name's extension names, or [AttachmentNames.UNKNOWN_MIME]. */
    val mime: String,
    /** The provider's byte size; null when it did not report one. */
    val sizeBytes: Long?,
)

/** What reading a picked URI produced: a real file, or the honest reason it could not be read. */
sealed interface Picked {
    data class Ok(val picked: PickedFile) : Picked
    data class Failed(val message: String) : Picked
}

/**
 * Reads what the  +  sheet's Camera / Photos / Files flows hand back, and keeps
 * the picked metadata the composer's chips and thumbnails need.
 *
 * The state's [Attachment] only carries a name and a kind today, so the real
 * URI, size and type of a pending pick are kept in [AttachmentMeta] alongside
 * the exact instance the state holds; when ChatModels gives [Attachment] its
 * own uri/size/mime fields this registry goes away.
 */
object AttachmentPicker {

    /** Same cap the composer enforces, so a picker never offers more than one message can carry. */
    const val MAX_ATTACHMENTS = AttachmentNames.MAX_ATTACHMENTS

    /** Reads display name, byte size and mime type for one granted URI. */
    fun read(context: Context, uri: Uri): Picked {
        val resolver = context.contentResolver
        var name: String? = null
        var size: Long? = null
        try {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null, null, null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameAt = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameAt >= 0 && !cursor.isNull(nameAt)) name = cursor.getString(nameAt)
                    val sizeAt = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeAt >= 0 && !cursor.isNull(sizeAt)) size = cursor.getLong(sizeAt).takeIf { it >= 0 }
                }
            }
        } catch (e: SecurityException) {
            return Picked.Failed("Shiina can't read that file: the picker did not grant access.")
        } catch (e: Exception) {
            return Picked.Failed("Shiina can't read that file (${e::class.simpleName ?: "error"}).")
        }
        // A name that lists but cannot be opened would be a fake attachment, so
        // check accessibility before attaching anything.
        try {
            resolver.openInputStream(uri)?.close()
                ?: return Picked.Failed("That file could not be opened.")
        } catch (e: SecurityException) {
            return Picked.Failed("Shiina can't open that file: access was denied.")
        } catch (e: FileNotFoundException) {
            return Picked.Failed("That file is no longer there.")
        } catch (e: Exception) {
            return Picked.Failed("That file could not be opened (${e::class.simpleName ?: "error"}).")
        }
        val display = name?.trim()?.takeIf { it.isNotEmpty() }
            ?: AttachmentNames.nameFromUri(uri.toString())
            ?: return Picked.Failed("The file's name was not reported, so Shiina left it out.")
        val mime = resolver.getType(uri)?.trim()?.takeIf { it.isNotEmpty() }
            ?: AttachmentNames.mimeFromName(display)
            ?: AttachmentNames.UNKNOWN_MIME
        return Picked.Ok(PickedFile(uri = uri, name = display, mime = mime, sizeBytes = size))
    }

    /**
     * Adds one really-read file to the composer's pending attachments. The
     * attachment's kind is the file's real mime type, so the chip, the tray and
     * the sent message all describe the same file.
     */
    fun attach(state: ChatState, picked: PickedFile) {
        val attachment = Attachment(picked.name, picked.mime)
        AttachmentMeta.remember(attachment, picked)
        state.addAttachment(attachment)
    }

    /** Drops the registry entry with the attachment the user removed. */
    fun forget(attachment: Attachment) = AttachmentMeta.forget(attachment)
}

/** The picked file behind a pending [Attachment], keyed by the instance the state holds. */
object AttachmentMeta {
    private val byAttachment = IdentityHashMap<Attachment, PickedFile>()

    fun remember(attachment: Attachment, picked: PickedFile) {
        synchronized(byAttachment) { byAttachment[attachment] = picked }
    }

    fun of(attachment: Attachment): PickedFile? = synchronized(byAttachment) { byAttachment[attachment] }

    fun forget(attachment: Attachment) {
        synchronized(byAttachment) { byAttachment.remove(attachment) }
    }
}

/**
 * The clipboard's own text, read straight from the system service. Null when
 * there is no clip, the clip is empty, or it carries nothing that reads as
 * text — the composer then says so instead of pasting something invented.
 */
object ClipboardReader {
    fun text(context: Context): String? {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val clip = manager.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        val item = clip.getItemAt(0)
        val text = runCatching { item.coerceToText(context)?.toString() }.getOrNull()
        return text?.takeIf { it.isNotBlank() }
    }

    /**
     * IMP-192: the clipboard's image URI when the primary clip carries one
     * (a copied photo/screenshot). Null for text-only, empty, or unreadable
     * clips — callers then fall back to [text] and never invent an image.
     */
    fun imageUri(context: Context): Uri? {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val clip = runCatching { manager.primaryClip }.getOrNull() ?: return null
        if (clip.itemCount == 0) return null
        val item = clip.getItemAt(0)
        return runCatching { item.uri }.getOrNull()
    }
}

/** Where the camera app writes one capture, and what to do with it afterwards. */
sealed interface CaptureTarget {
    val uri: Uri

    /** Keeps the capture as a normal file the user can see. */
    fun keep(context: Context)

    /** Leaves nothing behind when the user cancels the camera. */
    fun discard(context: Context)

    /** Shiina's own FileProvider cache file: used when the manifest declares the provider. */
    class CachedFile(val file: File, override val uri: Uri) : CaptureTarget {
        override fun keep(context: Context) = Unit
        override fun discard(context: Context) {
            runCatching { file.delete() }
        }
    }

    /** A pending MediaStore image: invisible until [keep], deleted by [discard]. */
    class PendingImage(override val uri: Uri) : CaptureTarget {
        override fun keep(context: Context) = CameraCapture.setPending(context, uri, false)
        override fun discard(context: Context) {
            runCatching { context.contentResolver.delete(uri, null, null) }
        }
    }
}

/**
 * Camera hand-off for the  +  sheet. Shiina's preferred target is a
 * FileProvider-backed cache file; because the provider lives in the manifest
 * (owned elsewhere in this repo), the capture falls back to a pending
 * MediaStore image, which needs no manifest entry at all. Both are real
 * content URIs the camera app writes into, and both are read back through
 * [AttachmentPicker.read], so the attachment's name, size and type are the
 * file's own.
 */
object CameraCapture {
    private const val AUTHORITY_SUFFIX = ".fileprovider"
    private const val CAPTURE_DIR = "capture"

    /** True when the phone has an app that can take a picture. */
    fun available(context: Context): Boolean =
        runCatching { Intent(MediaStore.ACTION_IMAGE_CAPTURE).resolveActivity(context.packageManager) != null }
            .getOrDefault(false)

    /** A capture target, or null when neither the cache directory nor MediaStore could be used. */
    fun target(context: Context): CaptureTarget? {
        val name = "shiina_${System.currentTimeMillis()}.jpg"
        val authority = context.packageName + AUTHORITY_SUFFIX
        if (runCatching { context.packageManager.resolveContentProvider(authority, 0) }.getOrNull() != null) {
            val dir = File(context.cacheDir, CAPTURE_DIR)
            runCatching { dir.mkdirs() }
            val file = File(dir, name)
            runCatching { FileProvider.getUriForFile(context, authority, file) }
                .getOrNull()
                ?.let { return CaptureTarget.CachedFile(file, it) }
        }
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Shiina")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = runCatching {
            context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        }.getOrNull()
        return uri?.let { CaptureTarget.PendingImage(it) }
    }

    /** Flags the pending row as finished so the photo becomes a normal gallery image. */
    internal fun setPending(context: Context, uri: Uri, pending: Boolean) {
        val values = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, if (pending) 1 else 0) }
        runCatching { context.contentResolver.update(uri, values, null, null) }
    }
}

/** Photo-library access for the attach sheet's recent photos: full, partial (Android 14+ selected photos), or none. */
enum class PhotoAccess { Full, Partial, None }

/**
 * Recent photos for the + sheet: MediaStore images newest first, shown in the
 * app itself instead of a system picker. Null/empty when there is no access.
 */
object RecentPhotos {
    private const val PREFS = "shiina_attach"
    private const val ASKED = "photos_asked"

    /** Permissions to ask: Android 14+ also asks for selected-photos access, 13 reads media images, earlier reads external storage. */
    fun permissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
        )
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun access(context: Context): PhotoAccess {
        fun granted(p: String) =
            ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
        return when {
            Build.VERSION.SDK_INT >= 33 && granted(Manifest.permission.READ_MEDIA_IMAGES) -> PhotoAccess.Full
            Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> PhotoAccess.Partial
            Build.VERSION.SDK_INT < 33 && granted(Manifest.permission.READ_EXTERNAL_STORAGE) -> PhotoAccess.Full
            else -> PhotoAccess.None
        }
    }

    /** First sheet open asks once; afterwards only the "Allow photo access" button asks again. */
    fun asked(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ASKED, false)

    fun markAsked(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(ASKED, true).apply()
    }

    /** Newest photos first; empty when unreadable (no permission). Runs off the main thread. */
    suspend fun query(context: Context, limit: Int = 120): List<PickedFile> = withContext(Dispatchers.IO) {
        val base = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.MIME_TYPE,
        )
        // Bundle-arg query needs API 30; older phones (API 29) sort in SQL and stop at [limit] themselves.
        val cursor = runCatching {
            if (Build.VERSION.SDK_INT >= 30) {
                val args = Bundle().apply {
                    putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.Images.Media.DATE_ADDED))
                    putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
                    putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
                }
                context.contentResolver.query(base, projection, args, null)
            } else {
                context.contentResolver.query(
                    base, projection, null, null,
                    "${MediaStore.Images.Media.DATE_ADDED} DESC",
                )
            }
        }.getOrNull() ?: return@withContext emptyList()
        cursor.use { c ->
            buildList {
                while (c.moveToNext() && size < limit) {
                    val name = c.getString(1)?.takeIf { it.isNotBlank() } ?: "photo.jpg"
                    val mime = if (c.isNull(3)) null else c.getString(3)?.takeIf { it.isNotBlank() }
                    add(
                        PickedFile(
                            uri = ContentUris.withAppendedId(base, c.getLong(0)),
                            name = name,
                            mime = mime ?: AttachmentNames.mimeFromName(name) ?: AttachmentNames.UNKNOWN_MIME,
                            sizeBytes = if (c.isNull(2)) null else c.getLong(2).takeIf { it >= 0 },
                        ),
                    )
                }
            }
        }
    }
}
