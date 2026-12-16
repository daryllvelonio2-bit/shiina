package com.example.shiina.core.workspace

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.util.UUID

/**
 * All host-side file traffic in and out of sandbox directories (workspace, skills directory, root filesystem) passes through this gate.
 *
 * Commands inside the sandbox run as the same user as Shiina and can swap files or directories for symlinks, hardlinks, or FIFOs at any time, so "check by path, then use by path"
 * cannot stop them. Here every segment is opened relative to the previous segment's already-open directory handle without following links; the final file is opened once and verified on its handle
 * (actual location still under the root, a regular file, exactly one hardlink), and all later reads/writes use that same handle. Deletion verifies the same way first.
 *
 * [rel] is a relative path under the root (`/`-separated); `..` and NUL bytes always count as escapes. Errors throw [SandboxError] with no host paths in messages.
 */
class WorkspaceFileGate(private val sys: FdSys) {

    /** Read: a regular file with exactly one hardlink; when [under] is given, the file must sit directly in `<root>/<under>/`. */
    fun openRead(root: File, rel: String, under: String? = null): GatedFile = open(root, rel, under, OpenHow.READ, createDirs = false)

    /** Create new (existing same name reports file_exists, never overwrites); missing directories (including the root itself) are created segment by segment. */
    fun createNew(root: File, rel: String, under: String? = null): GatedFile = open(root, rel, under, OpenHow.CREATE_NEW, createDirs = true)

    /** Write: create when absent; existing files are verified before truncation ([append] appends), so truncation never reaches a linked-in other file. */
    fun openWrite(root: File, rel: String, append: Boolean): GatedFile {
        val g = open(root, rel, null, if (append) OpenHow.APPEND else OpenHow.WRITE, createDirs = true)
        if (!append) try { g.truncate() } catch (e: IOException) { g.close(); throw e }
        return g
    }

    /** Create [name] anew in `<root>/<dir>/`; on collision try "name (2).ext" and so on, at most [max] attempts. Returns the actual name and handle. */
    fun createNumbered(root: File, dir: String, name: String, max: Int = 999): Pair<String, GatedFile> {
        for (n in 1..max) {
            val candidate = numbered(name, n)
            try {
                return candidate to createNew(root, "$dir/$candidate", under = dir)
            } catch (e: SandboxError) {
                if (e.code != FILE_EXISTS) throw e
            }
        }
        throw SandboxError(FILE_EXISTS, "Too many files with this name.", recoverable = true)
    }

    /** Delete only after verifying it is a regular file. */
    fun delete(root: File, rel: String, under: String? = null) {
        open(root, rel, under, OpenHow.READ, createDirs = false).use { it.delete() }
    }

    /** Create the directory (segment by segment, without following links). */
    fun mkdirs(root: File, rel: String) {
        anchored(root, segments(rel), create = true) { _, _ -> }
    }

    /** Names in the directory; empty when the directory does not exist. */
    fun list(root: File, rel: String): List<String> = try {
        anchored(root, segments(rel), create = false) { _, d -> sys.list(d) }
    } catch (e: SandboxError) {
        if (e.code == FILE_NOT_FOUND) emptyList() else throw e
    }

    /**
     * Replace [rel] wholesale: write a fresh copy in the same directory, then rename it over. A prior link, FIFO, or hardlink entry is simply replaced, never written through.
     */
    fun replace(root: File, rel: String, bytes: ByteArray, mode: Int = 420 /* 0644 */) {
        val segs = segments(rel)
        if (segs.isEmpty()) throw outside()
        anchored(root, segs.dropLast(1), create = true) { rootReal, dir ->
            val tmp = ".shiina-new-" + UUID.randomUUID()
            val f = file(dir, tmp, OpenHow.CREATE_NEW)
            try {
                f.use {
                    verify(it, rootReal, dir, tmp)
                    val buf = ByteBuffer.wrap(bytes)
                    while (buf.hasRemaining()) it.channel().write(buf)
                    sys.chmod(it, mode)
                }
                sys.rename(dir, tmp, segs.last())
            } catch (e: Exception) {
                runCatching { sys.remove(dir, tmp) }
                throw e
            }
        }
    }

    /** Make [rel] a symlink to [target] (no-op if it already is one); the previous entry is replaced wholesale. */
    fun symlink(root: File, rel: String, target: String) {
        val segs = segments(rel)
        if (segs.isEmpty()) throw outside()
        anchored(root, segs.dropLast(1), create = true) { _, dir ->
            if (sys.readlink(dir, segs.last()) == target) return@anchored
            val tmp = ".shiina-link-" + UUID.randomUUID()
            sys.symlink(dir, tmp, target)
            try { sys.rename(dir, tmp, segs.last()) } catch (e: Exception) { runCatching { sys.remove(dir, tmp) }; throw e }
        }
    }

