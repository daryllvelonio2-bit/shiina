package com.example.shiina.core.learn.teach

import com.example.shiina.core.learn.knowledge.FrontMatter
import com.example.shiina.core.learn.memory.SensitiveFilter
import com.example.shiina.core.model.Author
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.learn.skills.PersonalSkill
import com.example.shiina.core.learn.skills.PersonalSkills
import com.example.shiina.core.learn.skills.SkillDrafter
import com.example.shiina.core.learn.skills.SkillStatus
import com.example.shiina.core.ShiinaJson
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One manual demonstration. Events are accepted only in [TeachPhase.Recording].
 * [Ready] means the user has read the explanation but has not tapped "Start demonstration" yet.
 */
@Serializable
enum class TeachPhase {
    Idle, Ready, Recording, Paused, Reviewing, Drafting, Interrupted, Saved;

    /** Currently watching the user's operations, or paused and resuming later. Do not start another task meanwhile. */
    fun blocksTasks(): Boolean = this == Recording || this == Paused

    fun collects(): Boolean = this == Recording
}

enum class TeachEventKind { Click, LongClick, Text, Scroll, Window }

@Serializable
enum class TeachKind { Click, LongClick, Type, Scroll, Window }

/**
 * A copy made on the spot by the accessibility callback. [text] is used only in memory to judge sensitivity and is never saved in steps.
 * [displayId] 0 is the user's main screen.
 */
data class TeachObservation(
    val atMs: Long,
    val kind: TeachEventKind,
    val packageName: String?,
    val className: String?,
    val title: String?,
    val text: String?,
    val description: String?,
    val viewId: String?,
    val password: Boolean,
    val displayId: Int,
)

@Serializable
data class TeachStep(
    val id: Int,
    val atMs: Long,
    val packageName: String?,
    val window: String?,
    val kind: TeachKind,
    val nodeName: String?,
    val viewId: String?,
    val insufficient: Boolean,
    val sensitiveOmitted: Boolean,
    val needsClarification: Boolean,
    val correction: String? = null,
    val explanation: String? = null,
    /** IMP-185: typed text the user marked as a reusable input, e.g. "query" for {{query}}. Null = ordinary typed step. */
    val varName: String? = null,
)

@Serializable
data class TeachSession(
    val id: String,
    val goal: String,
    val phase: TeachPhase,
    val steps: List<TeachStep> = emptyList(),
    val truncated: Boolean = false,
    val draftId: String? = null,
    val updatedAt: Long = 0L,
    /** The skill name shown to the user after acceptance. Old sessions do not have this field. */
    val acceptedName: String? = null,
    /** Whether the body was written by the model at summarisation time (false means summarised by local rules); old sessions do not have this field. */
    val byModel: Boolean? = null,
) {
    fun step(id: Int): TeachStep? = steps.find { it.id == id }
}

/** The user's main screen. Other screens (tasks on a virtual screen) are not recorded. */
const val TEACH_MAIN_DISPLAY = 0

/** IMP-185: a valid parameterized-variable name, without the braces. */
val TEACH_VAR_NAME = Regex("[a-z][a-z0-9_]{0,23}")

/**
 * IMP-185: replace every {{name}} placeholder in [text] from [values];
 * unknown names stay literal so a missing test value is visible, never guessed.
 */
fun teachSubstituteVars(text: String, values: Map<String, String>): String {
    val clean = values.mapKeys { it.key.trim().lowercase() }
        .mapValues { it.value.trim() }
        .filterValues { it.isNotEmpty() }
    return TEACH_VAR_REGEX.replace(text) { m ->
        clean[m.groupValues[1].lowercase()] ?: m.value
    }
}

/**
 * IMP-185: distinct {{name}} placeholders in [text], in first-use order,
 * lowercased to match [teachSubstituteVars]. Used to extract the parameters
 * a manually written skill declares, straight from its text.
 */
fun teachExtractVars(text: String): List<String> =
    TEACH_VAR_REGEX.findAll(text).map { it.groupValues[1].lowercase() }.distinct().toList()

val TEACH_VAR_REGEX = Regex("\\{\\{([A-Za-z][A-Za-z0-9_]*)\\}\\}")

