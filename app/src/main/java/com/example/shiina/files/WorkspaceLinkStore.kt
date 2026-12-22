package com.example.shiina.files

import android.content.Context
import com.example.shiina.core.workspace.AtomicFiles
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** One consent decision for (visitor conversation → target workspace wire). */
enum class WorkspaceAccessKind { Temporary, Permanent, Denied }

data class WorkspaceLink(
    val visitor: String,
    val target: String,
    val kind: WorkspaceAccessKind,
    val grantedAtMs: Long,
    val expiresAtMs: Long? = null,
)

/**
 * Cross-workspace consent store (branch gate):
 * - Temporary: in-memory only (process singleton) — dies with the process,
 *   i.e. next app restart needs permission again.
 * - Permanent: durable JSON (`filesDir/workspace-links/links.json`),
 *   synchronous atomic writes like ProjectStore.
 * - Denied: durable too, with a 30-day expiry (lazy purge on read).
 *
 * Keys are immutable wire ids (conversation uuids / `p:<id>`), never titles.
 */
class WorkspaceLinkStore private constructor(context: Context) {
    private val app = context.applicationContext
    private val file = File(File(app.filesDir, DIR), FILE)
    private val tmp = File(file.parentFile, "$FILE.tmp")
    private val lock = Any()
    private val temp = ConcurrentHashMap<String, WorkspaceLink>()
    @Volatile private var loaded = false
    private val durable = linkedMapOf<String, WorkspaceLink>()

    private fun key(visitor: String, target: String) = "$visitor->$target"

    /** The standing decision for (visitor, target), or null (never asked / expired). */
    fun decision(visitor: String, target: String): WorkspaceLink? {
        val k = key(visitor, target)
        temp[k]?.let { return it }
        synchronized(lock) {
            ensureLoaded()
            val link = durable[k] ?: return null
            if (link.expiresAtMs != null && link.expiresAtMs <= System.currentTimeMillis()) {
                durable.remove(k)
                persistNow()
                return null
            }
            return link
        }
    }

    fun grantTemporary(visitor: String, target: String) {
        temp[key(visitor, target)] = WorkspaceLink(visitor, target, WorkspaceAccessKind.Temporary, System.currentTimeMillis())
    }

    fun grantPermanent(visitor: String, target: String) {
        val link = WorkspaceLink(visitor, target, WorkspaceAccessKind.Permanent, System.currentTimeMillis())
        synchronized(lock) {
            ensureLoaded()
            durable[key(visitor, target)] = link
            persistNow()
        }
        temp.remove(key(visitor, target))
    }

    fun deny(visitor: String, target: String, days: Long = 30) {
        val now = System.currentTimeMillis()
        val link = WorkspaceLink(visitor, target, WorkspaceAccessKind.Denied, now, now + days * 86_400_000L)
        synchronized(lock) {
            ensureLoaded()
            durable[key(visitor, target)] = link
            persistNow()
        }
        temp.remove(key(visitor, target))
    }

    /** All permanent links (settings/revoke UI). */
    fun permanentLinks(): List<WorkspaceLink> = synchronized(lock) {
        ensureLoaded()
        durable.values.filter { it.kind == WorkspaceAccessKind.Permanent }
    }

    fun revokePermanent(visitor: String, target: String) {
        synchronized(lock) {
            ensureLoaded()
            durable.remove(key(visitor, target))
            persistNow()
        }
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val raw = runCatching { file.readText() }.getOrNull() ?: return
        val arr = runCatching { JSONObject(raw.trim()).optJSONArray("links") }.getOrNull() ?: return
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val visitor = o.optString("visitor").takeIf { it.isNotBlank() } ?: continue
            val target = o.optString("target").takeIf { it.isNotBlank() } ?: continue
            val kind = runCatching { WorkspaceAccessKind.valueOf(o.optString("kind")) }.getOrNull() ?: continue
            val expires = if (o.has("expiresAtMs") && !o.isNull("expiresAtMs")) o.optLong("expiresAtMs") else null
            durable[key(visitor, target)] = WorkspaceLink(visitor, target, kind, o.optLong("grantedAtMs"), expires)
        }
    }

    private fun persistNow() {
        val arr = JSONArray()
        for (l in durable.values) {
            val o = JSONObject()
                .put("visitor", l.visitor)
                .put("target", l.target)
                .put("kind", l.kind.name)
                .put("grantedAtMs", l.grantedAtMs)
            if (l.expiresAtMs != null) o.put("expiresAtMs", l.expiresAtMs)
            arr.put(o)
        }
        runCatching {
            file.parentFile?.mkdirs()
            AtomicFiles.write(file, JSONObject().put("links", arr).toString().toByteArray(Charsets.UTF_8), durable = true, temp = tmp)
        }
    }

    companion object {
        private const val DIR = "workspace-links"
        private const val FILE = "links.json"
        @Volatile private var instance: WorkspaceLinkStore? = null
        fun of(context: Context): WorkspaceLinkStore =
            instance ?: synchronized(this) {
                instance ?: WorkspaceLinkStore(context).also { instance = it }
            }
    }
}
