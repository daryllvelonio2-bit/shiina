package com.example.shiina.files.sandbox

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import com.example.shiina.cap.OutputCollector
import com.example.shiina.chat.ProjectStore
import com.example.shiina.core.cap.sandbox.CommandResult
import com.example.shiina.core.cap.sandbox.PhoneCommandHandler
import com.example.shiina.core.cap.sandbox.SANDBOX_WORKSPACE_MAX_BYTES
import com.example.shiina.core.cap.sandbox.SandboxProcess
import com.example.shiina.core.cap.sandbox.SandboxShell
import com.example.shiina.core.cap.sandbox.SandboxStatus
import com.example.shiina.core.learn.knowledge.ScriptEntry
import com.example.shiina.core.learn.knowledge.ScriptManifest
import com.example.shiina.core.workspace.SandboxError
import com.example.shiina.core.workspace.SandboxPaths
import com.example.shiina.settings.SettingsPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

// Ported from Mika's AndroidSandbox (app/.../cap/sandbox/AndroidSandbox.kt,
// Apache-2.0), renamed MikaRunExecutor. It is the EXECUTION delegate only:
// Shiina's SandboxPortImpl already implements the file side of SandboxPort
// (hostPath/hostRoot/files/share/saveOutput/workspaceBytes/freeBytes) on real
// directories, so those methods are deliberately NOT duplicated here.
//
// Omitted Mika pieces (honest gaps, never faked):
//  - Phone bridge (SandboxBridge/BridgeProtocol + ShareExporter): not ported.
//    runWithPhone below runs the command with NO bridge session (no
//    MIKA_BRIDGE/MIKA_TOKEN env), so an in-sandbox `mika phone/share/progress`
//    call fails inside the sandbox instead of reaching the phone; core's
//    SandboxPort contract explicitly allows this ("旧实现仍可只实现 [run]").
//    A non-null phone handler is logged, not silently swallowed.
//  - folderFiles (granted folders): SandboxPort.folderFiles stays null.
//  - uploadCheck/share/workspaceOf/ShareQuota: SandboxPortImpl.share is the
//    one share path (files/ShareFileExporter).
// Adaptations: SettingsPrefs proxy instead of NetProxyStore, ProjectStore env
// instead of MikaApp.workspaceEnv, explicit dirs/state/tree instead of
// SandboxOwner, no FeatureFlags.workspaceMaxBytes (Shiina's setting has no
// such tier yet — the supplier defaults to core's SANDBOX_WORKSPACE_MAX_BYTES
// and SandboxPortImpl passes its own workspaceMax lambda through).

private const val EXIT_TIMEOUT = 124
private const val EXIT_LAUNCHER_ERROR = 125
private const val EXIT_SIGKILL = 128 + 9
/** 启动器自己有时限;Kotlin 侧多等这么久仍没结束就强杀。 */
private const val FALLBACK_GRACE_MS = 10_000L
private const val DESTROY_GRACE_MS = 3_000L
private const val READER_GRACE_MS = 2_000L
private const val TIMEOUT_SLACK_MS = 500L
internal val FALLBACK_DNS = listOf("1.1.1.1", "8.8.8.8")
private const val TAG = "MikaRunExecutor"
/** 打开用户终端前要求的最低剩余空间(和 run_command 一致)。 */
private const val MIN_FREE_BYTES = 500L shl 20

/**
 * 启动沙箱进程的专用线程,进程存活期间一直在。启动器设了 PR_SET_PDEATHSIG,
 * 它跟的是 fork 出它的那个线程:线程池回收空闲线程时,那条线程起的命令会被当成「Mika 死了」而杀掉。
 * 协程调度器把 start() 的异常交回调用方,线程本身不会因异常退出。
 */
private val launcherThread = Executors.newSingleThreadExecutor { r -> Thread(r, "mika-sandbox-launcher").apply { isDaemon = true } }
    .asCoroutineDispatcher()

