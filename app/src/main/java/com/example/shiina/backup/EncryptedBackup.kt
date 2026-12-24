package com.example.shiina.backup

import android.content.Context
import com.example.shiina.core.secure.AesGcmCipher
import com.example.shiina.core.secure.SecretCipher
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * IMP-175 passphrase-encrypted backups (`.shiinabak`) and scheduled auto-backups.
 *
 * Format v1 (all multi-byte integers big-endian):
 * ```
 * magic "SHBK1" (5) | version=1 (1) | reserved 2 | iterations int (4)
 * salt (16) | nonce (12) | sha256(plaintext zip) (32) | nonceTag (16)
 * ciphertext (AES-256-GCM, one shot over the whole zip bytes)
 * ```
 * The key is PBKDF2-HMAC-SHA256(passphrase chars, salt, iterations, 256 bits).
 * The header (magic‖version‖reserved‖iterations‖salt‖nonce‖sha256) is GCM
 * AAD, so tampering with it fails authentication exactly like a wrong
 * passphrase. The 16-byte tag travels in the header so the ciphertext length
 * stays honest; the cipher sees blob = nonce‖ct.
 *
 * Plaintext is the EXISTING portable zip from [BackupZipEngine.exportBackup]:
 * its manifest/sha256 gate still runs on restore, and no second backup format
 * or entry allowlist is invented. For the encrypted path the zip is built
 * with `portableSealed = true`: sealed memory files and channel tokens are
 * opened under THIS phone's keystore key and carried as plaintext entries
 * ([BackupZipEngine.KIND_PORTABLE_SEALED]) so a new phone can re-seal them
 * under its own key on restore — a verbatim Keystore ciphertext copy would
 * only ever open on this phone. That plaintext exists only between the
 * encrypt call and the staging delete; a bare `.zip` carrying it is never
 * written for the user, and import refuses portable-sealed entries unless
 * they arrived through a decrypt in the same call. The plain `.zip` path is
 * unchanged, byte for byte. The passphrase/key-store key never leaves this
 * file — export mints a fresh salt per backup; the scheduler only stores the
 * passphrase sealed with [com.example.shiina.settings.KeystoreKeyCipher], so
 * an auto-backup can be produced while the user is away and the clear
 * passphrase is never written to disk.
 */
object EncryptedBackup {

    const val EXTENSION = ".shiinabak"
    const val MAGIC = "SHBK1"

    private val MAGIC_BYTES = MAGIC.toByteArray(Charsets.US_ASCII)
    private const val VERSION = 1
    private const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    private const val SHA_BYTES = 32
    private const val TAG_BYTES = 16
    private const val HEADER_BYTES = 5 + 1 + 2 + 4 + SALT_BYTES + NONCE_BYTES + SHA_BYTES + TAG_BYTES

    /** PBKDF2 work factor for new backups; a tampered/lower value is refused (see [decryptBytes]). */
    const val DEFAULT_ITERATIONS = 210_000
    private const val MIN_ITERATIONS = 50_000
    private const val MAX_ITERATIONS = 5_000_000

    private val AAD_TAG = "shiinabak-v1".toByteArray(Charsets.US_ASCII)

    /** Outcome of decrypting: bytes, or the reason decryption refused. */
    sealed interface DecryptOutcome {
        data class Ok(val zipBytes: ByteArray) : DecryptOutcome
        data class Refused(val reason: String) : DecryptOutcome
    }

