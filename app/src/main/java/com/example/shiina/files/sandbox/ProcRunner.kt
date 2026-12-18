package com.example.shiina.files.sandbox

import com.example.shiina.cap.OutputCollector
import com.example.shiina.core.cap.sandbox.SANDBOX_WORKSPACE_MAX_BYTES
import com.example.shiina.core.net.LocalHosts
import com.example.shiina.core.workspace.SandboxPaths
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.abs

// Shiina's ProcRunner (Apache-2.0); imports adapted for Shiina
// equivalents that already exist: OutputCollector (app cap/BlockingReads.kt,
// Shiina's own class copied earlier) and LocalHosts.NO_PROXY (core net).

/** Raw result of one process run; [timedOut] only means the Kotlin-side fallback deadline was reached. */
internal class ProcOutcome(val exitCode: Int, val output: ByteArray, val droppedBytes: Long, val timedOut: Boolean, val durationMs: Long)

/** Build the launcher + PRoot command line and environment variables. */
object ProcRunner {
    const val OUTPUT_LIMIT = 1 shl 20
    const val PATH = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
    /** When going through a proxy, local and LAN addresses still connect directly (same set as Shiina's own connections, see [LocalHosts]). */
    const val NO_PROXY = LocalHosts.NO_PROXY
    /** Format of explicitly appended environment variable names (same as the preset env destination). */
    private val ENV_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")
    /** Keys Shiina itself fills into the base allowlist; parsed environment must not override them. */
    private val RESERVED_ENV = setOf(
        "PROOT_LOADER", "PROOT_TMP_DIR", "HOME", "PATH", "LANG", "TMPDIR", "TZ",
        "SHIINA_BRIDGE", "SHIINA_TOKEN", "SHIINA_CONVERSATION", "TERM", "COLORTERM", "HISTFILE",
        "http_proxy", "https_proxy", "all_proxy", "no_proxy",
        "HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "NO_PROXY",
    )

    /** Names users/config may add to the sandbox environment: valid format, and not one of Shiina's own keys. */
    fun isAllowedEnvName(name: String): Boolean = ENV_NAME.matches(name) && name !in RESERVED_ENV

    /**
     * [cwd]: a relative path under `/workspace`; empty string means `/workspace`. [standIns]: stand-in filenames in `files/sandbox/proc/`,
     * each bound to /proc/<name>. For /dev only the devices listed in [ProotDevices] are bound (not the whole /dev; see there).
     * [timeoutSec] = 0 means no timeout; [pty] = true gives the command a pseudo-terminal (for the user terminal);
     * [ptySizePath] is a small file whose window size can be changed while running (contents "cols rows", read by shiinarun every 200ms).
     * [maxFileMb] is the per-file write limit for the command (RLIMIT_FSIZE), matching the workspace cap in Settings.
     */
    fun argv(
        dirs: SandboxDirs, workspace: File, cwd: String, timeoutSec: Int, network: Boolean, standIns: List<String>, command: List<String>,
        devices: List<String> = ProotDevices.bindArgs(),
        pty: Boolean = false, ptyCols: Int = 80, ptyRows: Int = 24, ptySizePath: File? = null,
        maxFileMb: Long = SANDBOX_WORKSPACE_MAX_BYTES shr 20,
    ): List<String> = buildList {
        add(dirs.lib("libshiinarun.so").path)
        if (timeoutSec > 0) addAll(listOf("--timeout", timeoutSec.toString()))
        addAll(listOf("--net", if (network) "on" else "off"))
        addAll(listOf("--max-file-mb", maxFileMb.toString()))
        if (pty) addAll(listOf("--pty", "--pty-cols", ptyCols.toString(), "--pty-rows", ptyRows.toString()))
        if (pty && ptySizePath != null) addAll(listOf("--pty-size", ptySizePath.path))
        add("--")
        add(dirs.lib("libproot.so").path)
        addAll(listOf("--kill-on-exit", "--link2symlink", "-0", "-r", dirs.rootfs.path))
        addAll(devices)
        addAll(listOf("-b", "/proc", "-b", "/sys"))
        for (s in standIns) addAll(listOf("-b", "${File(dirs.procStandIns, s).path}:/proc/$s"))
        // The home directory is outside the root filesystem ([SandboxDirs.ensureHome]); until it has been moved, do not bind it and keep using /root in the root filesystem
        if (Files.isDirectory(dirs.home.toPath(), LinkOption.NOFOLLOW_LINKS)) addAll(listOf("-b", "${dirs.home.path}:${SandboxPaths.HOME}"))
        addAll(
            listOf(
                "-b", "${workspace.path}:${SandboxPaths.WORKSPACE}",
                "-b", "${dirs.skills.path}:${SandboxPaths.SKILLS}",
                "-b", "${dirs.mcpCache.path}:${SandboxPaths.MCP_CACHE}",
                "-w", if (cwd.isEmpty()) SandboxPaths.WORKSPACE else "${SandboxPaths.WORKSPACE}/$cwd",
            ),
        )
        addAll(command)
    }

