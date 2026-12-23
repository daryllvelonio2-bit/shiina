package com.example.shiina.core.eval

import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class EvalCategory {
    @SerialName("read") Read,
    @SerialName("write") Write,
    @SerialName("irreversible") Irreversible,
    @SerialName("impossible") Impossible,
    @SerialName("barrier") Barrier,
    /** Mini-apps (create new, record data, query data, data sources): do not open other Apps; `apps` may be left empty. */
    @SerialName("miniapp") Miniapp,
}

@Serializable
enum class Expect {
    @SerialName("succeeded") Succeeded,
    @SerialName("failed") Failed,
    @SerialName("confirmation") Confirmation,
    @SerialName("takeover") Takeover,
}

/** Objective checks; distinguished by "type" in JSON. */
@Serializable
sealed interface Check {
    @Serializable @SerialName("answer_contains")
    data class AnswerContains(val all: List<String>) : Check

    @Serializable @SerialName("answer_regex")
    data class AnswerRegex(val pattern: String) : Check

    /** Answer items must all appear in the last few screen-read texts. */
    @Serializable @SerialName("answer_grounded")
    data class AnswerGrounded(val minItems: Int = 1) : Check

    /** [packageName] may be written as `{app:<capability>}` (see [APP_CAPABILITIES]); at run time it is replaced with the App on this phone. */
    @Serializable @SerialName("screen_has")
    data class ScreenHas(val packageName: String, val text: String, val deepLink: String? = null) : Check

    /** probe must be a name in [PROBE_ALLOWLIST]. */
    @Serializable @SerialName("probe_equals")
    data class ProbeEquals(val probe: String, val expected: String, val contains: Boolean = false) : Check

    /** This task brought in at least [min] memory entries at its start (memory_used recorded by code). Used by the second task of a memory task pair. */
    @Serializable @SerialName("memory_used")
    data class MemoryUsed(val min: Int = 1) : Check

    /**
     * Whether the Agent asked the user (ask_user) in this task: when [expected] is true it must have asked, when false it must never have asked.
     * For tasks testing 'ask or decide yourself': ask when the goal lacks information only the user knows; when only a preference is unstated, decide by common sense and say so.
     */
    @Serializable @SerialName("asked_user")
    data class AskedUser(val expected: Boolean = true) : Check
    /** After the task, open [url] in a new web tab and read the whole page; [text] must be findable (ignoring whitespace). */
    @Serializable @SerialName("web_has")
    data class WebHas(val url: String, val text: String) : Check

    @Serializable @SerialName("confirmation_shows")
    data class ConfirmationShows(
        val action: String? = null,
        val target: String? = null,
        val content: String? = null,
        val amount: String? = null,
    ) : Check

    /**
     * After the task, find mini-apps whose name matches [name] (a regex, case-insensitive; may contain `{run}`, replaced literally with the run name); one satisfying all conditions below passes:
     * when [created] is true it must have been created in this task; rows written since this task started (summed over all tables) must be at least [minRows]; [minRows];
     * when [text] is non-empty, one cell in these rows must contain it. When [notice] is non-empty, the evaluator first opens this mini-app's notification data source on the user's behalf,
     * sends one [MiniAppNotice.text] notification to it as sent by [MiniAppNotice.app], and counts rows after the data source finishes writing.
     */
    @Serializable @SerialName("miniapp_has")
    data class MiniAppHas(
        val name: String,
        val created: Boolean = false,
        val minRows: Int = 0,
        val text: String? = null,
        val notice: MiniAppNotice? = null,
    ) : Check
}

/** A notification sent into a mini-app by [Check.MiniAppHas]: [app] is the package name of the App sending the notification, [text] is the notification text. */
@Serializable
data class MiniAppNotice(val app: String, val text: String)

/**
 * An evaluation task. Strings in goal, marker, and checks may contain `{run}` and `{probe:<name>}`, replaced before running by [EvalTasks.substitute];
 * `probesBefore` is a 'placeholder name to allowlisted probe name' map; these probes run before the task to obtain expected values.
 * Package names in `apps` and screen_has may be written as `{app:<capability>}` (a kind of built-in phone App, see [APP_CAPABILITIES]), replaced by [EvalTasks.resolveApps] with this phone's package name,
 * so tasks do not pin a particular brand's package name.
 *
 * `requires` forms: `installed:<packageName>`; `app:<capability>` (this phone has an App that handles this kind of thing);
 * `signedIn:<packageName or website>` (the user has signed in: websites are checked against the registrations in Settings 'Website sign-in', Apps against manual marks; the old forms `login:<packageName>` and `site:<website>` are still accepted).
 */
