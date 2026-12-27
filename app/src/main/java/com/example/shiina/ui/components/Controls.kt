package com.example.shiina.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.shiina.R
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaSpacing
import com.example.shiina.ui.theme.ShiinaType
import com.example.shiina.ui.theme.reducedAwareMillis
import com.example.shiina.ui.theme.rememberReducedMotion

/**
 * IMP-075: the [PlainPage]-owned focus requester, provided around page
 * content so [settingsFocus] anchors can attach to it without any caller
 * naming the experimental [BringIntoViewRequester] type.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
val LocalSettingsFocusRequester = androidx.compose.runtime.compositionLocalOf<BringIntoViewRequester?> { null }

/** PlainList page: 56dp TopBar + scrolling column, 16dp page padding, cards radius 22. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun PlainPage(
    title: String,
    onBack: (() -> Unit)? = null,
    right: @Composable () -> Unit = {},
    focusKey: String? = null,
    focusTargetY: Float? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalShiinaColors.current
    val scroll = rememberScrollState()
    var containerY by remember { mutableStateOf(0f) }
    val density = LocalDensity.current
    // IMP-053: system Back on a pushed PlainPage pops via onBack instead
    // of falling through to the root handler (quit prompt / root pop).
    if (onBack != null) {
        androidx.activity.compose.BackHandler { onBack() }
    }
    // IMP-047: jump instantly under reduced motion instead of animating.
    val reducedMotion = rememberReducedMotion()
    // IMP-075: PlainPage owns the focus bring-into-view requester and
    // provides it to [settingsFocus] anchors via LocalSettingsFocusRequester,
    // so the experimental type never appears in caller signatures.
    val focusRequester = remember { BringIntoViewRequester() }
    LaunchedEffect(focusKey, focusTargetY, containerY, reducedMotion) {
        val y = focusTargetY ?: return@LaunchedEffect
        val offset = with(density) { ((y - containerY) - 72.dp.toPx()).toInt().coerceAtLeast(0) }
        if (reducedMotion) scroll.scrollTo(offset) else scroll.animateScrollTo(offset)
        // IMP-075: also bring the anchor fully into view (covers tall cards).
        if (focusKey != null) runCatching { focusRequester.bringIntoView() }
    }
    Column(modifier = Modifier.fillMaxSize().background(c.bg)) {
        TopBar(title = title, onBack = onBack, right = right)
        // IMP-074: cap plain-list width on tablets/foldables (centered column).
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier.fillMaxHeight().widthIn(max = 680.dp).verticalScroll(scroll)
                .onGloballyPositioned { containerY = it.positionInRoot().y }
                .navigationBarsPadding().padding(horizontal = ShiinaSpacing.xl),
        ) {
            Spacer(Modifier.height(ShiinaSpacing.xs))
            androidx.compose.runtime.CompositionLocalProvider(LocalSettingsFocusRequester provides focusRequester) {
                content()
            }
            Spacer(Modifier.height(ShiinaSpacing.xxxl))
        }
        }
    }
}

/**
 * IMP-007: the lazy twin of [PlainPage] for long dynamic lists (50-200
 * rows), where the eager scroll column would compose every row up front.
 * Same chrome, 680dp tablet cap, horizontal padding and nav-bar inset as
 * [PlainPage]; the body is a [LazyColumn] so callers emit one
 * `item(key = ...)` / `itemsIndexed(...)` per row instead of composing the
 * whole list. Rows that used to tile inside one `GroupCard` tile as
 * separate items — use [lazyGroupRowShape] for their corner shape so the
 * stack still reads as one card. Deep-link focus here scrolls by item
 * [focusItemIndex] ([LazyListState.animateScrollToItem]); [PlainPage]'s
 * root-Y focus contract does not translate to a lazy list, so callers
 * whose focus key is not index-addressable keep [PlainPage].
 */