private const val MAX_STEPS = 24
private const val CLICK_DEDUP_MS = 400L
private const val SCROLL_MERGE_MS = 1_000L
private const val TYPE_MERGE_MS = 2_000L
private const val WINDOW_MERGE_MS = 800L
private val GENERIC_CLASS = setOf(
    "FrameLayout", "LinearLayout", "RelativeLayout", "View", "ViewGroup", "DecorView", "PopupDecorView",
)

/** Whether a goal can serve as a demonstration topic. Sensitive content is rejected outright and never written to disk. */
fun teachGoalAccepted(goal: String): Boolean {
    val t = goal.trim()
    return t.isNotEmpty() && t.length <= 200 && SensitiveFilter.hit(t) == null
}

object TeachTrace {
    /**
     * Not recording, not the main screen, Shiina's own UI, or no package name: return unchanged and add no step.
     */
    fun reduce(session: TeachSession, event: TeachObservation, ownPackage: String): TeachSession {
        if (!session.phase.collects()) return session
        if (event.displayId != TEACH_MAIN_DISPLAY) return session
        val pkg = event.packageName?.trim()?.takeIf { it.isNotEmpty() } ?: return session
        if (pkg == ownPackage) return session
        val safe = if (event.password) {
            event.copy(className = null, title = null, text = null, description = null, viewId = null)
        } else event
        val built = build(session, safe, pkg) ?: return session
        val last = session.steps.lastOrNull()
        if (last != null && merge(last, built, event.atMs)) {
            val merged = last.copy(
                atMs = event.atMs,
                nodeName = last.nodeName ?: built.nodeName,
                viewId = last.viewId ?: built.viewId,
                window = last.window ?: built.window,
                sensitiveOmitted = last.sensitiveOmitted || built.sensitiveOmitted,
                insufficient = if (last.nodeName == null && last.viewId == null) built.insufficient else last.insufficient,
                needsClarification = if (last.nodeName == null && last.viewId == null) built.needsClarification else last.needsClarification,
            )
            return session.copy(steps = session.steps.dropLast(1) + merged, updatedAt = event.atMs)
        }
        if (session.steps.size >= MAX_STEPS) return session.copy(truncated = true, updatedAt = event.atMs)
        return session.copy(steps = session.steps + built, updatedAt = event.atMs)
    }

    fun remove(session: TeachSession, id: Int): TeachSession =
        session.copy(steps = session.steps.filterNot { it.id == id })

    /** An older version may have stored already-flagged sensitive event content as node labels or windows. */
    fun redactStored(session: TeachSession): TeachSession = session.copy(steps = session.steps.map { step ->
        if (!step.sensitiveOmitted) step else {
            val insufficient = step.kind != TeachKind.Scroll
            step.copy(window = null, nodeName = null, viewId = null,
                insufficient = insufficient, needsClarification = insufficient)
        }
    })

    /** If a correction or explanation contains sensitive content, do not change and do not write to disk. Blank means removal. */
    fun annotate(session: TeachSession, id: Int, correction: String?, explanation: String?): TeachEdit {
        val step = session.step(id) ?: return TeachEdit.Missing
        val nextCorrection = cleanNote(correction)
        val nextExplanation = cleanNote(explanation)
        if (nextCorrection is Note.Secret || nextExplanation is Note.Secret) return TeachEdit.Secret
        val updated = step.copy(
            correction = (nextCorrection as? Note.Ok)?.text,
            explanation = (nextExplanation as? Note.Ok)?.text,
        )
        return TeachEdit.Ok(session.copy(steps = session.steps.map { if (it.id == id) updated else it }))
    }

    /**
     * IMP-185: mark a typed step as a parameterized input. Blank or invalid
     * names clear the marker; a sensitive stored note can never become a
     * variable (its typed text was never saved), and only a Type step can
     * carry a variable (the placeholder replaces typed text, nothing else).
     */
    fun setVariable(session: TeachSession, id: Int, name: String?): TeachEdit {
        val step = session.step(id) ?: return TeachEdit.Missing
        if (step.sensitiveOmitted) return TeachEdit.Secret
        if (step.kind != TeachKind.Type) return TeachEdit.Secret
        val cleaned = name?.trim()?.lowercase()?.takeIf { TEACH_VAR_NAME.matches(it) }
        val updated = step.copy(varName = cleaned)
        return TeachEdit.Ok(session.copy(steps = session.steps.map { if (it.id == id) updated else it }))
    }