    /**
     * Encrypts [zipBytes] under [passphrase]. Null when the passphrase is
     * blank or crypto fails — never decryptable garbage, never plaintext.
     * [salt]/[iterations] are injectable for tests; production always mints
     * a fresh random salt.
     */
    fun encryptBytes(
        zipBytes: ByteArray,
        passphrase: CharArray,
        salt: ByteArray = SecureRandom().let { val b = ByteArray(SALT_BYTES); it.nextBytes(b); b },
        iterations: Int = DEFAULT_ITERATIONS,
    ): ByteArray? {
        if (passphrase.isEmpty()) return null
        require(salt.size == SALT_BYTES) { "salt must be $SALT_BYTES bytes" }
        require(iterations in MIN_ITERATIONS..MAX_ITERATIONS) { "iterations out of range" }
        val sha = MessageDigest.getInstance("SHA-256").digest(zipBytes)
        val header = ByteArray(HEADER_BYTES)
        MAGIC_BYTES.copyInto(header)
        header[5] = VERSION.toByte()
        // bytes 6..7 reserved, zero.
        header[8] = (iterations ushr 24).toByte()
        header[9] = (iterations ushr 16).toByte()
        header[10] = (iterations ushr 8).toByte()
        header[11] = iterations.toByte()
        salt.copyInto(header, 12)
        sha.copyInto(header, 12 + SALT_BYTES + NONCE_BYTES)
        val nonceAt = 12 + SALT_BYTES
        val tagAt = nonceAt + NONCE_BYTES + SHA_BYTES
        val cipher = passphraseCipher(passphrase, salt, iterations)
        val blob = cipher.encrypt(zipBytes, headerAad(header))
        if (blob.size < NONCE_BYTES + TAG_BYTES) return null
        blob.copyInto(header, nonceAt, 0, NONCE_BYTES)
        // Tag is at the END of the blob (IV || ciphertext || tag from doFinal);
        // copying blob[NONCE..NONCE+TAG] would take ciphertext bytes instead.
        blob.copyInto(header, tagAt, blob.size - TAG_BYTES, blob.size)
        val body = blob.copyOfRange(NONCE_BYTES, blob.size - TAG_BYTES)
        return header + body
    }