@Composable
fun PlainLazyPage(
    title: String,
    onBack: (() -> Unit)? = null,
    right: @Composable () -> Unit = {},
    focusItemIndex: Int? = null,
    content: LazyListScope.() -> Unit,
) {
    val c = LocalShiinaColors.current
    val state = rememberLazyListState()
    // Same Back behaviour as PlainPage (IMP-053).
    if (onBack != null) {
        androidx.activity.compose.BackHandler { onBack() }
    }
    // IMP-047: jump instantly under reduced motion instead of animating.
    val reducedMotion = rememberReducedMotion()
    LaunchedEffect(focusItemIndex) {
        val index = focusItemIndex ?: return@LaunchedEffect
        if (reducedMotion) state.scrollToItem(index) else state.animateScrollToItem(index)
    }
    Column(modifier = Modifier.fillMaxSize().background(c.bg)) {
        TopBar(title = title, onBack = onBack, right = right)
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                state = state,
                modifier = Modifier.fillMaxHeight().widthIn(max = 680.dp)
                    .navigationBarsPadding().padding(horizontal = ShiinaSpacing.xl),
                contentPadding = PaddingValues(
                    top = ShiinaSpacing.xs,
                    bottom = ShiinaSpacing.xxxl,
                ),
            ) {
                content()
            }
        }
    }
}

/**
 * IMP-007: corner shape for row [index] of [count] rows tiled with no gap
 * inside what used to be one `GroupCard` (radius 22dp, matching
 * [GroupCard]): rounded only on the first row's top / last row's bottom,
 * square in the middle, fully rounded for a single row. Pair with
 * `.clip(shape).background(c.surface)` per row, and give the last row the
 * card's bottom padding (`ShiinaSpacing.md`) before the clip.
 */
fun lazyGroupRowShape(index: Int, count: Int): RoundedCornerShape = when {
    count <= 1 -> RoundedCornerShape(22.dp)
    index <= 0 -> RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
    index >= count - 1 -> RoundedCornerShape(bottomStart = 22.dp, bottomEnd = 22.dp)
    else -> RoundedCornerShape(0.dp)
}

/** Slug for automation testTags (`settings/row|button|radio|chip/<slug>`).
 * Non-ASCII/emoji-only titles slug to empty; falls back to "item" so the
 * tag never degenerates to a bare `settings/row/` prefix shared by every
 * such row. Duplicate slugs within a screen stay possible by title design
 * (e.g. repeated "On"/"Off" radio options) — tag lookups must not assume
 * global uniqueness; use `onAllNodesWithTag` for those. */
private fun testTagSlug(text: String): String =
    text.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "item" }

/** Mark [key] as this [PlainPage]'s deep-link focus target when it equals [focusKey]:
 *  reports its root Y for the measured scroll and paints an accentSoft highlight
 *  behind the row/card so the landing reads at a glance. When [requester] is given
 *  the node also brings itself into view (host fires it via PlainPage). */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun Modifier.settingsFocus(
    key: String,
    focusKey: String?,
    onPosition: (Float) -> Unit,
): Modifier {
    if (focusKey != key) return this
    var modifier = this
        .testTag("settings/focus/$key")
        .background(LocalShiinaColors.current.accentSoft)
        .onGloballyPositioned { onPosition(it.positionInRoot().y) }
    val requester = LocalSettingsFocusRequester.current
    if (requester != null) modifier = modifier.bringIntoViewRequester(requester)
    return modifier
}

