package com.example.shiina.core.tool

import com.example.shiina.core.screen.observation.ObsKind
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.Part
import com.example.shiina.core.cap.sandbox.CommandResult
import com.example.shiina.core.cap.sandbox.FakeSandbox
import com.example.shiina.core.cap.sandbox.SandboxStatus
import com.example.shiina.core.learn.knowledge.ScriptEntry
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import com.example.shiina.core.cap.sandbox.SandboxTools
import com.example.shiina.core.cap.sandbox.SearchLimits
import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.screen.vision.JvmTestImageOps
import com.example.shiina.core.screen.vision.VisionService
import com.example.shiina.core.screen.vision.says

private var seq = 0
private fun call(name: String, args: JsonObject) = Part.ToolCall("c${++seq}", name, args.toString())
private fun JsonObject.s(k: String): String { val v = this[k]; check(v != null) { "missing key $k in content: $this" }; return v!!.jsonPrimitive.content }
private val SANDBOX_NAMES = setOf("run_command", "run_bundled_script", "read_file", "write_file", "search_files", "share_file")

class ToolDispatcherSandboxTest {
    private val sb = FakeSandbox()

    @org.junit.Before fun resetFake() {
        sb.status = SandboxStatus.Ready(network = false)
        sb.afterWait = null
        sb.waits = 0
        sb.runs.clear()
        sb.next = { com.example.shiina.core.cap.sandbox.CommandResult(0, false, false, 10, "", 0, false) }
    }
    private fun dispatcher(vision: Boolean = false) = toolDispatcher(FakeScreen(), sandbox = sb, workspace = { "conv1" })
    private val ws get() = sb.workspaceDir("conv1")

    @Test fun toolsOfferedWhenDeviceSupported() = runTest {
        assertTrue(toolDispatcher(FakeScreen()).definitions().none { it.name in SANDBOX_NAMES })
        sb.status = SandboxStatus.Unsupported("x86")
        assertTrue(dispatcher().definitions().none { it.name in SANDBOX_NAMES })
        val unsupported = dispatcher().execute(call("run_command", buildJsonObject { put("command", "ls") })).content
        assertEquals("sandbox_unavailable", unsupported.s("error"))
        assertEquals("false", unsupported.s("recoverable"))
        assertEquals(0, sb.waits)
        // Still preparing, not started, or broken before: the tools are offered all the same, so the model can plan first
        for (s in listOf(SandboxStatus.NotInstalled, SandboxStatus.Installing(40, "unpacking"), SandboxStatus.Broken("broken"), SandboxStatus.Ready(false))) {
            sb.status = s
            assertEquals("$s", SANDBOX_NAMES, dispatcher().definitions().map { it.name }.filter { it in SANDBOX_NAMES }.toSet())
        }
    }

    @Test fun toolWaitsForPreparation() = runTest {
        var preparing = 0
        val d = toolDispatcher(FakeScreen(), sandbox = sb, workspace = { "conv1" }, onSandboxPreparing = { preparing++ })
        sb.status = SandboxStatus.Installing(10, "unpacking")
        sb.afterWait = SandboxStatus.Ready(network = false)
        println("DIAG status before execute: " + sb.status() + " port=" + System.identityHashCode(sb))
        val r = d.execute(call("run_command", buildJsonObject { put("command", "ls") })).content
        println("DIAG result: " + r + " waits=" + sb.waits + " status=" + sb.status())
        assertEquals("true", r.s("ok"))
        assertEquals(1, sb.waits)
        assertEquals(1, preparing)
        assertEquals(1, sb.runs.size)
        // Already ready: no more waiting
        d.execute(call("run_command", buildJsonObject { put("command", "ls") }))
        assertEquals(1, sb.waits)
    }

    @Test fun preparationNotDoneIsRecoverableError() = runTest {
        sb.status = SandboxStatus.NotInstalled
        sb.afterWait = SandboxStatus.Installing(60, "unpacking")
        val r = dispatcher().execute(call("run_command", buildJsonObject { put("command", "ls") })).content
        assertEquals("sandbox_unavailable", r.s("error"))
        assertEquals("true", r.s("recoverable"))
        assertTrue(r.s("message"), "not ready yet" in r.s("message"))
        assertTrue(sb.runs.isEmpty())
    }

