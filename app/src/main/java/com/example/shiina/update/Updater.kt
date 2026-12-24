package com.example.shiina.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.shiina.BuildConfig
import com.example.shiina.settings.AppFacts
import com.example.shiina.settings.SettingsLinks
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

// ------------------------------------------------------------------ model

data class ReleaseAsset(
    val name: String,
    val browserDownloadUrl: String,
    /** `sha256:<hex>` from the GitHub API when present, otherwise null. */
    val digest: String? = null,
    val sizeBytes: Long = 0L,
)

data class ReleaseInfo(
    val tagName: String,
    val title: String = "",
    val htmlUrl: String = "",
    val body: String = "",
    val publishedAt: String = "",
    val assets: List<ReleaseAsset> = emptyList(),
    /** IMP-176: true when GitHub marks this release a pre-release. */
    val prerelease: Boolean = false,
)

/** IMP-176: which releases a check may offer. Stable is the default. */
enum class UpdateChannel { STABLE, PRERELEASE }

/** IMP-176 persisted channel choice, beside the mirrors prefs. */
object UpdateChannelStore {
    private const val PREFS = "shiina_update_mirrors"
    private const val KEY_CHANNEL = "channel"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): UpdateChannel =
        runCatching { UpdateChannel.valueOf(prefs(context).getString(KEY_CHANNEL, null) ?: "") }
            .getOrDefault(UpdateChannel.STABLE)

    fun save(context: Context, channel: UpdateChannel) {
        prefs(context).edit().putString(KEY_CHANNEL, channel.name).apply()
    }
}

/** Typed failures. An unknown/failed check is [UpdateCheckResult.Failed], never "up to date". */
sealed interface UpdateError {
    data class Network(val message: String) : UpdateError
    data class Http(val code: Int, val mirror: String) : UpdateError
    data class Parse(val detail: String) : UpdateError
    data class NoApkAsset(val tagName: String) : UpdateError
    data class ChecksumMismatch(val expected: String, val actual: String) : UpdateError
    /** Downloaded bytes != the release API's asset size: truncated/corrupt, file deleted. */
    data class SizeMismatch(val expectedBytes: Long, val actualBytes: Long) : UpdateError
    /** Not enough free space for the APK: refused before any byte was written. */
    data class InsufficientSpace(val neededBytes: Long, val usableBytes: Long) : UpdateError
    data object FileProviderMissing : UpdateError
    /** `PackageManager.canRequestPackageInstalls()` is false: Android will not let us prompt. */
    data object InstallNotAllowed : UpdateError
    data class Io(val message: String) : UpdateError
}

data class MirrorFailure(val mirror: String, val detail: String)

sealed interface UpdateCheckResult {
    /**
     * Only after a mirror answered with a parseable release whose tag is not
     * newer. [release] carries that release so the Update page can still
     * show its notes when the user is already up to date.
     */
    data class UpToDate(
        val tagName: String,
        val mirror: String,
        val release: ReleaseInfo? = null,
    ) : UpdateCheckResult
    data class Available(val release: ReleaseInfo, val mirror: String, val failures: List<MirrorFailure>) : UpdateCheckResult
    /** No mirror produced a usable answer. This is NOT "up to date". */
    data class Failed(val failures: List<MirrorFailure>) : UpdateCheckResult
}

sealed interface DownloadResult {
    /** [verified] is true only when a SHA-256 digest from the release API matched the file. */
    data class Done(val file: File, val verified: Boolean, val expectedDigest: String?) : DownloadResult
    data class Failed(val error: UpdateError) : DownloadResult
}

sealed interface InstallResult {
    data object Opened : InstallResult
    data class Failed(val error: UpdateError) : InstallResult
}

// ------------------------------------------------------------------ mirrors

/**
 * Ordered update mirrors, persisted in SharedPreferences. The first entry is
 * the primary; [Updater.checkForUpdate] consults them in order and the first
 * reachable mirror that returns a parseable release wins.
 */
object UpdateMirrorStore {
    private const val PREFS = "shiina_update_mirrors"
    private const val KEY_MIRRORS = "mirrors_json"

    /** Default mirror: the releases page from SettingsLinks (converted to the GitHub API on use). */
    const val DEFAULT_MIRROR: String = SettingsLinks.RELEASES_URL

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_MIRRORS, null)
        if (raw.isNullOrBlank()) return listOf(DEFAULT_MIRROR)
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val url = arr.optString(i).trim()
                    if (url.isNotEmpty()) add(url)
                }
            }
        }.getOrDefault(emptyList()).ifEmpty { listOf(DEFAULT_MIRROR) }
    }

    fun save(context: Context, mirrors: List<String>) {
        val arr = JSONArray()
        mirrors.forEach { arr.put(it) }
        prefs(context).edit().putString(KEY_MIRRORS, arr.toString()).apply()
    }

    fun add(context: Context, url: String): List<String> {
        val cleaned = url.trim()
        if (cleaned.isEmpty()) return load(context)
        return (load(context) + cleaned).also { save(context, it) }
    }

    fun replace(context: Context, index: Int, url: String): List<String> {
        val cleaned = url.trim()
        if (cleaned.isEmpty() || index !in load(context).indices) return load(context)
        val next = load(context).toMutableList().also { it[index] = cleaned }
        save(context, next)
        return next
    }

    fun remove(context: Context, index: Int): List<String> {
        val current = load(context)
        if (index !in current.indices) return current
        val next = current.toMutableList().also { it.removeAt(index) }
        // Removing every mirror falls back to the default on next load.
        save(context, next)
        return next.ifEmpty { listOf(DEFAULT_MIRROR) }
    }

    /** Moves [index] to the front, making it the primary mirror checked first. */
    fun setPrimary(context: Context, index: Int): List<String> {
        val current = load(context)
        if (index !in current.indices || index == 0) return current
        val next = current.toMutableList().also { val m = it.removeAt(index); it.add(0, m) }
        save(context, next)
        return next
    }
}

// ------------------------------------------------------------------ ready update

data class ReadyUpdate(val tagName: String, val filePath: String, val verified: Boolean)

/** A downloaded update awaiting install, persisted so the capsule survives restarts. */
object UpdateReadyStore {
    private const val PREFS = "shiina_update"
    private const val KEY_TAG = "ready_tag"
    private const val KEY_FILE = "ready_file"
    private const val KEY_VERIFIED = "ready_verified"
    private const val KEY_DISMISSED = "dismissed_tag"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun markReady(context: Context, tagName: String, file: File, verified: Boolean) {
        prefs(context).edit()
            .putString(KEY_TAG, tagName)
            .putString(KEY_FILE, file.absolutePath)
            .putBoolean(KEY_VERIFIED, verified)
            .remove(KEY_DISMISSED)
            .apply()
    }

    fun ready(context: Context): ReadyUpdate? {
        val p = prefs(context)
        val tag = p.getString(KEY_TAG, null)?.takeIf { it.isNotBlank() } ?: return null
        if (p.getString(KEY_DISMISSED, null) == tag) return null
        // A finished install leaves the old tag on disk: offer it only while it
        // is still newer than the running build, never as a permanent prompt.
        val newer = Updater.compareVersionNames(tag, BuildConfig.VERSION_NAME)
        if (newer != null && newer <= 0) return null
        val path = p.getString(KEY_FILE, null)?.takeIf { it.isNotBlank() } ?: return null
        if (!File(path).isFile) return null
        return ReadyUpdate(tag, path, p.getBoolean(KEY_VERIFIED, false))
    }

    fun dismiss(context: Context, tagName: String) {
        prefs(context).edit().putString(KEY_DISMISSED, tagName).apply()
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(KEY_TAG).remove(KEY_FILE).remove(KEY_VERIFIED).apply()
    }
}


// ------------------------------------------------------------------ prompt snooze

/**
 * "Remind me later" snooze for the auto update popup: snoozed until the next
 * app open. The snooze is cleared exactly once per cold process start
 * ([onAppOpened]'s static guard), so returning from the background in the
 * same process stays snoozed while the next launch prompts again. A release
 * newer than the snoozed tag always prompts immediately.
 */
object UpdatePromptStore {
    private const val PREFS = "shiina_update"
    private const val KEY_SNOOZED_TAG = "prompt_snoozed_tag"

    @Volatile private var sessionStarted = false

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Call once when the app root first composes in this process. */
    fun onAppOpened(context: Context) {
        if (sessionStarted) return
        sessionStarted = true
        prefs(context).edit().remove(KEY_SNOOZED_TAG).apply()
    }

    fun snooze(context: Context, tagName: String) {
        prefs(context).edit().putString(KEY_SNOOZED_TAG, tagName).apply()
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(KEY_SNOOZED_TAG).apply()
    }

