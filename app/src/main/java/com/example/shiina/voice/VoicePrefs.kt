package com.example.shiina.voice

import android.content.Context
import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.settings.DEFAULT_KEY_ALIAS
import com.example.shiina.settings.KeyCipher
import com.example.shiina.settings.KeystoreKeyCipher
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * Voice-side persisted state (P152–P160), one small JSON document per store in
 * SharedPreferences, same pattern as ProviderStore. Secrets (vendor STT keys,
 * custom-service keys, realtime keys) are sealed with the existing
 * [KeystoreKeyCipher] under [DEFAULT_KEY_ALIAS] via [SecretEnvelope] and are
 * never written in plaintext. IMP-148: a key that cannot be sealed aborts
 * the whole save (the previously stored JSON stays intact), and a saver
 * also refuses when a stored sealed key cannot be opened, so a transient
 * Keystore failure never re-seals "" over a saved key.
 */
object VoicePrefs {
    private const val PREFS = "shiina_voice"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Test-only cipher tunnel (precedent: `CompanionPrefs.testCipher`):
     * JVM tests inject an in-memory AES-GCM cipher so the sealed
     * round-trip runs without AndroidKeyStore. Null in production.
     */
    @Volatile internal var testCipher: KeyCipher? = null

    private fun cipher(): KeyCipher = testCipher ?: KeystoreKeyCipher(DEFAULT_KEY_ALIAS)

    private fun seal(value: String): String? {
        if (value.isBlank()) return ""
        // IMP-148: null on failure — callers must abort the save instead
        // of persisting "" over a stored secret.
        return runCatching { SecretEnvelope.sealText(cipher(), value) }.getOrNull()
    }

    private fun open(raw: String): String {
        if (raw.isBlank()) return ""
        return runCatching { SecretEnvelope.openText(cipher(), raw) }.getOrNull().orEmpty()
    }

    /** IMP-148 strict open: null on failure (blank stays ""). Savers abort
     *  when a stored secret cannot be opened — re-sealing the lenient ""
     *  would permanently wipe the stored key on a transient Keystore error. */
    private fun openOrNull(raw: String): String? {
        if (raw.isBlank()) return ""
        return runCatching { SecretEnvelope.openText(cipher(), raw) }.getOrNull()
    }

