package com.example.shiina.chat

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Which worker, if any, is the agent of one chat session: conversationId →
 * workerId, persisted at filesDir/tasks/session-agents.json (org.json,
 * atomic tmp+rename, mirroring [WorkerStore]).
 *
 * While bound, sends in that conversation route straight to the worker
 * (see ChatState.routeSentTurn) and its replies land inline in the chat;
 * the worker conversation remains the canonical transcript. Unbinding
 * (picker → Shiina / Turn off) only clears this row — a running job keeps
 * going. Corrupt/missing files load as empty and never throw.
 */
object SessionAgents {
    const val DIR = "tasks"
    const val FILE = "session-agents.json"

    private val lock = Any()

    fun file(context: Context): File = File(File(context.applicationContext.filesDir, DIR), FILE)

    @Synchronized
    fun load(context: Context): Map<String, String> = synchronized(lock) { loadLocked(file(context)) }

    /** The worker bound to [conversationId], or null (Shiina answers). */
    @Synchronized
    fun workerFor(context: Context, conversationId: String?): String? {
        if (conversationId.isNullOrBlank()) return null
        return synchronized(lock) { loadLocked(file(context))[conversationId] }
    }

    /** Bind [workerId] as agent of [conversationId] (blank/null worker = unbind). */
    @Synchronized
    fun set(context: Context, conversationId: String?, workerId: String?) {
        if (conversationId.isNullOrBlank()) return
        synchronized(lock) {
            val target = file(context)
            val current = loadLocked(target).toMutableMap()
            if (workerId.isNullOrBlank()) current.remove(conversationId) else current[conversationId] = workerId
            persistLocked(target, current)
        }
    }

    /** Drop every binding pointing at [workerId] (worker deleted). */
    @Synchronized
    fun dropWorker(context: Context, workerId: String) {
        synchronized(lock) {
            val target = file(context)
            val current = loadLocked(target).filterValues { it != workerId }
            persistLocked(target, current)
        }
    }

    /** Test/host hook: parse a document without touching disk. */
    fun parseForTest(raw: String?): Map<String, String> = runCatching {
        if (raw.isNullOrBlank()) return emptyMap()
        val obj = JSONObject(raw).optJSONObject("bindings") ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = obj.optString(k)
            if (k.isNotBlank() && v.isNotBlank()) out[k] = v
        }
        out
    }.getOrDefault(emptyMap())

    // --- persistence (org.json; mirrors WorkerStore conventions) ---

    private fun loadLocked(target: File): Map<String, String> = runCatching {
        if (!target.isFile) return emptyMap()
        parseForTest(target.readText())
    }.getOrDefault(emptyMap())

    private fun persistLocked(target: File, bindings: Map<String, String>) {
        val obj = JSONObject()
        bindings.forEach { (k, v) -> obj.put(k, v) }
        val doc = JSONObject().put("bindings", obj).toString()
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(doc)
        if (!tmp.renameTo(target)) {
            target.writeText(doc)
            tmp.delete()
        }
    }
}