    fun snoozedTag(context: Context): String? =
        prefs(context).getString(KEY_SNOOZED_TAG, null)?.takeIf { it.isNotBlank() }

    /** Pure prompt decision: a snoozed tag, or anything not newer, stays quiet. */
    fun shouldPrompt(snoozedTag: String?, candidateTag: String): Boolean {
        if (snoozedTag.isNullOrBlank()) return true
        if (snoozedTag == candidateTag) return false
        val cmp = Updater.compareVersionNames(candidateTag, snoozedTag) ?: return true
        return cmp > 0
    }

    fun shouldPrompt(context: Context, candidateTag: String): Boolean =
        shouldPrompt(snoozedTag(context), candidateTag)

    // ------------------------------------------------------------ auto-check cooldown (IMP-023)

    /** Persisted wall-clock time (epoch ms) of the last automatic check attempt. */
    private const val KEY_LAST_AUTO_CHECK_MS = "last_auto_check_ms"

    /** Six hours between automatic mirror checks (manual checks are never gated). */
    const val AUTO_CHECK_COOLDOWN_MS: Long = 6L * 60L * 60L * 1000L

    /**
     * Pure cooldown decision: due when never checked, or when at least
     * [cooldownMs] has elapsed. A clock set backwards (negative delta) is
     * treated as not due — a wrong clock must not re-arm the GitHub quota.
     */
    fun autoCheckDue(lastCheckMs: Long?, nowMs: Long, cooldownMs: Long = AUTO_CHECK_COOLDOWN_MS): Boolean {
        if (lastCheckMs == null) return true
        val elapsed = nowMs - lastCheckMs
        return elapsed >= cooldownMs
    }

    fun lastAutoCheckMs(context: Context): Long? {
        val v = prefs(context).getLong(KEY_LAST_AUTO_CHECK_MS, -1L)
        return v.takeIf { it >= 0L }
    }

    fun markAutoCheckAttempted(context: Context, nowMs: Long = System.currentTimeMillis()) {
        prefs(context).edit().putLong(KEY_LAST_AUTO_CHECK_MS, nowMs).apply()
    }

    /** True (and stamps the attempt) when an automatic check is due right now. */
    fun claimAutoCheck(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!autoCheckDue(lastAutoCheckMs(context), nowMs)) return false
        markAutoCheckAttempted(context, nowMs)
        return true
    }
}

// ------------------------------------------------------------------ updater

object Updater {
    /** One APK download at a time: two taps racing on the same target file truncate each other mid-write. */
    private val downloadLock = Any()

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val MAX_RELEASE_BYTES = 2L * 1024 * 1024

    fun providerAuthority(context: Context): String = context.packageName + ".fileprovider"

    /** True when the manifest's FileProvider resolves (com.example.shiina.fileprovider). */
    fun providerAvailable(context: Context): Boolean =
        runCatching { context.packageManager.resolveContentProvider(providerAuthority(context), 0) }
            .getOrNull() != null

    /**
     * Converts a mirror (release page, API URL or custom `/releases/latest`
     * endpoint) to the JSON endpoint to fetch. Returns null for a mirror that
     * is none of those, so the caller can report it instead of guessing.
     */
    fun apiUrlFor(mirror: String): String? {
        val trimmed = mirror.trim().trimEnd('/')
        if (trimmed.isEmpty()) return null
        // IMP-127: never hand out a cleartext mirror URL. The two github.com
        // forms (page and api.github.com) are upgraded to https below; every
        // other http:// mirror is refused instead of fetched.
        val isCleartext = trimmed.startsWith("http://", ignoreCase = true)
        val cleartextHost = if (isCleartext) {
            trimmed.substring(7).substringBefore('/').lowercase()
        } else ""
        if (isCleartext && cleartextHost != "github.com" && cleartextHost != "api.github.com") return null
        if (trimmed.startsWith("https://api.github.com/", ignoreCase = true)) return trimmed
        if (trimmed.startsWith("http://api.github.com/", ignoreCase = true)) {
            // Scheme length is fixed, so this upgrades any-case "HTTP://" too
            // (replaceFirst("http://", ...) would miss an uppercase scheme).
            return "https://" + trimmed.substring(7)
        }
        val withoutScheme = trimmed.removePrefix("https://").removePrefix("http://")
            .removePrefix("www.")
        val parts = withoutScheme.substringBefore('?').substringBefore('#').split('/')
        if (parts.firstOrNull() == "github.com" && parts.size >= 3 &&
            parts[1].isNotBlank() && parts[2].isNotBlank()
        ) return "https://api.github.com/repos/${parts[1]}/${parts[2]}/releases/latest"
        if (trimmed.endsWith("/releases/latest")) {
            // IMP-127: only hand out https URLs (fetchText also guards https-only).
            return when {
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
                trimmed.contains("://") -> null
                else -> "https://$trimmed"
            }
        }
        return null
    }

