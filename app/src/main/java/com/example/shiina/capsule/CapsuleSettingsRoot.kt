package com.example.shiina.capsule

import android.content.Context
import android.content.Intent
import android.provider.Settings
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import com.example.shiina.settings.DeviceAccess
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RowValue
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.components.settingsFocus
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType

/**
 * P171 overlay-permission explainer root.
 *
 * Live-checks [DeviceAccess.overlayGranted] (which reads
 * `Settings.canDrawOverlays`) and re-checks on RESUME, so returning from the
 * system overlay page shows the fresh state. The button opens
 * `ACTION_MANAGE_OVERLAY_PERMISSION` for this package via
 * [DeviceAccess.overlaySettingsIntent]. Granted state is honest: the row
 * says On only when the platform really granted it.
 */
@Composable
fun CapsulePermissionRoot() {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    var granted by remember(context) { mutableStateOf(DeviceAccess.overlayGranted(context)) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = DeviceAccess.overlayGranted(context)
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(c.surface)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Display over other apps", style = ShiinaType.Body, color = c.ink)
                Text(
                    if (granted) "On — the capsule can draw over other apps."
                    else "Off — the capsule cannot show until you allow it.",
                    style = ShiinaType.Caption, color = c.ink3,
                )
            }
            RowValue(
                text = if (granted) "On" else "Off",
                tone = if (granted) ValueTone.Ok else ValueTone.Plain,
            )
        }
        if (!granted) {
            Spacer(Modifier.height(10.dp))
            Text(
                "Shiina needs the “Display over other apps” permission to show " +
                    "the floating capsule. Android asks on its own settings page; " +
                    "Shiina cannot grant it itself.",
                style = ShiinaType.Caption, color = c.ink2,
            )
            Spacer(Modifier.height(10.dp))
            ShiinaButton(
                text = "Allow display over other apps",
                large = false,
                onClick = {
                    runCatching {
                        context.startActivity(DeviceAccess.overlaySettingsIntent(context))
                    }.onFailure {
                        CapsuleStateHolder.publishNote("Could not open the overlay settings page.")
                    }
                },
            )
        }
    }
}

/**
 * P173 capsule settings root (fixed top + bottom rows, scrollable middle).
 *
 * Top rows: master capsule switch (persisted here; starting/stopping the
 * service is the host's job via CapsuleStateHolder.onSetEnabled), overlay
 * permission row (live check; tap opens the system page), hold-to-talk
 * switch (persisted; off = honest note in the chat card and no listening).
 * Middle: the four shortcut slots in persisted order with up/down reorder
 * buttons and a swap-picker dialog (fixed actions + Hide; SAVED_TASK ids
 * are host-assigned and shown as stored), then the [CapsuleShortcutsPrefs]
 * dock tiles (IMP-168) with the same reorder/picker shape writing
 * [CapsuleShortcutsPrefs.loadDockSlots] instead. Bottom: honest wiring note.
 *
 * The host registers this page behind its Floating capsule route later;
 * nothing here starts the service directly.
 */
