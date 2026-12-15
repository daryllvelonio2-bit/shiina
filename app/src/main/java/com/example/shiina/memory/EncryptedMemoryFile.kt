package com.example.shiina.memory

import com.example.shiina.backup.PlainData
import com.example.shiina.core.learn.memory.MemoryItem
import com.example.shiina.core.learn.memory.MemoryPersistence
import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.settings.KeyCipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 整份记忆存成 `memory/memory.bin`,先用密钥库的密钥加密再落盘(A43):内容外面套一层信封
 * ([SecretEnvelope] = `SH1` 魔数 + IV ‖ 密文 ‖ 认证标签),「这段是不是密文」不用猜,也不用
 * 靠 JSON 能不能解析来赌。密钥不出本机,所以这份文件也从云备份里排除
 * (`res/xml/data_extraction_rules.xml`)。
 *
 * 旧文件只迁移一次:没有信封的老文件(更早的密文,或 A43 之前的明文)读出来当作内容,
 * 读完立刻改写成带信封的密文;信封里的版本号保证之后不会再被当成旧文件改写第二次。
 * 写临时文件后原子改名,文件要么是完整密文要么不变。
 * 解不开(密钥丢了、内容被改过/截断)或内容坏了:不覆盖,改名另存,从空开始,[brokenNotice] 给界面提示用;
 * 密钥库一时不可用(没解锁、繁忙)照常抛出,由 `MemoryStore` 当「暂时读不出」,下次再读。
 */
class EncryptedMemoryFile(
    dir: File,
    private val cipher: KeyCipher,
    private val clock: () -> Long,
) : MemoryPersistence {
    private val memDir = File(dir, "memory")
    private val file = File(memDir, FILE)
    private val tmp = File(memDir, "$FILE.tmp")
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(MemoryItem.serializer())

    private val _brokenNotice = MutableStateFlow<String?>(null)
    /** 另存的坏文件名;null = 没出过问题。 */
    val brokenNotice: StateFlow<String?> = _brokenNotice.asStateFlow()

    @Synchronized
    override fun load(): List<MemoryItem> {
        if (!file.exists()) return emptyList()
        val data = file.readBytes() // 读不了是 IO 故障,照常抛出,不当作坏文件处理
        val sealed = SecretEnvelope.isSealedBytes(data)
        val plain = if (sealed) {
            // 信封里的内容解不开(密钥换了、被改过、被截断):救不回来,另存现场从空开始
            SecretEnvelope.openBytes(cipher, data) ?: run { moveAside(); return emptyList() }
        } else {
            // 旧文件:那时还没有信封。更早的密文解得开就用它,解不开就说明本来就是明文
            PlainData.legacyPlain(data, cipher) ?: data
        }
        val items = try {
            json.decodeFromString(serializer, plain.toString(Charsets.UTF_8))
        } catch (e: Exception) {
            moveAside() // 内容坏了:另存,别让下一次写入盖掉
            return emptyList()
        }
        // A43:旧文件读一次就改写成密文。改写失败(密钥库忙)不影响这次读出来的结果,下次读再试
        if (!sealed) runCatching { save(items) }
        return items
    }

    @Synchronized
    override fun save(items: List<MemoryItem>) {
        memDir.mkdirs()
        // 加密不了就抛出去(绝不明文落盘),调用方按「落盘失败」处理:记忆还在内存里,令牌可重试
        val bytes = SecretEnvelope.sealBytes(cipher, json.encodeToString(serializer, items).toByteArray(Charsets.UTF_8))
        // 先落到磁盘再改名:断电时不会留下改了名却是空的文件
        AtomicFiles.write(file, bytes, durable = true, temp = tmp)
    }

    /** 「全部清除」:删记忆文件(含另存的坏文件)。密钥重建由调用方删别名后做。 */
    @Synchronized
    fun wipe() {
        memDir.listFiles()?.forEach { it.delete() }
        _brokenNotice.value = null
    }

    private fun moveAside() {
        _brokenNotice.value = AtomicFiles.quarantine(file, AtomicFiles.Quarantine.MoveBroken, now = clock())!!.name
    }

    private companion object {
        const val FILE = "memory.bin"
    }
}
