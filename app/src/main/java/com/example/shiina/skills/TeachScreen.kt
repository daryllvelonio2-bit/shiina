package com.example.shiina.skills

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.core.learn.skills.PersonalSkill
import com.example.shiina.settings.SkillsRegistry
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * Builds the full skill markdown for a taught (written) skill: core YAML
 * front matter (`name/display/description/source: user`, matching
 * `PersonalSkill.SOURCE_USER`) plus Target / Instructions / Example steps.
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
    }.trimEnd()
    return buildString {
        appendLine("---")
        appendLine("name: $name")
        appendLine("display: ${cleanTitle.ifBlank { name }}")
        if (description.isNotBlank()) appendLine("description: $description")
        appendLine("source: ${PersonalSkill.SOURCE_USER}")
        appendLine("---")
        appendLine()
        append(body)
    }.trimEnd()
}

/**
 * Mount contract (agent 1): the `Route.Teach` branch mounts
 * `TeachRoot(onBack, onSaved)` (replacing today's `FeaturePage("Teach Shiina")`
 * placeholder). [onSaved] fires after a successful registry write so the
 * host can pop back to Skills or refresh it.
 *
 * P148 is capture-once manual authoring: title + instructions + optional
 * editable example steps, labelled honestly as writing instructions. The
 * core Teach model (`TeachSession`/`TeachStep`, `TeachDraft`) describes
 * recorded demonstrations assembled into pending drafts via a
 * `PersonalSkills` store; no such app store exists, and no recording is
 * simulated here. Save path (REPORT): `SkillsRegistry.add(name, description)`
 * — name derived from the title, description = first instruction line —
 * the same registry path as import, marking the skill pending review.
 */
@Composable
fun TeachRoot(onBack: () -> Unit, onSaved: () -> Unit = {}) {
    val context = LocalContext.current
    val colors = LocalShiinaColors.current
    var title by remember { mutableStateOf("") }
    var instructions by remember { mutableStateOf("") }
    var steps by remember { mutableStateOf(listOf("")) }
    var error by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf<String?>(null) }

    PlainPage(title = "Teach Shiina", onBack = onBack) {
        Text(
            "Write down instructions for something you want Shiina to do the same way next time. " +
                "This is manual authoring — nothing is recorded.",
            style = ShiinaType.Caption, color = colors.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        GroupCard {
            SkillTextField("Title", title) { title = it }
            SkillTextField("Instructions", instructions, singleLine = false) { instructions = it }
        }
        Spacer(Modifier.height(12.dp))
        GroupLabel("Example steps (optional)")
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
                            onValueChange = { v -> steps = steps.toMutableList().also { it[idx] = v } },
                            singleLine = false,
                            textStyle = ShiinaType.Body.copy(color = colors.ink),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                                .clip(RoundedCornerShape(10.dp)).background(colors.fill)
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                        )
                    }
                    if (steps.size > 1) {
                        Icon(
                            Icons.Filled.Close, contentDescription = "Remove step",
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

        Spacer(Modifier.height(8.dp))
        val previewMarkdown = buildTaughtMarkdown(title, instructions, steps.filter { it.isNotBlank() })
        GroupLabel("Preview")
        SkillReadingView(
            previewMarkdown,
            Modifier.fillMaxWidth().heightIn(max = 260.dp).padding(horizontal = 4.dp),
        )

        Spacer(Modifier.height(12.dp))
        ShiinaButton("Save as skill", {
            if (title.isBlank()) {
                error = "Give the skill a title first."
            } else if (instructions.isBlank()) {
                error = "Write the instructions first."
            } else {
                error = null
                val name = title.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
                val entry = SkillsRegistry.add(
                    context,
                    name,
                    instructions.trim().lineSequence().firstOrNull()?.trim().orEmpty(),
                )
                saved = entry?.name ?: name
                if (entry != null) onSaved()
            }
        }, large = false)
        FooterNote(
            "Saved through SkillsRegistry as a pending-review skill (name + description). " +
                "Full instruction bodies need a body store in the registry."
        )
    }
}
