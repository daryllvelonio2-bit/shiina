package com.example.shiina.files.sandbox

import android.content.Context
import com.example.shiina.core.cap.sandbox.SandboxPort
import com.example.shiina.core.cap.sandbox.SandboxProcess
import com.example.shiina.core.cap.sandbox.SandboxStatus
import com.example.shiina.files.SandboxPortImpl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.InputStreamReader

/** Free-tier requests failed before they started: no sandbox, no CLI, no forwarder. */
class ZenFreeUnavailable(message: String) : Exception(message)

/**
 * User-visible setup state for the Free provider's sandbox CLI: where the
 * automatic first-use install (and the "Downloading resources…" popup shown
 * when the user selects Free) is. [Idle] until the first start,
 * [Downloading] while the sandbox runtime prepares and/or the CLI installs,
 * [Ready] once the forwarder is up and the CLI is present, [Failed] when
 * setup threw (the next attempt retries the same install).
 */
enum class FreeSetupState { Idle, Downloading, Ready, Failed }

/**
 * The in-sandbox Bun forwarder for Zen's free tier — Luna's proven method, run inside
 * Shiina's Linux sandbox instead of as a desktop sidecar.
 *
 * Zen's free-tier gate fingerprint-checks the client's TLS stack and only answers
 * requests carried by the official OpenCode client's Bun/BoringSSL stack, with the
 * official system-prompt shape (core `ZenFreePrompt` builds that part). So instead of
 * calling Zen from OkHttp, this spawns ONE persistent loopback forwarder inside the
 * sandbox via `BUN_BE_BUN=1 <opencode> -e <script>`: it listens on 127.0.0.1, gzips the
 * incoming JSON body, and forwards it (official-client headers intact) to
 * `https://opencode.ai/inference/openai/v1/chat/completions`. The app then POSTs to the
 * loopback port exactly like any OpenAI-compatible endpoint, and its own agent loop,
 * tools, and streaming stay in control.
 *
 * The forwarder needs the CLI binary inside the sandbox (it borrows its Bun
 * runtime; the bundled rootfs does not ship one). First use installs it
 * automatically: [installCli] downloads one pinned, SHA-256-verified package
 * tarball (see [CLI_PACKAGE_SHA256]) into `~/.opencode/bin` — selecting Free
 * in Settings triggers the same install behind a "Downloading resources…"
 * popup. Failures throw [ZenFreeUnavailable] with a plain reason; nothing is
 * faked. The forwarder process is tied to the sandbox tree lease, so it dies
 * with the sandbox/app rather than outliving them.
 */
object ZenFreeTransport {

    /** Dedicated workspace for the forwarder process; commands run with cwd `/workspace`. */
    private const val WORKSPACE = "zenfree"

    /** Header carrying the per-launch bearer secret to the forwarder (IMP-122). */
    const val SECRET_HEADER = "x-shiina-zen-secret"

    /** Env var carrying the secret into the sandbox forwarder process (IMP-122). */
    private const val SECRET_ENV = "SHIINA_ZEN_SECRET"

    /** Only upstream this forwarder may proxy to (IMP-122 allowlist). */
    const val ALLOWED_TARGET_PREFIX = "https://opencode.ai/"

    /** Default Zen free-tier inference endpoint in the forwarder. */
    const val DEFAULT_TARGET = "https://opencode.ai/inference/openai/v1/chat/completions"

    /**
     * Validate a requested proxy target against the allowlist (IMP-122):
     * must be an https URL on `opencode.ai` (optionally a subdomain). Anything
     * else — loopback, LAN, metadata, a foreign host, a non-https scheme — is
     * refused so the loopback proxy cannot be used as an SSRF relay.
     */
    fun targetAllowed(target: String?): Boolean {
        if (target.isNullOrBlank()) return true // default target is allowed
        val t = target.trim()
        if (!t.startsWith("https://", ignoreCase = true)) return false
        val host = t.substringAfter("://").substringBefore('/').substringBefore(':').substringBefore('?')
            .lowercase().trimEnd('.')
        return host == "opencode.ai" || host.endsWith(".opencode.ai")
    }