    private fun build(session: TeachSession, event: TeachObservation, pkg: String): TeachStep? {
        val kind = when (event.kind) {
            TeachEventKind.Click -> TeachKind.Click
            TeachEventKind.LongClick -> TeachKind.LongClick
            TeachEventKind.Text -> TeachKind.Type
            TeachEventKind.Scroll -> TeachKind.Scroll
            TeachEventKind.Window -> TeachKind.Window
        }
        val typedSecret = event.text?.takeIf {
            kind == TeachKind.Type && SensitiveFilter.hit(it) != null
        }
        val window = keep(event.title, typedSecret) ?: keep(specificClass(event.className), typedSecret)
        val name = when (kind) {
            TeachKind.Type -> keep(event.description, typedSecret ?: event.text)
            TeachKind.Window -> null
            else -> keep(event.description, typedSecret) ?: keep(event.text, typedSecret)
        }
        val scrub = if (kind == TeachKind.Type) typedSecret ?: event.text else typedSecret
        val viewId = keep(event.viewId?.substringAfterLast('/'), scrub)
        val sensitive = event.password || typedSecret != null ||
            (event.text != null && kind != TeachKind.Type && SensitiveFilter.hit(event.text) != null && name == null)
        val insufficient = when (kind) {
            TeachKind.Click, TeachKind.LongClick, TeachKind.Type -> name == null && viewId == null
            TeachKind.Window -> window == null
            TeachKind.Scroll -> false
        }
        val clarify = insufficient
        return TeachStep(
            id = (session.steps.maxOfOrNull { it.id } ?: 0) + 1,
            atMs = event.atMs,
            packageName = pkg,
            window = window,
            kind = kind,
            nodeName = name,
            viewId = viewId,
            insufficient = insufficient,
            sensitiveOmitted = sensitive,
            needsClarification = clarify,
        )
    }

    private fun merge(last: TeachStep, next: TeachStep, atMs: Long): Boolean {
        if (last.kind != next.kind || last.packageName != next.packageName) return false
        val gap = atMs - last.atMs
        return when (last.kind) {
            TeachKind.Scroll -> gap in 0..SCROLL_MERGE_MS && last.window == next.window
            TeachKind.Type -> gap in 0..TYPE_MERGE_MS && sameField(last, next)
            TeachKind.Click, TeachKind.LongClick -> gap in 0..CLICK_DEDUP_MS && sameField(last, next)
            TeachKind.Window -> gap in 0..WINDOW_MERGE_MS && last.window == next.window
        }
    }

    private fun sameField(a: TeachStep, b: TeachStep): Boolean =
        a.viewId == b.viewId && a.nodeName == b.nodeName
}

sealed interface TeachEdit {
    data class Ok(val session: TeachSession) : TeachEdit
    data object Secret : TeachEdit
    data object Missing : TeachEdit
}

private sealed interface Note {
    data class Ok(val text: String?) : Note
    data object Secret : Note
}

private fun cleanNote(raw: String?): Note {
    val t = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return Note.Ok(null)
    if (SensitiveFilter.hit(t) != null) return Note.Secret
    return Note.Ok(t.take(200))
}

private fun keep(value: String?, secret: String?): String? {
    val v = value?.trim()?.replace('\n', ' ')?.take(80)?.takeIf { it.isNotEmpty() } ?: return null
    if (secret != null && secret.length >= 4 && secret in v) return null
    if (SensitiveFilter.hit(v) != null) return null
    return v
}

private fun specificClass(className: String?): String? {
    val simple = className?.substringAfterLast('.')?.takeIf { it.isNotEmpty() } ?: return null
    if (simple in GENERIC_CLASS) return null
    return simple
}

