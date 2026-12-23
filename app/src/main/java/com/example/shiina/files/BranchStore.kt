package com.example.shiina.files

import android.content.Context
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.core.workspace.WorkspaceFileGate
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** One manifest row: a file in a workspace at snapshot time. */
data class ManifestEntry(val path: String, val sha256: String?, val size: Long, val mtimeMs: Long)

/** Diff of a branch against its base snapshot. */
data class BranchDiff(
    val added: List<String>,
    val modified: List<String>,
    val deleted: List<String>,
    val conflicts: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = added.isEmpty() && modified.isEmpty() && deleted.isEmpty() && conflicts.isEmpty()
    val changedCount: Int get() = added.size + modified.size + deleted.size
}

/**
 * Isolated branch copies for cross-workspace work (the branch gate):
 * visitor mutations land in `workspaces/.branches/<targetDir>/<srcSlug>/`,
 * never in the owner dir. The base snapshot manifest lives next to the
 * branch (`manifest.json`); every cross-workspace op is appended to the
 * owner workspace's `.shiina-handoffs/<srcConv>.jsonl` through the file
 * gate. `.git/` trees and secret-shaped files are excluded from copies
 * and merges (repo history stays with the owner; git is never run
 * host-side on branch content).
 */
object BranchStore {
    const val BRANCHES_DIR = SandboxWorkspaceDirs.BRANCHES_DIR
    const val HANDOFFS_REL = ".shiina-handoffs"
    private const val MANIFEST_FILE = "manifest.json"
    private const val MAX_COPY_BYTES = 512L * 1024 * 1024
    private val EXCLUDED = setOf(".git", ".shiina-terminal", ".shiina-handoffs")

    fun branchesRoot(context: Context): File = File(SandboxWorkspaceDirs.workspacesRoot(context), BRANCHES_DIR)

    /** The branch wire for (target wire, visitor conversation). */
    fun branchWire(targetWire: String, visitorConv: String): String =
        "br:$targetWire:${visitorConv.take(8)}"

    /**
     * The branch copy directory. Delegates to [SandboxWorkspaceDirs.branchDirFor]
     * so the sandbox port, the executor, and this store always agree on one path.
     */
    fun branchDir(context: Context, targetWire: String, visitorConv: String): File =
        SandboxWorkspaceDirs.branchDirFor(context, branchWire(targetWire, visitorConv))
            ?: File(branchesRoot(context), "${SandboxWorkspaceDirs.dirNameFor(targetWire)}/${visitorConv.take(8)}")

    /** Directory-form branch dir (no Context): the `.branches/` copy for (target, visitor). */
    fun branchDirIn(workspacesRoot: File, targetWire: String, visitorConv: String): File =
        File(File(workspacesRoot, BRANCHES_DIR), "${SandboxWorkspaceDirs.dirNameFor(targetWire)}/${visitorConv.take(8)}")

    fun manifestFile(branchDir: File): File = File(branchDir.parentFile, "${branchDir.name}.manifest.json")

    fun handoffJournal(context: Context, targetWire: String, visitorConv: String): File =
        File(SandboxWorkspaceDirs.dirFor(context, targetWire), "$HANDOFFS_REL/$visitorConv.jsonl")

    /** True when [rel] must never be copied/merged (`.git`, shiina internals, secret-shaped names). */
    fun excluded(relPath: String): Boolean {
        val segs = relPath.split('/')
        if (segs.any { it in EXCLUDED }) return true
        val name = segs.last().lowercase()
        return name == ".env" || name.startsWith(".env.") || name.endsWith(".key") ||
            name == "id_rsa" || name == "id_ed25519" || name == ".npmrc" || name == ".pypirc"
    }

    /** Snapshot [root] (fd-walk via [gate]-style listing is host-side walk with NOFOLLOW discipline). */
    fun scan(root: File): List<ManifestEntry> {
        if (!root.isDirectory) return emptyList()
        val out = mutableListOf<ManifestEntry>()
        val stack = ArrayDeque<Pair<File, String>>()
        stack.add(root to "")
        var total = 0L
        while (stack.isNotEmpty()) {
            val (dir, prefix) = stack.removeLast()
            val children = dir.listFiles() ?: continue
            for (f in children) {
                val rel = if (prefix.isEmpty()) f.name else "$prefix/${f.name}"
                if (excluded(rel)) continue
                when {
                    f.isDirectory && !java.nio.file.Files.isSymbolicLink(f.toPath()) -> stack.add(f to rel)
                    f.isFile && !java.nio.file.Files.isSymbolicLink(f.toPath()) -> {
                        total += f.length()
                        if (total > MAX_COPY_BYTES) continue
                        out += ManifestEntry(rel, shaOf(f), f.length(), f.lastModified())
                    }
                }
            }
        }
        return out
    }