    /** Constant-time-ish equality for the bearer check (lengths differ first). */
    fun secretMatches(provided: String?, expected: String?): Boolean {
        if (provided == null || expected == null || provided.isEmpty() || expected.isEmpty()) return false
        if (provided.length != expected.length) return false
        var diff = 0
        for (i in provided.indices) diff = diff or (provided[i].code xor expected[i].code)
        return diff == 0
    }

    /** Fresh per-launch bearer secret: 256 bits from [java.security.SecureRandom], hex. */
    fun newSecret(): String {
        val bytes = ByteArray(32)
        java.security.SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** Loopback base the OpenAI-compatible delegate POSTs `/chat/completions` to. */
    fun loopbackBaseUrl(port: Int): String = "http://127.0.0.1:$port/v1"

    private val lock = Mutex()

    private val drainScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var sandbox: SandboxPort? = null

    @Volatile
    private var process: SandboxProcess? = null

    @Volatile
    private var port: Int? = null

    /** Job draining the live forwarder's stderr (IMP-122); cancelled on restart. */
    @Volatile
    private var activeStderrDrain: kotlinx.coroutines.Job? = null

    @Volatile
    private var opencodePath: String? = null

    @Volatile
    private var gitRepo: Boolean = false

    /**
     * Per-launch bearer secret for the loopback forwarder (IMP-122): minted
     * when the forwarder starts, passed to it via env, and sent by
     * [ZenFreeModel] on every request. Regenerated on every (re)start, so a
     * new port always implies a new secret. Null while no forwarder runs.
     */
    @Volatile
    var activeSecret: String? = null
        private set

    /**
     * User-visible download state for the Free provider: null when nothing is
     * downloading, otherwise the plain line to show ("Downloading resources…").
     * Set while the sandbox runtime prepares and while the CLI installs;
     * cleared once the forwarder is up or startup fails. Never carries the
     * CLI binary name (visuals say "resources"/"sandbox" only).
     */
    private val _downloadState = MutableStateFlow<String?>(null)
    val downloadState: StateFlow<String?> = _downloadState.asStateFlow()

    /**
     * Popup/row state for the automatic install: [FreeSetupState.Idle] until
     * the first start, then [FreeSetupState.Downloading] while
     * [ensureStarted] prepares the sandbox / installs the CLI, ending at
     * [FreeSetupState.Ready] or [FreeSetupState.Failed]. The popup shown when
     * the user selects Free keys off this flow.
     */
    private val _setupState = MutableStateFlow(FreeSetupState.Idle)
    val setupState: StateFlow<FreeSetupState> = _setupState.asStateFlow()

    /** Whether the sandbox CLI is already present (checked on the last transport start). */
    @Volatile
    var cliPresent: Boolean = false
        private set

    /** Whether `/workspace` inside the sandbox is a git checkout (detected at start). */
    fun isGitRepo(): Boolean = gitRepo

    /** Bind the application context once (Application.onCreate, and lazily from the factory). */
    fun bind(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
        }
    }

