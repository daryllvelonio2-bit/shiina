package com.example.shiina.memory

import com.example.shiina.backup.PlainData
import com.example.shiina.core.learn.memory.TaskMemory
import com.example.shiina.core.learn.memory.TaskMemoryPersistence
import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.settings.KeyCipher
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 跨会话任务摘要存成 `task_memory/task_memory.bin`,和记忆文件一样用密钥库的密钥加密
 * ([SecretEnvelope] 信封:版本号 + IV ‖ 密文 ‖ 认证标签),也一起从云备份里排除。
 * 没有信封的旧文件(旧密文或 A43 之前的明文)读一次就改写成密文,只改写一次。
 * 写临时文件后原子改名,解不开(密钥丢了)或内容坏了不覆盖、改名另存、从空开始;
 * 密钥库一时不可用照常抛出,由 `TaskMemoryStore` 当「暂时读不出」。
 * 这是机器写的经验缓存,坏了静默从空开始,不弹提示。
 */
class TaskMemoryFile(
    dir: File,
    private val cipher: KeyCipher,
    private val clock: () -> Long,
) : TaskMemoryPersistence {
    private val memDir = File(dir, "task_memory")
    private val file = File(memDir, FILE)
    private val tmp = File(memDir, "$FILE.tmp")
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(TaskMemory.serializer())

    @Synchronized
    override fun load(): List<TaskMemory> {
        if (!file.exists()) return emptyList()
        val data = file.readBytes()
        val sealed = SecretEnvelope.isSealedBytes(data)
        val plain = if (sealed) {
            SecretEnvelope.openBytes(cipher, data) ?: run { moveAside(); return emptyList() }
        } else {
            PlainData.legacyPlain(data, cipher) ?: data
        }
        val items = try {
            json.decodeFromString(serializer, plain.toString(Charsets.UTF_8))
        } catch (e: Exception) {
            moveAside()
            return emptyList()
        }
        if (!sealed) runCatching { save(items) }
        return items
    }

    @Synchronized
    override fun save(items: List<TaskMemory>) {
        memDir.mkdirs()
        // 加密不了就抛出去:绝不明文落盘
        val bytes = SecretEnvelope.sealBytes(cipher, json.encodeToString(serializer, items).toByteArray(Charsets.UTF_8))
        AtomicFiles.write(file, bytes, durable = true, temp = tmp)
    }

    /** 「全部清除」:删任务摘要文件(含另存的坏文件)。密钥重建由调用方删别名后做。 */
    @Synchronized
    fun wipe() {
        memDir.listFiles()?.forEach { it.delete() }
    }

    private fun moveAside() {
        AtomicFiles.quarantine(file, AtomicFiles.Quarantine.MoveBroken, now = clock())
    }

    private companion object {
        const val FILE = "task_memory.bin"
    }
}
