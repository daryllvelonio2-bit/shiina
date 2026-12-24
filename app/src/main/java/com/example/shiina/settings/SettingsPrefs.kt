package com.example.shiina.settings

import android.content.Context
import com.example.shiina.capsule.CapsuleShortcutsPrefs
import com.example.shiina.core.net.NetProxy
import com.example.shiina.core.secure.SecretEnvelope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

// Defaults live next to the snapshot so both the data class defaults and the
// defensive deserializer use the exact same values.
private const val DEFAULT_WEB_SEARCH = "Off"
private const val DEFAULT_LANGUAGE = "English"
private const val DEFAULT_PERSONA_NAME = "Default"
private const val DEFAULT_VISION_CHOICE = "Use main model"
private const val DEFAULT_PACE = "Standard"
private const val DEFAULT_APPROVAL_MODE = "Ask"

private val WEB_SEARCH_VALUES = setOf("Off", "Built-in", "Provider")
private val PACE_VALUES = setOf("Standard", "Careful", "Slow")
private val APPROVAL_MODE_VALUES = setOf("Ask", "Auto")

/** Display labels older snapshots stored in `language` → BCP-47 tag, for [SettingsPrefs.getLanguageTag]. */
private val LANGUAGE_TAG_BY_LABEL = mapOf(
    "english" to "en", "filipino" to "fil", "tagalog" to "tl", "spanish" to "es",
    "chinese" to "zh", "japanese" to "ja", "korean" to "ko", "arabic" to "ar",
    "hindi" to "hi", "indonesian" to "id", "malay" to "ms", "thai" to "th",
    "vietnamese" to "vi", "french" to "fr", "german" to "de", "portuguese" to "pt", "russian" to "ru",
)

/**
 * One messaging channel the app knows about, with the state that was really stored
 * for it. Shiina has no channel gateway yet, so [connected] stays false and
 * [account] null until a real gateway writes a connection.
 */
data class ChannelConnection(
    val id: String,
    val label: String,
    val connected: Boolean = false,
    val account: String? = null,
)

/**
 * The channels Shiina can bind, from the channel list this repo already plans for
 * (`docs/shiina-parity-todo.md`, P195–P198: Telegram, Discord, Slack, WeChat). None of
 * them is implemented in this build, so every channel's default state is disconnected.
 */
val SHIINA_CHANNELS: List<ChannelConnection> = listOf(
    ChannelConnection("telegram", "Telegram"),
    ChannelConnection("discord", "Discord"),
    ChannelConnection("slack", "Slack"),
    ChannelConnection("wechat", "WeChat"),
)

/** Display name for a known channel id; an unknown id is its own label. Pure. */
fun knownChannelLabel(id: String): String = SHIINA_CHANNELS.firstOrNull { it.id == id }?.label ?: id

/**
 * Merges stored connections onto the known channels: the catalogue decides which
 * channels exist and how they are named, a stored row only supplies the state.
 * A channel nobody stored, and an id nobody knows, both end up disconnected. Pure.
 */
fun withStoredChannels(
    stored: List<ChannelConnection>,
    known: List<ChannelConnection> = SHIINA_CHANNELS,
): List<ChannelConnection> {
    val byId = stored.associateBy { it.id }
    return known.filter { it.id.isNotBlank() }.map { channel ->
        val saved = byId[channel.id] ?: return@map channel.copy(connected = false, account = null)
        channel.copy(connected = saved.connected, account = saved.account?.takeIf { it.isNotBlank() })
    }
}

/**
 * Compact value for the Settings home row, derived from the stored state only:
 * "Not available yet" when the app knows of no channel at all, "Not connected" when
 * every known channel is stored as disconnected, the account label when exactly one
 * channel is connected, otherwise "N connected". Pure.
 */
fun channelsSummary(channels: List<ChannelConnection>): String {
    if (channels.isEmpty()) return "Not available yet"
    val connected = channels.filter { it.connected }
    val account = connected.singleOrNull()?.account?.takeIf { it.isNotBlank() }
    return when {
        connected.isEmpty() -> "Not connected"
        connected.size == 1 -> account ?: "Connected"
        else -> "${connected.size} connected"
    }
}

/**
 * One persisted snapshot of the user-tunable Settings values that were until
 * now hard-coded in the screens. All fields are plain JVM types so the
 * serialization/deserialization and the helpers at the bottom can be covered
 * by local unit tests without Android.
 */