    /** Pure: parses a GitHub "latest release" JSON body. Null when unparseable. */
    fun parseRelease(json: String): ReleaseInfo? = runCatching {
        val root = JSONObject(json)
        val tag = root.optString("tag_name").trim()
        if (tag.isEmpty()) return null
        val assets = buildList {
            val arr = root.optJSONArray("assets") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val a = arr.optJSONObject(i) ?: continue
                val name = a.optString("name").trim()
                val url = a.optString("browser_download_url").trim()
                if (name.isEmpty() || url.isEmpty()) continue
                add(
                    ReleaseAsset(
                        name = name,
                        browserDownloadUrl = url,
                        digest = a.optString("digest").trim().takeIf { it.isNotEmpty() },
                        sizeBytes = a.optLong("size", 0L),
                    ),
                )
            }
        }
        ReleaseInfo(
            tagName = tag,
            title = root.optString("name").trim(),
            htmlUrl = root.optString("html_url").trim(),
            body = root.optString("body").trim(),
            publishedAt = root.optString("published_at").trim(),
            assets = assets,
            prerelease = root.optBoolean("prerelease", false),
        )
    }.getOrNull()

    /**
     * IMP-176: parses the GitHub "list releases" ARRAY body and returns the
     * releases in the order given (newest first from the API). Null when the
     * body is not an array or holds no parseable release.
     */
    fun parseReleaseList(json: String): List<ReleaseInfo>? = runCatching {
        val arr = JSONArray(json)
        buildList {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                parseRelease(item.toString())?.let { add(it) }
            }
        }.ifEmpty { null }
    }.getOrNull()

    /**
     * IMP-176 channel acceptance: Stable accepts only non-pre-releases;
     * Pre-release accepts every release (a stable still wins when newer).
     */
    fun channelAccepts(channel: UpdateChannel, release: ReleaseInfo): Boolean =
        channel == UpdateChannel.PRERELEASE || !release.prerelease

    /** IMP-176: newest acceptable release vs [current]; null when none qualifies. */
    fun newestForChannel(
        releases: List<ReleaseInfo>, channel: UpdateChannel, current: String,
    ): ReleaseInfo? {
        val acceptable = releases.filter { channelAccepts(channel, it) }
        val tagged = acceptable.filter { compareVersionNames(it.tagName, current) != null }
        return tagged.maxWithOrNull { a, b ->
            val c = compareVersionNames(a.tagName, b.tagName) ?: 0
            if (c != 0) c
            // Equal numeric versions (v1.3.0 vs v1.3.0-beta): the stable release
            // wins over the pre-release so the Pre-release channel never offers
            // a beta when the same version has shipped stable.
            else if (a.prerelease != b.prerelease) if (a.prerelease) -1 else 1
            else a.tagName.compareTo(b.tagName)
        }
    }

    /**
     * IMP-176: the list endpoint for [apiUrl] (`…/releases/latest` →
     * `…/releases`). Non-GitHub endpoints pass through unchanged: a mirror
     * that serves only latest cannot offer pre-releases honestly, so the
     * caller falls back to its latest answer.
     */
    fun listApiUrlFor(apiUrl: String): String =
        if (apiUrl.endsWith("/releases/latest")) apiUrl.removeSuffix("/latest") else apiUrl

    /** IMP-176: total cached-APK bytes (regular files only, `.apk` only). */
    fun cachedApkBytes(files: List<File>): Long =
        files.filter { it.isFile && it.name.endsWith(".apk", ignoreCase = true) }.sumOf { it.length() }

    /** IMP-176: one cached update file for display: name, size, whether clearing keeps it. */
    data class CachedApk(val name: String, val sizeBytes: Long, val isPartial: Boolean, val isKept: Boolean)

    /**
     * IMP-176: snapshot of the updates dir for display, newest file first.
     * The ready update's file is marked kept so the cleaner can say what
     * stays; `.tmp` partials are listed too since clearing removes them.
     * Pure apart from the file reads.
     */
    fun cachedApkList(files: List<File>, keepPath: String?): List<CachedApk> =
        files.filter { it.isFile }
            .filter { it.name.endsWith(".apk", true) || it.name.endsWith(".tmp", true) }
            .sortedByDescending { it.lastModified() }
            .map { f ->
                CachedApk(
                    name = f.name,
                    sizeBytes = f.length(),
                    isPartial = f.name.endsWith(".tmp", true),
                    isKept = f.absolutePath == keepPath,
                )
            }

    /** IMP-176: bytes the cleaner would actually free (everything listed except kept). */
    fun clearableApkBytes(list: List<CachedApk>): Long =
        list.filter { !it.isKept }.sumOf { it.sizeBytes }

    /**
     * IMP-176: deletes every cached update APK (and `.tmp` partials) in the
     * updates dir EXCEPT [keepPath] (the ready update's file). Returns the
     * bytes actually freed. Never touches anything outside the updates dir.
     */
    fun clearCachedApks(
        context: Context,
        keepPath: String? = UpdateReadyStore.ready(context)?.filePath,
        syncReady: Boolean = true,
    ): Long {
        val dir = updatesDir(context)
        val files = dir.listFiles()?.toList().orEmpty()
        if (files.isEmpty()) return 0L
        val apks = files.filter { it.isFile && it.name.endsWith(".apk", ignoreCase = true) }
        val tmps = files.filter { it.isFile && it.name.endsWith(".tmp", ignoreCase = true) }
        var freed = 0L
        (apks.filter { it.absolutePath != keepPath } + tmps).forEach { f ->
            val size = f.length()
            if (runCatching { f.delete() }.getOrDefault(false)) freed += size
        }
        // If the kept file went away anyway (or no ready file exists any
        // more), drop the stale ready record so the page does not offer a
        // deleted APK. keepPath is the ready file from the caller, so only
        // clear when that file is actually gone.
        if (syncReady && keepPath != null && !File(keepPath).isFile) {
            UpdateReadyStore.clear(context)
        }
        return freed
    }

    /**
     * IMP-176: tidy release-notes text for display: normalises line endings
     * and trailing whitespace, caps length at [maxChars]. Pure.
     */
    fun displayNotes(body: String, maxChars: Int = 4000): String {
        val norm = body.replace("\r\n", "\n").replace("\r", "\n")
            .lineSequence().joinToString("\n") { it.trimEnd() }.trim()
        if (norm.length <= maxChars) return norm
        return norm.take(maxChars).trimEnd() + "\n…"
    }

    /**
     * Pure version compare on the leading dotted-numeric prefix (`v1.2.0` > `1.1.9`).
     * Null when either side has no numeric prefix — callers must not treat that as equal.
     */
    fun compareVersionNames(a: String, b: String): Int? {
        fun numbers(v: String): List<Long>? {
            val m = Regex("^v?(\\d+(?:\\.\\d+)*)").find(v.trim()) ?: return null
            return m.groupValues[1].split('.').map { it.toLongOrNull() ?: return null }
        }
        val pa = numbers(a) ?: return null
        val pb = numbers(b) ?: return null
        val len = maxOf(pa.size, pb.size)
        for (i in 0 until len) {
            val x = pa.getOrElse(i) { 0L }
            val y = pb.getOrElse(i) { 0L }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }

    /** Pure: shaft label shown next to a download. `verified = true` only after a digest match.
     *  Pre-download (verified=false) with a digest present reads "will be verified",
     *  not an alarming mismatch — no comparison has run yet. */
    fun verificationLabel(verified: Boolean, hasDigest: Boolean): String = when {
        verified -> "Verified (SHA-256 matches the release digest)"
        hasDigest -> "SHA-256 digest will be verified on download"
        else -> "Checksum unavailable — signature not verified"
    }

    /**
     * Checks [mirrors] in order (blocking; call from IO) on [channel]. The
     * first mirror that returns an acceptable parseable release decides the
     * result; failures of earlier mirrors are kept in the result. If no
     * mirror answers, [UpdateCheckResult.Failed].
     *
     * IMP-176: on the Pre-release channel each GitHub mirror is asked for
     * its release LIST (newest first) so a newer pre-release counts; a
     * mirror that cannot serve a list falls back to its latest answer.
     * Stable also queries the list endpoint first, so a mirror whose
     * /latest happens to be a pre-release can never leak one onto the
     * Stable channel; it falls back to /latest only when the list is
     * unreadable, and that answer is still channel-checked.
     */
    fun checkForUpdate(
        context: Context,
        mirrors: List<String> = UpdateMirrorStore.load(context),
        channel: UpdateChannel = UpdateChannelStore.load(context),
    ): UpdateCheckResult {
        val current = BuildConfig.VERSION_NAME
        val failures = mutableListOf<MirrorFailure>()
        for (mirror in mirrors) {
            val apiUrl = apiUrlFor(mirror)
            if (apiUrl == null) {
                failures += MirrorFailure(mirror, "Not a recognised release URL (expected a github.com release page or an api.github.com releases/latest URL)")
                continue
            }
            val release = fetchReleaseForChannel(apiUrl, channel, current, failures, mirror)
            if (release == null) continue
            val cmp = compareVersionNames(release.tagName, current)
            if (cmp == null) {
                failures += MirrorFailure(mirror, "Could not compare release tag '${release.tagName}' with $current")
                continue
            }
            return if (cmp > 0) {
                UpdateCheckResult.Available(release, mirror, failures.toList())
            } else {
                UpdateCheckResult.UpToDate(release.tagName, mirror, release)
            }
        }
        return UpdateCheckResult.Failed(failures)
    }

    /** IMP-176: one mirror's channel answer, or null (failure already recorded). */
    private fun fetchReleaseForChannel(
        apiUrl: String,
        channel: UpdateChannel,
        current: String,
        failures: MutableList<MirrorFailure>,
        mirror: String,
    ): ReleaseInfo? {
        // Stable must never offer a pre-release, even from a custom mirror
        // whose /latest endpoint happens to point at one. The list endpoint
        // gives the real newest stable; a /latest-only mirror that serves a
        // pre-release is rejected here instead of being offered or compared.
        if (channel == UpdateChannel.STABLE) {
            val listUrl = listApiUrlFor(apiUrl)
            if (listUrl != apiUrl) {
                val listBody = try {
                    fetchText(listUrl)
                } catch (e: Exception) {
                    null
                }
                val list = listBody?.let { parseReleaseList(it) }
                val newestStable = list?.let { newestForChannel(it, channel, current) }
                if (newestStable != null) return newestStable
                if (list != null && list.isNotEmpty()) {
                    // The list answered honestly: no stable release that
                    // compares against the current build, so there is
                    // nothing to offer on this channel. Fall through only
                    // when the list was empty/unreadable (handled by the
                    // latest fetch below).
                    failures += MirrorFailure(mirror, "Stable channel: no stable release compares with $current on this mirror")
                    return null
                }
            }
            val body = try {
                fetchText(apiUrl)
            } catch (e: Exception) {
                failures += MirrorFailure(mirror, describe(e))
                return null
            }
            val parsed = parseRelease(body) ?: run {
                failures += MirrorFailure(mirror, "Response was not a parseable GitHub release")
                return null
            }
            if (!channelAccepts(channel, parsed)) {
                failures += MirrorFailure(mirror, "Stable channel: mirror latest is a pre-release (${parsed.tagName}); skipped")
                return null
            }
            return parsed
        }
        // Pre-release: try the list endpoint first; fall back to latest.
        val listUrl = listApiUrlFor(apiUrl)
        if (listUrl != apiUrl) {
            val listBody = try {
                fetchText(listUrl)
            } catch (e: Exception) {
                null
            }
            val list = listBody?.let { parseReleaseList(it) }
            val newest = list?.let { newestForChannel(it, channel, current) }
            if (newest != null) return newest
            if (list != null && list.isNotEmpty()) {
                // List answered but nothing compares: honest fall-through to latest.
            }
        }
        val body = try {
            fetchText(apiUrl)
        } catch (e: Exception) {
            failures += MirrorFailure(mirror, describe(e))
            return null
        }
        val parsed = parseRelease(body) ?: run {
            failures += MirrorFailure(mirror, "Response was not a parseable GitHub release")
            return null
        }
        // A /latest answer on the pre-release channel is still a real
        // release (GitHub's latest is always stable); accept it.
        return parsed
    }

    suspend fun checkForUpdateAsync(
        context: Context,
        mirrors: List<String> = UpdateMirrorStore.load(context),
        channel: UpdateChannel = UpdateChannelStore.load(context),
    ): UpdateCheckResult = withContext(Dispatchers.IO) { checkForUpdate(context, mirrors, channel) }

    /** First `.apk` asset of [release], preferring a name that mentions shiina. */
    fun preferredApk(release: ReleaseInfo): ReleaseAsset? {
        val apks = release.assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
        return apks.firstOrNull { it.name.contains("shiina", ignoreCase = true) } ?: apks.firstOrNull()
    }

    // ------------------------------------------------------------ cached-APK housekeeping (IMP-023)

    /** Directory holding downloaded update APKs (and their `.tmp` siblings). */
    fun updatesDir(context: Context): File = File(context.cacheDir, "updates").apply { mkdirs() }

    /**
     * Pure pruning decision: stale cached APKs (anything not [keepPath]) go,
     * newest first so a just-downloaded file is never the one pruned when
     * several are over the cap — only the oldest beyond [keepCount] extra
     * files are returned. `.tmp` partials are always stale (an interrupted
     * download never publishes them).
     */
    fun staleApksToPrune(
        files: List<File>,
        keepPath: String?,
        keepCount: Int = 1,
    ): List<File> {
        val apks = files.filter { it.isFile && it.name.endsWith(".apk", ignoreCase = true) }
            .sortedByDescending { it.lastModified() }
        val kept = mutableSetOf<String>()
        keepPath?.let { kept += it }
        // [keepCount] counts extra APKs beyond the ready file: the ready file
        // is always kept, plus the newest [keepCount] others (so with a ready
        // file two APKs survive, without one only the newest survives).
        var extraKept = 0
        for (f in apks) {
            if (f.absolutePath in kept) continue
            if (extraKept >= keepCount) break
            kept += f.absolutePath
            extraKept++
        }
        val staleApks = apks.filter { it.absolutePath !in kept }
        val tmps = files.filter { it.isFile && it.name.endsWith(".tmp", ignoreCase = true) }
        return staleApks + tmps
    }

    /**
     * Deletes stale cached update APKs in `cacheDir/updates/` (old versions
     * and interrupted `.tmp` partials), keeping the ready update's file and
     * the newest other APK. Returns the paths deleted. Blocking — call from
     * IO. Never touches anything outside the updates dir.
     */
    fun pruneStaleApks(context: Context): List<String> {
        val dir = updatesDir(context)
        val files = dir.listFiles()?.toList().orEmpty()
        if (files.isEmpty()) return emptyList()
        val keepPath = UpdateReadyStore.ready(context)?.filePath
        val pruned = staleApksToPrune(files, keepPath)
        return pruned.mapNotNull { f ->
            if (runCatching { f.delete() }.getOrDefault(false)) f.absolutePath else null
        }
    }

    /** Usable bytes on the volume holding [dir] (0 when it cannot be stat'ed). */
    fun usableSpaceBytes(dir: File): Long = try {
        android.os.StatFs(dir.absolutePath).availableBytes
    } catch (e: Exception) {
        0L
    }

    /**
     * Pure free-space decision: a known asset size must fit in the usable
     * space (with [headroomBytes] to spare for the `.tmp` sibling + publish
     * rename); an unknown size (<= 0) never blocks the download.
     */
    fun hasEnoughSpace(usableBytes: Long, neededBytes: Long, headroomBytes: Long = 16L * 1024L * 1024L): Boolean {
        if (neededBytes <= 0L) return true
        return usableBytes >= neededBytes + headroomBytes
    }

    /**
     * Downloads [asset] to `cacheDir/updates/` (blocking; call from IO), then
     * verifies SHA-256 when the release API supplied a digest. A mismatch
     * deletes the file and fails; no digest means `verified = false`.
     */
    fun download(
        context: Context,
        release: ReleaseInfo,
        asset: ReleaseAsset,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): DownloadResult = synchronized(downloadLock) {
        downloadLocked(context, release, asset, onProgress, isCancelled)
    }

    private fun downloadLocked(
        context: Context,
        release: ReleaseInfo,
        asset: ReleaseAsset,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): DownloadResult {
        // IMP-127: HTTPS-only APK downloads. Cleartext http:// would let a
        // network MITM swap the APK before any digest check could run (and
        // unsigned digests gave the same gap), so refuse before connecting.
        if (!asset.browserDownloadUrl.startsWith("https://", ignoreCase = true)) {
            return DownloadResult.Failed(
                UpdateError.Network("Refusing cleartext (http) APK download — HTTPS only: ${asset.browserDownloadUrl}"),
            )
        }
        val dir = updatesDir(context)
        // IMP-023: prune stale cached APKs first (frees the ~150 MB the old
        // versions are still holding), then refuse up front when the volume
        // cannot hold the new APK — no half-written download to clean up.
        pruneStaleApks(context)
        val usable = usableSpaceBytes(dir)
        if (asset.sizeBytes > 0L && !hasEnoughSpace(usable, asset.sizeBytes)) {
            return DownloadResult.Failed(UpdateError.InsufficientSpace(asset.sizeBytes, usable))
        }
        val safeTag = release.tagName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val target = File(dir, "shiina-$safeTag.apk")
        // Write to a per-call temp file and publish by rename only after the stream ends:
        // a reader (or a second tap) never sees a half-written APK at the target path.
        val tmp = File(dir, "shiina-$safeTag.${System.nanoTime()}.tmp")
        fun publish() {
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
        val conn = try {
            (URL(asset.browserDownloadUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS * 4
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Shiina/${BuildConfig.VERSION_NAME}")
                setRequestProperty("Accept", "application/octet-stream")
            }
        } catch (e: Exception) {
            return DownloadResult.Failed(UpdateError.Network(describe(e)))
        }
        try {
            if (conn.responseCode !in 200..299) {
                return DownloadResult.Failed(UpdateError.Http(conn.responseCode, asset.browserDownloadUrl))
            }
            // IMP-127: automatic redirects must not downgrade https -> http
            // (the APK must never traverse cleartext, even via a redirect).
            if (!conn.url.protocol.equals("https", ignoreCase = true)) {
                return DownloadResult.Failed(
                    UpdateError.Network("Refusing cleartext (http) redirect for APK download: ${conn.url}"),
                )
            }
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: asset.sizeBytes
            var downloaded = 0L
            var cancelled = false
            conn.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        downloaded += n
                        onProgress(downloaded, total)
                        // Cooperative cancel, checked between chunks: a blocking
                        // socket read cannot be interrupted, but the next chunk
                        // boundary stops the copy at once.
                        if (isCancelled()) {
                            cancelled = true
                            break
                        }
                    }
                }
            }
            if (cancelled) {
                tmp.delete()
                return DownloadResult.Failed(UpdateError.Io("Cancelled"))
            }
            if (!tmp.isFile || tmp.length() == 0L) {
                tmp.delete()
                return DownloadResult.Failed(UpdateError.Io("Downloaded file is empty"))
            }
            // Integrity vs the release API's declared size (when it gave one):
            // a short/long file is truncated or wrong even before digest checks.
            if (asset.sizeBytes > 0L && downloaded != asset.sizeBytes) {
                tmp.delete()
                return DownloadResult.Failed(UpdateError.SizeMismatch(asset.sizeBytes, downloaded))
            }
            val expected = asset.digest
                ?.substringAfter(":", missingDelimiterValue = "")
                ?.trim()?.lowercase()
                ?.takeIf { it.isNotEmpty() }
            if (expected == null) {
                publish()
                // Still record it as ready: with no digest the file is the best
                // evidence there is, and the ready capsule/install row is how a
                // download that finished after the user left the page is offered.
                UpdateReadyStore.markReady(context, release.tagName, target, verified = false)
                return DownloadResult.Done(target, verified = false, expectedDigest = null)
            }
            val actual = sha256Hex(tmp)
            if (!actual.equals(expected, ignoreCase = true)) {
                tmp.delete()
                return DownloadResult.Failed(UpdateError.ChecksumMismatch(expected, actual))
            }
            publish()
            UpdateReadyStore.markReady(context, release.tagName, target, verified = true)
            return DownloadResult.Done(target, verified = true, expectedDigest = expected)
        } catch (e: Exception) {
            runCatching { tmp.delete() }
            return DownloadResult.Failed(
                if (e is IOException) UpdateError.Io(describe(e)) else UpdateError.Network(describe(e)),
            )
        } finally {
            conn.disconnect()
        }
    }

    suspend fun downloadAsync(
        context: Context,
        release: ReleaseInfo,
        asset: ReleaseAsset,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): DownloadResult = withContext(Dispatchers.IO) { download(context, release, asset, onProgress, isCancelled) }

    /**
     * Opens the system installer for [file] via the manifest FileProvider
     * (`<package>.fileprovider`, roots include cache/). Returns
     * [UpdateError.FileProviderMissing] when the provider is not declared and
     * [UpdateError.InstallNotAllowed] when
     * `PackageManager.canRequestPackageInstalls()` is false (the per-app
     * "install unknown apps" grant — checked live here instead of letting the
     * installer intent fail silently; minSdk 29 > API 26 so the call is safe).
     * The manifest declares `REQUEST_INSTALL_PACKAGES` (P230).
     */
    fun install(context: Context, file: File): InstallResult {
        if (!context.packageManager.canRequestPackageInstalls()) {
            return InstallResult.Failed(UpdateError.InstallNotAllowed)
        }
        if (!providerAvailable(context)) return InstallResult.Failed(UpdateError.FileProviderMissing)
        if (!file.isFile) return InstallResult.Failed(UpdateError.Io("Update file is missing"))
        // IMP-127: verify signature/version here so EVERY entry point
        // (Update page, ready capsule, download-finished auto-install) is
        // blocked from handing a tampered/wrong-signed APK to the installer.
        // The old per-caller verifyApk() calls happened on only one path.
        verifyApk(context, file)?.let { return InstallResult.Failed(it) }
        val uri = runCatching { FileProvider.getUriForFile(context, providerAuthority(context), file) }
            .getOrNull() ?: return InstallResult.Failed(UpdateError.FileProviderMissing)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            InstallResult.Opened
        }.getOrElse { InstallResult.Failed(UpdateError.Io(describe(it))) }
    }

    /**
     * Checks the downloaded file really is a newer build of this same app signed
     * by the key that signed the installed one. Android would refuse a mismatch
     * at install time anyway; failing here says why instead of dying silently.
     */
    fun verifyApk(context: Context, file: File): UpdateError? {
        val pm = context.packageManager
        val flags = android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
        val archive = pm.getPackageArchiveInfo(file.absolutePath, flags)
            ?: return UpdateError.Io("The download is not a readable APK")
        if (archive.packageName != context.packageName) {
            return UpdateError.Io("The download is a different app (${archive.packageName})")
        }
        val installed = runCatching { pm.getPackageInfo(context.packageName, flags) }.getOrNull()
        val newSigs = archive.signingInfo?.apkContentsSigners?.map { it.toCharsString() }.orEmpty()
        // IMP-127: an unsigned download has no signer to compare against the
        // installed build, so refuse it here instead of falling through.
        if (newSigs.isEmpty()) {
            return UpdateError.Io("The download is not signed, so it cannot be verified or installed.")
        }
        val oldSigs = installed?.signingInfo?.apkContentsSigners?.map { it.toCharsString() }.orEmpty()
        if (oldSigs.isNotEmpty() && newSigs.isNotEmpty() && newSigs.none { it in oldSigs }) {
            return UpdateError.Io(
                "The download is signed with a different key, so Android cannot install it over this build. " +
                    "Uninstall Shiina once, install the new APK, and updates will install in place after that.",
            )
        }
        if (installed != null && archive.longVersionCode <= installed.longVersionCode) {
            return UpdateError.Io(
                "The download is not newer than the installed build (${archive.versionName ?: "unknown"}).",
            )
        }
        return null
    }

    fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun fetchText(apiUrl: String): String {
        // IMP-127: HTTPS-only release fetches (see downloadLocked).
        require(apiUrl.startsWith("https://", ignoreCase = true)) { "Refusing cleartext (http) release fetch: $apiUrl" }
        val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "Shiina/${BuildConfig.VERSION_NAME}")
        }
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            // IMP-127: automatic redirects must not downgrade https -> http.
            if (!conn.url.protocol.equals("https", ignoreCase = true)) {
                throw IOException("Refusing cleartext (http) redirect for release fetch: ${conn.url}")
            }
            val bytes = conn.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_RELEASE_BYTES) throw IOException("release response too large")
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
            return bytes.toString(Charsets.UTF_8)
        } finally {
            conn.disconnect()
        }
    }

    private fun describe(e: Throwable): String =
        (e.message?.takeIf { it.isNotBlank() } ?: e::class.simpleName ?: "error")
}

