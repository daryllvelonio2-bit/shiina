package com.example.shiina.companion

import android.content.Context
import com.example.shiina.BuildConfig
import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.settings.KeyCipher
import com.example.shiina.settings.KeystoreKeyCipher
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom

/**
 * P205 — CLI + Skill companion groundwork (Shiina docs/cli.en.md +
 * computer-install.en.md, companions/shiina: pipx package `shiina-phone-cli`,
 * command `shiina`, Skill folder with bundled `scripts/shiina_cli.py`).
 *
 * This wave owns only the phone-side groundwork in new files; it does not
 * implement the Python CLI/Skill (separate artifact, host-owned) and does
 * not start a server. What is real here:
 * - Endpoint/token preference at `filesDir/mcp/companion.json` (org.json,
 *   same dir as ComputerPrefs/RelayStore). Token generated once, never
 *   rotated silently; shown masked, copyable only in full by explicit tap.
 * - Reachability probe (real HTTP GET to `/api/v1`, like RelayProbe):
 *   reports code/body-line or the real error — never claims a task ran.
 * - Documented install/update/remove commands as data ([CompanionInstall])
 *   built from the app version tag, for the companion page to copy.
 *
 * The app-side bridge now exists (`companion/ChatRemoteTasks`, over the
 * live ChatState) with its start/stop holder (`remoteapp/RemoteHostHolder`,
 * token/port from these prefs). What remains host-owned: mounting the
 * holder in ShiinaApp (it is the only place holding a ChatState; the
 * companion/relay pages receive none, so no start/stop button lives here
 * yet — the probe + commands stay the honest surface on this page), and
 * the Python `companions/shiina` CLI/Skill artifact on the computer side.
 * Shiina's `:core` serves `/api/v1` discovery (capabilities incl.
 * tasks/task_steer/task_recovery) once the host is started.
 */
data class CompanionConfig(
    val lanEnabled: Boolean = false,
    /** IMP-154: explicit Tailscale opt-in to also accept CGNAT (100.64/10) peers on the cleartext LAN listener. Default false = CGNAT blocked. */
    val allowCgnat: Boolean = false,
    val port: Int = DEFAULT_PORT,
    /** History + companion console serving switch (phone-side); default on. */
    val historyEnabled: Boolean = true,
    /** Access token, in memory only after load; persisted sealed (`tokenSealed`, P236) — legacy plaintext migrates on first load. */
    val token: String? = null,
    val lastProbeAtMs: Long? = null,
    val lastProbeResult: String? = null,
) {
    companion object {
        const val DEFAULT_PORT = 8765
    }
}

object CompanionPrefs {
    private const val FILE = "companion.json"
    private val lock = Any()

    // IMP-034: per-request token/history lookups in RemoteHostHolder re-decrypt
    // companion.json through the Keystore on every HTTP request (50 rapid
    // /api/v1/tasks = 50 Keystore ops + 50 disk reads). Memoize the last parsed
    // config keyed by file path + (lastModified, length) so repeat loads are a
    // stat + map hit; any external rewrite (backup restore, another process,
    // manual edit) changes mtime/length and misses. save() refreshes the memo
    // on success, so token rotation/revocation through this object still takes
    // effect on the very next load. No persistence format change.
    @Volatile private var cachedPath: String? = null
    @Volatile private var cachedStamp: Pair<Long, Long>? = null
    @Volatile private var cachedConfig: CompanionConfig? = null

    fun file(context: Context): File =
        File(File(context.applicationContext.filesDir, "mcp"), FILE)

    private fun cipher(): KeyCipher = testCipher ?: KeystoreKeyCipher()

    /** Test-only cipher tunnel (precedent: SettingsPrefs.invalidateCacheForTest, ReadAloudHolder.resetForTesting): JVM tests inject an in-memory AES-GCM cipher so the sealed round-trip is honestly exercised without AndroidKeyStore. Null in production. */
    @Volatile internal var testCipher: KeyCipher? = null

    fun load(context: Context): CompanionConfig {
        val f = file(context)
        if (!f.isFile) {
            synchronized(lock) { cachedPath = null; cachedStamp = null; cachedConfig = null }
            return CompanionConfig()
        }
        val path = f.absolutePath
        val stamp = f.lastModified() to f.length()
        cachedConfig?.takeIf { cachedPath == path && cachedStamp == stamp }?.let { return it }
        val parsed = loadUncached(context, f) ?: return CompanionConfig()
        synchronized(lock) {
            // IMP-034 (hardening): publish only if the file is unchanged
            // across the whole read+parse. The stamp above is taken BEFORE
            // loadUncached reads; a same-length/same-mtime rewrite in between
            // would otherwise label stale bytes with the new stat and keep
            // serving them. Re-stat here: any drift means do not cache (the
            // next load re-reads) — the parsed value is still returned once.
            val now = f.lastModified() to f.length()
            if (now == stamp) { cachedPath = path; cachedStamp = stamp; cachedConfig = parsed }
        }
        return parsed
    }

