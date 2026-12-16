package com.example.shiina.core.eval

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P240 — JVM tests for core eval task definitions ([EvalTasks] validation,
 * substitution, variant expansion, app placeholder resolution, JSON parse)
 * and [AppCapabilities]. These pure definitions had no dedicated `:core`
 * test directory before; the app-side runner tests only exercised them
 * indirectly.
 */
class EvalTasksTest {

    private fun task(
        id: String = "say-ok",
        goal: String = "say ok",
        apps: List<String> = emptyList(),
        requires: List<String> = emptyList(),
        expect: Expect = Expect.Succeeded,
        checks: List<Check> = listOf(Check.AnswerContains(listOf("ok"))),
        channel: String? = null,
        split: String? = null,
        partition: String? = null,
        session: String? = null,
        probesBefore: Map<String, String> = emptyMap(),
        maxSteps: Int? = null,
        timeoutSec: Int? = null,
        marker: String? = null,
        answers: Map<String, String> = emptyMap(),
        variants: List<Variant> = emptyList(),
    ): EvalTask = EvalTask(
        id = id,
        goal = goal,
        apps = apps,
        category = EvalCategory.Read,
        requires = requires,
        expect = expect,
        checks = checks,
        maxSteps = maxSteps,
        timeoutSec = timeoutSec,
        marker = marker,
        answers = answers,
        channel = channel,
        split = split,
        partition = partition,
        session = session,
        probesBefore = probesBefore,
        variants = variants,
    )

    @Test
    fun validTaskHasNoErrors() {
        assertTrue(EvalTasks.validate(task()).isEmpty())
        assertTrue(EvalTasks.validateAll(listOf(task(), task(id = "other-1"))).isEmpty())
    }

    @Test
    fun invalidIdentityAndLimitsAreReported() {
        val errors = EvalTasks.validate(
            task(id = "Bad_ID", goal = " ", channel = "smoke-signal", maxSteps = 0, timeoutSec = -1),
        )
        assertTrue(errors.any { "须为小写字母数字" in it })
        assertTrue(errors.any { "goal 为空" in it })
        assertTrue(errors.any { "channel 只能是" in it })
        assertTrue(errors.any { "maxSteps 须为正数" in it })
        assertTrue(errors.any { "timeoutSec 须为正数" in it })

        val splitErrors = EvalTasks.validate(task(split = "middle", partition = "all", session = "Bad Session"))
        assertTrue(splitErrors.any { "split 须为 train 或 test" in it })
        assertTrue(splitErrors.any { "partition 须为 tune 或 holdout" in it })
        assertTrue(splitErrors.any { "session" in it && "须为小写字母数字" in it })
    }

    @Test
    fun requirementAndCapabilityValidation() {
        val errors = EvalTasks.validate(
            task(
                requires = listOf("telepathy:x", "installed:", "app:rocket-ship"),
                apps = listOf("{app:rocket-ship}"),
            ),
        )
        assertTrue(errors.any { "不认识的前置条件「telepathy:x」" in it })
        assertTrue(errors.any { "不认识的前置条件「installed:」" in it })
        assertTrue(errors.any { "不是已知的 App 能力" in it })
        assertTrue(errors.any { "{app:rocket-ship} 不是已知的 App 能力" in it })

        assertTrue(
            EvalTasks.validate(
                task(requires = listOf("installed:com.example.a", "app:calendar", "signedIn:example.com")),
            ).isEmpty(),
        )
    }

    @Test
    fun succeededWithoutChecksIsInvalidButFailedWithoutChecksIsFine() {
        assertTrue(EvalTasks.validate(task(checks = emptyList())).any { "至少要有一条核对项" in it })
        assertTrue(
            EvalTasks.validate(task(expect = Expect.Failed, checks = emptyList())).isEmpty(),
        )
        assertTrue(EvalTasks.validate(task(expect = Expect.Confirmation, checks = emptyList())).isNotEmpty())
    }