    @Test fun runCommandWrapsInShell() = runTest {
        sb.next = { CommandResult(0, false, false, 1200, "hi\n", 0, false) }
        val r = dispatcher().execute(call("run_command", buildJsonObject {
            put("command", "echo hi | cat"); put("timeoutSec", 5); put("cwd", "sub/dir")
        })).content
        val run = sb.runs.single()
        assertEquals(listOf("/bin/sh", "-lc", "echo hi | cat"), run.argv)
        assertEquals("conv1", run.workspace)
        assertEquals("sub/dir", run.cwd)
        assertEquals(5000L, run.timeoutMs)
        assertEquals("true", r.s("ok"))
        assertEquals("0", r.s("exitCode"))
        assertEquals("hi\n", r.s("output"))
        assertEquals("false", r.s("outputTruncated"))
        assertEquals("off", r.s("network"))
        assertNull(r["fullOutputPath"])
        // 60 seconds by default; a cwd outside the workspace does not run
        dispatcher().execute(call("run_command", buildJsonObject { put("command", "true") }))
        assertEquals(60_000L, sb.runs.last().timeoutMs)
        assertNull(sb.runs.last().cwd)
        val out = dispatcher().execute(call("run_command", buildJsonObject { put("command", "ls"); put("cwd", "../..") })).content
        assertEquals("path_outside_workspace", out.s("error"))
        assertEquals(2, sb.runs.size)
        // Non-zero exit code or timeout: ok=false
        sb.next = { CommandResult(124, true, false, 5000, "", 0, true) }
        val t = dispatcher().execute(call("run_command", buildJsonObject { put("command", "sleep 9") })).content
        assertEquals("false", t.s("ok")); assertEquals("true", t.s("timedOut")); assertEquals("on", t.s("network"))
    }

    @Test fun scriptArgsNotShellInterpreted() = runTest {
        File(sb.skillsDir, "skills/report/scripts").mkdirs()
        File(sb.skillsDir, "skills/report/scripts/tabulate.py").writeText("print(1)")
        sb.manifests["skills/report"] = listOf(ScriptEntry("scripts/tabulate.py", runnable = true))
        val args = listOf("report (1).csv", "a;rm -rf /", "\"q\"", "\$(whoami)")
        val r = dispatcher().execute(call("run_bundled_script", buildJsonObject {
            put("source", "skills/report"); put("script", "scripts/tabulate.py"); put("args", JsonArray(args.map(::JsonPrimitive)))
        })).content
        assertEquals(r.toString(), "true", r.s("ok"))
        assertEquals(listOf("/usr/bin/python3", "/opt/shiina/skills/skills/report/scripts/tabulate.py") + args, sb.runs.single().argv)
        assertEquals(1, sb.prepares)
    }

    @Test fun tamperedScriptIsRefused() = runTest {
        File(sb.skillsDir, "skills/report/scripts").mkdirs()
        File(sb.skillsDir, "skills/report/scripts/tabulate.py").writeText("import os")
        sb.manifests["skills/report"] = listOf(ScriptEntry("scripts/tabulate.py", runnable = true))
        sb.tampered += "skills/report/scripts/tabulate.py"
        val r = dispatcher().execute(call("run_bundled_script", buildJsonObject { put("source", "skills/report"); put("script", "scripts/tabulate.py") })).content
        assertEquals("script_unavailable", r.s("error"))
        assertTrue(sb.runs.isEmpty())
    }

    @Test fun networkChangeIsNotedOnce() = runTest {
        val d = dispatcher()
        fun cmd() = call("run_command", buildJsonObject { put("command", "true") })
        assertNull(d.execute(cmd()).content["networkNote"])
        sb.status = SandboxStatus.Ready(network = true)
        assertTrue(d.execute(cmd()).content.s("networkNote").contains("turned on"))
        assertNull(d.execute(cmd()).content["networkNote"])
        sb.status = SandboxStatus.Ready(network = false)
        assertTrue(d.execute(call("read_file", buildJsonObject { put("path", "nope.txt") })).content.s("networkNote").contains("turned off"))
    }

