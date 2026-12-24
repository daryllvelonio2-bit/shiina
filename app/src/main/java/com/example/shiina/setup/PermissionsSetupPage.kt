package com.example.shiina.setup

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.shiina.permissions2.GrantState
import com.example.shiina.permissions2.PermissionExplainerData
import com.example.shiina.permissions2.PermissionIntents
import com.example.shiina.settings.DeviceAccess
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.ProgressDots
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ---------------------------------------------------------------------------
// Live reads. Permission states come from PermissionExplainerData.snapshots
// (the installed APK's real declared set + live checks); the two switch-only
// rows come from DeviceAccess. No state is ever faked from taps.
// ---------------------------------------------------------------------------

private fun readAccessPermissionStates(context: Context): Map<String, AccessState> {
    val states = PermissionExplainerData.snapshots(context).associate { snap ->
        snap.spec.permission to when (snap.state) {
            GrantState.GRANTED -> AccessState.On
            GrantState.DENIED -> AccessState.Off
            GrantState.NOT_APPLICABLE -> AccessState.NotApplicable
            GrantState.NOT_DECLARED -> AccessState.NotDeclared
        }
    }.toMutableMap()
    // IMP-113: a lone selected-photos grant reads Partial at the permission
    // level too, so the media row (requirementState) and any direct reader
    // of this map see "Partial", not a full On.
    if (states["android.permission.READ_MEDIA_VISUAL_USER_SELECTED"] == AccessState.On) {
        states["android.permission.READ_MEDIA_VISUAL_USER_SELECTED"] = AccessState.Partial
    }
    // BLUETOOTH_CONNECT only exists as a runtime permission from API 31;
    // below it checkSelfPermission can never grant, so the row would read
    // Off forever. Treat it as not applicable there (the rest of the
    // phone-state group still applies).
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        states["android.permission.BLUETOOTH_CONNECT"] = AccessState.NotApplicable
    }
    return states
}

private fun readAccessDeviceStates(context: Context): Map<DeviceAccessKind, Boolean> = mapOf(
    DeviceAccessKind.Accessibility to DeviceAccess.accessibilityEnabled(context),
    DeviceAccessKind.NotificationListener to DeviceAccess.notificationAccessEnabled(context),
)

/** Rows visible on this device right now, read from live device state. */
private fun readAccessRows(context: Context): List<AccessRowState> =
    evaluateAccessRows(readAccessPermissionStates(context), readAccessDeviceStates(context))

/**
 * Reads [readAccessRows] once on first composition, then again on every
 * resume (and when the caller bumps [refreshKey] after a runtime-permission
 * result) — returning from a system settings page therefore ticks its row
 * immediately. No polling: permission state only changes when the user
 * leaves this page or answers a runtime prompt, and both re-reads are
 * covered by the resume/refresh paths. Mirrors `rememberPhoneChecks` in
 * PhoneSetupFlow.
 */
@Composable
fun rememberAccessRows(refreshKey: Int = 0): List<AccessRowState> {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var resumeTick by remember(context) { mutableStateOf(0) }
    // IMP-028: snapshots() hit PackageManager/AppOps/Settings on Main here;
    // read on IO and render the previous rows until the read lands. The
    // ON_RESUME/refresh triggers below are unchanged (they just bump keys).
    val rows by produceState(initialValue = emptyList(), context, refreshKey, resumeTick) {
        value = withContext(Dispatchers.IO) { readAccessRows(context) }
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return rows
}

// ---------------------------------------------------------------------------
// Runtime-request bookkeeping: Android reports "no rationale" both before the
// first ask and after a permanent denial, so remember which permissions this
// page has already asked about; only then fall back to App settings.
// ---------------------------------------------------------------------------

internal object AccessRequestHistory {
    private const val PREFS = "shiina_access_setup"

    fun requested(context: Context): Set<String> =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet("requested", emptySet()).orEmpty()

    fun record(context: Context, permissions: Collection<String>) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putStringSet("requested", requested(context) + permissions).apply()
    }
}