@Composable
fun TopBar(title: String, onBack: (() -> Unit)? = null, right: @Composable () -> Unit = {}) {
    // The model can turn off the standard app bar through settings_set. Keep the
    // status-bar inset so content does not slide under the status bar; Android's
    // back gesture still handles navigation without the on-screen back button.
    // IMP-001: read the header flag from the live StateFlow (seeded from the
    // cached snapshot / plaintext bootstrap mirror), so a recomposition never
    // re-reads SharedPreferences or the Keystore.
    val showHeader by SettingsPrefs.defaultHeaderFlow.collectAsState()
    if (!showHeader) {
        Spacer(Modifier.statusBarsPadding())
        return
    }
    val c = LocalShiinaColors.current
    Box(
        modifier = Modifier.fillMaxWidth().statusBarsPadding().height(56.dp).padding(horizontal = ShiinaSpacing.md),
    ) {
        Box(Modifier.align(Alignment.CenterStart)) {
            if (onBack != null) {
                // IMP-072: 48x48dp minimum touch target (was 40dp).
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    // IMP-038: ChevronLeft autoMirror flips this back glyph in RTL (ar/fa).
                    Icon(
                        com.example.shiina.ui.theme.ShiinaIcons.ChevronLeft,
                        contentDescription = stringResource(R.string.ui_back), tint = c.ink, modifier = Modifier.size(22.dp),
                    )
                }
            } else Spacer(Modifier.size(48.dp))
        }
        Text(
            title, style = ShiinaType.Title, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 52.dp)
                .semantics { heading() },
        )
        Box(Modifier.align(Alignment.CenterEnd)) { right() }
    }
}

@Composable
fun GroupLabel(text: String, modifier: Modifier = Modifier) {
    val c = LocalShiinaColors.current
    Text(
        text, style = ShiinaType.Label.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
        color = c.ink3, modifier = modifier.padding(start = ShiinaSpacing.xl, top = ShiinaSpacing.sm, bottom = ShiinaSpacing.md),
    )
}

@Composable
fun GroupCard(note: String? = null, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalShiinaColors.current
    Column(
        modifier = modifier.fillMaxWidth().padding(bottom = ShiinaSpacing.md)
            .clip(RoundedCornerShape(22.dp)).background(c.surface),
    ) {
        content()
        if (note != null) {
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(c.hair))
            Text(
                note, style = ShiinaType.Hint, color = c.ink3,
                modifier = Modifier.fillMaxWidth().background(c.fill).padding(horizontal = ShiinaSpacing.xl, vertical = ShiinaSpacing.base),
            )
        }
    }
}

@Composable
fun FooterNote(text: String) {
    val c = LocalShiinaColors.current
    Text(text, style = ShiinaType.Hint, color = c.ink3, modifier = Modifier.padding(horizontal = ShiinaSpacing.xl, vertical = ShiinaSpacing.md))
}

enum class ValueTone { Plain, Warn, Bad, Ok }

