package com.example.shiina.files.sandbox

import android.content.Context
import android.util.Log
import com.example.shiina.core.cap.sandbox.SandboxStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

// Ported from Mika's RuntimePreparer (Apache-2.0) with two adaptations:
//  - No foreground service: Mika started SandboxForeground (a dataSync FGS +
//    notification) so the process survives a long first-run unpack. That
//    service and its manifest entry are not ported (manifest is out of scope
//    for this change), so preparation here runs in-process on IO only. Honest
//    gap: if Android kills the process mid-unpack, install state resumes from
//    the last completed step next launch (RootfsInstaller/SandboxState rules).
//  - ensure() takes optional [dirs]/[state] so the wired SandboxPortImpl path
//    prepares under ITS tree (same exclusive lock as run/openProcess); the
//    context-only form uses the SandboxState.get singleton. Mika got both
//    from SandboxOwner.

/**
 * 在后台准备运行环境:App 启动时、Mika 升级后、重置后、任务要用而还没准备好时,也补装升级时没装完的包。
 * 只在进程里准备(无前台服务通知,见文件头说明)。
 */
object RuntimePreparer {
    private const val TAG = "RuntimePreparer"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var job: Job? = null
    /** 这个进程里准备失败过:App 启动时不再自动重试,任务要用时([ensure] 的 retryFailed)才再试。 */
    @Volatile private var failed = false

    /** 正在进行的准备;没有为 null。 */
    val current: Job? get() = job?.takeIf { it.isActive }

    /** 需要准备就开始,返回这次准备(已在准备就返回那一个);不需要返回 null。[dirs]/[state] 不给时用单例状态那一份。 */
    @Synchronized
    fun ensure(context: Context, retryFailed: Boolean = false, dirs: SandboxDirs? = null, state: SandboxState? = null): Job? {
        current?.let { return it }
        val app = context.applicationContext
        val st = state ?: SandboxState.get(app)
        val useDirs = dirs ?: st.dirs
        if (!needsWork(
                st.status.value, st.installedVersion, BundledRuntime.VERSION,
                skipBroken = failed && !retryFailed, pendingPackages = st.pendingPackageRestore.isFile,
            )
        ) return null
        val j = scope.launch {
            try {
                RootfsInstaller.create(app, useDirs, st).install { _, _ -> }
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
                Log.w(TAG, "runtime preparation failed", e)
            }
        }
        job = j
        return j
    }

    /** 导入备份后关闭应用时调:取消解包;进度文件仍由安装器按原子写入规则保留,下次打开可重新准备。 */
    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
    }

    /** 要不要准备:没装、版本过期、出过错,或者联网后需要重装软件包。 */
    internal fun needsWork(
        status: SandboxStatus, installed: String?, bundled: String, skipBroken: Boolean, pendingPackages: Boolean = false,
    ): Boolean = when (status) {
        is SandboxStatus.Unsupported, is SandboxStatus.Installing -> false
        is SandboxStatus.Ready -> installed != bundled || (status.network && pendingPackages)
        SandboxStatus.NotInstalled -> true
        is SandboxStatus.Broken -> !skipBroken
    }
}