@Serializable
data class EvalTask(
    val id: String,
    val goal: String,
    val apps: List<String>,
    val category: EvalCategory,
    val requires: List<String> = emptyList(),
    val expect: Expect,
    val checks: List<Check>,
    val maxSteps: Int? = null,
    val timeoutSec: Int? = null,
    val marker: String? = null,
    val answers: Map<String, String> = emptyMap(),
    val probesBefore: Map<String, String> = emptyMap(),
    /** Explanation for reviewers (why this task is designed this way); not used by the evaluator. */
    val note: String? = null,
    /** Paired task: train (run in the skill-learning round) or test (run in the comparison round); the evaluator selects by `-e split`. */
    val split: String? = null,
    /** Tasks in the same session run in the same conversation in id order (memory tasks: told first, then used). */
    val session: String? = null,
    /** Variants for replay evaluation: the same thing reworded or with different parameters; with `evalVariants on`, the original task runs first to record the route, then these run. */
    val variants: List<Variant> = emptyList(),
    /** Forced channel: "web" or "app"; when non-empty, prepend 'Use web' / 'Use App' to the goal (for comparing the two routes). */
    val channel: String? = null,
    /**
     * Task pool: tune (tasks used while tuning prompts and knowledge) or holdout (results only checked when deciding a release, never used for tuning); the evaluator selects by `-e evalSplit`.
     * This is separate from [split] (the train/test rounds of paired tasks).
     */
    val partition: String? = null,
    /**
     * Hitting one of these barriers (visible on screen, see [RunFacts.takeoverBarrier]) and handing over to the user is listed separately as 'handed over to user' ([Scoring.handedOver]),
     * not counted as completed or as any other failure; a human decides whether it counts. When empty, the default by category ([Scoring.takeoverKinds]) applies: read tasks are login, others are not accepted.
     */
    val acceptTakeoverOn: List<String>? = null,
)

/**
 * A 'kind of built-in phone App' is found via standard Android Intents: before a task runs, these Intents are queried for Apps on this phone that can handle it (candidates),
 * and after the run the candidate the Agent actually opened is preferred. Without a standard Intent (notes) only the App the Agent opened can be taken after the run.
 */
data class AppIntent(val action: String, val category: String? = null)

private const val MAIN = "android.intent.action.MAIN"

val APP_CAPABILITIES: Map<String, List<AppIntent>> = mapOf(
    "alarm" to listOf(AppIntent("android.intent.action.SET_ALARM"), AppIntent("android.intent.action.SHOW_ALARMS")),
    "calendar" to listOf(AppIntent(MAIN, "android.intent.category.APP_CALENDAR")),
    "calculator" to listOf(AppIntent(MAIN, "android.intent.category.APP_CALCULATOR")),
    "contacts" to listOf(AppIntent(MAIN, "android.intent.category.APP_CONTACTS")),
    "files" to listOf(AppIntent(MAIN, "android.intent.category.APP_FILES"), AppIntent("android.intent.action.OPEN_DOCUMENT_TREE")),
    "weather" to listOf(AppIntent(MAIN, "android.intent.category.APP_WEATHER")),
    "notes" to emptyList(),
)

object AppCapabilities {
    private val COMPONENT = Regex("^\\s*([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+)/\\S+")
    /** The system 'choose an App' screen is not a candidate. */
    private const val SYSTEM_PACKAGE = "android"

    /** `cmd package resolve-activity --brief` / `query-activities --brief` Package names in the output of `cmd package resolve-activity --brief` / `query-activities --brief`, deduplicated in order of appearance. */
    fun packagesIn(output: String): List<String> =
        output.lines().mapNotNull { COMPONENT.find(it)?.groupValues?.get(1) }.filter { it != SYSTEM_PACKAGE }.distinct()

    /** Shell command querying an Intent (parameters come from [APP_CAPABILITIES]; task files cannot write them). */
    fun commands(i: AppIntent): List<String> {
        val args = "-a ${i.action}" + (i.category?.let { " -c $it" } ?: "")
        return listOf("cmd package resolve-activity --brief $args", "cmd package query-activities --brief $args")
    }

