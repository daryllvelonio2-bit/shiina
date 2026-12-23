package com.example.shiina.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * M25 — how a list row splits its width between the icon slot, the title slot and the trailing slot
 * (upstream `ui/components/Rows.kt` `RowSlots`): each slot takes the width it asks for, so a short title
 * next to a long value ("0.1.62 available" on the About row) is no longer clipped by a fixed ratio.
 * When both are long and the row cannot hold them, the trailing slot is capped at
 * [TRAILING_MAX_FRACTION] of the width left of the icon and the title takes the rest — the value is what
 * gets an ellipsis, never the title squeezed out. An empty trailing slot takes no space at all, so the
 * title runs to the row end. Every slot is vertically centred; one measuring pass, no subcomposition.
 */
@Composable
internal fun RowSlots(
    modifier: Modifier,
    icon: @Composable () -> Unit,
    title: @Composable () -> Unit,
    trailing: @Composable () -> Unit,
) {
    Layout(contents = listOf(icon, title, trailing), modifier = modifier) { (iconM, titleM, trailM), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val gapPx = RowGap.roundToPx()
        val iconP = iconM.firstOrNull()?.measure(loose)
        val iconW = iconP?.width ?: 0
        val titleItem = titleM.first()
        val trailItem = trailM.firstOrNull()
        val trailP: Placeable?
        val titleP: Placeable
        if (constraints.hasBoundedWidth) {
            val avail = (constraints.maxWidth - iconW).coerceAtLeast(0)
            val trailNeed = trailItem?.maxIntrinsicWidth(Constraints.Infinity) ?: 0
            val titleNeed = titleItem.maxIntrinsicWidth(Constraints.Infinity)
            val slots = rowTrailingWidths(avail, gapPx, titleNeed, trailNeed)
            trailP = trailItem?.measure(loose.copy(maxWidth = slots.trailing))
            titleP = titleItem.measure(loose.copy(minWidth = slots.title, maxWidth = slots.title))
        } else {
            trailP = trailItem?.measure(loose)
            titleP = titleItem.measure(loose)
        }
        val trailW = trailP?.width ?: 0
        val w = if (constraints.hasBoundedWidth) constraints.maxWidth
        else iconW + titleP.width + if (trailW > 0) trailW + gapPx else 0
        val h = maxOf(iconP?.height ?: 0, titleP.height, trailP?.height ?: 0)
            .coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(w, h) {
            fun place(p: Placeable?, x: Int) = p?.placeRelative(x, (h - p.height) / 2)
            place(iconP, 0)
            place(titleP, iconW)
            place(trailP, w - trailW)
        }
    }
}

/** Widths of the trailing slot and the title slot in one row; the two plus the gap fill the row. */
internal data class RowSlotWidths(val trailing: Int, val title: Int)

/** Spacing between the icon slot, the title slot and the trailing slot of one row. */
internal val RowGap: Dp = 14.dp

/** When both sides want the row, the trailing slot gets at most this share of the width left of the icon. */
internal const val TRAILING_MAX_FRACTION: Float = 0.52f

/**
 * M25 — the width rule behind [RowSlots], pure so it is JVM-testable: the trailing slot takes what it asks
 * for while the title still fits beside it (a long value next to a short title keeps every character);
 * when both are long and the row cannot hold them, the trailing slot falls back to [maxFraction] of the
 * width left of the icon and the title takes the rest. A trailing slot that asks for nothing takes no gap.
 */
internal fun rowTrailingWidths(
    available: Int,
    gapPx: Int,
    titleNeed: Int,
    trailNeed: Int,
    maxFraction: Float = TRAILING_MAX_FRACTION,
): RowSlotWidths {
    val avail = available.coerceAtLeast(0)
    val gap = if (trailNeed > 0) gapPx else 0
    val cap = ((avail * maxFraction).roundToInt() - gap).coerceAtLeast(0)
    val spare = (avail - gap - titleNeed).coerceAtLeast(0)
    val trailW = trailNeed.coerceAtMost(maxOf(cap, spare))
    val used = if (trailW > 0) trailW + gapPx else 0
    return RowSlotWidths(trailing = trailW, title = (avail - used).coerceAtLeast(0))
}
