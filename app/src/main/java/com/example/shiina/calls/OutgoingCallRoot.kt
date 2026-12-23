package com.example.shiina.calls

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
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
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * One real SIM as read from [SubscriptionManager] (P164). [simId] is the
 * subscription id string the core dial tool accepts as `simId`; carrier/name
 * come straight from the subscription record.
 */
data class SimOption(
    val simId: String,
    val label: String,
    val carrier: String = "",
)

/**
 * Real SIM list (P164). Requires `READ_PHONE_STATE` at runtime; without it
 * (or on a read failure) returns an empty list plus the honest reason —
 * dialling then falls back to "system default SIM" only when the host's
 * onDial accepts a null simId. Never invents a SIM.
 */
@SuppressLint("MissingPermission")
fun realSimList(context: Context): Pair<List<SimOption>, String?> {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE)
        != PackageManager.PERMISSION_GRANTED
    ) {
        return emptyList<SimOption>() to "permission_missing: READ_PHONE_STATE (SIM list unavailable)"
    }
    val sm = context.getSystemService(SubscriptionManager::class.java)
        ?: return emptyList<SimOption>() to "SubscriptionManager unavailable on this phone"
    return runCatching {
        val infos: List<SubscriptionInfo> = sm.activeSubscriptionInfoList.orEmpty()
        infos.map { info ->
            val carrier = info.carrierName?.toString().orEmpty()
            val label = listOf(info.displayName?.toString().orEmpty(), carrier)
                .filter { it.isNotBlank() }.distinct().joinToString(" · ")
                .ifBlank { "SIM ${info.subscriptionId}" }
            SimOption(simId = info.subscriptionId.toString(), label = label, carrier = carrier)
        } to null
    }.getOrElse { e ->
        emptyList<SimOption>() to "SIM list failed: ${e.message ?: e.javaClass.simpleName}"
    }
}

private val DIAL_KEYS = listOf(
    "1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "0", "#",
)