@Composable
fun CapsuleSettingsRoot(onBack: () -> Unit, focusKey: String? = null) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    var enabled by remember(context) { mutableStateOf(CapsuleShortcutsPrefs.isCapsuleEnabled(context)) }
    var holdToTalk by remember(context) { mutableStateOf(CapsuleShortcutsPrefs.isHoldToTalkEnabled(context)) }
    var slots by remember(context) { mutableStateOf(CapsuleShortcutsPrefs.loadSlots(context)) }
    // IMP-168: quick-action dock tiles (persisted separately from the arc).
    var dockSlots by remember(context) { mutableStateOf(CapsuleShortcutsPrefs.loadDockSlots(context)) }
    var granted by remember(context) { mutableStateOf(DeviceAccess.overlayGranted(context)) }
    var pickingSlot by remember(context) { mutableStateOf<Int?>(null) }
    var pickingDockSlot by remember(context) { mutableStateOf<Int?>(null) }
    // Polish (P225 in-page focus): deep-link focus scrolls to the named row.
    var focusY by remember { mutableStateOf<Float?>(null) }

    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = DeviceAccess.overlayGranted(context)
                enabled = CapsuleShortcutsPrefs.isCapsuleEnabled(context)
                holdToTalk = CapsuleShortcutsPrefs.isHoldToTalkEnabled(context)
                slots = CapsuleShortcutsPrefs.loadSlots(context)
                dockSlots = CapsuleShortcutsPrefs.loadDockSlots(context)
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    PlainPage(title = "Floating capsule", onBack = onBack, focusKey = focusKey, focusTargetY = focusY) {
        // --- fixed top rows ---
        GroupLabel("Capsule")
        GroupCard(
            // IMP-075: idle-opacity/card-size/hide-at-edge/hide-in-fullscreen/
            // quick-settings have no rows on this page (those behaviors live
            // in CapsuleService / the QS tile, not here) — anchor them to the
            // master capsule card so a search/deep-link landing still scrolls
            // and highlights the capsule's own controls instead of nowhere.
            modifier = Modifier
                .settingsFocus(com.example.shiina.settings2.SettingsFocusKey.CAPSULE_IDLE_OPACITY, focusKey) { focusY = it }
                .settingsFocus(com.example.shiina.settings2.SettingsFocusKey.CAPSULE_CARD_SIZE, focusKey) { focusY = it }
                .settingsFocus(com.example.shiina.settings2.SettingsFocusKey.CAPSULE_HIDE_AT_EDGE, focusKey) { focusY = it }
                .settingsFocus(com.example.shiina.settings2.SettingsFocusKey.CAPSULE_HIDE_FULLSCREEN, focusKey) { focusY = it }
                .settingsFocus(com.example.shiina.settings2.SettingsFocusKey.CAPSULE_QUICK_SETTINGS, focusKey) { focusY = it },
        ) {
            SwitchRow(
                title = "Floating capsule",
                subtitle = if (enabled) "On — show the capsule overlay."
                else "Off — no capsule overlay is shown.",
                checked = enabled,
                first = true,
                onCheckedChange = { next ->
                    // #82: one toggle handler. SettingsPrefs.setFloatingCapsule
                    // writes the canonical capsule prefs (service/QS tile/
                    // restore-wish) and the settings-document mirror in the
                    // same call; the switch settles from that write-through
                    // result instead of flipping a local flag first.
                    val written = SettingsPrefs.setFloatingCapsule(context, next)
                    enabled = written
                    // Service start/stop is the host's job (P173).
                    CapsuleStateHolder.fireSetEnabled(written)
                },
            )
            ListRow(
                title = "Display over other apps",
                subtitle = if (granted) "Allowed."
                else "Not allowed — tap to open the system page.",
                icon = ShiinaIcons.Ring,
                value = if (granted) "On" else "Off",
                valueTone = if (granted) ValueTone.Ok else ValueTone.Plain,
                chevron = !granted,
                onClick = if (granted) null else {
                    {
                        runCatching {
                            context.startActivity(DeviceAccess.overlaySettingsIntent(context))
                        }.onFailure {
                            CapsuleStateHolder.publishNote("Could not open the overlay settings page.")
                        }
                    }
                },
            )
            SwitchRow(
                title = "Hold to talk in capsule",
                subtitle = if (holdToTalk) "Press and hold the mic in the capsule card to talk."
                else "Off — the capsule card is text-only; no listening starts.",
                checked = holdToTalk,
                modifier = Modifier.settingsFocus(com.example.shiina.settings2.SettingsFocusKey.CAPSULE_HOLD_TO_TALK, focusKey) { focusY = it },
                onCheckedChange = { next ->
                    holdToTalk = next
                    CapsuleShortcutsPrefs.setHoldToTalkEnabled(context, next)
                },
            )
        }

        // --- shortcut slots (persisted order; up/down + swap picker) ---
        GroupLabel("Shortcut slots")
        GroupCard {
            slots.forEachIndexed { index, slotId ->
                SlotRow(
                    label = CapsuleShortcutsPrefs.labelFor(slotId),
                    slotId = slotId,
                    first = index == 0,
                    canMoveUp = index > 0,
                    canMoveDown = index < slots.lastIndex,
                    onMoveUp = {
                        CapsuleShortcutsPrefs.moveSlot(context, index, -1)
                        slots = CapsuleShortcutsPrefs.loadSlots(context)
                    },
                    onMoveDown = {
                        CapsuleShortcutsPrefs.moveSlot(context, index, 1)
                        slots = CapsuleShortcutsPrefs.loadSlots(context)
                    },
                    onPick = { pickingSlot = index },
                )
            }
        }
        Text(
            "Order is saved on this device. Saved-task slots are assigned by the host task picker.",
            style = ShiinaType.Hint, color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )

        // IMP-168: quick-action dock tiles. Same editor shape as the arc
        // (up/down + swap picker, persisted immediately), but writing the
        // dock list the expanded capsule dock renders. Defaults: Ask
        // Screen, Voice note, New chat, Clipboard Ask. Stop task is only
        // auto-added while a task is running, never persisted here.
        GroupLabel("Quick-action dock")
        GroupCard {
            dockSlots.forEachIndexed { index, slotId ->
                SlotRow(
                    label = CapsuleShortcutsPrefs.labelFor(slotId),
                    slotId = slotId,
                    first = index == 0,
                    canMoveUp = index > 0,
                    canMoveDown = index < dockSlots.lastIndex,
                    onMoveUp = {
                        CapsuleShortcutsPrefs.moveDockSlot(context, index, -1)
                        dockSlots = CapsuleShortcutsPrefs.loadDockSlots(context)
                    },
                    onMoveDown = {
                        CapsuleShortcutsPrefs.moveDockSlot(context, index, 1)
                        dockSlots = CapsuleShortcutsPrefs.loadDockSlots(context)
                    },
                    onPick = { pickingDockSlot = index },
                )
            }
        }
        Text(
            "These four tiles show when the collapsed capsule is tapped. " +
                "Defaults are Ask Screen, Voice note, New chat and Clipboard Ask.",
            style = ShiinaType.Hint, color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )

        // The overlay permission switch itself lives on the Permissions
        // page; the row at the top of this page is the contextual shortcut.

        // --- fixed bottom note ---
        Spacer(Modifier.height(16.dp))
        Text(
            "Turning the capsule on saves the switch and asks the app to start " +
                "the overlay service; the service itself starts only when the " +
                "app host wires it and the permission above is on.",
            style = ShiinaType.Hint, color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }

    pickingSlot?.let { index ->
        SlotPickerDialog(
            currentSlotId = slots.getOrNull(index).orEmpty(),
            onDismiss = { pickingSlot = null },
            onPick = { slotId ->
                CapsuleShortcutsPrefs.setSlot(context, index, slotId)
                slots = CapsuleShortcutsPrefs.loadSlots(context)
                pickingSlot = null
            },
        )
    }

    pickingDockSlot?.let { index ->
        SlotPickerDialog(
            currentSlotId = dockSlots.getOrNull(index).orEmpty(),
            onDismiss = { pickingDockSlot = null },
            onPick = { slotId ->
                CapsuleShortcutsPrefs.setDockSlot(context, index, slotId)
                dockSlots = CapsuleShortcutsPrefs.loadDockSlots(context)
                pickingDockSlot = null
            },
        )
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    first: Boolean = false,
    modifier: Modifier = Modifier,
    onCheckedChange: (Boolean) -> Unit,
) {
    val c = LocalShiinaColors.current
    Column(modifier = modifier) {
        if (!first) {
            Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(0.5.dp).background(c.hair))
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = ShiinaType.Body, color = c.ink)
                Text(subtitle, style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(top = 2.dp))
            }
            Spacer(Modifier.width(8.dp))
            ShiinaSwitch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
}