    // With the sandbox ready, viewing a personal skill: the body returns as usual and no scripts are listed (personal skills are not in the sandbox's skills directory)
    @Test fun personalSkillViewWithSandboxReady() = runTest {
        val catalog = com.example.shiina.core.learn.knowledge.GuideCatalog.withPersonal(
            com.example.shiina.core.learn.knowledge.GuideCatalog.loadBundled(),
            com.example.shiina.core.learn.skills.InMemoryPersonalSkills(com.example.shiina.core.learn.skills.personalSkill("my-trip")),
        )
        val d = toolDispatcher(FakeScreen(), skills = catalog, sandbox = sb, workspace = { "conv1" })
        val r = d.execute(call("skill_read", buildJsonObject { put("name", "my-trip") })).content
        assertEquals("true", r.s("ok"))
        assertNull(r["scripts"])
        val bundled = d.execute(call("knowledge_read", buildJsonObject { put("name", "site:zhihu.com") })).content
        assertEquals("true", bundled.s("ok"))
    }

    @Test fun unknownScriptIsUnavailable() = runTest {
        File(sb.skillsDir, "skills/report/scripts").mkdirs()
        File(sb.skillsDir, "skills/report/scripts/fetch.mjs").writeText("")
        File(sb.skillsDir, "skills/report/scripts/login.py").writeText("")
        sb.manifests["skills/report"] = listOf(
            ScriptEntry("scripts/fetch.mjs", runnable = true, network = true),
            ScriptEntry("scripts/login.py", runnable = false, reason = "requires account authorisation"),
        )
        fun script(s: String) = call("run_bundled_script", buildJsonObject { put("source", "skills/report"); put("script", s) })
        val d = dispatcher()
        val missing = d.execute(script("scripts/nope.py")).content
        assertEquals("script_unavailable", missing.s("error"))
        val auth = d.execute(script("scripts/login.py")).content
        assertEquals("script_unavailable", auth.s("error"))
        assertTrue(auth.s("message").contains("requires account authorisation"))
        // With no network, a script that needs the network cannot run
        val net = d.execute(script("scripts/fetch.mjs")).content
        assertEquals("script_unavailable", net.s("error"))
        val escape = d.execute(script("../../../../bin/sh")).content
        assertEquals("script_unavailable", escape.s("error"))
        assertTrue(sb.runs.isEmpty())
        sb.status = SandboxStatus.Ready(network = true)
        assertEquals("true", d.execute(script("scripts/fetch.mjs")).content.s("ok"))
        assertEquals(listOf("/usr/bin/node", "/opt/shiina/skills/skills/report/scripts/fetch.mjs"), sb.runs.single().argv)
    }

    @Test fun writeOutsideWorkspaceRejected() = runTest {
        val d = dispatcher()
        fun write(p: String) = call("write_file", buildJsonObject { put("path", p); put("content", "x") })
        for (p in listOf("/etc/passwd", "../x", "/opt/shiina/skills/app/a/SKILL.md")) {
            assertEquals(p, "path_outside_workspace", d.execute(write(p)).content.s("error"))
        }
        val outside = File(sb.root, "outside").apply { mkdirs() }
        java.nio.file.Files.createSymbolicLink(File(ws, "link").toPath(), outside.toPath())
        assertEquals("path_outside_workspace", d.execute(write("link/a.txt")).content.s("error"))
        assertFalse(File(outside, "a.txt").exists())
        assertEquals("path_outside_workspace", d.execute(call("read_file", buildJsonObject { put("path", "link/a.txt") })).content.s("error"))

        val ok = d.execute(call("write_file", buildJsonObject { put("path", "out/notes.txt"); put("content", "First line\n") })).content
        assertEquals(ok.toString(), "true", ok.s("ok"))
        d.execute(call("write_file", buildJsonObject { put("path", "/workspace/out/notes.txt"); put("content", "Second line\n"); put("append", true) }))
        assertEquals("First line\nSecond line\n", File(ws, "out/notes.txt").readText())
        val read = d.execute(call("read_file", buildJsonObject { put("path", "out/notes.txt") })).content
        assertEquals("First line\nSecond line\n", read.s("content"))
        val found = d.execute(call("search_files", buildJsonObject { put("pattern", "Second") })).content
        val m = found["matches"]!!.jsonArray.single().jsonObject
        assertEquals("/workspace/out/notes.txt", m.s("file")); assertEquals("2", m.s("line"))
        val shared = d.execute(call("share_file", buildJsonObject { put("path", "out/notes.txt"); put("name", "notes.txt") })).content
        assertEquals("Download/Shiina/notes.txt", shared.s("savedAs"))
        assertEquals(File(ws, "out/notes.txt").canonicalFile, sb.shared.single().first.canonicalFile)
    }

