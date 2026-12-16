package com.example.shiina.files.sandbox

import android.content.Context
import com.example.shiina.core.workspace.WorkspaceFileGate
import com.example.shiina.core.workspace.SandboxTree
import com.example.shiina.files.AndroidFdSys
import com.example.shiina.files.SandboxWorkspaceDirs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption

// Ported from Mika's SandboxDirs (Apache-2.0) with Shiina layout adaptations,
// because SandboxPortImpl already owns a host layout in files/SandboxPortImpl.kt
// and the executor must bind the SAME workspace directories it does:
//  - work root: Mika `files/sandbox/work` -> Shiina `files/workspaces`
//    ([SandboxWorkspaceDirs.workspacesRoot]); passed in as [workRoot] so the
//    executor and SandboxPortImpl can never see different /workspace dirs.
//  - dir names: computed by [SandboxWorkspaceDirs.dirNameFor] for both
//    [WorkspaceKey] and raw wire strings (identical to Mika's rule for every
//    valid id; for a `p:` wire with an invalid project id Shiina's rule wins,
//    which is the rule SandboxPortImpl.workspaceDir already used).
//  - gate: reuses Shiina's existing [AndroidFdSys].gate (files/AndroidFdSys in
//    SandboxPortImpl.kt is Mika's AndroidFdSys verbatim) instead of a second one.
//  - tree: injected. Mika read it from SandboxOwner (the Application); Shiina
//    has no SandboxOwner, so the wiring passes SandboxPortImpl.tree in. The
//    Context constructor's default is a fresh standalone tree for executor-only
//    use — a wired SandboxPortImpl MUST pass its own tree (see wiring snippet).

/**
 * 沙箱在宿主上的目录:`files/sandbox/` 下的根文件系统、技能、/proc 替身;工作区在
 * [workRoot](Shiina 是 `files/workspaces/`);PRoot 的临时目录在缓存里;
 * 可执行文件只在 [nativeDir](安卓 10 起数据目录里的文件不能 execve)。
 */
