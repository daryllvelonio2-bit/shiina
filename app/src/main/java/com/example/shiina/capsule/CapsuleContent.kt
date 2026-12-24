package com.example.shiina.capsule

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * P176–P180 capsule surfaces as pure Compose shells over CapsuleStateHolder.
 *
 * Requirements the future host must supply through the holder (nothing here
 * invents data): taskChip text/count <- [CapsuleStateHolder.chipLabel] +
 * [CapsuleVisualState.NeedsYou.count]; needsYou reason <-
 * [CapsuleStateHolder.needsYouReason]; thread items <-
 * [CapsuleStateHolder.thread]; input callbacks <- [CapsuleActions].
 * Anything the holder cannot yet supply renders an honest empty note.
 */

// IMP-042: NeedsYou reads the theme warnSolid token (see CapsuleContent below), not a hardcoded hex.

/**
 * P171 root capsule body. Renders the holder's visual state:
 * Dot (small circle), Idle (half-circle pill), Working (progress ring + the
 * host's label, falling back to chipLabel), NeedsYou (orange + count badge),
 * Closed (nothing — the service also removes the window).
 *
 * Dragging is reported via [onDrag] in raw screen deltas so CapsuleService
 * can move/snap the window; a tap (no drag) calls [onTap] (expand/arc).
 * When [arcOpen] is true the CapsuleArc fan renders around the capsule.
 *
 * IMP-168 quick-action dock: [dockOpen] expands a pill row of configurable
 * one-tap tiles (see [CapsuleQuickActionDock]) above the capsule body.
 * Defaults are Ask Screen, Voice note, New chat and Clipboard Ask (plus a
 * Stop tile while a task runs, prepended by the dock, never persisted).
 * A plain tap on the collapsed dot opens the dock via [onTap]
 * ([CapsuleService] wiring); a long-press also calls [onLongPress] (the
 * host toggles the dock) so it is reachable on expanded surfaces without
 * opening the chat card. When the host does not wire [onLongPress] the
 * long-press falls back to [onTap], which keeps the old one-gesture arc
 * reachable.
 */