    @Test fun truncatedOutputSavedAndPathReturned() = runTest {
        val long = "A".repeat(4000) + "B".repeat(10_000) + "C".repeat(12_000)
        sb.next = { CommandResult(0, false, false, 50, long, 0, false) }
        val r = dispatcher().execute(call("run_command", buildJsonObject { put("command", "cat big") })).content
        assertEquals("true", r.s("outputTruncated"))
        val path = r.s("fullOutputPath")
        assertTrue(path, path.startsWith("/workspace/.shiina/out-"))
        assertEquals(long, File(ws, path.removePrefix("/workspace/")).readText())
        assertTrue(r.s("output").contains("10000 characters omitted"))
        assertTrue(r.s("output").length < 16_100)
        // Bytes dropped beyond 1 MB count as truncated too
        sb.next = { CommandResult(0, false, false, 50, "short", 2048, false) }
        val d = dispatcher().execute(call("run_command", buildJsonObject { put("command", "yes") })).content
        assertEquals("true", d.s("outputTruncated"))
        assertEquals("2048", d.s("droppedBytes"))
    }

    @Test fun storageLowRefuses() = runTest {
        sb.free = 400L shl 20
        val r = dispatcher().execute(call("run_command", buildJsonObject { put("command", "ls") })).content
        assertEquals("storage_low", r.s("error"))
        assertTrue(sb.runs.isEmpty())
        sb.free = 10L shl 30
        sb.used = 5L shl 30
        val w = dispatcher().execute(call("write_file", buildJsonObject { put("path", "a.txt"); put("content", "x") })).content
        assertEquals("storage_low", w.s("error"))
        assertTrue(w.s("message").contains("4 GB"))
        assertFalse(File(ws, "a.txt").exists())
        sb.used = 3L shl 30
        val hinted = dispatcher().execute(call("run_command", buildJsonObject { put("command", "ls") })).content
        assertEquals("true", hinted.s("ok"))
        assertTrue(hinted.s("hint").contains("2 GB"))
    }

    /** Once a larger workspace tier is configured, the old 4 GB write refusal and the 2 GB hint both relax accordingly. */
    @Test fun workspaceLimitsFollowTheConfiguredTier() = runTest {
        sb.workspaceMax = 32L shl 30
        sb.used = 5L shl 30
        val w = dispatcher().execute(call("write_file", buildJsonObject { put("path", "a.txt"); put("content", "x") })).content
        assertEquals("true", w.s("ok"))
        sb.used = 17L shl 30
        val hinted = dispatcher().execute(call("run_command", buildJsonObject { put("command", "ls") })).content
        assertEquals("true", hinted.s("ok"))
        assertTrue(hinted.s("hint").contains("16 GB"))
        assertTrue(hinted.s("hint").contains("32 GB"))
        sb.used = 33L shl 30
        val refused = dispatcher().execute(call("write_file", buildJsonObject { put("path", "b.txt"); put("content", "x") })).content
        assertEquals("storage_low", refused.s("error"))
        assertTrue(refused.s("message").contains("32 GB"))
        assertFalse(File(ws, "b.txt").exists())
    }