/** One sentence for the model and the draft, with no typed raw text and no coordinates. */
fun teachLine(step: TeachStep): String {
    val where = listOfNotNull(step.window, step.packageName).joinToString(" - ").ifBlank { "unknown screen" }
    val target = step.nodeName ?: step.viewId
    val observed = when (step.kind) {
        TeachKind.Click -> if (target != null) "tapped \"$target\"" else "tapped once, with no reliable UI node"
        TeachKind.LongClick -> if (target != null) "long-pressed \"$target\"" else "long-pressed once, with no reliable UI node"
        TeachKind.Type -> when {
            step.sensitiveOmitted -> "typed at a protected input location (not saved)"
            step.varName != null -> "typed {{" + step.varName + "}} in \"" + (target ?: "an unnamed input location") + "\""
            target != null -> "typed text in \"$target\" (text not saved)"
            else -> "typed text at an unnamed input location (text not saved)"
        }
        TeachKind.Scroll -> "scrolled"
        TeachKind.Window -> if (step.window != null) "switched to \"${step.window}\"" else "switched screens, with no reliable window information"
    }
    val place = if (step.kind == TeachKind.Window) step.packageName.orEmpty() else where
    return buildString {
        append("[observed] ").append(observed)
        if (place.isNotBlank() && step.kind != TeachKind.Window) append(" (").append(place).append(")")
        if (step.kind == TeachKind.Window && place.isNotBlank()) append(" (").append(place).append(")")
        if (step.insufficient) append(". Insufficient information; do not write this as a coordinate action")
        step.correction?.let { append(". [your correction] ").append(it) }
        step.explanation?.let { append(". [your explanation] ").append(it) }
    }
}

object TeachReplay {
    /**
     * IMP-185 dry-run outcome: the substituted [lines] plus, for each
     * declared variable, whether a non-blank test value was supplied
     * ([missing] lists the ones still unfilled, in first-use order).
     * [ok] means every declared variable has a value and no step is left
     * holding an unsubstituted placeholder.
     */
    data class Report(
        val lines: List<String>,
        val missing: List<String>,
        /** Placeholders used in steps but absent from the declared list (IMP-185). */
        val undeclared: List<String> = emptyList(),
    ) {
        val ok: Boolean get() = missing.isEmpty() && undeclared.isEmpty() && lines.none { TEACH_VAR_REGEX.containsMatchIn(it) }
    }

    /** Normalize test [values]: trimmed lowercase keys, trimmed values, blanks dropped. */
    private fun cleanValues(values: Map<String, String>): Map<String, String> =
        values.mapKeys { it.key.trim().lowercase() }
            .mapValues { it.value.trim() }
            .filterValues { it.isNotEmpty() }

    /** Dry-run lines for [route]: parameter placeholders substituted from [values]; no step executes. */
    fun dryRun(route: TeachRoute, values: Map<String, String>): List<String> {
        val clean = cleanValues(values)
        return route.steps.mapIndexed { i, step -> "${i + 1}. ${teachSubstituteVars(step.text, clean)}" }
    }

    /**
     * Dry-run [route] and report which declared variables are still
     * unfilled. Values are trimmed; a blank value counts as missing, so a
     * test value of spaces never masquerades as filled.
     */
    fun verify(route: TeachRoute, declared: List<String>, values: Map<String, String>): Report {
        val clean = cleanValues(values)
        val lines = dryRun(route, clean)
        val inSteps = lines.flatMap { teachExtractVars(it) }
        val missing = (declared.map { it.trim().lowercase() }.distinct() + inSteps).distinct()
            .filter { clean[it].isNullOrEmpty() }
        // IMP-185: placeholders still present in the PRE-substitution step
        // texts but absent from [declared] fail the dry-run even when a
        // value was supplied — replay only prompts declared variables.
        val declaredClean = declared.map { it.trim().lowercase() }.toSet()
        val undeclared = route.steps.flatMap { teachExtractVars(it.text) }.distinct()
            .filter { it !in declaredClean }
        return Report(lines, missing, undeclared)
    }

    /** Variable names in first-use order across the session steps, lowercased like [variablesIn]. */
    fun variables(session: TeachSession): List<String> =
        session.steps.mapNotNull { it.varName?.trim()?.lowercase()?.takeIf { TEACH_VAR_NAME.matches(it) } }.distinct()

    /**
     * Placeholder names in [text] (e.g. a saved skill body), first-use order.
     * Lowercased, matching [teachExtractVars]/[teachSubstituteVars], so a
     * saved skill's {{Query}} and {{QUERY}} prompt one field, not two.
     */
    fun variablesIn(text: String): List<String> = teachExtractVars(text)

    /**
     * Dry-run a saved skill text: extract its {{name}} placeholders, prompt
     * for each, substitute from [values], and report the unfilled ones.
     * Executes nothing; the filled text is for preview/verification only.
     */
    fun verifyText(text: String, values: Map<String, String>): Report {
        val declared = teachExtractVars(text)
        val clean = cleanValues(values)
        val missing = declared.filter { clean[it].isNullOrEmpty() }
        val filled = text.lineSequence().map { teachSubstituteVars(it, clean) }.toList()
        return Report(filled, missing)
    }
}