    /**
     * The forwarder's loopback base URL, starting (or restarting) the sidecar when needed.
     * Throws [ZenFreeUnavailable] with a plain reason when the sandbox is not ready,
     * networking is off, or the sandbox CLI cannot be installed.
     *
     * First use downloads automatically: a missing Linux runtime is prepared and a
     * missing CLI binary is installed in the sandbox (progress in [downloadState]),
     * so the caller never shows install instructions.
     */
    suspend fun ensureStarted(): String = lock.withLock {
        val ctx = appContext
            ?: run {
                _setupState.value = FreeSetupState.Failed
                throw ZenFreeUnavailable("Free is not ready yet. Open Settings › Model › Providers and tap Free again.")
            }
        val box = sandbox ?: SandboxPortImpl(ctx).also { sandbox = it }

        _downloadState.value = "Downloading resources…"
        _setupState.value = FreeSetupState.Downloading
        try {
            ensureReadyAndCli(box)
        } catch (e: ZenFreeUnavailable) {
            _downloadState.value = null
            _setupState.value = FreeSetupState.Failed
            throw e
        } catch (e: Exception) {
            _downloadState.value = null
            _setupState.value = FreeSetupState.Failed
            throw ZenFreeUnavailable("Could not set up the sandbox for Free: ${e.message ?: e.javaClass.simpleName}")
        }

        val live = process
        if (live != null && port != null && activeSecret != null && live.awaitExit(0L) == null) {
            _downloadState.value = null
            _setupState.value = FreeSetupState.Ready
            return loopbackBaseUrl(port!!)
        }
        runCatching { live?.close() }
        activeStderrDrain?.cancel()
        activeStderrDrain = null
        process = null
        port = null
        activeSecret = null

        val binary = opencodePath
            ?: run {
                _downloadState.value = null
                _setupState.value = FreeSetupState.Failed
                throw ZenFreeUnavailable("Free could not start in the sandbox. Try again in a moment.")
            }

        // Per-launch secret (IMP-122): the forwarder refuses every request
        // without it, so no other app on this device can use the loopback
        // port as an unauthenticated SSRF proxy.
        val secret = newSecret()
        val started = try {
            box.openProcess(
                workspace = WORKSPACE,
                argv = listOf(binary, "-e", FORWARDER_SCRIPT),
                cwd = null,
                environment = mapOf("BUN_BE_BUN" to "1", SECRET_ENV to secret),
            )
        } catch (e: Exception) {
            _downloadState.value = null
            _setupState.value = FreeSetupState.Failed
            throw ZenFreeUnavailable("Could not start Free in the sandbox: ${e.message ?: e.javaClass.simpleName}")
        }

        val boundPort = withTimeoutOrNull(STARTUP_TIMEOUT_MS) {
            withContext(Dispatchers.IO) {
                val reader = BufferedReader(InputStreamReader(started.stdout))
                var found: Int? = null
                var lines = 0
                while (found == null && lines < MAX_STARTUP_LINES) {
                    val line = reader.readLine() ?: break
                    lines++
                    if (line.startsWith("PORT=")) {
                        found = line.removePrefix("PORT=").trim().toIntOrNull()
                    }
                }
                // Keep draining so the sidecar never blocks on a full stdout pipe.
                drainScope.launch { runCatching { reader.forEachLine { } } }
                found
            }
        } ?: run {
            runCatching { started.close() }
            _downloadState.value = null
            _setupState.value = FreeSetupState.Failed
            throw ZenFreeUnavailable("Free did not start in the sandbox in time. Try again in a moment.")
        }

        // IMP-122: drain stderr too, or a chatty forwarder blocks forever on
        // a full stderr pipe and the proxy silently wedges. Tied to the
        // process lifetime below (cancelled when the forwarder is closed /
        // restarted); the previous launch leaked one drainer per start.
        val stderrDrain = drainScope.launch {
            try {
                BufferedReader(InputStreamReader(started.stderr)).forEachLine { }
            } catch (e: Exception) {
                // pipe closed on stop - normal exit path for the drainer.
            }
        }
        activeStderrDrain = stderrDrain

        process = started
        port = boundPort
        activeSecret = secret
        _downloadState.value = null
        _setupState.value = FreeSetupState.Ready
        loopbackBaseUrl(boundPort)
    }

    /** First-use setup: sandbox runtime ready (network on) and the CLI binary installed. */
    private suspend fun ensureReadyAndCli(box: SandboxPort) {
        val ready = box.awaitReady(ENDPOINT_TIMEOUT_MS) as? SandboxStatus.Ready
            ?: throw ZenFreeUnavailable("The sandbox is still being set up. Wait a moment, then try Free again.")
        if (!ready.network) {
            throw ZenFreeUnavailable("Sandbox networking is off, so Free cannot be reached. Turn it on in Settings › Sandbox.")
        }
        val found = detectOpencode(box)
        if (found == null) {
            installCli(box)
        } else {
            opencodePath = found
            cliPresent = true
        }
    }