data class SettingsSnapshot(
    val webSearch: String = DEFAULT_WEB_SEARCH,
    /**
     * Legacy mirror of the floating-capsule switch (#82). The canonical
     * value lives in [CapsuleShortcutsPrefs] (`capsule_enabled` + live
     * flow); this field is only the persisted-document mirror that
     * [SettingsPrefs.load]/[SettingsPrefs.save] keep in step, so backup
     * files and old documents keep carrying the same value. Always read
     * the switch through [SettingsPrefs.getFloatingCapsule].
     */
    val floatingCapsule: Boolean = false,
    /** Standard app bar (back button, title, right-side buttons); hidden when false. */
    val defaultHeader: Boolean = true,
    val connectComputer: Boolean = false,
    val readNotifications: Boolean = false,
    val language: String = DEFAULT_LANGUAGE,
    val personaName: String = DEFAULT_PERSONA_NAME,
    val personaText: String = "",
    val visionChoice: String = DEFAULT_VISION_CHOICE,
    /** Picked light/fast model id for cheap background triage (P191); null = fall back to the main pick. */
    val lightModel: String? = null,
    /** Role→group binding (Shiina RoleChoice.Group parity): a usable group id
     *  bound to a role wins over that role's model pick. Null = model pick. */
    val mainGroup: String? = null,
    val visionGroup: String? = null,
    val lightGroup: String? = null,
    /**
     * Provider-backed decision-model pick (the Models › Decision model row,
     * same provider picker as main/vision): a saved model id judged through
     * a chat-backed decision adapter. Null = no provider pick; the
     * specialized Google/SystemOne setting ([DecisionModelStore]) applies.
     */
    val decisionModel: String? = null,
    /** Confirmation mode: "Ask" (default, the user answers every confirmation) or "Auto" (the decision model answers; unsure/no model falls back to Ask). */
    val approvalMode: String = DEFAULT_APPROVAL_MODE,
    val imageModel: String? = null,
    val videoModel: String? = null,
    /** Picked speech (TTS) model id (P45); null = no dedicated TTS pick. */
    val ttsModel: String? = null,
    val operatingPace: String = DEFAULT_PACE,
    val networkProxy: String? = null,
    val developerOptions: Boolean = false,
    val skipSplashAds: Boolean = false,
    /** Settings › Language & appearance › Animations. */
    val animations: Boolean = true,
    /** Per-channel messaging state; empty = no gateway ever stored a connection. */
    val channels: List<ChannelConnection> = emptyList(),
    /** BCP-47 tag behind [language] (A28); blank = follow the device locale. */
    val languageTag: String = "",
    /** Package of the picked text-to-speech engine (A39); null = system default engine. */
    val ttsEngine: String? = null,
    /** Developer options › Diagnostics log (A40): when on, events append to the on-device log file. */
    val diagnosticsLog: Boolean = false,
    val tokenCalls: Int = 0,
    val tokenTotal: Int = 0,
    /** IMP-187: per-run token budget applied to new runs (null/0 = unlimited). */
    val runTokenBudget: Long? = null,
    /** IMP-187: per-run cost cap (decimal string, tariff currency); blank/null = none. */
    val runCostBudget: String? = null,
    /** IMP-187: monthly token cap across all purposes (null/0 = unlimited). */
    val monthlyTokenBudget: Long? = null,
    /** IMP-081: Enter key sends the draft (soft keyboard Enter; Ctrl+Enter always sends). */
    val enterToSend: Boolean = false,
)

/**
 * Persisted Settings in SharedPreferences, same pattern as ProviderStore /
 * ThemeStore: a small JSON document under one key, written with apply().
 * Every screen reads through [load] and updates one field through a set*
 * convenience function (load -> modify -> save), so a restart restores what
 * the user chose.
 *
 * Secret fields (P236 remainder): [SettingsSnapshot.personaText],
 * [SettingsSnapshot.networkProxy] (may embed credentials) and each channel
 * [ChannelConnection.account] are sealed on disk with the AndroidKeyStore key
 * [DEFAULT_KEY_ALIAS] via [SecretEnvelope] — stored only as
 * `personaTextSealed` / `networkProxySealed` / `accountSealed` in the
 * `settings_json` document, never plaintext. First [load] of a pre-P236
 * document carrying the plaintext fields opens them as-is, rewrites the
 * document once (commit) without those fields, and later loads only see
 * sealed values — exactly like [ProviderStore]'s A41 migration. Fails
 * closed: a seal failure writes nothing (previous document stays), a value
 * that does not open reads back empty/blank rather than as plaintext.
 * In-memory [SettingsSnapshot] fields stay plaintext so no public API changes.
 *
 * IMP-001 caching: the first public [load] per process decrypts once into
 * [cachedSnapshot] (guarded by [cacheLock]); every later read — including
 * every `TopBar` recomposition, every per-field getter and every public
 * [load] call site — serves that in-memory snapshot with no
 * SharedPreferences or Keystore access, and [save] replaces the cache only
 * after sealing succeeds (a seal failure keeps the previous snapshot,
 * exactly like the previous on-disk document). [loadFromDisk] is the single
 * decrypt path; the bootstrap fallbacks below call it directly so a
 * first-ever read seeds the mirrors from disk truth.
 * The three bootstrap flags the app needs before the UI exists
 * ([BOOTSTRAP_LANGUAGE_TAG], [BOOTSTRAP_DEFAULT_HEADER], [BOOTSTRAP_ANIMATIONS])
 * are additionally mirrored as plaintext keys in the same prefs file and
 * written in the same editor transaction, so `wrapLanguage`/`TopBar` can
 * read them without touching the sealed document at all; the sealed
 * document stays the source of truth and the mirrors are re-synced from
 * it on every [save] and on the first [loadFromDisk]. [defaultHeaderFlow] exposes
 * the header flag as a live [StateFlow] so `TopBar` recomposes only when
 * the user actually flips it.
 */
object SettingsPrefs {
    private const val PREFS = "shiina_settings_prefs"
    private const val KEY_SETTINGS = "settings_json"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun cipher(): KeyCipher = KeystoreKeyCipher(DEFAULT_KEY_ALIAS)

    // IMP-001: plaintext bootstrap mirrors (same prefs file, same editor
    // transaction as the sealed document). They carry no secrets — only the
    // language tag, the header flag and the animations flag — so startup
    // (`wrapLanguage`, `TopBar`) never needs the Keystore.
    private const val BOOTSTRAP_LANGUAGE_TAG = "bootstrap_language_tag"
    private const val BOOTSTRAP_DEFAULT_HEADER = "bootstrap_default_header"
    private const val BOOTSTRAP_ANIMATIONS = "bootstrap_animations"

