package com.example.shiina.calls

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.telecom.TelecomManager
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import com.example.shiina.permissions2.PermissionIntents
import com.example.shiina.setup.AccessRequestHistory
import com.example.shiina.setup.openSettingsPage
import com.example.shiina.setup.unwrapActivity
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * Call settings (P162, checklist #38): one readiness-first scroll page —
 * setup checklist, current call, auto-answer policy, dial actions, call
 * voice, single history row. The former Answer/Dial/History tab strip is
 * gone; every control, intent, and store write below is the same as the
 * tabs held (AnswerPolicyStore, CallStateHolder.checklist, phone-settings
 * gear and "Set Shiina as default phone app" intents).
 *
 * Navigation to persona/templates/audio-check/history/outgoing-call screens
 * is the host's job via [onOpenPersona]/[onOpenTemplates]/
 * [onOpenAudioCheck]/[onOpenHistory]/[onOpenOutgoingCall]. History is a
 * single row opening the routed CallHistory screen (host passes
 * [onOpenHistory]); the old in-tab summary is gone — no second history
 * surface. The `transcriptProvider` parameter is kept only so the host
 * signature is unchanged; the routed CallHistory screen owns transcripts
 * (null = honest "no transcript source connected").
 */
@Composable
fun CallSettingsRoot(
    onBack: () -> Unit,
    onOpenPersona: () -> Unit = {},
    onOpenTemplates: () -> Unit = {},
    onOpenAudioCheck: () -> Unit = {},
    onOpenHistory: (() -> Unit)? = null,
    onOpenOutgoingCall: (() -> Unit)? = null,
    onOpenActiveCall: (() -> Unit)? = null,
    // Kept for host-signature stability: history now opens the routed
    // CallHistory screen (see HistorySection), which owns transcripts.
    @Suppress("UNUSED_PARAMETER") transcriptProvider: CallTranscriptProvider? = null,
) {
    val context = LocalContext.current
    val appContext = context.applicationContext

    PlainPage(
        title = "Phone calls",
        onBack = onBack,
        right = {
            // Phone settings gear (P162): opens the system phone-app settings
            // so the user can grant the default-dialer role — no fake toggle.
            Box(
                modifier = Modifier.size(48.dp).clip(RoundedCornerShape(12.dp))
                    .clickable(role = androidx.compose.ui.semantics.Role.Button) { openPhoneSettings(appContext) },
                contentAlignment = androidx.compose.ui.Alignment.Center,
            ) {
                Text("⚙", style = ShiinaType.Title, color = LocalShiinaColors.current.ink)
            }
        },
    ) {
        ReadinessSection(
            onOpenPersona = onOpenPersona,
            onOpenAudioCheck = onOpenAudioCheck,
            onOpenActiveCall = onOpenActiveCall,
        )
        DialSection(
            onOpenTemplates = onOpenTemplates,
            onOpenPersona = onOpenPersona,
            onOpenOutgoingCall = onOpenOutgoingCall,
        )
        HistorySection(onOpenHistory = onOpenHistory)
        Spacer(Modifier.height(8.dp))
    }
}

/** System phone-account / default-phone-app settings (the gear, P162). */
fun openPhoneSettings(context: Context) {
    // IMP-093: prefer the RoleManager ROLE_DIALER request dialog.
    runCatching {
        context.startActivity(dialerRoleIntent(context).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
    }.onFailure {
        val intent = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }
}

/** Intent that asks the system to make Shiina the default dialer (host may also use TelecomManager directly). */
fun defaultDialerIntent(context: Context): Intent =
    Intent(TelecomManager.ACTION_CHANGE_DEFAULT_DIALER).apply {
        putExtra(TelecomManager.EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME, context.packageName)
    }

/**
 * IMP-093: RoleManager dialer-role request (API 29+), falling back to the
 * legacy TelecomManager intent / default-apps settings when the role is
 * unavailable. Prefers RoleManager.ROLE_DIALER so the system dialog names
 * Shiina directly instead of dropping the user in a generic list.
 */
fun dialerRoleIntent(context: Context): Intent {
    val rm = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
        context.getSystemService(Context.ROLE_SERVICE) as? android.app.role.RoleManager
    } else {
        null
    }
    if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_DIALER)) {
        return rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_DIALER)
    }
    return defaultDialerIntent(context)
}

