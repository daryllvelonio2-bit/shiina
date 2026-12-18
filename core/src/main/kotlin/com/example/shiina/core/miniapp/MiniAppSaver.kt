package com.example.shiina.core.miniapp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.time.ZoneId

/** Trial-runs a new UI version (design doc section 11.3 step 4): returns script errors, bridge call failures and the like verbatim; an empty list means no problem. */
fun interface UiProbe {
    suspend fun probe(manifest: MiniAppManifest, files: Map<String, ByteArray>): List<String>
}

/** Probe errors worth failing a save on: blank entries (e.g. an empty hidden error box in the page) are not errors, and repeats say nothing twice. */
internal fun meaningfulProbeErrors(raw: List<String>): List<String> =
    raw.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

/**
 * One miniapp_save save. [id] null means create: the whole [manifest] is required, [files] are all content;
 * changing an existing one requires [baseVersion] to equal the current version; the manifest is given whole, as [manifestPatch], or not at all (UI-only change).
 * app.json can only change via the manifest and must not appear in [files]. [conversationId] is recorded as the bound conversation only at creation.
 */
data class SaveRequest(
    val id: String?,
    val baseVersion: Int?,
    val manifest: JsonObject?,
    val manifestPatch: JsonArray?,
    val files: List<FileChange>,
    val note: String,
    val confirmDestructive: Boolean,
    val conversationId: String?,
    val origin: AppOrigin = AppOrigin.Own,
)

sealed interface SaveOutcome {
    /** Built, or saved as a new version; [steps] is what migration did, one English sentence per step, empty when there was no migration. */
    data class Saved(val entry: MiniAppEntry, val created: Boolean, val steps: List<String>, val placeholderUi: String? = null) : SaveOutcome

    /** The request itself or the manifest is at fault, each English message verbatim (patch and manifest-check messages passed through as-is). */
    data class Invalid(val issues: List<String>) : SaveOutcome

    /** Data would be lost: ask the user with ask_user first, then re-save with confirmDestructive. */
    data class NeedsConfirm(val destructive: List<Destructive>) : SaveOutcome

    /** baseVersion mismatch: changed elsewhere midway, have the model re-open. */
    data class Conflict(val current: Int) : SaveOutcome

    /** Trial run failed; no new version was made. */
    data class ProbeFailed(val errors: List<String>) : SaveOutcome
}

/**
 * The save flow (design doc sections 11.1, 11.3): compose the new manifest and files -> [ManifestCheck] -> [SchemaDiff.plan] ->
 * stop when data would be lost without confirmation -> trial run -> [MiniAppStore.create] or [MiniAppStore.commit] (snapshots, migration and version writing all live in the store).
 * Local times in migration defaults are interpreted per [zone].
 * After an existing miniapp's current version changes (new version saved, rollback succeeded), [onVersionChanged] is called (the app side re-aligns feeds to the new manifest from this);
 * if it throws, that counts as its own problem only: the version has already changed and the result is still returned.
 */
