package com.example.shiina.permissions2

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.delay

/**
 * P237 permission explainer (host wires routing; this file owns no manifest).
 *
 * ROUTING: MOUNTED — `ShiinaApp` `Route.PermissionExplainer` renders this
 * root (pushed from `PermissionsPage`'s `onOpenExplainer`). This file owns
 * no manifest entries; rows for permissions the manifest does not declare
 * say so and carry no button (see [PermissionExplainerData]).
 *
 * Every row is live: declared-or-not from the real GET_PERMISSIONS dump,
 * granted-or-not from live checkSelfPermission (plus the real special-access
 * APIs for exact alarm / install packages). Rows for permissions absent
 * from the manifest say so plainly and carry no button — Android cannot
 * grant what was never declared. Buttons open only real targets: the
 * runtime request dialog, the exact-alarm settings page, the notification
 * settings page, the unknown-sources page, or app-details settings.
 *
 * Refresh: rows re-read on a 500ms tick while the page is open (same
 * pattern as `settings/SettingsScreens.kt` PermissionsPage), so returning
 * from system settings or answering the runtime dialog shows the new
 * real state without a restart.
 */
@Composable
fun PermissionExplainerRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(500)
            tick++
        }
    }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val snapshots = remember(tick) { PermissionExplainerData.snapshots(context) }
    val declaredCount = snapshots.count { it.declared }
    val groups = remember(snapshots) { snapshots.groupBy { it.spec.group } }

    PlainPage(title = "Permissions explained", onBack = onBack) {
        Text(
            "Every row below is this phone's real state for Shiina: declared in the " +
                "installed manifest or not, and granted or not right now. " +
                "“Not declared in manifest” means Android has no switch for it — " +
                "it cannot be granted until the host declares it.",
            style = ShiinaType.Hint,
            color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        GroupCard {
            ListRow(
                "Declared in manifest",
                subtitle = "$declaredCount of ${snapshots.size} explainer rows are in the installed APK's manifest (GET_PERMISSIONS dump)",
                first = true,
                chevron = false,
            )
        }
        groups.forEach { (group, rowsInGroup) ->
            GroupLabel(group)
            GroupCard {
                rowsInGroup.forEachIndexed { idx, snapshot ->
                    PermissionExplainerRow(
                        snapshot = snapshot,
                        first = idx == 0,
                        onAskRuntime = { askPermission.launch(snapshot.spec.permission) },
                        onOpenIntent = { kind ->
                            PermissionExplainerData.intentFor(context, kind)?.let { intent ->
                                runCatching { context.startActivity(intent) }
                            }
                        },
                    )
                }
            }
        }
        FooterNote(
            "State re-reads by itself while this page is open. Exact alarms and install-packages " +
                "are special settings accesses, not runtime permissions — their rows open the " +
                "Android page that controls them."
        )
    }
}

@Composable
private fun PermissionExplainerRow(
    snapshot: PermissionSnapshot,
    first: Boolean,
    onAskRuntime: () -> Unit,
    onOpenIntent: (PermissionActionKind) -> Unit,
) {
    val c = LocalShiinaColors.current
    val (value, tone) = when (snapshot.state) {
        GrantState.GRANTED -> "Granted" to ValueTone.Plain
        GrantState.DENIED -> "Denied" to ValueTone.Warn
        GrantState.NOT_DECLARED -> "Not declared" to ValueTone.Warn
        GrantState.NOT_APPLICABLE -> "Not applicable" to ValueTone.Plain
    }
    val rationale = PermissionExplainerData.RATIONALE[snapshot.spec.permission].orEmpty()
    val actionKind = PermissionExplainerData.actionFor(snapshot)
    Column(modifier = Modifier.fillMaxWidth()) {
        ListRow(
            title = snapshot.spec.title,
            subtitle = snapshot.spec.permission,
            first = first,
            value = value,
            valueTone = tone,
            chevron = false,
            enabled = false,
        )
        Text(
            when (snapshot.state) {
                GrantState.NOT_DECLARED ->
                    "Not declared in manifest. ${snapshot.detail}."
                else -> snapshot.detail + "."
            },
            style = ShiinaType.Caption,
            color = c.ink3,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp),
        )
        if (rationale.isNotEmpty()) {
            Text(
                rationale,
                style = ShiinaType.Caption,
                color = c.ink3,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp),
            )
        }
        if (actionKind != null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(Modifier.weight(1f))
                ShiinaButton(
                    text = PermissionExplainerData.actionLabel(actionKind),
                    onClick = {
                        if (actionKind == PermissionActionKind.RUNTIME) onAskRuntime() else onOpenIntent(actionKind)
                    },
                    large = false,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}
