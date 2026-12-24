package com.example.shiina.learn

import com.example.shiina.core.learn.replay.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * IMP-034: FileRouteStore in-memory index.
 * The first all()/put() scans disk once (corrupt files deleted); repeat
 * reads and writes maintain the index without re-walking/re-decoding the
 * whole routes/ tree. Mutations through this instance are always visible.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class FileRouteStore034Test {

    private fun tempStore(): Pair<FileRouteStore, File> {
        val dir = File(RuntimeEnvironment.getApplication().cacheDir, "routes-test-${System.nanoTime()}")
        dir.mkdirs()
        return FileRouteStore(dir, max = 10) to dir
    }

    private fun route(id: String, lastUsed: Long = 0L) = Route(
        id = id,
        template = "Open $id",
        slots = 0,
        packages = listOf("com.example"),
        appVersions = emptyMap(),
        steps = emptyList(),
        lastUsedMs = lastUsed,
    )

    @Test
    fun indexIsBuiltOnceAndMutationsStayVisible() {
        val (store, dir) = tempStore()
        try {
            assertEquals(0, store.count())
            store.put(route("r1"))
            store.put(route("r2"))
            assertEquals(2, store.count())
            assertEquals(setOf("r1", "r2"), store.all().map { it.id }.toSet())
            // Repeat reads hit the index (no rescan): corrupt a file behind
            // the store's back — the cached index still reports r1 until a
            // fresh instance scans (and then deletes the corrupt file).
            val corrupt = dir.walkTopDown().first { it.isFile && it.name == "r1.json" }
            corrupt.writeText("not json")
            assertEquals(2, store.count())

            store.update("r2") { it.copy(template = "Open r2 v2") }
            assertTrue(store.all().any { it.id == "r2" && it.template == "Open r2 v2" })

            store.remove("r1")
            assertEquals(1, store.count())
            assertEquals(listOf("r2"), store.all().map { it.id })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun freshInstanceScansDiskAndDeletesCorruptFiles() {
        val (store, dir) = tempStore()
        try {
            store.put(route("good"))
            val goodDir = File(dir, "com.example")
            File(goodDir, "bad.json").writeText("{broken")
            val fresh = FileRouteStore(dir, max = 10)
            assertEquals(listOf("good"), fresh.all().map { it.id })
            assertTrue("corrupt file must be deleted on scan", !File(goodDir, "bad.json").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun clearEmptiesIndexAndDisk() {
        val (store, dir) = tempStore()
        try {
            store.put(route("x"))
            store.clear()
            assertEquals(0, store.count())
            assertTrue(store.all().isEmpty())
            store.put(route("y"))
            assertEquals(listOf("y"), store.all().map { it.id })
        } finally {
            dir.deleteRecursively()
        }
    }
}