    private val cacheLock = Any()
    @Volatile private var cachedSnapshot: SettingsSnapshot? = null

    /** IMP-001: live `defaultHeader` for `TopBar`; seeded from the first load/save. */
    private val _defaultHeader = MutableStateFlow(true)
    val defaultHeaderFlow: StateFlow<Boolean> = _defaultHeader.asStateFlow()

    /**
     * IMP-001: the cached snapshot, loading (decrypting) only on the first
     * call of the process. Delegates to [loadFromDisk] so the legacy
     * migration and the [SettingsMotion] sync still run exactly once, on
     * that first load. Public [load] is this function so no call site can
     * re-decrypt behind the cache's back.
     */
    private fun snapshot(context: Context): SettingsSnapshot {
        val base = cachedSnapshot ?: synchronized(cacheLock) {
            cachedSnapshot ?: loadFromDisk(context).also { cachedSnapshot = it }
        }
        // #82: the QS tile / capsule service write the canonical capsule
        // prefs directly (CapsuleTileService, no sealed rewrite), so the
        // cached document mirror can lag that single flag. Overlay the
        // live value — one cheap boolean prefs read, no decrypt — so
        // cached loads never report a stale mirror. Only the unseeded
        // first-install case (capsule file never written) keeps the
        // document value, matching [reconcileCapsule]'s seed-once rule.
        val capsulePrefs = CapsuleShortcutsPrefs.capsulePrefs(context)
        if (!capsulePrefs.contains(CapsuleShortcutsPrefs.KEY_ENABLED_NAME)) return base
        val live = CapsuleShortcutsPrefs.isCapsuleEnabled(context)
        return if (live == base.floatingCapsule) base else base.copy(floatingCapsule = live)
    }

    /** Drops the in-memory cache; the next [snapshot] re-reads (and re-decrypts) from disk. */
    fun invalidateCacheForTest() {
        synchronized(cacheLock) { cachedSnapshot = null }
    }

    /** True when [raw] still carries any pre-P236 plaintext secret field. */
    private fun hasLegacySecrets(raw: String?): Boolean = !raw.isNullOrBlank() && runCatching {
        val o = JSONObject(raw)
        o.has("personaText") || o.has("networkProxy") ||
            run {
                val arr = o.optJSONArray("channels") ?: return@run false
                (0 until arr.length()).any { i ->
                    val ch = arr.optJSONObject(i)
                    ch != null && ch.has("account") && !ch.has("accountSealed")
                }
            }
    }.getOrDefault(false)

    /**
     * IMP-001: public load — cached after the first decrypt in this
     * process ([snapshot]); [save] refreshes the cache, so repeated loads
     * never re-read SharedPreferences or re-decrypt on the caller's thread.
     * External disk changes (restore, direct prefs edits) surface on the
     * next process start, exactly like a cold start.
     */
    fun load(context: Context): SettingsSnapshot = snapshot(context)

    /**
     * The single decrypting read: parses the sealed document, reconciles
     * the capsule mirror, runs the one-time P236 plaintext migration and
     * re-asserts the bootstrap mirrors + header flow. Called only on the
     * first [snapshot] of the process and by the bootstrap fallbacks when
     * no mirror exists yet (first-ever install / pre-mirror document).
     */
    private fun loadFromDisk(context: Context): SettingsSnapshot {
        val raw = prefs(context).getString(KEY_SETTINGS, null)
        val parsed = runCatching { fromJson(raw, cipher()) }.getOrDefault(SettingsSnapshot())
        // #82 one-time capsule migration/seed: the capsule prefs file is
        // canonical, but an install that only ever flipped the old
        // Settings-document mirror (self-config) has no `capsule_enabled`
        // yet — seed it from the parsed document exactly once (first time
        // capsule prefs has no key and the document says on). An existing
        // capsule key always wins over the stale mirror.
        val rawLoaded = reconcileCapsule(context, parsed)
        val snapshot = rawLoaded
        if (hasLegacySecrets(raw)) migrateToSealed(context, snapshot)
        // IMP-001: keep the plaintext bootstrap mirrors and the header flow in
        // step — the first disk load seeds them from the sealed document;
        // [save] re-asserts the same values in its editor transaction.
        val p = prefs(context)
        p.edit()
            .putString(BOOTSTRAP_LANGUAGE_TAG, snapshot.languageTag)
            .putBoolean(BOOTSTRAP_DEFAULT_HEADER, snapshot.defaultHeader)
            .putBoolean(BOOTSTRAP_ANIMATIONS, snapshot.animations)
            .apply()
        _defaultHeader.value = snapshot.defaultHeader
        return snapshot.also { SettingsMotion.sync(it.animations) }
    }