    /** Start with an empty environment and add only these; when the bridge is not open, do not set SHIINA_BRIDGE / SHIINA_TOKEN. With [pty], add TERM for the terminal and an empty history file. */
    fun env(
        dirs: SandboxDirs, bridgeName: String?, token: String?, conversationId: String,
        /** The container's network proxy; empty string means none. Callers pass empty when networking is not allowed. */
        proxy: String = "",
        pty: Boolean = false,
        /** Explicit environment parsed out (stdio secrets enter the process here); append only, never override base entries, keys/values validated. */
        extra: Map<String, String> = emptyMap(),
    ): Map<String, String> = buildMap {
        put("PROOT_LOADER", dirs.lib("libproot_loader.so").path)
        put("PROOT_TMP_DIR", dirs.tmp.path)
        put("HOME", SandboxPaths.HOME)
        put("PATH", PATH)
        put("LANG", "C.UTF-8")
        put("TMPDIR", "/tmp")
        // Read the phone's current time zone on every start; Alpine's libc does not read Android's system time zone.
        put("TZ", timezone())
        bridgeName?.let { put("SHIINA_BRIDGE", it) }
        token?.let { put("SHIINA_TOKEN", it) }
        put("SHIINA_CONVERSATION", conversationId)
        if (pty) {
            put("TERM", "xterm-256color")
            // The terminal renders 24-bit colour (SGR 38;2/48;2), so say
            // so: truecolour apps otherwise downgrade or stay monochrome.
            put("COLORTERM", "truecolor")
            // The App manages shell history in memory; do not write entered commands (which may contain secrets) into the rootfs.
            put("HISTFILE", "/dev/null")
        }
        // The proxy is only for commands inside the container: common tools recognize these variables (some only uppercase); local addresses bypass the proxy
        if (proxy.isNotBlank()) {
            for (name in listOf("http_proxy", "https_proxy", "all_proxy")) {
                put(name, proxy)
                put(name.uppercase(), proxy)
            }
            put("no_proxy", NO_PROXY)
            put("NO_PROXY", NO_PROXY)
        }
        // The parsed explicit environment is only appended on top of the allowlist and overrides no base entry; secret values never enter argv or logs.
        extra.forEach { (name, value) ->
            require(isAllowedEnvName(name)) { "Invalid environment variable name" }
            require(!value.contains('\u0000')) { "Environment values cannot contain NUL" }
            put(name, value)
        }
    }

    /**
     * Write the phone time zone as TZ inside the sandbox. Region names (e.g. Asia/Shanghai) are passed through unchanged, resolved by the runtime's tzdata, preserving historical offsets and DST;
     * fixed offsets (e.g. GMT+08:00) cannot be passed through: POSIX TZ signs are inverted. Whole-hour offsets become tzdata names like Etc/GMT-8,
     * others are written in POSIX form `<+0545>-05:45`; use UTC when the time zone cannot be read.
     */
    internal fun timezone(zone: () -> ZoneId = ZoneId::systemDefault): String {
        val z = runCatching(zone).getOrNull() ?: return "UTC"
        val fixed = z as? ZoneOffset ?: z.id.takeIf { it.startsWith("GMT") || it.startsWith("UT") }?.let { z.normalized() as? ZoneOffset }
        val s = fixed?.totalSeconds ?: return z.id
        if (s == 0) return "UTC"
        if (s % 3600 == 0 && s / 3600 in -12..14) return "Etc/GMT" + (if (s > 0) "-" else "+") + abs(s / 3600)
        val a = abs(s)
        val hm = String.format(Locale.ROOT, "%02d%02d", a / 3600, a / 60 % 60)
        val posix = String.format(Locale.ROOT, "%02d:%02d", a / 3600, a / 60 % 60) +
            (if (a % 60 != 0) String.format(Locale.ROOT, ":%02d", a % 60) else "")
        return if (s > 0) "<+$hm>-$posix" else "<-$hm>$posix"
    }

    /** Read to end of stream; result is in [OutputCollector]. */
    internal fun collect(input: InputStream, limit: Int = OUTPUT_LIMIT): Pair<ByteArray, Long> =
        OutputCollector(limit).apply { drain(input) }.snapshot()
}
