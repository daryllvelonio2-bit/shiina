package com.example.shiina.permissions2

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainLazyPage
import com.example.shiina.ui.components.RowPill
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.components.lazyGroupRowShape
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * Permission explainer — one scannable why-list (checklist #68).
 *
 * ROUTING: MOUNTED — `ShiinaApp` `Route.PermissionExplainer` renders this
 * root (pushed from `PermissionsPage`'s `onOpenExplainer`). This file owns
 * no manifest entries; rows for permissions the manifest does not declare
 * say so and carry no action (see [PermissionExplainerData]).
 *
 * One list, grouped by use (`PermissionSpec.group`): each row is the real
 * permission name with its live granted/denied/not-declared state, a one-line
 * why (+ what stays off without it, from [PermissionExplainerData.RATIONALE],
 * followed by the live-API detail that says which API reported what), and —
 * only when a real target exists — the action to grant/open it, as the row's
 * end pill. "Off means the feature is off": nothing here grants in-app; a
 * denied or not-declared permission simply leaves its feature reporting
 * permission denied.
 *
 * Every row is live: declared-or-not from the real GET_PERMISSIONS dump,
 * granted-or-not from live checkSelfPermission (plus the real special-access
 * APIs for exact alarm / install packages). Actions open only real targets:
 * the runtime request dialog, the exact-alarm settings page, the notification
 * settings page, the unknown-sources page, or app-details settings.
 *
 * Refresh: rows re-read on ON_RESUME (returning from a system settings page
 * or after the runtime dialog), so the new real state shows without a
 * restart and no polling runs while backgrounded.
 *
 * IMP-007: the page body is [PlainLazyPage] — rows are keyed lazy items
 * tiled with [lazyGroupRowShape] so each group still reads as one card,
 * instead of composing every row (and its rationale text) eagerly.
 */
@Composable
fun PermissionExplainerRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    var tick by remember { mutableStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) tick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val snapshots = remember(tick) { PermissionExplainerData.snapshots(context) }
    val declaredCount = snapshots.count { it.declared }
    val groups = remember(snapshots) { snapshots.groupBy { it.spec.group } }

    PlainLazyPage(title = "Permissions explained", onBack = onBack) {
        item {
            Text(
                "Every row below is this phone's real state for Shiina: declared in the " +
                    "installed manifest or not, and granted or not right now. " +
                    "“Not declared in manifest” means Android has no switch for it — " +
                    "it cannot be granted until the host declares it.",
                style = ShiinaType.Hint,
                color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        groups.forEach { (group, rowsInGroup) ->
            item(key = "group:$group", contentType = { "label" }) {
                GroupLabel(group)
            }
            itemsIndexed(
                items = rowsInGroup,
                key = { _, snapshot -> "perm:${snapshot.spec.permission}" },
                contentType = { _, _ -> "permission-row" },
            ) { idx, snapshot ->
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .clip(lazyGroupRowShape(idx, rowsInGroup.size))
                        .background(c.surface)
                        .padding(bottom = if (idx == rowsInGroup.lastIndex) 8.dp else 0.dp),
                ) {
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
        item(key = "footer") {
            FooterNote(
                "$declaredCount of ${snapshots.size} explainer rows are in the installed APK's manifest (GET_PERMISSIONS dump). " +
                    "State re-reads when you return to this page. Exact alarms and install-packages " +
                    "are special settings accesses, not runtime permissions — their rows open the " +
                    "Android page that controls them."
            )
        }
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
        // IMP-113: the selected-photos spec in a granted state is a partial
        // grant ("Select photos and videos"), shown as "Partial" not a full grant.
        GrantState.GRANTED -> if (snapshot.spec.permission == "android.permission.READ_MEDIA_VISUAL_USER_SELECTED") {
            "Partial" to ValueTone.Ok
        } else {
            "Granted" to ValueTone.Plain
        }
        GrantState.DENIED -> "Denied" to ValueTone.Warn
        GrantState.NOT_DECLARED -> "Not declared" to ValueTone.Warn
        GrantState.NOT_APPLICABLE -> "Not applicable" to ValueTone.Plain
    }
    val rationale = PermissionExplainerData.RATIONALE[snapshot.spec.permission].orEmpty()
    val actionKind = PermissionExplainerData.actionFor(snapshot)
    // One why-line under the row: the rationale (why + what stays off without
    // it) first, then the live-API detail. The not-declared prefix is kept
    // verbatim — these rows honestly have no switch to open.
    val detailLine = if (snapshot.state == GrantState.NOT_DECLARED) {
        "Not declared in manifest. ${snapshot.detail}."
    } else {
        snapshot.detail + "."
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        ListRow(
            title = snapshot.spec.title,
            subtitle = snapshot.spec.permission,
            first = first,
            value = value,
            valueTone = tone,
            chevron = false,
            enabled = false,
            trailing = {
                if (actionKind != null) {
                    RowPill(
                        text = PermissionExplainerData.actionLabel(actionKind),
                        onClick = {
                            if (actionKind == PermissionActionKind.RUNTIME) onAskRuntime() else onOpenIntent(actionKind)
                        },
                    )
                }
            },
        )
        if (rationale.isNotEmpty()) {
            Text(
                rationale,
                style = ShiinaType.Caption,
                color = c.ink3,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp),
            )
        }
        Text(
            detailLine,
            style = ShiinaType.Caption,
            color = c.ink3,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 10.dp),
        )
    }
}
