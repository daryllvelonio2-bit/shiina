package com.example.shiina.permissions2

import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.shiina.settings.AccessRow
import com.example.shiina.settings.DeviceAccess
import com.example.shiina.settings.PhoneAccess
import com.example.shiina.settings2.SettingsFocusKey
import com.example.shiina.setup.AccessGroup
import com.example.shiina.setup.AccessRequestHistory
import com.example.shiina.setup.AccessRowState
import com.example.shiina.setup.AccessState
import com.example.shiina.setup.openSettingsPage
import com.example.shiina.setup.rememberAccessRows
import com.example.shiina.setup.runtimeFor
import com.example.shiina.setup.settingsIntentFor
import com.example.shiina.setup.unwrapActivity
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.components.settingsFocus
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType

/**
 * Checklist #67 — the one Permissions page (real controls only).
 *
 * HOST WIRING: `ShiinaApp` `Route.Permissions` mounts this root. The old
 * `settings/SettingsScreens.kt` `PermissionsPage` body is kept untouched in
 * that file (a concurrent subagent owns `settings/`); this root supersedes
 * it as the mounted page.
 *
 * What this page IS (dedupe vs navigation, #67): only rows that change a
 * real Android permission or device access, reusing the onboarding App
 * access step's live rows and tap behaviour verbatim
 * ([rememberAccessRows] / [runtimeFor] / [settingsIntentFor] /
 * [openSettingsPage]) plus the Default assistant role, which only
 * [DeviceAccess] tracks. The "X of Y ready" header counts the same
 * [rememberAccessRows] rows as before.
 *
 * What this page NO LONGER shows (nav rows, #67): the old page's
 * "Access & device control" card also listed navigation rows into other
 * settings pages — Phone control, App access, Folder access, Shizuku,
 * Root, and a read-only "Read notifications" display row that opened the
 * Proactive page. Each of those destinations stays reachable without this
 * page: Phone control and App access from Settings home rows (and the
 * settings search shell / deep links), Folder access / Shizuku / Root /
 * Read notifications (Proactive) from the search shell and deep links
 * (`SettingsDestinationIndex` host targets are unchanged), Shizuku also
 * from the `shizuku_setup` intent. Read notifications is a persisted
 * in-app preference ([com.example.shiina.settings.SettingsPrefs]
 * `readNotifications`), not an Android permission, and its only control
 * is the switch on the Proactive page — it is not duplicated here.
 *
 * Checklist #74 exception: "Device directories" IS shown — as the one
 * folder-grant door. A persisted SAF folder grant is a real device
 * permission (the agent reads through it), unlike the sibling-page nav
 * rows above, so its row lives here and opens the canonical page
 * (`Route.DeviceDirectories`); the kept `Feature.FOLDER` alias lands on
 * that same page/title, it is no longer a separate door.
 *
 * The explainer door stays: it documents these permissions rather than
 * navigating to a sibling settings page.
 */