@Composable
private fun SlotRow(
    label: String,
    slotId: String,
    first: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onPick: () -> Unit,
) {
    val c = LocalShiinaColors.current
    Column {
        if (!first) {
            Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(0.5.dp).background(c.hair))
        }
        Row(
            Modifier.fillMaxWidth()
                .clickable { onPick() }
                .padding(horizontal = 16.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(label, style = ShiinaType.Body, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(capsuleSlotDescription(slotId), style = ShiinaType.Caption, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            SmallTextButton(text = "↑", enabled = canMoveUp, onClick = onMoveUp)
            Spacer(Modifier.width(4.dp))
            SmallTextButton(text = "↓", enabled = canMoveDown, onClick = onMoveDown)
            Spacer(Modifier.width(12.dp))
            Text("Change", style = ShiinaType.Label, color = c.accent, maxLines = 1)
        }
    }
}

/**
 * IMP-048: friendly subtitle for a stored shortcut slot id, shown under
 * its label in settings instead of the raw id (e.g. `NEW_CHAT`).
 * Descriptions mirror the actions wired in the capsule host
 * (`ShiinaApp` onSlotAction / `CapsuleService` onSlotAction): fixed
 * actions map to what tapping the tile does; a saved task names the
 * task (its id stays the honest fallback inside [CapsuleShortcutsPrefs.labelFor]).
 */
private fun capsuleSlotDescription(slotId: String): String = when {
    slotId == CapsuleShortcutsPrefs.SLOT_NEW_CHAT -> "Starts a new chat"
    slotId == CapsuleShortcutsPrefs.SLOT_VOICE_CALL -> "Opens a voice call"
    slotId == CapsuleShortcutsPrefs.SLOT_VOICE_NOTE -> "Opens a voice note"
    slotId == CapsuleShortcutsPrefs.SLOT_STOP_TASK -> "Stops the running task"
    slotId == CapsuleShortcutsPrefs.SLOT_TEACH -> "Opens Teach"
    slotId == CapsuleShortcutsPrefs.SLOT_OPEN_SHIINA -> "Opens Shiina"
    slotId == CapsuleShortcutsPrefs.SLOT_ASK_SCREEN -> "Captures the screen to ask about it"
    slotId == CapsuleShortcutsPrefs.SLOT_CLIPBOARD_ASK -> "Asks about clipboard text"
    slotId == CapsuleShortcutsPrefs.SLOT_HIDE -> "Hides the capsule"
    slotId.startsWith(CapsuleShortcutsPrefs.SAVED_TASK_PREFIX) ->
        "Runs saved task: ${CapsuleShortcutsPrefs.labelFor(slotId)}"
    else -> CapsuleShortcutsPrefs.labelFor(slotId)
}

@Composable
private fun SmallTextButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Box(
        Modifier.size(36.dp).clip(RoundedCornerShape(10.dp))
            .background(c.fill)
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = ShiinaType.Body, color = if (enabled) c.ink else c.ink3, maxLines = 1)
    }
}

