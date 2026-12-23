package com.example.shiina.capsule

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.example.shiina.ui.theme.LocalShiinaColors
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

/** Orange token for NeedsYou (c.warnSolid is the theme's orange family). */
private val NeedsYouOrange = Color(0xFFFF9F0A)

/**
 * P171 root capsule body. Renders the holder's visual state:
 * Dot (small circle), Idle (half-circle pill), Working (progress ring + the
 * host's label, falling back to chipLabel), NeedsYou (orange + count badge),
 * Closed (nothing — the service also removes the window).
 *
 * Dragging is reported via [onDrag] in raw screen deltas so CapsuleService
 * can move/snap the window; a tap (no drag) calls [onTap] (expand/arc).
 * When [arcOpen] is true the CapsuleArc fan renders around the capsule.
 */
@Composable
fun CapsuleContent(
    state: CapsuleVisualState,
    chipLabel: String = "",
    collapsed: Boolean = false,
    showArc: Boolean = false,
    onTap: () -> Unit = {},
    onDrag: (dxPx: Float, dyPx: Float) -> Unit = { _, _ -> },
    onDragEnd: () -> Unit = {},
    onSlotAction: (String) -> Unit = {},
    onCloseArc: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val c = LocalShiinaColors.current
    val needsYou = state as? CapsuleVisualState.NeedsYou
    val working = state as? CapsuleVisualState.Working
    val pillBg = if (needsYou != null) NeedsYouOrange else c.surface
    val pillFg = if (needsYou != null) Color.White else c.ink
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        // Edge-snapped/hidden dot keeps the orange NeedsYou badge: hiding
        // must never silently drop the "you are needed" signal.
        val dotCount = (state as? CapsuleVisualState.NeedsYou)?.count
        CapsuleArcBackdrop(showArc = showArc && !collapsed, onDismiss = onCloseArc)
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
                        // IMP-168 dock: long-press opens the same quick-action
                        // arc as a tap (the host routes the slot tap), so a
                        // tap that expands the card still leaves a way to
                        // reach Ask Screen / Clipboard Ask in one gesture.
                        onLongPress = { onTap() },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            when {
                collapsed || state is CapsuleVisualState.Dot -> {
                    Box(
                        Modifier.size(14.dp).clip(CircleShape)
                            .background(if (dotCount != null) NeedsYouOrange else c.ink),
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
                        bg = NeedsYouOrange, fg = Color.White, border = Color.Transparent,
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
    }
}

/**
 * IMP-168: live task progress ring drawn around the capsule body while a
 * task runs. A published fraction (Working.progress) draws a determinate
 * arc; null keeps the indeterminate spin so unknown work never reads as
 * a finished percentage.
 */
@Composable
private fun CapsuleProgressRing(progress: Float?, color: Color) {
    val fraction = progress?.coerceIn(0f, 1f)
    if (fraction != null) {
        CircularProgressIndicator(
            progress = { fraction },
            modifier = Modifier.size(48.dp),
            color = color,
            strokeWidth = 2.5.dp,
            gapSize = 2.dp,
        )
    } else {
        CircularProgressIndicator(
            modifier = Modifier.size(48.dp),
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