/**
 * [com.example.shiina.core.cap.sandbox.SandboxPort] 的执行半边:启动器 + PRoot 跑命令
 * (run/runWithPhone/openProcess/openShell)、运行环境状态与准备、技能同步/核对。
 * 文件类操作仍归 SandboxPortImpl(见文件头)。
 */
class MikaRunExecutor internal constructor(
    private val dirs: SandboxDirs,
    private val currentStatus: () -> SandboxStatus,
    private val dnsServers: () -> List<String>,
    /** 每次运行前做的准备(把技能目录核对成打包的那份)。 */
    private val sync: suspend () -> Unit = {},
    /** 随 App 打包的技能脚本(技能目录下的相对路径 → 内容);清单和脚本都以它为准。 */
    private val skillFiles: () -> Map<String, ByteArray> = { emptyMap() },
    /** 开始(或拿到正在进行的)运行环境准备;不需要准备为 null。 */
    private val startPreparing: () -> Job? = { null },
    /** 用户的联网设置;不给时按就绪状态里的。 */
    private val allowNetwork: (() -> Boolean)? = null,
    /** 网络代理(设置 › 网络代理);空串不用。只在允许联网的命令里给。 */
    private val proxy: () -> String = { "" },
    /** 桥客户端脚本(装到 /usr/local/bin/mika);APK 里没有时保持 rootfs 自带的那份(见 syncClientScript)。 */
    private val clientScript: () -> ByteArray? = { null },
    /** 每个工作区最多占多少;命令能写的单个文件也按它算。每次运行现取。 */
    private val workspaceMax: () -> Long = { SANDBOX_WORKSPACE_MAX_BYTES },
    /** 这个工作区里的命令都带上的环境变量(项目级,见 ProjectStore 的 env);只经进程环境进沙箱。 */
    private val workspaceEnv: (workspace: String) -> Map<String, String> = { emptyMap() },
    /** 一次 run 结束后回调(接线方用来作废字节缓存);openProcess/openShell 不回调。 */
    private val onRunFinished: (workspace: String) -> Unit = {},
) {
    /**
     * 真机接线构造:目录/状态由调用方给(与 SandboxPortImpl 共用同一棵 [com.example.shiina.core.workspace.SandboxTree])。
     * [allowNetwork] 不给时取 [SandboxState.networkAllowed](其缺省再落到状态构造时注入的开关)。
     */
    constructor(
        context: Context,
        dirs: SandboxDirs,
        state: SandboxState,
        allowNetwork: (() -> Boolean)? = null,
        workspaceMaxBytes: () -> Long = { SANDBOX_WORKSPACE_MAX_BYTES },
        onRunFinished: (workspace: String) -> Unit = {},
    ) : this(
        dirs, { state.status.value }, { dns(context) },
        sync = { SkillsSync.sync(dirs) { state.status.value is SandboxStatus.Ready } },
        skillFiles = { SkillsSync.bundled },
        startPreparing = { RuntimePreparer.ensure(context, retryFailed = true, dirs = dirs, state = state) },
        allowNetwork = allowNetwork ?: { state.networkAllowed },
        proxy = { SettingsPrefs.getNetworkProxy(context.applicationContext) ?: "" },
        workspaceMax = workspaceMaxBytes,
        clientScript = {
            try {
                context.applicationContext.assets.open("sandbox/mika").use { it.readBytes() }
            } catch (e: Exception) {
                null
            }
        },
        workspaceEnv = { ws ->
            val store = try {
                ProjectStore.of(context.applicationContext)
            } catch (e: Exception) {
                null
            }
            when {
                store == null -> emptyMap()
                ws.startsWith("p:") -> store.find(ws.removePrefix("p:"))?.env.orEmpty()
                else -> store.projectOf(ws)?.let { store.find(it)?.env }.orEmpty()
            }
        },
        onRunFinished = onRunFinished,
    )

    fun workspaceMaxBytes(): Long =
        runCatching { workspaceMax() }.getOrDefault(SANDBOX_WORKSPACE_MAX_BYTES).coerceAtLeast(1L)

    /** 启动器的 RLIMIT_FSIZE(单个文件上限,MB);和工作区上限一致,一个文件最大能占满整个工作区。 */
    private fun maxFileMb(): Long = (workspaceMaxBytes() shr 20).coerceIn(1L, 1_048_576L)

    private fun dir(workspace: String): File = dirs.workspace(workspace)

    /** 工作区自带的环境变量;读不出来时不带,不挡命令。 */
    private fun envOf(workspace: String): Map<String, String> = runCatching { workspaceEnv(workspace) }.getOrDefault(emptyMap())

    fun status(): SandboxStatus = currentStatus()

    fun networkAllowed(): Boolean = allowNetwork?.invoke() ?: (status() as? SandboxStatus.Ready)?.network == true

    suspend fun awaitReady(timeoutMs: Long): SandboxStatus {
        val s = status()
        if (s is SandboxStatus.Ready || s is SandboxStatus.Unsupported) return s
        val job = startPreparing() ?: return status()
        withTimeoutOrNull(timeoutMs) { job.join() }
        return status()
    }

    suspend fun run(workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long,
        onProgress: (String) -> Unit): CommandResult = runWithPhone(workspace, argv, cwd, timeoutMs, onProgress, null)

    /**
     * 一次性命令。[phone] 非空时本实现仍照实运行、只是不接手机桥(见文件头:桥未移植),
     * 并记一条日志;沙箱里的 `mika phone` 会因没有桥环境变量而失败,不会假装成功。
     * [onProgress] 因此不会被调用(进度通道只存在于桥上)。
     */
    suspend fun runWithPhone(workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long, onProgress: (String) -> Unit,
        phone: PhoneCommandHandler?): CommandResult {
        if (phone != null) {
            Log.w(TAG, "phone commands via the sandbox bridge are not available in this build; running without the bridge")
        }
        val network = (status() as? SandboxStatus.Ready)?.network == true
        // 调用方给的 cwd 再核一遍:必须规范化后仍在工作区里
        val rel = cwd?.takeIf { it.isNotEmpty() }?.let { c ->
            val n = SandboxPaths.normalize(c)?.takeIf(SandboxPaths::isWritable)
                ?: throw SandboxError("path_outside_workspace", "cwd must be a directory inside /workspace.", recoverable = true)
            n.removePrefix(SandboxPaths.WORKSPACE).trimStart('/')
        }.orEmpty()
        // 技能脚本没同步上不挡命令:脚本跑不了时 run_bundled_script 会照实报
        prepare()
        val timeoutSec = ((timeoutMs + 999) / 1000).coerceIn(1, 3600).toInt()
        // 建目录到命令结束都在许可里:命令也往工作区里写,重置要等它跑完再删
        val o = dirs.tree.shared {
            val ws = withContext(Dispatchers.IO) {
                dir(workspace).also {
                    dirs.ensureBindSources(it)
                    syncClientScript()
                    // cwd 在工作区里不存在就建上(逐段、不跟随链接);建不了的不建,让 PRoot 自己报错
                    rel.takeIf { c -> c.isNotEmpty() }?.let { c -> runCatching { dirs.gate.mkdirs(it, c) } }
                    if (network) writeResolvConf()
                }
            }
            val cmd = ProcRunner.argv(dirs, ws, rel, timeoutSec, network, standIns(), argv, maxFileMb = maxFileMb())
            // 无桥(MikaRunExecutor 不开 SandboxBridge):不给 MIKA_BRIDGE/MIKA_TOKEN,命令结束即无可关的会话。
            launch(cmd, ProcRunner.env(dirs, null, null, workspace, if (network) proxy() else "", extra = envOf(workspace)), timeoutSec * 1000L + FALLBACK_GRACE_MS)
        }
        onRunFinished(workspace)
        val text = String(o.output, Charsets.UTF_8)
        if (o.exitCode == EXIT_LAUNCHER_ERROR) {
            val reason = text.trimEnd().lineSequence().lastOrNull().orEmpty()
            if (reason.startsWith("mikarun: network isolation unavailable")) {
                throw SandboxError("sandbox_network_isolation_unavailable",
                    "The sandbox cannot cut off the network on this device, so commands are refused while network access is off. ($reason)")
            }
        }
        val timedOut = o.timedOut || launcherTimedOut(o.exitCode, o.durationMs, timeoutSec)
        return CommandResult(
            exitCode = if (o.timedOut) EXIT_TIMEOUT else o.exitCode, timedOut = timedOut,
            killedBySystem = !timedOut && o.exitCode == EXIT_SIGKILL, durationMs = o.durationMs,
            output = text, droppedBytes = o.droppedBytes, network = network,
        )
    }

    /**
     * 在沙箱里启动长驻 stdio 进程。和一次性命令一样先准备运行环境、建工作区、写 resolv.conf;不提供手机工具桥
     * (stdio server 只拿它自己的 stdin/stdout)。
     *
     * 进程存活期间拿着树的租约([com.example.shiina.core.workspace.SandboxTree.lease]),不是普通的 shared:要独占的(换根文件系统、重置、清工作区)
     * 一来就先停掉进程、收回许可,不会被一个任务里开着的 server 挡上一个小时;之后再调这个进程就报连接已断。
     * 建目录到启动这一段另拿一次短的 shared,独占的要等它做完才删,启动完再核一次有没有被收回。
     */
    suspend fun openProcess(workspace: String, argv: List<String>, cwd: String?, environment: Map<String, String>): SandboxProcess {
        val network = (status() as? SandboxStatus.Ready)?.network == true
        val rel = cwd?.takeIf { it.isNotEmpty() }?.let { c ->
            val n = SandboxPaths.normalize(c)?.takeIf(SandboxPaths::isWritable)
                ?: throw SandboxError("path_outside_workspace", "cwd must be a directory inside /workspace.", recoverable = true)
            n.removePrefix(SandboxPaths.WORKSPACE).trimStart('/')
        }.orEmpty()
        prepare()
        val started = java.util.concurrent.atomic.AtomicReference<Process?>(null)
        val lease = dirs.tree.lease(onRevoke = { started.get()?.let(::stopNow) })
        try {
            val process = dirs.tree.shared {
                val ws = withContext(Dispatchers.IO) {
                    dir(workspace).also {
                        dirs.ensureBindSources(it)
                        syncClientScript()
                        rel.takeIf { c -> c.isNotEmpty() }?.let { c -> runCatching { dirs.gate.mkdirs(it, c) } }
                        if (network) writeResolvConf()
                    }
                }
                val cmd = ProcRunner.argv(dirs, ws, rel, 3600, network, standIns(), argv, maxFileMb = maxFileMb())
                val env = ProcRunner.env(dirs, null, null, workspace, if (network) proxy() else "", extra = envOf(workspace) + environment)
                val p = withContext(launcherThread + NonCancellable) {
                    sandboxProcess(cmd, env, mergeStderr = false).start()
                }
                started.set(p)
                // 收回落在拿到租约和登记进程之间时 onRevoke 没看见它:这里补停
                if (lease.revoked) {
                    stopNow(p)
                    throw SandboxError("sandbox_busy", "The sandbox is being reset; try again later.", recoverable = true)
                }
                p
            }
            return SandboxProcessHandle(process, lease)
        } catch (e: Throwable) {
            started.get()?.let(::stopNow)
            lease.close()
            throw e
        }
    }

    suspend fun openShell(key: WorkspaceKey, cols: Int = 80, rows: Int = 24): SandboxShell = openShell(key.wire, cols, rows)

    /**
     * 用户自己打开的终端:在 [workspace] 里起一个带伪终端的 `/bin/sh`。和一次性命令同一套启动器、
     * 同一份工作区、同一个联网状态;不接手机桥,不设时限,由用户关掉或树锁收回结束。
     */
    suspend fun openShell(workspace: String, cols: Int, rows: Int): SandboxShell {
        val ready = status() as? SandboxStatus.Ready
            ?: throw SandboxError("sandbox_unavailable", "The Linux environment is not ready yet.", recoverable = true)
        if (freeBytes() < MIN_FREE_BYTES) {
            throw SandboxError("storage_low", "The phone has less than 500 MB free, so the terminal cannot open.", recoverable = false)
        }
        val network = ready.network
        val c = cols.coerceIn(1, 1000)
        val r = rows.coerceIn(1, 1000)
        prepare()
        val sizeFile = File(dirs.tmp, "pty-${java.util.UUID.randomUUID()}.size")
        val started = java.util.concurrent.atomic.AtomicReference<Process?>(null)
        val revoked = MutableStateFlow(false)
        val exited = CompletableDeferred<Int>()
        val lease = dirs.tree.lease(onRevoke = {
            revoked.value = true
            started.get()?.let(::stopNow)
        })
        try {
            val process = dirs.tree.shared {
                val ws = withContext(Dispatchers.IO) {
                    sizeFile.parentFile?.mkdirs()
                    sizeFile.writeText("$c $r")
                    dir(workspace).also {
                        dirs.ensureBindSources(it)
                        syncClientScript()
                        if (network) writeResolvConf()
                    }
                }
                val cmd = ProcRunner.argv(
                    dirs, ws, "", 0, network, standIns(), listOf("/bin/sh"),
                    pty = true, ptyCols = c, ptyRows = r, ptySizePath = sizeFile, maxFileMb = maxFileMb(),
                )
                val env = ProcRunner.env(dirs, null, null, workspace, if (network) proxy() else "", pty = true, extra = envOf(workspace))
                val p = withContext(launcherThread + NonCancellable) {
                    sandboxProcess(cmd, env, mergeStderr = true).start().also(started::set)
                }
                if (lease.revoked) {
                    stopNow(p)
                    throw SandboxError("sandbox_busy", "The sandbox is being reset; try again later.", recoverable = true)
                }
                p
            }
            thread(isDaemon = true, name = "mika-terminal-wait") {
                val code = runCatching { process.waitFor() }.getOrDefault(-1)
                lease.close()
                synchronized(sizeFile) { runCatching { sizeFile.delete() } }
                exited.complete(code)
            }
            return SandboxShellHandle(process, exited, revoked.asStateFlow(), sizeFile)
        } catch (e: Throwable) {
            started.get()?.let(::stopNow)
            lease.close()
            runCatching { sizeFile.delete() }
            throw e
        }
    }

    private fun freeBytes(): Long = dirs.root.takeIf { it.exists() }?.usableSpace ?: dirs.root.parentFile?.usableSpace ?: 0L

    suspend fun prepare() {
        try { sync() } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w(TAG, "skill sync failed", e) }
    }

    private val bundledClient: ByteArray? by lazy(clientScript)

    /** 已安装的根文件系统版本可能没变，但 APK 中的桥客户端已经更新。APK 里没有这份脚本时保持 rootfs 自带的那份不动。 */
    private fun syncClientScript() {
        val expected = bundledClient ?: return
        val rel = "usr/local/bin/mika"
        val matches = runCatching {
            dirs.gate.openRead(dirs.rootfs, rel).use { it.size == expected.size.toLong() && it.read(0, expected.size).contentEquals(expected) }
        }.getOrDefault(false)
        if (!matches || !File(dirs.rootfs, rel).canExecute()) dirs.gate.replace(dirs.rootfs, rel, expected, mode = 493 /* 0755 */)
    }

    suspend fun verifyScript(skillPath: String, file: String): Boolean {
        val rel = "$skillPath/$file"
        val expected = skillFiles()[rel] ?: return false
        if (withContext(Dispatchers.IO) { SkillsSync.matches(dirs, rel, expected) }) return true
        prepare()
        return withContext(Dispatchers.IO) { SkillsSync.matches(dirs, rel, expected) }
    }

    /** 读随 App 打包的那份清单:沙箱里的那份命令改得动,不能信。 */
    fun scriptManifest(skillPath: String): List<ScriptEntry> {
        val bytes = skillFiles()["$skillPath/scripts/manifest.json"] ?: return emptyList()
        return ScriptManifest.parse(bytes.toString(Charsets.UTF_8))
    }

    /**
     * 启动器超时退出码是 124,但命令自己也可能以 124 退出,启动器不另作标记。
     * 所以只有跑满了时限(留 [TIMEOUT_SLACK_MS] 余量)的 124 才算超时;提前以 124 退出的照实算命令的退出码。
     */
    internal fun launcherTimedOut(exitCode: Int, durationMs: Long, timeoutSec: Int): Boolean =
        exitCode == EXIT_TIMEOUT && durationMs >= timeoutSec * 1000L - TIMEOUT_SLACK_MS

    private fun standIns(): List<String> = dirs.procStandIns.list()?.sorted().orEmpty()

    /** 联网时把当前网络的 DNS 写进根文件系统:经关口整份换上(根文件系统里的东西命令改得了,原来是链接也只是被换掉)。 */
    private fun writeResolvConf() {
        val servers = runCatching(dnsServers).getOrNull().orEmpty().ifEmpty { FALLBACK_DNS }
        dirs.gate.replace(dirs.rootfs, "etc/resolv.conf", servers.joinToString("") { "nameserver $it\n" }.toByteArray())
    }

    internal companion object {
        internal fun dns(context: Context): List<String> {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
            val lp = cm.getLinkProperties(cm.activeNetwork ?: return emptyList()) ?: return emptyList()
            return lp.dnsServers.mapNotNull { it.hostAddress }
        }

        /**
         * 在专用线程上 start(),其余在 IO 线程:读输出(上限 1 MB)、等结束。到 [limitMs] 仍没结束就强杀。
         * 协程取消时先 SIGTERM(启动器收到后清掉整个进程树),[DESTROY_GRACE_MS] 后还在就 SIGKILL。
         */
        internal suspend fun launch(
            cmd: List<String>, env: Map<String, String>, limitMs: Long,
            start: (ProcessBuilder) -> Process = ProcessBuilder::start,
        ): ProcOutcome {
            val begin = System.nanoTime()
            // 启动本身不可取消。withContext 把结果交回原协程时若已取消会丢掉结果,
            // 所以进程在块里就记下来:丢了结果也知道要杀谁
            var started: Process? = null
            try {
                withContext(launcherThread + NonCancellable) {
                    started = start(sandboxProcess(cmd, env, mergeStderr = true))
                }
            } catch (e: CancellationException) {
                started?.let(::abandon)
                throw e
            }
            val p = started!!
            // 读输出用普通线程:阻塞的 read 取消不了,放在协程里会让取消一直等下去
            val collector = OutputCollector(ProcRunner.OUTPUT_LIMIT)
            val reader = thread(isDaemon = true, name = "mika-sandbox-output") { runCatching { p.inputStream.use(collector::drain) } }
            try {
                // 启动期间已被取消:在这里抛出,由下面的 catch 杀掉刚起的进程
                currentCoroutineContext().ensureActive()
                p.outputStream.close()
                val finished = runInterruptible(Dispatchers.IO) { p.waitFor(limitMs, TimeUnit.MILLISECONDS) }
                if (!finished) p.destroyForcibly()
                val code = runInterruptible(Dispatchers.IO) { p.waitFor() }
                // 正常时启动器退出前已清掉整个进程树,管道随之关闭;万一还有后代占着管道,不无限等
                runInterruptible(Dispatchers.IO) { reader.join(READER_GRACE_MS) }
                // 还有后代占着管道:关掉我们这一端,读线程随之结束
                if (reader.isAlive) runCatching { p.inputStream.close() }
                val (bytes, dropped) = collector.snapshot()
                return ProcOutcome(code, bytes, dropped, !finished, (System.nanoTime() - begin) / 1_000_000)
            } catch (e: CancellationException) {
                abandon(p)
                throw e
            }
        }

        /** 先 SIGTERM(启动器收到后清掉整个进程树),[DESTROY_GRACE_MS] 后还在就 SIGKILL。 */
        private fun abandon(p: Process) {
            p.destroy()
            reapAsync(p, "mika-sandbox-reaper")
        }
    }
}

