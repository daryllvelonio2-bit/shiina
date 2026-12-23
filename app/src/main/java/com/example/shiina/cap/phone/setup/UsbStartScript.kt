package com.example.shiina.cap.phone.setup

import com.example.shiina.diagnostics.DiagLog

import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import com.example.shiina.cap.phone.shell.HelperHub
import com.example.shiina.core.device.shell.HelperHandoff
import com.example.shiina.core.workspace.AtomicFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * The 'start from a computer' script: the computer runs `adb shell sh <external files dir>/usb-start.sh` over USB debugging, starting the same helper as wireless debugging,
 * and handover goes through the same [HelperHub.offer] (checking shell identity, password, and signature alike).
 * With no helper, write a script carrying a one-time password; while the helper is connected, replace it with password-free instructions so no usable password stays on disk.
 * The app writes the external files dir itself without permission, and shell can read it; other apps cannot.
 */
class UsbStartScript(context: Context, private val hub: HelperHub) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started = false

    /** Where the script lives on the phone; null when external storage is temporarily unavailable. */
    private fun file(): File? = app.getExternalFilesDir(null)?.let { File(it, HelperHandoff.USB_SCRIPT) }

    /** The command to run on the computer (what the guide page shows and copies). */
    fun command(): String =
        HelperHandoff.usbCommand(file()?.absolutePath ?: "/storage/emulated/0/Android/data/${app.packageName}/files/${HelperHandoff.USB_SCRIPT}")

    /** Called at app start: rewrite the script following whether the helper is present and whether the password was voided (unpairing). */
    @Synchronized
    fun start() {
        if (started) return
        started = true
        scope.launch { HelperHandoff.usbScriptWrites(hub.shell, hub.nonceResets).collect { write(connected = it) } }
    }

    /** Called when someone needs the helper but there is none, as the guide page opens: write it again (reuse the password while still fresh; see [HelperHub.usbNonce]). */
    fun refresh() {
        scope.launch { write(connected = hub.shell.value != null) }
    }

    @Synchronized
    private fun write(connected: Boolean) {
        val f = file() ?: return
        val text = runCatching {
            HelperHandoff.usbFile(
                connected, app.applicationInfo.sourceDir, app.packageName, Process.myUid(), { ownCertPin(app) }, hub::usbNonce, f.absolutePath,
            )
        }.getOrElse {
            DiagLog.warn(TAG, "cannot build ${f.name}", it)
            return
        }
        // Write a temporary file first, then rename: a computer reading meanwhile never sees half a script
        runCatching {
            check(AtomicFiles.write(f, text, durable = false, move = AtomicFiles.Move.Rename, fallback = AtomicFiles.Fallback.DeleteAndRetry)) { "rename failed" }
        }.onFailure { DiagLog.warn(TAG, "cannot write ${f.name}", it) }
    }

    private companion object {
        const val TAG = "ShiinaUsbStart"
    }
}

/** Fingerprint of Shiina's signing certificate: the helper checks Shiina against it before every handover (shared by both start methods), taken from this app's own install info. */
internal fun ownCertPin(context: Context): String {
    val signers = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        .signingInfo?.apkContentsSigners?.map { it.toByteArray() }
    return HelperHandoff.certPin(signers) ?: error("cannot read own signing certificate")
}
