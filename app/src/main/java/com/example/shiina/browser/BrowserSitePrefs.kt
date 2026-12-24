package com.example.shiina.browser

import android.content.Context
import android.content.SharedPreferences
import android.webkit.WebView
import com.example.shiina.core.net.UrlHost
import org.json.JSONObject

/**
 * Per-site browsing preferences (P132/P134): persistent-login session
 * sharing, per-site pacing, and desktop/mobile mode — all persisted in the
 * `shiina_browser_prefs` document the [BrowserStore] already owns.
 *
 * - **Sessions (P132).** One process-wide WebView cookie store is shared by
 *   user and agent browsing (both drive the same [BrowserTab] WebViews), so
 *   a login made in either is visible in the other. [persistentSession]
 *   additionally keeps cookies/dom-storage across restarts (platform
 *   defaults); turning it off clears cookies + cache on the next launch
 *   via [BrowserStore.clearBrowsingData] and blocks persisted storage by
 *   disabling DOM storage on new WebViews (see WebViewFactory).
 * - **Pacing (P134).** A per-site pace label (Follow global / Fast /
 *   Standard / Careful) persisted per host; [paceFor] resolves a host
 *   against the global default. The agent's web pacing reads this through
 *   `toolDispatcher(webPlacePace = …)` / `webPacing` in ChatLoopRunner.
 * - **Site mode (P134).** Per-host mobile/desktop UA choice, persisted so
 *   WebPortImpl's site-mode reload survives a restart; desktop is the
 *   default for new hosts (Shiina behaviour).
 */
data class SitePrefs(
    val host: String,
    /** "Fast" / "Standard" / "Careful", or null = follow the global pace. */
    val pace: String? = null,
    /** true = desktop UA, false = mobile UA, null = default (desktop). */
    val desktopMode: Boolean? = null,
    /** IMP-171: false = ad/tracker blocking off for this site; null = on (default). */
    val blockAds: Boolean? = null,
    /**
     * IMP-052: per-site page-darkening override — true = always darken this
     * site's pages, false = never darken, null = follow the app theme
     * (dark theme darkens, light theme does not).
     */
    val darkenPages: Boolean? = null,
)

object BrowserSitePrefs {
    const val PREFS_NAME = "shiina_browser_prefs"

    private const val KEY_GLOBAL_PACE = "global_pace_label"
    private const val KEY_PERSISTENT_SESSION = "persistent_session"
    private const val KEY_SITE_PREFIX = "site_"

    /** Pace labels offered per site (matched case-insensitively). */
    val PACE_LABELS: List<String> = listOf("Fast", "Standard", "Careful")

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun key(host: String): String = KEY_SITE_PREFIX + host.lowercase()

    /** Canonical host for [urlOrHost] (UrlHost rules), or null when unparseable. */
    fun hostOf(urlOrHost: String): String? =
        UrlHost.of(urlOrHost) ?: UrlHost.of("https://$urlOrHost")

    fun site(context: Context, host: String): SitePrefs {
        val raw = prefs(context).getString(key(host), null) ?: return SitePrefs(host)
        return parseSiteJson(host, raw)
    }

    fun siteFor(context: Context, url: String): SitePrefs? =
        hostOf(url)?.let { site(context, it) }

    /** Persists one host's pace/mode/blocking; blank pace or null mode clears that half. */
    fun saveSite(context: Context, host: String, pace: String?, desktopMode: Boolean?, blockAds: Boolean? = null, darkenPages: Boolean? = null) {
        val normalized = pace?.let { normalizePaceLabel(it) }
        val json = siteJson(SitePrefs(host, normalized, desktopMode, blockAds, darkenPages))
        prefs(context).edit().putString(key(host), json).apply()
    }

    fun setPace(context: Context, host: String, pace: String?) {
        val current = site(context, host)
        saveSite(context, host, pace, current.desktopMode, current.blockAds, current.darkenPages)
    }

    fun setDesktopMode(context: Context, host: String, desktop: Boolean?) {
        val current = site(context, host)
        saveSite(context, host, current.pace, desktop, current.blockAds, current.darkenPages)
    }

    /** IMP-171: per-site ad/tracker blocking; null restores the default-on. */
    fun setBlockAds(context: Context, host: String, blockAds: Boolean?) {
        val current = site(context, host)
        saveSite(context, host, current.pace, current.desktopMode, blockAds, current.darkenPages)
    }

