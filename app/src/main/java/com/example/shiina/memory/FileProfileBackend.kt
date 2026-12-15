package com.example.shiina.memory

import com.example.shiina.backup.PlainData
import com.example.shiina.core.learn.memory.ProfileBackend
import com.example.shiina.core.learn.memory.ProfileEntry
import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.settings.KeyCipher
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 与普通记忆分开的用户画像文件;和记忆、任务摘要一样用密钥库的密钥加密(A43),全量原子替换,
 * 保留被替代条目。文件外面是 [SecretEnvelope] 信封(版本号 + IV ‖ 密文 ‖ 认证标签),
 * 没有信封的旧文件(旧密文或 A43 之前的明文)第一次读到就改写成密文,只改写一次。
 *
 * 读不出来(密钥换了、内容被改过或坏了)当空画像用,同时把原文件留一份 `.corrupt-<毫秒>`,
 * 下一次写入不会把读不出来的内容无声盖掉;密钥库一时不可用照常抛出,让调用方下次再读。
 */
class FileProfileBackend(private val file: File, private val cipher: KeyCipher) : ProfileBackend {
    private val codec = ListSerializer(ProfileEntry.serializer())

    @Synchronized
    override fun read(): List<ProfileEntry> {
        if (!file.exists()) return emptyList()
        val data = file.readBytes()
        val sealed = SecretEnvelope.isSealedBytes(data)
        val plain = if (sealed) {
            SecretEnvelope.openBytes(cipher, data) ?: run { keepAside(); return emptyList() }
        } else {
            PlainData.legacyPlain(data, cipher) ?: data
        }
        val entries = runCatching { Json.decodeFromString(codec, plain.toString(Charsets.UTF_8)) }.getOrNull()
            ?: run { keepAside(); return emptyList() }
        // 旧文件读一次就改写成密文;改写失败不影响这次读出来的结果,下次读再试
        if (!sealed) runCatching { write(entries) }
        return entries
    }

    @Synchronized
    override fun write(entries: List<ProfileEntry>) {
        file.parentFile.mkdirs()
        // 加密不了就抛出去(绝不明文落盘)
        val bytes = SecretEnvelope.sealBytes(cipher, Json.encodeToString(codec, entries).toByteArray(Charsets.UTF_8))
        AtomicFiles.write(file, bytes, durable = false)
    }

    /** 读不出来的那份留个现场:下一次写入之前,原内容还在。 */
    private fun keepAside() {
        runCatching { AtomicFiles.quarantine(file, AtomicFiles.Quarantine.CopyCorrupt) }
    }
}