internal fun Context.unwrapActivity(): Activity? {
    var ctx: Context = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext ?: return null
    }
    return ctx as? Activity
}

internal fun settingsIntentFor(context: Context, action: AccessSettingsAction): Intent = when (action) {
    AccessSettingsAction.Overlay -> PermissionIntents.overlaySettings(context)
    AccessSettingsAction.Battery -> PermissionIntents.batteryOptSettings(context)
    AccessSettingsAction.ExactAlarm -> PermissionIntents.exactAlarmSettings(context)
    AccessSettingsAction.UsageAccess -> PermissionIntents.usageAccessSettings(context)
    AccessSettingsAction.InstallPackages -> PermissionIntents.installPackagesSettings(context)
    AccessSettingsAction.Notifications -> DeviceAccess.notificationsSettingsIntent(context)
    AccessSettingsAction.NotificationListener -> DeviceAccess.notificationAccessSettingsIntent()
    AccessSettingsAction.Accessibility -> DeviceAccess.accessibilitySettingsIntent()
    AccessSettingsAction.AppDetails -> PermissionIntents.appDetails(context)
}

internal fun openSettingsPage(context: Context, intent: Intent) {
    runCatching { context.startActivity(intent) }
        .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) } }
}

/** Runtime permissions to ask for a row, adapted to this API level. */
internal fun runtimeFor(requirement: AccessRequirement, sdk: Int): List<String> =
    if (requirement.id == "media" && sdk < Build.VERSION_CODES.TIRAMISU) {
        listOf("android.permission.READ_EXTERNAL_STORAGE")
    } else if (sdk < Build.VERSION_CODES.S) {
        requirement.runtimePermissions.filter { it != "android.permission.BLUETOOTH_CONNECT" }
    } else {
        requirement.runtimePermissions
    }

/**
 * True only when every runtime permission for the row was already asked
 * (by this page, per [AccessRequestHistory]) and Android now reports no
 * rationale for any of them — i.e. a permanent denial, where re-asking
 * would silently no-op and the user must go to App settings instead.
 */
