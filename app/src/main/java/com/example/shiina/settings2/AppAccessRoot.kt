package com.example.shiina.settings2

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.example.shiina.settings.AccessRow
import com.example.shiina.settings.DeviceAccess
import com.example.shiina.settings.DeviceExtras
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ValueTone

/**
 * P227 AppAccess destination — settings2 root (UNWIRED: the live AppAccess
 * destination is `ShiinaApp` `Route.AppAccess` -> `settings/AppAccessScreen`,
 * host-owned `ShiinaApp.kt`; this root has no caller yet).
 *
 * Parity version of that screen: every row comes from the public
 * [DeviceAccess.rows] API (label, granted, supported, settingsIntent) and
 * tapping a supported row opens that real system settings page — the same
 * `row.settingsIntent` mechanism `PermissionsPage` uses. The installed-app
 * count is the real [DeviceExtras.installedAppCount] label. No row invents
 * a state. BLOCKED host piece: a `ShiinaApp` route/branch mounting this
 * root (host-owned), if the host wants this version instead of AppAccessScreen.
 */
@Composable
fun AppAccessRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val rows = remember(context) { DeviceAccess.rows(context) }
    val installed = remember(context) { DeviceExtras.installedAppCount(context) }

    PlainPage(title = "App access", onBack = onBack) {
        GroupLabel("Device access")
        GroupCard {
            rows.forEachIndexed { idx, row ->
                AppAccessRow(row, first = idx == 0) {
                    row.settingsIntent?.let { intent ->
                        runCatching { context.startActivity(intent) }
                    }
                }
            }
            if (rows.isEmpty()) {
                ListRow("Nothing to show", subtitle = "This phone reports no configurable access", first = true, chevron = false)
            }
        }
        GroupLabel("Installed apps")
        GroupCard {
            ListRow(
                "Installed apps",
                value = DeviceExtras.appAccessLabel(installed),
                first = true, chevron = false,
            )
        }
        FooterNote("Tap a row to open the Android page that controls it. State is re-read from the device when this page is shown.")
    }
}

@Composable
private fun AppAccessRow(row: AccessRow, first: Boolean, onOpen: () -> Unit) {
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