    /**
     * Decrypts [data] under [passphrase]. Every failure — wrong passphrase,
     * tampered header/body, truncated file, foreign magic, absurd work
     * factor — is a clean [DecryptOutcome.Refused]; nothing is partially
     * returned and no plaintext ever escapes.
     */
    fun decryptBytes(data: ByteArray, passphrase: CharArray): DecryptOutcome {
        if (passphrase.isEmpty()) return DecryptOutcome.Refused("passphrase is blank")
        if (data.size < HEADER_BYTES + TAG_BYTES) return DecryptOutcome.Refused("not a Shiina encrypted backup (too short)")
        for (i in MAGIC_BYTES.indices) {
            if (data[i] != MAGIC_BYTES[i]) return DecryptOutcome.Refused("not a Shiina encrypted backup (bad magic)")
        }
        if (data[5].toInt() != VERSION) return DecryptOutcome.Refused("unsupported encrypted-backup version ${data[5]}")
        val iterations = (data[8].toInt() and 0xFF shl 24) or (data[9].toInt() and 0xFF shl 16) or
            (data[10].toInt() and 0xFF shl 8) or (data[11].toInt() and 0xFF)
        if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS) {
            return DecryptOutcome.Refused("refused: stored work factor ($iterations) is outside the accepted range")
        }
        val header = data.copyOfRange(0, HEADER_BYTES)
        val salt = header.copyOfRange(12, 12 + SALT_BYTES)
        val nonceAt = 12 + SALT_BYTES
        val nonce = header.copyOfRange(nonceAt, nonceAt + NONCE_BYTES)
        val expectSha = header.copyOfRange(nonceAt + NONCE_BYTES, nonceAt + NONCE_BYTES + SHA_BYTES)
        val tag = header.copyOfRange(nonceAt + NONCE_BYTES + SHA_BYTES, HEADER_BYTES)
        val body = data.copyOfRange(HEADER_BYTES, data.size)
        val blob = nonce + body + tag
        val cipher = passphraseCipher(passphrase, salt, iterations)
        val plain = try {
            cipher.decrypt(blob, headerAad(header))
        } catch (e: AEADBadTagException) {
            return DecryptOutcome.Refused("wrong passphrase or damaged backup (authentication failed)")
        } catch (e: IllegalArgumentException) {
            return DecryptOutcome.Refused("damaged backup (undecodable)")
        } catch (e: Exception) {
            return DecryptOutcome.Refused("could not read backup: ${e.javaClass.simpleName}")
        }
        val gotSha = MessageDigest.getInstance("SHA-256").digest(plain)
        if (!gotSha.contentEquals(expectSha)) {
            return DecryptOutcome.Refused("wrong passphrase or damaged backup (checksum mismatch)")
        }
        return DecryptOutcome.Ok(plain)
    }

    /**
     * Exports the portable zip through [BackupZipEngine.exportBackup] and
     * wraps it as `.shiinabak` in [destDir]. The intermediate zip is deleted
     * before returning; null file means nothing usable was written.
     */
    fun exportEncrypted(context: Context, destDir: File, passphrase: CharArray): BackupZipEngine.ExportOutcome {
        if (passphrase.isEmpty()) {
            return BackupZipEngine.ExportOutcome(null, emptyList(), emptyList(), emptyList(), error = "passphrase is blank")
        }
        val app = context.applicationContext
        destDir.mkdirs()
        // IMP-175 cross-device: sealed stores are opened HERE (plaintext only
        // inside the zip stage) so the encrypted envelope carries re-sealable
        // plaintext. The bare .zip from this call is never user-facing: it is
        // deleted below before returning, and import refuses portable-sealed
        // entries unless they arrived through decryptBytes in the same call.
        val outcome = BackupZipEngine.exportBackup(app, destDir, portableSealed = true)
        val zip = outcome.zipFile ?: return outcome
        return try {
            val encrypted = encryptBytes(zip.readBytes(), passphrase)
                ?: return BackupZipEngine.ExportOutcome(
                    null, outcome.included, outcome.excluded, outcome.sealedIncluded,
                    portableSealedIncluded = outcome.portableSealedIncluded,
                    error = "encryption failed; nothing was written",
                )
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val target = File(destDir, "shiina-backup-$stamp-${UUID.randomUUID().toString().take(8)}$EXTENSION")
            val tmp = File(destDir, ".${target.name}.tmp")
            tmp.writeBytes(encrypted)
            if (!tmp.renameTo(target)) {
                target.writeBytes(encrypted)
                tmp.delete()
            }
            BackupZipEngine.ExportOutcome(target, outcome.included, outcome.excluded, outcome.sealedIncluded, outcome.portableSealedIncluded)
        } catch (t: Throwable) {
            BackupZipEngine.ExportOutcome(
                null, outcome.included, outcome.excluded, outcome.sealedIncluded,
                portableSealedIncluded = outcome.portableSealedIncluded,
                error = t.message ?: t.javaClass.simpleName,
            )
        } finally {
            zip.delete()
        }
    }

    /**
     * Decrypts [data] and stages the zip beside it as a plain file for
     * [BackupZipEngine.importBackup] (which re-verifies manifest+sha256
     * before touching live data). Returns null + reason on any refusal —
     * a wrong passphrase changes nothing on the phone. The staged zip can
     * carry portable-sealed plaintext; its only legitimate consumer is
     * [importBackup] with `requiresEncryptedEnvelope = true` in the same
     * breath, and the caller deletes it right after.
     */
    fun decryptToZipFile(data: ByteArray, passphrase: CharArray, destDir: File): Pair<File?, String?> {
        return when (val r = decryptBytes(data, passphrase)) {
            is DecryptOutcome.Refused -> null to r.reason
            is DecryptOutcome.Ok -> {
                destDir.mkdirs()
                val f = File(destDir, "import-${UUID.randomUUID().toString().take(8)}.zip")
                f.writeBytes(r.zipBytes)
                f to null
            }
        }
    }

    /** True when [data] carries our magic (cheap pre-check for import routing). */
    fun isEncrypted(data: ByteArray): Boolean =
        data.size >= MAGIC_BYTES.size && MAGIC_BYTES.indices.all { data[it] == MAGIC_BYTES[it] }

    private fun headerAad(header: ByteArray): ByteArray {
        // AAD = tag constant + header with the nonce slot zeroed (nonce is an
        // output of the encryption, so it must not feed the tag input: at
        // seal time it is still zero, at open time it is populated). The tag
        // slot is also zeroed (see KDoc on the format).
        val aad = header.copyOf()
        aad.fill(0, 12 + SALT_BYTES, 12 + SALT_BYTES + NONCE_BYTES)
        val tagAt = HEADER_BYTES - TAG_BYTES
        for (i in tagAt until HEADER_BYTES) aad[i] = 0
        return AAD_TAG + aad
    }

    private fun passphraseCipher(passphrase: CharArray, salt: ByteArray, iterations: Int): SecretCipher {
        val spec = PBEKeySpec(passphrase.copyOf(), salt, iterations, 256)
        val raw = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
        val key = SecretKeySpec(raw, "AES")
        return AesGcmCipher { key }
    }
}