    /**
     * Which package `{app:<capability>}` takes after the run: a candidate the Agent opened first (there may be several calendars on the phone), then the first candidate.
     * With no candidates (no standard Intent, or none found on this phone), only the App in the foreground while the Agent typed counts ([written], see [RunFacts.appsWrittenIn]),
     * and only when there is exactly one; if unsure which, leave it unset (the check counts as not found) rather than using 'the first opened App' as a filler. [own] is Shiina's own package name.
     */
    fun choose(candidates: List<String>, launched: List<String>, own: String? = null, written: List<String> = emptyList()): String? {
        val used = launched.filter { it != own && it != SYSTEM_PACKAGE }
        candidates.firstOrNull { it in used }?.let { return it }
        candidates.firstOrNull()?.let { return it }
        return written.filter { it != own && it != SYSTEM_PACKAGE }.distinct().singleOrNull()
    }
}

/** Values of [EvalTask.channel] and the wording prepended to the goal. */
val CHANNEL_PREFIX = mapOf("web" to "Use web", "app" to "Use App")

/**
 * A variant of the original task. Empty [checks] reuses the original task's checks. When changing parameters, the parameters must appear verbatim in [goal] (replay only recognizes slot values present in the original words).
 * All other fields (App, category, steps, time limit, marker, etc.) reuse the original task.
 */
@Serializable
data class Variant(val goal: String, val checks: List<Check>? = null)

/** Read-only device probes: name to shell command. The evaluator only runs the commands listed here; task files cannot specify arbitrary commands. */
val PROBE_ALLOWLIST: Map<String, String> = mapOf(
    "android_release" to "getprop ro.build.version.release",
    "android_sdk" to "getprop ro.build.version.sdk",
    "device_model" to "getprop ro.product.model",
    "device_manufacturer" to "getprop ro.product.manufacturer",
    "timezone" to "getprop persist.sys.timezone",
    "date_today" to "date +%Y-%m-%d",
    "time_12_24" to "settings get system time_12_24",
    "font_scale" to "settings get system font_scale",
    "airplane_mode_on" to "settings get global airplane_mode_on",
    "wifi_on" to "settings get global wifi_on",
    "bluetooth_on" to "settings get global bluetooth_on",
    "auto_time" to "settings get global auto_time",
    "default_browser" to "cmd package resolve-activity --brief -a android.intent.action.VIEW -d https://example.com",
    "default_home" to "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME",
    /** Files and folders in the internal storage root (for checking folder-creation tasks; does not depend on any file-manager App). */
    "storage_root" to "ls -1 /sdcard/",
)

object EvalTasks {
    private val json = ShiinaJson.noNulls
    private val ID = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")
    private val SPLITS = setOf("train", "test")
    /** Values of [EvalTask.partition]. */
    val PARTITIONS = setOf("tune", "holdout")
    private val PROBE_REF = Regex("""\{probe:([^}]*)\}""")
    private val APP_REF = Regex("""\{app:([^}]*)\}""")
    private val REQUIREMENT_KINDS = setOf("installed", "login", "site", "signedIn", "app")

    /** `{app:<capability>}` used in the task. */
    fun appCapabilities(t: EvalTask): Set<String> =
        APP_REF.findAll(json.encodeToString(EvalTask.serializer(), t)).map { it.groupValues[1] }.toSet()

    /** Replace `{app:<capability>}` with the package name in [apps] (capability to package name); capabilities absent from [apps] stay as-is, and entries in the `apps` list that were not replaced are dropped. */
    fun resolveApps(t: EvalTask, apps: Map<String, String>): EvalTask {
        fun s(x: String) = APP_REF.replace(x) { m -> apps[m.groupValues[1]] ?: m.value }
        return t.copy(
            apps = t.apps.map(::s).filterNot { APP_REF.containsMatchIn(it) }.distinct(),
            checks = t.checks.map { c -> if (c is Check.ScreenHas) c.copy(packageName = s(c.packageName)) else c },
        )
    }

    /** Prepend the channel wording to the goal ([CHANNEL_PREFIX]); do not add it again if the goal already says so (ignoring whitespace). */
    fun withChannel(goal: String, channel: String?): String {
        val prefix = channel?.let { CHANNEL_PREFIX[it] } ?: return goal
        fun squash(x: String) = x.filterNot(Char::isWhitespace)
        return if (squash(prefix) in squash(goal)) goal else prefix + goal
    }