    /**
     * Delete the whole `<root>/<rel>` tree: each level opens relative to the parent level's handle without following links; links delete only themselves.
     * Directories swapped for links mid-deletion are never followed. Read-only directories are made writable first.
     */
    fun deleteTree(root: File, rel: String) {
        val segs = segments(rel)
        if (segs.isEmpty()) throw outside()
        try {
            anchored(root, segs.dropLast(1), create = false) { rootReal, dir -> removeEntry(dir, segs.last(), rootReal, 0) }
        } catch (e: SandboxError) {
            if (e.code != FILE_NOT_FOUND) throw e
        }
    }

    private fun removeEntry(dir: OpenFd, name: String, rootReal: String, depth: Int) {
        val st = sys.lstat(dir, name) ?: return
        if (st.kind == FdStat.Kind.DIR) {
            if (depth > MAX_DEPTH) throw IOException("directory tree too deep to delete")
            // Before opening, make the directory writable by name (no open, no link following): read-only directories can then be opened and deleted instead of failing on EACCES (#629).
            runCatching { sys.chmodAt(dir, name, 448 /* 0700 */) }
            val sub = try { sys.openDir(dir, name, create = false) } catch (e: FdSysException) { null }
            if (sub != null) sub.use {
                // Entries moved outside the root mid-deletion are not followed for deletion
                if (!inside(it.realPath(), rootReal)) return
                runCatching { sys.chmod(it, 448 /* 0700 */) }
                for (child in sys.list(it)) removeEntry(it, child, rootReal, depth + 1)
            }
        }
        try { sys.remove(dir, name) } catch (e: FdSysException) { if (e.kind != FdSysException.Kind.NOT_FOUND) throw e }
    }

    private fun open(root: File, rel: String, under: String?, how: OpenHow, createDirs: Boolean): GatedFile {
        val segs = segments(rel)
        if (segs.isEmpty()) throw notAFile()
        if (under != null && segs.dropLast(1) != segments(under)) throw outside()
        val rootFd = openRoot(root, createDirs)
        val rootReal: String
        val dir: OpenFd
        try {
            rootReal = rootFd.realPath()
            dir = walk(rootFd, segs.dropLast(1), createDirs)
        } catch (e: Exception) {
            rootFd.close()
            throw e
        }
        // Afterwards GatedFile closes dir; when dir is not the root itself, the root handle is closed here
        if (dir !== rootFd) rootFd.close()
        try {
            if (under != null && dir.realPath() != rootReal.trimEnd('/') + "/" + segments(under).joinToString("/")) throw outside()
            val f = file(dir, segs.last(), how)
            try {
                return GatedFile(sys, dir, f, segs.last(), verify(f, rootReal, dir, segs.last()))
            } catch (e: Exception) {
                f.close()
                throw e
            }
        } catch (e: Exception) {
            dir.close()
            throw e
        }
    }

    /** Root handle -> open segment by segment to the directory [segs] points at; intermediate handles close after use. */
    private fun walk(rootFd: OpenFd, segs: List<String>, create: Boolean): OpenFd {
        var cur = rootFd
        for (s in segs) {
            val next = try { sys.openDir(cur, s, create) } catch (e: FdSysException) {
                if (cur !== rootFd) cur.close()
                throw map(e, dirStep = true)
            }
            if (cur !== rootFd) cur.close()
            cur = next
        }
        return cur
    }

    private fun <T> anchored(root: File, segs: List<String>, create: Boolean, block: (String, OpenFd) -> T): T {
        val rootFd = openRoot(root, create)
        try {
            val rootReal = rootFd.realPath()
            val dir = walk(rootFd, segs, create)
            try {
                if (!inside(dir.realPath(), rootReal) && dir !== rootFd) throw outside()
                return block(rootReal, dir)
            } finally {
                if (dir !== rootFd) dir.close()
            }
        } finally {
            rootFd.close()
        }
    }

    /** Open the root directory; with [create], create it first if missing (the root is a host-given path outside the sandbox). */
    private fun openRoot(root: File, create: Boolean): OpenFd {
        if (create) root.mkdirs()
        return try { sys.openRoot(root) } catch (e: FdSysException) { throw map(e, dirStep = true) }
    }

    private fun file(dir: OpenFd, name: String, how: OpenHow): OpenFd =
        try { sys.openFile(dir, name, how) } catch (e: FdSysException) { throw map(e, dirStep = false) }