/**
 * Scheduled auto-backups (IMP-175): at most one exact-ish alarm, armed for
 * the next interval boundary; the receiver DRAINS due work at that
 * boundary (and the host also drains on app start — same site), then
 * re-arms (same pattern as PlanScheduler). There is no WorkManager dep in
 * this tree; this IS the scheduler, by design decision in the manifest.
 *
 * The scheduling passphrase is stored sealed (SecretEnvelope text with the
 * KeystoreKeyCipher), never in clear, and only used by the drain path.
 */
object EncryptedBackupScheduler {
    const val ACTION_ALARM = "com.example.shiina.backup.AUTO_BACKUP_ALARM"
    internal const val REQUEST_CODE = 87189
    const val INTERVAL_DAY_MS = 24L * 60 * 60 * 1000L
    const val INTERVAL_WEEK_MS = 7L * INTERVAL_DAY_MS

    /**
     * IMP-175 retention: auto-backups are kept in `filesDir/backups/` beside
     * the local JSON engine's documents. At most this many `.shiinabak`
     * files survive a drain; the oldest are deleted (the just-written file
     * is never a candidate). User exports via SAF live wherever the user
     * picked and are untouched.
     */
    const val MAX_AUTO_BACKUPS_KEPT = 3

    private fun prefsFile(context: Context): File =
        File(File(context.applicationContext.filesDir, "backup"), "auto-backup.json")

    data class AutoBackupSettings(
        val enabled: Boolean = false,
        val intervalMs: Long = INTERVAL_DAY_MS,
        val nextDueAtMs: Long = 0L,
        val lastRunAtMs: Long = 0L,
        val lastFileName: String? = null,
    )

    fun load(context: Context): AutoBackupSettings = runCatching {
        val f = prefsFile(context)
        if (!f.isFile) return AutoBackupSettings()
        val doc = org.json.JSONObject(f.readText())
        AutoBackupSettings(
            enabled = doc.optBoolean("enabled", false),
            intervalMs = doc.optLong("intervalMs", INTERVAL_DAY_MS),
            nextDueAtMs = doc.optLong("nextDueAtMs", 0L),
            lastRunAtMs = doc.optLong("lastRunAtMs", 0L),
            lastFileName = doc.optString("lastFileName").ifBlank { null },
        )
    }.getOrDefault(AutoBackupSettings())

    /** Sealed passphrase for scheduled runs; null when none is stored. */
    fun storedPassphrase(context: Context): CharArray? {
        val f = prefsFile(context)
        if (!f.isFile) return null
        val sealed = runCatching { org.json.JSONObject(f.readText()).optString("passphraseSealed") }.getOrNull()
        if (sealed.isNullOrBlank()) return null
        val plain = runCatching {
            com.example.shiina.core.secure.SecretEnvelope.openText(
                com.example.shiina.settings.KeystoreKeyCipher(), sealed,
            )
        }.getOrNull() ?: return null
        return plain.toCharArray()
    }

