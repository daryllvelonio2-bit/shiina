package com.example.shiina.calls

import android.content.Context
import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.settings.DEFAULT_KEY_ALIAS
import com.example.shiina.settings.KeyCipher
import com.example.shiina.settings.KeystoreKeyCipher
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Sealed stores for AI phone calls (P163/P167/P168/P170).
 *
 * Same pattern as ProviderStore/VoicePrefs: one org.json document per store,
 * secrets sealed with [KeystoreKeyCipher] under [DEFAULT_KEY_ALIAS] via
 * [SecretEnvelope] and stored only as `*Sealed` fields — never plaintext.
 * IMP-148: a value that cannot be sealed aborts the whole write (the
 * previous file stays intact); a saver also refuses when a stored sealed
 * field cannot be opened, so a transient Keystore failure never re-seals
 * "" over a saved secret. Display loads still open leniently as "" (see
 * [CallSealer.open]) without persisting that blank.
 *
 * What is sealed here: call persona "what to call you"/personal details
 * (P167) and call summary text (P170, may quote a call). Phone numbers in
 * templates/history stay plain structured fields (they are dialled, not
 * secrets) exactly as in core PhoneCallTemplate.number.
 */

/** Shared seal/open helpers, copied in shape from VoicePrefs (not imported: VoicePrefs' are private). */
internal object CallSealer {
    /**
     * Test-only cipher tunnel (precedent: `CompanionPrefs.testCipher`):
     * JVM tests inject an in-memory AES-GCM cipher so the sealed
     * round-trip runs without AndroidKeyStore. Null in production.
     */
    @Volatile internal var testCipher: KeyCipher? = null

    fun cipher(): KeyCipher = testCipher ?: KeystoreKeyCipher(DEFAULT_KEY_ALIAS)
    fun seal(value: String): String? =
        if (value.isBlank()) "" else runCatching { SecretEnvelope.sealText(cipher(), value) }.getOrNull()
    fun open(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        // IMP-148: null = seal/open failure (keystore busy/auth). Callers
        // must distinguish "no value" from "could not open" — openOrNull
        // below does; this lenient form is only for display fallbacks.
        return runCatching { SecretEnvelope.openText(cipher(), raw) }.getOrNull().orEmpty()
    }
    /** Strict open: null on any failure so savers can abort instead of
     *  overwriting the stored secret with "". */
    fun openOrNull(raw: String?): String? {
        if (raw.isNullOrBlank()) return ""
        return runCatching { SecretEnvelope.openText(cipher(), raw) }.getOrNull()
    }
}

// ---------------------------------------------------------------------------
// P167 — call persona
// ---------------------------------------------------------------------------

/**
 * The voice the AI uses on phone calls (P167). [callNameSealed] mirrors the
 * in-memory [callName] ("what to call you"); [detailsSealed] mirrors
 * [details] (personal details the AI may use on a call). Both are plaintext
 * only in memory; on disk they exist solely as sealed fields.
 */
data class CallPersona(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val voiceProfileId: String = "",
    val callName: String = "",
    val details: String = "",
    val enabled: Boolean = true,
)

/** org.json persona store under filesDir/call-personas/personas.json. */
object CallPersonaStore {
    const val DIR_NAME = "call-personas"
    private const val FILE_NAME = "personas.json"