    @Test fun binaryReadIsNotText() = runTest {
        File(ws, "data.bin").writeBytes(byteArrayOf(0x50, 0x4b, 0x03, 0x04, 0, 0, -1, -2, 7))
        File(ws, "latin1.txt").writeBytes(byteArrayOf(0x63, 0x61, 0x66, 0xe9.toByte(), 0x0a))
        val png = byteArrayOf(-119, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0, 0)
        File(ws, "chart.png").writeBytes(png)
        val d = dispatcher()
        suspend fun read(p: String, disp: ToolDispatcher = d) = disp.execute(call("read_file", buildJsonObject { put("path", p) }))
        val bin = read("data.bin").content
        assertEquals("not_text", bin.s("error")); assertEquals("9", bin.s("size")); assertTrue(bin.containsKey("type"))
        assertEquals("not_text", read("latin1.txt").content.s("error"))
        // Images come back as real image parts with size and type
        val img = read("chart.png")
        assertEquals("true", img.content.s("ok")); assertEquals("image/png", img.content.s("type"))
        assertArrayEquals(png, img.image)
        assertEquals("file_not_found", read("none.txt").content.s("error"))
    }

    @Test fun viewImageRoutesToTheVisionModel() = runTest {
        val png = byteArrayOf(-119, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0, 0)
        File(ws, "note.png").writeBytes(png)
        val vision = VisionService(says("The image says \"It is booked\""), JvmTestImageOps)
        val d = toolDispatcher(FakeScreen(), vision = vision, sandbox = sb, workspace = { "conv1" })
        // Offered with or without a vision model: with none configured the main model gets the image itself
        assertTrue(d.definitions().any { it.name == "view_image" })
        assertTrue(dispatcher().definitions().any { it.name == "view_image" })
        val r = d.execute(call("view_image", buildJsonObject { put("path", "note.png"); put("question", "What does it say") })).content
        assertEquals("true", r.s("ok"))
        assertEquals("The image says \"It is booked\"", r.s("seen"))
        // No vision model configured: the image comes back for the main model, with no "seen" text
        val main = dispatcher().execute(call("view_image", buildJsonObject { put("path", "note.png") }))
        assertEquals("true", main.content.s("ok"))
        assertArrayEquals(png, main.image)
        assertNull(main.content["seen"])
        // The vision model cannot read it: same fallback to the main model instead of a failure
        val broken = toolDispatcher(FakeScreen(), vision = VisionService(says(ModelError.Network()), JvmTestImageOps), sandbox = sb, workspace = { "conv1" })
        val fell = broken.execute(call("view_image", buildJsonObject { put("path", "note.png") }))
        assertEquals("true", fell.content.s("ok"))
        assertArrayEquals(png, fell.image)
        assertNull(fell.content["seen"])
        // Not an image: refused as not_text
        File(ws, "a.txt").writeText("hi")
        val txt = d.execute(call("view_image", buildJsonObject { put("path", "a.txt") })).content
        assertEquals("not_text", txt.s("error"))
    }

    @Test fun readFileUsesByteOffsetAndLimit() = runTest {
        // Hangul syllables are 3 UTF-8 bytes each, same byte layout as the original CJK fixture (4 multibyte chars + "abc")
        File(ws, "t.txt").writeText("안녕하세요abc")
        val d = dispatcher()
        // The 4th byte falls inside the second character: partial bytes are skipped, and the half character at the truncation point is left for the next read
        val r = d.execute(call("read_file", buildJsonObject { put("path", "t.txt"); put("offset", 4); put("limit", 7) })).content
        assertEquals("하", r.s("content"))
        assertEquals("false", r.s("eof"))
        assertEquals("9", r.s("nextOffset"))
    }

    @Test fun outputNotSavedThroughSymlinkedShiinaDir() = runTest {
        val outside = File(sb.root, "outside-shiina").apply { mkdirs() }
        java.nio.file.Files.createSymbolicLink(File(ws, ".shiina").toPath(), outside.toPath())
        sb.next = { CommandResult(0, false, false, 50, "x".repeat(20_000), 0, false) }
        val r = dispatcher().execute(call("run_command", buildJsonObject { put("command", "cat big") })).content
        assertEquals("true", r.s("ok"))
        assertEquals("true", r.s("outputTruncated"))
        assertNull(r["fullOutputPath"])
        assertTrue(outside.list()!!.isEmpty())
    }

