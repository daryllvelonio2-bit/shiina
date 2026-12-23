package com.example.shiina.miniapps

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.example.shiina.core.miniapp.AppOrigin
import com.example.shiina.core.miniapp.DataCheck
import com.example.shiina.core.miniapp.DataProblem
import com.example.shiina.core.miniapp.ImportedData
import com.example.shiina.core.miniapp.ImportedDataException
import com.example.shiina.core.miniapp.InstallResult
import com.example.shiina.core.miniapp.ManifestCheck
import com.example.shiina.core.miniapp.MiniAppManifest
import com.example.shiina.core.miniapp.MiniAppPackage
import com.example.shiina.core.miniapp.PackageContent
import com.example.shiina.core.miniapp.PackageException
import com.example.shiina.core.miniapp.PackageMeta
import com.example.shiina.core.miniapp.PackageProblem
import com.example.shiina.core.miniapp.SaveOutcome
import com.example.shiina.core.ShiinaJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * P212–P213 transfer: `.shiinaapp` (zip) import/export and the market.
 *
 * Import accepts local files (`OpenDocument`/`GetContent` content URIs) and
 * URL zips; both are size-capped at the core package limit (5 MB packed and
 * unpacked, [MiniAppPackage]) and validated by [MiniAppPackage.read] +
 * [ManifestCheck.issues] (+ [ImportedData.check] for bundled data) before
 * anything installs. Install goes through `MiniAppSaver.install`
 * (ManifestCheck + UiProbe + store.create, which snapshots v1 under
 * `versions/`); bundled `data.db` is copied only after that check, and a
 * data failure still leaves the (empty) app installed, reported honestly.
 *
 * Export excludes data by default ([MiniAppPackage.stripBindings] clears
 * notification app bindings); with-data uses `MiniAppPackage.exportData`.
 * Both write to `cacheDir/miniapp-export/<uuid>/` and share via the existing
 * `<package>.fileprovider` (files-path covers `files/`; cache-path covers
 * `cache/` — see `res/xml/file_paths.xml`), never a custom provider.
 *
 * Market: user-saved repo URLs persisted in `files/miniapps/market-repos.json`.
 * Sync is honest: it only fetches a validated `miniapps/index.json` from a
 * saved GitHub repo (`owner/repo` on raw main), verifies each entry's size
 * and SHA-256, and hands packages to the import preview. No fake catalog:
 * with no saved repos the screen is an empty state.
 */
object MiniAppTransfer {
    private const val IMPORT_DIR = "miniapp-import"
    private const val EXPORT_DIR = "miniapp-export"
    const val MAX_NOTE = 200
    private val UNSAFE_NAME = Regex("[^\\p{L}\\p{N}._ -]")

    class TooLarge(val bytes: Long, val entries: Int) : Exception("package of $bytes bytes, $entries entries is over the limit")

    // ---- Export ----

    /** Total user rows, for the include-data warning. Reads the DB; call off-main. */
    fun dataRows(context: Context, appId: String): Int =
        MiniAppsRuntime.get(context).store.engine(appId, MiniAppsRuntime.get(context).zone).counts().values.sum()

    /**
     * Packs [appId] and writes `<name>.shiinaapp` under the export cache dir.
     * Throws [TooLarge] over the core limits; verifies the bytes read back.
     */
    fun export(context: Context, appId: String, withData: Boolean): Uri {
        val runtime = MiniAppsRuntime.get(context)
        val store = runtime.store
        val entry = store.entry(appId) ?: throw IOException("no mini app $appId")
        val m = MiniAppPackage.stripBindings(store.manifest(appId))
        val files = store.files(appId).keys.associateWith { p ->
            store.read(appId, p) ?: throw IOException("file $p vanished")
        }
        val note = store.versions(appId).lastOrNull { it.version == entry.version }?.note.orEmpty()
        val data = if (withData) exportData(context, appId) else null
        val content = PackageContent(
            m, files,
            PackageMeta(shiinaVersion = appVersionName(context), lib = m.lib, note = note, withData = withData),
            data,
        )
        val packed = MiniAppPackage.export(content)
        if (!fits(content, packed)) throw TooLarge(packed.size.toLong(), entries(content))
        MiniAppPackage.read(packed).getOrElse { throw IOException("exported package does not read back: ${it.message}", it) }
        return writeExportFile(context, exportFileName(m.name)) { it.writeBytes(packed) }
    }

    private fun appVersionName(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }.getOrDefault("")

