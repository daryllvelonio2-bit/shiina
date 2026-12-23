package com.example.shiina.cap.phone.shell

import com.example.shiina.diagnostics.DiagLog

import android.app.AppOpsManager
import android.content.ClipData
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.PersistableBundle
import android.os.Process
import android.util.Log
import com.example.shiina.cap.phone.shell.ShellService.Companion.CLIP_FAILED
import com.example.shiina.cap.phone.shell.ShellService.Companion.CLIP_LABEL
import com.example.shiina.cap.phone.shell.ShellService.Companion.CLIP_SET
import com.example.shiina.cap.phone.shell.ShellService.Companion.CLIP_UNREADABLE
import com.example.shiina.cap.phone.shell.ShellService.Companion.TAG
import com.example.shiina.cap.phone.shell.ShellService.Companion.OPSTR_READ_CLIPBOARD
import com.example.shiina.cap.phone.shell.ShellService.Companion.READ_CLIPBOARD_IN_BACKGROUND
import com.example.shiina.cap.phone.shell.ShellService.Companion.EXTRA_IS_SENSITIVE
import com.example.shiina.cap.phone.shell.ShellService.Companion.EXTRA_SUPPRESS_CLIPBOARD_OVERLAY

// Helper service: clipboard read/write protection and device-file policy
/** Implementation of [ShellService.setClipText]. */
internal fun ShellService.putClipText(text: String): Int = synchronized(clipLock) {
    try {
        // When the last restore never finished because the clipboard was unreadable, retry the restore first; if still unreadable, never overwrite what may now be the user's new content.
        if (clipSaved && !restoreSavedClip()) return CLIP_UNREADABLE
        if (!clipSaved) {
            if (!canReadClipboard()) return CLIP_UNREADABLE
            val prior = clipboard.primaryClip
            // Reading empty is not necessarily empty: the system may have silently blocked the read, while presence and description still report content
            when (ShellClip.read(prior != null, clipboard.hasPrimaryClip(), clipboard.primaryClipDescription != null)) {
                ShellClip.Read.Unreadable -> {
                    Log.i(TAG, "setClipText: clip present but unreadable, not replacing")
                    return CLIP_UNREADABLE
                }
                ShellClip.Read.Empty -> Log.i(TAG, "setClipText: user clipboard was empty")
                ShellClip.Read.Has -> Log.i(TAG, "setClipText: user clipboard saved")
            }
            savedClip = prior
            clipSaved = true
        }
        val clip = ClipData.newPlainText(CLIP_LABEL, text)
        suppressOverlay(clip)
        markSensitive(clip)
        clipboard.setPrimaryClip(clip)
        ourText = text
        // Android can silently decline the write. Never paste a clipboard we didn't set.
        if (nowState(text) == ShellClip.Now.Ours) CLIP_SET else CLIP_FAILED
    } catch (t: Throwable) {
        DiagLog.warn(TAG, "setClipText failed", t)
        CLIP_FAILED
    }
}

/** Implementation of [ShellService.restoreClip]: clear the saved copy only after a completed restore ([applyRestore] true); otherwise retry next time. */
internal fun ShellService.restoreSavedClip(): Boolean = synchronized(clipLock) {
    if (!clipSaved) return true
    val prior = savedClip
    val finished = applyRestore("restoreClip", ourText, prior?.let { { it } })
    if (finished) {
        savedClip = null
        clipSaved = false
        ourText = null
    }
    finished
}

/** Implementation of [ShellService.savedClipText]: the saved text; null when nothing awaits restore, empty string when it was originally empty or no text could be read. */
internal fun ShellService.savedClipTextNow(): String? = synchronized(clipLock) {
    if (!clipSaved) return null
    runCatching { savedClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString() }.getOrNull().orEmpty()
}

/** Implementation of [ShellService.restoreClipText]: restore to the caller's recorded [original] (empty string means originally empty). */
internal fun ShellService.restoreClipTextTo(original: String, ours: String): Boolean = synchronized(clipLock) {
    applyRestore("restoreClipText", ours, original.takeIf { it.isNotEmpty() }?.let { { ClipData.newPlainText("", it) } })
}