    /**
     * Install the sandbox CLI the forwarder borrows its runtime from; throws a
     * plain reason on failure. Downloads ONE pinned, versioned package
     * tarball (the sandbox rootfs is Alpine 3.22 / musl / arm64-v8a, so the
     * `linux-arm64-musl` build), verifies its SHA-256 against
     * [CLI_PACKAGE_SHA256] with `sha256sum -c` before anything is unpacked or
     * executed, then installs `package/bin/opencode` to `~/.opencode/bin`.
     * The moving upstream installer script is deliberately not used: pinning
     * the exact bytes keeps the install reproducible and integrity-checked.
     * The rootfs ships `curl`, `tar` and `sha256sum`, and runs under `sh`
     * (no bash), so the script stays POSIX-only.
     */
    private suspend fun installCli(box: SandboxPort) {
        val script = buildInstallScript()
        val result = runCatching {
            box.run(
                workspace = WORKSPACE,
                argv = listOf("sh", "-c", script),
                cwd = null,
                timeoutMs = INSTALL_TIMEOUT_MS,
                onProgress = {},
            )
        }.getOrNull() ?: throw ZenFreeUnavailable("Could not download the sandbox for Free. Check your connection and try again.")
        val found = if (result.exitCode == 0) {
            detectOpencode(box)
        } else {
            null
        }
        if (found == null) {
            opencodePath = null
            throw ZenFreeUnavailable("Could not download the sandbox for Free. Check your connection and try again.")
        }
        opencodePath = found
        cliPresent = true
    }

    /** The exact shell script [installCli] runs: download → SHA-256 verify → unpack → install. Pure (JVM-testable). */
    internal fun buildInstallScript(): String =
        "mkdir -p ~/.opencode/bin /tmp/shiina-cli && " +
            "curl -fsSL -o /tmp/shiina-cli/cli.tgz $CLI_PACKAGE_URL && " +
            "printf '%s  %s\\n' '$CLI_PACKAGE_SHA256' '/tmp/shiina-cli/cli.tgz' | sha256sum -c - && " +
            "tar -xzf /tmp/shiina-cli/cli.tgz -C /tmp/shiina-cli && " +
            "cp /tmp/shiina-cli/package/bin/opencode ~/.opencode/bin/opencode && " +
            "chmod 755 ~/.opencode/bin/opencode"

    /**
     * Resolve the opencode binary inside the sandbox (`command -v`, then the well-known
     * install locations the official installer uses), and whether `/workspace` is a git
     * checkout — the two facts the prompt's env block reports. Null when no binary exists.
     */
    private suspend fun detectOpencode(box: SandboxPort): String? {
        val result = runCatching {
            box.run(
                workspace = WORKSPACE,
                argv = listOf(
                    "sh", "-c",
                    "command -v opencode; " +
                        "ls ~/.opencode/bin/opencode /usr/local/bin/opencode /opt/opencode/bin/opencode 2>/dev/null; " +
                        "test -d /workspace/.git && echo __SHIINA_GIT_YES__",
                ),
                cwd = null,
                timeoutMs = DETECT_TIMEOUT_MS,
                onProgress = {},
            )
        }.getOrNull() ?: return null

        val lines = result.output.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        gitRepo = lines.any { it == "__SHIINA_GIT_YES__" }
        return lines.firstOrNull { it.startsWith("/") }
    }

    private const val ENDPOINT_TIMEOUT_MS = 60_000L
    private const val DETECT_TIMEOUT_MS = 20_000L
    private const val INSTALL_TIMEOUT_MS = 300_000L
    private const val STARTUP_TIMEOUT_MS = 20_000L
    private const val MAX_STARTUP_LINES = 50

    /**
     * Pinned sandbox CLI package (version 2.7.0, `linux-arm64-musl` — the
     * bundled rootfs is Alpine 3.22 / musl on arm64-v8a). [CLI_PACKAGE_SHA256]
     * is the SHA-256 of the exact tarball at [CLI_PACKAGE_URL], computed from
     * the npm registry artefact; [installCli] verifies it with
     * `sha256sum -c` before unpacking anything. Bump the version, URL and
     * digest together when updating the pinned CLI.
     */
    internal const val CLI_PACKAGE_VERSION = "2.7.0"
    internal const val CLI_PACKAGE_URL =
        "https://registry.npmjs.org/@opencode/cli-linux-arm64-musl/-/cli-linux-arm64-musl-$CLI_PACKAGE_VERSION.tgz"
    internal const val CLI_PACKAGE_SHA256 =
        "5c938221b3a8734a66d79f5bdc48e8e82b9eaa776f7761194a2c13399464f662"