    private fun exportData(context: Context, appId: String): ByteArray {
        val dir = File(context.cacheDir, EXPORT_DIR).resolve(UUID.randomUUID().toString()).apply { mkdirs() }
        try {
            val out = dir.resolve("data.db")
            MiniAppPackage.exportData(MiniAppsRuntime.get(context).store.db(appId), out, AndroidSqlOpener)
            if (out.length() > MiniAppPackage.MAX_BYTES) throw TooLarge(out.length(), 0)
            return out.readBytes()
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun entries(c: PackageContent) = c.files.size + 2 + (if (c.data != null) 1 else 0)

    internal fun fits(content: PackageContent, packed: ByteArray): Boolean {
        if (packed.size > MiniAppPackage.MAX_BYTES || entries(content) > MiniAppPackage.MAX_FILES) return false
        var total = 0L
        ZipInputStream(packed.inputStream()).use { zip ->
            val buf = ByteArray(64 * 1024)
            while (zip.nextEntry != null) {
                while (true) {
                    val n = zip.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MiniAppPackage.MAX_BYTES) return false
                }
            }
        }
        return true
    }

    fun exportFileName(name: String): String =
        name.replace(UNSAFE_NAME, "_").trim('.', '_', ' ').take(60).ifEmpty { "mini-app" } + ".shiinaapp"

    /** Writes [fill] to a fresh export dir and returns a FileProvider URI for it. */
    fun writeExportFile(context: Context, name: String, fill: (File) -> Unit): Uri {
        val root = File(context.cacheDir, EXPORT_DIR)
        val cutoff = System.currentTimeMillis() - KEEP_EXPORT_MS
        root.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.deleteRecursively() }
        val out = File(root, UUID.randomUUID().toString()).apply { mkdirs() }.resolve(name)
        fill(out)
        return FileProvider.getUriForFile(context, context.packageName + ".fileprovider", out)
    }

    private const val KEEP_EXPORT_MS = 24 * 60 * 60 * 1000L

    // ---- Import: bytes ----

    /** Local file (SAF) bytes, capped at the packed limit + 1. Own authority rejected. */
    suspend fun readLocalBytes(context: Context, uri: Uri): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            if (!acceptsUri(uri.scheme, uri.authority, context.packageName)) {
                throw PackageException("uri ${uri.scheme}://${uri.authority} is not accepted", PackageProblem.NotAllowed)
            }
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("cannot read the file")
            input.use(::readLimited)
        }
    }

    internal fun acceptsUri(scheme: String?, authority: String?, ownPackage: String): Boolean =
        scheme.equals(ContentResolver.SCHEME_CONTENT, ignoreCase = true) && !authority.isNullOrEmpty() &&
            authority != ownPackage && !authority.startsWith("$ownPackage.")

    /** URL zip bytes via HttpURLConnection: timeouts, no silent >5MB, redirects followed. */
    suspend fun readUrlBytes(urlText: String): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            val url = URL(urlText.trim())
            if (url.protocol != "https" && url.protocol != "http") {
                throw PackageException("only http(s) package URLs are accepted", PackageProblem.NotAllowed)
            }
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Shiina")
                setRequestProperty("Accept", "application/zip, application/octet-stream, */*")
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) throw IOException("server returned HTTP $code")
                if (conn.contentLengthLong > MiniAppPackage.MAX_BYTES) {
                    throw PackageException("package is larger than 5 MB", PackageProblem.TooLarge)
                }
                conn.inputStream.use(::readLimited)
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun readLimited(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > MiniAppPackage.MAX_BYTES) {
                throw PackageException("package is larger than 5 MB", PackageProblem.TooLarge)
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    // ---- Import: preview + install ----

    /** What the import screen shows: parsed package, size, manifest issues, data check. */
    class Preview(val content: PackageContent, val size: Long, val issues: List<String>, val data: DataCheck?)

    suspend fun preview(context: Context, bytes: ByteArray): Result<Preview> = withContext(Dispatchers.IO) {
        previewOf(bytes) { d, m -> withDataFile(context, d) { ImportedData.check(it, m, AndroidSqlOpener) } }
    }

    internal fun previewOf(bytes: ByteArray, checkData: (ByteArray, MiniAppManifest) -> DataCheck): Result<Preview> =
        MiniAppPackage.read(bytes).map { c ->
            val m = MiniAppPackage.stripBindings(c.manifest)
            val issues = ManifestCheck.issues(m, c.files.keys)
            Preview(c.copy(manifest = m), bytes.size.toLong(), issues, c.data?.let { checkData(it, m) })
        }

    /** Installs a previewed package; bundled data is copied only if it checks out. */
    suspend fun install(context: Context, content: PackageContent, origin: AppOrigin): InstallResult =
        withContext(Dispatchers.IO) {
            val runtime = MiniAppsRuntime.get(context)
            installWith(content, origin, runtime::install) { id, data ->
                withDataFile(context, data) { runtime.store.importData(id, it) }
            }
        }

    internal suspend fun installWith(
        content: PackageContent,
        origin: AppOrigin,
        save: suspend (MiniAppManifest, Map<String, ByteArray>, AppOrigin, String) -> SaveOutcome,
        importData: (String, ByteArray) -> Int,
    ): InstallResult {
        require(origin != AppOrigin.Own) { "imported mini apps are never own" }
        val m = MiniAppPackage.stripBindings(content.manifest)
        val outcome = save(m, content.files, origin, content.meta.note.take(MAX_NOTE))
        val saved = outcome as? SaveOutcome.Saved ?: return InstallResult(outcome)
        val data = content.data ?: return InstallResult(outcome)
        return try {
            InstallResult(outcome, dataRows = importData(saved.entry.id, data))
        } catch (e: Exception) {
            InstallResult(outcome, dataError = (e as? ImportedDataException)?.problem ?: DataProblem.CopyFailed)
        }
    }

    private fun <T> withDataFile(context: Context, data: ByteArray, block: (File) -> T): T {
        val dir = File(context.cacheDir, IMPORT_DIR).resolve(UUID.randomUUID().toString()).apply { mkdirs() }
        try {
            val f = dir.resolve("data.db").apply { writeBytes(data) }
            return block(f)
        } finally {
            dir.deleteRecursively()
        }
    }
}