/** `tel:` dial intent for hosts that delegate dialling to the system dialer. */
fun telDialIntent(number: String): Intent =
    Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(number.trim())}"))

@Composable
private fun ReadinessSection(onOpenPersona: () -> Unit, onOpenAudioCheck: () -> Unit, onOpenActiveCall: (() -> Unit)? = null) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val appContext = context.applicationContext
    var tick by remember { mutableStateOf(0) }
    // IMP-093: tapping a missing-permission row fires its runtime prompt;
    // a permanently denied permission (asked before, no rationale left)
    // opens App settings instead, where the grant can still be flipped.
    // Row states are re-read on result and on ON_RESUME below.
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { tick++ }
    fun requestOrOpenSettings(permission: String) {
        val activity = context.unwrapActivity()
        val permanentlyDenied = activity != null &&
            permission in AccessRequestHistory.requested(context) &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
        if (permanentlyDenied) {
            openSettingsPage(context, PermissionIntents.appDetails(context))
        } else {
            AccessRequestHistory.record(context, listOf(permission))
            permissionLauncher.launch(permission)
        }
    }
    // IMP-093: refresh the checklist on resume (returning from the role dialog).
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) tick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val checklist = remember(tick) { CallStateHolder.checklist(appContext) }
    val boundState by CallStateHolder.serviceBound.collectAsState()
    val liveCall by CallStateHolder.current.collectAsState()

    GroupLabel("Setup checklist")
    GroupCard(note = checklist.firstBlocker?.let { "Still needed: $it" }
        ?: "Ready — Shiina is the default phone app with the permissions a call needs.") {
        ChecklistRow("Default phone app", if (checklist.isDefaultDialer) "Shiina is the default dialer." else "Not default dialer — incoming interception and auto-answer cannot run.", checklist.isDefaultDialer, first = true)
        ChecklistRow("Answer calls permission", if (checklist.hasAnswerPhoneCalls) "ANSWER_PHONE_CALLS granted." else "permission_missing: ANSWER_PHONE_CALLS", checklist.hasAnswerPhoneCalls, onClick = if (checklist.hasAnswerPhoneCalls) null else ({ requestOrOpenSettings(android.Manifest.permission.ANSWER_PHONE_CALLS) }))
        ChecklistRow("Phone state permission", if (checklist.hasReadPhoneState) "READ_PHONE_STATE granted." else "permission_missing: READ_PHONE_STATE", checklist.hasReadPhoneState, onClick = if (checklist.hasReadPhoneState) null else ({ requestOrOpenSettings(android.Manifest.permission.READ_PHONE_STATE) }))
        ChecklistRow("Call permission", if (checklist.hasCallPhone) "CALL_PHONE granted." else "permission_missing: CALL_PHONE", checklist.hasCallPhone, onClick = if (checklist.hasCallPhone) null else ({ requestOrOpenSettings(android.Manifest.permission.CALL_PHONE) }))
        ChecklistRow("Microphone permission", if (checklist.hasRecordAudio) "RECORD_AUDIO granted." else "permission_missing: RECORD_AUDIO", checklist.hasRecordAudio, onClick = if (checklist.hasRecordAudio) null else ({ requestOrOpenSettings(android.Manifest.permission.RECORD_AUDIO) }))
        ChecklistRow(
            "In-call service",
            if (checklist.inCallServiceBound) "Bound — Telecom is delivering call events." else "Not bound. It binds only while Shiina is the default phone app (bound=$boundState).",
            checklist.inCallServiceBound,
        )
        ChecklistRow(
            "SIMs visible to the phone",
            checklist.simError ?: if (checklist.simCount >= 0) "${checklist.simCount} active subscription(s) reported."
            else "Unknown — see the phone-state row above.",
            checklist.simCount > 0,
        )
        ListRow(
            title = "Re-check now",
            subtitle = "Recomputes every row from live Telecom and permission state.",
            showIcon = false,
            chevron = false,
            onClick = { tick++ },
        )
        if (!checklist.isDefaultDialer) {
            ListRow(
                title = "Set Shiina as default phone app",
                subtitle = "Opens the system default-phone-app chooser.",
                showIcon = false,
                chevron = false,
                onClick = { openPhoneSettings(appContext) },
            )
        }
    }

    if (liveCall != null) {
        GroupLabel("Current call")
        GroupCard {
            Text(
                "${liveCall!!.number ?: "unknown number"} · ${liveCall!!.direction} · ${CallStateHolder.stateLabel(liveCall!!.state)}",
                style = ShiinaType.Body,
                color = c.ink,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
            onOpenActiveCall?.let { openActive ->
                ListRow(
                    title = "Open active call controls",
                    subtitle = "Answer, mute, route, hold, keypad — live Telecom controls for this call.",
                    showIcon = false,
                    chevron = true,
                    onClick = openActive,
                )
            }
        }
    }

    GroupLabel("Auto-answer")
    var enabled by remember { mutableStateOf(AnswerPolicyStore.getEnabled(appContext)) }
    var who by remember { mutableStateOf(AnswerPolicyStore.getWho(appContext)) }
    var waitSeconds by remember { mutableStateOf(AnswerPolicyStore.getWaitSeconds(appContext)) }
    var mineText by remember { mutableStateOf(AnswerPolicyStore.getAlwaysMine(appContext).joinToString("\n")) }
    var listedText by remember { mutableStateOf(AnswerPolicyStore.getListedRules(appContext).joinToString("\n")) }
    // IMP-180 contact-group rules (multi-select, persisted immediately).
    var groupRules by remember { mutableStateOf(AnswerPolicyStore.getGroupRules(appContext)) }

    GroupCard {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Auto-answer calls", style = ShiinaType.Body, color = c.ink)
                Text("Talk to callers with the AI voice instead of ringing.", style = ShiinaType.Caption, color = c.ink3)
            }
            ShiinaSwitch(
                checked = enabled,
                onCheckedChange = { v -> enabled = v; AnswerPolicyStore.setEnabled(appContext, v) },
            )
        }
        AnswerPolicyStore.AutoAnswerWho.entries.forEachIndexed { index, option ->
            val selected = who == option
            ListRow(
                title = option.label,
                subtitle = when (option) {
                    AnswerPolicyStore.AutoAnswerWho.UNKNOWN -> "Numbers that are not on your listed rules and not saved Contacts."
                    AnswerPolicyStore.AutoAnswerWho.LISTED -> "Only numbers matching your listed rules below."
                    AnswerPolicyStore.AutoAnswerWho.ALL -> "Every identified caller (never withheld numbers)."
                    AnswerPolicyStore.AutoAnswerWho.NONE -> "Never auto-answer; every call rings."
                },
                first = index == 0,
                showIcon = false,
                value = if (selected) "Selected" else null,
                chevron = false,
                onClick = { who = option; AnswerPolicyStore.setWho(appContext, option) },
            )
        }
        ListRow(
            title = "Wait before answering",
            subtitle = "Ring for this many seconds first (0 answers immediately).",
            showIcon = false,
            value = "${waitSeconds}s",
            chevron = false,
        )
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
            listOf(0, 3, 5, 10, 20).forEach { s ->
                Box(
                    modifier = Modifier.padding(end = 6.dp).height(36.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (waitSeconds == s) c.ink else c.fill)
                        .clickable { waitSeconds = s; AnswerPolicyStore.setWaitSeconds(appContext, s) }
                        .padding(horizontal = 12.dp),
                    contentAlignment = androidx.compose.ui.Alignment.Center,
                ) {
                    Text("${s}s", style = ShiinaType.Caption, color = if (waitSeconds == s) c.surface else c.ink2)
                }
            }
        }
        PolicyTextField(
            label = "Always answer myself (one number per line)",
            value = mineText,
            onChange = { mineText = it },
            hint = "These numbers are never auto-answered, whatever the rule above says.",
            onCommit = { AnswerPolicyStore.setAlwaysMine(appContext, it.lines()) },
        )
        PolicyTextField(
            label = "Listed numbers (one rule per line)",
            value = listedText,
            onChange = { listedText = it },
            hint = "End-of-number rules of at least 7 digits (country codes are ignored). Used by “Listed numbers only” and to exclude from “Unknown numbers”.",
            onCommit = { AnswerPolicyStore.setListedRules(appContext, it.lines()) },
        )
        // IMP-180: contact-group rules.
        GroupLabel("Contact groups")
        AnswerPolicyStore.ContactGroupRule.entries.forEachIndexed { index, option ->
            val selected = option in groupRules
            ListRow(
                title = option.label,
                subtitle = when (option) {
                    AnswerPolicyStore.ContactGroupRule.NOT_IN_CONTACTS ->
                        "Also auto-answer numbers that are not in your Contacts (needs Contacts permission to check)."
                    AnswerPolicyStore.ContactGroupRule.FAVORITES ->
                        "Treat Favorites (starred contacts) as listed numbers."
                },
                first = index == 0,
                showIcon = false,
                value = if (selected) "On" else "Off",
                chevron = false,
                onClick = {
                    groupRules = if (selected) groupRules - option else groupRules + option
                    AnswerPolicyStore.setGroupRules(appContext, groupRules)
                },
            )
        }
    }

    GroupLabel("Call voice")
    GroupCard {
        ListRow(title = "Call persona", subtitle = "Name, voice profile and sealed personal details for calls.", first = true, showIcon = false, onClick = onOpenPersona)
        ListRow(title = "Call audio check", subtitle = "Mic meter, TTS preview and recording playback.", showIcon = false, onClick = onOpenAudioCheck)
    }
    FooterNote("Auto-answer runs only while Shiina is the default phone app. Withheld numbers are never auto-answered.")
}