    /** True when every sealed field in [jsonKey]'s stored list opens cleanly;
     *  false (abort the save) when any stored secret is unopenable. */
    private fun canOpenAll(context: Context, jsonKey: String): Boolean {
        val raw = prefs(context).getString(jsonKey, null) ?: return true
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).all { i ->
                val sealed = arr.optJSONObject(i)?.optString("apiKeySealed").orEmpty()
                openOrNull(sealed) != null
            }
        }.getOrDefault(false)
    }

    // ------------------------------------------------------------ read aloud

    /** Master off (IMP-058): the [getReadAloudTarget] value meaning no read-aloud voice is picked at all. */
    const val READ_ALOUD_OFF = "off"

    /** The phone's own speech engine is the read-aloud voice (M19). */
    const val READ_ALOUD_SYSTEM = "system"

    /** Prefix of the read-aloud target that points at a saved custom service: `service:<id>`. */
    const val READ_ALOUD_SERVICE_PREFIX = "service:"

    /**
     * Which voice read-aloud uses (M19; split by IMP-058): [READ_ALOUD_OFF],
     * [READ_ALOUD_SYSTEM] or a `service:<id>` target. This is the master
     * switch — `off` keeps read-aloud out of chat, the reader page and the
     * voice picker — and it is independent of [getAutoReadReplies].
     *
     * Legacy fallback: builds before the split stored no `off` target; the
     * old `read_aloud` boolean doubled as the master switch (`false` =
     * off, `true` = the then-default system voice). A missing/blank target
     * therefore resolves to `off` when the legacy flag is false (which
     * includes fresh installs, matching the old disabled-by-default page)
     * and to [READ_ALOUD_SYSTEM] when it is true.
     */
    fun getReadAloudTarget(context: Context): String {
        val stored = prefs(context).getString("read_aloud_target", null)?.takeIf { it.isNotBlank() }
        if (stored != null) return stored
        return if (prefs(context).getBoolean("read_aloud", false)) READ_ALOUD_SYSTEM else READ_ALOUD_OFF
    }

    fun setReadAloudTarget(context: Context, value: String) {
        val target = value.ifBlank { READ_ALOUD_SYSTEM }
        // Keep the legacy boolean readable by older builds: it mirrors
        // "a voice is picked and auto-read is on" (compat only; new code
        // reads the split keys).
        prefs(context).edit()
            .putString("read_aloud_target", target)
            .putBoolean("read_aloud", target != READ_ALOUD_OFF && getAutoReadReplies(context))
            .apply()
    }

    /** IMP-030: pick the read-aloud voice and set auto-read in one editor (one
     *  apply) instead of two single-key applies back-to-back. IMP-058:
     *  [enabled] now drives `auto_read_replies`; pass [READ_ALOUD_OFF] as
     *  [target] for the master switch (which leaves auto-read untouched). */
    fun setReadAloudSelection(context: Context, target: String, enabled: Boolean) {
        val picked = target.ifBlank { READ_ALOUD_SYSTEM }
        prefs(context).edit()
            .putString("read_aloud_target", picked)
            .putBoolean("auto_read_replies", enabled)
            .putBoolean("read_aloud", picked != READ_ALOUD_OFF && enabled)
            .apply()
    }

    /**
     * "Read every answer aloud" (P157; split by IMP-058): automatic reads
     * of settled replies. Independent of the `off` target — toggling this
     * never hides the voice picker, and picking Off never rewrites it.
     * Until the new key is first written it falls back to the legacy
     * shared `read_aloud` boolean, so pre-split users keep their setting.
     */
    fun getAutoReadReplies(context: Context): Boolean =
        if (prefs(context).contains("auto_read_replies")) {
            prefs(context).getBoolean("auto_read_replies", false)
        } else {
            prefs(context).getBoolean("read_aloud", false)
        }

    fun setAutoReadReplies(context: Context, value: Boolean) {
        prefs(context).edit()
            .putBoolean("auto_read_replies", value)
            .putBoolean("read_aloud", value && getReadAloudTarget(context) != READ_ALOUD_OFF)
            .apply()
    }

    /**
     * Legacy combined read-aloud state (pre-IMP-058), kept for existing
     * callers: true only when a voice is picked (target is not `off`) and
     * auto-read is on. New code reads [getReadAloudTarget] and
     * [getAutoReadReplies] separately.
     */
    fun getReadAloud(context: Context): Boolean =
        getReadAloudTarget(context) != READ_ALOUD_OFF && getAutoReadReplies(context)

    /** Legacy setter (pre-IMP-058): now drives auto-read only; use [setReadAloudTarget] with [READ_ALOUD_OFF] for the master switch. */
    fun setReadAloud(context: Context, value: Boolean) = setAutoReadReplies(context, value)

    fun readAloudServiceTarget(id: String): String = READ_ALOUD_SERVICE_PREFIX + id

    /** The saved text-to-speech service the read-aloud target points at, or null for the phone engine (M19). */
    fun readAloudService(context: Context): CustomVoiceService? {
        val target = getReadAloudTarget(context)
        if (!target.startsWith(READ_ALOUD_SERVICE_PREFIX)) return null
        val id = target.removePrefix(READ_ALOUD_SERVICE_PREFIX)
        return loadCustomServices(context).firstOrNull { it.id == id && it.kind == CustomVoiceService.TEXT_TO_SPEECH }
    }

    // ------------------------------------------------------------ speech input choice

    /** Voice input off (M20). */
    const val SPEECH_INPUT_OFF = "off"

    /** The phone's own recognizer (M20). */
    const val SPEECH_INPUT_SYSTEM = "system"

    /** Prefix of the speech-input choice that points at an installed offline pack: `pack:<name>`. */
    const val SPEECH_INPUT_PACK_PREFIX = "pack:"

    /** Prefix of the speech-input choice that points at a saved vendor service: `stt:<id>`. */
    const val SPEECH_INPUT_SERVICE_PREFIX = "stt:"

    /** Which recognizer voice input uses (M20): off, the phone recognizer, an offline pack, or a saved vendor service. */
    fun getSpeechInputChoice(context: Context): String =
        prefs(context).getString("speech_input_choice", SPEECH_INPUT_SYSTEM)?.takeIf { it.isNotBlank() } ?: SPEECH_INPUT_SYSTEM

    fun setSpeechInputChoice(context: Context, value: String) {
        prefs(context).edit().putString("speech_input_choice", value.ifBlank { SPEECH_INPUT_SYSTEM }).apply()
    }

    fun speechInputPackTarget(name: String): String = SPEECH_INPUT_PACK_PREFIX + name
    fun speechInputServiceTarget(id: String): String = SPEECH_INPUT_SERVICE_PREFIX + id

    /** The offline pack the speech-input choice points at, or null (M20). */
    fun speechInputPack(context: Context): String? =
        getSpeechInputChoice(context).takeIf { it.startsWith(SPEECH_INPUT_PACK_PREFIX) }
            ?.removePrefix(SPEECH_INPUT_PACK_PREFIX)?.takeIf { it.isNotBlank() }

    /** The saved vendor speech-to-text service the speech-input choice points at, or null (M20). */
    fun speechInputService(context: Context): VendorSttConfig? {
        val choice = getSpeechInputChoice(context)
        if (!choice.startsWith(SPEECH_INPUT_SERVICE_PREFIX)) return null
        val id = choice.removePrefix(SPEECH_INPUT_SERVICE_PREFIX)
        return loadSttServices(context).firstOrNull { it.id == id }
    }

    /** TTS speech rate multiplier; 1f = normal. Persisted for the voice picker. */
    fun getRate(context: Context): Float = prefs(context).getFloat("tts_rate", 1f).coerceIn(0.25f, 4f)
    fun setRate(context: Context, value: Float) {
        prefs(context).edit().putFloat("tts_rate", value.coerceIn(0.25f, 4f)).apply()
    }

    /** Picked platform voice name (P156), or null for the engine default. */
    fun getVoiceName(context: Context): String? =
        prefs(context).getString("tts_voice_name", null)?.takeIf { it.isNotBlank() }
    fun setVoiceName(context: Context, value: String?) {
        prefs(context).edit().apply {
            if (value.isNullOrBlank()) remove("tts_voice_name") else putString("tts_voice_name", value)
        }.apply()
    }

    /** TTS pitch multiplier; 1f = normal. */
    fun getPitch(context: Context): Float = prefs(context).getFloat("tts_pitch", 1f).coerceIn(0.25f, 4f)
    fun setPitch(context: Context, value: Float) {
        prefs(context).edit().putFloat("tts_pitch", value.coerceIn(0.25f, 4f)).apply()
    }

    // ------------------------------------------------------------ hands-free / duplex (IMP-177/178)

    /** Hands-free dictation (IMP-177): VAD-driven turns in Voice Call instead of hold-to-talk. Off by default. */
    fun getHandsFree(context: Context): Boolean = prefs(context).getBoolean("hands_free_voice", false)
    fun setHandsFree(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("hands_free_voice", value).apply()
    }

    /** Barge-in (IMP-177/178): speech while TTS plays interrupts the reply. Defaults on when hands-free is on. */
    fun getBargeIn(context: Context): Boolean = prefs(context).getBoolean("voice_barge_in", true)
    fun setBargeIn(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("voice_barge_in", value).apply()
    }

    /** Preferred duplex call route (IMP-178): bluetooth/wired/speaker/earpiece. */
    fun getCallRoute(context: Context): String =
        prefs(context).getString("call_route", CALL_ROUTE_AUTO)?.takeIf { it.isNotBlank() } ?: CALL_ROUTE_AUTO
    fun setCallRoute(context: Context, value: String) {
        prefs(context).edit().putString("call_route", value.ifBlank { CALL_ROUTE_AUTO }).apply()
    }

    /** Persisted call-route ids (IMP-178), mapped by VoiceCallAudioRouter.routeForPreference. */
    const val CALL_ROUTE_AUTO = "auto"
    const val CALL_ROUTE_BLUETOOTH = "bluetooth"
    const val CALL_ROUTE_WIRED = "wired"
    const val CALL_ROUTE_SPEAKER = "speaker"
    const val CALL_ROUTE_EARPIECE = "earpiece"

    // ------------------------------------------------------------ vendor STT

    /** One persisted vendor speech-to-text config (P153). [apiKey] is plaintext
     *  only in memory; on disk it exists solely as `apiKeySealed`. */
    data class VendorSttConfig(
        val id: String = UUID.randomUUID().toString(),
        /** "" = detect from endpoint/model/name (VendorAsrRouting.kindOf); a stored value wins. */
        val kind: String = "",
        val name: String = "",
        val endpoint: String = "",
        val model: String = "",
        val language: String = "",
        val apiKey: String = "",
    )

    fun loadVendorStt(context: Context): List<VendorSttConfig> = loadSttServices(context)

    /**
     * IMP-059: the ONE STT endpoint store. Speech input used to read only
     * `vendor_stt_json` ([VendorSttConfig]) while Voice services wrote only
     * `custom_services_json` ([CustomVoiceService] STT rows), so a service
     * added on one page never appeared on the other. Both readers now merge:
     * vendor rows (vendor kind + language kept) plus custom STT rows
     * ([CustomVoiceService.SPEECH_TO_TEXT]; the speech-input choice is the
     * user's explicit enable, so the custom `enabled` flag does not filter
     * here), de-duplicated by id with the vendor store winning a same-id
     * collision (it carries the fuller model). Custom rows carry no vendor
     * kind, so [VendorSttConfig.kind] stays blank and
     * `VendorAsrRouting.kindOf` detects the protocol as before. Existing
     * rows are read, never rewritten: no migration write, no key loss.
     */
    fun loadSttServices(context: Context): List<VendorSttConfig> {
        val vendor = readVendorSttRaw(context)
        val vendorIds = vendor.map { it.id }.toSet()
        val custom = loadCustomServices(context)
            .filter { it.kind == CustomVoiceService.SPEECH_TO_TEXT && it.id !in vendorIds }
            .map { it.toVendorSttConfig() }
        return vendor + custom
    }

    /** Projection of a custom STT service onto the vendor listen shape (IMP-059). */
    fun CustomVoiceService.toVendorSttConfig(): VendorSttConfig = VendorSttConfig(
        id = id,
        name = name,
        endpoint = endpoint,
        model = model,
        language = language,
        apiKey = apiKey,
    )

    private fun readVendorSttRaw(context: Context): List<VendorSttConfig> {
        val raw = prefs(context).getString("vendor_stt_json", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        VendorSttConfig(
                            id = o.optString("id"),
                            kind = o.optString("kind"),
                            name = o.optString("name"),
                            endpoint = o.optString("endpoint"),
                            model = o.optString("model"),
                            language = o.optString("language"),
                            apiKey = open(o.optString("apiKeySealed")),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveVendorStt(context: Context, config: VendorSttConfig) {
        if (config.name.isBlank()) return
        if (!canOpenAll(context, "vendor_stt_json")) return
        val next = readVendorSttRaw(context).filter { it.id != config.id } + config
        writeVendorStt(context, next)
        // IMP-059: keep a same-id custom STT row (created on Voice services)
        // in step so the two readers never diverge on an edit.
        val custom = loadCustomServices(context).firstOrNull { it.id == config.id }
        if (custom != null) {
            val synced = custom.copy(
                name = config.name,
                endpoint = config.endpoint,
                model = config.model,
                language = config.language,
                apiKey = config.apiKey,
            )
            if (!canOpenAll(context, "custom_services_json")) return
            writeCustomServices(
                context,
                loadCustomServices(context).filter { it.id != config.id } + synced,
            )
        }
    }

    fun deleteVendorStt(context: Context, id: String): Boolean {
        if (!canOpenAll(context, "vendor_stt_json")) return false
        val current = readVendorSttRaw(context)
        val next = current.filter { it.id != id }
        val removed = next.size != current.size
        if (removed) writeVendorStt(context, next)
        // IMP-059: a service added on Voice services lives only in the custom
        // store; deleting it from Speech input must remove it there too.
        val customRemoved = deleteCustomService(context, id)
        return removed || customRemoved
    }

    private fun writeVendorStt(context: Context, list: List<VendorSttConfig>) {
        // IMP-148: abort the save if any key cannot be sealed.
        val rows = mutableListOf<JSONObject>()
        for (c in list) {
            val sealed = seal(c.apiKey) ?: return
            rows += JSONObject()
                .put("id", c.id)
                .put("kind", c.kind)
                .put("name", c.name)
                .put("endpoint", c.endpoint)
                .put("model", c.model)
                .put("language", c.language)
                .put("apiKeySealed", sealed)
        }
        val arr = JSONArray()
        rows.forEach { arr.put(it) }
        prefs(context).edit().putString("vendor_stt_json", arr.toString()).apply()
    }

    // ------------------------------------------------------------ custom services

    /** One custom voice service (P158): a user-declared STT/TTS endpoint. */
    data class CustomVoiceService(
        val id: String = UUID.randomUUID().toString(),
        val name: String = "",
        val kind: String = SPEECH_TO_TEXT,
        val endpoint: String = "",
        val model: String = "",
        val apiKey: String = "",
        val enabled: Boolean = true,
        /** IMP-059: STT language tag (mirrors [VendorSttConfig.language]); blank = Auto/detect. */
        val language: String = "",
    ) {
        companion object {
            const val SPEECH_TO_TEXT = "Speech to text"
            const val TEXT_TO_SPEECH = "Text to speech"
        }
    }

    fun loadCustomServices(context: Context): List<CustomVoiceService> {
        val raw = prefs(context).getString("custom_services_json", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        CustomVoiceService(
                            id = o.optString("id"),
                            name = o.optString("name"),
                            kind = o.optString("kind").ifBlank { CustomVoiceService.SPEECH_TO_TEXT },
                            endpoint = o.optString("endpoint"),
                            model = o.optString("model"),
                            apiKey = open(o.optString("apiKeySealed")),
                            enabled = o.optBoolean("enabled", true),
                            language = o.optString("language"),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveCustomService(context: Context, service: CustomVoiceService) {
        if (service.name.isBlank()) return
        if (!canOpenAll(context, "custom_services_json")) return
        val next = loadCustomServices(context).filter { it.id != service.id } + service
        writeCustomServices(context, next)
        // IMP-059: keep a same-id vendor STT row in step (see [saveVendorStt]).
        if (service.kind == CustomVoiceService.SPEECH_TO_TEXT) {
            val vendor = readVendorSttRaw(context).firstOrNull { it.id == service.id }
            if (vendor != null && canOpenAll(context, "vendor_stt_json")) {
                val synced = vendor.copy(
                    name = service.name,
                    endpoint = service.endpoint,
                    model = service.model,
                    language = service.language,
                    apiKey = service.apiKey,
                )
                writeVendorStt(
                    context,
                    readVendorSttRaw(context).filter { it.id != service.id } + synced,
                )
            }
        }
    }

    fun deleteCustomService(context: Context, id: String): Boolean {
        if (!canOpenAll(context, "custom_services_json")) return false
        val current = loadCustomServices(context)
        val next = current.filter { it.id != id }
        val removed = next.size != current.size
        if (removed) writeCustomServices(context, next)
        // IMP-059: mirror of [deleteVendorStt] — a same-id vendor STT row
        // (created on Speech input) must not outlive its custom twin.
        val vendorRemoved = if (canOpenAll(context, "vendor_stt_json")) {
            val vendorCurrent = readVendorSttRaw(context)
            val vendorNext = vendorCurrent.filter { it.id != id }
            if (vendorNext.size != vendorCurrent.size) {
                writeVendorStt(context, vendorNext)
                true
            } else false
        } else false
        return removed || vendorRemoved
    }

    fun setCustomServiceEnabled(context: Context, id: String, enabled: Boolean) {
        // IMP-148: like the other savers, refuse to rewrite while a stored
        // secret cannot be opened — load() blanks it and re-sealing ""
        // would wipe the saved key when only the enabled flag changed.
        if (!canOpenAll(context, "custom_services_json")) return
        val next = loadCustomServices(context).map { if (it.id == id) it.copy(enabled = enabled) else it }
        writeCustomServices(context, next)
    }

    private fun writeCustomServices(context: Context, list: List<CustomVoiceService>) {
        // IMP-148: abort the save if any key cannot be sealed.
        val rows = mutableListOf<JSONObject>()
        for (s in list) {
            val sealedKey = seal(s.apiKey) ?: return
            rows += JSONObject()
                .put("id", s.id)
                .put("name", s.name)
                .put("kind", s.kind)
                .put("endpoint", s.endpoint)
                .put("model", s.model)
                .apply { if (s.language.isNotBlank()) put("language", s.language) }
                .put("apiKeySealed", sealedKey)
                .put("enabled", s.enabled)
        }
        val arr = JSONArray()
        rows.forEach { arr.put(it) }
        prefs(context).edit().putString("custom_services_json", arr.toString()).apply()
    }

    /** Fallback toggles (P158): allow falling back to the next service/engine. */
    fun getFallbackStt(context: Context): Boolean = prefs(context).getBoolean("fallback_stt", true)
    fun setFallbackStt(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("fallback_stt", value).apply()
    }

    fun getFallbackTts(context: Context): Boolean = prefs(context).getBoolean("fallback_tts", true)
    fun setFallbackTts(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("fallback_tts", value).apply()
    }

    // ------------------------------------------------------------ realtime

    /** One persisted realtime voice provider config (P160). */
    data class RealtimeConfig(
        val id: String = UUID.randomUUID().toString(),
        val name: String = "",
        val endpoint: String = "",
        val model: String = "",
        val voice: String = "",
        val apiKey: String = "",
    )

    fun loadRealtime(context: Context): List<RealtimeConfig> {
        val raw = prefs(context).getString("realtime_json", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        RealtimeConfig(
                            id = o.optString("id"),
                            name = o.optString("name"),
                            endpoint = o.optString("endpoint"),
                            model = o.optString("model"),
                            voice = o.optString("voice"),
                            apiKey = open(o.optString("apiKeySealed")),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveRealtime(context: Context, config: RealtimeConfig) {
        if (config.name.isBlank()) return
        if (!canOpenAll(context, "realtime_json")) return
        val next = loadRealtime(context).filter { it.id != config.id } + config
        writeRealtime(context, next)
    }

    fun deleteRealtime(context: Context, id: String): Boolean {
        if (!canOpenAll(context, "realtime_json")) return false
        val current = loadRealtime(context)
        val next = current.filter { it.id != id }
        if (next.size == current.size) return false
        writeRealtime(context, next)
        return true
    }

    private fun writeRealtime(context: Context, list: List<RealtimeConfig>) {
        // IMP-148: abort the save if any key cannot be sealed.
        val rows = mutableListOf<JSONObject>()
        for (c in list) {
            val sealedKey = seal(c.apiKey) ?: return
            rows += JSONObject()
                .put("id", c.id)
                .put("name", c.name)
                .put("endpoint", c.endpoint)
                .put("model", c.model)
                .put("voice", c.voice)
                .put("apiKeySealed", sealedKey)
        }
        val arr = JSONArray()
        rows.forEach { arr.put(it) }
        prefs(context).edit().putString("realtime_json", arr.toString()).apply()
    }
}

/**
 * Honest reachability probe for a configured endpoint (P153/P158/P160 tests).
 * Opens a plain HTTP HEAD/GET on [endpoint] and reports only the transport
 * result — status code or DNS/connect failure. It never sends audio and never
 * claims a transcript or a working session. Call off the main thread.
 */
object VoiceEndpointTest {
    fun probe(endpoint: String): String {
        val url = endpoint.trim()
        if (url.isBlank()) return "No endpoint set."
        val target = if (url.startsWith("http://") || url.startsWith("https://")) url
        else "https://$url"
        return try {
            val conn = (URL(target).openConnection() as? HttpURLConnection)
                ?: return "Not an HTTP endpoint: $endpoint"
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.instanceFollowRedirects = true
            conn.setRequestMethod("GET")
            conn.connect()
            val code = conn.responseCode
            conn.disconnect()
            when {
                code in 200..299 -> "Reachable (HTTP $code). Config/endpoint only — no audio was sent."
                code in 300..399 -> "Responded with a redirect (HTTP $code). Config/endpoint only — no audio was sent."
                code in 400..499 -> "Reachable, but the service refused this request (HTTP $code). Check the endpoint, model and key."
                code >= 500 -> "Reachable, but the service errored (HTTP $code)."
                else -> "Unexpected response (HTTP $code)."
            }
        } catch (e: IOException) {
            "Could not reach $target: ${e.message ?: e.javaClass.simpleName}"
        } catch (e: Exception) {
            "Could not test $target: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** Local validation only: what a config needs before it can be saved/tested. */
    fun validationProblems(name: String, endpoint: String, model: String): List<String> = buildList {
        if (name.isBlank()) add("Name is empty.")
        if (endpoint.isBlank()) add("Endpoint is empty.")
        if (model.isBlank()) add("Model is empty.")
    }
}

/** Language choices for the speech-input language picker (P153). */
object SpeechLanguages {
    val OPTIONS: List<Pair<String, String>> = listOf(
        "Auto" to "",
        "English (US)" to "en-US",
        "English (UK)" to "en-GB",
        "Tagalog" to "tl-PH",
        "Japanese" to "ja-JP",
        "Chinese (Simplified)" to "zh-CN",
        "Korean" to "ko-KR",
        "Spanish" to "es-ES",
        "French" to "fr-FR",
        "German" to "de-DE",
    )
    fun labelFor(tag: String): String =
        OPTIONS.firstOrNull { it.second == tag }?.first ?: tag.ifBlank { "Auto" }
}