class SandboxDirs internal constructor(
    val root: File, val tmp: File, val nativeDir: File,
    /** 宿主侧读写这些目录(沙箱碰得到)都过它;手机上是 [AndroidFdSys.gate],JVM 测试传按路径的那份。 */
    val gate: WorkspaceFileGate,
    /** 往这棵树里写都先拿它的许可;接线时传 SandboxPortImpl.tree,保证命令/清理/安装互斥。 */
    val tree: SandboxTree,
    /** 工作区根目录(主机侧 `/workspace` 们的上一层);默认取 [root] 的上一级 `workspaces/`(Shiina 布局)。 */
    val workRoot: File = File(root.parentFile, SandboxWorkspaceDirs.WORKSPACES_DIR),
) {
    constructor(context: Context, tree: SandboxTree = SandboxTree()) : this(
        File(context.filesDir, SandboxWorkspaceDirs.SANDBOX_DIR),
        File(context.cacheDir, "proot-tmp"),
        File(context.applicationInfo.nativeLibraryDir),
        AndroidFdSys.gate, tree, SandboxWorkspaceDirs.workspacesRoot(context),
    )

    val rootfs: File get() = File(root, "rootfs")
    /** Shiina 的工作区根:`files/workspaces/`(Mika 是 `files/sandbox/work/`,见文件头说明)。 */
    val work: File get() = workRoot
    val skills: File get() = File(root, "skills")
    val procStandIns: File get() = File(root, "proc")
    /** 各工作区共享、沙箱可写的 MCP 包缓存(装好的 npm/pypi 包,非用户数据)。 */
    val mcpCache: File get() = File(root, "mcp-cache")
    /** 用户家目录(沙箱里的 /root):放在根文件系统之外,换运行环境时不动;重置时随 `files/sandbox/` 一起删。 */
    val home: File get() = File(root, "home")

    /** 一个工作区对应一个目录:项目为 `p-<ID>`,对话为 `c-<ID>` 或 `h-<哈希>`(与 `p-` 永不撞名)。 */
    fun workspace(key: WorkspaceKey): File = File(work, dirName(key))

    /** Wire-string form ([com.example.shiina.core.cap.sandbox.SandboxPort] 的 workspace 参数);与 SandboxPortImpl.workspaceDir 同一规则。 */
    fun workspace(workspace: String): File = File(work, SandboxWorkspaceDirs.dirNameFor(workspace))

    fun lib(name: String): File = File(nativeDir, name)

    /**
     * 删、换沙箱里的命令写得到的整棵目录(工作区、运行环境)都经这里:拿着 [tree] 的独占许可在 IO 线程里做,
     * 等在跑的命令和别的写入都结束才开始,做完之前新的命令、导入也等着,免得一边删一边有人往里写。
     * 代价:删一个大目录要多久,所有对话的沙箱命令就要等多久。等许可时情况可能变了(比如对话又有了任务),
     * 要看的条件在 [block] 里拿到许可后再查。
     */
    suspend fun <T> exclusiveWrite(block: suspend () -> T): T = tree.exclusive { withContext(Dispatchers.IO) { block() } }

    /** 删掉 [key] 对应的整个工作区(按句柄删、不跟进链接,见 [exclusiveWrite])。 */
    suspend fun deleteWorkspace(key: WorkspaceKey) = deleteWorkDir(workspace(key).name)

    /**
     * 删掉 `work/` 下名为 [dirName] 的工作区。本来就没有(没往里写过东西)时直接返回,不拿独占许可:
     * 拿独占许可要收回所有租约([SandboxTree.lease]),别的对话开着的终端、在跑的 stdio MCP server 都会被停掉,而这里什么也不用删。
     * 这一查在许可之外:已经拿到共享许可、还没建出目录的写入(命令、导入附件、存屏幕)不再等它做完,
     * 它建出的工作区会留下来,在设置的「已用空间」里列成「已删除的对话」,可以清掉。
     */
    suspend fun deleteWorkDir(dirName: String) {
        if (withContext(Dispatchers.IO) { !Files.exists(File(work, dirName).toPath(), LinkOption.NOFOLLOW_LINKS) }) return
        exclusiveWrite { gate.deleteTree(work, dirName) }
    }

    /**
     * 绑定前把要绑的目录都建好:源目录不存在时 PRoot 会往标准错误写一句警告,
     * 而标准错误并进了命令输出,模型会看到。技能目录还没同步时就是空目录。
     */
    fun ensureBindSources(workspace: File) {
        for (d in listOf(workspace, skills, tmp, mcpCache)) d.mkdirs()
        ensureHome()
    }

    /**
     * 还没有 [home] 时建出来:根文件系统里原有的 /root 整个搬过去(同一分区改名,只搬这一次),原处留一个空目录作挂载点。
     * 搬不动就保留原状、不挡命令:[home] 不存在时 [ProcRunner.argv] 不绑,命令照旧用根文件系统里的 /root。
     */
    internal fun ensureHome() {
        if (Files.isDirectory(home.toPath(), LinkOption.NOFOLLOW_LINKS) || !rootfs.isDirectory) return
        val inRootfs = File(rootfs, "root").toPath()
        try {
            if (Files.isDirectory(inRootfs, LinkOption.NOFOLLOW_LINKS)) {
                Files.move(inRootfs, home.toPath(), StandardCopyOption.ATOMIC_MOVE)
                Files.createDirectory(inRootfs)
            } else {
                Files.createDirectory(home.toPath())
            }
        } catch (_: IOException) {
            // 并发的另一条命令先搬了,或者搬不动:都按当时盘上的样子走
        }
    }

    private fun dirName(key: WorkspaceKey): String = SandboxWorkspaceDirs.dirNameFor(key.wire)
}
