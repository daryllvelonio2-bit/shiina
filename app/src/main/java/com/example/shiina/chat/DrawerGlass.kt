package com.example.shiina.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType

/** P77: the settings gear shows its red dot for any real attention state. */
fun drawerSettingsNeedsDot(setupIncomplete: Boolean, pendingUpdate: Boolean): Boolean =
    setupIncomplete || pendingUpdate

/** P77: while searching, Cancel replaces the settings gear in the bottom bar. */
fun drawerShowsSettingsButton(searching: Boolean): Boolean = !searching

/**
 * P77 DrawerGlass bottom bar: the drawer's search field plus, while not
 * searching, the settings gear ([SettingsButton], red dot while setup is
 * incomplete or a downloaded update waits in `UpdateReadyStore`); while
 * searching the gear is replaced by Cancel. Focusing the field enters
 * search mode ([onSearchFocused]) even before any text is typed. Extracted
 * from ChatDrawer's floating bottom stack so the parity unit stands alone
 * — the undo/select bars stay with the drawer host around it.
 */
@Composable
fun DrawerGlass(
    query: String,
    onQueryChange: (String) -> Unit,
    searching: Boolean,
    onCancelSearch: () -> Unit,
    setupIncomplete: Boolean,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    pendingUpdate: Boolean = false,
    onSearchFocused: () -> Unit = {},
    // P77 (Shiina DrawerBottomBar.canSearch): with no conversations there is
    // nothing to search, so only the settings gear shows, right-aligned.
    canSearch: Boolean = true,
) {
    val c = LocalShiinaColors.current
    Row(
        // Shiina: while searching the whole bottom row sits on the plain page
        // background (the keyboard is up); otherwise it floats transparent.
        modifier.fillMaxWidth()
            .then(if (searching) Modifier.background(c.bg) else Modifier)
            .testTag("drawer-bottom"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
    ) {
        if (canSearch) Surface(
            color = if (searching) c.fill else c.glass,
            shape = RoundedCornerShape(24.dp),
            shadowElevation = 6.dp,
            border = BorderStroke(0.5.dp, c.glassEdge),
            modifier = Modifier.weight(1f).height(48.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 14.dp)) {
                Icon(ShiinaIcons.Search, contentDescription = null, tint = c.ink2, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                // IMP-037: bare inline field inside the glass Surface box above;
                // kept as BasicTextField (accent cursor) because the Surface
                // already supplies the fill/border and owns the focus callback.
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    cursorBrush = SolidColor(c.accent),
                    modifier = Modifier.weight(1f)
                        .testTag("drawer-search-field")
                        .onFocusChanged { if (it.isFocused) onSearchFocused() },
                    textStyle = ShiinaType.Body.copy(color = c.ink),
                    singleLine = true,
                    decorationBox = { inner ->
                        Box {
                            if (query.isEmpty()) Text("Search chats", style = ShiinaType.Body, color = c.ink3)
                            inner()
                        }
                    },
                )
                if (query.isNotEmpty()) {
                    Icon(
                        ShiinaIcons.Close, contentDescription = "Clear search", tint = c.ink3,
                        modifier = Modifier.size(18.dp).testTag("drawer-search-clear")
                            .semantics { role = Role.Button }
                            .clickable(role = Role.Button) { onCancelSearch() },
                    )
                }
            }
        }
        if (!drawerShowsSettingsButton(searching)) {
            Text(
                "Cancel", style = ShiinaType.Body, color = c.ink,
                modifier = Modifier.testTag("drawer-search-cancel")
                    .semantics { role = Role.Button }
                    .clickable(role = Role.Button) { onCancelSearch() }.padding(8.dp),
            )
        } else {
            SettingsButton(
                setupIncomplete = drawerSettingsNeedsDot(setupIncomplete, pendingUpdate),
            ) { onOpenSettings() }
        }
    }
}