@Composable
private fun DialSection(onOpenTemplates: () -> Unit, onOpenPersona: () -> Unit, onOpenOutgoingCall: (() -> Unit)? = null) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val checklist = remember { CallStateHolder.checklist(appContext) }
    val templates = remember { CallTemplatesStore.load(appContext) }
    val personas = remember { CallPersonaStore.load(appContext) }

    GroupLabel("Dial")
    GroupCard {
        ListRow(
            title = "New outgoing AI call",
            // One evaluation (#43 follow-up): the row reports the same pure
            // evaluateDial verdict the port enforces — a plain number on a
            // ready phone, and the honest note that an AI brief (goal /
            // questions) is refused by this build's port until a host call
            // runtime exists. The Review step on the form stays mandatory.
            subtitle = checklist.firstBlocker ?: "Ready to dial. An AI brief (goal/questions) will be refused until a host call runtime is wired — plain dialling works now.",
            first = true,
            showIcon = false,
            value = if (onOpenOutgoingCall != null) (if (checklist.ready) "Ready" else "Not ready") else "Not ready",
            chevron = onOpenOutgoingCall != null,
            onClick = onOpenOutgoingCall,
        )
        ListRow(title = "Call templates", subtitle = if (templates.isEmpty()) "None saved yet." else "${templates.size} saved.", showIcon = false, onClick = onOpenTemplates)
        ListRow(title = "Call persona", subtitle = personas.firstOrNull()?.name ?: "None saved yet.", showIcon = false, onClick = onOpenPersona)
    }
    FooterNote("Dialling goes through the host's call confirmation — this section only reports readiness honestly.")
}