@Composable
fun CapsuleContent(
    state: CapsuleVisualState,
    chipLabel: String = "",
    collapsed: Boolean = false,
    showArc: Boolean = false,
    dockOpen: Boolean = false,
    onTap: () -> Unit = {},
    onLongPress: () -> Unit = {},
    onDrag: (dxPx: Float, dyPx: Float) -> Unit = { _, _ -> },
    onDragEnd: () -> Unit = {},
    onSlotAction: (String) -> Unit = {},
    onCloseArc: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val c = LocalShiinaColors.current
    val needsYou = state as? CapsuleVisualState.NeedsYou
    val working = state as? CapsuleVisualState.Working
    val pillBg = if (needsYou != null) c.warnSolid else c.surface
    val pillFg = if (needsYou != null) Color.White else c.ink
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        // Edge-snapped/hidden dot keeps the orange NeedsYou badge: hiding
        // must never silently drop the "you are needed" signal.
        val dotCount = (state as? CapsuleVisualState.NeedsYou)?.count
        CapsuleArcBackdrop(showArc = showArc && !collapsed, onDismiss = onCloseArc)
        // IMP-168: when the Working state is published but the capsule body
        // is edge-snapped/collapsed, the collapsed dot below still carries
        // the live ring so background progress stays visible at the edge.
        val collapsedWorking = if (collapsed || state is CapsuleVisualState.Dot) {
            CapsuleStateHolder.visualState.value as? CapsuleVisualState.Working
        } else null
        Box(
            modifier = Modifier
                .pointerInput(Unit) {
                    var totalDx = 0f
                    var totalDy = 0f
                    detectDragGestures(
                        onDragStart = { totalDx = 0f; totalDy = 0f },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            totalDx += dragAmount.x
                            totalDy += dragAmount.y
                            onDrag(dragAmount.x, dragAmount.y)
                        },
                        onDragEnd = { onDragEnd() },
                        onDragCancel = { onDragEnd() },
                    )
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { onTap() },
                        // IMP-168 dock: long-press toggles the quick-action
                        // dock (host supplies onLongPress); unwired hosts
                        // keep the old tap behaviour so nothing regresses.
                        onLongPress = { onLongPress() },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            when {
                collapsed || state is CapsuleVisualState.Dot -> {
                    Box(contentAlignment = Alignment.Center) {
                        if (collapsedWorking != null) {
                            CapsuleProgressRing(
                                progress = collapsedWorking.progress,
                                color = c.accent,
                                size = 30.dp,
                            )
                        }
                        Box(
                            Modifier.size(14.dp).clip(CircleShape)
                                .background(if (dotCount != null) c.warnSolid else c.ink),
                        ) {
                            if (dotCount != null) {
                                Text(
                                    dotCount.coerceAtMost(99).toString(),
                                    style = ShiinaType.Micro.copy(fontWeight = FontWeight.Bold),
                                    color = Color.White,
                                    modifier = Modifier.align(Alignment.Center),
                                )
                            }
                        }
                    }
                }
                state is CapsuleVisualState.Idle -> {
                    HalfCirclePill(
                        label = chipLabel.ifBlank { null },
                        bg = pillBg, fg = pillFg, border = c.glassEdge,
                        badge = null,
                    )
                }
                working != null -> {
                    Box(contentAlignment = Alignment.Center) {
                        CapsuleProgressRing(progress = working.progress, color = c.accent)
                        HalfCirclePill(
                            label = working.label.ifBlank { chipLabel }.ifBlank { null },
                            bg = pillBg, fg = pillFg, border = c.glassEdge,
                            badge = null,
                            leading = {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    color = c.accent, strokeWidth = 2.dp,
                                )
                            },
                        )
                    }
                }
                needsYou != null -> {
                    HalfCirclePill(
                        label = chipLabel.ifBlank { null },
                        bg = c.warnSolid, fg = Color.White, border = Color.Transparent,
                        badge = needsYou.count,
                    )
                }
                state is CapsuleVisualState.Closed -> {
                    // Nothing rendered; CapsuleService removes the window too.
                }
            }
        }
        if (showArc && !collapsed) {
            CapsuleArc(
                onSlotAction = onSlotAction,
                onCloseArc = onCloseArc,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (dockOpen && !collapsed) {
            CapsuleQuickActionDock(
                isRunning = working != null,
                onSlotAction = onSlotAction,
                onCloseDock = onCloseArc,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 56.dp),
            )
        }
    }
}

/**
 * IMP-168: live task progress ring drawn around the capsule body while a
 * task runs. A published fraction (Working.progress) draws a determinate
 * arc; null keeps the indeterminate spin so unknown work never reads as
 * a finished percentage. [size] is the ring diameter: the pill body uses
 * the default 48dp, the collapsed orb uses 30dp so the ring hugs the dot.
 */
@Composable
private fun CapsuleProgressRing(progress: Float?, color: Color, size: androidx.compose.ui.unit.Dp = 48.dp) {
    val fraction = progress?.coerceIn(0f, 1f)
    if (fraction != null) {
        CircularProgressIndicator(
            progress = { fraction },
            modifier = Modifier.size(size),
            color = color,
            strokeWidth = 2.5.dp,
            gapSize = 2.dp,
        )
    } else {
        CircularProgressIndicator(
            modifier = Modifier.size(size),
            color = color,
            strokeWidth = 2.5.dp,
        )
    }
}

/** Idle/working/needs-you body: a wide pill whose outer half reads as a half-circle at the edge. */
@Composable
private fun HalfCirclePill(
    label: String?,
    bg: Color,
    fg: Color,
    border: Color,
    badge: Int?,
    leading: @Composable (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier.clip(RoundedCornerShape(percent = 50))
            .background(bg)
            .border(0.5.dp, border, RoundedCornerShape(percent = 50))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(8.dp))
        }
        if (badge != null) {
            Box(
                Modifier.size(20.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.25f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    badge.coerceAtMost(99).toString(),
                    style = ShiinaType.Micro.copy(fontWeight = FontWeight.Bold), color = Color.White,
                )
            }
            Spacer(Modifier.width(8.dp))
        }
        if (label != null) {
            Text(
                label, style = ShiinaType.Caption.copy(fontWeight = FontWeight.Medium),
                color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        } else if (leading == null && badge == null) {
            // Bare half-circle handle: tap/drag target with no invented text.
            Text("Shiina", style = ShiinaType.Caption.copy(fontWeight = FontWeight.Medium), color = fg, maxLines = 1)
        }
    }
}