// ------------------------------------------------------------------ composables

/** Shows when a downloaded update awaits install. Dismiss persists per version. */
@Composable
fun UpdateReadyCapsule(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    var ready by remember { mutableStateOf(UpdateReadyStore.ready(context)) }
    var error by remember { mutableStateOf<String?>(null) }
    val current = ready ?: return
    Column(
        modifier = modifier.fillMaxWidth().padding(bottom = 12.dp)
            .clip(RoundedCornerShape(22.dp)).background(c.surface).padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text("Update ${current.tagName} downloaded", style = ShiinaType.BodyStrong, color = c.ink)
        Text(
            if (current.verified) "Verified against the release SHA-256 digest."
            else "Checksum unavailable — signature not verified.",
            style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(top = 2.dp),
        )
        if (error != null) {
            Text(error!!, style = ShiinaType.Caption, color = c.bad, modifier = Modifier.padding(top = 4.dp))
        }
        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            ShiinaButton("Install update", {
                when (val r = Updater.install(context, File(current.filePath))) {
                    is InstallResult.Opened -> Unit
                    is InstallResult.Failed -> error = when (r.error) {
                        is UpdateError.FileProviderMissing ->
                            "Cannot install: no FileProvider is declared in the manifest."
                        is UpdateError.InstallNotAllowed ->
                            "Android has not allowed Shiina to install packages yet. Grant it in system " +
                                "Settings → Apps → Shiina → Install unknown apps, then tap Install again."
                        is UpdateError.Io -> "Install blocked: ${r.error.message}"
                        else -> "Install could not be opened."
                    }
                }
            }, large = false, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            ShiinaButton("Dismiss", {
                UpdateReadyStore.dismiss(context, current.tagName)
                ready = null
            }, large = false, modifier = Modifier.weight(1f))
        }
    }
}