    /** Verify on the handle: actual location is that name in that directory under the root; a regular file; exactly one hardlink. */
    private fun verify(f: OpenFd, rootReal: String, dir: OpenFd, name: String): FdStat {
        val real = f.realPath()
        if (!inside(real, rootReal) || real != dir.realPath().trimEnd('/') + "/" + name) throw outside()
        val st = f.stat()
        if (st.kind != FdStat.Kind.FILE) throw notAFile()
        if (st.nlink != 1L) throw SandboxError(LINKED_FILE, "The file has more than one hard link, so Shiina does not use it; copy it (cp) and use the copy.", recoverable = true)
        return st
    }

    private fun map(e: FdSysException, dirStep: Boolean): SandboxError = when (e.kind) {
        FdSysException.Kind.NOT_FOUND -> SandboxError(FILE_NOT_FOUND, "The file does not exist.", recoverable = true)
        FdSysException.Kind.EXISTS -> SandboxError(FILE_EXISTS, "A file with this name already exists.", recoverable = true)
        FdSysException.Kind.NOT_DIR -> SandboxError(FILE_NOT_FOUND, "A folder on this path is not a folder.", recoverable = true)
        FdSysException.Kind.LINK ->
            if (dirStep) SandboxError(NOT_A_FILE, "A folder on this path is a link; Shiina's file tools do not follow links. Use the real path.", recoverable = true)
            else notAFile()
        FdSysException.Kind.NOT_FILE -> notAFile()
    }

    private fun outside() = SandboxError(OUTSIDE, "The file is outside the allowed folder.", recoverable = true)
    private fun notAFile() = SandboxError(NOT_A_FILE, "Not a regular file (a directory, link or special file).", recoverable = true)

    companion object {
        const val FILE_NOT_FOUND = "file_not_found"
        const val FILE_EXISTS = "file_exists"
        const val NOT_A_FILE = "not_a_file"
        const val LINKED_FILE = "linked_file"
        const val OUTSIDE = "path_outside_workspace"
        private const val MAX_DEPTH = 256

        /** Segments under the root; `..` and NUL bytes are escapes. */
        fun segments(rel: String): List<String> {
            if ('\u0000' in rel) throw SandboxError(OUTSIDE, "The path is not allowed.", recoverable = true)
            return rel.split('/').filter { it.isNotEmpty() && it != "." }.onEach {
                if (it == "..") throw SandboxError(OUTSIDE, "The path is not allowed.", recoverable = true)
            }
        }

        /** "a.csv" -> "a (2).csv"; without an extension, append directly at the end. */
        fun numbered(name: String, n: Int): String {
            if (n <= 1) return name
            val dot = name.lastIndexOf('.')
            return if (dot > 0) "${name.substring(0, dot)} ($n)${name.substring(dot)}" else "$name ($n)"
        }

        internal fun inside(path: String, root: String): Boolean = path == root || path.startsWith(root.trimEnd('/') + "/")
    }
}

/** A file verified by [WorkspaceFileGate]; all reads/writes use this handle. [stat] is from verification time. */
class GatedFile internal constructor(
    private val sys: FdSys,
    private val dir: OpenFd,
    private val fd: OpenFd,
    val name: String,
    val stat: FdStat,
) : Closeable {
    val size: Long get() = stat.size

    fun channel() = fd.channel()

    /** Read from the start (or current position); closing the stream does not close the handle. */
    fun input(): InputStream = object : java.io.FilterInputStream(Channels.newInputStream(fd.channel())) { override fun close() = Unit }

    fun output(): OutputStream = object : java.io.FilterOutputStream(Channels.newOutputStream(fd.channel())) {
        override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
        override fun close() = flush()
    }

    /** Read at most [len] bytes from [offset], up to end of file. */
    fun read(offset: Long, len: Int): ByteArray {
        val buf = ByteBuffer.allocate(len)
        var pos = offset
        while (buf.hasRemaining()) {
            val n = fd.channel().read(buf, pos)
            if (n < 0) break
            pos += n
        }
        return buf.array().copyOf(buf.position())
    }

    fun write(bytes: ByteArray) {
        val buf = ByteBuffer.wrap(bytes)
        while (buf.hasRemaining()) fd.channel().write(buf)
    }

    fun currentSize(): Long = fd.channel().size()

    internal fun truncate() = fd.truncate(0)

    /** Delete this file only when the directory entry still names the same file (device+inode); if replaced, leave it alone. */
    fun delete() {
        val now = sys.lstat(dir, name) ?: return
        if (now.dev != stat.dev || now.ino != stat.ino || now.kind != FdStat.Kind.FILE) return
        try { sys.remove(dir, name) } catch (e: FdSysException) { if (e.kind != FdSysException.Kind.NOT_FOUND) throw e }
    }

    override fun close() {
        runCatching { fd.close() }
        runCatching { dir.close() }
    }
}