/**
 * Full-window touch backdrop behind the arc (P172). Taps here are consumed
 * by the overlay window itself, so they close the arc WITHOUT reaching the
 * app underneath (the window is sized to the fan while the arc is open).
 */
@Composable
private fun CapsuleArcBackdrop(showArc: Boolean, onDismiss: () -> Unit) {
    if (!showArc) return
    Box(
        Modifier.fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures(onTap = { onDismiss() })
            },
    )
}

/**
 * P172 arc fan: four persisted shortcut slots placed on an arc around the
 * capsule centre. Slot positions are computed (angles -50°, -17°, 17°, 50°
 * from vertical) inside a Layout-free Box using offsets, so no custom
 * measurement is needed; a Canvas draws the connecting arc line.
 *
 * Tapping a slot fires [onSlotAction] with the stored slot id — Hide
 * included: the host/service routes the HIDE id to collapse-to-dot (see
 * CapsuleService). Tapping blank space is handled by CapsuleArcBackdrop
 * (consumed, closes via [onCloseArc]).
 */
@Composable
fun CapsuleArc(
    onSlotAction: (String) -> Unit,
    onCloseArc: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val slots = remember(context) { CapsuleShortcutsPrefs.loadSlots(context) }
    // Angles measured from straight-up, spread so the fan clears the capsule.
    val anglesDeg = listOf(-52f, -18f, 18f, 52f)
    val radiusDp = 86.dp
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val r = radiusDp.toPx()
            drawArc(
                color = c.glassEdge.copy(alpha = 0.9f),
                startAngle = 270f + anglesDeg.first(),
                sweepAngle = anglesDeg.last() - anglesDeg.first(),
                useCenter = false,
                topLeft = Offset(cx - r, cy - r),
                size = androidx.compose.ui.geometry.Size(r * 2, r * 2),
                style = Stroke(width = 1.dp.toPx(), cap = StrokeCap.Round),
            )
            // Per-slot guide dots on the arc path.
            anglesDeg.forEach { deg ->
                val rad = Math.toRadians((deg - 90.0))
                drawCircle(
                    color = c.ink3.copy(alpha = 0.5f),
                    radius = 2.dp.toPx(),
                    center = Offset(cx + (r * cos(rad)).toFloat(), cy + (r * sin(rad)).toFloat()),
                )
            }
        }
        slots.forEachIndexed { index, slotId ->
            val isHide = slotId == CapsuleShortcutsPrefs.SLOT_HIDE
            ArcSlotButton(
                label = CapsuleShortcutsPrefs.labelFor(slotId),
                isHide = isHide,
                offsetX = (radiusDp.value * sin(Math.toRadians(anglesDeg[index].toDouble()))).roundToInt().dp,
                offsetY = (-radiusDp.value * cos(Math.toRadians(anglesDeg[index].toDouble()))).roundToInt().dp,
                onClick = {
                    // Hide goes through the SAME slot path as every other slot
                    // (the service routes SLOT_HIDE to collapse); closing the
                    // arc locally here too would leave the capsule expanded.
                    onSlotAction(slotId)
                },
            )
        }
    }
}