    fun save(context: Context, s: SettingsSnapshot) {
        // Fail closed: sealing is done before prefs are touched; a keystore
        // failure leaves the previous document in place, never plaintext.
        // IMP-001: the cache (and the bootstrap mirrors / header flow) only
        // move after sealing succeeded, in the same editor transaction.
        // #82: the capsule switch is canonical in CapsuleShortcutsPrefs.
        // Reconcile the incoming mirror first (restore / stale snapshot
        // copies must not resurrect an old capsule state), then seal the
        // reconciled snapshot — the document mirror always matches live.
        val reconciled = reconcileCapsule(context, s)
        val sealed = runCatching { toJson(reconciled, cipher()) }.getOrNull() ?: return
        prefs(context).edit()
            .putString(KEY_SETTINGS, sealed)
            .putString(BOOTSTRAP_LANGUAGE_TAG, reconciled.languageTag)
            .putBoolean(BOOTSTRAP_DEFAULT_HEADER, reconciled.defaultHeader)
            .putBoolean(BOOTSTRAP_ANIMATIONS, reconciled.animations)
            .apply()
        synchronized(cacheLock) { cachedSnapshot = reconciled }
        _defaultHeader.value = reconciled.defaultHeader
        SettingsMotion.sync(reconciled.animations)
    }

    /** One-time P236 migration: rewrite a legacy-plaintext document sealed, via commit. */
    private fun migrateToSealed(context: Context, snapshot: SettingsSnapshot) {
        runCatching { toJson(snapshot, cipher()) }.getOrNull()?.let { sealed ->
            prefs(context).edit().putString(KEY_SETTINGS, sealed).commit()
        }
    }

    // --- Per-field convenience accessors (load + modify + save) -----------------

    private fun update(context: Context, edit: (SettingsSnapshot) -> SettingsSnapshot) {
        save(context, edit(snapshot(context)))
    }

    /** IMP-030: apply several snapshot edits in ONE [save] (one seal + one
     *  editor transaction) instead of one full re-seal per field. Callers
     *  that fire paired setters together (RoleChoices, model profiles)
     *  use this; single-field setters keep using [update]. */
    internal fun updateMany(context: Context, edits: List<(SettingsSnapshot) -> SettingsSnapshot>) {
        if (edits.isEmpty()) return
        save(context, edits.fold(snapshot(context)) { acc, edit -> edit(acc) })
    }

    fun getWebSearch(context: Context): String = snapshot(context).webSearch
    fun setWebSearch(context: Context, value: String) =
        update(context) { it.copy(webSearch = normalizeWebSearch(value)) }

    fun getFloatingCapsule(context: Context): Boolean =
        CapsuleShortcutsPrefs.isCapsuleEnabled(context)

    /**
     * #82: single owner for the capsule switch. The canonical store is
     * [CapsuleShortcutsPrefs] (its own prefs file + `capsuleEnabledFlow`);
     * this writes there first, then updates the cached snapshot mirror
     * (without re-sealing the whole document — the mirror is re-synced
     * onto disk by the next [save]/[loadFromDisk] via [reconcileCapsule]).
     * The mirror is seeded from the live [snapshot] (never a bare default,
     * which would zero every other cached field until the next disk load).
     */
    fun setFloatingCapsule(context: Context, value: Boolean): Boolean {
        CapsuleShortcutsPrefs.setCapsuleEnabled(context, value)
        synchronized(cacheLock) {
            cachedSnapshot = snapshot(context).copy(floatingCapsule = value)
        }
        return value
    }

    /**
     * #82 reconciliation: capsule prefs win whenever its key exists. Only
     * when the capsule file has never been written does the document
     * mirror seed it (one-time migration: an old self-config flip, or a
     * restored backup made before this dedupe, must not silently turn a
     * capsule the user asked for back off — and a fresh install's
     * all-default document seeds `false`, the same default it already
     * had). Returns the snapshot with its mirror aligned to the winner.
     * Pure of the sealed document: reads/writes only the capsule prefs
     * file, so [loadFromDisk]/[save] keep their fail-closed sealing behaviour.
     */
    private fun reconcileCapsule(context: Context, s: SettingsSnapshot): SettingsSnapshot {
        val capsulePrefs = CapsuleShortcutsPrefs.capsulePrefs(context)
        return if (capsulePrefs.contains(CapsuleShortcutsPrefs.KEY_ENABLED_NAME)) {
            val live = CapsuleShortcutsPrefs.isCapsuleEnabled(context)
            if (live == s.floatingCapsule) s else s.copy(floatingCapsule = live)
        } else {
            CapsuleShortcutsPrefs.setCapsuleEnabled(context, s.floatingCapsule)
            s
        }
    }

    fun getDefaultHeader(context: Context): Boolean = snapshot(context).defaultHeader
    fun setDefaultHeader(context: Context, value: Boolean) =
        update(context) { it.copy(defaultHeader = value) }

    /**
     * IMP-001: plaintext bootstrap mirrors — readable before/without the
     * Keystore. `wrapLanguage` uses [bootstrapLanguageTag]; `TopBar` uses
     * [defaultHeaderFlow]. Each falls back to the sealed snapshot on the
     * first-ever read (no mirror written yet), which also seeds the mirror.
     */
    fun bootstrapLanguageTag(context: Context): String {
        val mirrored = prefs(context).getString(BOOTSTRAP_LANGUAGE_TAG, null)
        if (mirrored != null) return mirrored
        synchronized(cacheLock) {
            return loadFromDisk(context).also { cachedSnapshot = it }.languageTag
        }
    }

    fun bootstrapDefaultHeader(context: Context): Boolean {
        val p = prefs(context)
        if (p.contains(BOOTSTRAP_DEFAULT_HEADER)) return p.getBoolean(BOOTSTRAP_DEFAULT_HEADER, true)
        synchronized(cacheLock) {
            return loadFromDisk(context).also { cachedSnapshot = it }.defaultHeader
        }
    }

