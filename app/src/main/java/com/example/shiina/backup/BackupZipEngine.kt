package com.example.shiina.backup

import android.content.Context
import android.net.Uri
import com.example.shiina.chat.ConversationStore
import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.memory.MemoryRuntime
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.settings.SettingsSnapshot
import com.example.shiina.settings.fromJson
import com.example.shiina.settings.toJson
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * One file entry inside a P219 zip backup. [path] is always the entry name
 * inside the zip (also the path relative to `filesDir` for plain files, or
 * `shared_prefs/<name>.xml` for the one prefs file this engine carries).
 */
data class ZipBackupEntry(
    val path: String,
    val sizeBytes: Long,
    val sha256: String,
    val kind: String,
)

/** Per-file outcome of an import/restore swap. */
data class ZipRestoreFileResult(
    val path: String,
    val ok: Boolean,
    val detail: String = "",
)

/**
 * Outcome of [BackupZipEngine.importBackup]. [verified] is false when the
 * manifest/sha256 gate refused the zip before anything was touched.
 */
data class ZipImportReport(
    val verified: Boolean,
    val refusedReason: String? = null,
    val results: List<ZipRestoreFileResult> = emptyList(),
    val skippedSealed: List<String> = emptyList(),
    /** D3/M17: sealed entries that this install could not re-seal (dropped, names only). */
    val skippedKeys: List<String> = emptyList(),
    val sourceAppVersion: String? = null,
    /** IMP-126: non-fatal import warnings (e.g. plaintext media keys refused). */
    val warnings: List<String> = emptyList(),
) {
    val okCount: Int get() = results.count { it.ok }
    val failCount: Int get() = results.count { !it.ok }
}

/**
 * P219 zip backup engine — NEW files only, alongside (not replacing) the
 * pre-existing [BackupEngine] JSON-local backup (`filesDir/backups/` JSON files,
 * driven by FeaturePages `BackupPage`). This engine adds a portable `.zip`
 * that can leave the phone via SAF/FileProvider:
 *
 * ```
 * manifest.json          {format=1, appVersion, exportedAtMs, packageName,
 *                          files:[{path,size,sha256,kind}], sealedFiles:[...],
 *                          excluded:[{path,reason}] (audit trail only)}
 * files/conversations/shiina-chat.json
 * files/projects/shiina-projects.json  EXCLUDED whole until §F3 (see below)
 * files/tasks/plans.json | saved-tasks.json | due.json
 * files/notifications/rules.json | watermarks.json
 * files/memory/memory.bin          (ONLY when SecretEnvelope-sealed)
 * files/memory/profile.bin         (ONLY when SecretEnvelope-sealed)
 * files/task_memory/task_memory.bin(ONLY when SecretEnvelope-sealed)
 * files/channels/channels.json     (ONLY when it carries no plaintext token —
 *                                  see [isSealedOnlyChannels])
 * shared_prefs/shiina_settings_prefs.xml  (see below: spliced, never raw)
 * prefs/shiina_media_keys.json       (D3/M17: media service keys, per item)
 * ```
 *
 * Secrets policy (fail-closed, never copy a Keystore key — keys are not
 * files and are never read here):
 * - Sealed memory files ([PlainData.FILES], alias `shiina-memory`) are
 *   included byte-for-byte ONLY when [SecretEnvelope.isSealedBytes] is true.
 *   An unsealed/legacy-plain file is excluded and named in the manifest's
 *   `excluded` list + the export report. Note the honest limit in
 *   [BackupEngine]'s existing KDoc: a Keystore-sealed file only opens on a
 *   phone holding the same keystore key. We still copy sealed bytes verbatim
 *   (same contract as the existing JSON engine) and say so in the UI.
 * - `shiina_providers.xml` is EXCLUDED entirely: its document is sealed
 *   values via SecretEnvelope text, but a raw prefs-XML copy would also drag
 *   non-key fields and the legacy-plaintext migration state. Providers are
 *   re-entered by the user after restore. Excluded, named, never copied.
 * - `shiina_settings_prefs.xml` holds persona text, a proxy URL that may
 *   embed credentials, and channel account labels (see
 *   `res/xml/backup_rules.xml`). Raw XML copy is therefore refused. Instead
 *   this engine exports ONLY the `settings_json` snapshot string re-encoded
 *   through [SettingsPrefs]/[toJson] (the same snapshot the existing JSON
 *   engine carries) under entry kind `settings-snapshot`, and on import it
 *   writes it back through [SettingsPrefs.save] — never by writing prefs XML.
 *   The snapshot goes through the no-cipher [toJson], which writes those
 *   fields in plaintext, so (P236 §F4) when persona text, a proxy URL, or
 *   any channel account is non-blank the whole settings entry is excluded
 *   and named — the same whole-entry refusal the proxy already got.
 *   Decision is in [settingsExportRefusal]/[collectSettingsEntry].
 * - `shiina_mcp.xml`, `shiina_memory.xml`, `shiina_skills.xml` and every
 *   other prefs file: excluded (MCP URLs may embed tokens; the others are
 *   small UI state the user can redo). Only the settings snapshot above is
 *   carried, and only secret-free (see [settingsExportRefusal]).
 * - `channels/channels.json`: tokens are stored sealed (`tokenSealed`, see
 *   ChannelStore), but a file that still carries a plaintext `token` field
 *   (pre-sealing builds) fails [isSealedOnlyChannels] and is excluded whole.
 * - `projects/shiina-projects.json`: project env values are plaintext until
 *   ProjectStore env sealing lands (§F3 pending), so the file is excluded
 *   whole (P236 §F4) and named in `excluded`; project backup resumes once
 *   env values are sealed. Old backups carrying it still restore —
 *   [ALLOWED_PREFIXES] is unchanged.
 *
 * Import safety gates, in order, before any live byte is touched:
 * 1. caller must pass `confirmOverwrite = true` (the screen's confirm dialog
 *    is the caller; the engine refuses without it);
 * 2. `manifest.json` must parse, `format == 1`, package must match;
 * 3. every entry's size + sha256 must verify against the staged bytes;
 * 4. only then: stage → verify → per-file atomic swap into live paths,
 *    reporting per-file ok/fail. A file that fails its swap is reported,
 *    others still apply (no silent all-or-nothing claim).
 * IMP-126: a [KIND_MEDIA_KEYS] entry carries plaintext service keys, so —
 * like [KIND_PORTABLE_SEALED] — it is refused unless [importBackup] was
 * handed a zip decrypted from `.shiinabak` in the same call, and export
 * includes it only in that encrypted-envelope form; a bare `.zip` never
 * gains plaintext media keys either way.
 *
 * Zip-slip: entry names are validated (no `..`, no absolute, no backslash
 * traversal) and every staged/dest path is canonical-checked under its root.
 * Entry paths outside the allowlist ([ALLOWED_PREFIXES] + exact prefs entry)
 * are refused at verify time, so a hostile zip cannot write arbitrary files.
 *
 * On a successful import the engine writes the P220 pending flag via
 * [markRestorePending] (delegating to [RestoreGate]) so the boot receiver /
 * host can record that a restore happened. It does NOT clear it — see
 * RestoreGate KDoc.
 */