@Composable
fun RowValue(text: String, tone: ValueTone = ValueTone.Plain) {
    val c = LocalShiinaColors.current
    val color = when (tone) {
        ValueTone.Warn -> c.warn
        ValueTone.Bad -> c.bad
        // IMP-042: Ok must render green; the old fallthrough painted it ink3 grey.
        ValueTone.Ok -> c.ok
        else -> c.ink3
    }
    Text(text, style = ShiinaType.Value, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
fun ListRow(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    showIcon: Boolean = true,
    first: Boolean = false,
    value: String? = null,
    valueTone: ValueTone = ValueTone.Plain,
    chevron: Boolean = true,
    enabled: Boolean = true,
    danger: Boolean = false,
    valueDot: Boolean = false,
    /** M26: a small tag after the title (e.g. the access path "Remote" / "USB"); a long title is ellipsised, the tag stays. */
    titleTag: String? = null,
    trailing: @Composable () -> Unit = {},
    onClick: (() -> Unit)? = null,
) {
    val c = LocalShiinaColors.current
    Column {
        if (!first) {
            Box(
                Modifier.fillMaxWidth().padding(start = if (icon != null && showIcon) 60.dp else 16.dp)
                    .height(0.5.dp).background(c.hair),
            )
        }
        // M25: three slots (icon, title, trailing) measured against their own demands, so a short title
        // next to a long value keeps the whole value instead of a fixed 52% cut of the row.
        RowSlots(
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                .testTag("settings/row/${testTagSlug(title)}")
                .then(if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button) { onClick() } else Modifier)
                // Role is set only on the clickable node itself (above):
                // a merged semantics block here would swallow this row's
                // title/value text into a contentDescription and hide the
                // inner toggle/radio nodes that automation targets by tag.
                .semantics { stateDescription = if (onClick == null) "Not clickable" else if (enabled) "Button" else "Button, disabled" }
                .padding(horizontal = ShiinaSpacing.xl, vertical = 11.dp),
            icon = {
                if (icon != null && showIcon) {
                    // Bare outline icon in a 30dp slot (no tile fill in plain lists);
                    // text then starts at 60dp, aligned with the hairline above.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(30.dp), contentAlignment = Alignment.Center) {
                            Icon(
                                icon, contentDescription = null, tint = if (danger) c.bad else c.ink2,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        Spacer(Modifier.width(RowGap))
                    }
                }
            },
            title = {
                Column(Modifier.fillMaxWidth()) {
                    if (titleTag == null) {
                        Text(
                            title, style = ShiinaType.Body,
                            color = if (danger) c.bad else if (enabled) c.ink else c.ink3,
                        )
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                title, Modifier.weight(1f, fill = false), style = ShiinaType.Body,
                                color = if (danger) c.bad else if (enabled) c.ink else c.ink3,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                titleTag, Modifier.padding(start = ShiinaSpacing.md).clip(RoundedCornerShape(5.dp))
                                    .background(c.fill).padding(horizontal = ShiinaSpacing.sm, vertical = 1.dp),
                                style = ShiinaType.Caption, color = c.ink2, maxLines = 1,
                            )
                        }
                    }
                    if (subtitle != null) {
                        Text(subtitle, style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(top = ShiinaSpacing.xxs))
                    }
                }
            },
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (value != null) {
                        if (valueDot) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(c.bad))
                            Spacer(Modifier.width(ShiinaSpacing.sm))
                        }
                        RowValue(value, valueTone)
                        // IMP-108: value AND trailing both render (never an
                        // either/or). A small gap keeps a following trailing
                        // control (switch / Delete / pill) readable next to
                        // the value; with no trailing it only adds 6dp before
                        // the chevron.
                        Spacer(Modifier.width(ShiinaSpacing.sm))
                    }
                    trailing()
                    if (chevron) {
                        Spacer(Modifier.width(ShiinaSpacing.xs))
                        // IMP-038: ShiinaIcons.ChevronRight has autoMirror (mirrors in RTL);
                        // Material ShiinaIcons.ChevronRight does not, so it pointed
                        // the wrong way in ar/fa.
                        Icon(ShiinaIcons.ChevronRight, contentDescription = null, tint = c.ink3.copy(alpha = 0.6f), modifier = Modifier.size(16.dp))
                    }
                }
            },
        )
    }
}

/** 44x26 pill switch. ON = ink in plain lists. */
@Composable
fun ShiinaSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, enabled: Boolean = true) {
    val c = LocalShiinaColors.current
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val travelPx = with(density) { 18.dp.toPx() }
    // IMP-008: the animation target drives the graphics layer only (see the
    // thumb below) so frames do not recompose this switch. IMP-047: snap
    // (0ms) under reduced motion; otherwise tween at SettingsMotion.millis(180)
    // — reducedAwareMillis routes through SettingsMotion, so the Animations
    // switch still gates it and the system animator scale still snaps it.
    val reducedMotion = rememberReducedMotion()
    val anim = animateFloatAsState(
        if (checked) 1f else 0f,
        tween(reducedAwareMillis(180, reducedMotion)),
        label = "switch",
    )
    // IMP-071/072: toggleable(Role.Switch) on a 48dp-minimum hit area whose
    // visible pill stays 44x26dp — TalkBack announces on/off + toggle action,
    // and the touch target meets the 48x48dp minimum.
    Box(
        modifier = Modifier.size(width = 48.dp, height = 48.dp)
            .testTag("settings/switch")
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { value ->
                haptic.performHapticFeedback(
                    androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress,
                )
                onCheckedChange(value)
            }
            .semantics {
                stateDescription = if (checked) "on" else "off"
                this.selected = checked
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier.size(width = 44.dp, height = 26.dp)
                .semantics { invisibleToUser() }
                .clip(RoundedCornerShape(13.dp))
                .background(if (checked) c.ink else c.fill.copy(alpha = 0.9f))
                .border(0.5.dp, c.hair, RoundedCornerShape(13.dp))
                .padding(3.dp),
        ) {
        // IMP-008/IMP-047/RTL: the thumb slides continuously with the
        // animated fraction in the graphics layer — read in draw, so animating
        // does not recompose the switch or its parent, and the thumb never
        // teleports at a 0.5 threshold. 44dp box - 3dp padding each side -
        // 20dp thumb = 18dp travel (travelPx), applied as translationX.
        // Alignment.CenterStart anchors at the start edge; translationX is
        // in raw px (not layout-direction aware), so negate it under RTL to
        // keep travel toward the end edge, matching the old offset(x) mirror.
        Box(
            Modifier.size(20.dp)
                .align(Alignment.CenterStart)
                .graphicsLayer {
                    val dir = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) -1f else 1f
                    translationX = dir * anim.value * travelPx
                }
                .clip(CircleShape).background(c.thumb),
        )
        }
    }
}