    private fun loadUncached(context: Context, f: File): CompanionConfig? {
        val raw = runCatching { f.readText() }.getOrNull() ?: return null
        val parsed = runCatching {
            val o = JSONObject(raw)
            // Sealed field wins even when it will not open (ProviderStore rule):
            // never fall back to a stale plaintext field in the same document.
            val sealed = o.optString("tokenSealed").takeIf { it.isNotBlank() }
            val legacy = o.optString("token").takeIf { it.isNotBlank() }
            val token = when {
                o.has("tokenSealed") -> sealed?.let {
                    runCatching { SecretEnvelope.openText(cipher(), it) }.getOrNull()
                }
                legacy != null -> legacy
                else -> null
            }
            CompanionConfig(
                lanEnabled = o.optBoolean("lanEnabled", false),
                allowCgnat = o.optBoolean("allowCgnat", false),
                historyEnabled = o.optBoolean("historyEnabled", true),
                port = o.optInt("port", CompanionConfig.DEFAULT_PORT)
                    .takeIf { it in 1024..65535 } ?: CompanionConfig.DEFAULT_PORT,
                token = token,
                lastProbeAtMs = if (o.has("lastProbeAtMs")) o.optLong("lastProbeAtMs") else null,
                lastProbeResult = o.optString("lastProbeResult").takeIf { it.isNotBlank() },
            ) to (legacy != null && !o.has("tokenSealed"))
        }.getOrNull() ?: return null
        // One-time migration: a legacy plaintext token is rewritten sealed
        // by the next save; do it now so plaintext does not linger (P236).
        if (parsed.second) runCatching { save(context, parsed.first) }
        return parsed.first
    }

    /**
     * Fail-closed: a write that cannot persist — including a token that
     * cannot be sealed — returns false and writes nothing new (P236).
     */
    fun save(context: Context, config: CompanionConfig): Boolean {
        val sealed = config.token?.takeIf { it.isNotBlank() }?.let { plain ->
            runCatching { SecretEnvelope.sealText(cipher(), plain) }.getOrNull() ?: return false
        }
        return runCatching {
            val f = file(context)
            f.parentFile?.mkdirs()
            val o = JSONObject()
                .put("lanEnabled", config.lanEnabled)
                .put("allowCgnat", config.allowCgnat)
                .put("historyEnabled", config.historyEnabled)
                .put("port", config.port)
            sealed?.let { o.put("tokenSealed", it) }
            config.lastProbeAtMs?.let { o.put("lastProbeAtMs", it) }
            config.lastProbeResult?.let { o.put("lastProbeResult", it) }
            f.writeText(o.toString())
            // IMP-034: refresh the memo so the very next load (token suppliers
            // included) sees the new token/port/lan flags at once.
            synchronized(lock) {
                cachedPath = f.absolutePath
                cachedStamp = f.lastModified() to f.length()
                cachedConfig = config
            }
            true
        }.getOrDefault(false)
    }

    fun recordProbe(context: Context, atMs: Long, result: String): Boolean {
        val cur = load(context)
        return save(context, cur.copy(lastProbeAtMs = atMs, lastProbeResult = result))
    }

    /** Persists the LAN-bind preference (RemoteHostHolder reads it at server start). */
    fun setLanEnabled(context: Context, enabled: Boolean): Boolean {
        val cur = load(context)
        return save(context, cur.copy(lanEnabled = enabled))
    }

    /** IMP-154: persists the explicit Tailscale/CGNAT opt-in (RemoteHostHolder reads it at server start). */
    fun setAllowCgnat(context: Context, allowed: Boolean): Boolean {
        val cur = load(context)
        return save(context, cur.copy(allowCgnat = allowed))
    }

    /**
     * IMP-186: persists the history-viewing switch. Unlike the bind/port
     * prefs it needs no server restart: RemoteHostHolder reads it per
     * request ([RemoteHistory.enabled][com.example.shiina.core.remote.RemoteHistory.enabled]),
     * so the next /history request after this returns already sees it.
     */
    fun setHistoryEnabled(context: Context, enabled: Boolean): Boolean {
        val cur = load(context)
        return save(context, cur.copy(historyEnabled = enabled))
    }