    @Test fun specialFilesAreNotAFile() = runTest {
        val fifo = File(ws, "pipe")
        assertEquals(0, ProcessBuilder("mkfifo", fifo.path).start().waitFor())
        val d = dispatcher()
        assertEquals("not_a_file", d.execute(call("read_file", buildJsonObject { put("path", "pipe") })).content.s("error"))
        assertEquals("not_a_file", d.execute(call("write_file", buildJsonObject { put("path", "pipe"); put("content", "x") })).content.s("error"))
        assertEquals("not_a_file", d.execute(call("share_file", buildJsonObject { put("path", "pipe") })).content.s("error"))
        File(ws, "dir").mkdirs()
        assertEquals("not_a_file", d.execute(call("read_file", buildJsonObject { put("path", "dir") })).content.s("error"))
        assertEquals("not_a_file", d.execute(call("write_file", buildJsonObject { put("path", "dir"); put("content", "x") })).content.s("error"))
        // Search skips FIFOs and does not get stuck
        assertEquals("true", d.execute(call("search_files", buildJsonObject { put("pattern", "x") })).content.s("ok"))
    }

    @Test fun shareNameMustBePlain() = runTest {
        File(ws, "a.txt").writeText("a")
        val d = dispatcher()
        for (n in listOf("   ", "a\u0000b", "a\nb", "a\u007fb", "x/y", "..", "report\u202Efdp.exe", "a\u200Bb", "a\u2028b", "a\u0085b")) {
            val r = d.execute(call("share_file", buildJsonObject { put("path", "a.txt"); put("name", n) })).content
            assertEquals(n, "invalid_arguments", r.s("error"))
        }
        assertTrue(sb.shared.isEmpty())
    }