/** 沙箱进程的 ProcessBuilder:环境变量只用 [env](不继承 Mika 的);[mergeStderr] 为真时标准错误并进标准输出。 */
private fun sandboxProcess(cmd: List<String>, env: Map<String, String>, mergeStderr: Boolean): ProcessBuilder =
    ProcessBuilder(cmd).redirectErrorStream(mergeStderr).apply {
        environment().clear()
        environment().putAll(env)
    }

/**
 * 另起守护线程 [name] 兜底:[DESTROY_GRACE_MS] 内 [p] 还没退就 SIGKILL,之后(无论成败)调 [after]。
 * 不发 SIGTERM:调用方自己决定先后(终端要先布好兜底再 destroy)。
 */
private fun reapAsync(p: Process, name: String, after: () -> Unit = {}) {
    thread(isDaemon = true, name = name) {
        try {
            if (!p.waitFor(DESTROY_GRACE_MS, TimeUnit.MILLISECONDS)) p.destroyForcibly()
        } finally {
            after()
        }
    }
}

/** 先 SIGTERM 启动器(它会清掉整棵进程树),[DESTROY_GRACE_MS] 内没退就 SIGKILL;阻塞着等到进程没了。 */
private fun stopNow(p: Process) {
    runCatching { p.outputStream.close() }
    p.destroy()
    if (!p.waitFor(DESTROY_GRACE_MS, TimeUnit.MILLISECONDS)) {
        p.destroyForcibly()
        p.waitFor(DESTROY_GRACE_MS, TimeUnit.MILLISECONDS)
    }
}

