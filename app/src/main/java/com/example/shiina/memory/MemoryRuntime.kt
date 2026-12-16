package com.example.shiina.memory

import android.content.Context
import com.example.shiina.core.learn.memory.MemoryItem
import com.example.shiina.core.learn.memory.MemoryKind
import com.example.shiina.core.learn.memory.MemoryNote
import com.example.shiina.core.learn.memory.MemoryStatus
import com.example.shiina.core.learn.memory.MemoryStore
import com.example.shiina.core.learn.memory.ProfileStore
import com.example.shiina.core.learn.memory.TaskMemoryStore
import com.example.shiina.core.learn.skills.SkillNote
import com.example.shiina.settings.KeystoreKeyCipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

/** 一次运行结束后结果卡片下的提示;按运行编号挂到那一问一答上。 */
data class RunNotes(
    val conversationId: String,
    val runId: String,
    val memoryNotes: List<MemoryNote> = emptyList(),
    val usedMemory: List<String> = emptyList(),
    val skillNotes: List<SkillNote> = emptyList(),
)

/**
 * 打开「记忆与技能」的请求(P150,仿 Mika `MemoryOpen`):[draftId] 是要看的技能草稿编号;
 * [import] 是系统分享来的技能文件,进来就打开导入页预览它(见 `skills/SkillImportScreen.kt`
 * 的 `SkillImportRequest`)。宿主写入、技能页消费后清除。
 */
data class MemoryOpen(val draftId: String? = null, val import: com.example.shiina.skills.SkillImportRequest? = null)

/** P150 counts derived from the real core memory store's items. */
data class MemoryCounts(
    val total: Int,
    /** Items waiting for the user's approval (`MemoryStatus.pending`, procedures only). */
    val pending: Int,
    val active: Int,
    val pinned: Int,
    val byKind: Map<MemoryKind, Int>,
)

/** Pure P150 count derivation over a store item list (no store access). */
fun memoryCountsOf(items: List<MemoryItem>): MemoryCounts = MemoryCounts(
    total = items.size,
    pending = items.count { it.status == MemoryStatus.pending },
    active = items.count { it.status == MemoryStatus.active },
    pinned = items.count { it.pinned },
    byKind = MemoryKind.entries.associateWith { kind -> items.count { it.kind == kind } },
)

/** P150: skill files shared into the app and queued for the import preview. */
fun pendingImportRequestCount(open: MemoryOpen?): Int = if (open?.import != null) 1 else 0

/**
 * 记忆存储、开关与结果卡片提示。进程内一份,经 [MemoryRuntime.of] 取:并行的几个任务共用同一个 [MemoryStore],
 * 写入由它自己的锁串行。第一次取用 [store]/[profile]/[taskMemory] 会读盘解密,别在主线程上调。
 */
class MemoryRuntime(context: Context) {
    private val app = context.applicationContext

    private var file: EncryptedMemoryFile? = null
    private var store: MemoryStore? = null
    private var profile: ProfileStore? = null
    private var taskMemoryFile: TaskMemoryFile? = null
    private var taskMemory: TaskMemoryStore? = null

    /** 任务收尾后的学习在这里跑:不随服务退出而取消。 */
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _notes = MutableStateFlow<Map<String, RunNotes>>(emptyMap())
    /** 运行编号 → 提示;界面据此在结果卡片下显示。 */
    val notes: StateFlow<Map<String, RunNotes>> = _notes.asStateFlow()

    private val _open = MutableStateFlow<MemoryOpen?>(null)
    /** 待打开技能页的请求(P150);技能页打开后自行清除,界面回来时照样能处理。 */
    val openRequest: StateFlow<MemoryOpen?> = _open.asStateFlow()

    fun requestOpen(o: MemoryOpen?) { _open.value = o }

    fun publish(n: RunNotes) = _notes.update { it + (n.runId to n) }

    private val _items = MutableStateFlow<List<MemoryItem>>(emptyList())

    @Volatile private var itemsStarted = false

    /**
     * 记忆条目,给结果卡片现取提示文字。第一次取用时在后台读盘解密,读出之前是空的;
     * 之后跟着存储变。All callers share one flow with one store collector:
     * previously every call minted a fresh flow and a fresh collector
     * coroutine (the screens call this during composition).
     */
    fun items(): StateFlow<List<MemoryItem>> {
        if (!itemsStarted) {
            synchronized(this) {
                if (!itemsStarted) {
                    itemsStarted = true
                    scope.launch(Dispatchers.IO) {
                        runCatching { store() }.getOrNull()?.items?.collect { _items.value = it }
                    }
                }
            }
        }
        return _items.asStateFlow()
    }

    @Synchronized fun file(): EncryptedMemoryFile =
        file ?: EncryptedMemoryFile(app.filesDir, KeystoreKeyCipher(KEY_ALIAS), System::currentTimeMillis).also { file = it }

    @Synchronized fun store(): MemoryStore =
        store ?: MemoryStore(
            file(), System::currentTimeMillis, { UUID.randomUUID().toString() },
        ).also { store = it }

    @Synchronized fun profile(): ProfileStore =
        profile ?: ProfileStore(FileProfileBackend(File(app.filesDir, "memory/profile.bin"), KeystoreKeyCipher(KEY_ALIAS)), ids = { UUID.randomUUID().toString() }).also { profile = it }

    @Synchronized fun taskMemoryFile(): TaskMemoryFile =
        taskMemoryFile ?: TaskMemoryFile(app.filesDir, KeystoreKeyCipher(KEY_ALIAS), System::currentTimeMillis).also { taskMemoryFile = it }

    @Synchronized fun taskMemory(): TaskMemoryStore =
        taskMemory ?: TaskMemoryStore(taskMemoryFile(), System::currentTimeMillis, { UUID.randomUUID().toString() }).also { taskMemory = it }

    /**
     * 「全部清除」:记忆、另存的坏文件、任务摘要都删掉;对话里的记忆提示也去掉。
     * 调用方放到后台线程上(第一次取用会读盘)。
     */
    @Synchronized fun wipeAll() {
        store().clearAll()
        file().wipe()
        taskMemory().clearAll()
        taskMemoryFile().wipe()
        stripMemory(null)
    }

    /** 删掉了这些记忆([ids] 为 null = 全部):结果卡片里不再提它们。 */
    fun stripMemory(ids: Set<String>?) {
        fun keep(id: String) = ids != null && id !in ids
        _notes.update { m -> m.mapValues { (_, n) -> n.copy(memoryNotes = n.memoryNotes.filter { keep(it.memoryId) }, usedMemory = n.usedMemory.filter(::keep)) } }
    }

    companion object {
        /**
         * 记忆、画像、任务摘要共用的密钥别名(A43):密钥库里的 AES-256-GCM 密钥,不出本机,
         * 所以这些文件也从云备份里排除。别名沿用写旧密文时的那个,老文件才解得开。
         */
        const val KEY_ALIAS = "shiina-memory"

        private val instances = mutableMapOf<Context, MemoryRuntime>()

        /**
         * 进程里那一份(按 applicationContext 单例)。Shiina 的 Application 不实现任何 Owner 接口,
         * 所以运行时自己在这里登记。构造本身不读盘,但第一次取 [store]/[profile]/[taskMemory] 会读盘解密(IO),
         * 别在主线程上首次调那些方法。
         */
        fun of(context: Context): MemoryRuntime {
            val appContext = context.applicationContext
            return synchronized(instances) {
                instances.getOrPut(appContext) { MemoryRuntime(appContext) }
            }
        }
    }
}
