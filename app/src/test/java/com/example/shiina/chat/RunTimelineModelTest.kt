package com.example.shiina.chat

import com.example.shiina.core.agent.FailKind
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.learn.replay.Anchors
import com.example.shiina.core.learn.replay.Selector
import com.example.shiina.core.run.record.RunEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for [buildTimeline] and its label helpers, with synthetic
 * [RunEvent]s. No Android needed: the model is pure.
 */
class RunTimelineModelTest {

    @Test
    fun runningWithOneStepAndTokens() {
        val events = listOf(
            RunEvent.TaskStarted(atMs = 1_000, goal = "Book a table", model = "model-x"),
            RunEvent.Criteria(
                atMs = 1_100,
                criteria = listOf("Table booked"),
                ambiguities = emptyList(),
            ),
            RunEvent.ModelReply(
                atMs = 2_000,
                step = 1,
                text = "Opening the app",
                tool = "tap",
                argsJson = """{"ref":"@e40"}""",
                inputTokens = 12_000,
                outputTokens = 300,
                cachedTokens = 0,
                latencyMs = 1_200,
            ),
            RunEvent.ActionTarget(
                atMs = 2_100,
                step = 1,
                tool = "tap",
                argsJson = """{"ref":"@e40"}""",
                target = Selector(
                    role = "button",
                    name = "Book",
                    resourceId = null,
                    bounds = listOf(0, 0, 10, 10),
                    ordinal = 0,
                ),
                before = Anchors(packageName = "com.example", texts = emptyList()),
                after = Anchors(packageName = "com.example", texts = emptyList()),
                effective = true,
            ),
            RunEvent.ToolResult(
                atMs = 2_600,
                step = 1,
                tool = "tap",
                resultJson = """{"ok":true}""",
                changed = true,
                screenshotId = null,
                durationMs = 800,
            ),
            RunEvent.Activity(
                atMs = 2_700,
                step = 1,
                kind = "act",
                label = "tap",
                target = "Book button",
                effect = "changed",
            ),
        )

        val (header, steps) = buildTimeline(
            events,
            TaskState.Running(step = 1, note = "Opening the app"),
            4_200,
        )

        assertTrue(header.running)
        assertEquals("Running", header.statusLabel)
        assertEquals(TimelineOutcomeTone.Neutral, header.outcomeTone)
        assertEquals("Book a table", header.goal)
        assertEquals(listOf("Table booked"), header.criteria)
        assertNull(header.confirmedIds)
        assertEquals("3.2 s", header.durationLabel)
        assertEquals(12_300L, header.tokensUsed)
        assertEquals("12.3K", tokensLabel(header.tokensUsed))
        assertEquals(1, header.modelCalls)
        assertTrue(header.usedMemory.isEmpty())
        assertNull(header.verdict)

        assertEquals(1, steps.size)
        val step = steps.single()
        assertEquals(1, step.step)
        assertEquals("tap · Book", step.title)
        assertEquals("Worked", step.resultLabel)
        assertFalse(step.failed)
        assertEquals("about 2.0 s · model 1.2 s · action 800 ms", step.timingLabel)
        assertEquals("Opening the app", step.said)
        assertEquals(listOf("tap · Book button · Worked"), step.activities)
    }

    @Test
    fun succeededWithCriteria() {
        val events = listOf(
            RunEvent.TaskStarted(atMs = 10_000, goal = "Find my invoice", model = "model-x"),
            RunEvent.Criteria(
                atMs = 10_100,
                criteria = listOf("Invoice found", "Amount noted"),
                ambiguities = emptyList(),
                confirmedIds = setOf(1, 2),
            ),
            RunEvent.ModelReply(
                atMs = 11_000,
                step = 1,
                text = "Searching",
                tool = "search",
                argsJson = """{"query":"invoice"}""",
                inputTokens = 1_000,
                outputTokens = 100,
                cachedTokens = 0,
                latencyMs = 500,
            ),
            RunEvent.ToolResult(
                atMs = 11_400,
                step = 1,
                tool = "search",
                resultJson = """{"ok":true}""",
                changed = false,
                screenshotId = null,
                durationMs = 400,
            ),
            RunEvent.ModelReply(
                atMs = 12_000,
                step = 2,
                text = "Found it",
                tool = null,
                argsJson = null,
                inputTokens = 2_000,
                outputTokens = 50,
                cachedTokens = 0,
                latencyMs = 600,
            ),
            RunEvent.Verifier(atMs = 12_100, verdict = "pass", detailJson = "{}"),
            RunEvent.MemoryUsed(atMs = 12_200, ids = listOf("mem-1", "mem-2")),
            RunEvent.TaskEnded(atMs = 75_000, outcome = "succeeded", answerOrReason = "Found it"),
            RunEvent.OutcomeJudged(atMs = 75_100, outcome = "done"),
        )

        // nowMs far in the future must be ignored once the run has ended.
        val (header, steps) = buildTimeline(
            events,
            TaskState.Succeeded(answer = "Found it"),
            10_000 + 999_999,
        )

        assertFalse(header.running)
        assertEquals("Done", header.statusLabel)
        assertEquals(TimelineOutcomeTone.Ok, header.outcomeTone)
        assertEquals("Find my invoice", header.goal)
        assertEquals(listOf("Invoice found", "Amount noted"), header.criteria)
        assertEquals(setOf(1, 2), header.confirmedIds)
        assertEquals("1 min 5 s", header.durationLabel)
        assertEquals(3_150L, header.tokensUsed)
        assertEquals("3150", tokensLabel(header.tokensUsed))
        assertEquals(2, header.modelCalls)
        assertEquals(listOf("mem-1", "mem-2"), header.usedMemory)
        assertEquals("Check passed", header.verdict)

        assertEquals(2, steps.size)
        val first = steps[0]
        assertEquals("search · invoice", first.title)
        assertEquals("No change", first.resultLabel)
        assertFalse(first.failed)
        assertEquals("about 900 ms · model 500 ms · action 400 ms", first.timingLabel)

        val second = steps[1]
        assertEquals("Found it", second.title)
        // The final text-only step has no tool result; on a succeeded run it carries the outcome label.
        assertEquals("Done", second.resultLabel)
        assertEquals("model 600 ms", second.timingLabel)
        assertEquals("Found it", second.said)
    }