/**
 * Mirror editor, reached from the Update page's "Update mirrors" row
 * (checklist #101: the Update page is the single update pipeline; the
 * former Releases-page section that also opened this is gone).
 */
@Composable
fun UpdateMirrorsRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    var mirrors by remember { mutableStateOf(UpdateMirrorStore.load(context)) }
    var editing by remember { mutableStateOf<Int?>(null) } // null = closed; -1 = new
    var draft by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val c = LocalShiinaColors.current

    fun refresh() { mirrors = UpdateMirrorStore.load(context) }

    PlainPage(title = "Update mirrors", onBack = onBack) {
        GroupLabel("Release sources, checked in order")
        GroupCard {
            if (mirrors.isEmpty()) {
                ListRow("No mirrors", subtitle = "The default mirror will be used", chevron = false, first = true)
            }
            mirrors.forEachIndexed { idx, url ->
                ListRow(
                    title = if (idx == 0) "Primary · $url" else url,
                    subtitle = Updater.apiUrlFor(url) ?: "Not recognised as a release URL",
                    chevron = false, first = idx == 0,
                    trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (idx > 0) {
                                Text(
                                    "Primary", style = ShiinaType.Caption, color = c.accent,
                                    modifier = Modifier.clickable {
                                        UpdateMirrorStore.setPrimary(context, idx); refresh()
                                    }.padding(horizontal = 8.dp, vertical = 8.dp),
                                )
                            }
                            Text(
                                "Edit", style = ShiinaType.Caption, color = c.ink2,
                                modifier = Modifier.clickable {
                                    draft = url; editing = idx; error = null
                                }.padding(horizontal = 8.dp, vertical = 8.dp),
                            )
                            Text(
                                "Delete", style = ShiinaType.Caption, color = c.bad,
                                modifier = Modifier.clickable {
                                    UpdateMirrorStore.remove(context, idx); refresh()
                                }.padding(horizontal = 8.dp, vertical = 8.dp),
                            )
                        }
                    },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        ShiinaButton("Add mirror", {
            draft = ""; editing = -1; error = null
        }, large = false)
        Text(
            "Mirrors are tried in order; the first that returns a readable release wins, " +
                "and failures of earlier mirrors are shown. Default: ${UpdateMirrorStore.DEFAULT_MIRROR}",
            style = ShiinaType.Hint, color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }

    if (editing != null) {
        val isNew = editing == -1
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (isNew) "Add mirror" else "Edit mirror") },
            text = {
                Column {
                    Text(
                        "github.com/<owner>/<repo>/releases or a releases/latest API URL.",
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                    Spacer(Modifier.height(8.dp))
                    BasicTextField(
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
                        value = draft, onValueChange = { draft = it },
                        singleLine = false,
                        textStyle = ShiinaType.Body.copy(color = c.ink),
                        modifier = Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp)).background(c.fill)
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                    )
                    if (error != null) {
                        Text(error!!, style = ShiinaType.Caption, color = c.bad, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val url = draft.trim()
                    if (url.isEmpty()) {
                        error = "Enter a mirror URL."
                    } else if (Updater.apiUrlFor(url) == null) {
                        error = "Not recognised: use a github.com releases page or a releases/latest URL."
                    } else {
                        if (isNew) UpdateMirrorStore.add(context, url)
                        else UpdateMirrorStore.replace(context, editing!!, url)
                        editing = null
                        refresh()
                    }
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { editing = null }) { Text("Cancel") }
            },
        )
    }
}