    fun getConnectComputer(context: Context): Boolean = snapshot(context).connectComputer
    fun setConnectComputer(context: Context, value: Boolean) =
        update(context) { it.copy(connectComputer = value) }

    fun getReadNotifications(context: Context): Boolean = snapshot(context).readNotifications
    fun setReadNotifications(context: Context, value: Boolean) =
        update(context) { it.copy(readNotifications = value) }

    fun getLanguage(context: Context): String = snapshot(context).language
    fun setLanguage(context: Context, value: String) =
        update(context) { it.copy(language = value) }

    /** BCP-47 tag for the picked language (A28); older snapshots have none → falls back to [getLanguage]. */
    fun getLanguageTag(context: Context): String {
        val s = snapshot(context)
        return s.languageTag.takeIf { it.isNotBlank() }
            ?: LANGUAGE_TAG_BY_LABEL[s.language.trim().lowercase()] ?: "en"
    }

    fun setLanguageTag(context: Context, value: String) =
        update(context) { it.copy(languageTag = value.trim()) }

    /** Picked text-to-speech engine package (A39); null = system default. */
    fun getSpeechLanguage(context: Context): String =
        prefs(context).getString("speech_language", "").orEmpty()
    fun setSpeechLanguage(context: Context, value: String) {
        prefs(context).edit().putString("speech_language", value).apply()
    }

    fun getTtsEngine(context: Context): String? = snapshot(context).ttsEngine?.takeIf { it.isNotBlank() }
    fun setTtsEngine(context: Context, value: String?) =
        update(context) { it.copy(ttsEngine = value?.takeIf { v -> v.isNotBlank() }) }

    /** Developer-options diagnostics log switch (A40): gates the append-only log file the page shows. */
    fun getDiagnosticsLog(context: Context): Boolean = snapshot(context).diagnosticsLog
    fun setDiagnosticsLog(context: Context, value: Boolean) =
        update(context) { it.copy(diagnosticsLog = value) }

    /** IMP-081: Enter-to-send pref (default off; Ctrl+Enter always sends). */
    fun getEnterToSend(context: Context): Boolean = snapshot(context).enterToSend
    fun setEnterToSend(context: Context, value: Boolean) =
        update(context) { it.copy(enterToSend = value) }

    fun getPersonaName(context: Context): String = snapshot(context).personaName
    fun setPersonaName(context: Context, value: String) =
        update(context) { it.copy(personaName = value) }

    fun getPersonaText(context: Context): String = snapshot(context).personaText
    fun setPersonaText(context: Context, value: String) =
        update(context) { it.copy(personaText = value) }

    fun getVisionChoice(context: Context): String = snapshot(context).visionChoice
    fun setVisionChoice(context: Context, value: String) =
        update(context) { it.copy(visionChoice = value) }

    /** Picked light/fast model for background triage (P191); null = use the main pick. */
    fun getLightModel(context: Context): String? = snapshot(context).lightModel?.takeIf { it.isNotBlank() }
    fun setLightModel(context: Context, value: String?) =
        update(context) { it.copy(lightModel = value?.takeIf { v -> v.isNotBlank() }) }

    /** Role→group bindings (Shiina RoleChoice.Group parity); null = model pick for that role. */
    fun getRoleGroup(context: Context, role: com.example.shiina.core.model.ModelRole): String? = when (role) {
        com.example.shiina.core.model.ModelRole.Main -> snapshot(context).mainGroup
        com.example.shiina.core.model.ModelRole.Vision -> snapshot(context).visionGroup
        com.example.shiina.core.model.ModelRole.Light -> snapshot(context).lightGroup
    }?.takeIf { it.isNotBlank() }

    fun setRoleGroup(context: Context, role: com.example.shiina.core.model.ModelRole, groupId: String?) {
        val v = groupId?.takeIf { it.isNotBlank() }
        update(context) { withRoleGroup(it, role, v) }
    }

    /** IMP-030: [setRoleGroup]'s snapshot edit, exposed so paired updates
     *  ([updateMany] callers) batch the group clear with the model pick in
     *  one save instead of re-stating the role→field mapping. */
    internal fun withRoleGroup(
        s: SettingsSnapshot,
        role: com.example.shiina.core.model.ModelRole,
        groupId: String?,
    ): SettingsSnapshot {
        val v = groupId?.takeIf { it.isNotBlank() }
        return when (role) {
            com.example.shiina.core.model.ModelRole.Main -> s.copy(mainGroup = v)
            com.example.shiina.core.model.ModelRole.Vision -> s.copy(visionGroup = v)
            com.example.shiina.core.model.ModelRole.Light -> s.copy(lightGroup = v)
        }
    }

    fun getImageModel(context: Context): String? = snapshot(context).imageModel
    fun setImageModel(context: Context, value: String?) =
        update(context) { it.copy(imageModel = value?.takeIf { v -> v.isNotBlank() }) }

    fun getVideoModel(context: Context): String? = snapshot(context).videoModel
    fun setVideoModel(context: Context, value: String?) =
        update(context) { it.copy(videoModel = value?.takeIf { v -> v.isNotBlank() }) }

    /** Picked speech (TTS) model id (P45); null = no dedicated TTS pick. */
    fun getTtsModel(context: Context): String? = snapshot(context).ttsModel
    fun setTtsModel(context: Context, value: String?) =
        update(context) { it.copy(ttsModel = value?.takeIf { v -> v.isNotBlank() }) }