object BackupZipEngine {

    const val FORMAT = 1
    const val MANIFEST_ENTRY = "manifest.json"
    /** IMP-126 zip-bomb caps for restore staging. */
    const val MAX_ENTRIES = 512
    const val MAX_ENTRY_BYTES = 64L * 1024 * 1024
    const val MAX_TOTAL_BYTES = 256L * 1024 * 1024
    /** IMP-126: the manifest is read whole into memory before any cap on
     *  *listed* entries exists, so its inflated size is capped separately. */
    const val MAX_MANIFEST_BYTES = 4L * 1024 * 1024
    const val SETTINGS_ENTRY = "shared_prefs/shiina_settings_prefs.xml"

    /**
     * D3/M17: the media service keys travel as one plaintext JSON entry ("service
     * id -> key") that is produced by opening each sealed entry on export and
     * re-sealed with this install's own key on import; an entry that cannot be
     * re-sealed is dropped and named. Never a raw prefs copy.
     */
    const val MEDIA_KEYS_ENTRY = "prefs/shiina_media_keys.json"

    const val KIND_PLAIN = "plain"
    const val KIND_SEALED = "sealed"
    const val KIND_SETTINGS = "settings-snapshot"
    const val KIND_MEDIA_KEYS = "media-keys"

    /**
     * IMP-175 cross-device kind: the entry carries PLAINTEXT (bytes opened
     * under the source phone's keystore key), so the whole zip can only be
     * trusted inside the passphrase-encrypted `.shiinabak` envelope. Import
     * writes such an entry back only after re-sealing it with THIS install's
     * keystore key ([swapOne]); a plain unencrypted `.zip` carrying this
     * kind is refused at parse time (see [requiresEncryptedEnvelope]) so the
     * plain-zip path never gains a plaintext-secret restore.
     */
    const val KIND_PORTABLE_SEALED = "portable-sealed"

    /** Zip entry prefixes this engine will ever write on restore. */
    private val ALLOWED_PREFIXES = listOf(
        "files/conversations/",
        "files/projects/",
        "files/tasks/",
        "files/notifications/",
        "files/memory/",
        "files/task_memory/",
        "files/channels/",
    )

    // Exact live files (relative to filesDir) carried as plain/sealed data.
    // Conversations/tasks/notifications are the owned JSON stores found by
    // audit; settings travels as a snapshot entry, never raw XML.
    // `projects/shiina-projects.json` is deliberately NOT here (P236 §F4):
    // its env values are plaintext until ProjectStore env sealing lands
    // (§F3 pending) — see the named exclusion in [exportBackup]. It resumes
    // once env values are sealed.
    private val PLAIN_FILES = listOf(
        "conversations/shiina-chat.json",
        "tasks/plans.json",
        "tasks/saved-tasks.json",
        "tasks/due.json",
        "notifications/rules.json",
        "notifications/watermarks.json",
    )

    private val SEALED_FILES = PlainData.FILES.keys.toList() // memory/*, task_memory/*
    private const val CHANNELS_FILE = "channels/channels.json"
    private const val PORTABLE_SEALED_CHANNELS_ENTRY = "files/channels/channels.json"
    private const val PROJECTS_FILE = "projects/shiina-projects.json"

    data class ExportOutcome(
        val zipFile: File?,
        val included: List<String>,
        val excluded: List<Pair<String, String>>,
        val sealedIncluded: List<String>,
        /** IMP-175: entries carried as [KIND_PORTABLE_SEALED] plaintext inside an encrypted envelope. */
        val portableSealedIncluded: List<String> = emptyList(),
        /** IMP-126: non-fatal export warnings (e.g. media keys withheld from a bare `.zip`). */
        val warnings: List<String> = emptyList(),
        val error: String? = null,
    )

    // --- export ------------------------------------------------------------