// --------------------------------------------------------- one-tap update page

/** Shown when Android's per-app "install unknown apps" switch is still off. */
private const val INSTALL_NOT_ALLOWED_HELP =
    "Android has not allowed Shiina to install its own updates yet. Open the switch below, allow it, then tap Update again."

private fun sizeLabel(bytes: Long): String = when {
    bytes <= 0L -> "unknown size"
    bytes >= 1024L * 1024L -> "${bytes / (1024L * 1024L)} MB"
    else -> "${bytes / 1024L} KB"
}

private fun downloadFailureText(e: UpdateError): String = when (e) {
    is UpdateError.ChecksumMismatch ->
        "The download did not match the release checksum, so it was deleted. Nothing was installed."
    is UpdateError.SizeMismatch ->
        "The download was incomplete (${sizeLabel(e.actualBytes)} of ${sizeLabel(e.expectedBytes)}), so it was deleted."
    is UpdateError.InsufficientSpace ->
        "Not enough free space to download (${sizeLabel(e.neededBytes)} needed, ${sizeLabel(e.usableBytes)} free). Nothing was downloaded."
    is UpdateError.InstallNotAllowed -> INSTALL_NOT_ALLOWED_HELP
    is UpdateError.Http -> "The release download answered HTTP ${e.code}."
    is UpdateError.FileProviderMissing -> "This build cannot hand the download to Android's installer."
    is UpdateError.Network -> "Could not reach the release: ${e.message}"
    is UpdateError.Io -> "Could not write the download: ${e.message}"
    is UpdateError.Parse, is UpdateError.NoApkAsset -> "The release did not offer a usable APK."
}

/**
 * The Update page: opening it checks once, then one button downloads and hands
 * the APK straight to Android's installer, so updating never needs a computer.
 * Every state says what actually happened (check failed, checksum mismatch,
 * install permission missing) instead of pretending success.
 */