object TeachSkill {
    const val SOURCE = "demonstrated"
    const val PREFIX = "teach:"
    const val NOT_TRIAL_RUN = "Shiina has not yet completed a successful trial run."
    const val NOT_ABSENT = "An entry point this demonstration never reached must not be treated as nonexistent on this evidence."
    const val STOP_IF_UNMATCHED = "When the current screen shows none of the entry points or prerequisites written above, stop applying this skill and use the usual looking and asking instead."
    /** Added before the body when the model reads a trial demonstration skill. */
    const val USE_NOTE =
        "[Demonstrated, not trial-run. Shiina has not successfully replayed this. " +
            "Apply it only when the current screen matches the entrance and preconditions written below. " +
            "If they do not match, stop using this skill and explore or ask. " +
            "An entrance that was not used in the demonstration is not evidence that it does not exist.]"
    const val INDEX_NOTE = "[demonstrated, not trial-run; stop if the screen does not match] "

    fun sessionId(learnedFrom: String?): String? =
        learnedFrom?.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)?.takeIf { ID.matches(it) }

    fun isDemonstrated(skill: PersonalSkill): Boolean {
        if (skill.source == SOURCE) return true
        return FrontMatter.parse(skill.markdown).first["source"] == SOURCE
    }

    /** Only when the source is a demonstration and the trajectory id matches is that trajectory deleted when review ends. Other skills are untouched. */
    fun retiresTrace(skill: PersonalSkill, traceId: String): Boolean =
        isDemonstrated(skill) && sessionId(skill.learnedFrom) == traceId

    val ID = Regex("[a-f0-9]{32}")
}

/**
 * While recording or paused there must be a visible control that does not rely on notification permission, on which pause or end can be tapped.
 * Recording cannot start if the control cannot be added; if it disappears midway, recording stops.
 */
object TeachWatch {
    fun allowsCollecting(controlVisible: Boolean): Boolean = controlVisible

    fun afterControlLost(phase: TeachPhase): TeachPhase = when (phase) {
        TeachPhase.Recording, TeachPhase.Paused -> TeachPhase.Interrupted
        else -> phase
    }
}

/** A redacted summary for the model, or a draft summarised locally. */
object TeachDraft {
    /** The summarised skill, and whether the model wrote it (if not, it was summarised by local rules). */
    data class Result(val skill: PersonalSkill, val byModel: Boolean)

    fun request(session: TeachSession, route: TeachRoute): String = buildString {
        appendLine("Goal: ${plain(session.goal)}")
        appendLine("This is the route of one manual demonstration after folding. Steps that exist only because a human was doing them -- returning to the desktop, finding an icon, opening a browser -- are omitted.")
        route.apps.forEach { app ->
        appendLine("App: ${app.label} (${app.packageName})${if (app.browser) ", the default browser on this phone" else ""}")
        }
        if (route.folded.isNotEmpty()) appendLine("Skipped by Shiina's direct-open ability: ${route.folded.joinToString("; ")}")
        appendLine("Summarisation rules:")
        appendLine("- Returning to the desktop, finding an icon, opening an app are only things a human does: Shiina opens the app directly; do not write the desktop or icons.")
        appendLine("- Opening a browser, tapping the address bar, typing, tapping search: write \"open <link> directly\" or \"search for <query> on <site>\"; the link and keywords come from the request at use time and were not saved in the demonstration.")
        appendLine("- Tapping an input box, typing, submitting: combine into one step \"type <content> and submit\".")
        appendLine("- Write only the entry points, concrete buttons, options, criteria and stop conditions that really decide the outcome; do not write waiting, repeated scrolling or meaningless back-navigation.")
        appendLine("- Typed text was not saved. Do not invent coordinates, passwords, verification codes or payment content.")
        // IMP-185: parameters are placeholders, not demonstration values.
        val vars = (TeachReplay.variables(session) + route.steps.flatMap { teachExtractVars(it.text) }).distinct()
        if (vars.isNotEmpty()) appendLine("Parameters (fill at use time, never invent a value): ${vars.joinToString(", ") { "{{$it}}" }}")
        appendLine("Every step comes from the same demonstration. Sources are only: observed, your correction, your explanation. An unwritten entry point must not be inferred to be nonexistent.")
        if (session.truncated) appendLine("There were many steps; only the first ${session.steps.size} were kept.")
        route.steps.forEachIndexed { i, step -> appendLine("${i + 1}. ${step.text}") }
        if (session.steps.none { it.needsClarification }) appendLine("No step needs a further explanation from the user.")
    }

