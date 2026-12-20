package com.example.shiina.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.StatusPill
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType

/**
 * A13: state-bound entry to the read-only "How it went" page. Reads the
 * task's real run events/state snapshots (ChatState.runEvents/runState —
 * the A17 consumers) through [buildTimeline] and renders [HowItWentPage].
 * "See how it went ›" (WorkBlock) routes here; "See process ›" routes to
 * the live RunDetailPage instead.
 */
@Composable
fun HowItWentRoute(state: ChatState, taskId: String, onBack: () -> Unit) {
    val events by state.runEventsFlow(taskId).collectAsState()
    val taskState by state.runStateFlow(taskId).collectAsState()
    val tools = remember { com.example.shiina.ui.ToolLabels() }
    val (header, steps) = remember(events, taskState) { buildTimeline(events, taskState, toolLabel = tools::label) }
    HowItWentPage(header = header, steps = steps, onBack = onBack)
}

/**
 * Read-only "How it went" page for one run. Layout copied from Shiina's
 * `RunTimelineScreen`: result summary card, criteria card, collapsed
 * "More details" card, then the step list. Shiina has no run-record
 * export/share, trace or screenshots, so none of Shiina's are shown, and
 * `said` is plain text (Shiina rendered it as Markdown).
 */
@Composable
fun HowItWentPage(header: TimelineHeader, steps: List<TimelineStep>, onBack: () -> Unit) {
    val c = LocalShiinaColors.current
    var more by rememberSaveable { mutableStateOf(false) }
    PlainPage(title = "How it went", onBack = onBack) {
        // Result summary: status circle + status + goal, divider, 3 stats.
        GroupCard {
            val (bg, fg) = when (header.outcomeTone) {
                TimelineOutcomeTone.Ok -> c.okSoft to c.ok
                TimelineOutcomeTone.Warn -> c.warnSoft to c.warn
                TimelineOutcomeTone.Bad -> c.badSoft to c.bad
                TimelineOutcomeTone.Neutral -> c.neutralSoft to c.ink
            }
            val icon = when (header.outcomeTone) {
                TimelineOutcomeTone.Ok -> ShiinaIcons.Check
                TimelineOutcomeTone.Bad -> ShiinaIcons.Close
                else -> ShiinaIcons.Info
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    Modifier.size(36.dp).clip(CircleShape).background(bg),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(20.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(header.statusLabel, style = ShiinaType.BodyStrong, color = c.ink)
                    if (header.goal.isNotBlank()) {
                        Text(
                            header.goal,
                            Modifier.padding(top = 2.dp),
                            style = ShiinaType.Caption,
                            color = c.ink3,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(c.hair))
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                SummaryStat("Time taken", header.durationLabel ?: "—")
                SummaryStat("Steps", steps.size.toString())
                SummaryStat("Token", tokensLabel(header.tokensUsed))
            }
        }

        // What counts as done (only when the run recorded criteria).
        if (header.criteria.isNotEmpty()) {
            GroupCard {
                Column(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 13.dp, bottom = 13.dp),
                ) {
                    val ids = header.confirmedIds
                    Text(
                        if (ids == null) "What counts as done"
                        else "Confirmed goals: ${ids.size}/${header.criteria.size}",
                        style = ShiinaType.Label,
                        color = c.ink3,
                    )
                    header.criteria.forEachIndexed { i, text ->
                        Text(
                            if (ids != null) "${if (i + 1 in ids) "✓" else "○"}  $text"
                            else if (header.criteria.size > 1) "${i + 1}. $text"
                            else text,
                            Modifier.padding(top = 4.dp),
                            style = ShiinaType.Caption,
                            color = c.ink2,
                        )
                    }
                }
            }
        }

        // Technical details, collapsed: model calls, check verdict, memory used.
        GroupCard {
            ListRow(
                title = "More details",
                value = if (more) "Collapse" else "Expand",
                first = true,
                onClick = { more = !more },
            )
            if (more) {
                ListRow(title = "Model calls", value = timesLabel(header.modelCalls), chevron = false)
                header.verdict?.let { verdict ->
                    ListRow(title = "Check", value = verdict, chevron = false)
                }
                if (header.usedMemory.isNotEmpty()) {
                    ListRow(
                        title = "Memory used",
                        value = itemsLabel(header.usedMemory.size),
                        chevron = false,
                    )
                    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
                        header.usedMemory.forEach { memory ->
                            Text(
                                "· $memory",
                                Modifier.padding(top = 3.dp),
                                style = ShiinaType.Hint,
                                color = c.ink2,
                            )
                        }
                    }
                }
            }
        }

        if (steps.isNotEmpty()) {
            GroupLabel(if (steps.size == 1) "1 step" else "${steps.size} steps")
            GroupCard {
                Column(Modifier.padding(start = 16.dp)) {
                    steps.forEachIndexed { i, s ->
                        TimelineStepRow(s, first = i == 0)
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.SummaryStat(label: String, value: String) {
    val c = LocalShiinaColors.current
    Column(Modifier.weight(1f)) {
        Text(label, style = ShiinaType.Hint, color = c.ink3)
        Text(
            value,
            Modifier.padding(top = 2.dp),
            style = ShiinaType.BodyStrong,
            color = c.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TimelineStepRow(s: TimelineStep, first: Boolean) {
    val c = LocalShiinaColors.current
    var open by rememberSaveable(s.step) { mutableStateOf(false) }
    val hasMore = s.said.isNotEmpty() || s.activities.isNotEmpty()
    // Result pill only when it says something the title does not (Shiina's showResult).
    val showResult = s.resultLabel != null && s.resultLabel != s.title
    Column {
        if (!first) {
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(c.hair))
        }
        Column(
            modifier = Modifier.fillMaxWidth()
                .then(if (hasMore) Modifier.clickable { open = !open } else Modifier)
                .padding(top = 11.dp, bottom = 11.dp, end = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Step ${s.step}", style = ShiinaType.Label, color = c.ink3)
                Text(
                    s.title,
                    Modifier.weight(1f).padding(start = 8.dp),
                    style = ShiinaType.Body,
                    color = c.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (showResult) {
                    val tone = when {
                        s.failed -> ValueTone.Bad
                        s.resultLabel == "Worked" -> ValueTone.Ok
                        else -> ValueTone.Plain
                    }
                    Box(Modifier.padding(start = 8.dp).widthIn(max = 120.dp)) {
                        StatusPill(s.resultLabel!!, tone = tone)
                    }
                }
                if (hasMore) {
                    Icon(
                        ShiinaIcons.ChevronRight,
                        contentDescription = null,
                        tint = c.ink3,
                        modifier = Modifier.size(16.dp).padding(start = 2.dp),
                    )
                }
            }
            Text(
                s.timingLabel,
                Modifier.padding(top = 2.dp),
                style = ShiinaType.Hint,
                color = c.ink3,
            )
            if (open && hasMore) {
                if (s.said.isNotEmpty()) {
                    MarkdownText(
                        s.said,
                        modifier = Modifier.padding(top = 9.dp),
                    )
                }
                s.activities.forEach { activity ->
                    Text(
                        activity,
                        Modifier.padding(top = 3.dp),
                        style = ShiinaType.Caption,
                        color = c.ink2,
                    )
                }
            }
        }
    }
}

private fun timesLabel(n: Int) = if (n == 1) "1 time" else "$n times"

private fun itemsLabel(n: Int) = if (n == 1) "1 item" else "$n items"
