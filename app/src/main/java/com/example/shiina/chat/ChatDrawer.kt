package com.example.shiina.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.components.ShiinaLogo
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType

data class SessionRow(
    val id: String,
    val title: String,
    val time: String,
    val section: String, // Running, Pinned, Recent, Archived
    val current: Boolean = false,
    val running: Boolean = false,
    val subtitle: String? = null,
    val chip: String? = null,
)

data class DrawerNavItem(val key: String, val label: String, val icon: ImageVector)

val DRAWER_NAV_MAIN = listOf(
    DrawerNavItem("saved", "Saved tasks", ShiinaIcons.Star),
    DrawerNavItem("plans", "Scheduled tasks", ShiinaIcons.Clock),
    DrawerNavItem("files", "Files", ShiinaIcons.Doc),
)
val DRAWER_NAV_MORE = listOf(
    DrawerNavItem("browser", "Browser", ShiinaIcons.Globe),
    DrawerNavItem("mini", "Mini apps", ShiinaIcons.Cube),
    DrawerNavItem("calls", "AI calls", ShiinaIcons.Handset),
    DrawerNavItem("teach", "Teach Shiina", Icons.Filled.TouchApp),
)

@Composable
fun DrawerContent(
    sessions: List<SessionRow>,
    currentSessionId: String,
    hasProjects: Boolean,
    setupIncomplete: Boolean,
    onClose: () -> Unit,
    onNewChat: () -> Unit,
    onOpenSession: (SessionRow) -> Unit,
    onNav: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onNewProject: () -> Unit,
) {
    val c = LocalShiinaColors.current
    var expanded by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var archivedView by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxSize().background(c.bg).statusBarsPadding().navigationBarsPadding(),
    ) {
        // Masthead 68dp
        Row(
            modifier = Modifier.fillMaxWidth().height(68.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShiinaLogo(size = 28.dp, radius = 8.dp)
            Spacer(Modifier.width(10.dp))
            Text("Shiina", style = ShiinaType.Title.copy(fontSize = androidx.compose.ui.unit.TextUnit(20f, androidx.compose.ui.unit.TextUnitType.Sp), fontWeight = FontWeight.Medium), color = c.ink)
            Spacer(Modifier.weight(1f))
            // Black Update pill, then the settings gear (red dot while setup is incomplete).
            Surface(
                color = c.ink, shape = CircleShape,
                modifier = Modifier.height(36.dp).clickable { onNav("update") },
            ) {
                Row(
                    modifier = Modifier.padding(start = 11.dp, end = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(ShiinaIcons.UpArrow, contentDescription = null, tint = c.surface, modifier = Modifier.size(16.dp))
                    Text("Update", style = ShiinaType.Body.copy(fontWeight = FontWeight.Medium), color = c.surface, maxLines = 1)
                }
            }
            Spacer(Modifier.width(10.dp))
            Box {
                Surface(
                    color = c.glass, shape = CircleShape, shadowElevation = 4.dp, border = androidx.compose.foundation.BorderStroke(0.5.dp, c.glassEdge),
                    modifier = Modifier.size(48.dp).clickable { onOpenSettings() },
                ) {
                    Box(contentAlignment = Alignment.Center) { Icon(ShiinaIcons.Gear, contentDescription = "Settings", tint = c.ink, modifier = Modifier.size(20.dp)) }
                }
                if (setupIncomplete) {
                    Box(
                        Modifier.size(12.dp).align(Alignment.TopEnd).padding(2.dp)
                            .clip(CircleShape).background(c.bad, CircleShape),
                    )
                }
            }
        }

        if (archivedView) {
            ArchivedBody(sessions.filter { it.section == "Archived" }) { archivedView = false; onClose() }
            return@Column
        }

        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            if (!searching) {
                DrawerNavList(expanded, { expanded = it }, hasProjects, onNav, onNewProject)
            }
            val filtered = if (query.isBlank()) sessions else sessions.filter {
                it.title.contains(query, ignoreCase = true)
            }
            if (query.isNotBlank()) {
                Text("Search results", style = ShiinaType.Label, color = c.ink3, modifier = Modifier.padding(start = 24.dp, top = 16.dp, bottom = 6.dp))
                if (filtered.isEmpty()) {
                    Column(Modifier.padding(horizontal = 24.dp, vertical = 16.dp)) {
                        Text("No chats match “$query”", style = ShiinaType.Body, color = c.ink)
                        Text("Searches titles and chat text", style = ShiinaType.Hint, color = c.ink3)
                    }
                }
                filtered.forEach { SessionRowView(it, currentSessionId) { onOpenSession(it) } }
            } else {
                listOf("Running", "Pinned", "Recent").forEach { section ->
                    val rows = sessions.filter { it.section == section }
                    if (rows.isNotEmpty()) {
                        Text(section, style = ShiinaType.Label, color = c.ink3, modifier = Modifier.padding(start = 24.dp, top = 24.dp, bottom = 6.dp))
                        rows.forEach { SessionRowView(it, currentSessionId) { onOpenSession(it) } }
                    }
                }
                val archived = sessions.filter { it.section == "Archived" }
                if (archived.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { archivedView = true }.padding(horizontal = 24.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Archived", style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
                        Text("${archived.size}", style = ShiinaType.Hint, color = c.ink3)
                        Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = c.ink3, modifier = Modifier.size(16.dp))
                    }
                }
            }
            Spacer(Modifier.height(96.dp))
        }

        // Floating bottom bar: search pill + settings circle
        Box(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth()
                    .background(if (c.hasCustomBg) c.customScrim.copy(alpha = 0.75f) else c.bg.copy(alpha = 0.75f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(color = if (searching) c.fill else c.glass, shape = RoundedCornerShape(24.dp), shadowElevation = 6.dp, border = androidx.compose.foundation.BorderStroke(0.5.dp, c.glassEdge), modifier = Modifier.weight(1f).height(48.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 14.dp)) {
                            Icon(Icons.Filled.Search, contentDescription = null, tint = c.ink2, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            androidx.compose.foundation.text.BasicTextField(
                                value = query,
                                onValueChange = { query = it; searching = it.isNotEmpty() || searching },
                                modifier = Modifier.weight(1f).let { it },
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
                                Icon(Icons.Filled.Close, contentDescription = "Clear search", tint = c.ink3, modifier = Modifier.size(18.dp).clickable { query = ""; searching = false })
                            }
                        }
                    }
                    if (searching) {
                        Text("Cancel", style = ShiinaType.Body, color = c.ink, modifier = Modifier.clickable { query = ""; searching = false }.padding(8.dp))
                    } else {
                        Surface(color = c.glass, shape = CircleShape, shadowElevation = 6.dp, border = androidx.compose.foundation.BorderStroke(0.5.dp, c.glassEdge), modifier = Modifier.size(48.dp).clickable { onNewChat() }) {
                            Box(contentAlignment = Alignment.Center) { Icon(ShiinaIcons.Pencil, contentDescription = "New chat", tint = c.ink, modifier = Modifier.size(20.dp)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerNavList(expanded: Boolean, onExpanded: (Boolean) -> Unit, hasProjects: Boolean, onNav: (String) -> Unit, onNewProject: () -> Unit) {
    Column(Modifier.padding(top = 4.dp)) {
        DRAWER_NAV_MAIN.forEach { NavRow(it) { onNav(it.key) } }
        Row(
            modifier = Modifier.fillMaxWidth().clickable { onExpanded(!expanded) }.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(ShiinaIcons.Grid, contentDescription = null, tint = LocalShiinaColors.current.ink2, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Text("More", style = ShiinaType.Body, color = LocalShiinaColors.current.ink, modifier = Modifier.weight(1f))
            Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = LocalShiinaColors.current.ink3, modifier = Modifier.size(16.dp))
        }
        if (expanded) {
            Text("Long-press to reorder", style = ShiinaType.Hint, color = LocalShiinaColors.current.ink3, modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
            DRAWER_NAV_MORE.forEach { NavRow(it) { onNav(it.key) } }
            if (!hasProjects) {
                NavRow(DrawerNavItem("project", "New project", ShiinaIcons.FolderPlus)) { onNewProject() }
            }
        }
    }
}

@Composable
private fun NavRow(item: DrawerNavItem, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Row(
        modifier = Modifier.fillMaxWidth().height(46.dp).clickable { onClick() }.padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(item.icon, contentDescription = null, tint = c.ink2, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Text(item.label, style = ShiinaType.Body, color = c.ink)
    }
}

@Composable
private fun SessionRowView(row: SessionRow, currentId: String, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    val isCurrent = row.id == currentId
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (isCurrent) c.fill else androidx.compose.ui.graphics.Color.Transparent)
            .clickable { onClick() }.padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (row.running) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(c.accent))
            Spacer(Modifier.width(8.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                row.title, style = ShiinaType.Body.copy(fontSize = androidx.compose.ui.unit.TextUnit(15f, androidx.compose.ui.unit.TextUnitType.Sp), fontWeight = if (isCurrent) FontWeight.Medium else FontWeight.Normal),
                color = c.ink, maxLines = 1,
            )
            if (row.subtitle != null) Text(row.subtitle, style = ShiinaType.Hint, color = c.ink3, maxLines = 1)
        }
        if (row.chip != null) {
            Box(
                Modifier.clip(RoundedCornerShape(6.dp)).background(c.fill).padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(row.chip, style = ShiinaType.Micro, color = c.ink2, maxLines = 1)
            }
            Spacer(Modifier.width(8.dp))
        }
        Text(row.time, style = ShiinaType.Hint, color = c.ink3, modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
private fun ArchivedBody(rows: List<SessionRow>, onBack: () -> Unit) {
    val c = LocalShiinaColors.current
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 12.dp)) {
            Text("Archived", style = ShiinaType.Title, color = c.ink, modifier = Modifier.weight(1f))
            Text("${rows.size} archived", style = ShiinaType.Hint, color = c.ink3, modifier = Modifier.clickable { onBack() }.padding(8.dp))
        }
        if (rows.isEmpty()) Text("No archived chats", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.padding(12.dp))
        else rows.forEach { SessionRowView(it, "") {} }
    }
}