    /** IMP-102: persists the companion port (validated 1024..65535). */
    fun setPort(context: Context, port: Int): Boolean {
        if (port !in 1024..65535) return false
        val cur = load(context)
        return save(context, cur.copy(port = port))
    }

    /** Generates + persists a token when none exists; returns the stored token. */
    fun ensureToken(context: Context): String {
        val cur = load(context)
        cur.token?.let { return it }
        val fresh = generateToken()
        save(context, cur.copy(token = fresh))
        return load(context).token ?: fresh
    }

    /** Rotates the token (explicit user action only); old clients stop authing. */
    fun rotateToken(context: Context): String {
        val fresh = generateToken()
        save(context, load(context).copy(token = fresh))
        return fresh
    }

    fun generateToken(): String {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** Masked form for display ("abcd…wxyz"); never reveals the middle. */
    fun masked(token: String?): String {
        val t = token?.trim().orEmpty()
        if (t.length <= 8) return if (t.isEmpty()) "Not generated" else "••••"
        return "${t.take(4)}…${t.takeLast(4)}"
    }
}

/** Real reachability probe: HTTP GET `<origin>/api/v1` (Bearer when a token is given). */
object CompanionProbe {
    fun probe(origin: String, token: String? = null): String {
        val raw = origin.trim().trimEnd('/')
        if (raw.isBlank()) return "No companion URL configured."
        val url = try {
            URL("$raw/api/v1")
        } catch (e: Exception) {
            return "Invalid companion URL: ${e.message ?: raw}"
        }
        if (url.protocol != "http" && url.protocol != "https") {
            return "Companion URL must be http:// or https://."
        }
        return try {
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                if (!token.isNullOrBlank()) setRequestProperty("Authorization", "Bearer $token")
            }
            val code = conn.responseCode
            val body = runCatching { conn.inputStream?.bufferedReader()?.readLine() }.getOrNull()
            conn.disconnect()
            "GET $raw/api/v1 -> HTTP $code" + (body?.takeIf { it.isNotBlank() }?.let { " · ${it.take(160)}" } ?: "")
        } catch (e: Exception) {
            "GET $raw/api/v1 failed: ${e.message ?: e.toString()}"
        }
    }
}

/**
 * Documented install/update/remove commands (computer-install.en.md),
 * parameterised by the phone app's version tag so the page never shows a
 * stale version. Pure string building — JVM-testable.
 */
object CompanionInstall {
    const val PIPX_PACKAGE = "shiina-phone-cli"
    /** IMP-102: repo URL comes from the build config, not a source constant. */
    val REPO_URL: String get() = BuildConfig.REPO_URL
    const val SUBDIR = "companions/shiina"

    fun cliInstall(tag: String): String =
        "pipx install 'git+$REPO_URL.git@$tag#subdirectory=$SUBDIR'"

    fun cliUpdate(tag: String): String =
        "pipx install --force 'git+$REPO_URL.git@$tag#subdirectory=$SUBDIR'"

    const val CLI_REMOVE: String = "pipx uninstall shiina-phone-cli"

    fun cliVersionCheck(): String = "shiina --version"

    fun skillScriptCheck(skillsDir: String): String =
        "python3 $skillsDir/shiina/scripts/shiina_cli.py --version"

    fun connectCommands(serial: String? = null): List<String> {
        val device = serial?.takeIf { it.isNotBlank() }?.let { " --device $it" }.orEmpty()
        return listOf(
            "shiina devices --json",
            "shiina connect$device --json",
            "shiina doctor$device --json",
        )
    }

    /** IMP-102: one-tap connect command for a live LAN address + optional token. */
    fun connectCommand(host: String, port: Int, token: String?): String =
        "shiina connect http://$host:$port --token ${token.orEmpty()}"

    /** IMP-102: scannable QR payload carrying the LAN URL + token. */
    fun qrPayload(host: String, port: Int, token: String?): String =
        "shiina://connect?url=" +
            java.net.URLEncoder.encode("http://$host:$port", "UTF-8") +
            "&token=" + java.net.URLEncoder.encode(token.orEmpty(), "UTF-8")

    /** Skill folder layout the agent must end up with (no nested shiina/shiina). */
    fun skillLayout(skillsDir: String): String =
        "$skillsDir/shiina/SKILL.md + $skillsDir/shiina/scripts/shiina_cli.py"
}