    fun assemble(session: TeachSession, route: TeachRoute, name: String): String {
        val apps = route.apps.map { it.packageName }.distinct().take(8).joinToString(", ") { "\"$it\"" }
        val explained = session.steps.mapNotNull { it.explanation }
        val body = buildString {
            appendLine("## Entry")
            appendLine("Applies to: ${plain(session.goal)}")
            val first = route.apps.firstOrNull()
            if (first != null) appendLine("Shiina opens ${first.label} (${first.packageName}) directly. Treat only screens that actually appeared this time as prerequisites.")
            else appendLine("This time left no usable app entry point. Treat only screens that actually appeared this time as prerequisites.")
            explained.forEach { appendLine("[your explanation] $it") }
            appendLine("Sources are only three kinds: observed, your explanation, and anything marked as inference. This one was organised locally from the demonstration route, with no added inferences.")
            appendLine("## Steps")
            if (route.steps.isEmpty()) appendLine("(No steps were left to look at)")
            route.steps.forEachIndexed { i, step -> appendLine("${i + 1}. ${step.text}") }
            // IMP-185: name the parameters so a later run fills them instead of guessing.
            val vars = (TeachReplay.variables(session) + route.steps.flatMap { teachExtractVars(it.text) }).distinct()
            if (vars.isNotEmpty()) appendLine("Parameters: ${vars.joinToString(", ") { "{{$it}}" }} (supplied at use time)")
            appendLine("These are entry-point clues and operating strategy, not a coordinate macro.")
            appendLine(TeachSkill.NOT_ABSENT)
            appendLine("## Common pitfalls")
            val thin = session.steps.filter { it.insufficient }
            if (thin.isEmpty()) appendLine("Every step left this time has a UI name or a window.")
            else appendLine("${thin.size} step(s) have insufficient information and cannot be rewritten as tapping some coordinate.")
            if (session.truncated) appendLine("Later operations were not kept step by step.")
            appendLine(TeachSkill.NOT_ABSENT)
            appendLine("## What counts as done (verification evidence)")
            val last = session.steps.lastOrNull()
            if (last != null) appendLine("[observed] At the end of the demonstration it stopped at ${last.packageName.orEmpty()} ${last.window.orEmpty()}.")
            appendLine(TeachSkill.NOT_TRIAL_RUN)
            appendLine("## When to stop and hand over to the user")
            appendLine(TeachSkill.STOP_IF_UNMATCHED)
            appendLine("Stop and hand over to the user when payment, sending or placing an order is involved.")
        }
        val md = buildString {
            appendLine("---")
            appendLine("name: $name")
            appendLine("display: ${yaml(session.goal.ifBlank { "Demonstration" }.take(24))}")
            appendLine("description: ${yaml(session.goal.ifBlank { "Entry points and procedure recorded from a manual demonstration" }.take(80))}")
            appendLine("apps: [$apps]")
            appendLine("aliases: []")
            appendLine("source: ${TeachSkill.SOURCE}")
            appendLine("learned_from: ${TeachSkill.PREFIX}${session.id}")
            appendLine("---")
            append(body.trim())
        }
        return ensureCaveats(md)
    }

    /** Model drafts also get these three sentences, with provenance enforced, to avoid writing unreached entry points as nonexistent or claiming a successful trial run. */
    fun ensureCaveats(md: String): String {
        var text = md
        if (TeachSkill.NOT_ABSENT !in text) text = insertBefore(text, "What counts as done", TeachSkill.NOT_ABSENT)
        if (TeachSkill.NOT_TRIAL_RUN !in text) text = insertBefore(text, "When to stop and hand over to the user", TeachSkill.NOT_TRIAL_RUN)
        if (TeachSkill.STOP_IF_UNMATCHED !in text) text = text.trimEnd() + "\n" + TeachSkill.STOP_IF_UNMATCHED
        return text
    }

    fun acceptsModel(md: String): Boolean {
        if ("successful trial run" in md && TeachSkill.NOT_TRIAL_RUN !in md) return false
        if (SensitiveFilter.hit(md) != null) return false
        return true
    }