    @Test
    fun eachCheckKindIsValidated() {
        fun errorsFor(check: Check) = EvalTasks.validate(task(checks = listOf(check)))

        assertTrue(errorsFor(Check.ProbeEquals("not_a_probe", "1")).any { "白名单外" in it })
        assertTrue(errorsFor(Check.ProbeEquals("wifi_on", " ")).any { "expected 为空" in it })
        assertTrue(errorsFor(Check.AnswerGrounded(minItems = 0)).any { "minItems 须 ≥ 1" in it })
        assertTrue(errorsFor(Check.AnswerRegex("")).any { "pattern 为空" in it })
        assertTrue(errorsFor(Check.AnswerRegex("(")).any { "正则无效" in it })
        assertTrue(errorsFor(Check.AnswerRegex("a*")).any { "能匹配空串" in it })
        assertTrue(errorsFor(Check.AnswerContains(emptyList())).any { "all 为空或含空串" in it })
        assertTrue(errorsFor(Check.AnswerContains(listOf("ok", " "))).any { "all 为空或含空串" in it })
        assertTrue(errorsFor(Check.ConfirmationShows()).any { "没写任何要核对的字段" in it })
        assertTrue(errorsFor(Check.ConfirmationShows(action = " ")).any { "有字段为空白" in it })
        assertTrue(errorsFor(Check.ScreenHas("com.example.a", " ")).any { "text 为空" in it })
        assertTrue(errorsFor(Check.MemoryUsed(min = 0)).any { "min 须 ≥ 1" in it })
        assertTrue(errorsFor(Check.WebHas("ftp://example.com", "x")).any { "须是 http(s) 网址" in it })
        assertTrue(errorsFor(Check.WebHas("https://example.com", " ")).any { "text 为空" in it })
    }

    @Test
    fun miniAppHasValidation() {
        fun errorsFor(check: Check.MiniAppHas) = EvalTasks.validate(task(checks = listOf(check)))

        assertTrue(errorsFor(Check.MiniAppHas(name = "", minRows = 1)).any { "name 为空" in it })
        assertTrue(errorsFor(Check.MiniAppHas(name = "(", minRows = 1)).any { "name 正则无效" in it })
        assertTrue(errorsFor(Check.MiniAppHas(name = "a*", minRows = 1)).any { "能匹配空串" in it })
        assertTrue(errorsFor(Check.MiniAppHas(name = "shop", minRows = -1)).any { "minRows 须 ≥ 0" in it })
        assertTrue(errorsFor(Check.MiniAppHas(name = "shop", text = " ")).any { "text 为空白" in it })
        assertTrue(errorsFor(Check.MiniAppHas(name = "shop")).any { "没写要核对的" in it })
        assertTrue(
            errorsFor(Check.MiniAppHas(name = "shop", notice = MiniAppNotice("", "hi")))
                .any { "notice 的 app、text 不能为空" in it },
        )
        assertTrue(
            errorsFor(Check.MiniAppHas(name = "shop", created = true, notice = MiniAppNotice("com.example.a", "hi")))
                .any { "送了通知就要核对写进去的行" in it },
        )
        assertTrue(errorsFor(Check.MiniAppHas(name = "shop-{run}", created = true)).isEmpty())
    }

    @Test
    fun probesBeforeAndReferencesAreValidated() {
        assertTrue(
            EvalTasks.validate(task(probesBefore = mapOf("x" to "rm -rf /"))).any { "白名单外" in it },
        )
        assertTrue(
            EvalTasks.validate(task(goal = "today is {probe:today}")).any { "{probe:today} 没在 probesBefore 里声明" in it },
        )
        assertTrue(
            EvalTasks.validate(
                task(goal = "today is {probe:today}", probesBefore = mapOf("today" to "date_today")),
            ).isEmpty(),
        )
    }

    @Test
    fun validateAllReportsDuplicateIds() {
        val errors = EvalTasks.validateAll(listOf(task(id = "dup"), task(id = "dup", goal = "again")))
        assertTrue(errors.any { "「dup」重复" in it })
    }

    @Test
    fun variantsAreNumberedAndInheritChecksUnlessOverridden() {
        val base = task(
            variants = listOf(
                Variant(goal = "say ok differently"),
                Variant(goal = "say fine", checks = listOf(Check.AnswerContains(listOf("fine")))),
            ),
        )
        val variants = EvalTasks.variantsOf(base)
        assertEquals(listOf("say-ok~v1", "say-ok~v2"), variants.map { it.id })
        assertEquals(base.checks, variants[0].checks)
        assertEquals(listOf(Check.AnswerContains(listOf("fine"))), variants[1].checks)
        assertTrue(variants.all { it.variants.isEmpty() })
        assertTrue(EvalTasks.validate(base).isEmpty())
    }

    @Test
    fun parseReadsWireNames() {
        val parsed = EvalTasks.parse(
            """{"id":"t-1","goal":"say ok","apps":[],"category":"read",""" +
                """"expect":"succeeded","checks":[{"type":"answer_contains","all":["ok"]}]}""",
        )
        assertEquals("t-1", parsed.id)
        assertEquals(EvalCategory.Read, parsed.category)
        assertEquals(listOf(Check.AnswerContains(listOf("ok"))), parsed.checks)
    }