@Composable
private fun HistorySection(onOpenHistory: (() -> Unit)?) {
    GroupLabel("History")
    GroupCard {
        if (onOpenHistory != null) {
            ListRow(
                title = "Call history",
                subtitle = "Past calls with durations; transcripts appear only when a host source provides them.",
                first = true,
                showIcon = false,
                onClick = onOpenHistory,
            )
        } else {
            // No host history route wired: say so instead of mounting a
            // second, draft-less history surface inside this page.
            ListRow(
                title = "Call history",
                subtitle = "Not connected — no history screen is wired on this host.",
                first = true,
                showIcon = false,
                chevron = false,
            )
        }
    }
}

@Composable
private fun ChecklistRow(title: String, subtitle: String, ok: Boolean, first: Boolean = false, onClick: (() -> Unit)? = null) {
    ListRow(
        title = title,
        subtitle = subtitle,
        first = first,
        showIcon = false,
        value = if (ok) "OK" else "Missing",
        valueTone = if (ok) ValueTone.Ok else ValueTone.Bad,
        chevron = onClick != null,
        onClick = onClick,
    )
}

@Composable
private fun PolicyTextField(label: String, value: String, onChange: (String) -> Unit, hint: String, onCommit: (String) -> Unit) {
    val c = LocalShiinaColors.current
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(label, style = ShiinaType.Caption, color = c.ink3)
        BasicTextField(
            value = value,
            onValueChange = { onChange(it); onCommit(it) },
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            textStyle = ShiinaType.Body.copy(color = c.ink),
            cursorBrush = SolidColor(c.accent),
        )
        Text(hint, style = ShiinaType.Hint, color = c.ink3, modifier = Modifier.padding(top = 4.dp))
    }
}