class MiniAppSaver(
    private val store: MiniAppStore,
    private val probe: UiProbe,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val onVersionChanged: (id: String) -> Unit = {},
) {
    // Only one save at a time: two saves would both compute migration from the same baseVersion and commit in sequence, and the second migration would act on an already-changed database.
    // Rollback takes the same lock: otherwise a rollback arriving between the trial run's version check and the commit would make the migration act on the rolled-back database
    private val mutex = Mutex()

    suspend fun save(req: SaveRequest): SaveOutcome = mutex.withLock {
        requestIssue(req)?.let { return SaveOutcome.Invalid(listOf(it)) }
        if (req.id == null) create(req) else edit(req.id, req)
    }

    /**
     * Installs an imported package (design doc section 12.2 step 3): the same path as creating -- path checks, [ManifestCheck] (including file presence), trial run,
     * [MiniAppStore.create]; binds no conversation. Files are taken by bytes ([FileChange] only holds text; binary files like icons would corrupt going through it).
     * The manifest's binding items are cleared by the caller beforehand.
     */
    suspend fun install(m: MiniAppManifest, files: Map<String, ByteArray>, origin: AppOrigin, note: String): SaveOutcome = mutex.withLock {
        files.keys.firstNotNullOfOrNull { p -> MiniAppStore.pathIssue(p)?.let { "files: bad path \"$p\": $it" } }
            ?.let { return invalid(it) }
        createChecked(m, files, origin, conversationId = null, note = note)
    }

    /** Rolls back to version [version] ([MiniAppStore.rollback]), queued with saves: an in-progress save finishes before the rollback. */
    suspend fun rollback(id: String, version: Int, useSnapshot: Boolean): RollbackResult = mutex.withLock {
        store.rollback(id, version, useSnapshot).also { if (it == RollbackResult.Done) versionChanged(id) }
    }

    /** Called under the lock: the next save or rollback waits until feeds are aligned to this version. */
    private fun versionChanged(id: String) {
        try {
            onVersionChanged(id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The callback logs for itself; the version has already changed and must not be reported as unchanged
        }
    }

    private suspend fun create(req: SaveRequest): SaveOutcome {
        val json = req.manifest
            ?: return invalid("manifest: required when creating a mini app — send manifest first, then save files in a follow-up save with the returned id and baseVersion (manifestPatch only changes an existing one)")
        req.files.firstOrNull { it.content == null || it.edits.isNotEmpty() || it.delete }
            ?.let { return invalid("files.${it.path}: only content is allowed when creating a mini app") }
        val m = decode(json).getOrElse { return invalid(it) }
        val files = PackagePatch.files(emptyMap(), req.files).getOrElse { return invalid(it) }
        // Manifest-first creation: a creation call carrying only the manifest
        // (two large params in one call are easy for a model to lose one of)
        // still succeeds; the missing UI entry gets a minimal placeholder the
        // follow-up files-only save replaces. Imports stay strict (install()).
        val placeholder = if (m.ui in files) null else m.ui
        val staged = if (placeholder == null) files else files + (placeholder to placeholderUi(m.name))
        return createChecked(m, staged, req.origin, req.conversationId, req.note, placeholder)
    }

    private fun placeholderUi(name: String): ByteArray {
        val title = name.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        return "<!doctype html><html><head><meta charset=\"utf-8\"><title>$title</title></head><body><p>$title</p></body></html>"
            .toByteArray(Charsets.UTF_8)
    }

    /** Shared by create and import: manifest check -> trial run -> create. */
    private suspend fun createChecked(
        m: MiniAppManifest,
        files: Map<String, ByteArray>,
        origin: AppOrigin,
        conversationId: String?,
        note: String,
        placeholderUi: String? = null,
    ): SaveOutcome {
        ManifestCheck.issues(m, files.keys).ifNotEmpty { return SaveOutcome.Invalid(it) }
        meaningfulProbeErrors(probe.probe(m, files)).ifNotEmpty { return SaveOutcome.ProbeFailed(it) }
        val entry = store.create(m, files, origin, conversationId, note)
        return SaveOutcome.Saved(entry, created = true, steps = emptyList(), placeholderUi = placeholderUi)
    }

    private suspend fun edit(id: String, req: SaveRequest): SaveOutcome {
        val entryAtStart = store.entry(id) ?: return invalid("id: no mini app \"$id\"")
        val current = entryAtStart.version
        if (req.baseVersion != current) return SaveOutcome.Conflict(current)
        val old = store.manifest(id, current).copy(name = entryAtStart.name)
        val (json, renames) = when {
            req.manifest != null -> req.manifest to emptyList()
            req.manifestPatch != null -> {
                val base = MiniAppJson.encodeToJsonElement(MiniAppManifest.serializer(), old).jsonObject
                PackagePatch.manifest(base, req.manifestPatch).getOrElse { return invalid(it) }
            }
            // Neither given: UI-only change, manifest unchanged
            else -> null to emptyList()
        }
        val m = if (json == null) old else decode(json).getOrElse { return invalid(it) }
        val base = store.files(id, current).keys.associateWith { path ->
            store.read(id, path, current) ?: error("file $path of $id v$current vanished")
        }
        val files = PackagePatch.files(base, req.files).getOrElse { return invalid(it) }
        ManifestCheck.issues(m, files.keys).ifNotEmpty { return SaveOutcome.Invalid(it) }
        val plan = try {
            SchemaDiff.plan(old, m, renames, store.db(id))
        } catch (e: IllegalArgumentException) {
            return invalid(e)
        }
        if (plan.destructive.isNotEmpty() && !req.confirmDestructive) return SaveOutcome.NeedsConfirm(plan.destructive)
        meaningfulProbeErrors(probe.probe(m, files)).ifNotEmpty { return SaveOutcome.ProbeFailed(it) }
        // During the trial run the user may have rolled back in the version list: migration was computed for the old version and is unusable once the version changed
        val now = store.entry(id)?.version ?: return invalid("id: no mini app \"$id\"")
        if (now != current) return SaveOutcome.Conflict(now)
        val entry = store.commit(id, m, files, plan, req.note, zone)
        versionChanged(id)
        return SaveOutcome.Saved(entry, created = false, steps = plan.steps.map(::describe))
    }

    /** Request-shape problems relevant to both create and modify; null means none. */
    private fun requestIssue(req: SaveRequest): String? {
        if (req.manifest != null && req.manifestPatch != null) return "give either manifest or manifestPatch, not both"
        if (req.files.any { it.path == APP_JSON }) return "files: app.json must be changed through manifest or manifestPatch"
        // Paths must be checked before the trial run: the trial run writes files to a temporary directory
        return req.files.firstNotNullOfOrNull { c -> MiniAppStore.pathIssue(c.path)?.let { "files: bad path \"${c.path}\": $it" } }
    }

    /** Converts the manifest JSON to [MiniAppManifest]; failure messages keep only the first line (kotlinx's trailing "fix the Json config" hints are useless to the model). */
    private fun decode(json: JsonObject): Result<MiniAppManifest> = try {
        Result.success(MiniAppJson.decodeFromJsonElement(MiniAppManifest.serializer(), json))
    } catch (e: SerializationException) {
        Result.failure(IllegalArgumentException("manifest: " + (e.message?.lineSequence()?.first() ?: "cannot be read")))
    }

    private fun invalid(message: String) = SaveOutcome.Invalid(listOf(message))

    private fun invalid(e: Throwable) = invalid(e.message ?: e.toString())

    private inline fun List<String>.ifNotEmpty(block: (List<String>) -> Nothing) {
        if (isNotEmpty()) block(this)
    }

    private companion object {
        const val APP_JSON = "app.json"

        /** One migration step's English explanation. */
        fun describe(step: SchemaStep): String = when (step) {
            is SchemaStep.AddTable -> "add table ${step.name}"
            is SchemaStep.AddColumn -> "add column ${step.table}.${step.column}"
            is SchemaStep.DropTable -> "drop table ${step.name}"
            is SchemaStep.Rebuild -> {
                val details = step.renames.map { (from, to) -> "rename $from→$to" } + step.dropped.map { "drop $it" }
                "rebuild table ${step.table}" + if (details.isEmpty()) "" else details.joinToString("; ", " (", ")")
            }
        }
    }
}