    fun shaOf(f: File): String? = runCatching {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    /** Create (or return) the branch copy of [targetDir] for [visitorConv]; writes the base manifest on create. */
    fun ensureBranch(context: Context, targetWire: String, targetDir: File, visitorConv: String): File {
        val dir = branchDir(context, targetWire, visitorConv)
        val manifest = manifestFile(dir)
        if (dir.isDirectory && manifest.isFile) return dir
        dir.parentFile?.mkdirs()
        val base = scan(targetDir)
        // Copy with java.io streams (host-side snapshot; links are skipped, never followed).
        for (e in base) {
            val src = File(targetDir, e.path)
            val dst = File(dir, e.path)
            dst.parentFile?.mkdirs()
            runCatching { src.inputStream().use { input -> dst.outputStream().use { input.copyTo(it) } } }
            dst.setLastModified(e.mtimeMs)
        }
        writeManifest(manifest, targetWire, visitorConv, base)
        appendJournal(context, targetWire, visitorConv,
            JSONObject().put("event", "branch_created").put("at", System.currentTimeMillis()).put("visitor", visitorConv))
        return dir
    }

    fun writeManifest(file: File, targetWire: String, visitorConv: String, entries: List<ManifestEntry>) {
        val arr = JSONArray()
        for (e in entries) {
            val o = JSONObject().put("path", e.path).put("size", e.size).put("mtimeMs", e.mtimeMs)
            if (e.sha256 != null) o.put("sha256", e.sha256)
            arr.put(o)
        }
        val root = JSONObject()
            .put("target", targetWire).put("visitor", visitorConv)
            .put("createdAtMs", System.currentTimeMillis()).put("entries", arr)
        runCatching {
            file.parentFile?.mkdirs()
            AtomicFiles.write(file, root.toString().toByteArray(Charsets.UTF_8), durable = true, temp = File(file.parentFile, file.name + ".tmp"))
        }
    }

    fun readManifest(file: File): Map<String, ManifestEntry>? {
        val raw = runCatching { file.readText() }.getOrNull() ?: return null
        val arr = runCatching { JSONObject(raw.trim()).optJSONArray("entries") }.getOrNull() ?: return null
        val out = linkedMapOf<String, ManifestEntry>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val p = o.optString("path").takeIf { it.isNotBlank() } ?: continue
            out[p] = ManifestEntry(p, if (o.has("sha256")) o.optString("sha256").ifBlank { null } else null, o.optLong("size"), o.optLong("mtimeMs"))
        }
        return out
    }

    /** Append one journal line to the owner workspace's handoff journal (gate-verified via the file gate at call sites that have it; plain append here). */
    fun appendJournal(context: Context, targetWire: String, visitorConv: String, event: JSONObject) {
        runCatching {
            val f = handoffJournal(context, targetWire, visitorConv)
            f.parentFile?.mkdirs()
            f.appendText(event.toString() + "\n", Charsets.UTF_8)
        }
    }

    fun journalEvents(context: Context, targetWire: String, visitorConv: String): List<JSONObject> {
        val f = handoffJournal(context, targetWire, visitorConv)
        if (!f.isFile) return emptyList()
        return runCatching {
            f.readLines(Charsets.UTF_8).mapNotNull { line ->
                runCatching { JSONObject(line.trim()) }.getOrNull()
            }
        }.getOrDefault(emptyList())
    }

    /** Branch dirs with a journal in [targetDir]'s handoffs (owner-visible branches ahead). */
    fun branchesAhead(context: Context, targetWire: String): List<String> {
        val dir = File(SandboxWorkspaceDirs.dirFor(context, targetWire), HANDOFFS_REL)
        val files = dir.listFiles() ?: return emptyList()
        return files.filter { it.name.endsWith(".jsonl") }.map { it.name.removeSuffix(".jsonl") }.sorted()
    }

    /** Diff branch vs base (added/modified/deleted relative to base). */
    fun diffBranch(branchDir: File): BranchDiff? {
        val base = readManifest(manifestFile(branchDir)) ?: return null
        val now = scan(branchDir).associateBy { it.path }
        val added = now.keys.filter { it !in base }
        val deleted = base.keys.filter { it !in now }
        val modified = now.entries.filter { (p, e) -> base[p]?.let { b -> b.sha256 != null && e.sha256 != null && b.sha256 != e.sha256 || (b.sha256 == null && (b.size != e.size || b.mtimeMs != e.mtimeMs)) } == true }.map { it.key }
        return BranchDiff(added.sorted(), modified.sorted(), deleted.sorted())
    }