/**
 * Outgoing AI call task screen (P164): goal + questions, a dial pad, the
 * real SIM list, a review line, and an [onDial] callback. This screen never
 * places a call itself — the host confirms and dials (via the core
 * PhoneCallPort adapter / Telecom), so a missing default-dialer role or
 * CALL_PHONE grant surfaces there as the honest blocker, not here as a fake
 * "calling…". [templateName] optionally pre-fills from a saved template row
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

    var number by remember { mutableStateOf("") }
    var goal by remember { mutableStateOf("") }
    var questionsText by remember { mutableStateOf("") }
    var selectedSim by remember { mutableStateOf<String?>(null) }
    var simTick by remember { mutableStateOf(0) }
    var statusLine by remember { mutableStateOf<String?>(null) }

    val (sims, simError) = remember(simTick) { realSimList(appContext) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        simTick++
        statusLine = if (granted) "Phone-state permission granted — SIM list refreshed."
        else "permission_missing: READ_PHONE_STATE — SIM list stays unavailable; the default SIM will be used if you dial."
    }

    val questions = remember(questionsText) {
        questionsText.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(8)
    }
    val checklist = remember(simTick) { CallStateHolder.checklist(appContext) }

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
                BasicTextField(
                    value = number,
                    onValueChange = { v -> number = v.filter { it.isDigit() || it == '+' || it == '*' || it == '#' } },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    textStyle = ShiinaType.Body.copy(color = c.ink),
                    cursorBrush = SolidColor(c.accent),
                    decorationBox = { inner ->
                        if (number.isEmpty()) {
                            Text("Phone number", style = ShiinaType.Body, color = c.ink3)
                        }
                        inner()
                    },
                )
            }
        }

        // Dial pad: digits append locally; DTMF tones are the pipeline's job
        // once a call is connected, not before dialling.
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
            DIAL_KEYS.chunked(3).forEach { row ->
                Row(modifier = Modifier.fillMaxWidth()) {
                    row.forEach { key ->
                        Box(
                            modifier = Modifier.weight(1f).padding(4.dp).height(52.dp)
                                .clip(CircleShape).background(c.fill)
                                .clickable { if (number.length < 32) number += key },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(key, style = ShiinaType.BodyStrong.copy(fontSize = androidx.compose.ui.unit.TextUnit.Unspecified), color = c.ink)
                        }
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth()) {
                Spacer(Modifier.weight(1f))
                Box(
                    modifier = Modifier.padding(4.dp).heightIn(min = 48.dp).weight(1f)
                        .clip(RoundedCornerShape(22.dp))
                        .clickable(role = androidx.compose.ui.semantics.Role.Button) { number = number.dropLast(1) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("Delete", style = ShiinaType.Caption, color = c.ink2)
                }
                Spacer(Modifier.weight(1f))
            }
        }

        GroupLabel("SIM")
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
                    onClick = { permissionLauncher.launch(Manifest.permission.READ_PHONE_STATE) },
                )
            } else {
                ListRow(
                    title = "Default SIM (system choice)",
                    subtitle = if (sims.size == 1) "Only one active SIM — no choice needed."
                    else "Dial without picking; the phone uses its default.",
                    first = true,
                    showIcon = false,
                    value = if (selectedSim == null) "Selected" else null,
                    chevron = false,
                    onClick = { selectedSim = null },
                )
                sims.forEach { sim ->
                    ListRow(
                        title = sim.label,
                        subtitle = "SIM ${sim.simId}",
                        showIcon = false,
                        value = if (selectedSim == sim.simId) "Selected" else null,
                        chevron = false,
                        onClick = { selectedSim = sim.simId },
                    )
                }
            }
        }

        GroupLabel("Call task")
        GroupCard {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text("Goal for this call", style = ShiinaType.Caption, color = c.ink3)
                BasicTextField(
                    value = goal,
                    onValueChange = { goal = it.take(400) },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    textStyle = ShiinaType.Body.copy(color = c.ink),
                    cursorBrush = SolidColor(c.accent),
                    decorationBox = { inner ->
                        if (goal.isEmpty()) Text("What should Shiina achieve on this call?", style = ShiinaType.Body, color = c.ink3)
                        inner()
                    },
                )
                Spacer(Modifier.height(12.dp))
                Text("Questions to ask (one per line, up to 8)", style = ShiinaType.Caption, color = c.ink3)
                BasicTextField(
                    value = questionsText,
                    onValueChange = { questionsText = it },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    textStyle = ShiinaType.Body.copy(color = c.ink),
                    cursorBrush = SolidColor(c.accent),
                    decorationBox = { inner ->
                        if (questionsText.isEmpty()) Text("One question per line…", style = ShiinaType.Body, color = c.ink3)
                        inner()
                    },
                )
            }
        }

        GroupLabel("Review")
        GroupCard {
            val simLabel = sims.firstOrNull { it.simId == selectedSim }?.label ?: "default SIM"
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
                title = "Phone readiness",
                subtitle = checklist.firstBlocker ?: "Ready (default dialer, permissions and in-call service present).",
                showIcon = false,
                value = if (checklist.ready) "Ready" else "Not ready",
                chevron = false,
            )
        }

        if (statusLine != null) {
            Text(
                statusLine!!,
                style = ShiinaType.Caption,
                color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        ShiinaButton(
            text = "Review and dial",
            onClick = {
                val n = number.trim()
                when {
                    n.length < 3 -> statusLine = "Enter a number first (at least 3 characters)."
                    else -> onDial(n, selectedSim, goal.trim(), questions)
                }
            },
            large = true,
        )
        Spacer(Modifier.height(8.dp))
        FooterNote("Dialling needs Shiina to be the default phone app with CALL_PHONE granted; if it isn't, the host reports that blocker instead of pretending the call started.")
        Spacer(Modifier.height(8.dp))
    }
}