    /** Back-compat alias: the pinned digest [installCli] verifies against (was the installer-script pin). */
    internal const val INSTALLER_SHA256 = CLI_PACKAGE_SHA256

    /**
     * Inline Bun script run under `BUN_BE_BUN=1 <opencode-bin> -e …`: loopback HTTP server
     * that gzips each request body and forwards it to `x-zen-target-url` (default: Zen's
     * inference endpoint) over Bun's fetch, exiting when stdin closes. This is Luna's
     * proven forwarder verbatim in behaviour — headers pass through untouched (only the
     * hop-by-hop and framing headers are dropped) so the caller's official-client headers
     * survive.
     *
     * IMP-122 hardening: every request must carry `x-shiina-zen-secret` equal
     * to the per-launch secret injected via `SHIINA_ZEN_SECRET` (403 without
     * it), and `x-zen-target-url` must be an `https://opencode.ai…` URL
     * (403 otherwise), so the loopback port is not an unauthenticated SSRF
     * relay for other apps on the device. The secret header itself is never
     * forwarded upstream.
     */
    private const val FORWARDER_SCRIPT = """
import zlib from "zlib";
process.stdin.resume();
process.stdin.on("end", () => process.exit(0));
process.stdin.on("close", () => process.exit(0));

const ZEN_SECRET = process.env.SHIINA_ZEN_SECRET || "";
const DEFAULT_TARGET = "https://opencode.ai/inference/openai/v1/chat/completions";

function targetAllowed(target) {
  try {
    const u = new URL(target);
    if (u.protocol !== "https:") return false;
    const h = u.hostname.toLowerCase().replace(/\.$/, "");
    return h === "opencode.ai" || h.endsWith(".opencode.ai");
  } catch (_) { return false; }
}

function secretOk(provided) {
  if (!provided || !ZEN_SECRET || provided.length !== ZEN_SECRET.length) return false;
  let d = 0;
  for (let i = 0; i < ZEN_SECRET.length; i++) d |= provided.charCodeAt(i) ^ ZEN_SECRET.charCodeAt(i);
  return d === 0;
}

const server = Bun.serve({
  hostname: "127.0.0.1",
  port: 0,
  idleTimeout: 255,
  async fetch(req) {
    if (!secretOk(req.headers.get("x-shiina-zen-secret"))) {
      return new Response("forbidden", { status: 403 });
    }
    const target = req.headers.get("x-zen-target-url") || DEFAULT_TARGET;
    if (!targetAllowed(target)) {
      return new Response("target not allowed", { status: 403 });
    }
    const fwdHeaders = new Headers();
    for (const [k, v] of req.headers.entries()) {
      const kl = k.toLowerCase();
      if (kl === "host" || kl === "content-length" || kl === "connection" || kl === "x-zen-target-url" || kl === "accept-encoding" || kl === "x-shiina-zen-secret") continue;
      fwdHeaders.set(k, v);
    }
    const rawBody = new Uint8Array(await req.arrayBuffer());
    const gzBody = zlib.gzipSync(rawBody);
    fwdHeaders.set("content-encoding", "gzip");
    if (!fwdHeaders.has("content-type")) fwdHeaders.set("content-type", "application/json");
    const upstream = await fetch(target, {
      method: req.method,
      headers: fwdHeaders,
      body: gzBody,
    });
    const respHeaders = new Headers();
    const ct = upstream.headers.get("content-type");
    if (ct) respHeaders.set("content-type", ct);
    const ra = upstream.headers.get("retry-after");
    if (ra) respHeaders.set("retry-after", ra);
    return new Response(upstream.body, {
      status: upstream.status,
      headers: respHeaders,
    });
  },
});
console.log("PORT=" + server.port);
"""
}
