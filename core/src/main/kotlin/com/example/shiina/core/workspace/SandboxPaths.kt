package com.example.shiina.core.workspace

import java.io.File
import java.nio.file.Files

/** The model only sees paths inside the sandbox; this normalizes them and detects escapes. */
object SandboxPaths {
    const val WORKSPACE = "/workspace"
    const val SKILLS = "/opt/shiina/skills"
    /** MCP package cache shared across workspaces and writable from the sandbox (written only via bind mount by commands; excluded from the normalize/isWritable bridge sharing). */
    const val MCP_CACHE = "/opt/shiina/mcp-cache"
    /** User home directory: kept outside the root filesystem on the host and preserved across runtime switches (see SandboxDirs.home in app). */
    const val HOME = "/root"

    /** A single file name: no path separators, control characters, format characters (bidi overrides, zero-width, etc., which can make the displayed name differ from the actual one), or line/paragraph separators. */
    fun plainName(n: String): Boolean =
        n.isNotEmpty() && '/' !in n && '\\' !in n && n != "." && n != ".." &&
            n.codePoints().noneMatch(::hiddenChar)

    /** Control characters, format characters (Cf), and U+2028/U+2029. */
    fun hiddenChar(cp: Int): Boolean =
        Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT.toInt() || cp == 0x2028 || cp == 0x2029

    /** Relative paths resolve against [cwd]; null when the normalized path is under neither [WORKSPACE] nor [SKILLS]. */
    fun normalize(path: String, cwd: String = WORKSPACE): String? {
        if (path.isEmpty() || '\u0000' in path) return null
        val parts = ArrayDeque<String>()
        for (seg in (if (path.startsWith("/")) path else "$cwd/$path").split('/')) when (seg) {
            "", "." -> Unit
            ".." -> parts.removeLastOrNull() ?: return null
            else -> parts.addLast(seg)
        }
        val n = "/" + parts.joinToString("/")
        return n.takeIf { under(it, WORKSPACE) || under(it, SKILLS) }
    }

    /** Only the workspace is writable; the skills directory is read-only. */
    fun isWritable(normalized: String): Boolean = under(normalized, WORKSPACE)

    /**
     * [sandboxRel] under [root]; check symlinks segment by segment: any pointing outside [root], or with a nonexistent target (destination unknowable), yields null;
     * the final canonicalFile must also remain under [root].
     */
    fun resolveHost(root: File, sandboxRel: String): File? {
        val base = root.canonicalFile
        var cur = base
        for (seg in sandboxRel.split('/')) {
            if (seg.isEmpty() || seg == ".") continue
            if (seg == "..") return null
            cur = File(cur, seg)
            val p = cur.toPath()
            if (Files.isSymbolicLink(p)) {
                if (!Files.exists(p)) return null
                cur = cur.canonicalFile
                if (!inside(cur, base)) return null
            }
        }
        return cur.canonicalFile.takeIf { inside(it, base) }
    }

    private fun under(p: String, root: String) = p == root || p.startsWith("$root/")
    private fun inside(f: File, base: File) = f == base || f.path.startsWith(base.path + File.separator)
}