/** Primary button: inverted ink (black on white / white on dark). Large 52/r14, Medium 42/r12. */
@Composable
fun ShiinaButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    large: Boolean = true,
    modifier: Modifier = Modifier.fillMaxWidth(),
) {
    val c = LocalShiinaColors.current
    Box(
        modifier = modifier.heightIn(min = if (large) 52.dp else 48.dp)
            .testTag("settings/button/${testTagSlug(text)}")
            // Non-merged: role lives on the clickable below; merging here
            // would fold the label text into a description instead of
            // leaving it findable as text for uiautomator/Compose tests.
            .semantics { role = Role.Button; stateDescription = if (enabled) "" else "Button, disabled" }
            .clip(RoundedCornerShape(if (large) 14.dp else 12.dp))
            .background(if (enabled) c.ink else c.ink.copy(alpha = 0.45f))
            .clickable(enabled = enabled, role = Role.Button) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = if (large) ShiinaType.Body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium) else ShiinaType.Label,
            color = c.surface,
        )
    }
}

@Composable
private fun RadioDot(selected: Boolean, plain: Boolean = true) {
    val c = LocalShiinaColors.current
    Box(
        modifier = Modifier.size(22.dp).clip(CircleShape)
            .border(1.dp, if (selected) (if (plain) c.ink else c.accent) else c.ink3.copy(alpha = 0.5f), CircleShape)
            .background(if (selected) (if (plain) c.ink else c.accent) else Color.Transparent),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Box(Modifier.size(10.dp).clip(CircleShape).background(c.surface))
    }
}

@Composable
fun RadioRow(title: String, subtitle: String? = null, selected: Boolean, enabled: Boolean = true, plain: Boolean = true, first: Boolean = true, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Column {
        if (!first) {
            Box(Modifier.fillMaxWidth().padding(start = 60.dp).height(0.5.dp).background(c.hair))
        }
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .testTag("settings/radio/${testTagSlug(title)}")
                // IMP-071: selectable(Role.RadioButton) carries checked state for
                // TalkBack; non-merged keeps title/subtitle searchable.
                .selectable(
                    selected = selected,
                    enabled = enabled,
                    role = Role.RadioButton,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onClick() }
                .semantics {
                    this.selected = selected
                    stateDescription = when {
                        !enabled -> if (selected) "checked, disabled" else "not checked, disabled"
                        selected -> "checked"
                        else -> "not checked"
                    }
                }
                .padding(horizontal = ShiinaSpacing.xl, vertical = ShiinaSpacing.lg),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioDot(selected, plain)
            Spacer(Modifier.width(ShiinaSpacing.lg))
            Column(Modifier.weight(1f)) {
                Text(title, style = ShiinaType.Body, color = if (enabled) c.ink else c.ink3)
                if (subtitle != null) Text(subtitle, style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(top = ShiinaSpacing.xxs))
            }
        }
    }
}

@Composable
fun SelectChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Box(
        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clip(RoundedCornerShape(17.dp))
            .testTag("settings/chip/${testTagSlug(text)}")
            // IMP-071: selectable(Role.RadioButton); non-merged keeps label text.
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() }
            .semantics {
                this.selected = selected
                stateDescription = if (selected) "checked" else "not checked"
            }
            .background(if (selected) c.ink else c.fill)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = ShiinaType.Caption.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = if (selected) c.surface else c.ink)
    }
}

