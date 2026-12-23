package com.example.shiina.setup

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.StatFs
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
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
import com.example.shiina.cap.phone.PhoneServices
import com.example.shiina.core.device.shell.ShizukuPlatformState
import com.example.shiina.permissions2.PermissionIntents
import com.example.shiina.settings.DeviceExtras
import com.example.shiina.settings.ProviderStore
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import java.util.Locale

/**
 * IMP-163 — Guided Permission and Transport Health Wizard (one-tap readiness score).
 *
 * One screen that answers "is Shiina actually ready on this phone, and what do I tap
 * to fix the next missing piece?" in a single score, plus every per-capability check
 * with a one-tap action to the real system page or in-app setup page.
 *
 * Checks shown:
 * - Notifications, overlay, accessibility, exact alarm, battery — the permission
 *   rows from [ACCESS_REQUIREMENTS] via [rememberAccessRows], grouped by capability
 *   with [readinessGroups] and scored with [readinessPercent]. Tapping a row either
 *   fires the in-app runtime prompt or opens the exact system settings page
 *   ([settingsIntentFor]); the score re-reads on resume so returning from a system
 *   page ticks the row immediately. No polling: permission state only changes while
 *   the user is off this screen or answers a runtime prompt, and both re-reads are
 *   covered by [rememberAccessRows]' resume/refresh paths.
 * - Storage — [StatFs] on filesDir (same source as SelfCheckRunner.storage).
 * - Shizuku / wireless ADB — [DeviceExtras] install state plus the live binder
 *   state from the phone controller (the same state the Shizuku settings page shows).
 * - Network — [ConnectivityManager] INTERNET capability (same idiom as
 *   ChannelLinkRuntime.isOnline and BuiltinShellManager.wifiConnected).
 * - Provider — [ProviderStore] saved providers and the persisted main model.
 *
 * The score is permission rows plus these four transport/health rows. Everything
 * is read from live device state on composition and on resume; nothing is cached
 * as a stored claim and nothing here grants anything by itself.
 *
 * Actions for non-permission rows:
 * - Storage: opens this app's details page (clear-cache / storage management lives
 *   there; there is no per-app storage page before API 26 and none needed at minSdk 29).
 * - Shizuku / wireless ADB: opens in-app Phone setup (pairing/connect guide), which is
 *   where wireless debugging, USB debugging, and Shizuku self-start actually happen.
 * - Network: opens system Wi-Fi settings.
 * - Provider: opens in-app Models (add provider / pick main model).
 */

// --- live reads for the non-permission rows -----------------------------------

/** Internet reachable? True on any read failure, same defensive idiom as ChannelLinkRuntime.isOnline. */
fun networkOnline(context: Context): Boolean = runCatching {
    val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return false
    @Suppress("DEPRECATION")
    cm.allNetworks.any {
        cm.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }
}.getOrDefault(true)

/** Free bytes on filesDir's volume; -1 when the volume cannot be read. */
fun filesAvailableBytes(context: Context): Long = runCatching {
    StatFs(context.filesDir.path).availableBytes
}.getOrDefault(-1L)

/** True when at least one provider is saved and a main model resolves to it. */
fun providerReady(context: Context): Boolean =
    ProviderStore.primaryModel(context) != null

/** "1.18 MiB free" style label. Pure given [available]. */
fun storageLabel(available: Long): String =
    if (available < 0) "Unknown" else "${formatStorageBytes(available)} free"

