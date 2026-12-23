package com.example.shiina.skills

import com.example.shiina.core.learn.knowledge.AppKnowledgeDraft
import com.example.shiina.core.learn.knowledge.AppKnowledgeDraftStore
import com.example.shiina.core.learn.knowledge.AppKnowledgeStage
import com.example.shiina.core.learn.knowledge.AppKnowledgeTrial
import com.example.shiina.core.learn.knowledge.FrontMatter
import com.example.shiina.core.learn.knowledge.LearnedNote
import com.example.shiina.core.workspace.AtomicFiles
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * P149 on-device store for learned app-knowledge supplements
 * (`knowledge/app-drafts`, one meta.json + APP.md per version, archive +
 * journal kept so revisions behave like Shiina's). Adapted from Shiina's
 * `knowledge/AppKnowledgeFiles.kt` (Apache-2.0): same stage rules
 * (one pending draft per app, one injected supplement, trial revision
 * shadows the verified one until it verifies or is archived), written
 * against Shiina's filesDir.
 *
 * The user-facing learned-notes decision surface is the Memory Inbox
 * (`memory/MemoryScreen.kt` PendingInboxSection's learned-notes part,
 * checklist #29 follow-up — single home for approval decisions);
 * `KnowledgeScreen` lists notes read-only and links there, and
 * knowledge consumption reads [notes] via
 * `KnowledgeStore(... learnedNotes = store.notes())`.
 */
class AppKnowledgeFiles(dir: File) : AppKnowledgeDraftStore {
    private val root = File(dir, "knowledge/app-drafts")
    private val archive = File(root, "archive")
    private val journal = File(root, "changes.jsonl")
    private val idPattern = Regex("[A-Za-z0-9_-]+")

    @Synchronized override fun all(): List<AppKnowledgeDraft> =
        root.listFiles { f -> f.isDirectory && f.name != "archive" && idPattern.matches(f.name) }.orEmpty()
            .mapNotNull { d ->
                runCatching {
                    val row = Json.decodeFromString(AppKnowledgeDraft.serializer(), File(d, "meta.json").readText())
                    row.copy(markdown = File(d, "APP.md").readText())
                }.getOrNull()
            }

    @Synchronized override fun putPending(draft: AppKnowledgeDraft): Boolean {
        val rows = all()
        if (!idPattern.matches(draft.id) || !idPattern.matches(draft.appName) ||
            draft.stage != AppKnowledgeStage.Draft ||
            rows.any { it.appName == draft.appName && it.stage == AppKnowledgeStage.Draft } || stale(draft, rows)) return false
        save(draft)
        return true
    }

    @Synchronized override fun approve(id: String): Boolean {
        val rows = all()
        val old = rows.firstOrNull { it.id == id && it.stage == AppKnowledgeStage.Draft } ?: return false
        if (stale(old, rows)) {
            save(old.copy(stage = AppKnowledgeStage.Archived))
            return false
        }
        save(old.copy(stage = AppKnowledgeStage.Trial))
        archiveStale(old.appName)
        return true
    }

    @Synchronized override fun reject(id: String): Boolean {
        val old = all().firstOrNull { it.id == id && it.stage != AppKnowledgeStage.Archived } ?: return false
        save(old.copy(stage = AppKnowledgeStage.Archived))
        archiveStale(old.appName)
        return true
    }

    @Synchronized override fun recordTrial(appName: String, good: Boolean): AppKnowledgeDraft? {
        val rows = all()
        val old = AppKnowledgeTrial.inUse(rows, appName)?.takeIf { it.stage == AppKnowledgeStage.Trial } ?: return null
        val next = AppKnowledgeTrial.next(old, good)
        if (next.stage == AppKnowledgeStage.Verified) rows.filter {
            it.appName == appName && it.id != old.id && (it.stage == AppKnowledgeStage.Trial || it.stage == AppKnowledgeStage.Verified)
        }.forEach { save(it.copy(stage = AppKnowledgeStage.Archived)) }
        save(next)
        archiveStale(appName)
        return next
    }

    @Synchronized override fun notes(): Map<String, LearnedNote> {
        val rows = all()
        return rows.map { it.appName }.distinct().mapNotNull { app -> AppKnowledgeTrial.inUse(rows, app) }
            .associate { row -> row.appName to LearnedNote(FrontMatter.parse(row.markdown).second.trim(), trial = row.stage == AppKnowledgeStage.Trial) }
    }

    /** A fresh user-written note as a pending draft (screen-owned helper; stage rules still apply). */
    @Synchronized
    fun putUserNote(appName: String, display: String, packageName: String, markdown: String, nowMs: Long): AppKnowledgeDraft? {
        // IMP-156: declare what this note revises — the supplement the app
        // is using right now (trial shadows verified, per inUse) — BEFORE
        // archiving stale drafts and calling putPending. Without this the
        // draft carried revises=null, so `stale(draft, rows)` was true the
        // moment any supplement was in use: the second user note for an
        // app with an established note silently failed to save.
        val revises = AppKnowledgeTrial.inUse(all(), appName)?.id
        val draft = AppKnowledgeDraft(
            id = UUID.randomUUID().toString(),
            appName = appName,
            packageName = packageName,
            markdown = markdown,
            sourceRun = "user-note",
            stage = AppKnowledgeStage.Draft,
            createdAt = nowMs,
            revises = revises,
            display = display,
        )
        // An existing Draft for this app must not silently eat the user's
        // new note — archive the stale draft first, then let the new one in.
        // (putPending still refuses genuinely invalid drafts: bad ids, wrong stage.)
        archiveStale(appName)
        all().filter { it.appName == appName && it.stage == AppKnowledgeStage.Draft }
            .forEach { save(it.copy(stage = AppKnowledgeStage.Archived)) }
        return if (putPending(draft)) draft else null
    }

    private fun stale(draft: AppKnowledgeDraft, rows: List<AppKnowledgeDraft>) =
        draft.revises != AppKnowledgeTrial.inUse(rows, draft.appName)?.id

    private fun archiveStale(appName: String) {
        val rows = all()
        rows.filter { it.appName == appName && it.stage == AppKnowledgeStage.Draft && stale(it, rows) }
            .forEach { save(it.copy(stage = AppKnowledgeStage.Archived)) }
    }

    private fun save(row: AppKnowledgeDraft) {
        val d = File(root, row.id)
        if (d.exists()) {
            val revision = UUID.randomUUID().toString()
            d.copyRecursively(File(archive, revision), overwrite = true)
            journal.parentFile.mkdirs()
            journal.appendText(revision + " " + row.id + " " + row.stage + " " + System.currentTimeMillis() + "\n")
        }
        d.mkdirs()
        AtomicFiles.write(File(d, "APP.md"), row.markdown, durable = false)
        AtomicFiles.write(File(d, "meta.json"), Json.encodeToString(AppKnowledgeDraft.serializer(), row.copy(markdown = "")), durable = false)
    }
}
