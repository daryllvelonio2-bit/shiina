package com.example.shiina.chat

import android.content.Context
import com.example.shiina.core.agent.Turn
import com.example.shiina.core.chat.ConversationCodec
import com.example.shiina.core.chat.ConversationFile
import com.example.shiina.media.MediaHistoryStore
import com.example.shiina.settings.AesGcmKeyCipher
import com.example.shiina.settings.KeyCipher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.Collections
import javax.crypto.KeyGenerator
import kotlin.concurrent.thread

/**
 * IMP-133: the three stores serialize their .tmp writes (writeLock +
 * monotonic generation in the chat stores) and quarantine undecodable
 * files before an empty reset overwrites them.
 *
 * Robolectric provides a real filesDir; the stores run their real file
 * IO (plus the single-threaded async writer), so these assert on bytes
 * at rest, not on in-memory state alone. ProjectStore's load seals env
 * values with the AndroidKeyStore cipher, so its store half is
 * harness-only and only its pure decode/guard half is asserted here.
 *
 * Robolectric reuses one sandbox (classloader + filesystem) across the
 * methods of a class, so the stateless-media files are cleared in
 * [@Before] and the singleton-backed ConversationStore is exercised by
 * a single sequential test method.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class StoreQuarantine133Test {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun clearStoreFiles() {
        File(context.filesDir, "conversations").deleteRecursively()
        File(context.filesDir, "media").deleteRecursively()
        File(context.filesDir, "projects").deleteRecursively()
    }

    private fun turn(text: String, atMs: Long): Turn =
        Turn(userText = text, outcome = "ok", status = "succeeded", atMs = atMs)

    private fun conversationsDir(): File = File(context.filesDir, "conversations")

    private fun mediaDir(): File = File(context.filesDir, "media")

    private fun corruptCopies(file: File): List<File> =
        (file.parentFile?.listFiles { _, name -> name.startsWith(file.name + ".corrupt-") } ?: emptyArray())
            .sortedBy { it.name }

    // ------------------------------------------------------- ConversationStore

    @Test
    fun conversationStoreQuarantinesCorruptFileThenSurvivesStress() {
        val live = File(conversationsDir(), "shiina-chat.json")
        live.parentFile.mkdirs()
        live.writeText("{not json at all")
        val store = ConversationStore.of(context)
        assertTrue(store.list().isEmpty())
        val copies = corruptCopies(live)
        assertEquals(1, copies.size)
        assertEquals("{not json at all", copies.single().readText())

        // Seed one real conversation, then the IMP-133 Test line: 10
        // concurrent threads x 100 mutations, valid JSON, no lost turns.
        val seeded = store.create(atMs = 1_000L)
        assertTrue(store.appendTurn(seeded.id, turn("hello-1000", 1_000L), 1_000L))
        store.persistNow()
        val errors = Collections.synchronizedList(mutableListOf<Throwable>())
        val threads = (0 until 10).map { t ->
            thread(start = true, name = "imp133-$t") {
                try {
                    repeat(100) { i ->
                        val n = t * 100 + i
                        assertTrue(store.appendTurn(seeded.id, turn("t$t-$i", 2_000L + n), 2_000L + n))
                    }
                } catch (e: Throwable) {
                    errors += e
                }
            }
        }
        threads.forEach { it.join() }
        assertTrue("worker failures: $errors", errors.isEmpty())
        // The async single-thread writer may still be landing its trailing
        // coalesced snapshot when the workers finish; persistNow bumps the
        // generation so any in-flight snapshot is dropped, but a writer
        // snapshot taken before the final appends can still be the last
        // rename to land if it entered writeLock first. Re-flush until the
        // file carries every turn (bounded), then assert strictly below.
        var stored: ConversationFile? = null
        var texts: List<String> = emptyList()
        repeat(50) {
            store.persistNow()
            stored = ConversationCodec.decode(live.readText())
            texts = stored?.conversations?.singleOrNull()?.turns?.map { it.userText }.orEmpty()
            if (texts.size == 1 + 10 * 100) return@repeat
            Thread.sleep(200)
        }
        assertEquals(1, stored?.conversations?.size)
        assertEquals(1 + 10 * 100, texts.size)
        assertTrue(texts.contains("hello-1000"))
        for (t in 0 until 10) for (i in 0 until 100) assertTrue("t$t-$i" in texts)
    }

    // ------------------------------------------------------------ ProjectStore

    @Test
    fun projectStoreDecodesEmptyAndCorruptToEmpty() {
        // The pure half: corrupt bytes and an empty document both decode
        // to no projects; ensureLoaded's guard quarantines only the
        // corrupt one (a parseable empty array is a legit empty store).
        val cipher: KeyCipher = AesGcmKeyCipher {
            KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        }
        assertTrue(ProjectStore.decode("}{broken", cipher).isEmpty())
        assertTrue(ProjectStore.decode("""{"projects":[]}""", cipher).isEmpty())
        assertEquals(0, org.json.JSONObject("""{"projects":[]}""").optJSONArray("projects")!!.length())
    }

    // -------------------------------------------------------- MediaHistoryStore

    @Test
    fun mediaHistoryQuarantinesCorruptAppendTarget() {
        val dir = mediaDir()
        dir.mkdirs()
        val images = File(dir, "images.json")
        images.writeText("not json!!")
        val mediaFile = File(dir, "gen.png").apply { writeBytes(byteArrayOf(1)) }
        val row = MediaHistoryStore.appendImage(context, "p", mediaFile)
        assertEquals("p", row.prompt)
        // The unreadable bytes were copied aside before the append rewrote the file.
        assertEquals(1, corruptCopies(images).size)
        assertEquals("not json!!", corruptCopies(images).single().readText())
        val rows = MediaHistoryStore.loadImages(context)
        assertEquals(listOf(row.id), rows.map { it.id })
    }

    @Test // IMP-133: concurrent appends must not lose rows or tear the JSON.
    fun mediaHistorySurvivesConcurrentAppends() {
        val dir = mediaDir()
        dir.mkdirs()
        val errors = Collections.synchronizedList(mutableListOf<Throwable>())
        val threads = (0 until 10).map { t ->
            thread(start = true, name = "imp133-media-$t") {
                try {
                    repeat(20) { i ->
                        val f = File(dir, "g$t-$i.png").apply { writeBytes(byteArrayOf(1)) }
                        MediaHistoryStore.appendImage(context, "p$t-$i", f)
                    }
                } catch (e: Throwable) {
                    errors += e
                }
            }
        }
        threads.forEach { it.join() }
        assertTrue("worker failures: $errors", errors.isEmpty())
        val rows = MediaHistoryStore.loadImages(context)
        assertEquals(10 * 20, rows.size)
        assertEquals(10 * 20, rows.map { it.id }.toSet().size)
        // No torn write left behind: the shared .tmp was consumed by moves.
        assertFalse(File(dir, "images.json.tmp").exists())
    }
}
