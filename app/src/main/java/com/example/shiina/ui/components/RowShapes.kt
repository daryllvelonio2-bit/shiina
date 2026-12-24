package com.example.shiina.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.minimumInteractiveComponentSize
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import androidx.compose.foundation.shape.RoundedCornerShape

/**
 * M26 — the one interaction language of the AI-connection pages
 * (upstream `mcp/ui/ConnectAiPages.kt` after `fix(mcp)` d7b5fbf2c): a page is only ever three shapes.
 *
 *  1. A row that goes to another page: [ListRow] with a chevron.
 *  2. An action on this row: [RowPill], a grey pill at the row's end.
 *  3. Something that ends a connection (remove, revoke all, sign out): [RowDangerText], red text.
 *
 * Anything explanatory belongs in the card's footer ([GroupCard] `note`/[FooterNote]), never as a fourth
 * shape inside the row. Values the user may copy go through [ValueRow]: the value once, in monospace, with
 * a Copy pill beside it.
 */

/** M26 shape 2 — an action at the end of a row: a grey pill, the only button shape these pages use. */
@Composable
fun RowPill(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val c = LocalShiinaColors.current
    Box(
        modifier = modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(15.dp))
            .background(c.fill)
            .testTag("settings/pill/${text.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "item" }}")
            .semantics { role = Role.Button; stateDescription = if (enabled) "Button" else "Button, disabled" }
            .clickable(enabled = enabled, role = Role.Button) { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, style = ShiinaType.Caption.copy(fontWeight = FontWeight.Medium),
            color = if (enabled) c.ink else c.ink3, maxLines = 1,
        )
    }
}

/** M26 shape 3 — an action that disconnects: red text, no pill, no fill. */
@Composable
fun RowDangerText(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = LocalShiinaColors.current
    Text(
        text, modifier.heightIn(min = 48.dp)
            .testTag("settings/danger/${text.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "item" }}")
            .semantics { role = Role.Button }
            .clickable(role = Role.Button) { onClick() }
            // IMP-072: 48dp-min hit area (text glyph + 4/6dp padding unchanged).
            .padding(horizontal = 4.dp, vertical = 6.dp),
        style = ShiinaType.Caption.copy(fontWeight = FontWeight.Medium), color = c.bad, maxLines = 1,
    )
}

/**
 * M26 — a value the user can copy (an address, a header, a token): optional title, the value in
 * monospace underneath, and a Copy pill on the right; [more] adds another pill beside it. What the value
 * is for belongs in the card footer, not here.
 */
@Composable
fun ValueRow(
    title: String?,
    value: String,
    onCopy: (() -> Unit)? = null,
    shown: String = value,
    copyLabel: String = "Copy",
    enabled: Boolean = true,
    more: @Composable () -> Unit = {},
) {
    val c = LocalShiinaColors.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            if (title != null) Text(title, style = ShiinaType.Body, color = c.ink)
            Text(
                shown, style = ShiinaType.Hint, color = c.ink2,
                fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onCopy != null) RowPill(copyLabel, onCopy, enabled)
            more()
        }
    }
}
