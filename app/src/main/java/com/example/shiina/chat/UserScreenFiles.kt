package com.example.shiina.chat

import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.UiElement
import com.example.shiina.core.screen.user.CapturedScreen
import com.example.shiina.core.screen.user.ScreenLine
import com.example.shiina.core.screen.user.UserScreen
import com.example.shiina.core.screen.user.UserScreenJson
import com.example.shiina.core.screen.user.UserScreenSource
import com.example.shiina.core.screen.user.UserScreenText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * P14 app-side store for screens the user sent from their own main screen
 * (Shiina `chat/UserScreenFiles.kt` shape, Shiina layout).
 *
 * On disk, under one conversation workspace (`SandboxWorkspaceDirs.dirFor`):
 * ```
 * <workspace>/screens/<id>.json   core [UserScreenJson] (id/takenAt/app/lines/blocked)
 * <workspace>/screens/<id>.jpg    captured JPEG (or .png for registered staged bytes)
 * ```
 * This is exactly the layout the chat UI already reads
 * (`ChatTurns.screenNote`/`ScreenThumb`), so a screen saved here renders in
 * the turn and is served to core by this class as [UserScreenSource]:
 * `screen(id)` returns the capture-time note, `image(id)` the stored bytes.
 * Unknown or unsafe ids return null — never an invented screen.
 *
 * Pure JVM (`java.io.File` only): no Android types, so save/lookup and the
 * line mapping below are JVM-unit-testable. The Android-bound capture (a11y
 * screenshot + foreground tree read) lives in `UserScreenCapture.kt` and
 * feeds this store a [CapturedScreen] / a staged file plus metadata.
 *
 * Ids are the registry: there is no separate index file to desync. A screen
 * exists iff its `<id>.json` exists; [save]/[registerStagedImage] are the
 * only writers and both mint the id (`s` + 12 hex, Shiina's shape) at write
 * time, so callers compose the turn line as
 * `UserScreenMessage.compose(saved.id, words)` only after a save succeeds.
 */
class UserScreenFiles(private val screensDir: File) : UserScreenSource {

    /**
     * Persist [shot] under a freshly minted id and return the stored note
     * (with that id). A blocked shot is stored with no image and — forced
     * here as well as by the capture builders — no lines.
     */
    suspend fun save(shot: CapturedScreen): UserScreen = withContext(Dispatchers.IO) {
        val id = newIdNotInUse()
        val screen = shot.screen.copy(
            id = id,
            lines = if (shot.screen.blocked) emptyList() else shot.screen.lines,
        )
        screensDir.mkdirs()
        shot.jpeg?.let { File(screensDir, "$id.jpg").writeBytes(it) }
        File(screensDir, "$id.json").writeText(UserScreenJson.encode(screen))
        screen
    }

    /**
     * Register an already-staged capture file (capsule staging writes
     * `cacheDir/region-captures/region-<time>.jpg` via
     * `RegionCapture.stageFullScreen`/`stageRegionEdit`; see
     * `UserScreenCapture.registerStagedCapture`) into this conversation's
     * screens dir: bytes are copied to `<newId>.jpg|.png` (extension from
     * the bytes' magic, so a staged PNG keeps its type) and [screen]'s
     * metadata — captured by the caller at shot time, never re-read live
     * here — is written as `<newId>.json` with the new id. The staged
     * source file is left untouched (the capsule pending slot still owns
     * it). Returns null when the staged file is missing, empty, oversized,
     * or cannot be copied/written; no partial registration is left behind
     * on failure (best-effort cleanup).
     */
    suspend fun registerStagedImage(stagedFile: File, screen: UserScreen): UserScreen? =
        withContext(Dispatchers.IO) {
            if (!stagedFile.isFile || stagedFile.length() !in 1..MAX_BYTES) return@withContext null
            val bytes = runCatching { stagedFile.readBytes() }.getOrNull()
                ?.takeIf { it.isNotEmpty() && it.size <= MAX_BYTES } ?: return@withContext null
            val id = newIdNotInUse()
            val saved = screen.copy(
                id = id,
                lines = if (screen.blocked) emptyList() else screen.lines,
            )
            val imageFile = File(screensDir, "$id.${userScreenImageExtension(bytes)}")
            val jsonFile = File(screensDir, "$id.json")
            runCatching {
                screensDir.mkdirs()
                if (!saved.blocked) imageFile.writeBytes(bytes)
                jsonFile.writeText(UserScreenJson.encode(saved))
                saved
            }.getOrElse {
                runCatching { imageFile.delete() }
                runCatching { jsonFile.delete() }
                null
            }
        }

    /** The stored note for [id], or null (missing, unsafe id, unreadable, id mismatch). */
    override suspend fun screen(id: String): UserScreen? = withContext(Dispatchers.IO) {
        if (!isSafeUserScreenId(id)) return@withContext null
        val file = File(screensDir, "$id.json")
        if (!file.isFile || file.length() > MAX_BYTES) return@withContext null
        val decoded = runCatching { UserScreenJson.decode(file.readText()) }.getOrNull()
            ?: return@withContext null
        if (decoded.id != id) null else decoded
    }

    /** Stored JPEG/PNG bytes for [id] (`.jpg` tried first, then `.png`), or null. */
    override suspend fun image(id: String): ByteArray? = withContext(Dispatchers.IO) {
        if (!isSafeUserScreenId(id)) return@withContext null
        for (ext in listOf("jpg", "png")) {
            val file = File(screensDir, "$id.$ext")
            if (file.isFile && file.length() in 1..MAX_BYTES) {
                runCatching { file.readBytes() }.getOrNull()?.let { return@withContext it }
            }
        }
        null
    }

    private fun newIdNotInUse(): String {
        repeat(MAX_ID_TRIES) {
            val id = newUserScreenId()
            val jsonTaken = File(screensDir, "$id.json").exists()
            val jpgTaken = File(screensDir, "$id.jpg").exists() || File(screensDir, "$id.png").exists()
            if (!jsonTaken && !jpgTaken) return id
        }
        return newUserScreenId()
    }

    companion object {
        const val DIR_NAME = "screens"
        const val MAX_BYTES: Long = 20L shl 20

        /** The store for one conversation workspace dir (`.../screens` under it). */
        fun forWorkspaceDir(workspaceDir: File): UserScreenFiles =
            UserScreenFiles(File(workspaceDir, DIR_NAME))

        private const val MAX_ID_TRIES = 5
    }
}

/** Shiina-shaped screen id: `s` + 12 hex chars (fits core's 1–64 id rule). */
fun newUserScreenId(): String = "s" + UUID.randomUUID().toString().replace("-", "").take(12)

/** Ids that may name a file under the screens dir: no separators, dots, or traversal. */
fun isSafeUserScreenId(id: String): Boolean = SAFE_USER_SCREEN_ID.matches(id)

private val SAFE_USER_SCREEN_ID = Regex("^[A-Za-z0-9_-]{1,64}$")

/**
 * File extension for stored image bytes, by magic: JPEG → `jpg`, PNG → `png`;
 * anything else → `jpg` (capsule staging always writes JPEG via
 * `RegionBitmap.jpeg`, so unknown bytes arriving here came from that path).
 */
fun userScreenImageExtension(bytes: ByteArray): String = when {
    bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() &&
        bytes[2] == 0xFF.toByte() -> "jpg"
    bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
        bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte() -> "png"
    else -> "jpg"
}

/**
 * Pure line mapping for a captured screen: a11y elements (pixel centers,
 * as collected by `UserScreenCapture`'s thin Android walk) → screen lines.
 * All policy is core's [UserScreenText.lines] — secret/blank filtering,
 * 0–999 center mapping via core `normalize`, join/dedup, row sorting, and
 * the 120-line/200-char caps — so what the model sees here matches Shiina's
 * tree-only path exactly. OCR is always null: Shiina has no OCR reader yet
 * (Shiina supplements an inadequate tree with `PhoneOcr`; see the P14 report
 * gaps), so `fromOcr` is never claimed. Degenerate sizes yield no lines.
 */
fun screenLinesFromElements(
    elements: List<UiElement>,
    widthPx: Int,
    heightPx: Int,
    packageName: String?,
): List<ScreenLine> {
    if (widthPx <= 0 || heightPx <= 0) return emptyList()
    val snapshot = ScreenSnapshot(
        snapshotId = "user-screen",
        packageName = packageName,
        elements = elements,
        width = widthPx,
        height = heightPx,
        hasWindow = true,
    )
    return UserScreenText.lines(snapshot, ocr = null).first
}
