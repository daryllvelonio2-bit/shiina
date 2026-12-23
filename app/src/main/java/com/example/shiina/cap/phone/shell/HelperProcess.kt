package com.example.shiina.cap.phone.shell

import com.example.shiina.diagnostics.DiagLog

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.content.AttributionSource
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.util.Log
import com.example.shiina.core.device.shell.HelperHandoff
import com.example.shiina.core.device.shell.HelperRestorePolicy
import com.example.shiina.core.device.shell.PermissionCommands
import com.example.shiina.core.device.shell.RestoreCommands
import com.example.shiina.core.device.shell.RestoreWish
import java.io.File
import java.lang.reflect.Proxy
import kotlin.system.exitProcess

/**
 * Entry point of the built-in helper process. Shiina starts it as the shell user over on-device wireless debugging (adbd's exec: service):
 * `CLASSPATH=<base.apk> app_process /system/bin --nice-name=<package>:helper com.example.shiina.shell.HelperMain <package> <Shiina's uid> <signature fingerprint>`,
 * with the one-time password read as one line from standard input (see [HelperHandoff.command]). A computer running the 'start from a computer' script over USB debugging starts the same thing, with the same command and arguments
 * (see [HelperHandoff.usbScript]); on a rooted phone, `su 2000 -c` as the shell user also starts it (see [HelperHandoff.rootCommand]).
 *
 * All privileged logic lives in [ShellService]; this class only hands its Binder to Shiina, and does not exit when the Shiina process ends:
 * it undoes Shiina's changes and waits to hand over again when Shiina returns. If Shiina has not come back a while after dying and its last stated wish ([RestoreWish]) is to be brought back,
 * write its accessibility service back into the system list, then bring its process up through the handover provider (see [HelperRestorePolicy]).
 */