@Composable
fun UpdateAppPage(onBack: () -> Unit, onOpenMirrors: (() -> Unit)? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var checked by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<UpdateCheckResult?>(null) }
    // The download itself lives in UpdateDownloadService, not on this page:
    // leaving the page (or locking the phone) must not cancel it, so the page
    // only observes the shared state and starts the service.
    val download by UpdateDownloadBus.state.collectAsState()
    val busy = download.phase == UpdateDownloadPhase.Downloading
    var prevPhase by remember { mutableStateOf(download.phase) }
    var error by remember { mutableStateOf<String?>(null) }
    var ready by remember { mutableStateOf(UpdateReadyStore.ready(context)) }
    var installerShown by remember { mutableStateOf(false) }
    // IMP-176: channel, changelog, cached-APK cache.
    var channel by remember(context) { mutableStateOf(UpdateChannelStore.load(context)) }
    var cachedApks by remember(context) { mutableStateOf<List<Updater.CachedApk>>(emptyList()) }
    var cacheNote by remember { mutableStateOf<String?>(null) }
    var notesExpanded by remember { mutableStateOf(false) }

    fun refreshCachedApks() {
        // IMP-176: directory IO off the main thread; the list is swapped in
        // once the scan returns so the page never blocks on listFiles().
        scope.launch(Dispatchers.IO) {
            val scanned = runCatching {
                val dir = Updater.updatesDir(context)
                val keep = UpdateReadyStore.ready(context)?.filePath
                Updater.cachedApkList(dir.listFiles()?.toList().orEmpty(), keep)
            }.getOrDefault(emptyList())
            withContext(Dispatchers.Main) { cachedApks = scanned }
        }
    }

    LaunchedEffect(context) { refreshCachedApks() }

    fun check() {
        if (checking || busy) return
        checking = true
        error = null
        installerShown = false
        val useChannel = channel
        scope.launch {
            result = Updater.checkForUpdateAsync(context, channel = useChannel)
            checking = false
            checked = true
            refreshCachedApks()
        }
    }

    fun install(file: File) {
        val check = Updater.verifyApk(context, file)
        if (check != null) {
            error = downloadFailureText(check)
            return
        }
        when (val r = Updater.install(context, file)) {
            is InstallResult.Opened -> {
                installerShown = true
                error = null
            }
            is InstallResult.Failed -> error = when (val e = r.error) {
                is UpdateError.InstallNotAllowed -> INSTALL_NOT_ALLOWED_HELP
                is UpdateError.FileProviderMissing ->
                    "This build cannot hand the download to Android's installer."
                is UpdateError.Io -> "Could not open the installer: ${e.message}"
                else -> "Could not open the installer."
            }
        }
    }

    fun downloadAndInstall(release: ReleaseInfo, asset: ReleaseAsset) {
        if (busy) return
        error = null
        installerShown = false
        if (!UpdateDownloadService.start(context, release, asset)) {
            error = "Could not start the download. Try again."
        }
    }

    // One check per visit: the page opens already knowing whether there is
    // something to install, so updating is a single tap.
    LaunchedEffect(Unit) { if (!checked) check() }

    // A download finishing under this page installs straight away, as before;
    // one finishing while the user is elsewhere has already marked itself
    // ready (capsule + notification) and is offered by the rows below, so
    // reopening the page must not pop the installer on its own. prevPhase
    // starts at whatever phase the page was opened with.
    LaunchedEffect(download.phase) {
        when (download.phase) {
            UpdateDownloadPhase.Done -> if (prevPhase != UpdateDownloadPhase.Done) {
                ready = UpdateReadyStore.ready(context)
                refreshCachedApks()
                cacheNote = null
                download.filePath?.let { install(File(it)) }
            }
            UpdateDownloadPhase.Failed -> if (prevPhase != UpdateDownloadPhase.Failed) {
                download.error?.let { error = downloadFailureText(it) }
            }
            else -> Unit
        }
        prevPhase = download.phase
    }

    val available = result as? UpdateCheckResult.Available
    val asset = available?.let { Updater.preferredApk(it.release) }
    val upToDate = result as? UpdateCheckResult.UpToDate
    // Notes for the newest release on the chosen channel, shown whether an
    // update is available or the build is already current so the viewer is
    // reachable on every check, not only when there is something to install.
    val notesRelease: ReleaseInfo? = available?.release ?: upToDate?.release
    // Start collapsed: expansion follows the release tag, so a re-check or
    // channel switch shows the new release's notes collapsed.
    LaunchedEffect(notesRelease?.tagName) { notesExpanded = false }
    val notes = notesRelease?.let { Updater.displayNotes(it.body) }
    val totalCachedBytes = cachedApks.filter { !it.isPartial }.sumOf { it.sizeBytes }
    val clearableBytes = Updater.clearableApkBytes(cachedApks)
    val keptCached = cachedApks.firstOrNull { it.isKept }

    PlainPage(title = "Update", onBack = onBack) {
        // Checklist #101: the single update pipeline. The check-status line
        // and the mirrors entry below carry over the former Releases-page
        // section's honest reporting (up-to-date via which mirror, and the
        // first-answer-wins order) without the second pipeline that used to
        // sit there; the download + install below is unchanged.
        GroupCard {
            ListRow("This build", subtitle = BuildConfig.VERSION_NAME, chevron = false, first = true)
            ListRow(
                title = when (val r = result) {
                    null -> "Checked against the release mirrors in order"
                    is UpdateCheckResult.UpToDate -> "Up to date (${r.tagName} via ${r.mirror})"
                    is UpdateCheckResult.Available -> "Version ${r.release.tagName} is available"
                    is UpdateCheckResult.Failed ->
                        "Check failed on every mirror - this does not mean you are up to date"
                },
                chevron = false,
            )
            if (onOpenMirrors != null) {
                ListRow("Update mirrors", subtitle = "Release sources, checked in order") { onOpenMirrors() }
            }
        }
        Spacer(Modifier.height(16.dp))

        // IMP-176 channel toggle: Stable (default) never offers a
        // pre-release; Pre-release also counts them. Toggling re-checks.
        GroupLabel("Release channel")
        GroupCard {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (channel == UpdateChannel.PRERELEASE) "Pre-release" else "Stable",
                        style = ShiinaType.Body, color = LocalShiinaColors.current.ink,
                    )
                    Text(
                        if (channel == UpdateChannel.PRERELEASE) {
                            "Also offers pre-releases when they are newer."
                        } else {
                            "Only finished releases are offered."
                        },
                        style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
                    )
                }
                // One control, not two: this switch is the toggle. The two
                // chips would read as a second, competing control, so they
                // are not offered alongside it.
                ShiinaSwitch(
                    checked = channel == UpdateChannel.PRERELEASE,
                    onCheckedChange = { on ->
                        channel = if (on) UpdateChannel.PRERELEASE else UpdateChannel.STABLE
                        UpdateChannelStore.save(context, channel)
                        checked = false
                        check()
                    },
                )
            }
            Spacer(Modifier.height(6.dp))
        }
        Spacer(Modifier.height(16.dp))

        // One primary button, swapping in place (never a second button stacked
        // under it): checking → update available → already downloaded → busy.
        // While a download runs its progress and Cancel live in its
        // notification, so the button just says so and stays disabled.
        val readyNow = ready
        when {
            busy -> ShiinaButton(
                "Downloading…",
                {},
                enabled = false, large = false,
            )
            checking -> ShiinaButton(
                "Checking…",
                {},
                enabled = false, large = false,
            )
            available != null && asset != null -> ShiinaButton(
                "Update to ${available.release.tagName}",
                { downloadAndInstall(available.release, asset) },
                large = false,
            )
            readyNow != null -> ShiinaButton(
                "Install ${readyNow.tagName}",
                { install(File(readyNow.filePath)) },
                large = false,
            )
            else -> ShiinaButton(
                "Check updates",
                { check() },
                large = false,
            )
        }

        // IMP-127: surface the download/check state on the page itself —
        // progress bar while downloading, a plain error line + Retry when a
        // check or download failed, and the installer-opened confirmation.
        // (Errors used to be set on state that nothing rendered.)
        if (busy) {
            Spacer(Modifier.height(12.dp))
            val total = download.totalBytes
            val done = download.downloadedBytes
            if (total > 0L) {
                LinearProgressIndicator(
                    progress = { (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "Downloading ${download.tagName ?: ""} — ${AppFacts.formatBytes(done)} of ${AppFacts.formatBytes(total)} (${(done * 100L / total).coerceIn(0L, 100L)}%)",
                    style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                Text(
                    "Downloading ${download.tagName ?: ""}…",
                    style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
                )
            }
        }
        // IMP-056: the same pre-download digest assurance the dialog shows,
        // so neither surface reads as an alarming pre-check mismatch.
        if (available != null && asset != null && !busy) {
            Spacer(Modifier.height(8.dp))
            Text(
                Updater.verificationLabel(false, asset.digest != null),
                style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
            )
        }
        if (error != null && error != INSTALL_NOT_ALLOWED_HELP) {
            Spacer(Modifier.height(12.dp))
            Text(error!!, style = ShiinaType.Body, color = LocalShiinaColors.current.bad)
            Spacer(Modifier.height(8.dp))
            ShiinaButton(
                "Retry",
                {
                    val rel = available?.release
                    val a = asset
                    when {
                        rel != null && a != null -> downloadAndInstall(rel, a)
                        ready != null -> install(File(ready!!.filePath))
                        else -> check()
                    }
                },
                enabled = !busy && !checking,
                large = false,
            )
        }
        if (installerShown && error == null) {
            Spacer(Modifier.height(12.dp))
            Text(
                "The system installer is open — finish there to complete the update.",
                style = ShiinaType.Caption, color = LocalShiinaColors.current.ink2,
            )
        }
        if (error == INSTALL_NOT_ALLOWED_HELP) {
            Spacer(Modifier.height(10.dp))
            ShiinaButton(
                "Open install permission",
                {
                    val intent = Intent(
                        android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}"),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent) }
                        .onFailure { error = "Could not open that settings page on this phone." }
                },
                large = false,
            )
        }

        // IMP-127: a failed check is an error state, not "up to date" — show
        // each mirror's failure reason and offer Retry (the error block above
        // covers download/install failures; check failures land in `result`).
        val checkFailed = result as? UpdateCheckResult.Failed
        if (checkFailed != null && error == null) {
            Spacer(Modifier.height(12.dp))
            Text(
                "Update check failed:",
                style = ShiinaType.Body, color = LocalShiinaColors.current.bad,
            )
            checkFailed.failures.forEach { failure ->
                Spacer(Modifier.height(4.dp))
                Text(
                    "- ${failure.mirror}: ${failure.detail}",
                    style = ShiinaType.Caption, color = LocalShiinaColors.current.bad,
                )
            }
            Spacer(Modifier.height(8.dp))
            ShiinaButton(
                "Retry check",
                { check() },
                enabled = !busy && !checking,
                large = false,
            )
        }

        // IMP-176 changelog viewer: notes for the newest release on the
        // chosen channel, shown whether an update is available or the
        // build is already current. Collapsed it shows title plus a short
        // preview; expanded it renders the full body through the shared
        // MarkdownText. The auto-prompt dialog shows the same notes.
        if (notesRelease != null) {
            Spacer(Modifier.height(16.dp))
            val heading = when {
                available != null -> "What's new in ${notesRelease.tagName}"
                notesRelease.prerelease -> "Current pre-release ${notesRelease.tagName}"
                else -> "Release notes for ${notesRelease.tagName}"
            }
            GroupLabel(heading)
            GroupCard {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    if (notesRelease.title.isNotBlank() && notesRelease.title != notesRelease.tagName) {
                        Text(notesRelease.title, style = ShiinaType.Body, color = LocalShiinaColors.current.ink)
                        Spacer(Modifier.height(6.dp))
                    }
                    if (available == null) {
                        Text(
                            "You are up to date on the ${if (channel == UpdateChannel.PRERELEASE) "pre-release" else "stable"} channel.",
                            style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                    if (notesRelease.prerelease) {
                        Text(
                            "Pre-release",
                            style = ShiinaType.Caption, color = LocalShiinaColors.current.accent,
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                    if (!notes.isNullOrBlank()) {
                        if (notesExpanded) {
                            com.example.shiina.chat.MarkdownText(notes)
                        } else {
                            Text(
                                notes.take(280).trimEnd() + if (notes.length > 280) "\u2026" else "",
                                style = ShiinaType.Body, color = LocalShiinaColors.current.ink2,
                            )
                        }
                        if (notes.length > 280 || notesRelease.htmlUrl.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    if (notesExpanded) "Show less" else "Read full notes",
                                    style = ShiinaType.Caption, color = LocalShiinaColors.current.accent,
                                    modifier = Modifier.clickable { notesExpanded = !notesExpanded }
                                        .padding(horizontal = 4.dp, vertical = 6.dp),
                                )
                                if (notesRelease.htmlUrl.startsWith("http")) {
                                    Spacer(Modifier.width(12.dp))
                                    Text(
                                        "View release online", style = ShiinaType.Caption,
                                        color = LocalShiinaColors.current.accent,
                                        modifier = Modifier.clickable {
                                            runCatching {
                                                context.startActivity(
                                                    Intent(Intent.ACTION_VIEW, Uri.parse(notesRelease.htmlUrl))
                                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                                )
                                            }
                                        }.padding(horizontal = 4.dp, vertical = 6.dp),
                                    )
                                }
                            }
                        }
                    } else {
                        Text(
                            "No release notes were provided for this version.",
                            style = ShiinaType.Body, color = LocalShiinaColors.current.ink2,
                        )
                        if (notesRelease.htmlUrl.startsWith("http")) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "View release online", style = ShiinaType.Caption,
                                color = LocalShiinaColors.current.accent,
                                modifier = Modifier.clickable {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse(notesRelease.htmlUrl))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                    }
                                }.padding(vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        } else if (result is UpdateCheckResult.Failed) {
            Spacer(Modifier.height(16.dp))
            GroupLabel("Release notes")
            GroupCard {
                Text(
                    "Notes are unavailable because the update check failed on every mirror. Use Check updates above to try again.",
                    style = ShiinaType.Body, color = LocalShiinaColors.current.ink2,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }

        // IMP-176 cached-APK cleaner: lists each cached file with its size,
        // marks the ready update as kept, and frees everything else.
        Spacer(Modifier.height(16.dp))
        GroupLabel("Cached updates")
        GroupCard {
            if (cachedApks.isEmpty()) {
                ListRow(
                    title = "Downloaded APKs on this phone",
                    subtitle = "Nothing cached right now.",
                    chevron = false, first = true,
                )
            } else {
                cachedApks.forEachIndexed { idx, cached ->
                    val suffix = when {
                        cached.isKept -> " \u00B7 kept (ready to install)"
                        cached.isPartial -> " \u00B7 partial download"
                        else -> ""
                    }
                    ListRow(
                        title = cached.name,
                        subtitle = "${sizeLabel(cached.sizeBytes)}$suffix",
                        chevron = false, first = idx == 0,
                    )
                }
                ListRow(
                    title = "Total cached",
                    subtitle = buildString {
                        append(sizeLabel(totalCachedBytes))
                        if (keptCached != null) append(" \u00B7 keeping ${sizeLabel(keptCached.sizeBytes)}")
                        if (clearableBytes > 0L) append(" \u00B7 ${sizeLabel(clearableBytes)} can be cleared")
                    },
                    chevron = false,
                )
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                ShiinaButton(
                    "Clear cached APKs",
                    {
                        scope.launch(Dispatchers.IO) {
                            val freed = Updater.clearCachedApks(context)
                            withContext(Dispatchers.Main) {
                                refreshCachedApks()
                                ready = UpdateReadyStore.ready(context)
                                cacheNote = if (freed > 0L) {
                                    "Freed ${sizeLabel(freed)} of cached APKs."
                                } else if (keptCached != null) {
                                    "Nothing to clear \u2014 only the ready update is kept."
                                } else {
                                    "Nothing to clear."
                                }
                            }
                        }
                    },
                    enabled = clearableBytes > 0L && !busy,
                    large = false,
                )
                if (keptCached != null) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Keeping ${sizeLabel(keptCached.sizeBytes)} (ready to install).",
                        style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
                    )
                }
                if (busy) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Unavailable while a download runs.",
                        style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
                    )
                }
            }
            if (cacheNote != null) {
                Text(
                    cacheNote!!, style = ShiinaType.Caption, color = LocalShiinaColors.current.ink2,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

// ------------------------------------------------------------------ auto update popup

@Composable
private fun UpdateDetailLine(label: String, value: String) {
    val c = LocalShiinaColors.current
    Column(Modifier.padding(bottom = 6.dp)) {
        Text(label, style = ShiinaType.Caption, color = c.ink3)
        Text(value, style = ShiinaType.Body, color = c.ink)
    }
}

/**
 * Startup "update available" popup. Collapsed it only names the new and
 * current versions; expanding shows the release title, published time, APK
 * name/size/checksum status, release notes and the release link. "Update
 * now" starts the same download service the Update page uses; "Remind me
 * later" snoozes this version until the next app open ([UpdatePromptStore]).
 */
@Composable
fun UpdateAvailableDialog(
    release: ReleaseInfo,
    error: String? = null,
    onUpdateNow: () -> Unit,
    onRemindLater: () -> Unit,
    onDismiss: () -> Unit = onRemindLater,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    var expanded by remember(release.tagName) { mutableStateOf(false) }
    val asset = Updater.preferredApk(release)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Update available", style = ShiinaType.Title, color = c.ink) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    "Version ${release.tagName} is available. You have ${BuildConfig.VERSION_NAME}.",
                    style = ShiinaType.Body, color = c.ink2,
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth()
                        .clickable { expanded = !expanded }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (expanded) "Hide details" else "Show details",
                        style = ShiinaType.Caption.copy(
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                        ),
                        color = c.accent,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        if (expanded) "\u25BE" else "\u25B8",
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                }
                if (expanded) {
                    Column(
                        Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                    ) {
                        if (release.title.isNotBlank() && release.title != release.tagName) {
                            UpdateDetailLine("Release", release.title)
                        }
                        if (release.publishedAt.isNotBlank()) {
                            UpdateDetailLine("Published", release.publishedAt)
                        }
                        if (asset != null) {
                            UpdateDetailLine(
                                "Download",
                                "${asset.name} \u00B7 ${sizeLabel(asset.sizeBytes)}",
                            )
                            UpdateDetailLine(
                                "Checksum",
                                Updater.verificationLabel(false, asset.digest != null),
                            )
                        }
                        UpdateDetailLine("What's new", "")
                        if (release.body.isNotBlank()) {
                            com.example.shiina.chat.MarkdownText(Updater.displayNotes(release.body))
                        } else {
                            Text(
                                "No release notes were provided.",
                                style = ShiinaType.Body, color = c.ink2,
                            )
                        }
                        if (release.htmlUrl.startsWith("http")) {
                            Text(
                                "View release",
                                style = ShiinaType.Caption,
                                color = c.accent,
                                modifier = Modifier.clickable {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse(release.htmlUrl))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                    }
                                }.padding(vertical = 4.dp),
                            )
                        }
                    }
                }
                if (error != null) {
                    Text(
                        error, style = ShiinaType.Caption, color = c.bad,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onUpdateNow, enabled = asset != null) {
                Text(
                    if (asset != null) "Update now" else "No APK available",
                    color = if (asset != null) c.accent else c.ink3,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onRemindLater) {
                Text("Remind me later", color = c.ink2)
            }
        },
        containerColor = c.surface,
    )
}

/**
 * Silent auto-check mounted once at the app root ([ShiinaRoot]). On open and
 * on every resume it asks the mirrors; only an actionable newer release
 * (with an APK, not already downloaded, not snoozed) pops the dialog — a
 * failed or up-to-date check stays silent and is never shown as a popup.
 * [suppress] (Update page open, drawer open, quit prompt showing) hides the
 * dialog and snoozes that version instead of double-prompting.
 */
@Composable
fun UpdateAutoPromptHost(enabled: Boolean, suppress: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var available by remember { mutableStateOf<ReleaseInfo?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    var resumeTick by remember { mutableIntStateOf(0) }
    val download by UpdateDownloadBus.state.collectAsState()

    DisposableEffect(Unit) {
        UpdatePromptStore.onAppOpened(context)
        onDispose { }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun runCheck() {
        if (!enabled || checking) return
        if (download.phase == UpdateDownloadPhase.Downloading) {
            available = null
            return
        }
        // IMP-023: 6-hour cooldown on automatic checks (persisted in
        // UpdatePromptStore). Without this every ON_RESUME burned a GitHub
        // API request against the 60/hr quota. Manual checks on the Update
        // page call checkForUpdateAsync directly and are never gated.
        if (!UpdatePromptStore.claimAutoCheck(context)) return
        checking = true
        scope.launch {
            // IMP-023: prune stale cached APKs on the automatic path too, so
            // old ~150 MB downloads do not accumulate between manual updates.
            withContext(Dispatchers.IO) { runCatching { Updater.pruneStaleApks(context) } }
            val r = Updater.checkForUpdateAsync(context)
            checking = false
            if (r is UpdateCheckResult.Available) {
                val readyTag = UpdateReadyStore.ready(context)?.tagName
                // Only prompt when there is an APK to install: the ready
                // capsule already covers a downloaded update, and the Update
                // page reports a release with no APK when asked manually.
                if (Updater.preferredApk(r.release) != null &&
                    readyTag != r.release.tagName &&
                    UpdatePromptStore.shouldPrompt(context, r.release.tagName)
                ) {
                    available = r.release
                    error = null
                }
            }
            // UpToDate / Failed: silent here — never a popup.
        }
    }

    LaunchedEffect(enabled) { if (enabled) runCheck() }
    LaunchedEffect(resumeTick) { if (resumeTick > 0 && enabled) runCheck() }
    LaunchedEffect(suppress) {
        if (suppress) {
            available?.let { UpdatePromptStore.snooze(context, it.tagName) }
            available = null
        }
    }
    LaunchedEffect(download.phase) {
        if (download.phase == UpdateDownloadPhase.Downloading) available = null
    }

    val release = available ?: return
    if (suppress) return
    UpdateAvailableDialog(
        release = release,
        error = error,
        onUpdateNow = {
            val asset = Updater.preferredApk(release)
            when {
                asset == null ->
                    error = "This release has no APK to install."
                UpdateDownloadService.start(context, release, asset) -> {
                    UpdatePromptStore.clear(context)
                    available = null
                    error = null
                }
                else ->
                    error = "Could not start the download. Try again from the Update page."
            }
        },
        onRemindLater = {
            UpdatePromptStore.snooze(context, release.tagName)
            available = null
            error = null
        },
    )
}