    /**
     * IMP-052: per-site page-darkening override; null restores follow-theme.
     * Applies to the live view ([view]) immediately — the caller reloads so
     * the new polarity takes effect (settings changes alone don't re-render
     * the loaded page).
     */
    fun setDarkenPages(context: Context, host: String, darkenPages: Boolean?, view: WebView? = null, isDark: Boolean = false) {
        val current = site(context, host)
        saveSite(context, host, current.pace, current.desktopMode, current.blockAds, darkenPages)
        if (view != null) WebViewDarkening.apply(view, WebViewDarkening.resolve(darkenPages, isDark))
    }

    /** IMP-052: resolved darkening for [host]: explicit choice, else [isDark] (app theme). */
    fun isPageDarkeningAllowed(context: Context, host: String, isDark: Boolean): Boolean =
        site(context, host).darkenPages ?: isDark

    /** IMP-052: resolved darkening for the page at [url]; unparseable host follows [isDark]. */
    fun isPageDarkeningAllowedForUrl(context: Context, url: String?, isDark: Boolean): Boolean {
        val host = url?.let { hostOf(it) } ?: return isDark
        return isPageDarkeningAllowed(context, host, isDark)
    }

    /** IMP-171: resolved blocking for [host] — explicit false = off, else on. */
    fun isAdBlockingEnabled(context: Context, host: String): Boolean =
        site(context, host).blockAds ?: true

    /** IMP-171: resolved blocking for the page at [url]; unparseable host = on. */
    fun isAdBlockingEnabledForUrl(context: Context, url: String?): Boolean {
        val host = url?.let { hostOf(it) } ?: return true
        return isAdBlockingEnabled(context, host)
    }

    /** Resolved pace label for [host]: the site's own, else the global default. */
    fun paceFor(context: Context, host: String): String =
        site(context, host).pace ?: getGlobalPace(context)

    fun globalPace(context: Context): String = getGlobalPace(context)

    fun getGlobalPace(context: Context): String =
        normalizePaceLabel(prefs(context).getString(KEY_GLOBAL_PACE, null)) ?: "Standard"

    fun setGlobalPace(context: Context, label: String) {
        val normalized = normalizePaceLabel(label) ?: return
        prefs(context).edit().putString(KEY_GLOBAL_PACE, normalized).apply()
    }

    /** Desktop mode for [host]: the site's own choice, else the desktop default. */
    fun isDesktop(context: Context, host: String): Boolean =
        site(context, host).desktopMode ?: true

    /**
     * Whether cookies/storage persist across restarts (P132). Default on:
     * logins stay signed in between user browsing and agent browsing.
     */
    fun getPersistentSession(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PERSISTENT_SESSION, true)

    fun setPersistentSession(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_PERSISTENT_SESSION, value).apply()
    }

    // ---- pure helpers (JVM-tested) ----------------------------------------

    /** Pure: normalizes a pace label; null when not a known label. */
    fun normalizePaceLabel(value: String?): String? {
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return PACE_LABELS.firstOrNull { it.equals(trimmed, ignoreCase = true) }
    }

    /** Pure: serializes one host's prefs (absent fields omitted). */
    fun siteJson(prefs: SitePrefs): String {
        val o = JSONObject()
        prefs.pace?.let { o.put("pace", it) }
        prefs.desktopMode?.let { o.put("desktop", it) }
        prefs.blockAds?.let { o.put("blockAds", it) }
        prefs.darkenPages?.let { o.put("darken", it) }
        return o.toString()
    }

    /** Pure: parses one host's prefs defensively; bad JSON = defaults. */
    fun parseSiteJson(host: String, raw: String?): SitePrefs {
        if (raw.isNullOrBlank()) return SitePrefs(host)
        return runCatching {
            val o = JSONObject(raw)
            SitePrefs(
                host = host,
                pace = normalizePaceLabel(o.optString("pace").takeIf { it.isNotBlank() }),
                desktopMode = if (o.has("desktop") && !o.isNull("desktop")) o.optBoolean("desktop") else null,
                blockAds = if (o.has("blockAds") && !o.isNull("blockAds")) o.optBoolean("blockAds") else null,
                darkenPages = if (o.has("darken") && !o.isNull("darken")) o.optBoolean("darken") else null,
            )
        }.getOrDefault(SitePrefs(host))
    }

    /** Pure: one-line label for the site's resolved pace. */
    fun paceLabel(prefs: SitePrefs, globalPace: String): String =
        prefs.pace ?: "Follows global ($globalPace)"

    /** Pure: one-line label for the site's resolved mode. */
    fun modeLabel(prefs: SitePrefs): String =
        if ((prefs.desktopMode ?: true)) "Desktop" else "Mobile"
}
