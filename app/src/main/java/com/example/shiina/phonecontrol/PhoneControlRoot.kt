package com.example.shiina.phonecontrol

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.shiina.cap.phone.vdisplay.VirtualScreenPanel
import com.example.shiina.phoneops.PhoneRecoverySection
import com.example.shiina.phoneops.PhoneSplashAndScreenOffSection
import com.example.shiina.settings.SettingsState
import com.example.shiina.settings2.SettingsFocusKey
import com.example.shiina.setup.rememberPhoneChecks
import com.example.shiina.setup.wirelessDebuggingSupported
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
 * Checklist #69 — `Route.PhoneControl`: the Phone control (status) page,
 * deduped to own only its own job ("can Shiina operate this phone?").
 *
 * Before (`settings/SettingsScreens.kt` `PhoneControlPage`): status card,
 * the virtual-display panel, a Wireless-debugging row reading one-shot
 * `DeviceExtras.wirelessDebuggingOn` ("Paired"/"Not paired") — a second,
 * different read of the wireless switch than the setup wizard's live
 * `adb_wifi_enabled` poll — a "Start from a computer (USB)" row jumping to
 * the Computer hub, an "Operating pace" row (the same pace that lives on
 * Phone operations #70 and as `Feature.PACE` #79), and its own inline
 * Skip-splash-ads switch writing the same `SettingsPrefs.skipSplashAds`
 * field as the Phone operations page and `Feature.SKIP_ADS` (#93).
 *
 * After: status card + "Finish setup" (only while not ready) → "Shiina's
 * screen" live panel → ONE Wireless debugging row from the wizard's live
 * checks (`rememberPhoneChecks`, tri-state On/Off/Not-on-this-phone, the
 * same read `phoneReadyNow` agrees with; row inert when unsupported) →
 * the #70-moved splash / screen-off group (single owner of the skip-ads
 * switch and the unlock-credential editor,
 * [PhoneSplashAndScreenOffSection]) → its Recovery radios beside it
 * ([PhoneRecoverySection]). Removed from this page as duplicates: the pace
 * row (pace-only Phone operations, [com.example.shiina.phoneops.PhoneOpsRoot],
 * and the `Feature.PACE` alias both stay), the USB-start row (the setup
 * wizard's own Computer screen / its `UsbStartCard`, and the Computer hub
 * reached from home — the row only ever hopped there), and the page-local
 * splash switch (its section now owns it verbatim).
 *
 * Guardrails: readiness comes only from the host's `state.phoneReady`
 * (mirroring `phoneReadyNow`); nothing here fakes a grant or a connection.
 * The wireless row follows setup's behaviour — tap opens setup only when
 * wireless debugging is supported on this phone, otherwise inert. The
 * unlock credential keeps the moved section's explicit Save/Remove/Cancel;
 * no field, key, or format changes anywhere (same `SettingsPrefs` /
 * `PhoneOpsPrefs` / `UnlockSwitch` writes as the old rows).
 *
 * Mounted at `Route.PhoneControl` (the old `settings/SettingsScreens.kt`
 * `PhoneControlPage` body and `setup/PhoneControlSection` were retired
 * with it); `settings2` search targets for SPLASH_SKIP already aim at
 * `SettingsPage.PhoneOps`, which resolves through the kept AppPace/PhoneOps
 * alias to the pace page — the splash group itself lives here.
 */
@Composable
fun PhoneControlRoot(
    state: SettingsState,
    onBack: () -> Unit,
    onOpenSetup: () -> Unit,
    onOpenWireless: () -> Unit = onOpenSetup,
    focusKey: String? = null,
) {
    val c = LocalShiinaColors.current
    var focusY by remember { mutableStateOf<Float?>(null) }
    // The wizard's live read (2s poll + resume): the same source the setup
    // checklist and `phoneReadyNow` use, so this row can never disagree
    // with them the way the old one-shot read could.
    val checks = rememberPhoneChecks()

    PlainPage(title = "Phone control", onBack = onBack, focusKey = focusKey, focusTargetY = focusY) {
        // Status — the one job this page owns. Readiness is the host's
        // mirrored `phoneReadyNow` value; never derived locally here.
        Surface(color = c.surface, shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(if (state.phoneReady) c.ok else c.warnSolid))
                    Spacer(Modifier.width(10.dp))
                    Text(if (state.phoneReady) "Shiina can use this phone" else "Shiina can’t use this phone yet", style = ShiinaType.BodyStrong, color = c.ink)
                }
                Spacer(Modifier.height(6.dp))
                Text(if (state.phoneReady) "Connected" else "Finish setup to let Shiina operate this phone.", style = ShiinaType.Caption, color = c.ink3)
                if (!state.phoneReady) {
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.clip(RoundedCornerShape(10.dp)).background(c.fill).clickable { onOpenSetup() }.padding(horizontal = 14.dp, vertical = 8.dp)) {
                        Text("Finish setup", style = ShiinaType.Caption.copy(fontWeight = FontWeight.Medium), color = c.ink)
                    }
                }
            }
        }

        // The virtual-display panel (live frame + Turn on/button menu):
        // this status page is its home, as painted on the old page.
        GroupLabel("Shiina's screen")
        VirtualScreenPanel()

        // The one wireless read: support-aware tri-state from the live
        // checks. Tap opens setup only where wireless debugging exists;
        // on a phone without it the row shows "Not on this phone" and does
        // nothing (the wizard's Computer/USB route is setup's own).
        GroupCard(
            modifier = Modifier.settingsFocus(SettingsFocusKey.WIRELESS, focusKey) { focusY = it },
        ) {
            ListRow(
                "Wireless debugging",
                icon = ShiinaIcons.Link,
                value = when (checks.wirelessDebugging) {
                    true -> "On"; false -> "Off"; null -> "Not on this phone"
                },
                valueTone = when (checks.wirelessDebugging) {
                    true -> ValueTone.Ok; false -> ValueTone.Warn; null -> ValueTone.Plain
                },
                first = true,
            ) { if (wirelessDebuggingSupported(checks)) onOpenWireless() }
        }

        // #70's moved group: skip-splash + screen-off/lock (wake switch,
        // credential editor, battery/lock-screen rows) in their one home,
        // where "phone control must be on" is already the status card
        // above. Focus anchors (splash_skip / lock_screen_*) forward here
        // so search/deep-link jumps land on the moved rows.
        PhoneSplashAndScreenOffSection(focusKey = focusKey, onFocusPosition = { focusY = it })
        // Recovery decides what happens when the screen cannot be handled
        // — beside wake/unlock, not beside pace (#70 extract).
        PhoneRecoverySection(focusKey = focusKey, onFocusPosition = { focusY = it })
    }
}
