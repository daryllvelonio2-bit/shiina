package com.example.shiina.channels

import com.example.shiina.core.run.ExportedImage

/**
 * IMP-182: pure selection of the task result media a channel delivery
 * carries — screenshot frames (SourcePixelStore PNGs, resolved to a
 * workspace-relative `screens/<runId>_<mediaId>.png` path by the host)
 * plus generated photos (`/workspace/out/images/...`).
 *
 * Rules (all unit-tested, no Android imports):
 * - dedupe by uri, keep first occurrence order (screenshots first);
 * - only image extensions (png/jpg/jpeg/gif/webp) are delivered;
 * - workspace paths must stay inside the sandbox workspace
 *   (`/workspace/...` or a bare relative path without `..`, absolute
 *   host paths, and leading-slash escapes are refused) — a channel
 *   delivery must never read an arbitrary device file;
 * - non-image files (audio/video/documents) are never sent as
 *   [com.example.shiina.core.run.Delivery.Image] — channels upload
 *   images only;
 * - cap at [MAX_RESULT_IMAGES] so one noisy task cannot flood a hub.
 */
object TaskResultMedia {
    /** At most this many images ride one result (screenshots first, then photos). */
    const val MAX_RESULT_IMAGES = 12

    private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "webp")

    fun isImageName(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS

    /**
     * Workspace-relative path for [uri], or null when [uri] must not be
     * read for a channel delivery: absolute host paths, `..` segments,
     * empty segments and backslash escapes are refused. Accepts both the
     * `/workspace/...` form ([GeneratedPhoto.path]) and the bare
     * relative form the route forwards (`screens/...`, `inbox/...`,
     * `out/images/...`).
     */
    fun workspaceRelative(uri: String): String? {
        val raw = uri.trim().replace('\\', '/')
        if (raw.isEmpty()) return null
        val rel = when {
            raw.startsWith("/workspace/") -> raw.removePrefix("/workspace/")
            raw.startsWith("/") -> return null
            else -> raw
        }
        if (rel.isBlank()) return null
        if (rel.startsWith("/") || rel.contains("..")) return null
        val parts = rel.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return null
        if (!isImageName(rel)) return null
        return rel
    }

    /**
     * Select the deliverable images from screenshot paths and generated
     * photo paths: filters to real workspace image files, dedupes by
     * resolved relative path, caps the count. [sizeOf] resolves a
     * relative path to its byte size (host file length, or 0 for an
     * unresolved frame); entries with size <= 0 are dropped — adapters
     * verify size before upload, so a zero-size entry can never go out.
     */
    fun select(
        screenshotPaths: List<String>,
        photoPaths: List<String>,
        sizeOf: (String) -> Long,
    ): List<ExportedImage> {
        val seen = LinkedHashSet<String>()
        val out = mutableListOf<ExportedImage>()
        for (raw in screenshotPaths + photoPaths) {
            val rel = workspaceRelative(raw) ?: continue
            if (!seen.add(rel)) continue
            val size = sizeOf(rel)
            if (size <= 0L) continue
            out += ExportedImage(
                uri = "/workspace/$rel",
                name = rel.substringAfterLast('/'),
                size = size,
                sha256 = null,
            )
            if (out.size >= MAX_RESULT_IMAGES) break
        }
        return out
    }
}

/**
 * IMP-182: build the `screens/...` workspace-relative path for one
 * screenshot frame ([SourcePixelStore] run-scoped file name). The run
 * id is sanitized exactly like the pixel store's disk file name, so a
 * hostile run id can never escape the screens dir.
 */
fun screenshotWorkspacePath(runId: String?, mediaId: Int, ext: String = "png"): String {
    val suffix = if (ext.equals("jpg", ignoreCase = true)) "jpg" else "png"
    val safe = runId.orEmpty().map {
        if (it.isLetterOrDigit() || it == '-' || it == '_') it else '_'
    }.joinToString("")
    return if (safe.isEmpty()) "screens/$mediaId.$suffix" else "screens/${safe}_$mediaId.$suffix"
}
