package com.example.shiina.core.learn.skills

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * IMP-034: SkillFetch streaming + unpack bounds (no network beyond MockWebServer).
 * - Network archives stream to a temp file (downloadToTemp) then unpackFile off disk;
 *   the compressed body never becomes one heap ByteArray.
 * - Entries over MAX_ENTRY are skipped without buffering; total/entry caps hold.
 * - fromBytes/unpack keep working for callers already holding bytes (SAF/share).
 */
class SkillFetch034Test {

    private fun zipBytes(entries: Map<String, ByteArray>): ByteArray {
        val buf = ByteArrayOutputStream()
        ZipOutputStream(buf).use { z ->
            entries.forEach { (name, data) ->
                z.putNextEntry(ZipEntry(name))
                z.write(data)
                z.closeEntry()
            }
        }
        return buf.toByteArray()
    }

    private fun skillMd(name: String, body: String = "## Entry\nOpen it\n## Steps\n1. Go") =
        "---\nname: $name\ndescription: Does $name\n---\n$body\n".toByteArray(Charsets.UTF_8)

    @Test
    fun unpackSkipsOversizedEntriesButKeepsSkills() {
        // One small skill + one entry far over the per-entry cap (declared size
        // path) + junk dirs that must be filtered. The oversized entry carries
        // > MAX_ENTRY bytes so the streaming sentinel/skip path is exercised.
        val big = ByteArray((SkillFetch.MAX_ENTRY + 1024).toInt()) { 'x'.code.toByte() }
        val zip = zipBytes(
            mapOf(
                "repo-main/demo/SKILL.md" to skillMd("demo"),
                "repo-main/demo/big.bin" to big,
                "repo-main/demo/node_modules/junk/SKILL.md" to skillMd("junk"),
            )
        )
        val tree = SkillFetch.unpack(zip)
        assertNotNull(tree)
        tree!!
        assertTrue("skill missing: ${tree.keys}", tree.keys.any { it.endsWith("demo/SKILL.md") })
        assertTrue(
            "oversized entry was buffered: ${tree.keys}",
            tree.keys.none { it.endsWith("big.bin") },
        )
        assertTrue(
            "node_modules entry leaked: ${tree.keys}",
            tree.keys.none { it.contains("node_modules") },
        )
    }

    @Test
    fun unpackFileMatchesUnpackForSmallArchives() {
        val zip = zipBytes(mapOf("a/SKILL.md" to skillMd("a"), "a/readme.txt" to "hi".toByteArray()))
        val tmp = File.createTempFile("skillfetch-test-", ".zip")
        try {
            tmp.writeBytes(zip)
            val fromFile = SkillFetch.unpackFile(tmp)
            val fromBytes = SkillFetch.unpack(zip)
            assertNotNull(fromFile)
            assertEquals(fromBytes?.keys, fromFile?.keys)
            assertTrue(fromFile!!.getValue("a/SKILL.md").isNotEmpty())
            // Non-archive bytes are not an archive on either path.
            val plain = File.createTempFile("skillfetch-plain-", ".md")
            try {
                plain.writeBytes("# just markdown".toByteArray())
                assertNull(SkillFetch.unpackFile(plain))
            } finally {
                plain.delete()
            }
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun fetchStreamsZipFromServerWithoutBufferingWholeBodyAsBytes() {
        val zip = zipBytes(
            mapOf(
                "repo-main/only/SKILL.md" to skillMd("only"),
                "repo-main/only/data.txt" to "payload".toByteArray(),
            )
        )
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(zip)))
            server.start()
            val fetch = SkillFetch(OkHttpClient())
            val result = fetch.fetch("${server.url("/only.zip")}", 42L)
            assertEquals(SkillOrigin.KIND_URL, result.origin.kind)
            assertTrue(
                "tree keys: ${result.tree.keys}",
                result.tree.keys.any { it.endsWith("only/SKILL.md") },
            )
            val discovered = SkillDiscovery.discover(result.tree, result.focus)
            assertTrue("discovered: $discovered", discovered.any { it.name == "only" })
            // Temp files from downloadToTemp must be gone after fetch returns.
            val leftovers = File(System.getProperty("java.io.tmpdir"))
                .listFiles { f -> f.name.startsWith("shiina-skillfetch-") }
                .orEmpty()
            assertTrue("temp files leaked: ${leftovers.toList()}", leftovers.isEmpty())
        }
    }

    @Test
    fun fetchRejectsBodyOverDownloadCap() {
        // Raw socket server: headers claim a body just over the download cap,
        // then a few bytes and close. downloadToTemp must reject on the
        // declared Content-Length before unpacking/buffering anything big.
        // (MockWebServer would recompute Content-Length from its body.)
        val tooBig = SkillFetch.MAX_DOWNLOAD + 1
        java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { listener ->
            val port = listener.localPort
            val thread = Thread {
                runCatching {
                    listener.accept().use { sock ->
                        val reader = sock.getInputStream().bufferedReader()
                        // Consume the request head (until the blank line).
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        sock.getOutputStream().write(
                            ("HTTP/1.1 200 OK\r\nContent-Type: application/zip\r\n" +
                                "Content-Length: $tooBig\r\nConnection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1),
                        )
                        sock.getOutputStream().write(ByteArray(16))
                        sock.getOutputStream().flush()
                    }
                }
            }.apply { isDaemon = true; start() }
            val fetch = SkillFetch(OkHttpClient())
            val error = runCatching { fetch.fetch("http://127.0.0.1:$port/big.zip", 1L) }.exceptionOrNull()
            thread.join(5_000)
            assertNotNull("expected failure for over-cap body", error)
            assertTrue(
                "unexpected error: $error",
                error!!.message?.contains("too large") == true,
            )
        }
    }

    @Test
    fun fromBytesStillHandlesInMemorySkillFiles() {
        val fetch = SkillFetch(OkHttpClient())
        val zip = zipBytes(mapOf("s/SKILL.md" to skillMd("s")))
        val fetched = fetch.fromBytes("s.zip", zip, 7L, SkillOrigin.KIND_FILE)
        assertTrue(fetched.tree.keys.any { it.endsWith("SKILL.md") })
        val text = fetch.fromText("# hello", 8L)
        assertEquals(mapOf(ImportCandidate.SKILL_FILE to "# hello".toByteArray(Charsets.UTF_8).toList()).keys, text.tree.keys)
    }
}