    @Test
    fun failedStepCarriesErrorLabel() {
        val events = listOf(
            RunEvent.TaskStarted(atMs = 5_000, goal = "Tap save", model = "model-x"),
            RunEvent.ModelReply(
                atMs = 5_300,
                step = 1,
                text = "Tapping",
                tool = "tap",
                argsJson = """{"ref":"@e9"}""",
                inputTokens = 10,
                outputTokens = 10,
                cachedTokens = 0,
                latencyMs = 300,
            ),
            RunEvent.ToolResult(
                atMs = 5_400,
                step = 1,
                tool = "tap",
                resultJson = """{"ok":false,"error":"ref_expired"}""",
                changed = null,
                screenshotId = null,
                durationMs = 100,
            ),
            RunEvent.Activity(
                atMs = 5_500,
                step = 1,
                kind = "act",
                label = "tap",
                target = "Save",
                effect = "ref_expired",
                failed = true,
            ),
            RunEvent.TaskEnded(atMs = 5_600, outcome = "failed", answerOrReason = "nope"),
        )

        val (header, steps) = buildTimeline(events, TaskState.Failed("nope", FailKind.Model), 9_999)

        assertFalse(header.running)
        assertEquals("Not finished", header.statusLabel)
        assertEquals(TimelineOutcomeTone.Bad, header.outcomeTone)
        assertNull(header.verdict)

        val step = steps.single()
        assertTrue(step.failed)
        assertEquals("Error: Screen changed; needs a fresh look", step.resultLabel)
        assertEquals("tap", step.title)
        assertEquals(listOf("tap · Save · Failed"), step.activities)
    }

    @Test
    fun observeActivitiesCoalesceAndEmptyRunIsUnfinished() {
        val events = listOf(
            RunEvent.TaskStarted(atMs = 0, goal = "Read the screen", model = "model-x"),
            RunEvent.Activity(
                atMs = 100,
                step = 1,
                kind = "observe",
                label = "look",
                target = "Screen",
                obsIds = listOf(1),
            ),
            RunEvent.Activity(
                atMs = 200,
                step = 1,
                kind = "observe",
                label = "look",
                target = "Screen",
                obsIds = listOf(2),
            ),
        )
        val (_, steps) = buildTimeline(events, null, 300)
        val step = steps.single()
        assertEquals(listOf("Viewed 2 times · Screen"), step.activities)
        assertEquals("look · Screen", step.title)

        val (emptyHeader, emptySteps) = buildTimeline(emptyList(), null, 0)
        assertFalse(emptyHeader.running)
        assertEquals("Didn’t end", emptyHeader.statusLabel)
        assertNull(emptyHeader.durationLabel)
        assertEquals(0L, emptyHeader.tokensUsed)
        assertEquals(0, emptyHeader.modelCalls)
        assertEquals("", emptyHeader.goal)
        assertTrue(emptySteps.isEmpty())
    }