    /** Provider-backed decision-model pick (Models › Decision model); null = none picked there. */
    fun getDecisionModel(context: Context): String? = snapshot(context).decisionModel?.takeIf { it.isNotBlank() }
    fun setDecisionModel(context: Context, value: String?) =
        update(context) { it.copy(decisionModel = value?.takeIf { v -> v.isNotBlank() }) }

    /** Confirmation mode: "Ask" or "Auto" (decision model decides; see Models › Decision model). */
    fun getApprovalMode(context: Context): String = snapshot(context).approvalMode
    fun setApprovalMode(context: Context, value: String) =
        update(context) { it.copy(approvalMode = normalizeApprovalMode(value)) }

    fun getOperatingPace(context: Context): String = snapshot(context).operatingPace
    fun setOperatingPace(context: Context, value: String) =
        update(context) { it.copy(operatingPace = normalizePace(value)) }

    fun getNetworkProxy(context: Context): String? = snapshot(context).networkProxy
    fun setNetworkProxy(context: Context, value: String?) {
        update(context) { it.copy(networkProxy = value?.takeIf { v -> v.isNotBlank() }) }
        // P48: drop pooled idle connections so the next request re-resolves
        // under the new setting (in-flight requests finish as they are).
        NetProxy.shared.changed()
    }

    fun getDeveloperOptions(context: Context): Boolean = snapshot(context).developerOptions
    fun setDeveloperOptions(context: Context, value: Boolean) =
        update(context) { it.copy(developerOptions = value) }

    fun getSkipSplashAds(context: Context): Boolean = snapshot(context).skipSplashAds
    fun setSkipSplashAds(context: Context, value: Boolean) =
        update(context) { it.copy(skipSplashAds = value) }

    fun getAnimations(context: Context): Boolean = snapshot(context).animations
    fun setAnimations(context: Context, value: Boolean) =
        update(context) { it.copy(animations = value) }

    /** IMP-187: per-run token budget for new runs; null = unlimited. */
    fun getRunTokenBudget(context: Context): Long? = snapshot(context).runTokenBudget
    fun setRunTokenBudget(context: Context, value: Long?) =
        update(context) { it.copy(runTokenBudget = value?.takeIf { v -> v > 0 }) }

    /** IMP-187: monthly token cap; null = unlimited. */
    fun getMonthlyTokenBudget(context: Context): Long? = snapshot(context).monthlyTokenBudget
    fun setMonthlyTokenBudget(context: Context, value: Long?) =
        update(context) { it.copy(monthlyTokenBudget = value?.takeIf { v -> v > 0 }) }

    /** IMP-187: per-run cost cap (decimal string, tariff currency); null/blank = none. */
    fun getRunCostBudget(context: Context): String? = snapshot(context).runCostBudget?.takeIf { it.isNotBlank() }
    fun setRunCostBudget(context: Context, value: String?) =
        update(context) { it.copy(runCostBudget = value?.trim()?.takeIf { it.isNotBlank() && it.toBigDecimalOrNull()?.signum()?.let { s -> s > 0 } == true }) }

    /** Every known channel with the stored state merged in; disconnected when nothing is stored. */
    fun channels(context: Context): List<ChannelConnection> = withStoredChannels(snapshot(context).channels)

    /**
     * The single write path for a channel connection: a real gateway calls this with
     * the account it just bound. Shiina has no channel gateway yet, so nothing calls
     * it and every channel is genuinely disconnected.
     */
    fun setChannelConnection(context: Context, id: String, connected: Boolean, account: String? = null) =
        update(context) { s ->
            val entry = ChannelConnection(id.trim(), knownChannelLabel(id.trim()), connected, account?.takeIf { it.isNotBlank() })
            s.copy(channels = s.channels.filterNot { it.id == entry.id } + entry)
        }

    fun getTokenCalls(context: Context): Int = snapshot(context).tokenCalls
    fun setTokenCalls(context: Context, value: Int) =
        update(context) { it.copy(tokenCalls = maxOf(0, value)) }

    fun getTokenTotal(context: Context): Int = snapshot(context).tokenTotal
    fun setTokenTotal(context: Context, value: Int) =
        update(context) { it.copy(tokenTotal = maxOf(0, value)) }

    /** Adds to the local usage tally in one read-modify-write. */
    fun addUsage(context: Context, calls: Int, tokens: Int) = update(context) {
        it.copy(
            tokenCalls = it.tokenCalls + maxOf(0, calls),
            tokenTotal = it.tokenTotal + maxOf(0, tokens),
        )
    }
}

/**
 * Serialization behind [SettingsPrefs.save]: one JSON document holding every
 * field. Nullable strings are simply left out; a missing key reads back as
 * null. Pure (no Context) so it can be round-tripped in a JVM test.
 *
 * [toJson] with a [cipher] seals the secret fields (persona text, proxy URL,
 * channel accounts) as `*Sealed` values and never writes their plaintext
 * names — [SettingsPrefs.save]/migration use this overload. The no-cipher
 * [toJson] keeps the legacy plaintext document shape for the backup/export
 * engines (`BackupEngine`/`BackupZipEngine`), which carry the snapshot inside
 * a user-chosen backup file: hosts must not use it for on-device prefs.
 */
fun toJson(s: SettingsSnapshot): String = toJson(s, null)