    @Test
    fun substituteReplacesRunAndProbesEverywhere() {
        val original = task(
            goal = "run {run} on {probe:today}",
            marker = "mk-{run}",
            answers = mapOf("when" to "{probe:today}"),
            checks = listOf(
                Check.AnswerContains(listOf("{run}", "{probe:today}")),
                Check.ProbeEquals("date_today", "{probe:today}"),
                Check.ScreenHas("{app:calendar}", "run {run}"),
            ),
        ).copy(probesBefore = mapOf("today" to "date_today"))
        val substituted = EvalTasks.substitute(
            original,
            run = " r7 ",
            probes = mapOf("today" to " 2026-12-16 "),
        )
        assertEquals("run  r7  on 2026-12-16", substituted.goal)
        assertEquals("mk- r7 ", substituted.marker)
        assertEquals("2026-12-16", substituted.answers.getValue("when"))
        val contains = substituted.checks[0] as Check.AnswerContains
        assertEquals(listOf(" r7 ", "2026-12-16"), contains.all)
        assertEquals("2026-12-16", (substituted.checks[1] as Check.ProbeEquals).expected)
        assertEquals("run  r7 ", (substituted.checks[2] as Check.ScreenHas).text)
    }

    @Test
    fun substituteLeavesMissingProbeLiteralAndEscapesRegexSlots() {
        val original = task(
            goal = "missing {probe:nope}",
            checks = listOf(Check.AnswerRegex("^{run}$")),
        )
        val substituted = EvalTasks.substitute(original, run = "r.1", probes = emptyMap())
        assertEquals("missing {probe:nope}", substituted.goal)
        val pattern = (substituted.checks.single() as Check.AnswerRegex).pattern
        assertTrue(Regex(pattern).containsMatchIn("r.1"))
        assertFalse(Regex(pattern).containsMatchIn("rX1"))
    }

    @Test
    fun channelPrefixAddedOnce() {
        val web = EvalTasks.substitute(task(goal = "查一下天气", channel = "web"), "r", emptyMap())
        assertEquals("用网页查一下天气", web.goal)
        val already = EvalTasks.substitute(task(goal = "用 网 页 查一下", channel = "web"), "r", emptyMap())
        assertEquals("用 网 页 查一下", already.goal)
        assertEquals("原样", EvalTasks.withChannel("原样", null))
        assertEquals("原样", EvalTasks.withChannel("原样", "carrier-pigeon"))
    }

    @Test
    fun resolveAppsReplacesKnownAndDropsUnknownFromAppsList() {
        val original = task(
            apps = listOf("{app:calendar}", "{app:weather}"),
            checks = listOf(
                Check.ScreenHas("{app:calendar}", "x"),
                Check.ScreenHas("{app:weather}", "y"),
            ),
        )
        val resolved = EvalTasks.resolveApps(original, mapOf("calendar" to "com.android.calendar"))
        assertEquals(listOf("com.android.calendar"), resolved.apps)
        assertEquals(
            "com.android.calendar",
            (resolved.checks[0] as Check.ScreenHas).packageName,
        )
        assertEquals("{app:weather}", (resolved.checks[1] as Check.ScreenHas).packageName)
        assertEquals(setOf("calendar", "weather"), EvalTasks.appCapabilities(original))
    }

    @Test
    fun appCapabilitiesPackagesInCommandsAndChoose() {
        val output = """
            pri=0 preferred
              com.example.alpha/com.example.alpha.MainActivity
            com.example.beta/com.example.beta.MainActivity
            android/com.android.internal.app.ResolverActivity
              com.example.alpha/com.example.alpha.OtherActivity
            not a component line
        """.trimIndent()
        assertEquals(
            listOf("com.example.alpha", "com.example.beta"),
            AppCapabilities.packagesIn(output),
        )

        val intent = APP_CAPABILITIES.getValue("calendar").single()
        assertEquals(
            listOf(
                "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.APP_CALENDAR",
                "cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.APP_CALENDAR",
            ),
            AppCapabilities.commands(intent),
        )

        assertEquals(
            "b",
            AppCapabilities.choose(listOf("a", "b"), launched = listOf("b")),
        )
        assertEquals("a", AppCapabilities.choose(listOf("a", "b"), launched = emptyList()))
        assertEquals(
            "com.example.written",
            AppCapabilities.choose(
                emptyList(), launched = listOf("com.example.first"),
                written = listOf("com.example.written"),
            ),
        )
        assertEquals(
            null,
            AppCapabilities.choose(emptyList(), launched = emptyList(), written = listOf("a", "b")),
        )
        assertEquals(
            "com.example.written",
            AppCapabilities.choose(
                emptyList(), launched = emptyList(), own = "com.example.own",
                written = listOf("com.example.own", "com.example.written"),
            ),
        )
    }
}