/** "1.18 MiB" style label. Pure; mirrors SelfCheckRunner.formatBytes. */
fun formatStorageBytes(bytes: Long): String {
    if (bytes < 0) return "$bytes B"
    val units = arrayOf("B", "KiB", "MiB", "GiB", "TiB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    return if (unit == 0) "$bytes B" else String.format(Locale.US, "%.2f %s", value, units[unit])
}

/** One non-permission health row: label, ready flag, the one-tap target, and the detail line. */
data class HealthRowSnapshot(
    val id: String,
    val title: String,
    val detail: String,
    val ready: Boolean,
)

/**
 * The four transport/health rows, in wizard order. Pure given the inputs.
 * [shizukuReady] is the live controller state (installed + running + permission);
 * [shizukuInstalled] is the PackageManager fact, shown when the binder is not ready
 * so the row can say "installed, not running" instead of a flat "off".
 */
fun healthRows(
    storageAvailable: Long,
    shizukuInstalled: Boolean,
    shizukuReady: Boolean,
    wirelessOn: Boolean?,
    online: Boolean,
    providerSaved: Boolean,
): List<HealthRowSnapshot> = listOf(
    HealthRowSnapshot(
        id = "storage",
        title = "Storage",
        detail = storageLabel(storageAvailable),
        ready = storageAvailable > 0,
    ),
    HealthRowSnapshot(
        id = "shizuku",
        title = "Shizuku / wireless ADB",
        detail = when {
            shizukuReady -> "Shizuku ready"
            wirelessOn == true -> "Wireless debugging on"
            shizukuInstalled -> "Shizuku installed, not ready"
            wirelessOn == false -> "Not paired"
            wirelessOn == null -> "No wireless debugging here"
            else -> "Not paired"
        },
        ready = shizukuReady || wirelessOn == true,
    ),
    HealthRowSnapshot(
        id = "network",
        title = "Network",
        detail = if (online) "Online" else "Offline",
        ready = online,
    ),
    HealthRowSnapshot(
        id = "provider",
        title = "Provider & main model",
        detail = if (providerSaved) "Ready" else "No main model",
        ready = providerSaved,
    ),
)

/** Combined score: permission rows plus health rows, as a percentage. Pure. */
fun wizardPercent(permissionRows: List<AccessRowState>, health: List<HealthRowSnapshot>): Int {
    val granted = grantedCount(permissionRows) + health.count { it.ready }
    val total = permissionRows.size + health.size
    return if (total == 0) 0 else granted * 100 / total
}

/** Combined ready count as "granted of total". Pure. */
fun wizardReadyCount(permissionRows: List<AccessRowState>, health: List<HealthRowSnapshot>): Pair<Int, Int> {
    val granted = grantedCount(permissionRows) + health.count { it.ready }
    return granted to (permissionRows.size + health.size)
}

// --- the wizard screen --------------------------------------------------------

/**
 * The guided readiness wizard. [onBack] pops; [onOpenPhoneSetup] goes to the in-app
 * phone guide; [onOpenModels] goes to the in-app Models screen. Permission rows are
 * tapped in place (runtime prompt or system page); health rows open their targets.
 */
@Composable
fun ReadinessWizardRoot(
    onBack: () -> Unit,
    onOpenPhoneSetup: () -> Unit,
    onOpenModels: () -> Unit,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    var permissionRefreshKey by remember { mutableStateOf(0) }
    val permissionRows = rememberAccessRows(refreshKey = permissionRefreshKey)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // Nothing is taken from the result map itself: row states are always
        // re-read from the device by rememberAccessRows()' resume/refresh pass.
        permissionRefreshKey++
    }

    fun openPermissionRow(row: AccessRowState) {
        val req = row.requirement
        val runtime = runtimeFor(req, Build.VERSION.SDK_INT)
        val activity = context.unwrapActivity()
        val permanentlyDenied = runtime.isNotEmpty() && activity != null &&
            runtime.all { it in AccessRequestHistory.requested(context) } &&
            runtime.none { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
        when {
            row.state == AccessState.On ->
                openSettingsPage(context, settingsIntentFor(context, req.settingsAction))
            permanentlyDenied ->
                openSettingsPage(context, PermissionIntents.appDetails(context))
            runtime.isNotEmpty() -> {
                AccessRequestHistory.record(context, runtime)
                launcher.launch(runtime.toTypedArray())
            }
            else -> openSettingsPage(context, settingsIntentFor(context, req.settingsAction))
        }
    }

    // Health snapshot: read on composition, re-read on every resume (returning
    // from a system page or setup page), and when the Shizuku binder state changes.
    val phone = remember(context) { runCatching { PhoneServices.of(context) }.getOrNull() }
    var healthTick by remember { mutableStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) healthTick++
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    // The binder state is a StateFlow; when the phone services are unavailable
    // (headless/tests) fall back to the honest Unavailable snapshot.
    val shizukuFlowState = phone?.shellManager?.shizuku?.state
    val shizukuFallback = remember { mutableStateOf(ShizukuPlatformState.Unavailable) }
    val shizukuLive by (shizukuFlowState?.collectAsState() ?: shizukuFallback)
    val shizukuState = if (shizukuFlowState != null) shizukuLive else ShizukuPlatformState.Unavailable
    androidx.compose.runtime.LaunchedEffect(phone) {
        phone?.shellManager?.refreshShizukuAsync()
    }
    val health = remember(context, healthTick, shizukuState) {
        healthRows(
            storageAvailable = filesAvailableBytes(context),
            shizukuInstalled = DeviceExtras.shizukuInstalled(context),
            shizukuReady = shizukuState.ready,
            wirelessOn = wirelessDebuggingState(context),
            online = networkOnline(context),
            providerSaved = providerReady(context),
        )
    }
    val (granted, total) = wizardReadyCount(permissionRows, health)
    val percent = wizardPercent(permissionRows, health)
    val groups = readinessGroups(permissionRows)
    val missing = fixNextRows(permissionRows)

    fun openHealthRow(id: String) {
        when (id) {
            "storage" -> openSettingsPage(context, PermissionIntents.appDetails(context))
            "shizuku" -> onOpenPhoneSetup()
            "network" -> openSettingsPage(context, Intent(Settings.ACTION_WIFI_SETTINGS))
            "provider" -> onOpenModels()
            else -> Unit
        }
    }

    PlainPage(title = "Readiness", onBack = onBack) {
        Text(
            "Ready: $percent% · $granted of $total ready",
            style = ShiinaType.Title, color = c.ink, modifier = Modifier.padding(vertical = 4.dp),
        )
        Text(
            "Tap a row to fix it — Android opens the exact page, or Shiina asks in-app. " +
                "Come back and the row ticks itself. Everything here is read live on this device.",
            style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(vertical = 4.dp),
        )
        if (missing.isNotEmpty()) {
            ShiinaButton(
                text = "Fix next: ${missing.first().requirement.title}",
                onClick = { openPermissionRow(missing.first()) },
                large = false,
            )
            Spacer(Modifier.height(8.dp))
        }
        groups.forEach { group ->
            GroupLabel("${group.capability.label} · ${group.granted} of ${group.total} ready")
            GroupCard {
                group.rows.forEachIndexed { idx, row ->
                    val on = row.state == AccessState.On
                    ListRow(
                        title = row.requirement.title,
                        subtitle = row.requirement.subtitle,
                        value = if (on) "On" else "Off",
                        valueTone = if (on) ValueTone.Ok else ValueTone.Warn,
                        first = idx == 0,
                    ) { openPermissionRow(row) }
                }
            }
        }
        GroupLabel("Transport & health · ${health.count { it.ready }} of ${health.size} ready")
        GroupCard {
            health.forEachIndexed { idx, row ->
                ListRow(
                    title = row.title,
                    subtitle = row.detail,
                    value = if (row.ready) "Ready" else "Needs setup",
                    valueTone = if (row.ready) ValueTone.Ok else ValueTone.Warn,
                    first = idx == 0,
                ) { openHealthRow(row.id) }
            }
        }
        Spacer(Modifier.height(8.dp))
        FooterNote(
            "Score counts every visible permission row plus storage, Shizuku/wireless ADB, " +
                "network, and provider. Rows Android says do not apply on this phone are not counted. " +
                "Shizuku and wireless debugging are alternatives: either one ready is enough."
        )
    }
}