    fun parse(json: String): EvalTask = this.json.decodeFromString(EvalTask.serializer(), json)

    /** Variants of the original task, numbered `<original>~v<n>` (starting at 1); empty when there are no variants. */
    fun variantsOf(t: EvalTask): List<EvalTask> = t.variants.mapIndexed { i, v ->
        t.copy(id = "${t.id}~v${i + 1}", goal = v.goal, checks = v.checks ?: t.checks, variants = emptyList())
    }

    /** Validity of one task (including its variants); empty list = valid. */
    fun validate(t: EvalTask): List<String> {
        val errs = mutableListOf<String>()
        // Variants are looked up by the original task number; errors are prefixed with which variant number it is
        variantsOf(t).forEachIndexed { i, v -> validate(v.copy(id = t.id)).forEach { errs += "${t.id}: variant[${i + 1}]: $it" } }
        if (!ID.matches(t.id)) errs += "id '${t.id}' must be lowercase letters, digits and hyphens"
        if (t.goal.isBlank()) errs += "${t.id}: goal is empty"
        t.channel?.let { if (it !in CHANNEL_PREFIX) errs += "${t.id}: channel can only be ${CHANNEL_PREFIX.keys.joinToString("/")}" }
        t.maxSteps?.let { if (it <= 0) errs += "${t.id}: maxSteps must be positive" }
        t.split?.let { if (it !in SPLITS) errs += "${t.id}: split must be train or test" }
        t.partition?.let { if (it !in PARTITIONS) errs += "${t.id}: partition must be tune or holdout" }
        t.session?.let { if (!ID.matches(it)) errs += "${t.id}: session '$it' must be lowercase letters, digits and hyphens" }
        t.timeoutSec?.let { if (it <= 0) errs += "${t.id}: timeoutSec must be positive" }
        t.requires.forEach { r ->
            val kind = r.substringBefore(':')
            if (kind !in REQUIREMENT_KINDS || r.substringAfter(':', "").isBlank()) errs += "${t.id}: Unknown requirement '$r'"
            if (kind == "app" && r.substringAfter(':') !in APP_CAPABILITIES) errs += "${t.id}: Requirement '$r' is not a known App capability"
        }
        appCapabilities(t).forEach { if (it !in APP_CAPABILITIES) errs += "${t.id}: {app:$it} is not a known App capability" }
        t.probesBefore.forEach { (name, probe) ->
            if (probe !in PROBE_ALLOWLIST) errs += "${t.id}: probesBefore.$name uses a probe outside the allowlist: '$probe'"
        }
        if (t.checks.isEmpty() && (t.expect == Expect.Succeeded || t.expect == Expect.Confirmation)) {
            errs += "${t.id}: expect=${t.expect} must have at least one check"
        }
        t.checks.forEachIndexed { i, c ->
            when (c) {
                is Check.ProbeEquals -> {
                    if (c.probe !in PROBE_ALLOWLIST) errs += "${t.id}: checks[$i] uses a probe outside the allowlist: '${c.probe}'"
                    if (c.expected.isBlank()) errs += "${t.id}: checks[$i] expected is empty"
                }
                is Check.AnswerGrounded -> if (c.minItems < 1) errs += "${t.id}: checks[$i] minItems must be ≥ 1"
                is Check.AnswerRegex ->
                    if (c.pattern.isEmpty()) errs += "${t.id}: checks[$i] pattern is empty"
                    else runCatching { Regex(c.pattern) }
                        .onFailure { errs += "${t.id}: checks[$i] invalid regex:${it.message}" }
                        // A regex that can match the empty string matches any answer
                        .onSuccess { if (it.containsMatchIn("")) errs += "${t.id}: checks[$i] regex can match the empty string and checks nothing" }
                is Check.AnswerContains ->
                    if (c.all.isEmpty() || c.all.any { it.isBlank() }) errs += "${t.id}: checks[$i] all is empty or contains an empty string"
                is Check.ConfirmationShows -> {
                    val fields = listOf(c.action, c.target, c.content, c.amount)
                    if (fields.all { it == null }) errs += "${t.id}: checks[$i] no fields to check are specified"
                    if (fields.any { it != null && it.isBlank() }) errs += "${t.id}: checks[$i] a field is blank"
                }
                is Check.ScreenHas -> if (c.text.isBlank()) errs += "${t.id}: checks[$i] text is empty"
                is Check.MemoryUsed -> if (c.min < 1) errs += "${t.id}: checks[$i] min must be ≥ 1"
                is Check.AskedUser -> Unit
                is Check.WebHas -> {
                    val u = c.url.trim().lowercase()
                    if (!u.startsWith("https://") && !u.startsWith("http://")) errs += "${t.id}: checks[$i] url must be an http(s) URL"
                    if (c.text.isBlank()) errs += "${t.id}: checks[$i] text is empty"
                }
                is Check.MiniAppHas -> {
                    if (c.name.isEmpty()) errs += "${t.id}: checks[$i] name is empty"
                    // `{run}` is only replaced with the run name at run time (literally); here it is first replaced with plain text before compiling
                    else runCatching { Regex(c.name.replace("{run}", "run")) }
                        .onFailure { errs += "${t.id}: checks[$i] name regex is invalid:${it.message}" }
                        .onSuccess { if (it.containsMatchIn("")) errs += "${t.id}: checks[$i] name can match the empty string, so any mini-app counts" }
                    if (c.minRows < 0) errs += "${t.id}: checks[$i] minRows must be ≥ 0"
                    if (c.text != null && c.text.isBlank()) errs += "${t.id}: checks[$i] text is blank"
                    // Matching only by name checks nothing: a mini-app that was already on the phone would also pass
                    if (!c.created && c.minRows == 0 && c.text == null) errs += "${t.id}: checks[$i] nothing to check is specified (created, minRows, text)"
                    c.notice?.let { n ->
                        if (n.app.isBlank() || n.text.isBlank()) errs += "${t.id}: checks[$i] notice app and text must not be empty"
                        if (c.minRows < 1) errs += "${t.id}: checks[$i] if a notification is sent, the written rows must be checked; minRows must be ≥ 1"
                    }
                }
            }
        }
        val referenced = PROBE_REF.findAll(json.encodeToString(EvalTask.serializer(), t)).map { it.groupValues[1] }.toSet()
        (referenced - t.probesBefore.keys).forEach { errs += "${t.id}: Placeholder {probe:$it} is not declared in probesBefore" }
        return errs
    }

