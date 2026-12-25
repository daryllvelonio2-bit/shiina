package com.example.shiina.core.model

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * IMP-104: refreshes [ModelFacts] from a remote `catalog.json` (the bundled asset's `{"providers": ...}` shape),
 * at most once per [maxAge], and persists the last good copy to [cacheFile]. A failed fetch, non-200 reply, or
 * invalid payload keeps the current facts; [loadCached] installs a previously saved copy without any network.
 */
class ModelFactsCatalogRefresh(
    http: OkHttpClient,
    private val cacheFile: File? = null,
    private val now: () -> Instant = Instant::now,
    private val maxAge: Duration = Duration.ofHours(6),
) {
    private val http = http.newBuilder().callTimeout(2500, TimeUnit.MILLISECONDS).build()
    private val mutex = Mutex()
    private var checkedAt: Instant? = null

    /** Installs the last good catalog saved in [cacheFile] into [ModelFacts] without network; false when absent or invalid. */
    fun loadCached(): Boolean {
        val file = cacheFile ?: return false
        val text = runCatching { if (file.isFile) file.readText() else null }.getOrNull() ?: return false
        return ModelFacts.installCatalog(text)
    }

    /**
     * Fetches [url] unless a check happened within [maxAge] and [force] is false. A valid payload is installed
     * into [ModelFacts] and written to [cacheFile]. Returns true only when new facts were installed.
     */
    suspend fun refresh(url: String, force: Boolean = false): Boolean = mutex.withLock {
        val time = now()
        val checked = checkedAt
        if (!force && checked != null && !time.isBefore(checked) && time.isBefore(checked.plus(maxAge))) return@withLock false
        checkedAt = time
        val response = try {
            HttpSupport.execute(http, Request.Builder().url(url).build())
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            return@withLock false
        }
        if (response.status != 200) return@withLock false
        val text = response.body
        if (!ModelFacts.installCatalog(text)) return@withLock false
        cacheFile?.let { file -> runCatching { file.parentFile?.mkdirs(); file.writeText(text) } }
        true
    }
}
