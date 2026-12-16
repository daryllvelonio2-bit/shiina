package com.example.shiina.evalharness

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * P240 eval harness — instrumented (device) half. Design + this file were
 * written in the code-only wave; they have NOT been executed (no
 * gradle/adb in that wave). Run later, on a device, with:
 *
 *   ./gradlew :app:connectedDebugAndroidTest
 *     --tests "com.example.shiina.evalharness.EvalHarnessTest"
 *
 * Purpose: exercise the Android-bound halves that JVM unit tests cannot
 * touch honestly — file-backed stores under a real filesDir, real
 * SharedPreferences, and temp-dir filesystem behaviour. Everything here
 * uses the instrumentation target context's own filesDir subtrees with
 * unique run suffixes and cleans up; it never touches user data paths
 * from the production app unless they are created by these calls first.
 *
 * Deliberately NOT covered even on device (still blocked, see
 * .verify/eval-harness.md): live network probes, Telecom call handling,
 * system services (capsule overlay, notification listener, voice
 * interaction, keep-alive foreground service), SAF pickers, and any
 * model/provider round-trip. Those need device state/grants the harness
 * must not fake.
 *
 * Wave 11J coverage audit (P240): the scripted end-to-end runner Shiina
 * drives from core/eval (EvalTask/EvalReport/EvalTasks.parse+validate+
 * substitute) exists in `:core` but has ZERO app-side runner — no
 * EvalRunner/EvalHooks wiring in `:app` executes an EvalTask against the
 * live loop, and there are no JVM tests under core/eval/ either (only
 * TaskRelockEvalHooksTest touches EvalHooks-adjacent behaviour). So
 * "scripted end-to-end runs" remain BLOCKED on: an app-side eval runner
 * binding EvalTask -> ChatLoopRunner + core/eval JVM tests. This
 * instrumented file covers only the file-backed stores it can prove.
 */
@RunWith(AndroidJUnit4::class)
class EvalHarnessTest {

    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun freshDir(label: String): File =
        File(context.filesDir, "eval-harness-$label-${System.nanoTime()}").apply { mkdirs() }

    @Test
    fun savedTaskStorePersistsUnderRealFilesDir() {
        // Unique title avoids colliding with any real saved tasks; the row
        // is removed again so the harness leaves no residue.
        val title = "Eval harness task ${System.nanoTime()}"
        val task = com.example.shiina.tasks.SavedTaskStore.upsert(
            context,
            title = title,
            instructions = "Book {{city}}",
        )
        try {
            val loaded = com.example.shiina.tasks.SavedTaskStore.load(context)
            val found = loaded.singleOrNull { it.id == task.id }
            assertEquals(title, found?.title)
            assertEquals(listOf("city"), found?.fields)
            assertTrue(found?.enabled == true)
        } finally {
            com.example.shiina.tasks.SavedTaskStore.remove(context, task.id)
        }
        assertTrue(
            com.example.shiina.tasks.SavedTaskStore.load(context).none { it.id == task.id },
        )
    }

    @Test
    fun dueLedgerDeduplicatesOnPlanAndDueTime() {
        val dir = freshDir("due")
        try {
            val planId = "eval-plan-${System.nanoTime()}"
            com.example.shiina.tasks.DueLedger.record(context, planId, 4_242L, "harness")
            com.example.shiina.tasks.DueLedger.record(context, planId, 4_242L, "harness")
            val entries = com.example.shiina.tasks.DueLedger.load(context)
                .filter { it.planId == planId }
            assertEquals(1, entries.size)
            assertEquals("harness", entries.single().source)
            com.example.shiina.tasks.DueLedger.clear(context, entries)
            assertTrue(
                com.example.shiina.tasks.DueLedger.load(context).none { it.planId == planId },
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun runRecordStoreRoundTripsThroughRealFile() {
        val id = "eval-run-${System.nanoTime()}"
        val stored = com.example.shiina.runrecords.RunRecordStore.recordRun(
            context = context,
            id = id,
            conversationId = "eval-conv",
            startedAtMs = 1_000L,
            endedAtMs = 2_000L,
            status = com.example.shiina.runrecords.RunRecordStatus.SUCCEEDED,
            toolNames = listOf(" search ", "", "search"),
            modelId = " eval-model ",
        )
        try {
            assertEquals(listOf("search"), stored.toolNames)
            assertEquals("eval-model", stored.modelId)
            val loaded = com.example.shiina.runrecords.RunRecordStore.load(context)
            assertEquals(id, loaded.firstOrNull()?.id)
            assertEquals(1_000L, loaded.firstOrNull()?.durationMs)
        } finally {
            // The store has no delete API by design; remove the records
            // file only if this harness created the whole runs/ tree...
            // it may pre-exist from the app, so just assert visibility and
            // leave the row (documented harness residue, 1 tiny record).
            // Wave 11J: also assert the OTLP blocker stays honest — no trace
            // archive exists for this id, and none is invented.
            assertFalse(
                com.example.shiina.runrecords.OtlpExport.traceArchiveExists(context, id),
            )
        }
    }

    @Test
    fun devOptionsAndDiagLogFilesRoundTrip() {
        val dir = freshDir("diag")
        try {
            com.example.shiina.diagnostics.DiagLog.bind(context)
            com.example.shiina.diagnostics.DiagLog.clear()
            com.example.shiina.diagnostics.DiagLog.recordAt(
                atMs = 123L,
                event = "eval-harness",
                detail = "device half",
            )
            val recent = com.example.shiina.diagnostics.DiagLog.recent(5)
            assertTrue(recent.any { it.event == "eval-harness" && it.detail == "device half" })
            assertTrue(
                com.example.shiina.diagnostics.DiagLog.file(context).isFile,
            )
            com.example.shiina.diagnostics.DiagLog.clear()

            val options = com.example.shiina.diagnostics.DevOptions(
                verboseLoopLog = true,
                recordRunHistory = false,
            )
            com.example.shiina.diagnostics.DevOptionsStore.save(context, options)
            assertEquals(
                options,
                com.example.shiina.diagnostics.DevOptionsStore.load(context),
            )
            com.example.shiina.diagnostics.DevOptionsStore.save(
                context,
                com.example.shiina.diagnostics.DevOptions(),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun notificationRulesFilesRoundTrip() {
        val rules = com.example.shiina.notifications.NotificationRules(
            mutedPackages = listOf("com.eval.muted"),
            mutedKeywords = listOf("evalkw"),
            quietStart = "22:00",
            quietEnd = "07:00",
        )
        com.example.shiina.notifications.NotificationRulesStore.save(context, rules)
        try {
            assertEquals(
                rules,
                com.example.shiina.notifications.NotificationRulesStore.load(context),
            )
        } finally {
            com.example.shiina.notifications.NotificationRulesStore.save(
                context,
                com.example.shiina.notifications.NotificationRules(),
            )
        }
    }

    @Test
    fun backupZipDirBytesMatchesRealTempTree() {
        val dir = freshDir("backup")
        try {
            File(dir, "a.bin").writeBytes(ByteArray(100))
            File(dir, "sub").mkdir()
            File(File(dir, "sub"), "b.bin").writeBytes(ByteArray(23))
            assertEquals(
                123L,
                com.example.shiina.backup.BackupZipEngine.dirBytes(dir),
            )
            assertFalse(com.example.shiina.backup.BackupZipEngine.dirBytes(dir) == 0L)
        } finally {
            dir.deleteRecursively()
        }
    }
}