    fun file(context: Context): File {
        val dir = File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }
        return File(dir, FILE_NAME)
    }

    fun load(context: Context): List<CallPersona> {
        val f = file(context)
        if (!f.isFile) return emptyList()
        return runCatching {
            val arr = JSONArray(f.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        CallPersona(
                            id = o.optString("id"),
                            name = o.optString("name"),
                            voiceProfileId = o.optString("voiceProfileId"),
                            callName = CallSealer.open(o.optString("callNameSealed")),
                            details = CallSealer.open(o.optString("detailsSealed")),
                            enabled = o.optBoolean("enabled", true),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun save(context: Context, persona: CallPersona) {
        if (persona.name.isBlank()) return
        // IMP-148: refuse the save when a stored secret cannot be opened —
        // load() blanks it and re-sealing "" would wipe it for good.
        if (!canOpenAll(context)) return
        val next = load(context).filter { it.id != persona.id } + persona
        write(context, next)
    }

    fun delete(context: Context, id: String): Boolean {
        if (!canOpenAll(context)) return false
        val current = load(context)
        val next = current.filter { it.id != id }
        if (next.size == current.size) return false
        write(context, next)
        return true
    }

    /** IMP-148: true only when every stored sealed field opens cleanly. */
    private fun canOpenAll(context: Context): Boolean {
        val f = file(context)
        if (!f.isFile) return true
        return runCatching {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).all { i ->
                val o = arr.optJSONObject(i) ?: return@all false
                o.optString("callNameSealed").let { it.isBlank() || CallSealer.openOrNull(it) != null } &&
                    o.optString("detailsSealed").let { it.isBlank() || CallSealer.openOrNull(it) != null }
            }
        }.getOrDefault(false)
    }

    private fun write(context: Context, list: List<CallPersona>) {
        // IMP-148: abort if sealing fails — never overwrite with "".
        val rows = mutableListOf<JSONObject>()
        for (p in list) {
            val callNameSealed = CallSealer.seal(p.callName) ?: return
            val detailsSealed = CallSealer.seal(p.details) ?: return
            rows += JSONObject()
                .put("id", p.id)
                .put("name", p.name)
                .put("voiceProfileId", p.voiceProfileId)
                .put("callNameSealed", callNameSealed)
                .put("detailsSealed", detailsSealed)
                .put("enabled", p.enabled)
        }
        val arr = JSONArray()
        rows.forEach { arr.put(it) }
        // IMP-148: atomic write (tmp + rename) — a crash mid-writeText
        // would truncate the store to unparseable JSON.
        runCatching {
            AtomicFiles.write(file(context), arr.toString(), durable = false,
                move = AtomicFiles.Move.AtomicThenRename, fallback = AtomicFiles.Fallback.None)
        }
    }
}

// ---------------------------------------------------------------------------
// P168 — call templates (+ instructions store)
// ---------------------------------------------------------------------------

/**
 * One saved call template/screen entry (P168). Mirrors core
 * `PhoneCallTemplate(name, task, scene, number, contact)` plus a stable [id]
 * for editing. [scene] is a core `PhoneCallScene.id` or "" (none). The task
 * text is the instruction the user saved for themselves — stored plain like
 * core templates (it is shown in the dial tool prompt by design); unlike
 * persona details it carries no sealed secret here.
 */
data class CallTemplateEntry(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val task: String = "",
    val sceneId: String = "",
    val number: String = "",
    val contact: String = "",
)

/** org.json template store under filesDir/call-templates/templates.json. */
object CallTemplatesStore {
    const val DIR_NAME = "call-templates"
    private const val FILE_NAME = "templates.json"

    fun file(context: Context): File {
        val dir = File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }
        return File(dir, FILE_NAME)
    }

    fun load(context: Context): List<CallTemplateEntry> {
        val f = file(context)
        if (!f.isFile) return emptyList()
        return runCatching {
            val arr = JSONArray(f.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        CallTemplateEntry(
                            id = o.optString("id"),
                            name = o.optString("name"),
                            task = o.optString("task"),
                            sceneId = o.optString("scene"),
                            number = o.optString("number"),
                            contact = o.optString("contact"),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun save(context: Context, entry: CallTemplateEntry) {
        if (entry.name.isBlank() || entry.task.isBlank()) return
        val next = load(context).filter { it.id != entry.id } + entry
        write(context, next)
    }

    fun delete(context: Context, id: String): Boolean {
        val current = load(context)
        val next = current.filter { it.id != id }
        if (next.size == current.size) return false
        write(context, next)
        return true
    }

    private fun write(context: Context, list: List<CallTemplateEntry>) {
        val arr = JSONArray()
        for (t in list) {
            arr.put(
                JSONObject()
                    .put("id", t.id)
                    .put("name", t.name.take(40))
                    .put("task", t.task.take(400))
                    .put("scene", t.sceneId)
                    .put("number", t.number)
                    .put("contact", t.contact.take(40))
            )
        }
        runCatching {
            AtomicFiles.write(file(context), arr.toString(), durable = false,
                move = AtomicFiles.Move.AtomicThenRename, fallback = AtomicFiles.Fallback.None)
        }
    }
}

/**
 * General call-instructions store (P168): standing instructions the AI
 * follows on every call (e.g. "never confirm prices over 500"). Kept here as
 * one free-text document; the host feeds it to the call prompt. Stored plain
 * (user's own instruction text, shown back in the editor by design).
 */
object CallInstructionsStore {
    const val DIR_NAME = "call-instructions"
    private const val FILE_NAME = "instructions.json"

    fun file(context: Context): File {
        val dir = File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }
        return File(dir, FILE_NAME)
    }

    fun load(context: Context): String {
        val f = file(context)
        if (!f.isFile) return ""
        return runCatching { JSONObject(f.readText()).optString("text") }.getOrDefault("")
    }

    fun save(context: Context, text: String) {
        runCatching {
            AtomicFiles.write(file(context), JSONObject().put("text", text).toString(), durable = false,
                move = AtomicFiles.Move.AtomicThenRename, fallback = AtomicFiles.Fallback.None)
        }
    }
}

// ---------------------------------------------------------------------------
// P170 — call summaries / history
// ---------------------------------------------------------------------------

/**
 * One finished phone-call record (P170). Durations and timestamps are real
 * values recorded by the in-call service at call end; nothing here is
 * invented. [summarySealed] (may quote the other party) is sealed exactly
 * like persona details. [transcript] is only ever written from a host
 * callback result (see CallHistoryRoot) — this store never fabricates one.
 */
data class CallSummaryRecord(
    val id: String = UUID.randomUUID().toString(),
    val callId: String = "",
    val number: String = "",
    val contactName: String = "",
    val direction: String = "outgoing", // "outgoing" | "incoming"
    val startedAtMillis: Long = System.currentTimeMillis(),
    val endedAtMillis: Long = System.currentTimeMillis(),
    val durationSeconds: Long = 0,
    val outcome: String = "", // connected | missed | declined | failed | unknown
    val summary: String = "",
    val transcript: String = "",
    val audioPath: String = "",
)

/** org.json summary store under filesDir/call-summaries/call-summaries.json. */
object CallSummariesStore {
    const val DIR_NAME = "call-summaries"
    private const val FILE_NAME = "call-summaries.json"

    fun file(context: Context): File {
        val dir = File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }
        return File(dir, FILE_NAME)
    }

    fun load(context: Context): List<CallSummaryRecord> {
        val f = file(context)
        if (!f.isFile) return emptyList()
        return runCatching {
            val arr = JSONArray(f.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        CallSummaryRecord(
                            id = o.optString("id"),
                            callId = o.optString("callId"),
                            number = o.optString("number"),
                            contactName = o.optString("contactName"),
                            direction = o.optString("direction").ifBlank { "outgoing" },
                            startedAtMillis = o.optLong("startedAtMillis"),
                            endedAtMillis = o.optLong("endedAtMillis"),
                            durationSeconds = o.optLong("durationSeconds"),
                            outcome = o.optString("outcome"),
                            summary = CallSealer.open(o.optString("summarySealed")),
                            transcript = if (o.has("transcriptSealed")) CallSealer.open(o.optString("transcriptSealed")) else o.optString("transcript"),
                            audioPath = o.optString("audioPath"),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun append(context: Context, record: CallSummaryRecord) {
        if (!canOpenAll(context)) return
        val next = load(context) + record
        write(context, next)
    }

    fun save(context: Context, record: CallSummaryRecord) {
        if (!canOpenAll(context)) return
        val next = load(context).filter { it.id != record.id } + record
        write(context, next)
    }

    fun delete(context: Context, id: String): Boolean {
        if (!canOpenAll(context)) return false
        val current = load(context)
        val next = current.filter { it.id != id }
        if (next.size == current.size) return false
        write(context, next)
        return true
    }

    fun clear(context: Context) = write(context, emptyList())

    /** IMP-148: true only when every stored sealed field opens cleanly
     *  (sealed and legacy-plain transcript both covered). */
    private fun canOpenAll(context: Context): Boolean {
        val f = file(context)
        if (!f.isFile) return true
        return runCatching {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).all { i ->
                val o = arr.optJSONObject(i) ?: return@all false
                o.optString("summarySealed").let { it.isBlank() || CallSealer.openOrNull(it) != null } &&
                    (!o.has("transcriptSealed") ||
                        o.optString("transcriptSealed").let { it.isBlank() || CallSealer.openOrNull(it) != null })
            }
        }.getOrDefault(false)
    }

    private fun write(context: Context, list: List<CallSummaryRecord>) {
        // IMP-148: abort the whole write if any secret cannot be sealed —
        // never persist "" over a stored secret on a transient keystore
        // failure.
        val sealedRows = mutableListOf<JSONObject>()
        for (r in list) {
            val summarySealed = CallSealer.seal(r.summary) ?: return
            val transcriptSealed = CallSealer.seal(r.transcript) ?: return
            sealedRows += JSONObject()
                .put("id", r.id)
                .put("callId", r.callId)
                .put("number", r.number)
                .put("contactName", r.contactName)
                .put("direction", r.direction)
                .put("startedAtMillis", r.startedAtMillis)
                .put("endedAtMillis", r.endedAtMillis)
                .put("durationSeconds", r.durationSeconds)
                .put("outcome", r.outcome)
                .put("summarySealed", summarySealed)
                .put("transcriptSealed", transcriptSealed)
                .put("audioPath", r.audioPath)
        }
        val arr = JSONArray()
        sealedRows.forEach { arr.put(it) }
        runCatching {
            AtomicFiles.write(file(context), arr.toString(), durable = false,
                move = AtomicFiles.Move.AtomicThenRename, fallback = AtomicFiles.Fallback.None)
        }
    }
}