    @Test
    fun tokenDurationTimingAndActionLabels() {
        assertEquals("0", tokensLabel(0))
        assertEquals("999", tokensLabel(999))
        assertEquals("8765", tokensLabel(8_765))
        assertEquals("10K", tokensLabel(10_000))
        assertEquals("21.3K", tokensLabel(21_300))
        assertEquals("1.23M", tokensLabel(1_230_000))
        assertEquals("1.5B", tokensLabel(1_500_000_000))

        assertEquals("0 s", durationLabel(0))
        assertEquals("0.8 s", durationLabel(800))
        assertEquals("59.9 s", durationLabel(59_949))
        assertEquals("1 min 0 s", durationLabel(60_000))
        assertEquals("1 min 5 s", durationLabel(65_000))
        assertEquals("1 h 1 min", durationLabel(3_660_000))

        assertEquals("Time not recorded", timingLabel(modelMs = null, toolMs = null))
        assertEquals(
            "about 2.0 s · model 1.2 s · action 800 ms · incl. retries 200 ms",
            timingLabel(TimelineStepTiming(modelMs = 1_200, toolMs = 800, retryMs = 200)),
        )
        assertEquals("model 600 ms", timingLabel(modelMs = 600, toolMs = null))

        assertEquals("tap · Book", actionLabel("tap", "Book", "@e1"))
        assertEquals("tap", actionLabel("tap", null, "@e1"))
        assertEquals("tap · com.example", actionLabel("tap", null, "com.example"))
        assertEquals("detail", actionLabel(null, null, "detail"))
        assertEquals("", actionLabel(null, null, null))
    }

    @Test
    fun expandedStepShowsCommandOutputChangesAndScreenshot() {
        val events = listOf(
            RunEvent.TaskStarted(atMs = 0, goal = "List files", model = "m"),
            RunEvent.ModelReply(
                atMs = 100, step = 1, text = "Listing files", tool = "run_command",
                argsJson = """{"command":"ls -l /workspace","reason":"see files"}""",
                inputTokens = 10, outputTokens = 5, cachedTokens = 0, latencyMs = 100,
            ),
            RunEvent.Media(atMs = 150, mediaId = 7, step = 1, place = null),
            RunEvent.ToolResult(
                atMs = 200, step = 1, tool = "run_command",
                resultJson = """{"ok":true,"output":"a.txt\nb.txt","changedFiles":["/workspace/a.txt"]}""",
                changed = true, screenshotId = 7, durationMs = 50,
            ),
            RunEvent.TaskEnded(atMs = 300, outcome = "succeeded", answerOrReason = "done"),
        )
        val step = buildTimeline(events).second.single()
        assertTrue(step.argumentLines.contains("ls -l /workspace"))
        assertTrue(step.argumentLines.contains("reason: see files"))
        assertEquals("a.txt\nb.txt", step.output)
        assertEquals(listOf("/workspace/a.txt"), step.changes)
        assertEquals(listOf(7), step.mediaIds)
    }

    @Test
    fun statusResultFlattensToReadableOutput() {
        val events = listOf(
            RunEvent.TaskStarted(atMs = 0, goal = "Check status", model = "m"),
            RunEvent.ModelReply(
                atMs = 100, step = 1, text = "Checking", tool = "shiina_status",
                argsJson = """{"reason":"check"}""",
                inputTokens = 10, outputTokens = 5, cachedTokens = 0, latencyMs = 100,
            ),
            RunEvent.ToolResult(
                atMs = 200, step = 1, tool = "shiina_status",
                resultJson = """{"ok":true,"status":{"foreground":false,"version":"0.1.153","phone":{"accessibility":"on"}}}""",
                changed = null, screenshotId = null, durationMs = 10,
            ),
        )
        val step = buildTimeline(events).second.single()
        assertTrue(step.output.orEmpty().contains("version: 0.1.153"))
        assertTrue(step.output.orEmpty().contains("phone.accessibility: on"))
        // A bare ok result carries no fake output.
        assertNull(outputTextOf("""{"ok":true}"""))
    }

    @Test
    fun writeResultNamesChangedFile() {
        // write_file's result carries the written path beside bytesWritten (no changed-files list).
        assertEquals(
            listOf("/workspace/test-note.txt"),
            changesOf("""{"ok":true,"path":"/workspace/test-note.txt","bytesWritten":16,"size":16}"""),
        )
        // edit_file likewise, via replacements.
        assertEquals(
            listOf("/workspace/f.kt"),
            changesOf("""{"ok":true,"path":"/workspace/f.kt","replacements":2,"size":10}"""),
        )
        // A read result also carries a path but wrote nothing: no Changed entry.
        assertTrue(changesOf("""{"ok":true,"path":"/workspace/f.kt","size":10,"content":"hi"}""").isEmpty())
        // A failed write names no changed file.
        assertTrue(changesOf("""{"ok":false,"error":"file_too_large","path":"/workspace/f.kt"}""").isEmpty())
    }

    @Test
    fun editArgumentsRenderRemovedAndAddedLines() {
        val lines = argumentLinesOf(
            """{"path":"/workspace/f.kt","oldText":"val x = 1","newText":"val x = 2"}""",
        )
        assertTrue(lines.contains("path: /workspace/f.kt"))
        assertTrue(lines.contains("- val x = 1"))
        assertTrue(lines.contains("+ val x = 2"))
    }

    @Test
    fun observedTextAttachesToItsStep() {
        val events = listOf(
            RunEvent.TaskStarted(atMs = 0, goal = "Read screen", model = "m"),
            RunEvent.Observed(atMs = 100, step = 1, text = "  Hello screen  ", id = 1),
        )
        val step = buildTimeline(events).second.single()
        assertEquals(listOf("Hello screen"), step.observed)
    }
}
