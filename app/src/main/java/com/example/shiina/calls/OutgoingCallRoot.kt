package com.example.shiina.calls

import android.Manifest
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.example.shiina.remoteapp.TelecomCallPort
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

private val DIAL_KEYS = listOf(
    "1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "0", "#",
)

/** Form state for the outgoing-call screen; one holder instead of scattered states. */
private class OutgoingCallDraft {
    var number by mutableStateOf("")
    var goal by mutableStateOf("")
    var questionsText by mutableStateOf("")
    var selectedSimId by mutableStateOf<String?>(null)
    var simTick by mutableStateOf(0)
    var statusLine by mutableStateOf<String?>(null)

    val questions: List<String>
        get() = questionsText.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(8)

    fun appendKey(key: String) {
        if (number.length < 32) number += key
    }
}

/**
 * Outgoing AI call task screen (P164): goal + questions, a dial pad, the
 * real SIM list, a review line, and an [onDial] callback. This screen never
 * places a call itself — the host confirms and dials (via the core
 * PhoneCallPort adapter / Telecom), so a missing default-dialer role or
 * CALL_PHONE grant surfaces there as the honest blocker, not here as a fake
 * "calling…". The form previews that same verdict before Review via the
 * one pure evaluation ([outgoingDialEvaluation]: region-aware emergency
 * gate first, then [evaluateDial]'s number-shape/AI-brief/readiness/
 * SIM-selection order); a refusal is shown in place and never dialled.
 * [templateName] optionally pre-fills from a saved template row
 * (P168, wired by the host).
 */