/** [MikaRunExecutor.openProcess] 的长驻进程:关闭时先 SIGTERM 启动器(它会清掉整棵进程树),再兜底 SIGKILL,并交还租约。 */
private class SandboxProcessHandle(
    private val process: Process,
    private val lease: com.example.shiina.core.workspace.SandboxTree.Lease,
) : SandboxProcess {
    override val stdin: java.io.OutputStream get() = process.outputStream
    override val stdout: java.io.InputStream get() = process.inputStream
    override val stderr: java.io.InputStream get() = process.errorStream

    override fun awaitExit(timeoutMs: Long): Int? =
        if (process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) process.exitValue() else null

    override fun close() {
        runCatching { process.outputStream.close() }
        runCatching { process.destroy() }
        // 进程树退干净了才交还租约:还在写工作区的进程不该和重置撞上(重置会先收回、自己停进程,不等这里)
        reapAsync(process, "mika-sandbox-stdio-reaper") { lease.close() }
        runCatching { process.inputStream.close() }
        runCatching { process.errorStream.close() }
    }
}

/** 关闭时先 SIGTERM 启动器，再兜底 SIGKILL。等待线程在进程退出后交还租约。 */
private class SandboxShellHandle(
    private val process: Process,
    override val exited: Deferred<Int>,
    override val revoked: StateFlow<Boolean>,
    private val sizeFile: File,
) : SandboxShell {
    override val input: java.io.OutputStream get() = process.outputStream
    override val output: java.io.InputStream get() = process.inputStream

    override fun resize(cols: Int, rows: Int) {
        if (cols !in 1..1000 || rows !in 1..1000) return
        synchronized(sizeFile) {
            if (process.isAlive) runCatching { sizeFile.writeText("$cols $rows") }
        }
    }

    override fun close() {
        // Android's destroy() signals the process before closing its pipes, but it can
        // still wait on a writer during stream cleanup. Arm the watchdog before calling it.
        reapAsync(process, "mika-terminal-reaper")
        runCatching { process.destroy() }
        runCatching { process.outputStream.close() }
        runCatching { process.inputStream.close() }
    }
}