// ---- Market (P212): user-saved repos, validated sync only ----

@Serializable
data class MarketApp(val name: String, val title: String, val description: String, val bytes: Long, val sha256: String)

@Serializable
internal data class MarketIndexDoc(val version: Int, val apps: List<MarketApp>)

@Serializable
internal data class MarketReposDoc(val repos: List<String> = emptyList())

object MiniAppMarket {
    const val MAX_INDEX_BYTES = 128L * 1024
    const val MAX_APPS = 100
    private val repoPattern = Regex("[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9_][A-Za-z0-9_.-]{0,99}")
    private val namePattern = Regex("[a-z0-9]+(-[a-z0-9]+)*")
    private val hash = Regex("[0-9a-f]{64}")
    private val json = ShiinaJson.lenientKeys

    fun validRepo(value: String) = repoPattern.matches(value.trim()) &&
        value.substringAfter('/').trim('.').isNotEmpty()

    fun validName(value: String) = value.length <= 64 && namePattern.matches(value)

    fun reposFile(context: Context): File = File(File(context.filesDir, MiniAppsRuntime.ROOT), "market-repos.json")

    fun savedRepos(context: Context): List<String> = runCatching {
        val f = reposFile(context)
        if (!f.isFile) emptyList()
        else json.decodeFromString(MarketReposDoc.serializer(), f.readText()).repos.filter { validRepo(it) }
    }.getOrDefault(emptyList())

    fun saveRepos(context: Context, repos: List<String>) {
        val f = reposFile(context)
        f.parentFile?.mkdirs()
        val clean = repos.map { it.trim() }.filter { validRepo(it) }.distinct()
        f.writeText(json.encodeToString(MarketReposDoc.serializer(), MarketReposDoc(clean)))
    }

    /** Reads+validates a repo's `miniapps/index.json`. Blocking; call off-main. */
    fun list(repo: String): List<MarketApp> {
        require(validRepo(repo)) { "bad repository" }
        val (owner, name) = repo.trim().split('/')
        val bytes = fetch("https://raw.githubusercontent.com/$owner/$name/main/miniapps/index.json", MAX_INDEX_BYTES)
        val doc = json.decodeFromString(MarketIndexDoc.serializer(), bytes.decodeToString(throwOnInvalidSequence = true))
        require(doc.version == 1 && doc.apps.size <= MAX_APPS && doc.apps.distinctBy { it.name }.size == doc.apps.size) { "bad index" }
        require(doc.apps.all { a ->
            validName(a.name) && a.title.isNotBlank() && a.title.length <= 80 && a.description.length <= 300 &&
                a.bytes in 1..MiniAppPackage.MAX_BYTES && hash.matches(a.sha256)
        }) { "bad index entry" }
        return doc.apps
    }

    /** Downloads one entry's package; size and SHA-256 must match the index. Blocking. */
    fun download(repo: String, app: MarketApp): ByteArray {
        require(validRepo(repo)) { "bad repository" }
        require(validName(app.name) && app.bytes in 1..MiniAppPackage.MAX_BYTES && hash.matches(app.sha256)) { "bad entry" }
        val (owner, name) = repo.trim().split('/')
        val bytes = fetch(
            "https://raw.githubusercontent.com/$owner/$name/main/miniapps/${app.name}.shiinaapp",
            app.bytes,
        )
        require(bytes.size.toLong() == app.bytes) { "size does not match the directory" }
        require(sha256(bytes) == app.sha256) { "checksum does not match the directory" }
        return bytes
    }

    private fun fetch(urlText: String, limit: Long): ByteArray {
        val conn = (URL(urlText).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", "Shiina")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > limit) throw IllegalArgumentException("larger than $limit bytes")
                    out.write(buf, 0, n)
                }
                return out.toByteArray()
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun sha256(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