/** Swap-picker: fixed actions + Hide. A stored SAVED_TASK id stays shown as current. */
@Composable
private fun SlotPickerDialog(
    currentSlotId: String,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    val c = LocalShiinaColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose shortcut", style = ShiinaType.BodyStrong, color = c.ink) },
        text = {
            Column {
                CapsuleShortcutsPrefs.FIXED_SLOT_IDS.forEach { slotId ->
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable { onPick(slotId) }
                            .padding(horizontal = 4.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            CapsuleShortcutsPrefs.labelFor(slotId),
                            style = ShiinaType.Body,
                            color = if (slotId == currentSlotId) c.accent else c.ink,
                            modifier = Modifier.weight(1f),
                        )
                        if (slotId == currentSlotId) {
                            Text("Current", style = ShiinaType.Caption, color = c.accent)
                        }
                    }
                }
                if (currentSlotId.startsWith(CapsuleShortcutsPrefs.SAVED_TASK_PREFIX)) {
                    Text(
                        "Current saved task: ${CapsuleShortcutsPrefs.labelFor(currentSlotId)}",
                        style = ShiinaType.Caption, color = c.ink3,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = c.ink) }
        },
        dismissButton = {},
    )
}

/** Package-scoped overlay settings intent (same target as DeviceAccess, kept explicit for the report). */
fun capsuleOverlayPermissionIntent(context: Context): Intent =
    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
        data = android.net.Uri.parse("package:${context.packageName}")
    }