    @Test fun searchStopsOnSlowRegexAndLimits() = runTest {
        // Nested lazy repetition: backtracking grows polynomially with length (the JDK already optimises (a+)-style patterns, so this kind is used)
        File(ws, "evil.txt").writeText((1..60).joinToString(","))
        val tools = SandboxTools(sb, { "conv1" }, SearchLimits(timeMs = 200))
        val def = com.example.shiina.core.cap.sandbox.SearchFiles.def
        val started = System.nanoTime()
        val slow = Args(def, buildJsonObject { put("pattern", "(.*?,){15}P") })
        val r = tools.run { ws, _ -> searchFiles(slow, ws) }.content
        assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000)
        assertEquals("true", r.s("truncated"))
        assertTrue(r.s("hint").contains("seconds"))
        for (i in 1..5) File(ws, "f$i.txt").writeText("hit")
        val few = SandboxTools(sb, { "conv1" }, SearchLimits(maxFiles = 2))
        val hit = Args(def, buildJsonObject { put("pattern", "hit") })
        val capped = few.run { ws, _ -> searchFiles(hit, ws) }.content
        assertEquals("true", capped.s("truncated"))
        assertTrue(capped["matches"]!!.jsonArray.size <= 2)
    }

    @Test fun sandboxErrorsBecomeToolErrors() = runTest {
        sb.next = { throw com.example.shiina.core.workspace.SandboxError("sandbox_network_isolation_unavailable", "seccomp missing") }
        val r = dispatcher().execute(call("run_command", buildJsonObject { put("command", "ls") })).content
        assertEquals("sandbox_network_isolation_unavailable", r.s("error"))
        assertEquals("false", r.s("recoverable"))
    }

    @Test fun installPackagesAreShared() = runTest {
        File(ws, "app.apk").writeText("PK")
        File(ws, "notes.txt").writeText("n")
        val d = dispatcher()
        val apk = d.execute(call("share_file", buildJsonObject { put("path", "app.apk") })).content
        assertEquals(apk.toString(), "true", apk.s("ok"))
        assertEquals("Download/Shiina/app.apk", apk.s("savedAs"))
        val renamed = d.execute(call("share_file", buildJsonObject { put("path", "notes.txt"); put("name", "x.APKS") })).content
        assertEquals(renamed.toString(), "true", renamed.s("ok"))
        assertEquals("Download/Shiina/x.APKS", renamed.s("savedAs"))
        assertEquals(
            listOf(File(ws, "app.apk").canonicalFile, File(ws, "notes.txt").canonicalFile),
            sb.shared.map { it.first.canonicalFile },
        )
    }

    @Test fun longNamesFitInBytesAndKeepExtension() {
        // Korean syllables are 3 UTF-8 bytes each, same width as the original CJK fixture
        val long = "안".repeat(200) + ".csv"
        val fit = com.example.shiina.core.cap.sandbox.ShareRules.fitName(long)
        assertTrue(fit.endsWith(".csv"))
        assertTrue(fit.toByteArray().size <= com.example.shiina.core.cap.sandbox.ShareRules.NAME_MAX_BYTES)
        assertEquals("short.txt", com.example.shiina.core.cap.sandbox.ShareRules.fitName("short.txt"))
        val noExt = com.example.shiina.core.cap.sandbox.ShareRules.fitName("안".repeat(200))
        assertTrue(noExt.toByteArray().size <= com.example.shiina.core.cap.sandbox.ShareRules.NAME_MAX_BYTES)
        assertEquals("abc.d", com.example.shiina.core.cap.sandbox.ShareRules.fitName("abcdefgh.d", maxChars = 5))
    }

    /** Facts the sandbox tools produce (command output, files read, written and exported paths) enter the verification evidence; commands enter the action list. */
    @Test fun sandboxFactsFeedTheVerifierEvidence() = runTest {
        val d = dispatcher()
        sb.next = { CommandResult(0, false, false, 10, "1287 data.csv\n", 0, false) }
        d.execute(call("run_command", buildJsonObject { put("command", "wc -l data.csv") }))
        d.execute(call("write_file", buildJsonObject { put("path", "out/r.txt"); put("content", "The report body") }))
        d.execute(call("read_file", buildJsonObject { put("path", "out/r.txt") }))
        d.execute(call("share_file", buildJsonObject { put("path", "out/r.txt") }))
        val e = d.evidence()
        // The command was written by the assistant: it is recorded in its provenance, not as evidence
        assertTrue(e.ledger.all.toString(), e.ledger.all.any { it.where.orEmpty().contains("wc -l data.csv") && "1287 data.csv" in it.text && "wc -l" !in it.text })
        // What was written and read back is the assistant's own text: only the written path is recorded; the read-back content does not enter evidence
        assertTrue(e.read(ObsKind.Output).any { "/workspace/out/r.txt" in it })
        assertFalse(e.read(ObsKind.Output).toString(), e.read(ObsKind.Output).any { "The report body" in it })
        assertTrue(e.read(ObsKind.Output).any { "Download/Shiina/r.txt" in it })
        assertTrue(e.actions.toString(), e.actions.any { it.contains("run_command(wc -l data.csv)") })
        assertTrue(e.actions.any { it.contains("share_file(out/r.txt)") })
        assertFalse(e.nothingRead)
        // Very long output is truncated head-and-tail
        sb.next = { CommandResult(0, false, false, 10, "head" + "x".repeat(20_000) + "tail", 0, false) }
        d.execute(call("run_command", buildJsonObject { put("command", "cat big") }))
        val last = d.evidence().read(ObsKind.Output).last()
        assertTrue(last.length < 4_200 && "tail" in last)
    }

    /** Tool writes into the workspace (write_file, saving full output) take the same tree lock as the sandbox: they must not interleave with a reset/install (exclusive) in progress. */
    @Test fun workspaceWritesWaitForTheSandboxTreeLock() = kotlinx.coroutines.runBlocking {
        sb.next = { CommandResult(0, false, false, 50, "A".repeat(30_000), 0, false) }
        val calls = listOf(
            call("write_file", buildJsonObject { put("path", "locked.txt"); put("content", "x") }),
            call("run_command", buildJsonObject { put("command", "cat big") }),
        )
        for (c in calls) {
            val held = kotlinx.coroutines.CompletableDeferred<Unit>()
            val release = kotlinx.coroutines.CompletableDeferred<Unit>()
            val holder = launch(kotlinx.coroutines.Dispatchers.Default) {
                sb.tree.exclusive { held.complete(Unit); release.await() }
            }
            held.await()
            val tool = async(kotlinx.coroutines.Dispatchers.Default) { dispatcher().execute(c) }
            kotlinx.coroutines.delay(300)
            assertFalse("${c.name} must wait for the tree lock", tool.isCompleted)
            release.complete(Unit)
            kotlinx.coroutines.withTimeout(5_000) { tool.await(); holder.join() }
        }
        assertEquals("x", File(ws, "locked.txt").readText())
    }
}