    /**
     * 3-way merge of [branchDir] into [targetDir] against the base manifest.
     * Branch-only changes apply; paths the owner changed since base (and the
     * branch also changed) are conflicts — skipped and reported, never
     * overwritten. Returns the applied diff (+ conflicts).
     */
    fun mergeBranch(context: Context, targetWire: String, targetDir: File, visitorConv: String): BranchDiff? {
        val branchDir = branchDir(context, targetWire, visitorConv)
        val out = mergeBranchDirs(branchDir, targetDir) ?: return null
        appendJournal(context, targetWire, visitorConv,
            JSONObject().put("event", "merged").put("at", System.currentTimeMillis())
                .put("applied", out.modified.size).put("added", out.added.size).put("deleted", out.deleted.size).put("conflicts", out.conflicts.size))
        return out
    }

    /**
     * Directory-form 3-way merge (no Context): [branchDir]'s changes since its
     * base manifest applied into [targetDir]; paths both sides changed since
     * base are conflicts, skipped and reported (never overwritten). Rebases
     * the branch manifest to the post-merge owner state (conflicted paths
     * keep their branch content as the divergence).
     */
    fun mergeBranchDirs(branchDir: File, targetDir: File): BranchDiff? {
        val base = readManifest(manifestFile(branchDir)) ?: return null
        val branchNow = scan(branchDir).associateBy { it.path }
        val ownerNow = scan(targetDir).associateBy { it.path }
        val applied = mutableListOf<String>()
        val added = mutableListOf<String>()
        val deleted = mutableListOf<String>()
        val conflicts = mutableListOf<String>()
        fun same(a: ManifestEntry?, b: ManifestEntry?): Boolean = when {
            a == null && b == null -> true
            a == null || b == null -> false
            a.sha256 != null && b.sha256 != null -> a.sha256 == b.sha256
            else -> a.size == b.size && a.mtimeMs == b.mtimeMs
        }
        val paths = (base.keys + branchNow.keys + ownerNow.keys).toSortedSet()
        for (p in paths) {
            if (excluded(p)) continue
            val b = base[p]; val br = branchNow[p]; val ow = ownerNow[p]
            if (same(br, b)) continue // branch didn't touch it
            if (same(ow, b)) {
                // Owner untouched since base: apply branch state.
                if (br == null) {
                    File(targetDir, p).delete()
                    deleted += p
                } else {
                    val src = File(branchDir, p); val dst = File(targetDir, p)
                    dst.parentFile?.mkdirs()
                    runCatching { src.inputStream().use { input -> dst.outputStream().use { input.copyTo(it) } } }
                    dst.setLastModified(br.mtimeMs)
                    if (b == null) added += p else applied += p
                }
            } else if (!same(br, ow)) {
                conflicts += p // both changed differently since base: never overwrite
            }
        }
        // Rebase: the new base is the owner's post-merge state, so a second
        // view/merge only reports moves made after this one (conflicted paths
        // keep their branch content as the divergence).
        val postBase = scan(targetDir).associateBy { it.path }.toMutableMap()
        for (p in conflicts) {
            val e = branchNow[p]
            if (e != null) postBase[p] = e else postBase.remove(p)
        }
        writeManifest(manifestFile(branchDir), manifestIdentity(branchDir), "", postBase.values.toList())
        return BranchDiff(added.sorted(), applied.sorted(), deleted.sorted(), conflicts.sorted())
    }

    /** Target/visitor labels recorded in a branch manifest (informational; diff/merge key off paths). */
    private fun manifestIdentity(branchDir: File): String =
        runCatching {
            org.json.JSONObject(manifestFile(branchDir).readText()).optString("target")
        }.getOrDefault("")

    /** Discard a branch by directory (no Context): copy + manifest. Journals are Context-side. */
    fun discardBranchDir(branchDir: File) {
        runCatching { branchDir.deleteRecursively() }
        runCatching { manifestFile(branchDir).delete() }
    }

    /** Discard a branch: delete copy + manifest + journal. */
    fun discardBranch(context: Context, targetWire: String, visitorConv: String) {
        lockBranch(context, targetWire, visitorConv)
        runCatching { branchDir(context, targetWire, visitorConv).deleteRecursively() }
        runCatching { manifestFile(branchDir(context, targetWire, visitorConv)).delete() }
        runCatching { handoffJournal(context, targetWire, visitorConv).delete() }
    }

    private fun lockBranch(context: Context, targetWire: String, visitorConv: String) {
        appendJournal(context, targetWire, visitorConv,
            JSONObject().put("event", "discarding").put("at", System.currentTimeMillis()))
    }
}
