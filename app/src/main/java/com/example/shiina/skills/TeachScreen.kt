package com.example.shiina.skills

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.shiina.core.learn.skills.PersonalSkill
import com.example.shiina.core.learn.skills.PersonalSkills
import com.example.shiina.core.learn.skills.SkillStatus
import com.example.shiina.core.learn.skills.SkillYaml
import com.example.shiina.core.learn.memory.SensitiveFilter
import com.example.shiina.core.learn.teach.TeachEdit
import com.example.shiina.core.learn.teach.TeachDraft
import com.example.shiina.core.learn.teach.TeachKind
import com.example.shiina.core.learn.teach.TeachObservation
import com.example.shiina.core.learn.teach.TeachPhase
import com.example.shiina.core.learn.teach.TeachReplay
import com.example.shiina.core.learn.teach.TeachRoute
import com.example.shiina.core.learn.teach.TeachSession
import com.example.shiina.core.learn.teach.TeachStep
import com.example.shiina.core.learn.teach.TeachTrace
import com.example.shiina.core.learn.teach.teachGoalAccepted
import com.example.shiina.core.learn.teach.TEACH_VAR_NAME
import com.example.shiina.core.learn.teach.teachExtractVars
import com.example.shiina.a11y.AccessibilityTeachCapture
import com.example.shiina.a11y.OverlayPlacement
import com.example.shiina.a11y.OverlayWindow
import com.example.shiina.a11y.ScreenAccessibility
import com.example.shiina.ui.theme.ShiinaTheme
import com.example.shiina.settings.SkillsRegistry
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Builds the full skill markdown for a taught (written) skill: core YAML
 * front matter (`name/display/description/source: user`, matching
 * `PersonalSkill.SOURCE_USER`) plus Target / Instructions / Example steps.
 *
 * IMP-156: the header is rendered through `SkillYaml.render` (SnakeYAML,
 * block style) instead of hand-joined `key: value` lines — colons,
 * newlines and quotes in a user title/description are escaped by the
 * YAML writer instead of breaking the header (or closing it early with
 * an injected `---` line).
 */
fun buildTaughtMarkdown(title: String, instructions: String, steps: List<String>): String {
    val cleanTitle = title.trim()
    val name = cleanTitle.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(64).trim('-')
        .ifBlank { "taught-skill" }
    val description = instructions.trim().lineSequence().firstOrNull()?.trim()?.take(160).orEmpty()
        .ifBlank { cleanTitle }
    val body = buildString {
        appendLine("## Target")
        appendLine(cleanTitle.ifBlank { "(untitled)" })
        appendLine()
        appendLine("## Instructions")
        append(instructions.trim())
        val cleanSteps = steps.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanSteps.isNotEmpty()) {
            appendLine()
            appendLine()
            appendLine("## Example steps")
            cleanSteps.forEachIndexed { i, step -> appendLine("${i + 1}. $step") }
        }
        // IMP-185: placeholders typed in a manually written skill are its
        // parameters. Name them so a later run asks for each value instead
        // of inventing one; the {{name}} text itself stays in the steps.
        val vars = (teachExtractVars(cleanTitle) + teachExtractVars(instructions) +
            cleanSteps.flatMap { teachExtractVars(it) }).distinct()
        if (vars.isNotEmpty()) {
            appendLine()
            appendLine("Parameters: " + vars.joinToString(", ") { "{{$it}}" } + " (supplied at use time; ask for any missing value)")
        }
    }.trimEnd()
    val fields = linkedMapOf<String, Any?>(
        "name" to name,
        "display" to cleanTitle.ifBlank { name },
    )
    if (description.isNotBlank()) fields["description"] = description
    fields["source"] = PersonalSkill.SOURCE_USER
    return SkillYaml.render(fields, body).trimEnd()
}

/**
 * Mount contract: `TeachRoot(onBack, onSaved)`; [onSaved] fires after a
 * successful save so the host can pop back to Skills or refresh it.
 *
 * P148, two honest paths:
 * - Manual authoring (below): title + instructions + optional example
 *   steps, saved as a full-text personal skill on trial in the real
 *   store (source=user), plus a registry row so it also shows in Device
 *   skills. Nothing is recorded.
 * - Capture once: a live accessibility observation source while the user
 *   demonstrates on screen — the host's [capture] when supplied, else the
 *   app's own accessibility service via a11y `AccessibilityTeachCapture`
 *   when it is connected. Each observation is reduced through core
 *   `TeachTrace.reduce`, the demo is folded with `TeachRoute.fold`,
 *   drafted with core `TeachDraft` (local assembly, no model), and saved
 *   as a pending draft in the same store for Approve/Reject in Skills.
 *   With no live source this section is absent rather than simulated.
 */
