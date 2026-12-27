package com.example.shiina.keepalive

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.runtime.DisposableEffect
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainCardSpacer
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * P239 keep-alive root (host wires routing + the manifest block below).
 *
 * Every row is live system state, re-read while the page is open:
 * - Battery-optimisation exemption: PowerManager.isIgnoringBatteryOptimizations.
 * - Exact alarms: AlarmManager.canScheduleExactAlarms (API 31+; "Not applicable" below).
 * - Foreground-service state: ActivityManager.getRunningServices contains
 *   KeepAliveService — the same query the service's own process can make.
 * - Manifest declaration: the GET_PERMISSIONS dump of the installed APK.
 *
 * Start/Stop send only the real service intent (explicit component intent
 * to [KeepAliveService]). Honest note, shown on the page itself: the
 * service does no work itself — it holds a notification so the process is
 * ranked warm. It is NOT "protection": Doze, App Standby, OEM battery
 * killers, force-stop, and swipe-kill can still end the process; the
 * exemption/exact-alarm rows above are the system levers that reduce
 * (not remove) that risk.
 */
@Composable
fun KeepAliveRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    // IMP-028: refresh on resume (returning from a system settings page)
    // plus a slow 3s IO poll while RESUMED, instead of a 500ms Main-thread
    // loop that kept querying ActivityManager/PackageManager while
    // backgrounded. Tick still drives re-reads below.
    var tick by remember { mutableStateOf(0) }
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) tick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(3_000)
            tick++
        }
    }
    var notice by remember { mutableStateOf<String?>(null) }
    // IMP-028: PackageManager/ActivityManager reads in readState stay off
    // Main; the previous state renders until the IO read lands. Keep the
    // ON_RESUME + 3s tick triggers above.
    val state by produceState(
        initialValue = KeepAliveState(
            ignoringBatteryOptimizations = false,
            canScheduleExactAlarms = null,
            serviceRunning = false,
            foregroundServiceDeclared = false,
            canPostNotifications = false,
        ),
        context,
        tick,
    ) {
        value = withContext(Dispatchers.IO) { KeepAliveService.readState(context) }
    }

    fun startService() {
        // IMP-138: tryStart guards ForegroundServiceStartNotAllowedException
        // (API 31+ background start) and reports false instead of throwing.
        val sent = KeepAliveService.tryStart(context)
        notice = if (sent) {
            "Start sent. If the manifest block below is not wired yet, Android 14+ will refuse and log the failure — the row above shows the real state either way."
        } else {
            "Could not start keep-alive: foreground start not allowed (background-start restriction?) — see log."
        }
        tick++
    }

    fun stopService() {
        notice = runCatching {
            context.stopService(KeepAliveService.startIntent(context))
            "Stop sent."
        }.fold(
            onSuccess = { it },
            onFailure = { "Could not stop keep-alive: ${it.message ?: it.javaClass.simpleName}" },
        )
        tick++
    }

    PlainPage(title = "Keep-alive", onBack = onBack) {
        Text(
            "Keep-alive holds a visible notification so Android ranks Shiina's process warm. " +
                "The service does no work itself — no network, wake locks, or timers. " +
                "It is not protection: Doze, App Standby, and force-stop can still end it. " +
                "Battery, exact alarms, and notifications live on the Permissions page; " +
                "this page owns only the service itself.",
            style = ShiinaType.Hint,
            color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )

        GroupLabel("Live state")
        GroupCard {
            ListRow(
                title = "Keep-alive service",
                subtitle = "ActivityManager.getRunningServices",
                first = true,
                value = if (state.serviceRunning) "Running" else "Not running",
                valueTone = if (state.serviceRunning) ValueTone.Plain else ValueTone.Warn,
                chevron = false,
            )
            ListRow(
                title = "Declared in manifest",
                subtitle = "FOREGROUND_SERVICE in the installed APK (GET_PERMISSIONS dump)",
                value = if (state.foregroundServiceDeclared) "Declared" else "Not declared",
                valueTone = if (state.foregroundServiceDeclared) ValueTone.Plain else ValueTone.Warn,
                chevron = false,
            ) {}
            // #89: battery / exact alarms / notifications are Permissions-owned
            // (one owner per system fact) — pointer only, no second read.
            ListRow(
                title = "Battery, exact alarms & notifications",
                subtitle = "Live on the Permissions page",
                chevron = false,
            ) {}
        }

        Spacer(Modifier.height(8.dp))
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            ShiinaButton(text = "Start keep-alive", onClick = { startService() }, enabled = !state.serviceRunning)
            Spacer(Modifier.height(10.dp))
            ShiinaButton(text = "Stop keep-alive", onClick = { stopService() }, enabled = state.serviceRunning)
            if (notice != null) {
                Spacer(Modifier.height(10.dp))
                Text(notice!!, style = ShiinaType.Caption, color = c.ink3)
            }
        }

        GroupLabel("Doze & battery behaviour")
        GroupCard {
            KeepAliveTextRow(
                first = true,
                text = "Doze (Android 6+): when the screen is off and the phone is still, Android defers network, jobs, syncs, and most alarms to maintenance windows. A foreground service keeps its process alive but does not repeal Doze for other work.",
            )
            KeepAliveTextRow(
                text = "Battery exemption: “Exempt” on the Permissions page means Android has taken Shiina off the battery-optimisation list at your request, so Doze/App Standby treat it more leniently. It does not stop force-stop, swipe-kill, or aggressive OEM battery managers, which can still kill the process.",
            )
            KeepAliveTextRow(
                text = "Exact alarms: without the exact-alarm grant (Permissions page), alarms you set fire inside Doze windows instead of on the second (Android 12+).",
            )
            KeepAliveTextRow(
                text = "Restart: the service is START_STICKY, so if the system kills it under memory pressure Android recreates it with a null intent and re-posts the notification. Force-stop is different: Android blocks the app until you open it again, and no service can override that.",
            )
            KeepAliveTextRow(
                text = "Low memory: on a critical memory trim the service stops itself cleanly instead of fighting the system; START_STICKY brings it back when memory allows.",
            )
        }

        PlainCardSpacer()
        FooterNote(
            "Start/Stop send only the real KeepAliveService intent. The manifest block " +
                "(FOREGROUND_SERVICE + type permission + specialUse service entry) is declared " +
                "in AndroidManifest.xml; the service row still reads live system state, so a refused start shows as not-running rather than a claimed success."
        )
    }
}

@Composable
private fun KeepAliveTextRow(text: String, first: Boolean = false) {
    val c = LocalShiinaColors.current
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        if (!first) Spacer(Modifier.height(2.dp))
        Text(text, style = ShiinaType.Caption, color = c.ink3)
    }
}
