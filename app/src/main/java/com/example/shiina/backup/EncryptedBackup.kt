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
 * or entry allowlist is invented. The passphrase never leaves this file —
 * export mints a fresh salt per backup; the scheduler only stores the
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
        val outcome = BackupZipEngine.exportBackup(app, destDir)
        val zip = outcome.zipFile ?: return outcome
        return try {
            val encrypted = encryptBytes(zip.readBytes(), passphrase)
                ?: return BackupZipEngine.ExportOutcome(
                    null, outcome.included, outcome.excluded, outcome.sealedIncluded,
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
            BackupZipEngine.ExportOutcome(target, outcome.included, outcome.excluded, outcome.sealedIncluded)
        } catch (t: Throwable) {
            BackupZipEngine.ExportOutcome(
                null, outcome.included, outcome.excluded, outcome.sealedIncluded,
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
     * a wrong passphrase changes nothing on the phone.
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
 * the next interval boundary; the receiver only records due work and
 * re-arms (same pattern as PlanScheduler), and the host drains due entries
 * via [EncryptedBackupScheduler.drainDue] on app start — the receiver never
 * encrypts in the background (no passphrase at hand in a broadcast, and a
 * backup that needs disk + the full zip engine belongs to a real process).
 *
 * The scheduling passphrase is stored sealed (SecretEnvelope text with the
 * KeystoreKeyCipher), never in clear, and only used by the drain path.
 */
object EncryptedBackupScheduler {
    const val ACTION_ALARM = "com.example.shiina.backup.AUTO_BACKUP_ALARM"
    internal const val REQUEST_CODE = 87189
    const val INTERVAL_DAY_MS = 24L * 60 * 60 * 1000L
    const val INTERVAL_WEEK_MS = 7L * INTERVAL_DAY_MS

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

    /** Arms the single next-due alarm (exact when allowed). Null when disabled. */
    fun rearm(context: Context, nowMs: Long = System.currentTimeMillis()): Long? {
        val app = context.applicationContext
        val settings = load(app)
        if (!settings.enabled || settings.nextDueAtMs <= 0L) return null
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
     */
    fun drainDue(context: Context, nowMs: Long = System.currentTimeMillis()): File? {
        val app = context.applicationContext
        val settings = load(app)
        if (!settings.enabled || settings.nextDueAtMs <= 0L || settings.nextDueAtMs > nowMs) return null
        val passphrase = storedPassphrase(app) ?: return null
        val dir = File(app.filesDir, "backups")
        val outcome = EncryptedBackup.exportEncrypted(app, dir, passphrase)
        passphrase.wipe()
        val file = outcome.zipFile ?: return null
        val advanced = settings.copy(
            nextDueAtMs = nowMs + settings.intervalMs,
            lastRunAtMs = nowMs,
            lastFileName = file.name,
        )
        persistSettings(app, advanced)
        rearm(app, nowMs)
        return file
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
 * Alarm/boot receiver for scheduled auto-backups: records nothing and
 * encrypts nothing itself — it re-arms so a missed alarm still lands on the
 * next app start, where [EncryptedBackupScheduler.drainDue] does the work
 * with a real process and the sealed passphrase.
 *
 * Manifest: `.backup.AutoBackupReceiver` (PLAN_ALARM-style intent filter).
 */
class AutoBackupReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
        val ctx = context?.applicationContext ?: return
        runCatching { EncryptedBackupScheduler.rearm(ctx) }
    }
}

/** Zeroing arrays: best-effort (Kotlin Strings are immutable). */
private fun CharArray.wipe() { fill('\u0000') }