@Composable
fun PermissionsRoot(
    onBack: () -> Unit,
    onOpenExplainer: () -> Unit = {},
    /** Checklist #74: the one folder-grant door — opens Device directories (grant/revoke SAF folders). */
    onOpenDeviceDirectories: () -> Unit = {},
    focusKey: String? = null,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    var defaultAssistantRefresh by remember { mutableStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) defaultAssistantRefresh++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val rows = rememberAccessRows(refreshKey = defaultAssistantRefresh)
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { defaultAssistantRefresh++ }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { defaultAssistantRefresh++ }
    val defaultAssistant = remember(defaultAssistantRefresh) {
        DeviceAccess.rows(context).firstOrNull { it.access == PhoneAccess.DefaultAssistant }
    }
    // Same tap behaviour as the old PermissionsPage / onboarding step.
    fun openRow(row: AccessRowState) {
        val req = row.requirement
        val runtime = runtimeFor(req, Build.VERSION.SDK_INT)
        val activity = context.unwrapActivity()
        val askedBefore = AccessRequestHistory.requested(context)
        val permanentlyDenied = activity != null && runtime.isNotEmpty() &&
            runtime.all { it in askedBefore } &&
            runtime.none { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
        when {
            row.state == AccessState.On -> openSettingsPage(context, settingsIntentFor(context, req.settingsAction))
            permanentlyDenied -> openSettingsPage(context, PermissionIntents.appDetails(context))
            runtime.isNotEmpty() -> {
                AccessRequestHistory.record(context, runtime)
                launcher.launch(runtime.toTypedArray())
            }
            else -> openSettingsPage(context, settingsIntentFor(context, req.settingsAction))
        }
    }
    val essential = rows.filter { it.requirement.group == AccessGroup.Essential }
    val phoneData = rows.filter { it.requirement.group == AccessGroup.PhoneData }
    var focusY by remember { mutableStateOf<Float?>(null) }
    // IMP-075: the matched row brings itself into view; PlainPage fires it.
    val focusRequester = remember { BringIntoViewRequester() }
    PlainPage(title = "Permissions", onBack = onBack, focusKey = focusKey, focusTargetY = focusY, focusRequester = focusRequester) {
        Text(
            "These are this phone’s real switches. Tap a row to change it where Android keeps it.",
            style = ShiinaType.Hint, color = c.ink3, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        Text(
            "${rows.count { it.state == AccessState.On }} of ${rows.size} ready",
            style = ShiinaType.BodyStrong, color = c.ink, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        GroupLabel("Shiina needs these to work")
        GroupCard {
            essential.forEachIndexed { i, row ->
                AccessRequirementRow(row, first = i == 0, focusKey = focusKey, focusRequester = focusRequester, onFocusPosition = { focusY = it }) { openRow(row) }
            }
        }
        GroupLabel("Phone & personal data")
        GroupCard(note = "“Off” just means the feature that needs it is off; it doesn’t count as missing.") {
            phoneData.forEachIndexed { i, row ->
                AccessRequirementRow(row, first = i == 0, focusKey = focusKey, focusRequester = focusRequester, onFocusPosition = { focusY = it }) { openRow(row) }
            }
        }
        // Only the Default assistant role remains in this group: unlike the
        // rows above it has no onboarding ACCESS_REQUIREMENTS entry, and it
        // is a real device access (its tap opens the system role page via
        // DeviceAccess), not a navigation row to another Shiina page.
        GroupLabel("Access & device control")
        GroupCard {
            defaultAssistant?.let { row ->
                AccessListRow(row, first = true) { openAccess(context, row) { askPermission.launch(it) } }
            }
            // Checklist #74: the one folder-grant door (#74 dedupe). Folder
            // grants are a real permission (persisted SAF access the agent
            // reads through), so this is a Permissions sub-row, not a
            // sibling-page nav row like the ones #67 removed — it opens the
            // canonical Device directories page, which owns grant/revoke.
            ListRow(
                "Device directories",
                subtitle = "Folders Shiina can read — grant or remove access",
                icon = ShiinaIcons.Folder,
                first = defaultAssistant == null,
            ) { onOpenDeviceDirectories() }
        }
        GroupLabel("Why Shiina asks")
        GroupCard {
            ListRow("Why Shiina asks for access", subtitle = "What each permission is used for, and which ones Shiina does not ask for", first = true, chevron = true) { onOpenExplainer() }
        }
        Spacer(Modifier.height(8.dp))
        FooterNote("Rows refresh by themselves after you change something in Android settings.")
    }
}

@Composable
private fun AccessRequirementRow(row: AccessRowState, first: Boolean, focusKey: String? = null, focusRequester: BringIntoViewRequester? = null, onFocusPosition: (Float) -> Unit = {}, onClick: () -> Unit) {
    val on = row.state == AccessState.On
    // IMP-075: exact match only — previously every row anchored (the last one
    // won), so ?focus=screen_off_alarm scrolled to the bottom row, not Exact alarms.
    val focusTarget = when (row.requirement.id) {
        "accessibility" -> SettingsFocusKey.ACCESSIBILITY
        "notifications" -> SettingsFocusKey.PERM_NOTIFICATIONS
        "battery" -> SettingsFocusKey.SCREEN_OFF_BATTERY
        "exact_alarms" -> SettingsFocusKey.SCREEN_OFF_ALARM
        "notification_access" -> SettingsFocusKey.PERM_NOTIFICATION_ACCESS
        "phone_bluetooth" -> SettingsFocusKey.PERM_PHONE
        "contacts" -> SettingsFocusKey.PERM_CONTACTS
        else -> ""
    }
    val matched = focusTarget.isNotEmpty() && focusKey == focusTarget
    Box(
        Modifier.fillMaxWidth()
            .settingsFocus(focusTarget, focusKey, onFocusPosition, if (matched) focusRequester else null),
    ) {
        ListRow(
            title = row.requirement.title,
            subtitle = row.requirement.subtitle,
            value = if (on) "On" else "Off",
            valueTone = if (on) ValueTone.Ok else ValueTone.Warn,
            first = first,
        ) { onClick() }
    }
}

@Composable
private fun AccessListRow(row: AccessRow, first: Boolean, onOpen: () -> Unit) {
    val value = when {
        !row.supported -> "Not supported"
        row.granted -> "On"
        else -> "Off"
    }
    ListRow(
        title = row.label,
        first = first,
        value = value,
        valueTone = if (row.granted || !row.supported) ValueTone.Plain else ValueTone.Warn,
    ) { if (row.supported) onOpen() }
}

/**
 * Sends the user where this access is granted: the in-app runtime dialog when one exists
 * (POST_NOTIFICATIONS on API 33+), otherwise the system page [DeviceAccess] resolved.
 */
private fun openAccess(context: Context, row: AccessRow, ask: (String) -> Unit) {
    val permission = row.requestPermission
    if (!row.granted && permission != null) {
        ask(permission)
        return
    }
    val intent = row.settingsIntent ?: return
    runCatching { context.startActivity(intent) }
}