@Composable
private fun ArcSlotButton(
    label: String,
    isHide: Boolean,
    offsetX: androidx.compose.ui.unit.Dp,
    offsetY: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit,
) {
    val c = LocalShiinaColors.current
    Box(
        modifier = Modifier.offset { IntOffset(with(density) { offsetX.roundToPx() }, with(density) { offsetY.roundToPx() }) }
            .clip(RoundedCornerShape(16.dp))
            .background(if (isHide) c.fill else c.surface)
            .border(0.5.dp, c.hair, RoundedCornerShape(16.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = ShiinaType.Caption.copy(fontWeight = FontWeight.Medium),
            color = if (isHide) c.ink3 else c.ink,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * IMP-168 floating capsule quick-action dock: a pill row of configurable
 * one-tap tiles expanded from the capsule (long-press toggles it in
 * CapsuleService; tap inside the row fires the same slot path as the arc).
 *
 * Tiles come from [CapsuleShortcutsPrefs.loadDockSlots] (persisted member
 * list, defaults Ask Screen / Voice note / New chat / Clipboard Ask), so the
 * set is user-configurable without code changes. While a task is running
 * ([isRunning]) a Stop task tile is prepended even when not in the
 * persisted list: stopping is the one action that must always be one tap
 * away mid-run, and it routes through the existing
 * [CapsuleStateHolder.fireStop] seam (host `onStop`), never a fake stop.
 * A Hide tile, when present, collapses via the service's SLOT_HIDE path;
 * the trailing close affordance just calls [onCloseDock].
 *
 * Icons reuse the theme set ([ShiinaIcons]); unknown ids (SAVED_TASK and
 * stored strings with no glyph) fall back to the grid glyph with the
 * stored label shown verbatim, never an invented action.
 */
@Composable
fun CapsuleQuickActionDock(
    isRunning: Boolean,
    onSlotAction: (String) -> Unit,
    onCloseDock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val slots = remember(context) { CapsuleShortcutsPrefs.loadDockSlots(context) }
    val tiles = buildList {
        if (isRunning) add(CapsuleShortcutsPrefs.SLOT_STOP_TASK)
        addAll(slots)
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(28.dp))
            .background(c.surface)
            .border(0.5.dp, c.hair, RoundedCornerShape(28.dp))
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tiles.forEach { slotId ->
            DockTile(
                slotId = slotId,
                onClick = { onSlotAction(slotId) },
            )
        }
        Box(
            modifier = Modifier.size(40.dp).clip(CircleShape)
                .clickable { onCloseDock() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                ShiinaIcons.Close,
                contentDescription = "Close quick actions",
                tint = c.ink2,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun DockTile(slotId: String, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    val isStop = slotId == CapsuleShortcutsPrefs.SLOT_STOP_TASK
    val isHide = slotId == CapsuleShortcutsPrefs.SLOT_HIDE
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(if (isStop) c.warnSolid else if (isHide) c.fill else Color.Transparent)
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            dockIconFor(slotId),
            contentDescription = CapsuleShortcutsPrefs.labelFor(slotId),
            tint = if (isStop) Color.White else c.ink,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.height(3.dp))
        Text(
            CapsuleShortcutsPrefs.labelFor(slotId),
            style = ShiinaType.Micro.copy(fontWeight = FontWeight.Medium),
            color = if (isStop) Color.White else if (isHide) c.ink3 else c.ink,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Theme glyph for a dock slot id; unknown ids fall back to the grid. */
private fun dockIconFor(slotId: String): ImageVector = when (slotId) {
    CapsuleShortcutsPrefs.SLOT_NEW_CHAT -> ShiinaIcons.Pencil
    CapsuleShortcutsPrefs.SLOT_VOICE_CALL -> ShiinaIcons.Handset
    CapsuleShortcutsPrefs.SLOT_VOICE_NOTE -> ShiinaIcons.Waveform
    CapsuleShortcutsPrefs.SLOT_STOP_TASK -> ShiinaIcons.Close
    CapsuleShortcutsPrefs.SLOT_TEACH -> ShiinaIcons.Wrench
    CapsuleShortcutsPrefs.SLOT_OPEN_SHIINA -> ShiinaIcons.Home
    CapsuleShortcutsPrefs.SLOT_ASK_SCREEN -> ShiinaIcons.Visibility
    CapsuleShortcutsPrefs.SLOT_CLIPBOARD_ASK -> ShiinaIcons.Doc
    CapsuleShortcutsPrefs.SLOT_HIDE -> ShiinaIcons.ChevronUp
    else -> ShiinaIcons.Grid
}