@Composable
fun ProgressDots(current: Int, total: Int = 3) {
    val c = LocalShiinaColors.current
    Row(
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
            stateDescription = "Step ${current + 1} of $total"
        },
    ) {
        repeat(total) { i ->
            Box(
                Modifier.padding(horizontal = 3.dp)
                    .size(width = if (i == current) 18.dp else 6.dp, height = 6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(if (i == current) c.accent else c.ink3.copy(alpha = 0.4f)),
            )
        }
    }
}

@Composable
fun PlainCardSpacer(height: Dp = 12.dp) { Spacer(Modifier.height(height)) }

/** Small status pill used at row tails (e.g. phone control "Not supported"). */
@Composable
fun StatusPill(text: String, tone: ValueTone = ValueTone.Plain) {
    val c = LocalShiinaColors.current
    val (bg, fg) = when (tone) {
        ValueTone.Ok -> c.okSoft to c.ok
        ValueTone.Warn -> c.warnSoft to c.warn
        ValueTone.Bad -> c.badSoft to c.bad
        ValueTone.Plain -> c.fill to c.ink2
    }
    Box(
        modifier = Modifier.heightIn(min = 24.dp).clip(RoundedCornerShape(12.dp)).background(bg)
            .padding(horizontal = 9.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = ShiinaType.Micro.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
            color = fg,
        )
    }
}

/**
 * IMP-037: the one text-field box every settings-style input shares —
 * [c.fill][com.example.shiina.ui.theme.ShiinaColors.fill] pill background,
 * a hairline border that turns [accent][com.example.shiina.ui.theme.ShiinaColors.accent]
 * while focused, and `cursorBrush = SolidColor(c.accent)` so the cursor is
 * never the invisible black default in dark mode. Inside a `GroupCard` the
 * fill must stay visible: on a light card [fill] is page-grey, on a plain
 * dark card it is a step above the surface — the focus border is what makes
 * the box read in both. Placeholder shows only while empty; [monospace]
 * swaps the input font only. With [secret] the value is masked
 * ([PasswordVisualTransformation]); the Show/Hide toggle needs a label
 * row, so secret callers keep their own label/toggle row (see
 * [SecretField]) and pass [secret] here only for masking. Presentation
 * only: callers keep owning value, save and sealing exactly as before.
 */
@Composable
fun ShiinaTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    placeholderStyle: androidx.compose.ui.text.TextStyle = ShiinaType.Body,
    monospace: Boolean = false,
    secret: Boolean = false,
    singleLine: Boolean = true,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minHeight: Dp = 48.dp,
    cornerRadius: Dp = 10.dp,
    horizontalPadding: Dp = ShiinaSpacing.base,
    verticalPadding: Dp = ShiinaSpacing.base,
    keyboardOptions: androidx.compose.foundation.text.KeyboardOptions =
        androidx.compose.foundation.text.KeyboardOptions.Default,
    keyboardActions: androidx.compose.foundation.text.KeyboardActions =
        androidx.compose.foundation.text.KeyboardActions.Default,
    interactionSource: MutableInteractionSource? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    enabled: Boolean = true,
    readOnly: Boolean = false,
) {
    val c = LocalShiinaColors.current
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val shape = RoundedCornerShape(cornerRadius)
    androidx.compose.foundation.text.BasicTextField(
        value = value, onValueChange = onValueChange,
        singleLine = singleLine, maxLines = maxLines,
        enabled = enabled, readOnly = readOnly,
        interactionSource = source,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        visualTransformation = if (secret) PasswordVisualTransformation() else visualTransformation,
        cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
        textStyle = ShiinaType.Body.copy(
            color = c.ink,
            fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
        ),
        modifier = modifier.heightIn(min = minHeight)
            .testTag("shiina/text-field")
            .clip(shape).background(c.fill)
            .border(1.dp, if (focused) c.accent else c.hair, shape)
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        decorationBox = { inner ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty() && placeholder != null) {
                    Text(placeholder, style = placeholderStyle, color = c.ink3, maxLines = 1)
                }
                inner()
            }
        },
    )
}