@Composable
fun TeachRoot(
    onBack: () -> Unit,
    onSaved: () -> Unit = {},
    capture: TeachCaptureSource? = null,
) {
    val context = LocalContext.current
    val colors = LocalShiinaColors.current
    var title by remember { mutableStateOf("") }
    var instructions by remember { mutableStateOf("") }
    var steps by remember { mutableStateOf(listOf("")) }
    var error by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf<String?>(null) }
    var showManual by remember { mutableStateOf(false) }
    // IMP-185 manual dry-run: test values for the {{name}} placeholders found
    // in the typed title/instructions/steps, and the verification report.
    var manualValues by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var manualReport by remember { mutableStateOf<TeachReplay.Report?>(null) }
    // IMP-073: system Back closes the inline manual editor instead of popping Teach.
    androidx.activity.compose.BackHandler(enabled = showManual) { showManual = false }
    val teachScope = androidx.compose.runtime.rememberCoroutineScope()
    val store = remember(context) { personalSkillsStore(context) }
    // P148: the default live source is this app's accessibility service
    // when connected (a11y/TeachCapture); a host-supplied [capture] still
    // wins, and with the service off the section stays absent below rather
    // than simulated. Recomputed on (re)entry to this screen.
    val liveCapture = remember(context) {
        AccessibilityTeachCapture().takeIf { it.isLive() }
    }
    val effectiveCapture = capture ?: liveCapture
    // No live capture source -> manual authoring is the only path: open.
    androidx.compose.runtime.LaunchedEffect(effectiveCapture == null) {
        if (effectiveCapture == null) showManual = true
    }

    PlainPage(title = "Teach Shiina", onBack = onBack) {
        if (effectiveCapture != null) {
            val pm = context.packageManager
            val launcherIntent = android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_HOME)
            val launchers = runCatching {
                pm.queryIntentActivities(launcherIntent, 0).mapNotNull { it.activityInfo?.packageName }.toSet()
            }.getOrDefault(emptySet())
            val browserIntent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com"))
            val browsers = runCatching {
                pm.queryIntentActivities(browserIntent, 0).mapNotNull { it.activityInfo?.packageName }.toSet()
            }.getOrDefault(emptySet())
            Column(
                Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(ShiinaIcons.Hand, contentDescription = null, tint = colors.ink, modifier = Modifier.size(44.dp))
                Spacer(Modifier.height(10.dp))
                Text(
                    "Teach me once",
                    style = ShiinaType.Title.copy(fontSize = androidx.compose.ui.unit.TextUnit(20f, androidx.compose.ui.unit.TextUnitType.Sp)),
                    color = colors.ink,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Do it once and Shiina watches and learns, so next time you can hand it over",
                    style = ShiinaType.Caption, color = colors.ink3, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )
            }
            Spacer(Modifier.height(16.dp))
            GroupCard {
                TeachStepRow(1, "Write down what to learn", "One sentence is enough", first = true)
                TeachStepRow(2, "Do it once as usual", "A \"Learning\" bar stays at the top; pause or end any time")
                TeachStepRow(3, "Accept it", "Shiina shows the skill it made; it is only used after you accept")
            }
            Text(
                "Worth teaching: your own way of doing things, entries buried deep in an app, " +
                    "and tasks that take several taps every time",
                style = ShiinaType.Caption, color = colors.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            TeachCaptureSection(
                store = store,
                capture = effectiveCapture,
                ownPackage = context.packageName,
                launcherPackages = launchers,
                browserPackages = browsers,
                appLabel = { pkg ->
                    runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
                },
                onSaved = { onSaved() },
            )
            Spacer(Modifier.height(12.dp))
            // Checklist #26: manual authoring is the fallback when a live
            // capture source exists — collapsed by default so the page
            // reads as one job ("Teach me once") with one escape hatch.
            GroupCard {
                ListRow(
                    title = "Write it down instead",
                    subtitle = if (showManual) "Manual authoring open — title, instructions, example steps."
                    else "Type the skill yourself instead of demonstrating it.",
                    first = true,
                    chevron = true,
                ) { showManual = !showManual }
            }
        }
        if (showManual) {
            GroupCard {
                TeachTextField("Title", title) { title = it; manualReport = null }
                Box(
                    Modifier.fillMaxWidth().padding(start = 16.dp)
                        .height(0.5.dp).background(colors.hair),
                )
                TeachTextField(
                    "Instructions", instructions, singleLine = false, minHeight = 72.dp,
                ) { instructions = it; manualReport = null }
            }
            Spacer(Modifier.height(16.dp))
            GroupLabel("Example steps")
        GroupCard {
            steps.forEachIndexed { idx, step ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "${idx + 1}.", style = ShiinaType.Body, color = colors.ink3,
                        modifier = Modifier.width(28.dp),
                    )
                    Box(Modifier.weight(1f)) {
                        BasicTextField(
                            value = step,
                            onValueChange = { v -> steps = steps.toMutableList().also { it[idx] = v }; manualReport = null },
                            singleLine = false,
                            textStyle = ShiinaType.Body.copy(color = colors.ink),
                            cursorBrush = SolidColor(colors.accent),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                                .padding(horizontal = 4.dp, vertical = 10.dp),
                            decorationBox = { inner ->
                                Box {
                                    if (step.isEmpty()) {
                                        Text(
                                            "Step ${idx + 1}",
                                            style = ShiinaType.Body, color = colors.ink3,
                                        )
                                    }
                                    inner()
                                }
                            },
                        )
                    }
                    if (steps.size > 1) {
                        Icon(
                            ShiinaIcons.Close, contentDescription = "Remove step",
                            tint = colors.ink3,
                            modifier = Modifier.clickable {
                                steps = steps.filterIndexed { i, _ -> i != idx }
                            }.padding(8.dp),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        ShiinaButton("Add a step", { steps = steps + "" }, large = false)

        // IMP-185: manual placeholders — extract every {{name}} from what was
        // typed, prompt for a test value per name, and dry-run the filled
        // text. Nothing executes; this only verifies the skill reads whole.
        val manualDeclared = remember(title, instructions, steps) {
            (teachExtractVars(title) + teachExtractVars(instructions) +
                steps.flatMap { teachExtractVars(it) }).distinct()
        }
        if (manualDeclared.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            GroupLabel("Variables · ${manualDeclared.size}")
            GroupCard {
                manualDeclared.forEach { name ->
                    var mvalue by remember(name) { mutableStateOf(manualValues[name] ?: "") }
                    BasicTextField(
                        value = mvalue,
                        onValueChange = { mvalue = it; manualValues = manualValues + (name to it); manualReport = null },
                        singleLine = true,
                        textStyle = ShiinaType.Body.copy(color = colors.ink),
                        cursorBrush = SolidColor(colors.accent),
                        modifier = Modifier.fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        decorationBox = { inner ->
                            Box {
                                if (mvalue.isEmpty()) {
                                    Text(
                                        "Test value for {{" + name + "}}",
                                        style = ShiinaType.Body, color = colors.ink3,
                                    )
                                }
                                inner()
                            }
                        },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            ShiinaButton("Test replay", {
                val text = buildTaughtMarkdown(title, instructions, steps.filter { it.isNotBlank() })
                manualReport = TeachReplay.verifyText(text, manualValues)
            }, large = false)
            manualReport?.let { report ->
                if (report.ok) {
                    Text(
                        "Dry-run passed: every variable has a test value. Nothing was executed.",
                        style = ShiinaType.Caption, color = colors.ok,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                } else {
                    Text(
                        "Still missing: " + report.missing.joinToString(", ") { "{{$it}}" } +
                            ". Fill those in to pass the dry-run.",
                        style = ShiinaType.Caption, color = colors.warn,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                Text(
                    "Filled preview:",
                    style = ShiinaType.Caption, color = colors.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                Text(
                    report.lines.joinToString("\n"),
                    style = ShiinaType.Caption, color = colors.ink2,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
        }

        if (error != null) {
            Text(
                error!!, style = ShiinaType.Caption, color = colors.bad,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        if (saved != null) {
            Text(
                "Saved \"$saved\" as a skill pending review. Open Skills to review it.",
                style = ShiinaType.Caption, color = colors.ok,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        Spacer(Modifier.height(16.dp))
        ShiinaButton("Save as skill", {
            if (title.isBlank()) {
                error = "Give the skill a title first."
            } else if (instructions.isBlank()) {
                error = "Write the instructions first."
            } else {
                error = null
                val name = title.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
                    .take(64).trim('-').ifBlank { "taught-skill" }
                val markdown = buildTaughtMarkdown(title, instructions, steps.filter { it.isNotBlank() })
                val description = instructions.trim().lineSequence().firstOrNull()?.trim().orEmpty()
                teachScope.launch(Dispatchers.IO) {
                    val stored = runCatching {
                        store.put(
                            PersonalSkill(
                                name = name, markdown = PersonalSkills.withName(markdown, name),
                                status = SkillStatus.trial, learnedFrom = null, replacesDraftOf = null,
                                createdAt = System.currentTimeMillis(), outcomes = emptyList(),
                                source = PersonalSkill.SOURCE_USER,
                            )
                        )
                        store.get(name)?.markdown == PersonalSkills.withName(markdown, name)
                    }.getOrDefault(false)
                    val entry = runCatching { SkillsRegistry.add(context, name, description) }.getOrNull()
                    withContext(Dispatchers.Main) {
                        saved = if (stored) name else null
                        if (!stored) error = "That skill could not be saved in full on this device."
                        if (stored || entry != null) onSaved()
                    }
                }
            }
        }, large = false)
        }
    }
}

@Composable
private fun TeachTextField(
    placeholder: String,
    value: String,
    singleLine: Boolean = true,
    minHeight: Dp = 48.dp,
    onChange: (String) -> Unit,
) {
    val colors = LocalShiinaColors.current
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = singleLine,
        textStyle = ShiinaType.Body.copy(color = colors.ink),
        cursorBrush = SolidColor(colors.accent),
        modifier = Modifier.fillMaxWidth().heightIn(min = minHeight)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) {
                    Text(placeholder, style = ShiinaType.Body, color = colors.ink3)
                }
                inner()
            }
        },
    )
}

// ----------------------------------------------------------------------
// P148 capture-once: demonstrate on screen, save the demo as a skill.
// The host supplies [TeachCaptureSource] (live observations from the
// accessibility service); core TeachTrace/TeachRoute/TeachDraft do the
// folding and drafting. No source = section absent, never simulated.

/** Live demo observations while the user performs the task on screen. */
interface TeachCaptureSource {
    /** Emits observations until cancelled (collection stops when the demo ends). */
    suspend fun observe(collect: (TeachObservation) -> Unit)
}

@Composable
fun TeachCaptureSection(
    store: com.example.shiina.core.learn.skills.PersonalSkills,
    capture: TeachCaptureSource,
    ownPackage: String,
    launcherPackages: Set<String>,
    browserPackages: Set<String>,
    appLabel: (String) -> String,
    onSaved: () -> Unit = {},
) {
    val colors = LocalShiinaColors.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var goal by remember { mutableStateOf("") }
    var session by remember { mutableStateOf<TeachSession?>(null) }
    var recording by remember { mutableStateOf(false) }
    // IMP-147: the observe collector — cancelled on finish/dispose so it
    // never leaks past the review screen.
    var captureJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // Keyed on Unit + rememberUpdatedState (like the pill below): keying
    // the effect on the job itself ran onDispose on every relaunch and
    // could cancel the just-started collector; this cancels only on
    // real disposal, reading the latest job.
    val latestCaptureJob = androidx.compose.runtime.rememberUpdatedState(captureJob)
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { latestCaptureJob.value?.cancel() }
    }
    // IMP-061: floating recording pill state. The accessibility service
    // that OverlayHost draws through is the same one TeachCapture
    // observes through (TYPE_ACCESSIBILITY_OVERLAY needs no
    // draw-over-apps permission and no extra service); when it is not
    // connected there is simply no pill, never a simulated one.
    var pillWindow by remember { mutableStateOf<OverlayWindow?>(null) }
    val pillSteps = remember { mutableStateOf(0) }
    val pillPaused = remember { mutableStateOf(false) }

    // IMP-061: dispose/cancel of this section always removes the pill.
    val latestPill = androidx.compose.runtime.rememberUpdatedState(pillWindow)
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            latestPill.value?.close()
        }
    }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf<com.example.shiina.core.learn.skills.PersonalSkill?>(null) }
    var draftId by remember { mutableStateOf<String?>(null) }

    // IMP-101: pause/resume — pause cancels the collector (steps kept) and
    // moves the session to the core Paused phase (collects() gates redraws);
    // resume restarts it against the same session in the Recording phase.
    var paused by remember { mutableStateOf(false) }
    var annotations by remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    // IMP-101: the annotation just typed that core refused as sensitive, so
    // the row can say why instead of dropping the note silently at save.
    var noteWarning by remember { mutableStateOf<String?>(null) }
    // IMP-185: per-step variable names (keyed by TeachStep.id, never by
    // display position, so deleting a step cannot shift a name onto its
    // neighbour) + dry-run test values/report.
    var varNames by remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    var replayValues by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var replayReport by remember { mutableStateOf<TeachReplay.Report?>(null) }
    // IMP-185: two-phase save. Finish only moves to Reviewing and shows the
    // per-step review (variable fields, annotate, delete) plus the dry-run
    // section; the draft is created and stored only when the user taps
    // "Save as skill" after reviewing. [reviewing] gates that phase.
    var reviewing by remember { mutableStateOf(false) }

    fun pauseCapture() {
        paused = true
        pillPaused.value = true
        captureJob?.cancel()
        captureJob = null
        // Core phase tracks the UI flag so a persisted/paused session reads
        // as Paused (not Recording) and reduce() refuses late events.
        session = session?.copy(phase = TeachPhase.Paused) ?: return
    }

    fun finish() {
        // IMP-061: the pill lives only while recording; finish removes it.
        pillWindow?.close()
        pillWindow = null
        pillSteps.value = 0
        pillPaused.value = false
        // IMP-147: stop observing — the old fire-and-forget launch leaked
        // the collector past the review screen and kept mutating state.
        captureJob?.cancel()
        captureJob = null
        val current = session ?: return
        recording = false
        paused = false
        // IMP-185: phase 1 only — stop collecting and open the review. No
        // draft is folded or stored here, so variable names and annotations
        // typed afterwards (and any step deletions) are what save() uses.
        // Seeding varNames from already-marked steps writes back what a
        // resumed demo left, keyed by step id.
        varNames = current.steps.mapNotNull { s -> s.varName?.let { s.id to it } }.toMap()
        replayReport = null
        reviewing = true
        session = current.copy(phase = TeachPhase.Reviewing)
        notice = "Review the steps below. Mark typed steps with a variable name, check the dry-run, then tap Save as skill."
    }

    fun resumeCapture() {
        paused = false
        pillPaused.value = false
        // IMP-061: if the pill was unavailable at start (no service then),
        // try once more on resume; still best-effort, never simulated.
        if (pillWindow == null) {
            val svc = ScreenAccessibility.instance.value
            if (svc != null) {
                val host = svc.overlays()
                val topInset = host.area().insetTop + (8 * svc.resources.displayMetrics.density).toInt()
                pillWindow = host.open(
                    OverlayPlacement(android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL, y = topInset),
                ) {
                    ShiinaTheme {
                        val pColors = LocalShiinaColors.current
                        androidx.compose.material3.Surface(
                            shape = RoundedCornerShape(50),
                            color = pColors.surface,
                            border = androidx.compose.foundation.BorderStroke(1.dp, pColors.hair),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    if (pillPaused.value) "Paused \u00b7 ${pillSteps.value} step(s)" else "Recording \u00b7 ${pillSteps.value} step(s)",
                                    style = ShiinaType.Label, color = pColors.ink,
                                )
                                Text(
                                    if (pillPaused.value) "Resume" else "Pause",
                                    style = ShiinaType.Label, color = pColors.accent,
                                    modifier = Modifier.clickable {
                                        if (pillPaused.value) resumeCapture() else pauseCapture()
                                    }.padding(horizontal = 4.dp, vertical = 2.dp),
                                )
                                Text(
                                    "Finish",
                                    style = ShiinaType.Label, color = pColors.accent,
                                    modifier = Modifier.clickable { finish() }.padding(horizontal = 4.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        val current = session ?: return
        session = current.copy(phase = TeachPhase.Recording)
        captureJob?.cancel()
        captureJob = scope.launch(Dispatchers.IO) {
            runCatching {
                capture.observe { obs ->
                    val s2 = session ?: return@observe
                    val reduced = TeachTrace.reduce(s2, obs, ownPackage)
                    session = reduced
                    // IMP-061: keep the floating pill's count in step.
                    pillSteps.value = reduced.steps.size
                }
            }
        }
    }

    fun start() {
        if (!teachGoalAccepted(goal)) {
            notice = "Say what you want Shiina to learn first (at least 2 characters)."
            return
        }
        notice = null; draft = null; draftId = null
        reviewing = false
        annotations = emptyMap()
        varNames = emptyMap()
        replayValues = emptyMap()
        replayReport = null
        paused = false
        val id = java.util.UUID.randomUUID().toString().replace("-", "").take(32)
        session = TeachSession(id = id, goal = goal.trim(), phase = TeachPhase.Recording)
        recording = true
        pillSteps.value = 0
        pillPaused.value = false
        // IMP-061: open the floating pill now that recording is active. It
        // is shown only while recording (closed by finish() above and by
        // the DisposableEffect below on dispose/cancel). A null service
        // or a refused window means no pill — recording continues in-page.
        val pillService = ScreenAccessibility.instance.value
        if (pillService != null && pillWindow == null) {
            val host = pillService.overlays()
            val area = host.area()
            val density = pillService.resources.displayMetrics.density
            val topInset = area.insetTop + (8 * density).toInt()
            pillWindow = host.open(
                OverlayPlacement(android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL, y = topInset),
            ) {
                ShiinaTheme {
                    val pColors = LocalShiinaColors.current
                    androidx.compose.material3.Surface(
                        shape = RoundedCornerShape(50),
                        color = pColors.surface,
                        border = androidx.compose.foundation.BorderStroke(1.dp, pColors.hair),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (pillPaused.value) "Paused \u00b7 ${pillSteps.value} step(s)" else "Recording \u00b7 ${pillSteps.value} step(s)",
                                style = ShiinaType.Label, color = pColors.ink,
                            )
                            Text(
                                if (pillPaused.value) "Resume" else "Pause",
                                style = ShiinaType.Label, color = pColors.accent,
                                modifier = Modifier.clickable {
                                    if (pillPaused.value) resumeCapture() else pauseCapture()
                                }.padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                            Text(
                                "Finish",
                                style = ShiinaType.Label, color = pColors.accent,
                                modifier = Modifier.clickable { finish() }.padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }
        }
        captureJob?.cancel()
        captureJob = scope.launch(Dispatchers.IO) {
            runCatching {
                capture.observe { obs ->
                    val current = session ?: return@observe
                    val reduced = TeachTrace.reduce(current, obs, ownPackage)
                    session = reduced
                    // IMP-061: keep the floating pill's count in step.
                    pillSteps.value = reduced.steps.size
                }
            }
        }
    }

    fun save() {
        val current = session ?: return
        busy = true
        scope.launch(Dispatchers.IO) {
            // IMP-185: fold per-step variable markers (by step id) and
            // annotations into the reviewed session before drafting, so the
            // saved skill carries both. A sensitive note is refused by
            // TeachTrace.annotate and simply not folded.
            var done = current.copy(phase = TeachPhase.Reviewing)
            done = varNames.entries.fold(done) { acc, (stepId, name) ->
                (TeachTrace.setVariable(acc, stepId, name) as? TeachEdit.Ok)?.session ?: acc
            }
            done = annotations.entries.fold(done) { acc, (stepId, note) ->
                (TeachTrace.annotate(acc, stepId, note, null) as? TeachEdit.Ok)?.session ?: acc
            }
            // IMP-101: only mirror the accepted notes back into `annotations`;
            // a sensitive note the core refused is dropped from the map (the
            // row already warned while typing) instead of lingering as saved.
            annotations = done.steps.mapNotNull { s ->
                s.correction?.let { s.id to it } ?: s.explanation?.let { s.id to it }
            }.toMap()
            replayReport = null
            val route = TeachRoute.fold(done.steps, launcherPackages, browserPackages, appLabel)
            val result = if (route.steps.any { it.kind != null }) {
                TeachDraft.draft(
                    session = done, route = route, model = null,
                    toolNames = com.example.shiina.core.assembly.knownToolNames(),
                    scriptTool = com.example.shiina.core.assembly.knownTools().nameOf(com.example.shiina.core.tool.Verb.RunBundledScript),
                    runnableScripts = emptySet(),
                    nameTaken = { name -> store.get(name) != null },
                    nowMs = System.currentTimeMillis(),
                )
            } else null
            withContext(Dispatchers.Main) {
                busy = false
                session = done
                if (result == null) {
                    notice = "No usable steps were captured. Demonstrate the taps yourself, then finish again."
                } else {
                    val id = java.util.UUID.randomUUID().toString()
                    runCatching { store.putPending(id, result.skill) }
                    draft = result.skill; draftId = id
                    reviewing = false
                    notice = "Draft saved for your approval in Skills."
                    onSaved()
                }
            }
        }
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("What to learn", style = ShiinaType.Caption, color = colors.ink3)
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(28.dp)).background(colors.surface)
                .padding(horizontal = 18.dp, vertical = 14.dp),
        ) {
            BasicTextField(
                value = goal, onValueChange = { goal = it }, singleLine = true,
                textStyle = ShiinaType.Body.copy(color = colors.ink),
                cursorBrush = SolidColor(colors.accent),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner ->
                    if (goal.isEmpty()) {
                        Text(
                            "e.g. clock in on the attendance app every morning",
                            style = ShiinaType.Body, color = colors.ink3,
                        )
                    }
                    inner()
                },
            )
        }
        val live = session
        Text(
            when {
                busy -> "Saving the demo…"
                recording -> "Recording… ${live?.steps?.size ?: 0} step(s) so far"
                reviewing -> "Reviewing — ${live?.steps?.size ?: 0} step(s). Mark variables, run the dry-run, then Save as skill."
                draft != null -> "Draft: ${draft!!.name} — approve or reject it in Skills."
                else -> "Not recording."
            },
            style = ShiinaType.Caption, color = colors.ink2, modifier = Modifier.padding(vertical = 4.dp),
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(ShiinaIcons.Shield, contentDescription = null, tint = colors.ink3, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                "Only what happens on this phone is read. Passwords, verification codes and payment details are not recorded.",
                style = ShiinaType.Caption, color = colors.ink3,
            )
        }
        Spacer(Modifier.height(12.dp))
        if (recording) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ShiinaButton("Finish demonstration", { finish() }, enabled = !busy, modifier = Modifier.weight(1f))
                if (paused) {
                    ShiinaButton("Resume", { resumeCapture() }, enabled = !busy, large = false)
                } else {
                    ShiinaButton("Pause", { pauseCapture() }, enabled = !busy, large = false)
                }
            }
        } else if (reviewing) {
            ShiinaButton("Save as skill", { save() }, enabled = !busy)
        } else {
            ShiinaButton("Start demonstration", { start() }, enabled = !busy)
        }
        val liveSteps = live?.steps.orEmpty()
        val shown = liveSteps.takeLast(8)
        // IMP-061: number from the first shown step, 1-based, never
        // negative: (liveSteps.size - shown.size) + i + 1. The old
        // `size - 7 + i` went negative below 8 steps.
        val firstShownIndex = liveSteps.size - shown.size
        shown.forEachIndexed { i, step ->
            val absIndex = firstShownIndex + i + 1
            Column(Modifier.padding(top = 2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "$absIndex. ${teachStepLine(step)}",
                        style = ShiinaType.Caption, color = colors.ink2,
                        modifier = Modifier.weight(1f),
                    )
                    // IMP-101: per-step Delete via the core editor (removes
                    // the step from the session the draft folds from, clears
                    // its annotation, and renumbers) instead of a raw copy.
                    if (!recording) {
                        Text(
                            "Delete", style = ShiinaType.Caption, color = colors.bad,
                            modifier = Modifier.size(48.dp).clickable(role = androidx.compose.ui.semantics.Role.Button) {
                                val current = session ?: return@clickable
                                val removed = (TeachTrace.remove(current, step.id) as? TeachEdit.Ok)?.session
                                    ?: current.copy(steps = current.steps.filter { it.id != step.id })
                                session = removed
                                annotations = annotations - step.id
                                varNames = varNames.filterKeys { it != step.id }
                                replayReport = null
                            },
                        )
                    }
                }
                // IMP-185: mark a typed step as a {{variable}} input. Keyed by
                // step.id (remembered on it too), so deletions cannot shift a
                // name onto a neighbouring step. A sensitive step's text was
                // never saved, so its field is disabled with an explanation.
                if (!recording && step.kind == TeachKind.Type) {
                    if (step.sensitiveOmitted) {
                        Text(
                            "Typed text was not saved, so this step cannot become a variable.",
                            style = ShiinaType.Caption, color = colors.ink3,
                            modifier = Modifier.padding(start = 18.dp, top = 2.dp),
                        )
                    } else {
                        var vname by remember(step.id) { mutableStateOf(varNames[step.id] ?: step.varName ?: "") }
                        BasicTextField(
                            cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.accent),
                            value = vname,
                            onValueChange = { v ->
                                vname = v
                                varNames = varNames + (step.id to v)
                                replayReport = null
                            },
                            singleLine = true,
                            textStyle = ShiinaType.Caption.copy(color = colors.ink3),
                            decorationBox = { inner ->
                                Box {
                                    if (vname.isEmpty()) Text("Variable name, e.g. query", style = ShiinaType.Caption, color = colors.ink3)
                                    inner()
                                }
                            },
                            modifier = Modifier.fillMaxWidth().padding(start = 18.dp, top = 2.dp),
                        )
                        val cleaned = vname.trim().lowercase()
                        if (cleaned.isNotEmpty() && !TEACH_VAR_NAME.matches(cleaned)) {
                            Text(
                                "Use letters, digits and underscores, starting with a letter (e.g. query).",
                                style = ShiinaType.Caption, color = colors.bad,
                                modifier = Modifier.padding(start = 18.dp, top = 2.dp),
                            )
                        }
                    }
                }
                if (!recording && step.varName != null && varNames[step.id].isNullOrBlank()) {
                    Text(
                        "Parameter {{" + step.varName + "}}",
                        style = ShiinaType.Caption, color = colors.accent,
                        modifier = Modifier.padding(start = 18.dp, top = 2.dp),
                    )
                }
                if (!recording) {
                    // IMP-101: initialise from the persisted core note too, so
                    // an annotation saved on a prior review shows on reopen.
                    var note by remember(step.id) {
                        mutableStateOf(annotations[step.id] ?: step.correction ?: step.explanation ?: "")
                    }
                    BasicTextField(
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.accent),
                        value = note,
                        onValueChange = { i ->
                            note = i
                            val trimmed = i.trim()
                            // IMP-101: give immediate feedback for a note the
                            // core gate would refuse at save time.
                            noteWarning = if (trimmed.isNotEmpty() && SensitiveFilter.hit(trimmed) != null) {
                                "That note looks like a secret or personal detail — it won't be saved with the skill."
                            } else null
                            annotations = if (trimmed.isEmpty()) annotations - step.id else annotations + (step.id to trimmed)
                        },
                        singleLine = true,
                        textStyle = ShiinaType.Caption.copy(color = colors.ink3),
                        decorationBox = { inner ->
                            Box {
                                if (note.isEmpty()) Text("Annotate step…", style = ShiinaType.Caption, color = colors.ink3)
                                inner()
                            }
                        },
                        modifier = Modifier.fillMaxWidth().padding(start = 18.dp, top = 2.dp),
                    )
                    noteWarning?.let { w ->
                        Text(w, style = ShiinaType.Caption, color = colors.bad, modifier = Modifier.padding(start = 18.dp, top = 2.dp))
                    }
                }
            }
        }
        // IMP-185: dry-run replay verification — substitute test values,
        // execute nothing, and report what is still missing. Shown whenever
        // there are captured steps (not only after a committed varName), so
        // the user can see the prompt list from the fields currently typed.
        if (!recording && liveSteps.isNotEmpty()) {
            val declared = remember(liveSteps, varNames) {
                val typed = liveSteps.mapNotNull { s ->
                    // An explicit field entry (even blank/invalid) overrides the persisted marker,
                    // so clearing a name removes {{name}} from the dry-run preview immediately.
                    if (s.id in varNames) {
                        varNames[s.id]?.trim()?.lowercase()?.takeIf { TEACH_VAR_NAME.matches(it) }
                    } else {
                        s.varName?.trim()?.lowercase()?.takeIf { TEACH_VAR_NAME.matches(it) }
                    }
                }
                val fromText = liveSteps.flatMap { teachExtractVars(teachStepLine(it)) }
                (typed + fromText).distinct()
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "Dry-run replay (nothing is executed)",
                style = ShiinaType.Caption, color = colors.ink,
                modifier = Modifier.padding(start = 18.dp, top = 4.dp),
            )
            if (declared.isEmpty()) {
                Text(
                    "No variables yet. Mark a typed step with a name like query and it will be asked for at run time.",
                    style = ShiinaType.Caption, color = colors.ink3,
                    modifier = Modifier.padding(start = 18.dp, top = 2.dp),
                )
            }
            declared.forEach { name ->
                var value by remember(name) { mutableStateOf(replayValues[name] ?: "") }
                BasicTextField(
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.accent),
                    value = value,
                    onValueChange = { value = it; replayValues = replayValues + (name to it); replayReport = null },
                    singleLine = true,
                    textStyle = ShiinaType.Caption.copy(color = colors.ink3),
                    decorationBox = { inner ->
                        Box {
                            if (value.isEmpty()) Text("Test value for {{" + name + "}}", style = ShiinaType.Caption, color = colors.ink3)
                            inner()
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(start = 18.dp, top = 2.dp),
                )
            }
            ShiinaButton("Test replay", {
                // Apply the currently typed names (by step id) before folding,
                // so the dry-run substitutes exactly what Save as skill would.
                var reviewed = live?.copy(phase = TeachPhase.Reviewing) ?: return@ShiinaButton
                reviewed = varNames.entries.fold(reviewed) { acc, (stepId, raw) ->
                    (TeachTrace.setVariable(acc, stepId, raw) as? TeachEdit.Ok)?.session ?: acc
                }
                val route = TeachRoute.fold(reviewed.steps, launcherPackages, browserPackages, appLabel)
                val reportDeclared = (TeachReplay.variables(reviewed) +
                    route.steps.flatMap { teachExtractVars(it.text) }).distinct()
                replayReport = if (route.steps.isEmpty()) {
                    TeachReplay.Report(listOf("No steps to replay yet."), reportDeclared)
                } else {
                    TeachReplay.verify(route, reportDeclared, replayValues)
                }
            }, enabled = !busy, large = false)
            replayReport?.let { report ->
                if (report.ok && report.lines.firstOrNull() != "No steps to replay yet.") {
                    Text(
                        "Dry-run passed: every variable has a test value. Nothing was executed.",
                        style = ShiinaType.Caption, color = colors.ok,
                        modifier = Modifier.padding(start = 18.dp, top = 4.dp),
                    )
                } else if (report.missing.isNotEmpty()) {
                    Text(
                        "Still missing: " + report.missing.joinToString(", ") { "{{$it}}" } +
                            ". Fill those in to pass the dry-run.",
                        style = ShiinaType.Caption, color = colors.warn,
                        modifier = Modifier.padding(start = 18.dp, top = 4.dp),
                    )
                }
                report.lines.forEach { line ->
                    Text(line, style = ShiinaType.Caption, color = colors.ink2, modifier = Modifier.padding(start = 18.dp, top = 2.dp))
                }
            }
        }
        notice?.let {
            Text(it, style = ShiinaType.Caption, color = colors.ink3, modifier = Modifier.padding(top = 6.dp))
        }
        @Suppress("UNUSED_EXPRESSION") draftId
    }
}

@Composable
private fun TeachStepRow(number: Int, title: String, subtitle: String, first: Boolean = false) {
    val colors = LocalShiinaColors.current
    Column {
        if (!first) {
            Box(
                Modifier.fillMaxWidth().padding(start = 58.dp)
                    .height(0.5.dp).background(colors.hair),
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(28.dp).clip(CircleShape).background(colors.ink),
                contentAlignment = Alignment.Center,
            ) {
                Text("$number", style = ShiinaType.BodyStrong, color = colors.surface)
            }
            Spacer(Modifier.width(14.dp))
            Column {
                Text(title, style = ShiinaType.Body, color = colors.ink)
                Text(subtitle, style = ShiinaType.Caption, color = colors.ink3)
            }
        }
    }
}

private fun teachStepLine(step: TeachStep): String = buildString {
    append(step.kind.name.lowercase())
    step.window?.let { append(" · ").append(it) }
    step.nodeName?.let { append(" · ").append(it) }
    if (step.insufficient) append(" · not enough detail to replay as coordinates")
    if (step.sensitiveOmitted) append(" · typed text not saved")
}