/**
 * Restore the clipboard once: decide put-back / clear / leave-alone from whether it is still Shiina's [ours] now and whether it originally had content ([ShellClip.restore]; [putBack] null means originally empty).
 * Writes may also be silently refused: read again afterwards; still Shiina's, or unreadable now, counts as unfinished and the caller retries next time;
 * if the user already copied something else, keep the user's new content and count it done. [what] is for logging only. The caller holds clipLock.
 */
internal fun ShellService.applyRestore(what: String, ours: String?, putBack: (() -> ClipData)?): Boolean = runCatching {
    val now = nowState(ours)
    val action = ShellClip.restore(putBack == null, now)
    Log.i(TAG, "$what: now=$now action=$action")
    when (action) {
        ShellClip.Restore.PutBack -> clipboard.setPrimaryClip(suppressOverlay(putBack!!()))
        ShellClip.Restore.Clear -> clipboard.clearPrimaryClip()
        ShellClip.Restore.Leave -> Unit
    }
    val after = nowState(ours)
    after != ShellClip.Now.Ours && after != ShellClip.Now.Unreadable
}.onFailure { DiagLog.warn(TAG, "$what failed", it) }.getOrDefault(false)

/** Whether the clipboard is currently Shiina's [ours]; unreadable (has content that cannot be fetched) never counts as empty. */
internal fun ShellService.nowState(ours: String?): ShellClip.Now {
    val now = clipboard.primaryClip
    return when (ShellClip.read(now != null, clipboard.hasPrimaryClip(), clipboard.primaryClipDescription != null)) {
        ShellClip.Read.Empty -> ShellClip.Now.Empty
        ShellClip.Read.Unreadable -> ShellClip.Now.Unreadable
        ShellClip.Read.Has -> {
            val ourClip = now!!.description.label == CLIP_LABEL && now.itemCount == 1 && ours != null &&
                now.getItemAt(0).text?.toString() == ours
            if (ourClip) ShellClip.Now.Ours else ShellClip.Now.Other
        }
    }
}

/** Readable only when shell holds background clipboard-read permission and that appop was not turned off. */
internal fun ShellService.canReadClipboard(): Boolean = runCatching {
    val granted = context.checkPermission(READ_CLIPBOARD_IN_BACKGROUND, Process.myPid(), Process.myUid()) ==
        PackageManager.PERMISSION_GRANTED
    val ops = context.getSystemService(AppOpsManager::class.java)
    granted && ops.unsafeCheckOpNoThrow(OPSTR_READ_CLIPBOARD, Process.myUid(), ShellContext.SHELL_PACKAGE) ==
        AppOpsManager.MODE_ALLOWED
}.getOrDefault(false)

internal fun ShellService.suppressOverlay(clip: ClipData): ClipData {
    val extras = clip.description.extras?.let { PersistableBundle(it) } ?: PersistableBundle()
    extras.putBoolean(EXTRA_SUPPRESS_CLIPBOARD_OVERLAY, true)
    clip.description.extras = extras
    return clip
}

/**
 * Mark Shiina-pasted content (possibly addresses, phone numbers, and the like) sensitive: system and IME clipboard previews and history never show the original text.
 * Only Shiina's own insertions are marked; restoring the user's clipboard leaves it exactly as it was.
 */
internal fun ShellService.markSensitive(clip: ClipData): ClipData {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return clip
    val extras = clip.description.extras?.let { PersistableBundle(it) } ?: PersistableBundle()
    extras.putBoolean(EXTRA_IS_SENSITIVE, true)
    clip.description.extras = extras
    return clip
}

internal inline fun ShellService.deviceFileCall(block: (DeviceFilePolicy) -> Bundle): Bundle = asCallAudioShell {
    val snapshot = filePolicy ?: return@asCallAudioShell Bundle().apply { putString("status", "policy_unsynced") }
    val response = block(snapshot.policy)
    synchronized(filePolicyLock) {
        if (filePolicy !== snapshot) {
            response.getParcelable<ParcelFileDescriptor>("fd")?.close()
            Bundle().apply { putString("status", "policy_changed") }
        } else {
            response.getParcelable<ParcelFileDescriptor>("fd")?.let { returnedCallPipes.set(listOf(it)) }
            response
        }
    }
}