/** Sealed serialization used for on-device prefs; [cipher] null = legacy plaintext shape (export only). */
fun toJson(s: SettingsSnapshot, cipher: KeyCipher?): String {
    val o = JSONObject()
    o.put("webSearch", s.webSearch)
    o.put("floatingCapsule", s.floatingCapsule)
    o.put("defaultHeader", s.defaultHeader)
    o.put("connectComputer", s.connectComputer)
    o.put("readNotifications", s.readNotifications)
    o.put("language", s.language)
    o.put("personaName", s.personaName)
    if (cipher == null) {
        o.put("personaText", s.personaText)
    } else if (s.personaText.isNotBlank()) {
        o.put("personaTextSealed", SecretEnvelope.sealText(cipher, s.personaText))
    }
    o.put("visionChoice", s.visionChoice)
    s.lightModel?.let { o.put("lightModel", it) }
    s.mainGroup?.let { o.put("mainGroup", it) }
    s.visionGroup?.let { o.put("visionGroup", it) }
    s.lightGroup?.let { o.put("lightGroup", it) }
    s.decisionModel?.let { o.put("decisionModel", it) }
    o.put("approvalMode", s.approvalMode)
    s.imageModel?.let { o.put("imageModel", it) }
    s.videoModel?.let { o.put("videoModel", it) }
    s.ttsModel?.let { o.put("ttsModel", it) }
    o.put("operatingPace", s.operatingPace)
    if (cipher == null) {
        s.networkProxy?.let { o.put("networkProxy", it) }
    } else if (!s.networkProxy.isNullOrBlank()) {
        o.put("networkProxySealed", SecretEnvelope.sealText(cipher, s.networkProxy))
    }
    o.put("developerOptions", s.developerOptions)
    o.put("skipSplashAds", s.skipSplashAds)
    o.put("animations", s.animations)
    o.put("channels", channelsJson(s.channels, cipher))
    // A28/A39/A40: blank/null simply absent, like the nullable fields above.
    if (s.languageTag.isNotBlank()) o.put("languageTag", s.languageTag)
    s.ttsEngine?.let { o.put("ttsEngine", it) }
    o.put("diagnosticsLog", s.diagnosticsLog)
    o.put("tokenCalls", s.tokenCalls)
    o.put("tokenTotal", s.tokenTotal)
    if (s.enterToSend) o.put("enterToSend", true)
    // IMP-187: blank/0 simply absent, like the nullable fields above.
    s.runTokenBudget?.takeIf { it > 0 }?.let { o.put("runTokenBudget", it) }
    s.runCostBudget?.takeIf { it.isNotBlank() }?.let { o.put("runCostBudget", it) }
    s.monthlyTokenBudget?.takeIf { it > 0 }?.let { o.put("monthlyTokenBudget", it) }
    return o.toString()
}

/**
 * Channels as the JSON array [fromJson] reads back. Pure. With [cipher],
 * accounts are written only as `accountSealed` (blank when absent); without,
 * the legacy plaintext `account` (export shape only).
 */
fun channelsJson(channels: List<ChannelConnection>, cipher: KeyCipher? = null): JSONArray {
    val arr = JSONArray()
    channels.forEach { ch ->
        val o = JSONObject()
            .put("id", ch.id)
            .put("label", ch.label)
            .put("connected", ch.connected)
        if (cipher == null) {
            o.put("account", ch.account ?: "")
        } else {
            o.put("accountSealed", ch.account?.takeIf { it.isNotBlank() }?.let { SecretEnvelope.sealText(cipher, it) } ?: "")
        }
        arr.put(o)
    }
    return arr
}

/**
 * Parses the channel array defensively: bad entries are skipped, never thrown on. Pure.
 * With [cipher], `accountSealed` opens to the account; a legacy plaintext
 * `account` is read as-is only for the one-time migration (see [SettingsPrefs]).
 * Without [cipher] (export/JVM round-trip) plaintext `account` is read as before.
 */
fun channelsFromJson(raw: Any?, cipher: KeyCipher? = null): List<ChannelConnection> {
    val arr = raw as? JSONArray ?: return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").trim()
            if (id.isEmpty()) continue
            val accountRaw = when {
                cipher != null && o.has("accountSealed") ->
                    runCatching { SecretEnvelope.openText(cipher, o.optString("accountSealed")) }.getOrNull()
                cipher != null -> o.optString("account").takeIf { it.isNotBlank() } // legacy, pre-P236
                else -> o.optString("account").takeIf { it.isNotBlank() }
            }
            add(
                ChannelConnection(
                    id = id,
                    label = o.optString("label").trim().ifEmpty { id },
                    connected = o.optBoolean("connected", false),
                    account = accountRaw?.takeIf { it.isNotBlank() },
                )
            )
        }
    }.distinctBy { it.id }
}

/**
 * Deserialization behind [SettingsPrefs.load]: defensive on purpose — bad,
 * missing or malformed values fall back to the defaults and never throw.
 * With [cipher] (on-device load), `*Sealed` fields open via [SecretEnvelope]
 * and plaintext legacy fields are the read-once migration source; a sealed
 * value that does not open reads empty, never as plaintext. Without [cipher]
 * the legacy plaintext shape is read (backup/export + JVM tests).
 */
fun fromJson(raw: String?): SettingsSnapshot = fromJson(raw, null)