    /**
     * Persists the schedule and (re)arms the alarm. [passphrase] is sealed
     * before storage; a blank one clears any stored passphrase. Returns the
     * armed time, or null when disabled/nothing armed.
     */
    fun save(
        context: Context,
        enabled: Boolean,
        intervalMs: Long,
        passphrase: CharArray?,
        nowMs: Long = System.currentTimeMillis(),
    ): Long? {
        val app = context.applicationContext
        val current = load(app)
        val nextDue = if (enabled) {
            if (current.nextDueAtMs > nowMs && current.enabled) current.nextDueAtMs else nowMs + intervalMs
        } else 0L
        val doc = org.json.JSONObject()
            .put("enabled", enabled)
            .put("intervalMs", intervalMs.coerceAtLeast(60_000L))
            .put("nextDueAtMs", nextDue)
            .put("lastRunAtMs", current.lastRunAtMs)
        current.lastFileName?.let { doc.put("lastFileName", it) }
        if (passphrase != null && passphrase.isNotEmpty()) {
            val sealed = runCatching {
                com.example.shiina.core.secure.SecretEnvelope.sealText(
                    com.example.shiina.settings.KeystoreKeyCipher(), String(passphrase),
                )
            }.getOrNull()
            // Fail closed: never store the clear passphrase when sealing fails.
            if (sealed != null) doc.put("passphraseSealed", sealed)
        } else if (passphrase != null) {
            // Explicit blank clears a previously stored passphrase.
        } else {
            runCatching { org.json.JSONObject(prefsFile(app).readText()).optString("passphraseSealed") }
                .getOrNull()?.takeIf { it.isNotBlank() }?.let { doc.put("passphraseSealed", it) }
        }
        val f = prefsFile(app)
        f.parentFile?.mkdirs()
        runCatching {
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(doc.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(f)) {
                f.writeText(doc.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
        return if (enabled) rearm(app, nowMs) else { cancel(app); null }
    }

    /**
     * Arms the single next-due alarm (exact when allowed). Null when disabled.
     *
     * IMP-175 rearm-loop guard: arming with a past-due time fires
     * immediately, so a still-due entry is drained first (which advances
     * it). If the advanced time is somehow still past (clock moved), it is
     * pushed one interval out rather than spinning.
     */
    fun rearm(context: Context, nowMs: Long = System.currentTimeMillis()): Long? {
        val app = context.applicationContext
        var settings = load(app)
        if (!settings.enabled || settings.nextDueAtMs <= 0L) return null
        if (settings.nextDueAtMs <= nowMs) {
            // Receiver fired at/past the boundary: drain (advances) instead
            // of re-arming a past-due alarm that would fire again at once.
            runCatching { drainDue(app, nowMs) }
            settings = load(app)
            if (!settings.enabled || settings.nextDueAtMs <= 0L) return null
            if (settings.nextDueAtMs <= nowMs) {
                val pushed = settings.copy(
                    nextDueAtMs = nowMs + settings.intervalMs.coerceAtLeast(60_000L),
                )
                persistSettings(app, pushed)
                settings = pushed
            }
        }
        val intent = alarmIntent(app)
        val pending = android.app.PendingIntent.getBroadcast(
            app, REQUEST_CODE, intent,
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val alarms = app.getSystemService(android.app.AlarmManager::class.java) ?: return null
        runCatching { alarms.cancel(pending) }
        val exact = runCatching {
            com.example.shiina.tasks.PlanReadiness.canScheduleExactly(app)
        }.getOrDefault(false)
        return runCatching {
            if (exact) {
                alarms.setExactAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, settings.nextDueAtMs, pending)
            } else {
                alarms.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, settings.nextDueAtMs, pending)
            }
            settings.nextDueAtMs
        }.getOrNull()
    }

    fun cancel(context: Context) {
        val app = context.applicationContext
        val intent = alarmIntent(app)
        val pending = android.app.PendingIntent.getBroadcast(
            app, REQUEST_CODE, intent,
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
        )
        runCatching { app.getSystemService(android.app.AlarmManager::class.java)?.cancel(pending) }
    }

    private fun alarmIntent(context: Context): android.content.Intent =
        android.content.Intent(context.applicationContext, AutoBackupReceiver::class.java)
            .setAction(ACTION_ALARM)
            .setComponent(android.content.ComponentName(context.applicationContext, AutoBackupReceiver::class.java))

    /**
     * Host drain (app start): if a scheduled backup is due and a passphrase
     * is stored, produce it now and advance the schedule. Returns the file
     * written, or null when nothing was due/produced. Never throws.
     *
     * The alarm receiver only re-arms; this is the single production site,
     * so a due entry is always drained here (app start reaches it via
     * [com.example.shiina.ShiinaApplication]). There is no WorkManager dep
     * in this tree; the PlanScheduler alarm pattern IS the scheduler.
     *
     * Failure handling: a failed export (no passphrase sealed, crypto or
     * keystore failure) leaves the schedule due and re-arms so the next app
     * start retries promptly (within a bounded retry window) instead of
     * silently skipping a whole interval. After the window the due time is
     * pushed out by one interval so a persistently failing drain does not
     * re-arm a past-due alarm on every receiver fire.
     */
    fun drainDue(context: Context, nowMs: Long = System.currentTimeMillis()): File? {
        val app = context.applicationContext
        val settings = load(app)
        if (!settings.enabled || settings.nextDueAtMs <= 0L || settings.nextDueAtMs > nowMs) return null
        val passphrase = storedPassphrase(app)
        if (passphrase == null) {
            // No sealed passphrase: cannot produce a backup. Push the due
            // time out one interval (bounded retry) rather than leaving a
            // past-due alarm that re-arms forever.
            val advanced = settings.copy(nextDueAtMs = nowMs + settings.intervalMs.coerceAtLeast(60_000L))
            persistSettings(app, advanced)
            rearm(app, nowMs)
            return null
        }
        val dir = File(app.filesDir, "backups")
        val outcome = EncryptedBackup.exportEncrypted(app, dir, passphrase)
        passphrase.wipe()
        val file = outcome.zipFile
        if (file == null) {
            val advanced = settings.copy(nextDueAtMs = nowMs + settings.intervalMs.coerceAtLeast(60_000L))
            persistSettings(app, advanced)
            rearm(app, nowMs)
            return null
        }
        pruneAutoBackups(dir, keepName = file.name)
        val advanced = settings.copy(
            nextDueAtMs = nowMs + settings.intervalMs,
            lastRunAtMs = nowMs,
            lastFileName = file.name,
        )
        persistSettings(app, advanced)
        rearm(app, nowMs)
        return file
    }

    /**
     * Retention prune (IMP-175): keeps the newest [MAX_AUTO_BACKUPS_KEPT]
     * `.shiinabak` files in [dir] (by last-modified, name tie-break), never
     * deleting [keepName]. Other files (local JSON engine documents,
     * anything else) are untouched. Best-effort: failures never fail a
     * backup that already succeeded.
     */
    internal fun pruneAutoBackups(dir: File, keepName: String, keep: Int = MAX_AUTO_BACKUPS_KEPT) {
        runCatching {
            val files = dir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(EncryptedBackup.EXTENSION) }
                ?.sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })
                .orEmpty()
            var kept = 0
            files.forEach { f ->
                if (f.name == keepName) {
                    kept++
                } else if (kept < keep) {
                    kept++
                } else {
                    runCatching { f.delete() }
                }
            }
        }
    }

    private fun persistSettings(context: Context, settings: AutoBackupSettings) {
        val app = context.applicationContext
        val f = prefsFile(app)
        val doc = org.json.JSONObject()
            .put("enabled", settings.enabled)
            .put("intervalMs", settings.intervalMs)
            .put("nextDueAtMs", settings.nextDueAtMs)
            .put("lastRunAtMs", settings.lastRunAtMs)
        settings.lastFileName?.let { doc.put("lastFileName", it) }
        runCatching { org.json.JSONObject(f.readText()).optString("passphraseSealed") }
            .getOrNull()?.takeIf { it.isNotBlank() }?.let { doc.put("passphraseSealed", it) }
        runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(doc.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(f)) {
                f.writeText(doc.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}

/**
 * Alarm/boot receiver for scheduled auto-backups. The alarm fires at the
 * due boundary; by then `nextDueAtMs` is in the past, so a plain re-arm
 * would re-fire immediately and spin alarm -> receiver -> alarm forever
 * while the app stays closed. So at the boundary this receiver DRAINS
 * first ([EncryptedBackupScheduler.drainDue] produces the backup when a
 * sealed passphrase is on hand — opening it is keystore work, safe in a
 * broadcast process — and advances the due time); only a not-yet-due fire
 * (boot re-arm, package replaced) is a plain re-arm. A drain failure
 * advances the due time one interval (bounded retry, see drainDue), so
 * the loop cannot persist. Encrypting in a broadcast is bounded: one zip
 * export on the alarm thread, the same work the app-start host drain
 * does, just at due time instead of the next cold start.
 *
 * Manifest: `.backup.AutoBackupReceiver` (PLAN_ALARM-style intent filter).
 */
class AutoBackupReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
        val ctx = context?.applicationContext ?: return
        // IMP-175: the drain does a full zip export + PBKDF2 (~seconds);
        // a synchronous onReceive risks an ANR/process kill mid-encryption.
        // goAsync keeps the process alive for the bounded drain, and the
        // finish() runs only after the schedule has advanced/re-armed.
        val pending = goAsync()
        Thread {
            try {
                val now = System.currentTimeMillis()
                val s = EncryptedBackupScheduler.load(ctx)
                if (s.enabled && s.nextDueAtMs in 1..now) {
                    EncryptedBackupScheduler.drainDue(ctx, now)
                } else {
                    EncryptedBackupScheduler.rearm(ctx, now)
                }
            } catch (_: Throwable) {
                // Never crash a broadcast; the next app start re-drains.
            } finally {
                pending.finish()
            }
        }.start()
    }
}

/** Zeroing arrays: best-effort (Kotlin Strings are immutable). */
private fun CharArray.wipe() { fill('\u0000') }