    /**
     * With a model, hand it the redacted summary first; when the draft is unusable or there is no model, use the locally summarised one.
     * The returned skill is always awaiting confirmation, and marked as coming from a demonstration; [Result.byModel] says whether the body was written by the model this time.
     */
    suspend fun draft(
        session: TeachSession,
        route: TeachRoute,
        model: ChatModel?,
        toolNames: Set<String>,
        scriptTool: String?,
        runnableScripts: Set<String>,
        nameTaken: (String) -> Boolean,
        nowMs: Long,
    ): Result? {
        if (route.steps.none { it.kind != null } || !teachGoalAccepted(session.goal)) return null
        val fromModel = model?.let { ask(it, session, route) }?.let { raw ->
            val body = PersonalSkills.withoutField(SkillDrafter.stripFence(raw), "updates")
            // "successful trial run" must be checked in the model's original draft: add the provenance hints first and then check, and that sentence would be masked forever.
            if (!acceptsModel(body)) return@let null
            val caveated = ensureCaveats(body)
            caveated.takeIf { SkillDrafter.validate(caveated, toolNames, scriptTool, runnableScripts) == null }
        }
        val base = fromModel ?: assemble(session, route, "placeholder")
        val useModel = fromModel != null && SkillDrafter.validate(base, toolNames, scriptTool, runnableScripts) == null
        val md0 = if (useModel) base else assemble(session, route, "placeholder")
        if (SkillDrafter.validate(md0, toolNames, scriptTool, runnableScripts) != null) return null
        val name = freshName(session.id, nameTaken)
        val md = PersonalSkills.withField(
            PersonalSkills.withField(PersonalSkills.withName(md0, name), "source", TeachSkill.SOURCE),
            "learned_from", TeachSkill.PREFIX + session.id,
        )
        if (SkillDrafter.validate(md, toolNames, scriptTool, runnableScripts) != null) return null
        return Result(
            skill = PersonalSkill(
                name = name,
                markdown = md,
                status = SkillStatus.pending,
                learnedFrom = TeachSkill.PREFIX + session.id,
                replacesDraftOf = null,
                createdAt = nowMs,
                outcomes = emptyList(),
                source = TeachSkill.SOURCE,
            ),
            byModel = useModel,
        )
    }

    private suspend fun ask(model: ChatModel, session: TeachSession, route: TeachRoute): String? = try {
        val reply = model.complete(
            Prompts.role("teach_skill"),
            listOf(Message(Role.User, listOf(Part.Text(request(session, route))), Author.Shiina)),
            emptyList(),
        )
        reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.trim().takeIf { it.isNotEmpty() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private fun freshName(id: String, taken: (String) -> Boolean): String {
        val stem = "demo-" + id.take(8)
        if (!taken(stem)) return stem
        var n = 2
        while (taken("$stem-$n") && n < 50) n++
        return "$stem-$n"
    }

    private fun insertBefore(md: String, headingPrefix: String, line: String): String {
        val lines = md.replace("\r\n", "\n").split("\n").toMutableList()
        val at = lines.indexOfFirst { it.trimStart().startsWith("## $headingPrefix") || it.trimStart().startsWith("##$headingPrefix") }
        if (at < 0) return md.trimEnd() + "\n" + line
        lines.add(at, line)
        return lines.joinToString("\n")
    }
}

private fun plain(s: String) = s.replace('`', '\'').replace(Regex("\\s+"), " ").trim()

private fun yaml(s: String) = "\"" + plain(s).replace("\\", "\\\\").replace("\"", "'") + "\""

object TeachCodec {
    private val json = ShiinaJson.lenientKeysEncodeDefaults
    fun encode(session: TeachSession): String = json.encodeToString(TeachSession.serializer(), session)
    fun decode(text: String): TeachSession = json.decodeFromString(TeachSession.serializer(), text)
}

/** May only be placed into awaiting-confirmation; direct enabling is not allowed. */
object TeachPublish {
    fun toPending(store: PersonalSkills, id: String, skill: PersonalSkill) {
        require(skill.status == SkillStatus.pending) { "demonstrated skill must stay pending" }
        require(TeachSkill.isDemonstrated(skill)) { "not a demonstrated skill" }
        require(TeachSkill.sessionId(skill.learnedFrom) != null) { "missing teach session" }
        store.putPending(id, skill.copy(status = SkillStatus.pending))
    }
}
