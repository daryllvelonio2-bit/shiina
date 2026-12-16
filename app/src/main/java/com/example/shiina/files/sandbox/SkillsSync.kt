package com.example.shiina.files.sandbox

import com.example.shiina.core.cap.sandbox.RootfsExtractor
import com.example.shiina.core.learn.knowledge.GuideCatalog
import com.example.shiina.core.workspace.SandboxError
import com.example.shiina.core.workspace.SandboxPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest

// Shiina's SkillsSync (Apache-2.0). GuideCatalog.loadBundled() exists
// in Shiina :core with the same scriptFiles() contract, so logic is verbatim
// apart from packages. Shiina gaps kept as (empty-by-default) seams, exactly
// Shiina's own hooks: [imported] (personal/imported skills mirror — nothing in
// Shiina feeds it yet, so only bundled skills sync) and [extraForTests].

/**
 * Sync the skill scripts bundled with the App (the manifest plus the files it lists) to `files/sandbox/skills/`; inside the sandbox that is `/opt/shiina/skills`.
 * This directory is writable from inside the sandbox (PRoot bindings are writable), so every time verify against what is actually on disk: leave it alone only when identical to the bundled copy;
 * when files are extra, missing, modified, or non-regular files such as links appear, write a fresh copy alongside first, then swap it in whole.
 *
 * Parallel tasks: sync is serialised by [lock]; at the moment the directory is swapped, a script starting in another task may find no file and error (reported as-is),
 * while an interpreter already running has long since read the script in and is unaffected. run_bundled_script re-verifies byte for byte before running ([matches]).
 */
object SkillsSync {
    private val lock = Mutex()
    private val packaged by lazy { GuideCatalog.loadBundled().scriptFiles() }

    /** For real-device tests only: temporarily add a test skill. Production code never sets it. */
    @Volatile var extraForTests: Map<String, ByteArray> = emptyMap()

    /** Files of standard skills the user imported (in use, on trial) to place in `imported/<name>/`; Shiina has not wired up personal-skill storage yet, so empty by default. */
    @Volatile var imported: () -> Map<String, ByteArray> = { emptyMap() }

    val bundled: Map<String, ByteArray> get() {
        val extra = runCatching(imported).getOrDefault(emptyMap())
        return if (extraForTests.isEmpty() && extra.isEmpty()) packaged else packaged + extra + extraForTests
    }

    /**
     * Mutually exclusive with install and reset via [SandboxDirs.tree] (this step of the install runs under the permission the install holds); [proceed] checks again after acquiring permission:
     * if the runtime was reset while waiting (no longer ready), do not write, lest a skills directory be created in a just-emptied directory.
     */
    suspend fun sync(dirs: SandboxDirs, files: Map<String, ByteArray> = bundled, proceed: () -> Boolean = { true }) = dirs.tree.shared { lock.withLock {
        withContext(Dispatchers.IO) {
            if (!proceed()) return@withContext
            if (onDisk(dirs)?.let(::hashOf) == hashOf(files)) return@withContext
            val staging = File(dirs.root, "skills.new")
            RootfsExtractor.deleteTree(staging)
            staging.mkdirs()
            for ((rel, bytes) in files) {
                // Paths come from the bundled manifest; still resolve them by the rules, so they cannot write outside the directory
                val f = SandboxPaths.resolveHost(staging, rel) ?: continue
                f.parentFile?.mkdirs()
                f.writeBytes(bytes)
            }
            // The skills directory is writable from the sandbox: delete the whole tree by handle, do not follow a directory swapped for a link midway
            dirs.gate.deleteTree(dirs.root, dirs.skills.name)
            check(staging.renameTo(dirs.skills)) { "could not move synced skills into place" }
            // Old versions are recognised by a marker file, no longer used
            File(dirs.root, "skills.sha256").delete()
        }
    } }

    /** [rel] on disk (read via the gate, not following links) is byte-identical to the bundled [expected]. */
    internal fun matches(dirs: SandboxDirs, rel: String, expected: ByteArray): Boolean = try {
        dirs.gate.openRead(dirs.skills, rel).use { g -> g.size == expected.size.toLong() && g.read(0, expected.size).contentEquals(expected) }
    } catch (e: SandboxError) {
        false
    } catch (e: IOException) {
        false
    }

    /** Every file in the directory (relative path -> content); null when there are links, special files, oversized or unreadable files (all treated as inconsistent). Listing is only to find names; contents are read via the gate. */
    private fun onDisk(dirs: SandboxDirs): Map<String, ByteArray>? {
        val base = dirs.skills.toPath()
        if (!Files.isDirectory(base, LinkOption.NOFOLLOW_LINKS)) return null
        val out = HashMap<String, ByteArray>()
        var total = 0L
        return try {
            Files.walk(base).use { paths ->
                for (p in paths) {
                    if (p == base || Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) continue
                    if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) return null
                    val rel = base.relativize(p).joinToString("/")
                    out[rel] = dirs.gate.openRead(dirs.skills, rel).use { g ->
                        total += g.size
                        if (total > MAX_ON_DISK) return null
                        g.read(0, g.size.toInt())
                    }
                }
            }
            out
        } catch (e: SandboxError) {
            null
        } catch (e: IOException) {
            null
        } catch (e: java.io.UncheckedIOException) {
            null
        }
    }

    /** Bundled skill scripts plus imported skills (at most 10 MB each) are far below this; oversized files stuffed into the sandbox are not read into memory and are treated as inconsistent and re-synced directly. */
    private const val MAX_ON_DISK = 256L shl 20

    internal fun hashOf(files: Map<String, ByteArray>): String {
        val md = MessageDigest.getInstance("SHA-256")
        for ((rel, bytes) in files.toSortedMap()) {
            md.update(rel.toByteArray(Charsets.UTF_8)); md.update(0)
            md.update(bytes.size.toString().toByteArray()); md.update(0)
            md.update(bytes)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