    /**
     * Writes a zip to [destDir]/shiina-backup-<stamp>-<id>.zip (read-only
     * copies; sources are never mutated) and returns the outcome. Null
     * [ExportOutcome.zipFile] means nothing was finished — a half-written
     * zip is deleted, never left looking valid.
     */
    fun exportBackup(
        context: Context,
        destDir: File,
        /** IMP-175: true only from the `.shiinabak` path — sealed stores are
         *  opened here and carried as [KIND_PORTABLE_SEALED] plaintext. */
        portableSealed: Boolean = false,
    ): ExportOutcome {
        val app = context.applicationContext
        val excluded = mutableListOf<Pair<String, String>>()
        val sealedIncluded = mutableListOf<String>()
        val portableIncluded = mutableListOf<String>()
        val included = mutableListOf<String>()
        val exportWarnings = mutableListOf<String>()
        var zipFile: File? = null
        val stagedTemps = mutableListOf<File>()
        return try {
            runCatching { MemoryRuntime.of(app).store().reloadIfNeeded() }
            destDir.mkdirs()
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            zipFile = File(destDir, "shiina-backup-$stamp-${UUID.randomUUID().toString().take(8)}.zip")

            val staged = linkedMapOf<String, Pair<File, String>>() // entry -> (source, kind)
            PLAIN_FILES.forEach { rel ->
                val src = File(app.filesDir, rel)
                if (src.isFile) staged["files/$rel"] = src to KIND_PLAIN
                else excluded += rel to "not present on this phone"
            }
            SEALED_FILES.forEach { rel ->
                val src = File(app.filesDir, rel)
                if (!src.isFile) {
                    excluded += rel to "not present on this phone"
                    return@forEach
                }
                if (!isSealedBytes(src)) {
                    excluded += rel to "not SecretEnvelope-sealed (legacy/plain) — refused; re-save memory on this phone to seal it"
                    return@forEach
                }
                if (!portableSealed) {
                    staged["files/$rel"] = src to KIND_SEALED
                    sealedIncluded += rel
                    return@forEach
                }
                // IMP-175 cross-device: open under this phone's keystore key and
                // carry plaintext. The ONLY caller is the passphrase-encrypted
                // .shiinabak export, so the opened bytes never leave the
                // envelope. An entry that does not open is named, never guessed.
                val plain = openSealedFileBytes(app, rel, src.readBytes())
                if (plain == null) {
                    excluded += rel to "sealed entry does not open on this phone — dropped (cannot be re-encrypted for another phone)"
                    return@forEach
                }
                val tmp = File(destDir, ".portable-${UUID.randomUUID().toString().take(8)}.bin")
                tmp.writeBytes(plain)
                stagedTemps += tmp
                staged["files/$rel"] = tmp to KIND_PORTABLE_SEALED
                portableIncluded += rel
            }
            // P236 §F4: project env values are plaintext until §F3 env sealing
            // lands, so the projects file is refused whole (named, never
            // copied) rather than carried verbatim like the other plain files.
            val projects = File(app.filesDir, PROJECTS_FILE)
            excluded += PROJECTS_FILE to if (projects.isFile) {
                "carries plaintext project env values until ProjectStore env is sealed (§F3 pending, P236 §F4) — refused whole; project backup resumes once envSealed lands"
            } else {
                "not present on this phone"
            }
            val channels = File(app.filesDir, CHANNELS_FILE)
            when {
                !channels.isFile -> excluded += CHANNELS_FILE to "not present on this phone"
                isSealedOnlyChannels(channels) && !portableSealed -> staged["files/$CHANNELS_FILE"] = channels to KIND_SEALED
                portableSealed -> {
                    // IMP-175: open each tokenSealed field here, carry the same
                    // row shape with plaintext `token` fields inside the
                    // envelope only. A sealed value that does not open drops
                    // that row's token (named); no plaintext-on-disk fallback.
                    val tmp = channelsPortableTemp(app, channels, destDir, excluded)
                    if (tmp != null) {
                        stagedTemps += tmp
                        staged["files/$CHANNELS_FILE"] = tmp to KIND_PORTABLE_SEALED
                        portableIncluded += CHANNELS_FILE
                    }
                }
                else -> excluded += CHANNELS_FILE to "carries a plaintext token field — refused whole (tokens must be tokenSealed)"
            }
            // Settings snapshot: temp file materialized below so sha256/size
            // are computed over exactly the bytes that land in the zip.
            val settingsTemp = File(destDir, ".settings-snapshot-${UUID.randomUUID().toString().take(8)}.json")
            val settingsKind = collectSettingsEntry(app, settingsTemp, excluded)
            if (settingsKind != null) staged[SETTINGS_ENTRY] = settingsTemp to settingsKind
            // D3/M17: the media service keys (image/video vendors with no chat
            // endpoint) are carried per item: every entry that opens here goes into
            // one plaintext JSON map, and the ones that do not are named.
            val (mediaKeys, droppedKeys) = com.example.shiina.media.MediaServiceKeys.exportPlain(app)
            droppedKeys.forEach { id -> excluded += "$MEDIA_KEYS_ENTRY#$id" to "sealed entry does not open on this phone — dropped" }
            val mediaTemp = File(destDir, ".media-keys-${UUID.randomUUID().toString().take(8)}.json")
            // IMP-126: media keys are plaintext in this entry, so they must
            // never ride a bare (possibly shared) `.zip` — only the
            // passphrase-encrypted `.shiinabak` export (portableSealed=true,
            // whose caller wraps this zip and deletes the plaintext form)
            // may carry them. On the plain path they are withheld and
            // warned about, named in `excluded` + `warnings`.
            if (mediaKeys.isNotEmpty() && portableSealed) {
                val doc = JSONObject()
                mediaKeys.forEach { (id, key) -> doc.put(id, key) }
                mediaTemp.writeText(doc.toString(), Charsets.UTF_8)
                staged[MEDIA_KEYS_ENTRY] = mediaTemp to KIND_MEDIA_KEYS
            } else if (mediaKeys.isNotEmpty()) {
                excluded += MEDIA_KEYS_ENTRY to "media service keys withheld from unencrypted zip — export an encrypted (.shiinabak) backup to carry them (IMP-126)"
                exportWarnings += "Media service keys were NOT included: a bare .zip must not carry plaintext keys. Export an encrypted (.shiinabak) backup to include them."
            } else {
                excluded += MEDIA_KEYS_ENTRY to "no media service key stored"
            }

            val entries = mutableListOf<ZipBackupEntry>()
            ZipOutputStream(FileOutputStream(zipFile).buffered()).use { zip ->
                staged.forEach { (entry, pair) ->
                    val (src, kind) = pair
                    val size = src.length()
                    val sha = sha256Of(src)
                    entries += ZipBackupEntry(entry, size, sha, kind)
                    if (kind == KIND_PLAIN || kind == KIND_SETTINGS || kind == KIND_MEDIA_KEYS) included += entry
                    if (kind == KIND_PORTABLE_SEALED) included += entry
                    zip.putNextEntry(ZipEntry(entry))
                    src.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
                val manifest = buildManifest(app, entries, sealedIncluded, excluded)
                zip.putNextEntry(ZipEntry(MANIFEST_ENTRY))
                zip.write(manifest.toString().toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            settingsTemp.delete()
            mediaTemp.delete()
            stagedTemps.forEach { it.delete() }
            ExportOutcome(zipFile, included, excluded, sealedIncluded, portableIncluded, warnings = exportWarnings)
        } catch (t: Throwable) {
            zipFile?.delete()
            stagedTemps.forEach { it.delete() }
            ExportOutcome(null, included, excluded, sealedIncluded, portableIncluded, warnings = exportWarnings, error = t.message ?: t.javaClass.simpleName)
        }
    }

    /**
     * P236 §F4 gate shared with [BackupEngine]: the no-cipher [toJson] writes
     * persona text, a proxy URL and channel accounts in plaintext, so a
     * snapshot carrying any of them must be refused whole (never partially
     * blanked). Returns the refusal reason, or null when the snapshot is
     * secret-free and safe to export through that codec. Pure.
     */
    fun settingsExportRefusal(snapshot: SettingsSnapshot): String? = when {
        snapshot.personaText.isNotBlank() ->
            "settings carry persona text — refused whole; clear persona text, export again (P236 §F4)"
        !snapshot.networkProxy.isNullOrBlank() ->
            "settings carry a network proxy URL (may embed credentials) — refused whole; clear the proxy, export again"
        snapshot.channels.any { !it.account.isNullOrBlank() } ->
            "settings carry a channel account — refused whole; clear channel accounts, export again (P236 §F4)"
        else -> null
    }

    /**
     * Materializes the secret-free settings snapshot to [tempOut]; returns
     * [KIND_SETTINGS] or null (excluded + named) when absent or carrying
     * persona text, a proxy URL, or a channel account (see
     * [settingsExportRefusal]). The snapshot string goes through
     * [SettingsPrefs.load] + [toJson] — the same codec the existing JSON
     * engine uses — never a raw prefs-XML copy, so no other prefs key can
     * leak into the zip.
     */
    private fun collectSettingsEntry(app: Context, tempOut: File, excluded: MutableList<Pair<String, String>>): String? {
        val raw = app.getSharedPreferences(SETTINGS_PREFS_NAME, Context.MODE_PRIVATE)
            .getString(SETTINGS_KEY, null)
        if (raw.isNullOrBlank()) {
            excluded += SETTINGS_ENTRY to "no settings snapshot stored"
            return null
        }
        val snapshot = runCatching { SettingsPrefs.load(app) }.getOrNull()
        if (snapshot == null) {
            excluded += SETTINGS_ENTRY to "settings snapshot unreadable"
            return null
        }
        settingsExportRefusal(snapshot)?.let { reason ->
            excluded += SETTINGS_ENTRY to reason
            return null
        }
        tempOut.writeText(toJson(snapshot), Charsets.UTF_8)
        return KIND_SETTINGS
    }

    private fun buildManifest(
        app: Context,
        entries: List<ZipBackupEntry>,
        sealedIncluded: List<String>,
        excluded: List<Pair<String, String>>,
    ): JSONObject {
        val files = JSONArray()
        entries.forEach { e ->
            files.put(
                JSONObject()
                    .put("path", e.path)
                    .put("size", e.sizeBytes)
                    .put("sha256", e.sha256)
                    .put("kind", e.kind),
            )
        }
        val sealedArr = JSONArray()
        sealedIncluded.forEach { sealedArr.put(it) }
        val excludedArr = JSONArray()
        excluded.forEach { (path, reason) ->
            excludedArr.put(JSONObject().put("path", path).put("reason", reason))
        }
        return JSONObject()
            .put("format", FORMAT)
            .put("appVersion", appVersion(app))
            .put("packageName", app.packageName)
            .put("exportedAtMs", System.currentTimeMillis())
            .put("files", files)
            .put("sealedFiles", sealedArr)
            .put("excluded", excludedArr)
    }

    // --- import --------------------------------------------------------------

    /**
     * Verifies [zipFile] fully (manifest + per-entry sha256 against staged
     * bytes) BEFORE touching live data, then — only with
     * [confirmOverwrite] — swaps staged files into place per-file.
     * Without confirm, returns a refused report and changes nothing.
     */
    fun importBackup(
        context: Context,
        zipFile: File,
        confirmOverwrite: Boolean,
        /** IMP-175: true only for a zip decrypted from `.shiinabak` this call.
         *  A portable-sealed entry without it refuses the WHOLE import. */
        requiresEncryptedEnvelope: Boolean = false,
    ): ZipImportReport {
        if (!zipFile.isFile) return ZipImportReport(false, refusedReason = "zip not found: ${zipFile.name}")
        if (!confirmOverwrite) {
            return ZipImportReport(
                false,
                refusedReason = "refused: caller confirm flag required before overwriting live data",
            )
        }
        val app = context.applicationContext
        val staging = File(app.cacheDir, "backup-import-${UUID.randomUUID().toString().take(8)}")
        return try {
            staging.mkdirs()
            val parsed = parseAndStage(app, zipFile, staging, requiresEncryptedEnvelope)
                ?: return ZipImportReport(false, refusedReason = lastRefusal)
            val (manifest, stagedFiles, skippedSealed, stagedKinds) = parsed

            // IMP-126: snapshot every live file this import may overwrite
            // BEFORE the first swap — file bytes for `files/` entries and
            // the raw prefs strings for the settings/media-keys entries.
            // A failed swap then rolls back the whole restore instead of
            // leaving a torn mix of old and new files (partial-restore
            // corruption). Settings/media-keys still run first so their
            // failure aborts before any file swap, and the prefs snapshot
            // restores them byte-for-byte if a later file swap fails.
            val rollback = snapshotLiveForRollback(app, stagedFiles.keys)
            val prefsRollback = snapshotPrefsForRollback(app, stagedFiles.keys)
            val importWarnings = mutableListOf<String>()
            val results = mutableListOf<ZipRestoreFileResult>()
            val skippedKeys = mutableListOf<String>()
            // Non-file entries first so a settings/media-keys failure aborts
            // with every live file still at its pre-restore bytes.
            val ordered = stagedFiles.entries.sortedBy { e ->
                when (e.key) {
                    SETTINGS_ENTRY -> 0
                    MEDIA_KEYS_ENTRY -> 1
                    else -> 2
                }
            }
            var aborted = false
            for ((entry, stagedFile) in ordered) {
                val result = if (aborted) {
                    ZipRestoreFileResult(entry, false, "not applied: restore aborted and rolled back")
                } else {
                    val r = swapOne(app, entry, stagedFile, skippedKeys, stagedKinds[entry])
                    if (!r.ok) {
                        aborted = true
                        rollbackLiveFromSnapshot(app, rollback)
                        rollbackPrefsFromSnapshot(app, prefsRollback)
                    }
                    r
                }
                results += result
            }
            if (MEDIA_KEYS_ENTRY in stagedFiles && !requiresEncryptedEnvelope) {
                importWarnings += "Plaintext media keys in '$MEDIA_KEYS_ENTRY' were refused: they only restore from a .shiinabak decrypted in this call (IMP-126)."
            }
            // IMP-126: reload ALL in-memory stores that own restored files,
            // not just conversations, so a later persist from a stale RAM
            // copy cannot overwrite the restored bytes (memory/profile/
            // task-memory via MemoryRuntime, settings via its cache).
            reloadStoresAfterRestore(app, stagedFiles.keys)
            val report = ZipImportReport(
                verified = true,
                results = results,
                skippedSealed = skippedSealed,
                skippedKeys = skippedKeys,
                sourceAppVersion = manifest.optString("appVersion").ifBlank { null },
                warnings = importWarnings,
            )
            if (!aborted && results.any { it.ok }) RestoreGate.markRestorePending(app, sourceZip = zipFile.name)
            report
        } finally {
            staging.deleteRecursively()
        }
    }

    /**
     * IMP-126 pre-swap snapshot: live bytes (or `null` = absent) for every
     * file entry the import will overwrite, keyed by zip entry. Bounded by
     * the staged-size caps already enforced in [parseAndStage].
     */
    private fun snapshotLiveForRollback(app: Context, entries: Set<String>): Map<String, ByteArray?> {
        val out = linkedMapOf<String, ByteArray?>()
        for (entry in entries) {
            if (entry == SETTINGS_ENTRY || entry == MEDIA_KEYS_ENTRY) continue
            val dest = File(app.filesDir, entry.removePrefix("files/"))
            out[entry] = runCatching { if (dest.isFile) dest.readBytes() else null }.getOrNull()
        }
        return out
    }

    /**
     * IMP-126 prefs half of the pre-swap snapshot: the raw stored strings
     * the settings/media-keys swaps overwrite (the sealed settings
     * document under [SETTINGS_KEY], the sealed media-keys map under
     * [com.example.shiina.media.MediaServiceKeys.KEYS_KEY]), `null` =
     * absent. Restoring these strings byte-for-byte is an exact rollback
     * for the prefs swaps, which write only through those keys.
     */
    private fun snapshotPrefsForRollback(app: Context, entries: Set<String>): Map<String, String?> {
        val out = linkedMapOf<String, String?>()
        if (SETTINGS_ENTRY in entries) {
            out[SETTINGS_ENTRY] = runCatching {
                app.getSharedPreferences(SETTINGS_PREFS_NAME, Context.MODE_PRIVATE)
                    .getString(SETTINGS_KEY, null)
            }.getOrNull()
        }
        if (MEDIA_KEYS_ENTRY in entries) {
            out[MEDIA_KEYS_ENTRY] = runCatching {
                app.getSharedPreferences(MEDIA_KEYS_PREFS, Context.MODE_PRIVATE)
                    .getString(com.example.shiina.media.MediaServiceKeys.KEYS_KEY, null)
            }.getOrNull()
        }
        return out
    }

    /** IMP-126: restore every snapshotted prefs string (remove keys that were absent). */
    private fun rollbackPrefsFromSnapshot(app: Context, snapshot: Map<String, String?>) {
        for ((entry, value) in snapshot) {
            val (prefsName, key) = when (entry) {
                SETTINGS_ENTRY -> SETTINGS_PREFS_NAME to SETTINGS_KEY
                MEDIA_KEYS_ENTRY -> MEDIA_KEYS_PREFS to
                    com.example.shiina.media.MediaServiceKeys.KEYS_KEY
                else -> continue
            }
            runCatching {
                val editor = app.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit()
                if (value == null) editor.remove(key) else editor.putString(key, value)
                editor.commit()
            }
        }
        // IMP-126: drop stale RAM copies so the rolled-back bytes are what
        // later reads/persists see. SettingsPrefs.save refreshes its cache
        // on the success path; after a rollback the raw-string restore
        // leaves the cache holding the (aborted) restored snapshot.
        if (SETTINGS_ENTRY in snapshot) {
            runCatching { SettingsPrefs.invalidateCacheForTest() }
        }
    }

    /** IMP-126: restore every snapshotted live file (delete ones that were absent). */
    private fun rollbackLiveFromSnapshot(app: Context, snapshot: Map<String, ByteArray?>) {
        for ((entry, bytes) in snapshot) {
            val dest = File(app.filesDir, entry.removePrefix("files/"))
            runCatching {
                if (bytes == null) {
                    if (dest.isFile) dest.delete()
                } else {
                    dest.parentFile?.mkdirs()
                    AtomicFiles.write(dest, bytes, durable = true)
                }
            }
        }
    }

    /**
     * IMP-126 post-restore reload: drop stale RAM copies of every store
     * whose file was just swapped. Conversations reload from disk;
     * memory/profile/task-memory stores are rebuilt over the restored
     * files; the settings payload already went through
     * [SettingsPrefs.save], which refreshes its cache.
     */
    private fun reloadStoresAfterRestore(app: Context, entries: Set<String>) {
        runCatching {
            ConversationStore.of(app).reloadFromDiskForRestore()
            ConversationStore.of(app).persistNow()
        }
        val fileEntries = entries.filter { it.startsWith("files/") }
        if (fileEntries.any { it.startsWith("files/memory/") || it.startsWith("files/task_memory/") }) {
            runCatching { MemoryRuntime.of(app).reloadStoresForRestore() }
        }
        // D3/M17 media keys and the other file-backed stores (PlanStore,
        // SavedTaskStore, NotificationRulesStore, CatchUpWatermarksStore,
        // ChannelStore) hold no RAM copy — every read re-reads the file /
        // prefs — so the swap above is already what later reads see.
        // SettingsPrefs.save already refreshed its cache in swapOne; force
        // one drop so any mirror written outside save cannot linger stale.
        if (SETTINGS_ENTRY in entries) {
            runCatching { SettingsPrefs.invalidateCacheForTest() }
        }
    }

    private data class Parsed(
        val manifest: JSONObject,
        val staged: Map<String, File>,
        val skippedSealed: List<String>,
        /** IMP-175: manifest kind per staged path (drives re-seal in swapOne). */
        val kinds: Map<String, String> = emptyMap(),
    )

    @Volatile private var lastRefusal: String = "unreadable backup zip"

    /**
     * Reads manifest, stages every listed entry, verifies size+sha256.
     * Returns null (with [lastRefusal] set) on ANY gate failure; live files
     * are untouched at this point. Sealed-kind entries that do not verify as
     * sealed bytes are skipped (reported), not fatal — they never swap.
     */
    private fun parseAndStage(app: Context, zipFile: File, staging: File, requiresEncryptedEnvelope: Boolean = false): Parsed? {
        var manifest: JSONObject? = null
        val listed = linkedMapOf<String, ZipBackupEntry>()
        val staged = linkedMapOf<String, File>()
        val kinds = linkedMapOf<String, String>()
        val skippedSealed = mutableListOf<String>()
        return try {
            ZipInputStream(FileInputStream(zipFile).buffered()).use { zip ->
                var entry = zip.nextEntry
                var entryCount = 0
                var totalBytes = 0L
                while (entry != null) {
                    // IMP-126 zip-bomb caps: bounded entry count and staged
                    // bytes, checked before each entry is inflated.
                    if (++entryCount > MAX_ENTRIES || totalBytes > MAX_TOTAL_BYTES) {
                        lastRefusal = "zip exceeds entry/size limits (entries=$entryCount)"
                        return null
                    }
                    val name = entry.name
                    if (!entry.isDirectory) {
                        when {
                            name == MANIFEST_ENTRY -> {
                                // IMP-126: bound the manifest inflation too —
                                // it is read whole before the listed-entry
                                // caps apply, so an oversized manifest is a
                                // zip-bomb vector of its own.
                                val bytes = readBounded(zip, MAX_MANIFEST_BYTES) ?: run {
                                    lastRefusal = "manifest.json too large"
                                    return null
                                }
                                totalBytes += bytes.size
                                manifest = JSONObject(bytes.toString(Charsets.UTF_8))
                            }
                            else -> {
                                val out = stageTarget(staging, name) ?: run {
                                    lastRefusal = "refused entry name: $name"
                                    return null
                                }
                                // IMP-126: record the inflated path up front so the
                                // manifest cross-check below can reject unlisted
                                // entries (was: staged stayed empty at check time,
                                // so an unlisted payload staged unchecked).
                                val relName = out.relativeTo(staging).path.replace(File.separatorChar, '/')
                                staged[relName] = out
                                out.parentFile?.mkdirs()
                                var entryBytes = 0L
                                out.outputStream().use { sink ->
                                    val buf = ByteArray(8192)
                                    while (true) {
                                        val n = zip.read(buf)
                                        if (n < 0) break
                                        entryBytes += n
                                        totalBytes += n
                                        if (entryBytes > MAX_ENTRY_BYTES || totalBytes > MAX_TOTAL_BYTES) {
                                            lastRefusal = "zip entry too large: $name"
                                            return null
                                        }
                                        sink.write(buf, 0, n)
                                    }
                                }
                            }
                        }
                    }
                    entry = zip.nextEntry
                }
            }
            val man = manifest ?: run { lastRefusal = "missing manifest.json"; return null }
            if (man.optInt("format", -1) != FORMAT) {
                lastRefusal = "unsupported manifest format ${man.optInt("format", -1)} (expected $FORMAT)"
                return null
            }
            val pkg = man.optString("packageName")
            if (pkg.isNotBlank() && pkg != app.packageName) {
                lastRefusal = "manifest package $pkg != ${app.packageName}"
                return null
            }
            val files = man.optJSONArray("files") ?: run { lastRefusal = "manifest has no files list"; return null }
            for (i in 0 until files.length()) {
                val o = files.getJSONObject(i)
                listed[o.optString("path")] = ZipBackupEntry(
                    path = o.optString("path"),
                    sizeBytes = o.optLong("size", -1L),
                    sha256 = o.optString("sha256"),
                    kind = o.optString("kind", KIND_PLAIN),
                )
            }
            // Every staged file must be listed; every listed file must verify.
            staged.keys.forEach { stagedEntry ->
                if (stagedEntry !in listed) {
                    lastRefusal = "zip carries unlisted entry: $stagedEntry"
                    return nullBox()
                }
            }
            for ((path, spec) in listed) {
                if (spec.kind == KIND_PORTABLE_SEALED && !requiresEncryptedEnvelope) {
                    // IMP-175: portable-sealed plaintext must never restore from
                    // a bare (possibly shared) plain .zip.
                    lastRefusal = "refused $path — portable-sealed entries only restore from a .shiinabak decrypted in this call"
                    return nullBox()
                }
                if ((spec.kind == KIND_MEDIA_KEYS || path == MEDIA_KEYS_ENTRY) && !requiresEncryptedEnvelope) {
                    // IMP-126: plaintext media service keys must never
                    // restore from a bare (possibly shared) plain .zip —
                    // same envelope gate as portable-sealed plaintext.
                    lastRefusal = "refused $path — plaintext media keys only restore from a .shiinabak decrypted in this call"
                    return nullBox()
                }
                if (!isAllowedEntry(path)) {
                    lastRefusal = "refused entry path outside allowlist: $path"
                    return nullBox()
                }
                val f = stageTarget(staging, path) ?: return nullBox("refused entry name: $path")
                if (!f.isFile) {
                    lastRefusal = "listed entry missing from zip: $path"
                    return nullBox()
                }
                if (f.length() != spec.sizeBytes) {
                    lastRefusal = "size mismatch for $path (manifest ${spec.sizeBytes}, zip ${f.length()})"
                    return nullBox()
                }
                val actual = sha256Of(f)
                if (!actual.equals(spec.sha256, ignoreCase = true)) {
                    lastRefusal = "sha256 mismatch for $path — zip refused, nothing restored"
                    return nullBox()
                }
                if (spec.kind == KIND_SEALED && !isSealedBytes(f)) {
                    skippedSealed += path // never swap unsealed bytes claiming to be sealed
                } else if (spec.kind == KIND_PORTABLE_SEALED && isSealedBytes(f)) {
                    // Bytes already sealed (tampered/foreign payload): never
                    // re-seal ciphertext as if it were plaintext — skip named.
                    skippedSealed += path
                } else if (spec.kind == KIND_PORTABLE_SEALED && !isPortableSealedPath(path)) {
                    // IMP-175 verify fix: a portable-sealed kind on a path this
                    // engine never emits as portable-sealed (plain callers,
                    // arbitrary allowed prefixes) must never re-seal blindly
                    // and swap a foreign plaintext payload into that file.
                    skippedSealed += path
                } else {
                    staged[path] = f
                    kinds[path] = spec.kind
                }
            }
            Parsed(man, staged, skippedSealed, kinds)
        } catch (t: Throwable) {
            lastRefusal = "unreadable backup zip: ${t.message ?: t.javaClass.simpleName}"
            null
        }
    }

    private fun nullBox(reason: String? = null): Parsed? {
        if (reason != null) lastRefusal = reason
        return null
    }

    /**
     * Swaps one staged file into its live path. Settings-snapshot goes
     * through [SettingsPrefs.save]; everything else is an atomic file copy
     * (stage bytes → temp beside target → [AtomicFiles] move).
     */
    private fun swapOne(
        app: Context,
        entry: String,
        stagedFile: File,
        skippedKeys: MutableList<String>,
        /** IMP-175 manifest kind for this entry; null (older parses) = verbatim. */
        kind: String? = null,
    ): ZipRestoreFileResult {
        return try {
            when {
                entry == SETTINGS_ENTRY -> {
                    val snapshot = fromJson(stagedFile.readText(Charsets.UTF_8))
                    SettingsPrefs.save(app, snapshot)
                    ZipRestoreFileResult(entry, true)
                }
                // D3/M17: the carried media service keys are plaintext per item here;
                // they are re-sealed with this install's own keystore key, and the
                // entries that cannot be sealed are dropped and named.
                entry == MEDIA_KEYS_ENTRY -> {
                    val doc = runCatching { JSONObject(stagedFile.readText(Charsets.UTF_8)) }.getOrNull()
                        ?: return ZipRestoreFileResult(entry, false, "not a JSON object")
                    val plain = buildMap {
                        doc.keys().forEach { id ->
                            // IMP-126: an unlisted/blank envelope entry must
                            // not seed a blank-or-unsealable media key.
                            val v = doc.optString(id)
                            if (id.isNotBlank() && v.isNotBlank()) put(id, v)
                        }
                    }
                    val failed = com.example.shiina.media.MediaServiceKeys.importPlain(app, plain)
                    skippedKeys += failed.map { id -> "$entry#$id" }
                    ZipRestoreFileResult(entry, true, if (failed.isEmpty()) "" else "dropped: ${failed.joinToString(", ")}")
                }
                else -> {
                    val rel = entry.removePrefix("files/")
                    val dest = File(app.filesDir, rel)
                    val root = app.filesDir.canonicalPath
                    if (!dest.canonicalPath.startsWith(root + File.separator)) {
                        return ZipRestoreFileResult(entry, false, "dest escapes filesDir")
                    }
                    dest.parentFile?.mkdirs()
                    // IMP-175: ONLY a manifest-kind portable-sealed entry is
                    // staged plaintext (it only exists inside the decrypted
                    // envelope). Re-seal it with THIS install's keystore key
                    // BEFORE any byte lands live, so the on-disk result is
                    // SecretEnvelope-sealed, never the carried plaintext.
                    // Verbatim sealed entries (plain zip path, older
                    // .shiinabak) keep the pre-IMP-175 byte-for-byte swap.
                    val stagedBytes = stagedFile.readBytes()
                    val writeBytes = if (kind == KIND_PORTABLE_SEALED) {
                        if (rel == CHANNELS_FILE) {
                            channelsSealedForImport(app, stagedBytes)
                                ?: return ZipRestoreFileResult(entry, false, "could not re-seal channels tokens with this phone's key — nothing written for this file")
                        } else {
                            sealFileBytesForImport(app, rel, stagedBytes)
                                ?: return ZipRestoreFileResult(entry, false, "could not re-seal $rel with this phone's key — nothing written for this file")
                        }
                    } else {
                        stagedBytes
                    }
                    val ok = AtomicFiles.write(dest, writeBytes, durable = true)
                    ZipRestoreFileResult(entry, ok, if (ok) "" else "atomic write failed")
                }
            }
        } catch (t: Throwable) {
            ZipRestoreFileResult(entry, false, t.message ?: t.javaClass.simpleName)
        }
    }

    // --- IMP-175 portable-sealed helpers ------------------------------------
    // The keystore alias for a carried sealed file lives in [PlainData.FILES].
    // Opening/sealing always goes through SecretEnvelope with that alias's
    // KeyCipher; a second seal of a channels row goes through the same
    // DEFAULT alias ChannelStore itself uses. Pure string transforms below
    // (channels rows) are unit-testable without a Context or keystore.

    /** Opens one sealed live file under its registered alias. Null when unreadable. */
    private fun openSealedFileBytes(app: Context, rel: String, sealed: ByteArray): ByteArray? {
        val alias = PlainData.FILES[rel] ?: return null
        val cipher = runCatching { PlainData.cipher(alias) }.getOrNull() ?: return null
        return runCatching {
            when (val r = SecretEnvelope.openBytesResult(cipher, sealed)) {
                is SecretEnvelope.OpenResult.Opened -> r.value
                else -> null
            }
        }.getOrNull()
    }

    /** Re-seals plaintext [plain] under the alias registered for [rel]. Null when sealing fails. */
    private fun sealFileBytesForImport(app: Context, rel: String, plain: ByteArray): ByteArray? {
        val alias = PlainData.FILES[rel] ?: return null
        val cipher = runCatching { PlainData.cipher(alias) }.getOrNull() ?: return null
        return runCatching { SecretEnvelope.sealBytes(cipher, plain) }.getOrNull()
    }

    /**
     * Portable channels export: every `tokenSealed`/`appTokenSealed` field is
     * opened and emitted as plaintext `token`/`appToken` under the same row
     * shape. Returns null (and names [excluded]) when the document does not
     * parse or carries a plaintext token already; a sealed value that will
     * not open drops only its own field (named), rows survive.
     */
    private fun channelsPortableTemp(
        app: Context,
        channels: File,
        destDir: File,
        excluded: MutableList<Pair<String, String>>,
    ): File? {
        val doc = runCatching { JSONObject(channels.readText(Charsets.UTF_8)) }.getOrNull()
        if (doc == null) {
            excluded += CHANNELS_FILE to "channels document unreadable — refused whole"
            return null
        }
        val arr = doc.optJSONArray("channels") ?: run {
            excluded += CHANNELS_FILE to "channels document has no channels list — refused whole"
            return null
        }
        val cipher = runCatching {
            com.example.shiina.settings.KeystoreKeyCipher(com.example.shiina.settings.DEFAULT_KEY_ALIAS)
        }.getOrNull() ?: run {
            excluded += CHANNELS_FILE to "keystore cipher unavailable — refused whole"
            return null
        }
        val out = portedChannelsJson(arr, cipher, dropped = excluded, pathForDrop = CHANNELS_FILE) ?: run {
            excluded += CHANNELS_FILE to "carries a plaintext token field — refused whole (tokens must be tokenSealed)"
            return null
        }
        val tmp = File(destDir, ".portable-channels-${UUID.randomUUID().toString().take(8)}.json")
        tmp.writeText(out, Charsets.UTF_8)
        return tmp
    }

    /** Re-seals a portable channels document for import. Null on any parse/seal failure. */
    private fun channelsSealedForImport(app: Context, plainDoc: ByteArray): ByteArray? {
        val text = plainDoc.toString(Charsets.UTF_8)
        val cipher = runCatching {
            com.example.shiina.settings.KeystoreKeyCipher(com.example.shiina.settings.DEFAULT_KEY_ALIAS)
        }.getOrNull() ?: return null
        val sealedText = runCatching { reSealedChannelsJson(JSONObject(text), cipher) }.getOrNull() ?: return null
        return sealedText.toByteArray(Charsets.UTF_8)
    }

    /**
     * Pure export transform (IMP-175): sealed token fields -> plaintext
     * fields. Null when a row already carries a non-blank plaintext token
     * (the same fail-closed gate as the plain path) or the array shape is
     * wrong. A sealed value that will not open is dropped field-wise and
     * named in [dropped] (never written as its sealed text).
     */
    internal fun portedChannelsJson(
        arr: org.json.JSONArray,
        cipher: com.example.shiina.settings.KeyCipher,
        dropped: MutableList<Pair<String, String>>,
        pathForDrop: String,
    ): String? {
        val outArr = org.json.JSONArray()
        for (i in 0 until arr.length()) {
            val row = arr.optJSONObject(i) ?: return null
            val id = row.optString("id")
            if (row.optString("token").isNotBlank() || row.optString("appToken").isNotBlank()) return null
            val next = org.json.JSONObject()
            row.keys().forEach { key ->
                if (key == "tokenSealed" || key == "appTokenSealed") {
                    val field = if (key == "tokenSealed") "token" else "appToken"
                    val sealed = row.optString(key)
                    val plain = SecretEnvelope.openText(cipher, sealed)
                    if (!sealed.isNullOrBlank() && plain == null) {
                        dropped += "$pathForDrop#$id" to "$field sealed value does not open on this phone — dropped"
                    }
                    next.put(field, plain ?: "")
                } else {
                    val v = row.opt(key)
                    if (v != null) next.put(key, v)
                }
            }
            outArr.put(next)
        }
        return JSONObject().put("channels", outArr).toString()
    }

    /**
     * Pure import transform (IMP-175): plaintext token fields -> sealed
     * fields, fail-closed. Null when the document is malformed or ANY
     * non-blank token cannot be sealed (the whole file refuses; the live
     * channels file is never half-resealed or written in plaintext).
     */
    internal fun reSealedChannelsJson(doc: JSONObject, cipher: com.example.shiina.settings.KeyCipher): String? {
        val arr = doc.optJSONArray("channels") ?: return null
        val outArr = org.json.JSONArray()
        for (i in 0 until arr.length()) {
            val row = arr.optJSONObject(i) ?: return null
            val next = org.json.JSONObject()
            row.keys().forEach { key ->
                when (key) {
                    "token", "appToken" -> {
                        val plainField = key
                        val sealedField = if (key == "token") "tokenSealed" else "appTokenSealed"
                        val plain = row.optString(plainField)
                        if (plain.isBlank()) {
                            // keep an existing sealed field if present; else blank sealed.
                            if (!row.optString(sealedField).isBlank()) next.put(sealedField, row.optString(sealedField))
                            else next.put(sealedField, "")
                        } else {
                            val sealed = runCatching { SecretEnvelope.sealText(cipher, plain) }.getOrNull()
                                ?: return null
                            next.put(sealedField, sealed)
                        }
                    }
                    "tokenSealed", "appTokenSealed" -> {
                        // handled above via the plaintext branch (or kept when blank handled)
                    }
                    else -> {
                        val v = row.opt(key)
                        if (v != null) next.put(key, v)
                    }
                }
            }
            // Rows missing both spellings gain blank sealed fields, mirroring
            // ChannelStore's written shape, so readers never see a tokenless row.
            if (!next.has("tokenSealed")) next.put("tokenSealed", "")
            if (!next.has("appTokenSealed")) next.put("appTokenSealed", "")
            outArr.put(next)
        }
        return JSONObject().put("channels", outArr).toString()
    }

    // --- storage breakdown (P219 screen section) -----------------------------

    data class StorageSection(
        val label: String,
        val path: String, // display path under filesDir, or "cacheDir"
        val bytes: Long,
        /** filesDir-relative dir name for clearable sections; null = not clearable here. */
        val clearableRelativeDir: String?,
        val isCache: Boolean = false,
    )

    /**
     * Real recursive sizes: every first-level subdir of filesDir (sorted by
     * size desc) + loose filesDir files as one row + cacheDir as one row.
     * Sizes are measured with [dirBytes] at call time; nothing is claimed.
     */
    fun storageBreakdown(context: Context): List<StorageSection> {
        val app = context.applicationContext
        val sections = mutableListOf<StorageSection>()
        val children = app.filesDir.listFiles().orEmpty()
        var looseBytes = 0L
        children.forEach { child ->
            if (child.isDirectory) {
                sections += StorageSection(
                    label = child.name + "/",
                    path = "filesDir/${child.name}/",
                    bytes = dirBytes(child),
                    clearableRelativeDir = child.name,
                )
            } else if (child.isFile) {
                looseBytes += child.length()
            }
        }
        if (looseBytes > 0L) {
            sections += StorageSection("files in filesDir root", "filesDir/", looseBytes, clearableRelativeDir = null)
        }
        sections += StorageSection(
            label = "cacheDir/",
            path = "cacheDir/",
            bytes = dirBytes(app.cacheDir),
            clearableRelativeDir = null,
            isCache = true,
        )
        return sections.sortedByDescending { it.bytes }
    }

    /**
     * Deletes ONLY the contents of one filesDir subdir (or cacheDir when
     * [StorageSection.isCache]) and returns freed bytes (measured before vs
     * after). The subdir itself is kept. Refuses the engine's own live-data
     * dirs? No — the SCREEN confirm dialog is the guard; this function is
     * the measured delete. It refuses `backups` contents? No: clearing any
     * listed section is the user's explicit confirmed choice. The one hard
     * refusal: relativeDir escaping filesDir, or "."/""/root entries.
     */
    fun clearSection(context: Context, section: StorageSection): Long {
        val app = context.applicationContext
        val dir: File = if (section.isCache) {
            app.cacheDir
        } else {
            val rel = section.clearableRelativeDir ?: return 0L
            if (rel.isBlank() || rel == "." || rel.contains('/') || rel.contains('\\') || rel.contains("..")) return 0L
            File(app.filesDir, rel)
        }
        if (!dir.exists()) return 0L
        val before = dirBytes(dir)
        dir.listFiles()?.forEach { child ->
            // Canonical guard: never delete through a symlinked child outside dir.
            val childCanon = runCatching { child.canonicalPath }.getOrDefault(child.absolutePath)
            val dirCanon = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
            if (childCanon.startsWith(dirCanon + File.separator)) child.deleteRecursively()
        }
        val after = dirBytes(dir)
        return (before - after).coerceAtLeast(0L)
    }

    fun dirBytes(dir: File): Long =
        if (!dir.exists()) 0L else dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    // --- helpers ---------------------------------------------------------------

    private fun isAllowedEntry(path: String): Boolean =
        path == SETTINGS_ENTRY || path == MEDIA_KEYS_ENTRY || ALLOWED_PREFIXES.any { path.startsWith(it) }

    /**
     * IMP-175 verify fix: the only paths exportBackup ever emits with
     * [KIND_PORTABLE_SEALED] — the sealed-file registry (the memory and
     * task_memory trees) and the channels file. Any other path claiming that
     * kind at import is skipped, never re-sealed-and-swapped.
     */
    private fun isPortableSealedPath(path: String): Boolean =
        path == PORTABLE_SEALED_CHANNELS_ENTRY || path in SEALED_FILES.map { "files/$it" }

    /** Zip-slip guard: entry must stay under [staging root]. */
    private fun stageTarget(staging: File, entry: String): File? {
        if (entry.isBlank() || entry.startsWith('/') || entry.contains('\\') || entry.split('/').any { it == ".." }) return null
        val f = File(staging, entry)
        val root = runCatching { staging.canonicalPath }.getOrDefault(staging.absolutePath)
        val canon = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
        return if (canon.startsWith(root + File.separator) || canon == root) f else null
    }

    private fun isSealedBytes(file: File): Boolean =
        runCatching { SecretEnvelope.isSealedBytes(file.readBytes()) }.getOrDefault(false)

    /**
     * Channels gate: file parses as JSON and NO object carries a plaintext
     * `token` field with a non-blank value (sealed stores only `tokenSealed`).
     * Any parse failure or plaintext token → refused whole.
     */
    private fun isSealedOnlyChannels(file: File): Boolean = runCatching {
        val doc = JSONObject(file.readText(Charsets.UTF_8))
        fun scan(v: Any?): Boolean = when (v) {
            is JSONObject -> {
                val plain = v.optString("token")
                if (plain.isNotBlank()) false else v.keys().asSequence().all { scan(v.opt(it)) }
            }
            is JSONArray -> (0 until v.length()).all { scan(v.opt(it)) }
            else -> true
        }
        scan(doc)
    }.getOrDefault(false)

    /** IMP-126: reads at most [maxBytes] from [input]; null once the cap is exceeded. */
    private fun readBounded(input: InputStream, maxBytes: Long): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun appVersion(app: Context): String = runCatching {
        app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "unknown"
    }.getOrDefault("unknown")

    private const val MEDIA_KEYS_PREFS = "shiina_media_keys" // mirrors MediaServiceKeys.PREFS
    private const val SETTINGS_PREFS_NAME = "shiina_settings_prefs" // mirrors SettingsPrefs.PREFS
    private const val SETTINGS_KEY = "settings_json" // mirrors SettingsPrefs.KEY_SETTINGS

    /** Streams [src] into this zip output (kept for symmetry with copyTo use above). */
    @Suppress("unused") private fun copyStream(src: InputStream, out: OutputStream) = src.copyTo(out)
}