fun fromJson(raw: String?, cipher: KeyCipher?): SettingsSnapshot {
    if (raw.isNullOrBlank()) return SettingsSnapshot()
    return runCatching {
        val o = JSONObject(raw)
        fun str(key: String, default: String): String =
            o.optString(key).takeIf { it.isNotBlank() } ?: default
        fun nullableStr(key: String): String? =
            o.optString(key).takeIf { it.isNotBlank() }
        fun sealedOrLegacy(sealedKey: String, legacyKey: String): String? = when {
            cipher == null -> nullableStr(legacyKey)
            o.has(sealedKey) -> runCatching { SecretEnvelope.openText(cipher, o.optString(sealedKey)) }.getOrNull()?.takeIf { it.isNotBlank() }
            else -> nullableStr(legacyKey) // legacy plaintext, read once for migration
        }
        SettingsSnapshot(
            webSearch = normalizeWebSearch(str("webSearch", DEFAULT_WEB_SEARCH)),
            floatingCapsule = o.optBoolean("floatingCapsule", false),
            defaultHeader = o.optBoolean("defaultHeader", true),
            connectComputer = o.optBoolean("connectComputer", false),
            readNotifications = o.optBoolean("readNotifications", false),
            language = str("language", DEFAULT_LANGUAGE),
            personaName = str("personaName", DEFAULT_PERSONA_NAME),
            personaText = sealedOrLegacy("personaTextSealed", "personaText") ?: "",
            visionChoice = str("visionChoice", DEFAULT_VISION_CHOICE),
            lightModel = nullableStr("lightModel"),
            mainGroup = nullableStr("mainGroup"),
            visionGroup = nullableStr("visionGroup"),
            lightGroup = nullableStr("lightGroup"),
            decisionModel = nullableStr("decisionModel"),
            approvalMode = normalizeApprovalMode(str("approvalMode", DEFAULT_APPROVAL_MODE)),
            imageModel = nullableStr("imageModel"),
            videoModel = nullableStr("videoModel"),
            ttsModel = nullableStr("ttsModel"),
            operatingPace = normalizePace(str("operatingPace", DEFAULT_PACE)),
            networkProxy = sealedOrLegacy("networkProxySealed", "networkProxy"),
            developerOptions = o.optBoolean("developerOptions", false),
            skipSplashAds = o.optBoolean("skipSplashAds", false),
            animations = o.optBoolean("animations", true),
            channels = channelsFromJson(o.opt("channels"), cipher),
            languageTag = o.optString("languageTag").trim(),
            ttsEngine = nullableStr("ttsEngine"),
            diagnosticsLog = o.optBoolean("diagnosticsLog", false),
            tokenCalls = maxOf(0, o.optInt("tokenCalls", 0)),
            tokenTotal = maxOf(0, o.optInt("tokenTotal", 0)),
            runTokenBudget = o.optLong("runTokenBudget", 0).takeIf { it > 0 },
            runCostBudget = o.optString("runCostBudget").trim().takeIf {
                it.isNotBlank() && it.toBigDecimalOrNull()?.signum()?.let { s -> s > 0 } == true
            },
            monthlyTokenBudget = o.optLong("monthlyTokenBudget", 0).takeIf { it > 0 },
            enterToSend = o.optBoolean("enterToSend", false),
        )
    }.getOrDefault(SettingsSnapshot())
}

/** Allowed web-search values, case-insensitive; anything else becomes "Off". */
fun normalizeWebSearch(v: String): String {
    val trimmed = v.trim()
    return WEB_SEARCH_VALUES.firstOrNull { it.equals(trimmed, ignoreCase = true) } ?: DEFAULT_WEB_SEARCH
}

/** Allowed approval modes, case-insensitive; anything else becomes "Ask" (the user is asked). */
fun normalizeApprovalMode(v: String): String {
    val trimmed = v.trim()
    return APPROVAL_MODE_VALUES.firstOrNull { it.equals(trimmed, ignoreCase = true) } ?: DEFAULT_APPROVAL_MODE
}

/** Allowed operating-pace values, case-insensitive; anything else becomes "Standard". */
fun normalizePace(v: String): String {
    val trimmed = v.trim()
    return PACE_VALUES.firstOrNull { it.equals(trimmed, ignoreCase = true) } ?: DEFAULT_PACE
}

/** Human label for the local usage tally, e.g. "3 calls · 1,204 tokens". */
fun usageLabel(calls: Int, tokens: Int): String {
    val formattedCalls = String.format(Locale.US, "%,d", calls)
    val formattedTokens = String.format(Locale.US, "%,d", tokens)
    return "$formattedCalls calls · $formattedTokens tokens"
}

/**
 * The Animations switch (Settings › Language & appearance) as the rest of the app
 * sees it: [SettingsPrefs.load] and [SettingsPrefs.save] keep this mirror current, so
 * an animation spec can ask for its duration anywhere without carrying a Context.
 * `millis(base)` returns 0 while the switch is off, which makes AnimatedVisibility /
 * AnimatedContent render instantly instead of moving.
 *
 * Not yet reading this: the nav transitions (the AnimatedContent in ShiinaApp.kt) and
 * the switch knob (ui/components/Controls.kt) — both are outside this change.
 */
object SettingsMotion {
    @Volatile var enabled: Boolean = true
        private set

    internal fun sync(enabled: Boolean) {
        this.enabled = enabled
    }

    /** [base] milliseconds while Animations is on, 0 ms (instant) while it is off. */
    fun millis(base: Int): Int = if (enabled) base.coerceAtLeast(0) else 0
}