@Composable
fun OutgoingCallRoot(
    onBack: () -> Unit,
    onDial: (number: String, simId: String?, goal: String, questions: List<String>) -> Unit,
    templateName: String? = null,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val appContext = context.applicationContext
    val draft = remember { OutgoingCallDraft() }

    val (sims, simError) = remember(draft.simTick) { realSimList(appContext) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        draft.simTick++
        draft.statusLine = if (granted) "Phone-state permission granted — SIM list refreshed."
        else "permission_missing: READ_PHONE_STATE — SIM list stays unavailable; the default SIM will be used if you dial."
    }
    val checklist = remember(draft.simTick) { CallStateHolder.checklist(appContext) }

    val selectedSimLabel = sims.firstOrNull { it.simId == draft.selectedSimId }?.label ?: "default SIM"
    val hasAiBrief = draft.goal.isNotBlank() || draft.questions.isNotEmpty()
    // One evaluation surface (#43 follow-up): the form previews the same
    // pure verdict the port enforces, with the region-aware emergency
    // check first (TelecomCallPort.isEmergencyNumber), then number
    // shape/AI-brief refusal/readiness/SIM selection via evaluateDial.
    // Ready means "the host may be handed the dial" — never "calling…";
    // placement is still the host's Telecom call via TelecomCallPort,
    // which re-evaluates with fresh inputs before placing anything.
    val evaluation = remember(draft.number, draft.selectedSimId, hasAiBrief, checklist, sims) {
        outgoingDialEvaluation(appContext, draft.number, draft.selectedSimId, hasAiBrief, checklist, sims.map { it.simId })
    }

    PlainPage(title = "New AI call", onBack = onBack) {
        if (templateName != null) {
            GroupCard {
                Text(
                    "Template: $templateName",
                    style = ShiinaType.Body,
                    color = c.ink,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }

        GroupLabel("Number")
        GroupCard {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                OutgoingTextField(
                    value = draft.number,
                    onValueChange = { v ->
                        draft.number = v.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
                    },
                    placeholder = "Phone number",
                    singleLine = true,
                )
            }
        }

        DialPad(onKey = draft::appendKey, onDelete = { draft.number = draft.number.dropLast(1) })

        GroupLabel("SIM")
        SimPickerCard(
            sims = sims,
            simError = simError,
            selectedSimId = draft.selectedSimId,
            onSelect = { draft.selectedSimId = it },
            onRequestPermission = {
                permissionLauncher.launch(Manifest.permission.READ_PHONE_STATE)
            },
        )

        GroupLabel("Call task")
        GroupCard {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text("Goal for this call", style = ShiinaType.Caption, color = c.ink3)
                OutgoingTextField(
                    value = draft.goal,
                    onValueChange = { draft.goal = it.take(400) },
                    placeholder = "What should Shiina achieve on this call?",
                    modifier = Modifier.padding(top = 4.dp),
                )
                Spacer(Modifier.height(12.dp))
                Text("Questions to ask (one per line, up to 8)", style = ShiinaType.Caption, color = c.ink3)
                OutgoingTextField(
                    value = draft.questionsText,
                    onValueChange = { draft.questionsText = it },
                    placeholder = "One question per line…",
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }

        GroupLabel("Review")
        ReviewCard(
            number = draft.number,
            simLabel = selectedSimLabel,
            goal = draft.goal,
            questions = draft.questions,
            evaluation = evaluation,
        )

        draft.statusLine?.let { line ->
            Text(
                line,
                style = ShiinaType.Caption,
                color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        ShiinaButton(
            text = "Review and dial",
            onClick = {
                when (evaluation) {
                    DialEvaluation.Ready -> onDial(
                        draft.number.trim(),
                        draft.selectedSimId,
                        draft.goal.trim(),
                        draft.questions,
                    )

                    is DialEvaluation.Refused -> draft.statusLine = evaluation.detail
                }
            },
            large = true,
        )
        Spacer(Modifier.height(8.dp))
        FooterNote("Dialling needs Shiina to be the default phone app with CALL_PHONE granted; if it isn't, the host reports that blocker instead of pretending the call started.")
        Spacer(Modifier.height(8.dp))
    }
}

/** Shared text field for number/goal/questions: accent cursor, placeholder only when empty. */
@Composable
private fun OutgoingTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = false,
) {
    val c = LocalShiinaColors.current
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        singleLine = singleLine,
        textStyle = ShiinaType.Body.copy(color = c.ink),
        cursorBrush = SolidColor(c.accent),
        decorationBox = { inner ->
            if (value.isEmpty()) {
                Text(placeholder, style = ShiinaType.Body, color = c.ink3)
            }
            inner()
        },
    )
}

/** Dial pad: digits append locally; DTMF tones are the pipeline's job once connected. */
@Composable
private fun DialPad(onKey: (String) -> Unit, onDelete: () -> Unit) {
    val c = LocalShiinaColors.current
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        DIAL_KEYS.chunked(3).forEach { row ->
            Row(modifier = Modifier.fillMaxWidth()) {
                row.forEach { key ->
                    Box(
                        modifier = Modifier.weight(1f).padding(4.dp).height(52.dp)
                            .clip(CircleShape).background(c.fill)
                            .clickable { onKey(key) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            key,
                            style = ShiinaType.BodyStrong.copy(
                                fontSize = androidx.compose.ui.unit.TextUnit.Unspecified,
                            ),
                            color = c.ink,
                        )
                    }
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth()) {
            Spacer(Modifier.weight(1f))
            Box(
                modifier = Modifier.padding(4.dp).heightIn(min = 48.dp).weight(1f)
                    .clip(RoundedCornerShape(22.dp))
                    .clickable(role = Role.Button) { onDelete() },
                contentAlignment = Alignment.Center,
            ) {
                Text("Delete", style = ShiinaType.Caption, color = c.ink2)
            }
            Spacer(Modifier.weight(1f))
        }
    }
}

/** Real-SIM picker, or the honest unavailable + permission-request rows. */
@Composable
private fun SimPickerCard(
    sims: List<SimOption>,
    simError: String?,
    selectedSimId: String?,
    onSelect: (String?) -> Unit,
    onRequestPermission: () -> Unit,
) {
    GroupCard {
        if (sims.isEmpty()) {
            ListRow(
                title = "SIM list unavailable",
                subtitle = simError ?: "No active subscriptions reported by the phone.",
                first = true,
                showIcon = false,
                value = "Default SIM",
                chevron = false,
            )
            ListRow(
                title = "Allow phone state to list SIMs",
                showIcon = false,
                chevron = false,
                onClick = onRequestPermission,
            )
        } else {
            ListRow(
                title = "Default SIM (system choice)",
                subtitle = if (sims.size == 1) "Only one active SIM — no choice needed."
                else "Dial without picking; the phone uses its default.",
                first = true,
                showIcon = false,
                value = if (selectedSimId == null) "Selected" else null,
                chevron = false,
                onClick = { onSelect(null) },
            )
            sims.forEach { sim ->
                ListRow(
                    title = sim.label,
                    subtitle = "SIM ${sim.simId}",
                    showIcon = false,
                    value = if (selectedSimId == sim.simId) "Selected" else null,
                    chevron = false,
                    onClick = { onSelect(sim.simId) },
                )
            }
        }
    }
}

/**
 * The form's one evaluation, in the port's refusal order (#43 follow-up):
 * the region-aware emergency check stays first — the same
 * [TelecomCallPort.isEmergencyNumber] the port's live dial calls — ahead
 * of the pure [evaluateDial] (number shape incl. its literal emergency
 * fallback, AI-brief refusal, readiness, SIM selection). Never places a
 * call; the host still re-evaluates inside [TelecomCallPort.dial].
 */
internal fun outgoingDialEvaluation(
    context: Context,
    number: String,
    simId: String?,
    hasAiBrief: Boolean,
    checklist: CallStateHolder.Checklist,
    knownSimIds: List<String>,
): DialEvaluation {
    if (TelecomCallPort.isEmergencyNumber(context, number)) {
        return DialEvaluation.Refused(DialBlocker.EMERGENCY)
    }
    return evaluateDial(number, simId, hasAiBrief, checklist, knownSimIds)
}

/** Review summary (dial target + via-SIM line) and the one evaluation verdict. */
@Composable
private fun ReviewCard(
    number: String,
    simLabel: String,
    goal: String,
    questions: List<String>,
    evaluation: DialEvaluation,
) {
    GroupCard {
        ListRow(
            title = "Dial $number",
            subtitle = buildString {
                append("via ").append(simLabel)
                if (goal.isNotBlank()) append(" · goal: ").append(goal.trim().take(120))
                if (questions.isNotEmpty()) append(" · ${questions.size} question(s)")
            },
            first = true,
            showIcon = false,
            chevron = false,
        )
        ListRow(
            title = "Dialling check",
            // One row, one verdict (#43 follow-up): the same pure
            // evaluateDial result the port enforces. Ready still means
            // "hand to the host after Review" — this is never a
            // fabricated connection; readiness detail stays visible when
            // the phone is not ready, exactly as the port will refuse.
            subtitle = when (evaluation) {
                DialEvaluation.Ready ->
                    "Ready — the host confirms and dials after Review; this is not proof of connection."
                is DialEvaluation.Refused -> evaluation.detail
            },
            showIcon = false,
            value = when (evaluation) {
                DialEvaluation.Ready -> "Ready"
                is DialEvaluation.Refused -> when (evaluation.blocker) {
                    DialBlocker.NOT_READY -> "Not ready"
                    DialBlocker.EMERGENCY -> "Emergency"
                    DialBlocker.AI_BRIEF_NOT_WIRED -> "AI brief not wired"
                    DialBlocker.EMPTY_NUMBER, DialBlocker.TOO_SHORT -> "Enter number"
                    else -> "Cannot dial"
                }
            },
            chevron = false,
        )
    }
}
