package com.example.shiina.backup

import com.example.shiina.diagnostics.DiagLog

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.shiina.core.workspace.AtomicFiles
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * P220 restore gate (record-only — this file applies NOTHING).
 *
 * State machine, all under `filesDir/backup/`:
 * ```
 * restore-pending.json   written by BackupZipEngine.importBackup on success
 *                        {pending:true, markedAtMs, sourceZip, bootRecordedAtMs?}
 * restore-boot-log.txt   append-only lines from BootRestoreReceiver
 * ```
 * [needsRestore] is true while the pending flag exists and says
 * `pending:true`. The HOST decides what "needs restore" means next (e.g.
 * show a banner, re-login providers whose keys were sealed to the old
 * keystore, prompt re-entry). Nothing here auto-applies, deletes, or
 * overwrites user data — the import already swapped files before marking
 * pending; this gate only records that a restore happened and that a boot
 * has seen it.
 *
 * Clearing: [clearPending] deletes the flag. Call it only after the host
 * has finished whatever follow-up the pending state was signalling
 * (provider re-entry, user acknowledgement, …). BootRestoreReceiver never
 * clears it.
 */
object RestoreGate {

    const val DIR = "backup"
    const val PENDING_FILE = "restore-pending.json"
    const val BOOT_LOG_FILE = "restore-boot-log.txt"
    private const val TAG = "ShiinaRestoreGate"

    fun backupDir(context: Context): File =
        File(context.applicationContext.filesDir, DIR).apply { mkdirs() }

    fun pendingFile(context: Context): File = File(backupDir(context), PENDING_FILE)
    fun bootLogFile(context: Context): File = File(backupDir(context), BOOT_LOG_FILE)

    /** True when a restore was imported and the host has not yet cleared the flag. */
    fun needsRestore(context: Context): Boolean {
        val f = pendingFile(context)
        if (!f.isFile) return false
        return runCatching {
            JSONObject(f.readText(Charsets.UTF_8)).optBoolean("pending", false)
        }.getOrDefault(false)
    }

    /** The pending document, or null. Read-only; never throws. */
    fun pendingState(context: Context): JSONObject? {
        val f = pendingFile(context)
        if (!f.isFile) return null
        return runCatching { JSONObject(f.readText(Charsets.UTF_8)) }.getOrNull()
    }

    /**
     * Marks a completed import as pending (called by BackupZipEngine after
     * at least one file swapped OK). Atomic write; a failure here is logged
     * and swallowed — the restore itself already succeeded and must not be
     * reported as failed because the flag write failed.
     */
    fun markRestorePending(context: Context, sourceZip: String?) {
        runCatching {
            val doc = JSONObject()
                .put("pending", true)
                .put("markedAtMs", System.currentTimeMillis())
                .put("sourceZip", sourceZip ?: "")
            AtomicFiles.write(pendingFile(context), doc.toString(), durable = true)
        }.onFailure { e -> DiagLog.warn(TAG, "markRestorePending failed: ${e.message}") }
    }

    /**
     * Records that a boot broadcast was observed while pending: stamps
     * `bootRecordedAtMs` into the flag (preserving the rest) and appends one
     * line to the boot log. Record-only: no data is applied, moved, or
     * deleted, and `pending` stays true until the host calls [clearPending].
     *
     * IMP-126: a boot (or a normal launch, which also calls this) that sees
     * NO pending restore writes nothing at all — no flag is fabricated and
     * the boot log stays clean. Previously every launch appended a line.
     */
    fun recordBootSeen(context: Context, action: String?) {
        if (!needsRestore(context)) return
        val now = System.currentTimeMillis()
        runCatching {
            val f = pendingFile(context)
            if (f.isFile) {
                val doc = runCatching { JSONObject(f.readText(Charsets.UTF_8)) }
                    .getOrElse { JSONObject() }
                doc.put("pending", true)
                    .put("bootRecordedAtMs", now)
                    .put("bootAction", action ?: "")
                AtomicFiles.write(f, doc.toString(), durable = true)
            }
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(now))
            bootLogFile(context).appendText("[$stamp] boot-seen action=$action needsRestore=true\n")
        }.onFailure { e -> DiagLog.warn(TAG, "recordBootSeen failed: ${e.message}") }
        Log.i(TAG, "boot-seen action=$action pending=${pendingFile(context).exists()}")
    }

    /** Host-only: clears the pending flag after follow-up is done. True when a flag file was removed. */
    fun clearPending(context: Context): Boolean {
        val f = pendingFile(context)
        return if (f.isFile) f.delete() else false
    }
}

/**
 * P220 boot receiver: on BOOT_COMPLETED / MY_PACKAGE_REPLACED it only
 * RECORDS that a boot saw a pending restore ([RestoreGate.recordBootSeen])
 * and logs. It never auto-applies anything — applying data at boot would be
 * exactly the silent-overwrite hazard P219's confirm gate exists to prevent.
 *
 * Manifest (HOST adds — not edited by this wave; app also needs
 * `android.permission.RECEIVE_BOOT_COMPLETED`, which PlanBootReceiver's
 * contract already requires):
 * ```xml
 * <receiver android:name=".backup.BootRestoreReceiver" android:exported="true">
 *   <intent-filter>
 *     <action android:name="android.intent.action.BOOT_COMPLETED"/>
 *     <action android:name="android.intent.action.MY_PACKAGE_REPLACED"/>
 *   </intent-filter>
 * </receiver>
 * ```
 * Boot broadcasts are protected system broadcasts; `exported="true"` is
 * required for them to be delivered (same as PlanBootReceiver).
 */
class BootRestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context?.applicationContext ?: return
        val action = intent?.action
        if (action != null && action !in BOOT_ACTIONS) return
        runCatching { RestoreGate.recordBootSeen(ctx, action) }
    }

    companion object {
        val BOOT_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
        )
    }
}