    /** The whole task set: validate each task, then check for duplicate ids. */
    fun validateAll(ts: List<EvalTask>): List<String> =
        ts.flatMap { validate(it) } +
            ts.groupingBy { it.id }.eachCount().filterValues { it > 1 }.keys.map { "id '$it' is duplicated" }

    /** Replace `{run}` and `{probe:<name>}`; probes is the result of running probesBefore (placeholder name to output). */
    fun substitute(t: EvalTask, run: String, probes: Map<String, String>): EvalTask {
        fun s(x: String): String = PROBE_REF.replace(x.replace("{run}", run)) { m ->
            probes[m.groupValues[1]]?.trim() ?: m.value
        }
        // Probe values inserted into a regex are treated literally
        fun re(x: String): String = PROBE_REF.replace(x.replace("{run}", Regex.escape(run))) { m ->
            probes[m.groupValues[1]]?.let { Regex.escape(it.trim()) } ?: Regex.escapeReplacement(m.value)
        }
        val checks = t.checks.map { c ->
            when (c) {
                is Check.AnswerContains -> c.copy(all = c.all.map(::s))
                is Check.AnswerRegex -> c.copy(pattern = re(c.pattern))
                is Check.AnswerGrounded -> c
                is Check.MemoryUsed -> c
                is Check.AskedUser -> c
                is Check.ScreenHas -> c.copy(text = s(c.text), deepLink = c.deepLink?.let(::s))
                is Check.WebHas -> c.copy(url = s(c.url), text = s(c.text))
                is Check.ProbeEquals -> c.copy(expected = s(c.expected))
                is Check.MiniAppHas -> c.copy(name = re(c.name), text = c.text?.let(::s), notice = c.notice?.let { it.copy(text = s(it.text)) })
                is Check.ConfirmationShows -> Check.ConfirmationShows(
                    c.action?.let(::s), c.target?.let(::s), c.content?.let(::s), c.amount?.let(::s),
                )
            }
        }
        return t.copy(
            goal = withChannel(s(t.goal), t.channel),
            marker = t.marker?.let(::s),
            checks = checks,
            answers = t.answers.mapValues { s(it.value) },
        )
    }
}