private fun isPermanentlyDenied(context: Context, runtime: List<String>): Boolean {
    if (runtime.isEmpty()) return false
    val activity = context.unwrapActivity() ?: return false
    val askedBefore = AccessRequestHistory.requested(context)
    return runtime.all { it in askedBefore } &&
        runtime.none { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
}

/**
 * The onboarding "App access" step: every requirement Shiina needs, live.
 * Tapping a row either fires the in-app runtime prompt (dangerous
 * permissions) or opens the exact system settings page for that access
 * (special-access switches); the row re-reads on return and ticks itself.
 * Start is always available and Not now/Skip finishes setup, matching the
 * earlier steps' chat-only escape.
 */
@Composable
fun PermissionsSetupPage(
    onBack: () -> Unit,
    onDone: () -> Unit,
    onSkip: () -> Unit,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    var permissionRefreshKey by remember { mutableStateOf(0) }
    val rows = rememberAccessRows(refreshKey = permissionRefreshKey)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // Nothing is taken from the result map itself: row states are always
        // re-read from the device by rememberAccessRows()' resume/refresh pass.
        permissionRefreshKey++
    }

    fun openRow(row: AccessRowState) {
        val req = row.requirement
        val runtime = runtimeFor(req, Build.VERSION.SDK_INT)
        when {
            row.state == AccessState.On -> openSettingsPage(context, settingsIntentFor(context, req.settingsAction))
            isPermanentlyDenied(context, runtime) -> openSettingsPage(context, PermissionIntents.appDetails(context))
            runtime.isNotEmpty() -> {
                AccessRequestHistory.record(context, runtime)
                launcher.launch(runtime.toTypedArray())
            }
            else -> openSettingsPage(context, settingsIntentFor(context, req.settingsAction))
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(c.bg).statusBarsPadding().navigationBarsPadding()
            .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
    ) {
        Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            // IMP-043: standard onboarding header — leading Back chevron,
            // trailing Skip.
            IconButton(onClick = onBack) {
                Icon(ShiinaIcons.ChevronLeft, contentDescription = "Back", tint = c.ink, modifier = Modifier.size(22.dp))
            }
            Text("App access", style = ShiinaType.Title, color = c.ink, modifier = Modifier.weight(1f))
            Text("Skip setup", style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.clickable { onSkip() }.padding(8.dp))
        }
        Text(
            "Everything Shiina needs to work. Tap an item and Android opens the page for it — when you come back, it ticks itself. You can change any of this later in Settings › Permissions.",
            style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(bottom = 4.dp),
        )
        val essentialsOff = essentialTotal(rows) - essentialGrantedCount(rows)
        Text(
            "${grantedCount(rows)} of ${rows.size} ready" +
                if (essentialsOff == 0) " · essentials done" else
                    " · $essentialsOff essential ${if (essentialsOff == 1) "item" else "items"} still off",
            style = ShiinaType.BodyStrong, color = c.ink, modifier = Modifier.padding(vertical = 8.dp),
        )

        // IMP-163 Readiness Dashboard: overall score, checks grouped by the
        // capability they enable, and a Fix-next flow for what is missing.
        // Rows re-read on resume via rememberAccessRows, so returning from a
        // system page updates the score live.
        val percent = readinessPercent(rows)
        val groups = readinessGroups(rows)
        val fixNext = fixNextRows(rows)
        var fixNextIndex by remember { mutableStateOf(0) }
        // IMP-163: rows re-read on resume, so a granted fix drops out of
        // fixNext immediately; clamp the remembered index (and the label
        // below) to the live list instead of walking a stale position.
        fixNextIndex = fixNextIndex.coerceIn(0, (fixNext.size - 1).coerceAtLeast(0))
        Text(
            "Ready: $percent%",
            style = ShiinaType.Title, color = c.ink, modifier = Modifier.padding(vertical = 4.dp),
        )
        if (fixNext.isNotEmpty()) {
            val current = fixNext[fixNextIndex.coerceIn(0, fixNext.lastIndex)]
            val capability = readinessCapability(current.requirement.id)
            GroupLabel("Fix next")
            GroupCard {
                AccessRowUi(current, first = true) { openRow(current) }
                Text(
                    withoutCapabilityText(capability),
                    style = ShiinaType.Caption, color = c.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    Text(
                        "Fix next (${fixNextIndex.coerceIn(0, fixNext.lastIndex) + 1} of ${fixNext.size})",
                        style = ShiinaType.Body, color = c.accent,
                        modifier = Modifier.clickable { openRow(current) }.padding(vertical = 8.dp),
                    )
                    Spacer(Modifier.weight(1f))
                    if (fixNextIndex < fixNext.lastIndex) {
                        Text(
                            "Next", style = ShiinaType.Body, color = c.ink2,
                            modifier = Modifier.clickable { fixNextIndex++ }.padding(vertical = 8.dp),
                        )
                    }
                }
            }
        }
        groups.forEach { group ->
            GroupLabel("${group.capability.label} · ${group.granted} of ${group.total} ready")
            GroupCard {
                group.rows.forEachIndexed { idx, row ->
                    AccessRowUi(row, first = idx == 0) { openRow(row) }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        ProgressDots(current = 3, total = 4)
        Spacer(Modifier.height(12.dp))
        ShiinaButton("Start using Shiina", onDone)
        Spacer(Modifier.height(8.dp))
        Text(
            "Not now", style = ShiinaType.Body, color = c.ink2,
            modifier = Modifier.align(Alignment.CenterHorizontally).clickable { onSkip() }.padding(10.dp),
        )
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun AccessRowUi(row: AccessRowState, first: Boolean, onClick: () -> Unit) {
    // IMP-113: Partial (selected-photos-only media) shows "Partial", not "Off".
    val (value, tone) = when (row.state) {
        AccessState.On -> "On" to ValueTone.Ok
        AccessState.Partial -> "Partial" to ValueTone.Ok
        else -> "Off" to ValueTone.Warn
    }
    ListRow(
        title = row.requirement.title,
        subtitle = row.requirement.subtitle,
        value = value,
        valueTone = tone,
        first = first,
    ) { onClick() }
}