object HelperProcess {
    private const val TAG = "ShiinaHelper"

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.size < 3) {
            DiagLog.error(TAG, "usage: HelperMain <package> <uid> <cert-sha256> (nonce on stdin)")
            exitProcess(2)
        }
        val packageName = args[0]
        val appUid = args[1].toIntOrNull() ?: exitProcess(2)
        val certPin = args[2]
        // Close after reading: standard input exists only to pass the password
        val launchNonce = runCatching { System.`in`.bufferedReader().readLine()?.trim() }.getOrNull()
        runCatching { System.`in`.close() }
        if (launchNonce.isNullOrEmpty()) {
            DiagLog.error(TAG, "no nonce on stdin")
            exitProcess(2)
        }
        if (HelperHandoff.mustDropRoot(Process.myUid())) relaunchAsShell(packageName, appUid, certPin, launchNonce)
        // ShellContext building its own ActivityThread needs a main-thread Looper
        Looper.prepareMainLooper()
        val service = ShellService(allowedUid = appUid)
        // Apps killed while muted last time, with no chance to restore: give their sound back first
        service.recoverMuted()
        val helper = Helper(service, packageName, appUid, certPin)
        helper.start(launchNonce)
        Looper.loop()
    }

    /**
     * A helper started as root (uid 0): brought up by wireless debugging while adbd itself is root (adb root, or a ROM with root debugging on),
     * and forwarded by the UserService in Shizuku root mode (see [ShellService.startShellHelper]). Shiina only accepts helpers handed over by shell.
     * A Binder is judged by the identity the process held when it opened /dev/binder, so changing uid inside this process does not count: first drop to shell, then start a fresh helper as shell and give it the password.
     */
    private fun relaunchAsShell(packageName: String, appUid: Int, certPin: String, nonce: String): Nothing {
        try {
            android.system.Os.setgid(HelperHandoff.SHELL_UID)
            android.system.Os.setuid(HelperHandoff.SHELL_UID)
            val child = ProcessBuilder(HelperHandoff.helperArgs(packageName, appUid, certPin))
                .redirectOutput(File("/dev/null")).redirectError(File("/dev/null"))
                .start()
            child.outputStream.use { it.write(HelperHandoff.stdinLine(nonce)) }
        } catch (t: Throwable) {
            DiagLog.error(TAG, "could not relaunch the helper as shell", t)
            exitProcess(1)
        }
        exitProcess(0)
    }

    private class Helper(
        private val service: ShellService,
        private val packageName: String,
        private val appUid: Int,
        private val certPin: String,
    ) {
        private val context: Context = ShellContext.create()
        private val authority = HelperHandoff.authority(packageName)
        private val userId = appUid / PER_USER_RANGE
        /** Handover and Shiina-death handling all queue on this one thread: never interleaved, and never blocking the main thread. */
        private val worker = Handler(HandlerThread("helper-handoff").apply { start() }.looper)
        /** Password for the next handover (issued when Shiina last accepted one). */
        private var nonce: String? = null
        /** The token the Shiina process handed us; null means Shiina is not present now. */
        private var appToken: IBinder? = null
        private var retrying = false
        /** Shiina's last stated wish; a just-started helper does nothing. */
        private var wish = RestoreWish.NONE
        private val restorePolicy = HelperRestorePolicy()
        /** Incremented on every Shiina death: if Shiina returns and dies again during the wait, the earlier wait is void. */
        private var deaths = 0

        init {
            service.onRestoreWish = { flags ->
                worker.post {
                    val next = RestoreWish.fromFlags(flags)
                    if (next != wish) Log.i(TAG, "restore wish: $next")
                    wish = next
                }
            }
        }

        fun start(launchNonce: String) = worker.post {
            when (deliver(launchNonce)) {
                Outcome.Accepted -> {
                    // Shiina accepted this one: helper instances started earlier (or left over) should now go away
                    killOtherInstances()
                    watchUid()
                }
                Outcome.Rejected -> exitProcess(0)
                Outcome.Failed -> exitProcess(1)
            }
        }

        private enum class Outcome { Accepted, Rejected, Failed }

        /**
         * The attach call on the [holder]'s provider binder, naming the shell package as
         * the caller (see the call site). The holder fields differ per API level
         * (`provider` before Android 12, `mProvider` after), as does the call signature.
         */
        private fun callHandoff(holder: Any, authority: String, extras: Bundle): Bundle? {
            val provider = runCatching {
                val field = runCatching { holder.javaClass.getField("provider") }
                    .getOrElse { holder.javaClass.getField("mProvider") }
                field.get(holder)
            }.getOrNull() ?: return null
            val iface = Class.forName("android.content.IContentProvider")
            val firstParam = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                "android.content.AttributionSource"
            } else {
                "java.lang.String"
            }
            val method = iface.methods.firstOrNull {
                it.name == "call" && it.parameterTypes.size == 5 && it.parameterTypes[0].name == firstParam
            } ?: return null
            val args: Array<Any?> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val attribution = AttributionSource.Builder(Process.myUid())
                    .setPackageName(ShellContext.SHELL_PACKAGE).build()
                arrayOf(attribution, authority, HelperHandoff.METHOD_ATTACH, null, extras)
            } else {
                arrayOf(ShellContext.SHELL_PACKAGE, authority, HelperHandoff.METHOD_ATTACH, null, extras)
            }
            return method.invoke(provider, *args) as? Bundle
        }

        /** Get Shiina's provider through ActivityManager (as `content call` does) and hand over the Binder with the self-reported uid/pid. */
        @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
        private fun deliver(n: String?): Outcome {
            if (n == null) return Outcome.Rejected
            // The package name and uid may be taken over by a reinstalled other app: on a signature mismatch, do not hand over the Binder; undo changes and exit
            if (!signedAsPinned()) {
                DiagLog.error(TAG, "$packageName is missing or not signed with the pinned certificate; exiting")
                runCatching { service.releaseAll() }
                exitProcess(0)
            }
            val am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)!!
            val token = Binder()
            val holder = try {
                am.javaClass.getMethod(
                    "getContentProviderExternal", String::class.java, Int::class.javaPrimitiveType,
                    IBinder::class.java, String::class.java,
                ).invoke(am, authority, userId, token, TAG)
            } catch (t: Throwable) {
                DiagLog.warn(TAG, "getContentProviderExternal failed", t)
                return Outcome.Failed
            } ?: return Outcome.Failed
            try {
                // An authority name belongs to only one package; still verify, and never hand the Binder to an app other than Shiina
                val info = holder.javaClass.getField("info").get(holder) as? ProviderInfo
                if (info == null || info.packageName != packageName || info.applicationInfo?.uid != appUid) {
                    DiagLog.error(TAG, "provider $authority does not belong to $packageName/$appUid")
                    return Outcome.Rejected
                }
                val extras = Bundle().apply {
                    putString(HelperHandoff.KEY_NONCE, n)
                    putBinder(HelperHandoff.KEY_BINDER, service)
                    putInt(HelperHandoff.KEY_UID, Process.myUid())
                    putInt(HelperHandoff.KEY_PID, Process.myPid())
                    putString(HelperHandoff.KEY_APK, System.getProperty("java.class.path"))
                    restorePolicy.report(System.currentTimeMillis()).takeUnless { it.empty }?.let { r ->
                        putLong(HelperHandoff.KEY_RESTORED_AT, r.lastRestoredAtMs)
                        putInt(HelperHandoff.KEY_RESTORES, r.recent)
                        putLong(HelperHandoff.KEY_GAVE_UP_AT, r.gaveUpAtMs)
                    }
                }
                // Hand over on the provider binder fetched above, naming this process as
                // com.android.shell explicitly. Going through the ContentResolver instead
                // makes ActivityManager re-check the calling package, which on ROMs whose
                // app_process thread stays bound as "android" rejects the shell caller
                // outright ("calling package android does not match caller's uid 2000")
                // before the provider ever sees the call. The transport's call signature
                // differs per API level (a calling-package argument on older systems, an
                // AttributionSource from Android 12); the resolver call remains the fallback.
                val result = try {
                    callHandoff(holder, authority, extras)
                } catch (t: Throwable) {
                    DiagLog.warn(TAG, "direct handoff call failed, using the resolver", t)
                    context.contentResolver.call(authority, HelperHandoff.METHOD_ATTACH, null, extras)
                }
                if (result?.getBoolean(HelperHandoff.KEY_ACCEPTED) != true) {
                    DiagLog.warn(TAG, "handoff rejected: ${result?.getString(HelperHandoff.KEY_REASON)}")
                    return Outcome.Rejected
                }
                val appBinder = result.getBinder(HelperHandoff.KEY_TOKEN) ?: return Outcome.Rejected
                nonce = result.getString(HelperHandoff.KEY_NEXT)
                appToken = appBinder
                try {
                    appBinder.linkToDeath({ worker.post { onAppDied(appBinder) } }, 0)
                } catch (t: Throwable) {
                    worker.post { onAppDied(appBinder) }
                }
                Log.i(TAG, "handed off to $packageName")
                return Outcome.Accepted
            } catch (t: Throwable) {
                DiagLog.warn(TAG, "handoff failed", t)
                return Outcome.Failed
            } finally {
                runCatching {
                    am.javaClass.getMethod(
                        "removeContentProviderExternalAsUser", String::class.java, IBinder::class.java, Int::class.javaPrimitiveType,
                    ).invoke(am, authority, token, userId)
                }
            }
        }

        /** The Shiina process is gone: undo its displays, mutes, and clipboard changes (as at service end), while the helper itself stays. */
        private fun onAppDied(token: IBinder) {
            if (appToken !== token) return
            appToken = null
            runCatching { service.releaseAll() }.onFailure { DiagLog.warn(TAG, "cleanup failed", it) }
            if (!installed()) {
                Log.i(TAG, "$packageName is gone; exiting")
                exitProcess(0)
            }
            Log.i(TAG, "$packageName died; waiting for it to come back")
            val death = ++deaths
            worker.postDelayed({ if (death == deaths) maybeRestore() }, HelperRestorePolicy.GRACE_MS)
        }

        /**
         * Shiina died a while ago and has not returned: decide from its last stated wish whether to bring it back. If so, first write back its accessibility service (the system removes it on force-stop),
         * then hand over again: fetching Shiina's provider makes the system start its process (providers are exempt from background-start limits and show no UI),
         * Application is created as usual and the capsule and other services come up with it. Shell can obtain any app's provider (the same route the `content` command uses).
         */
        private fun maybeRestore() {
            val now = System.currentTimeMillis()
            when (val d = restorePolicy.decide(wish, appBack = appToken != null || retrying, now, forceStopped = forceStopped())) {
                HelperRestorePolicy.Decision.Restore -> Unit
                HelperRestorePolicy.Decision.AppBack -> return
                else -> {
                    Log.i(TAG, "not restoring $packageName: $d")
                    return
                }
            }
            Log.i(TAG, "restoring $packageName (${restorePolicy.report(now).recent} in the last window)")
            if (wish.accessibility) restoreAccessibility()
            retrying = true
            redeliver(0)
        }

        /** A force-stop leaves a system stopped flag; on read failure do not guess, and keep the existing abnormal-recovery path. */
        private fun forceStopped(): Boolean = runCatching {
            val info = context.packageManager.getApplicationInfo(packageName, 0)
            info.flags and android.content.pm.ApplicationInfo.FLAG_STOPPED != 0
        }.getOrElse { t ->
            DiagLog.warn(TAG, "cannot read stopped state of $packageName", t)
            false
        }

        /** Append Shiina's accessibility service back to the system list and turn the master switch on; other services are untouched. Failure is only logged, and Shiina is still brought back (it repairs itself once up). */
        private fun restoreAccessibility() {
            val me = PermissionCommands.accessibilityService(packageName)
            val current = service.runCommand(PermissionCommands.READ_ACCESSIBILITY).getString("output")
            for (cmd in RestoreCommands.accessibility(current, me)) {
                val r = service.runCommand(cmd)
                if (r.getInt("exitCode", -1) != 0) {
                    DiagLog.warn(TAG, "restore accessibility: '$cmd' failed: ${r.getString("output")?.trim()}")
                    return
                }
            }
            Log.i(TAG, "accessibility service of $packageName written back")
        }

        @SuppressLint("DiscouragedPrivateApi")
        private fun installed(): Boolean = runCatching {
            context.packageManager.javaClass.getMethod("getPackageUidAsUser", String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(context.packageManager, packageName, 0, userId)
            true
        }.getOrElse { t ->
            // Exit only when the package is gone; when reflection is unavailable and it cannot be told apart, treat it as still present
            val cause = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
            cause !is android.content.pm.PackageManager.NameNotFoundException
        }

        /**
         * Watch Shiina's uid: when the process comes up again (from nonexistent to any state) the system reports it once, and then the Binder is handed over again.
         * This uses ActivityManager's uid importance listener (needs PACKAGE_USAGE_STATS, which shell has), with callbacks on a binder thread.
         * When registration fails, Shiina backs this up: with no handover forthcoming it starts another helper via adbd, and once that one is accepted this one is ended.
         */
        @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
        private fun watchUid() {
            runCatching {
                // Build the ActivityManager with the shell package's context: at registration the system checks permissions by caller package
                val manager = ActivityManager::class.java.getDeclaredConstructor(Context::class.java, Handler::class.java)
                    .apply { isAccessible = true }.newInstance(context, worker)
                val listenerClass = Class.forName("android.app.ActivityManager\$OnUidImportanceListener")
                val listener = Proxy.newProxyInstance(HelperProcess::class.java.classLoader, arrayOf(listenerClass)) { proxy, method, a ->
                    when (method.name) {
                        "onUidImportance" -> { onUidImportance(a[0] as Int, a[1] as Int); null }
                        "hashCode" -> System.identityHashCode(proxy)
                        "equals" -> proxy === a?.getOrNull(0)
                        "toString" -> "ShiinaHelperUidListener"
                        else -> null
                    }
                }
                ActivityManager::class.java.getMethod("addOnUidImportanceListener", listenerClass, Int::class.javaPrimitiveType)
                    .invoke(manager, listener, ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED)
            }.onFailure { DiagLog.warn(TAG, "cannot watch $packageName; relying on the app to restart the helper", it) }
        }

        private fun onUidImportance(uid: Int, importance: Int) {
            if (uid != appUid || importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_GONE) return
            worker.post { if (appToken == null && !retrying) redeliver(0) }
        }

        /** Hand over again; when the provider is temporarily unavailable, retry a few times with pauses, and otherwise wait for Shiina's next start. */
        private fun redeliver(attempt: Int) {
            if (appToken != null) return
            when (deliver(nonce)) {
                Outcome.Accepted -> retrying = false
                // Shiina no longer recognizes this helper (reinstalled, unpaired, or already replaced): exit
                Outcome.Rejected -> exitProcess(0)
                Outcome.Failed -> {
                    retrying = attempt + 1 < RETRY_DELAYS_MS.size
                    if (retrying) worker.postDelayed({ redeliver(attempt + 1) }, RETRY_DELAYS_MS[attempt + 1])
                }
            }
        }

        /** The installed [packageName] still has this uid, and its signing-certificate fingerprint matches what Shiina gave at startup. Anything unclear counts as a mismatch. */
        @SuppressLint("DiscouragedPrivateApi")
        private fun signedAsPinned(): Boolean = runCatching {
            val pm = context.packageManager
            val flags = PackageManager.GET_SIGNING_CERTIFICATES
            val info = if (userId == 0) pm.getPackageInfo(packageName, flags)
            else pm.javaClass.getMethod("getPackageInfoAsUser", String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(pm, packageName, flags, userId) as PackageInfo
            val signers = info.signingInfo?.apkContentsSigners?.map { it.toByteArray() }
            info.applicationInfo?.uid == appUid && HelperHandoff.certPin(signers) == certPin
        }.getOrElse { t ->
            DiagLog.warn(TAG, "cannot read signing info of $packageName", t)
            false
        }

        /** Recognize only same-uid processes with the exact same process name: other app_process instances must not be harmed by mistake. */
        private fun killOtherInstances() {
            val me = Process.myPid()
            val name = HelperHandoff.processName(packageName)
            File("/proc").listFiles()?.forEach { dir ->
                val pid = dir.name.toIntOrNull() ?: return@forEach
                if (pid == me) return@forEach
                val cmdline = runCatching { File(dir, "cmdline").readBytes() }.getOrNull() ?: return@forEach
                val argv0 = String(cmdline.takeWhile { it != 0.toByte() }.toByteArray())
                if (argv0 == name) {
                    Log.i(TAG, "stopping older helper $pid")
                    Process.killProcess(pid)
                }
            }
        }

        companion object {
            private const val PER_USER_RANGE = 100_000
            private val RETRY_DELAYS_MS = longArrayOf(0, 1_000, 3_000, 10_000)
        }
    }
}