/**
 * IMP-037: [ShiinaTextField] with a `TextFieldValue` value (IME/composer
 * callers that carry a selection). Same fill, focus border and accent
 * cursor; no placeholder box of its own — callers that need one keep using
 * the string overload or their own decorationBox.
 */
@Composable
fun ShiinaTextField(
    value: androidx.compose.ui.text.input.TextFieldValue,
    onValueChange: (androidx.compose.ui.text.input.TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    monospace: Boolean = false,
    singleLine: Boolean = true,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minHeight: Dp = 48.dp,
    cornerRadius: Dp = 10.dp,
    horizontalPadding: Dp = ShiinaSpacing.base,
    verticalPadding: Dp = ShiinaSpacing.base,
    keyboardOptions: androidx.compose.foundation.text.KeyboardOptions =
        androidx.compose.foundation.text.KeyboardOptions.Default,
    keyboardActions: androidx.compose.foundation.text.KeyboardActions =
        androidx.compose.foundation.text.KeyboardActions.Default,
    interactionSource: MutableInteractionSource? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    enabled: Boolean = true,
    readOnly: Boolean = false,
) {
    val c = LocalShiinaColors.current
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val shape = RoundedCornerShape(cornerRadius)
    androidx.compose.foundation.text.BasicTextField(
        value = value, onValueChange = onValueChange,
        singleLine = singleLine, maxLines = maxLines,
        enabled = enabled, readOnly = readOnly,
        interactionSource = source,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        visualTransformation = visualTransformation,
        cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
        textStyle = ShiinaType.Body.copy(
            color = c.ink,
            fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
        ),
        modifier = modifier.heightIn(min = minHeight)
            .testTag("shiina/text-field")
            .clip(shape).background(c.fill)
            .border(1.dp, if (focused) c.accent else c.hair, shape)
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
    )
}

/** 48dp search field: surface fill on plain-list grey, radius 14, 48dp clear hit area when non-empty. */
@Composable
fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    val c = LocalShiinaColors.current
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp)
            .testTag("settings/search")
            .semantics {
                stateDescription = if (value.isEmpty()) "Search" else "Search, query present"
            }
            .clip(RoundedCornerShape(14.dp)).background(c.surface).padding(horizontal = ShiinaSpacing.lg),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ShiinaSpacing.md),
    ) {
        Icon(
            com.example.shiina.ui.theme.ShiinaIcons.Search, contentDescription = null,
            tint = c.ink3, modifier = Modifier.size(18.dp),
        )
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(placeholder, style = ShiinaType.Body, color = c.ink3, maxLines = 1)
            }
            androidx.compose.foundation.text.BasicTextField(
                value = value, onValueChange = onValueChange,
                modifier = Modifier.fillMaxWidth().testTag("settings/search-field")
                .semantics { stateDescription = "Search field: $placeholder" },
                singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    imeAction = androidx.compose.ui.text.input.ImeAction.Search,
                ),
                textStyle = ShiinaType.Body.copy(color = c.ink),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
            )
        }
        if (value.isNotEmpty()) {
            // IMP-072: 48x48dp hit area (visible icon stays 18dp).
            Box(
                modifier = Modifier.size(48.dp).testTag("settings/search-clear")
                    .clickable(role = Role.Button) { onValueChange("") },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    com.example.shiina.ui.theme.ShiinaIcons.Close, contentDescription = stringResource(R.string.ui_clear),
                    tint = c.ink3, modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * Shared labeled single-line field (checklist #81): the one caption-over-
 * field shape settings pages repeat (EnvVarsRoot's private EnvField, the
 * MCP/WebSearch inline copies). Plain text by default; [monospace] swaps
 * the input font only. This is presentation only — callers keep owning
 * value, save and sealing exactly as before. IMP-037: the field itself
 * is [ShiinaTextField] (fill + focus border + accent cursor).
 */
@Composable
fun LabeledField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    monospace: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val c = LocalShiinaColors.current
    Column(modifier.fillMaxWidth().padding(horizontal = ShiinaSpacing.xl, vertical = ShiinaSpacing.md)) {
        Text(label, style = ShiinaType.Caption, color = c.ink3)
        ShiinaTextField(
            value = value, onValueChange = onValueChange, monospace = monospace,
            modifier = Modifier.fillMaxWidth()
                .testTag("settings/field/${testTagSlug(label)}")
                .semantics { stateDescription = label },
            minHeight = 48.dp, cornerRadius = 10.dp,
            horizontalPadding = ShiinaSpacing.base, verticalPadding = ShiinaSpacing.base,
        )
    }
}

/**
 * Shared secret field (checklist #81, the #51 vendor-form pattern): label
 * with a Show/Hide toggle, input masked by default
 * ([PasswordVisualTransformation]) and shown in monospace when revealed —
 * exactly the EnvVarsRoot/WebSearchRoot value-field shape. Presentation
 * only: the caller owns the plaintext state, the opt-in reveal and all
 * sealing/storage; hiding never clears the value. IMP-037: the field
 * itself is [ShiinaTextField] (fill + focus border + accent cursor);
 * the toggle above keeps owning the reveal state.
 */
@Composable
fun SecretField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalShiinaColors.current
    var showValue by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().padding(horizontal = ShiinaSpacing.xl, vertical = ShiinaSpacing.md)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.weight(1f))
            Text(
                if (showValue) "Hide" else "Show", style = ShiinaType.Caption, color = c.accent,
                modifier = Modifier.testTag("settings/secret-toggle/${testTagSlug(label)}")
                    .semantics {
                        role = Role.Button
                        stateDescription = if (showValue) "Shown" else "Hidden"
                    }
                    .clickable(role = Role.Button) { showValue = !showValue }
                    // IMP-072: 48dp-min hit area; the Show/Hide glyph is unchanged.
                    .heightIn(min = 48.dp).padding(horizontal = ShiinaSpacing.xs, vertical = ShiinaSpacing.xs),
            )
        }
        ShiinaTextField(
            value = value, onValueChange = onValueChange,
            monospace = showValue, secret = !showValue,
            // IMP-112: password keyboard (autocorrect/autofill off for secrets).
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = KeyboardType.Password,
                autoCorrectEnabled = false,
            ),
            modifier = Modifier.fillMaxWidth()
                .testTag("settings/secret-field/${testTagSlug(label)}")
                .semantics { stateDescription = if (showValue) "$label, shown" else "$label, hidden" },
            minHeight = 48.dp, cornerRadius = 10.dp,
            horizontalPadding = ShiinaSpacing.base, verticalPadding = ShiinaSpacing.base,
        )
    }
}

/** Alert card at the top of a plain-list page: bare exclaim icon, title, detail, tonal pill button. */
@Composable
fun AlertCard(title: String, detail: String, buttonText: String, onButton: () -> Unit) {
    val c = LocalShiinaColors.current
    Column(
        modifier = Modifier.fillMaxWidth().padding(bottom = ShiinaSpacing.lg)
            .clip(RoundedCornerShape(22.dp)).background(c.surface),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = ShiinaSpacing.xl, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ShiinaSpacing.lg),
        ) {
            Icon(
                com.example.shiina.ui.theme.ShiinaIcons.Exclaim, contentDescription = null,
                tint = c.bad, modifier = Modifier.size(22.dp),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = ShiinaType.BodyStrong, color = c.ink)
                Text(detail, style = ShiinaType.Caption, color = c.ink3)
            }
            Box(
                modifier = Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).background(c.fill)
                    .testTag("settings/button/${testTagSlug(buttonText)}")
                    .semantics { role = Role.Button }
                    .clickable(role = Role.Button) { onButton() }.padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    buttonText,
                    style = ShiinaType.Caption.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
                    color = c.ink, maxLines = 1,
                )
            }
        }
    }
}
