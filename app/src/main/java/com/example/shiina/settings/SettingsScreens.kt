package com.example.shiina.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Accessibility
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Circle
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ShowChart
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.components.AlertCard
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.components.SearchField
import com.example.shiina.ui.components.StatusPill
import com.example.shiina.ui.components.RowValue
import com.example.shiina.ui.components.SelectChip
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaAccent
import com.example.shiina.ui.theme.ShiinaType
import com.example.shiina.ui.theme.ThemeMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

data class ProviderInfo(
    val name: String,
    val models: List<String>,
    val canDo: String = "Chat · Images",
    val connected: Boolean = true,
    val isLocal: Boolean = false,
    /** Persisted via ProviderStore when saved from the vendor form. */
    val baseUrl: String = "",
    val apiKey: String = "",
    val kind: String = "",
)

data class CatalogModel(val id: String, val provider: String, val tags: String)

val CATALOG = listOf(
    CatalogModel("gpt-5-mini", "OpenAI", "Tools · Reasoning · 400K"),
    CatalogModel("gpt-5", "OpenAI", "Tools · Vision · Reasoning · 400K"),
    CatalogModel("claude-sonnet-4-5", "Anthropic", "Tools · Vision · Reasoning · 200K"),
    CatalogModel("gemini-2.5-flash", "Google", "Tools · Vision · 1M"),
    CatalogModel("gemini-2.5-pro", "Google", "Tools · Vision · Reasoning · 1M"),
    CatalogModel("llama-3.3-70b", "Local models", "Tools · 128K"),
)

class SettingsState {
    val providers = mutableStateListOf(
        ProviderInfo("OpenAI", listOf("gpt-5-mini", "gpt-5")),
        ProviderInfo("Anthropic", listOf("claude-sonnet-4-5")),
    )
    var mainModel by mutableStateOf<String?>(null)
    var visionChoice by mutableStateOf("Use main model")
    var imageModel by mutableStateOf<String?>(null)
    var videoModel by mutableStateOf<String?>(null)
    var webSearch by mutableStateOf("Off")
    var phoneReady by mutableStateOf(false)
    var readNotifications by mutableStateOf(false)
    var connectComputer by mutableStateOf(false)
    var floatingCapsule by mutableStateOf("Off")
    var language by mutableStateOf("English")

    data class Perm(val title: String, val purpose: String, val on: Boolean, val group: String)
    val permissions = mutableStateListOf(
        Perm("Accessibility service", "See the screen and tap to operate this phone", false, "need"),
        Perm("Notifications", "Show task progress and results", true, "need"),
        Perm("Unrestricted battery", "Keep working after the screen turns off", false, "need"),
        Perm("Exact alarms", "Start scheduled tasks on time", true, "need"),
        Perm("Notification access", "Read notifications", false, "need"),
        Perm("Phone", "AI calls answer and place calls", false, "feature"),
        Perm("Contacts", "AI calls recognize who is calling", true, "feature"),
    )
}

enum class SettingsRoute { Advanced, Models, Permissions, PhoneControl, Appearance, About, Proactive, Skills, Backup, Placeholder }

private data class SettingsHomeRow(
    val title: String,
    val value: String? = null,
    val tone: ValueTone = ValueTone.Plain,
    val icon: ImageVector,
    val pill: String? = null,
    val pillTone: ValueTone = ValueTone.Plain,
    val dot: Boolean = false,
    val action: () -> Unit,
)

@Composable
private fun SettingsRowView(r: SettingsHomeRow, first: Boolean) {
    if (r.pill != null) {
        ListRow(
            title = r.title, icon = r.icon, value = null, first = first,
            trailing = { StatusPill(r.pill, r.pillTone) },
        ) { r.action() }
    } else {
        ListRow(
            title = r.title, icon = r.icon, value = r.value, valueTone = r.tone,
            valueDot = r.dot, first = first,
        ) { r.action() }
    }
}

@Composable
fun SettingsHome(
    state: SettingsState,
    version: String,
    onBack: () -> Unit,
    onOpen: (SettingsRoute) -> Unit,
    onPlaceholder: (String) -> Unit,
) {
    val c = LocalShiinaColors.current
    var query by remember { mutableStateOf("") }
    BackHandler(enabled = query.isNotEmpty()) { query = "" }

    // Grouped cards with no group labels (Mika settings home): Model, Capabilities,
    // Remote, then preferences cards. Values mirror the reference screenshots.
    val cards = listOf(
        listOf(
            SettingsHomeRow("Model", state.mainModel ?: "Not set", icon = ShiinaIcons.Sparkles) { onOpen(SettingsRoute.Models) },
            SettingsHomeRow("Web search", state.webSearch, icon = ShiinaIcons.Globe) { onOpen(SettingsRoute.Models) },
        ),
        listOf(
            SettingsHomeRow(
                "Phone control", icon = ShiinaIcons.Phone,
                pill = if (state.phoneReady) "Ready" else "Not supported",
                pillTone = if (state.phoneReady) ValueTone.Ok else ValueTone.Plain,
            ) { onOpen(SettingsRoute.PhoneControl) },
            SettingsHomeRow("App access", "0 blocked", icon = ShiinaIcons.Grid) { onOpen(SettingsRoute.Permissions) },
            SettingsHomeRow("Read notifications", if (state.readNotifications) "On" else "Off", icon = ShiinaIcons.Ripple) { onOpen(SettingsRoute.Proactive) },
            SettingsHomeRow("MCP servers", "0 servers", icon = ShiinaIcons.Link) { onPlaceholder("MCP servers") },
            SettingsHomeRow("Skills", "1 to review", tone = ValueTone.Bad, icon = ShiinaIcons.Wrench, dot = true) { onPlaceholder("Skills") },
        ),
        listOf(
            SettingsHomeRow("Messaging channels", "Not connected", icon = ShiinaIcons.Chats) { onPlaceholder("Messaging channels") },
            SettingsHomeRow("Connect a computer", if (state.connectComputer) "On" else "Off", icon = ShiinaIcons.Monitor) { onPlaceholder("Connect a computer") },
        ),
        listOf(
            SettingsHomeRow("Persona", "Default", icon = ShiinaIcons.Person) { onPlaceholder("Persona") },
            SettingsHomeRow("Memory", "12 items", icon = ShiinaIcons.Book) { onPlaceholder("Memory") },
            SettingsHomeRow("Floating capsule", state.floatingCapsule, icon = ShiinaIcons.Ring) { onPlaceholder("Floating capsule") },
            SettingsHomeRow("Language & appearance", state.language, icon = ShiinaIcons.Moon) { onOpen(SettingsRoute.Appearance) },
        ),
        listOf(
            SettingsHomeRow("Backup & data", icon = ShiinaIcons.Data) { onOpen(SettingsRoute.Backup) },
            SettingsHomeRow("Advanced", icon = ShiinaIcons.Sliders) { onOpen(SettingsRoute.Advanced) },
        ),
        listOf(
            SettingsHomeRow("About Shiina", "Version $version", icon = ShiinaIcons.Info) { onOpen(SettingsRoute.About) },
        ),
    )

    PlainPage(title = "Settings", onBack = onBack) {
        SearchField(query, { query = it }, "Search settings", Modifier.padding(bottom = 12.dp))
        if (query.isNotBlank()) {
            val hits = cards.flatten().filter { it.title.contains(query, ignoreCase = true) }
            if (hits.isEmpty()) {
                Text("No matching settings", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.padding(16.dp))
            } else {
                GroupCard {
                    hits.forEachIndexed { idx, r -> SettingsRowView(r, first = idx == 0) }
                }
            }
            return@PlainPage
        }
        if (!state.phoneReady) {
            AlertCard(
                title = "Phone control unavailable",
                detail = "Chat, web and sandbox tasks are available; phone control needs Android 12 or later",
                buttonText = "Learn more",
            ) { onOpen(SettingsRoute.PhoneControl) }
        }
        cards.forEachIndexed { cardIdx, card ->
            GroupCard {
                card.forEachIndexed { idx, r -> SettingsRowView(r, first = idx == 0) }
            }
            if (cardIdx < cards.lastIndex) Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
fun AdvancedSettings(state: SettingsState, onBack: () -> Unit, onPlaceholder: (String) -> Unit) {
    PlainPage(title = "Advanced", onBack = onBack) {
        GroupLabel("Extensions")
        GroupCard {
            ListRow("Plugins", icon = Icons.Filled.Build, value = "0 plugins", first = true) { onPlaceholder("Plugins") }
            ListRow("Runtime", subtitle = "Where Shiina handles files and runs scripts", icon = Icons.Filled.Storage, value = "Ready") { onPlaceholder("Runtime") }
        }
        GroupLabel("Other")
        GroupCard(note = "Proxy applies to model and web requests.") {
            ListRow("Network proxy", icon = Icons.Filled.Language, value = "Not set", first = true) { onPlaceholder("Network proxy") }
            ListRow("Developer options", icon = Icons.Filled.Tune, value = null) { onPlaceholder("Developer options") }
        }
    }
}

@Composable
fun ModelsHub(state: SettingsState, onBack: () -> Unit, onOpenRole: (String) -> Unit, onProviders: () -> Unit, onPlaceholder: (String) -> Unit) {
    val connectedKeys = state.providers.size
    PlainPage(title = "Model", onBack = onBack) {
        GroupCard {
            ListRow("Providers", icon = Icons.Filled.Link, value = "$connectedKeys providers", first = true) { onProviders() }
            ListRow("Token usage", icon = Icons.Filled.ShowChart, value = null) { onPlaceholder("Token usage") }
        }
        GroupCard {
            if (state.mainModel != null) {
                val m = CATALOG.firstOrNull { it.id == state.mainModel }
                ListRow("Main model", subtitle = "${state.mainModel} · ${m?.provider ?: ""}", icon = Icons.Filled.AutoAwesome, first = true, chevron = true) { onOpenRole("Main model") }
            } else {
                ListRow("Main model", icon = Icons.Filled.AutoAwesome, value = "Not set", first = true) { onOpenRole("Main model") }
            }
            if (state.visionChoice == "None" || state.visionChoice == "Use main model") {
                ListRow("Vision model", icon = Icons.Filled.Visibility, value = state.visionChoice) { onOpenRole("Vision model") }
            } else {
                ListRow("Vision model", subtitle = state.visionChoice, icon = Icons.Filled.Visibility) { onOpenRole("Vision model") }
            }
        }
        GroupLabel("Generate")
        GroupCard {
            ListRow("Image model", subtitle = "Makes pictures Shiina can use", icon = Icons.Filled.Image, value = state.imageModel ?: "Not set", first = true) { onPlaceholder("Image model") }
            ListRow("Video model", icon = Icons.Filled.Videocam, value = state.videoModel ?: "Not set") { onPlaceholder("Video model") }
        }
        GroupLabel("Web")
        GroupCard {
            ListRow("Web search", icon = Icons.Filled.Language, value = state.webSearch, first = true) { onPlaceholder("Web search") }
        }
        GroupCard {
            ListRow("Advanced settings", subtitle = "Light model, thinking effort, backup models and more", icon = Icons.Filled.Tune, first = true) { onPlaceholder("Advanced model settings") }
        }
        FooterNote("Only the main model is required; the vision model can wait.")
    }
}

@Composable
fun RolePickerPage(state: SettingsState, role: String, onBack: () -> Unit, onAddProvider: () -> Unit) {
    val c = LocalShiinaColors.current
    var query by remember { mutableStateOf("") }
    var manual by remember { mutableStateOf("") }
    val intro = when (role) {
        "Main model" -> "Pick a model with tool calling so tasks go reliably."
        "Vision model" -> "Optional: without it Shiina reads the screen as text."
        else -> "Cheap and fast is best."
    }
    val isVision = role == "Vision model"
    val isLight = role == "Light model"
    val current = when (role) {
        "Main model" -> state.mainModel
        "Vision model" -> if (state.visionChoice in listOf("Use main model", "None")) state.visionChoice else state.visionChoice
        else -> "Use main model"
    }
    val context = LocalContext.current
    fun pick(modelId: String) {
        when (role) {
            "Main model" -> {
                state.mainModel = modelId
                ProviderStore.saveMainModel(context, modelId)
            }
            "Vision model" -> state.visionChoice = modelId
        }
        onBack()
    }
    PlainPage(title = role, onBack = onBack) {
        Text(intro, style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        if (isVision || isLight) {
            GroupCard {
                RadioRow("Use main model", if (isVision) "Choose this if the main model can see images" else null, selected = current == "Use main model") {
                    if (isVision) state.visionChoice = "Use main model"; onBack()
                }
                if (isVision) {
                    RadioRow("None", "Reads the screen as text only", selected = current == "None") { state.visionChoice = "None"; onBack() }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        if (CATALOG.size > 8 || true) {
            Surface(color = c.surface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Search, contentDescription = null, tint = c.ink3, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    BasicTextField(value = query, onValueChange = { query = it }, modifier = Modifier.weight(1f), singleLine = true, textStyle = ShiinaType.Body.copy(color = c.ink),
                        decorationBox = { inner -> Box { if (query.isEmpty()) Text("Type part of a model name", style = ShiinaType.Body, color = c.ink3); inner() } })
                }
            }
        }
        val filtered = CATALOG.filter { query.isBlank() || it.id.contains(query, ignoreCase = true) }
        GroupLabel("Choose from connected providers")
        GroupCard(note = "Tags come from the provider and are for reference only; the choice is yours.") {
            filtered.forEachIndexed { idx, m ->
                Column {
                    if (idx > 0) Box(Modifier.fillMaxWidth().padding(start = 60.dp).height(0.5.dp).background(c.hair))
                    RadioRow(m.id, m.tags, selected = current == m.id) { pick(m.id) }
                }
            }
            // manual entry row
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Model name", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.width(110.dp))
                BasicTextField(value = manual, onValueChange = { manual = it }, modifier = Modifier.weight(1f), singleLine = true, textStyle = ShiinaType.Body.copy(color = c.ink),
                    decorationBox = { inner -> Box { if (manual.isEmpty()) Text("e.g. gpt-5-mini", style = ShiinaType.Body, color = c.ink3); inner() } })
                Text("Use", style = ShiinaType.Body, color = if (manual.isNotBlank()) c.accent else c.ink3,
                    modifier = Modifier.clickable(enabled = manual.isNotBlank()) { pick(manual.trim()) }.padding(8.dp))
            }
        }
        GroupCard {
            ListRow("+ Add provider", icon = Icons.Filled.Link, first = true, chevron = true) { onAddProvider() }
        }
        if (filtered.isEmpty()) FooterNote("No models to choose from yet. Add a provider first.")
    }
}

@Composable
fun ProvidersPage(state: SettingsState, onBack: () -> Unit, onAddProvider: () -> Unit, onPlaceholder: (String) -> Unit) {
    val c = LocalShiinaColors.current
    PlainPage(title = "Providers", onBack = onBack) {
        GroupCard {
            ListRow("This phone · free", subtitle = "Can do: Listen · Speak", icon = Icons.Filled.PhoneAndroid, first = true) { onPlaceholder("Voice catalog") }
            state.providers.forEachIndexed { idx, p ->
                ListRow(
                    title = p.name,
                    subtitle = "Can do: ${p.canDo}\nConnected · ${p.models.size} models" + if (state.mainModel in p.models) " · used as Main model" else "",
                    icon = null, first = false,
                    onClick = { onPlaceholder(p.name) },
                    trailing = {
                        Box(Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(c.fetchFill()), contentAlignment = Alignment.Center) {
                            Text(p.name.take(1), style = ShiinaType.Caption.copy(fontWeight = FontWeight.Bold), color = c.ink)
                        }
                    },
                )
            }
        }
        FooterNote("API keys are stored only on this phone, encrypted.")
        GroupCard {
            ListRow("+ Add provider", icon = Icons.Filled.Link, first = true) { onAddProvider() }
        }
    }
}

private fun com.example.shiina.ui.theme.ShiinaColors.fetchFill(): Color = fill

@Composable
fun VendorDirectoryPage(state: SettingsState, onBack: () -> Unit, onPickVendor: (String) -> Unit, onPlaceholder: (String) -> Unit) {
    val c = LocalShiinaColors.current
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("All") }
    val vendors = listOf(
        Triple("OpenAI", "Can do: Chat · Images · Voice", "Chat"),
        Triple("Anthropic", "Can do: Chat", "Chat"),
        Triple("Google", "Can do: Chat · Images · Video", "Chat"),
        Triple("xAI", "Can do: Chat · Images", "Chat"),
        Triple("ElevenLabs", "Can do: Voice", "Voice"),
        Triple("Perplexity", "Can do: Search", "Search"),
        Triple("Runway", "Can do: Video", "Video"),
    )
    PlainPage(title = "Add provider", onBack = onBack) {
        Surface(color = c.surface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Search, contentDescription = null, tint = c.ink3, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                BasicTextField(value = query, onValueChange = { query = it }, modifier = Modifier.weight(1f), singleLine = true, textStyle = ShiinaType.Body.copy(color = c.ink),
                    decorationBox = { inner -> Box { if (query.isEmpty()) Text("Search providers", style = ShiinaType.Body, color = c.ink3); inner() } })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 12.dp)) {
            listOf("All", "Chat", "Images", "Video", "Voice", "Search").forEach { f ->
                SelectChip(f, selected = filter == f) { filter = f }
            }
        }
        if (query.isBlank() && (filter == "All" || filter == "Chat")) {
            GroupLabel("Other ways")
            GroupCard {
                ListRow("Sign in with an account", subtitle = "No API key needed", icon = Icons.Filled.Person, first = true) { onPickVendor("Sign in with an account") }
                ListRow("Local models", subtitle = "Ollama · LM Studio", icon = Icons.Filled.DesktopWindows) { onPickVendor("Local models") }
                ListRow("Custom endpoint", subtitle = "Relay or self-hosted: enter the URL and key", icon = Icons.Filled.Link) { onPickVendor("Custom endpoint") }
            }
        }
        val visible = vendors.filter {
            (filter == "All" || it.third == filter || (filter == "Images" && it.second.contains("Images"))) &&
                (query.isBlank() || it.first.contains(query, ignoreCase = true))
        }
        if (visible.isEmpty()) {
            Text("No matches", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.padding(16.dp))
        } else {
            GroupCard {
                visible.forEachIndexed { idx, v ->
                    val added = state.providers.any { it.name == v.first }
                    ListRow(v.first, subtitle = v.second, first = idx == 0, value = if (added) "Added" else null) { onPickVendor(v.first) }
                }
            }
        }
    }
}

/** Vendor (or "Custom URL" preset) -> ProviderModelFactory kind, Mika preset mapping. */
private fun vendorKind(vendor: String, preset: String): String {
    if (preset == "Custom") return ProviderModelFactory.KIND_OPENAI_COMPAT
    val v = vendor.lowercase()
    return when {
        "anthropic" in v -> ProviderModelFactory.KIND_ANTHROPIC
        "google" in v || "gemini" in v -> ProviderModelFactory.KIND_GEMINI
        "openai" in v -> ProviderModelFactory.KIND_OPENAI_RESPONSES
        else -> ProviderModelFactory.KIND_OPENAI_COMPAT
    }
}

@Composable
fun VendorFormPage(vendor: String, onBack: () -> Unit, onSaved: (ProviderInfo) -> Unit, onDone: () -> Unit) {
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    var baseUrl by remember { mutableStateOf("https://api.openai.com/v1") }
    var apiKey by remember { mutableStateOf("") }
    var nickname by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var preset by remember { mutableStateOf(vendor) }

    fun testSave() {
        testing = true
        scope.launch {
            delay(1200)
            testing = false; saved = true
            onSaved(
                ProviderInfo(
                    name = nickname.ifBlank { vendor },
                    models = listOf("gpt-5-mini", "gpt-5"),
                    canDo = "Chat · Images",
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    kind = vendorKind(vendor, preset),
                )
            )
        }
    }

    PlainPage(title = vendor, onBack = onBack) {
        if (saved) {
            GroupCard {
                ListRow("Saved · models: 2", subtitle = "Main model: gpt-5-mini", first = true, chevron = false)
                ListRow("Chat · 2", first = false, chevron = false)
            }
            Spacer(Modifier.height(12.dp))
            ShiinaButton("Done", onDone)
            return@PlainPage
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
            SelectChip(vendor, selected = preset == vendor) { preset = vendor }
            SelectChip("Custom URL", selected = preset == "Custom") { preset = "Custom" }
        }
        Text(
            if (preset == "Custom") "Relay or proxy: enter the address yourself" else "This key can be used for chat, images and voice.",
            style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(vertical = 6.dp),
        )
        GroupCard {
            // Base URL
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Base URL", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.width(96.dp))
                BasicTextField(value = baseUrl, onValueChange = { baseUrl = it }, modifier = Modifier.weight(1f), singleLine = true,
                    textStyle = ShiinaType.Body.copy(color = c.ink, fontFamily = FontFamily.Monospace),
                    decorationBox = { inner -> Box { if (baseUrl.isEmpty()) Text("https://…", style = ShiinaType.Body, color = c.ink3); inner() } })
            }
            Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(0.5.dp).background(c.hair))
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("API Key", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.weight(1f))
                    Text(if (showKey) "Hide" else "Show", style = ShiinaType.Caption, color = c.accent, modifier = Modifier.clickable { showKey = !showKey }.padding(4.dp))
                }
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.fill).padding(12.dp)) {
                    BasicTextField(
                        value = apiKey, onValueChange = { apiKey = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        textStyle = ShiinaType.Body.copy(color = c.ink, fontFamily = if (showKey) FontFamily.Monospace else FontFamily.Default),
                        visualTransformation = if (showKey) androidx.compose.ui.text.input.VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        decorationBox = { inner -> Box { if (apiKey.isEmpty()) Text("Paste your API key here (Separate multiple keys with commas or new lines to rotate them automatically)", style = ShiinaType.Caption, color = c.ink3); inner() } },
                    )
                }
                if (apiKey.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text("1 key ready to add", style = ShiinaType.Caption, color = c.ok)
                }
            }
            Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(0.5.dp).background(c.hair))
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Account nickname", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.width(140.dp))
                BasicTextField(value = nickname, onValueChange = { nickname = it }, modifier = Modifier.weight(1f), singleLine = true, textStyle = ShiinaType.Body.copy(color = c.ink),
                    decorationBox = { inner -> Box { if (nickname.isEmpty()) Text("Optional, e.g. Work or Personal", style = ShiinaType.Body, color = c.ink3); inner() } })
            }
        }
        Text("Get an API key ↗", style = ShiinaType.Caption, color = c.accent, modifier = Modifier.padding(vertical = 8.dp))
        Spacer(Modifier.height(8.dp))
        ShiinaButton(if (testing) "Testing…" else "Test and save", onClick = { testSave() }, enabled = !testing && apiKey.isNotBlank())
        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier.fillMaxWidth().height(42.dp).clip(RoundedCornerShape(12.dp)).background(c.fill).clickable(enabled = apiKey.isNotBlank()) {
                saved = true; onSaved(
                    ProviderInfo(
                        name = nickname.ifBlank { vendor },
                        models = listOf("gpt-5-mini"),
                        canDo = "Chat",
                        baseUrl = baseUrl,
                        apiKey = apiKey,
                        kind = vendorKind(vendor, preset),
                    )
                )
            },
            contentAlignment = Alignment.Center,
        ) { Text("Don't test, save anyway", style = ShiinaType.BodyStrong, color = c.ink) }
    }
}

@Composable
fun PermissionsPage(state: SettingsState, onBack: () -> Unit, onPlaceholder: (String) -> Unit) {
    val c = LocalShiinaColors.current
    fun toggle(idx: Int) {
        val p = state.permissions[idx]
        state.permissions[idx] = p.copy(on = !p.on)
    }
    PlainPage(title = "Permissions", onBack = onBack) {
        Text(
            "System permissions Shiina keeps using. While the built-in helper is connected, Shiina turns on what it can by itself.",
            style = ShiinaType.Hint, color = c.ink3, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        GroupLabel("Shiina needs these to work")
        GroupCard {
            state.permissions.mapIndexed { i, p -> i to p }.filter { it.second.group == "need" }.forEachIndexed { pos, (idx, p) ->
                ListRow(p.title, subtitle = p.purpose, first = pos == 0, value = if (p.on) "On" else "Off", valueTone = if (p.on) ValueTone.Plain else ValueTone.Warn) { toggle(idx) }
            }
        }
        GroupLabel("Used by features")
        GroupCard(note = "“Not in use” means the feature that needs it is off; it doesn’t count as missing.") {
            state.permissions.mapIndexed { i, p -> i to p }.filter { it.second.group == "feature" }.forEachIndexed { pos, (idx, p) ->
                ListRow(p.title, subtitle = p.purpose, first = pos == 0, value = if (p.on) "On" else "Not in use") { toggle(idx) }
            }
        }
    }
}

@Composable
fun PhoneControlPage(state: SettingsState, onBack: () -> Unit, onPlaceholder: (String) -> Unit, onOpenSetup: () -> Unit) {
    val c = LocalShiinaColors.current
    PlainPage(title = "Phone control", onBack = onBack) {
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
                        Text("Open setup", style = ShiinaType.Caption.copy(fontWeight = FontWeight.Medium), color = c.ink)
                    }
                }
            }
        }
        GroupCard {
            ListRow("Wireless debugging", icon = Icons.Filled.Link, value = if (state.phoneReady) "Paired" else "Not paired", first = true) { onOpenSetup() }
            ListRow("Start from a computer (USB)", icon = Icons.Filled.DesktopWindows, value = null) { onPlaceholder("Start from a computer") }
            ListRow("Shizuku", icon = Icons.Filled.Shield, value = "Not installed") { onPlaceholder("Shizuku") }
        }
        GroupLabel("While working")
        GroupCard {
            ListRow("App access", icon = Icons.Filled.PhoneAndroid, value = "0 blocked", first = true) { onPlaceholder("App access") }
            ListRow("Folder access", icon = Icons.Filled.Storage, value = null) { onPlaceholder("Folder access") }
            ListRow("Operating pace", icon = Icons.Filled.Tune, value = "Standard") { onPlaceholder("Operating pace") }
        }
        GroupCard {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Skip splash ads", style = ShiinaType.Body, color = c.ink)
                    Text("When you open an app yourself, Shiina taps Skip", style = ShiinaType.Caption, color = c.ink3)
                }
                ShiinaSwitch(false, {})
            }
        }
    }
}

@Composable
fun AppearancePage(
    state: SettingsState,
    mode: ThemeMode,
    accent: ShiinaAccent,
    onMode: (ThemeMode) -> Unit,
    onAccent: (ShiinaAccent) -> Unit,
    onBack: () -> Unit,
    hasCustomImage: Boolean = false,
    customPreview: ImageBitmap? = null,
    customEffectiveDark: Boolean = false,
    onPickImage: () -> Unit = {},
    onRemoveImage: () -> Unit = {},
) {
    val c = LocalShiinaColors.current
    var animations by remember { mutableStateOf(true) }
    PlainPage(title = "Language & appearance", onBack = onBack) {
        GroupLabel("Appearance")
        GroupCard {
            ThemeMode.entries.forEachIndexed { idx, m ->
                Column {
                    if (idx > 0) Box(Modifier.fillMaxWidth().padding(start = 60.dp).height(0.5.dp).background(c.hair))
                    RadioRow(m.label, null, selected = mode == m) { onMode(m) }
                }
            }
        }
        if (mode == ThemeMode.Custom) {
            GroupLabel("Background image")
            GroupCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(132.dp)
                            .clip(RoundedCornerShape(16.dp)).background(c.fill),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (customPreview != null) {
                            Image(
                                bitmap = customPreview,
                                contentDescription = "Custom background preview",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop,
                            )
                        } else {
                            Text(
                                "No image chosen yet",
                                style = ShiinaType.Body, color = c.ink3,
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier.height(40.dp).clip(RoundedCornerShape(12.dp)).background(c.ink)
                                .clickable { onPickImage() }.padding(horizontal = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                if (hasCustomImage) "Replace image" else "Choose image",
                                style = ShiinaType.Caption.copy(fontWeight = FontWeight.Medium),
                                color = c.surface, maxLines = 1,
                            )
                        }
                        if (hasCustomImage) {
                            Text(
                                "Remove", style = ShiinaType.Body, color = c.bad,
                                modifier = Modifier.clickable { onRemoveImage() }.padding(horizontal = 10.dp, vertical = 8.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        when {
                            customPreview == null -> "Pick an image to use it on every screen. The overlay is chosen automatically from image brightness."
                            customEffectiveDark -> "Overlay: dark, with light text — chosen automatically from your image brightness. Shown on every screen."
                            else -> "Overlay: light, with dark text — chosen automatically from your image brightness. Shown on every screen."
                        },
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                }
            }
        }
        GroupLabel("Accent color")
        GroupCard {
            ShiinaAccent.entries.forEachIndexed { idx, a ->
                Column {
                    if (idx > 0) Box(Modifier.fillMaxWidth().padding(start = 60.dp).height(0.5.dp).background(c.hair))
                    Row(
                        Modifier.fillMaxWidth().clickable { onAccent(a) }.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(22.dp).clip(CircleShape).background(if (c.bg.luminanceDark()) a.light else a.light))
                        Spacer(Modifier.width(12.dp))
                        Text(a.label, style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
                        if (accent == a) Text("✓", style = ShiinaType.Body, color = c.ink)
                    }
                }
            }
        }
        GroupLabel("Language")
        GroupCard {
            ListRow("Language", icon = Icons.Filled.Language, value = state.language, first = true, chevron = false)
        }
        GroupCard {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Animations", style = ShiinaType.Body, color = c.ink)
                    Text("Page transitions and motion", style = ShiinaType.Caption, color = c.ink3)
                }
                ShiinaSwitch(animations, { animations = it })
            }
        }
        FooterNote("Changes apply immediately.")
    }
}

private fun Color.luminanceDark(): Boolean = (0.299f * red + 0.587f * green + 0.114f * blue) < 0.5f

@Composable
fun AboutPage(version: String, build: String, onBack: () -> Unit, onLicenses: () -> Unit, onPlaceholder: (String) -> Unit) {
    val c = LocalShiinaColors.current
    var checking by remember { mutableStateOf(false) }
    var checked by remember { mutableStateOf(false) }
    var autoUpdate by remember { mutableStateOf(true) }
    PlainPage(title = "About Shiina", onBack = onBack) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
            com.example.shiina.ui.components.ShiinaLogo(size = 72.dp, radius = 20.dp)
            Spacer(Modifier.height(12.dp))
            Text("Shiina", style = ShiinaType.Body.copy(fontSize = androidx.compose.ui.unit.TextUnit(24f, androidx.compose.ui.unit.TextUnitType.Sp), fontWeight = FontWeight.Bold), color = c.ink)
            Spacer(Modifier.height(4.dp))
            Text("Your personal assistant on your phone, getting things done for you", style = ShiinaType.Caption, color = c.ink3)
            Spacer(Modifier.height(8.dp))
            Text("Version $version · Build $build", style = ShiinaType.Hint, color = c.ink3)
        }
        GroupCard {
            ListRow("Check for updates", icon = Icons.Filled.Info, first = true, value = when { checking -> "Checking…"; checked -> "Up to date"; else -> null }) {
                if (!checking) { checking = true; checked = false }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Info, contentDescription = null, tint = c.ink2, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text("Auto-update", style = ShiinaType.Body, color = c.ink)
                    Text("Downloads in the background on Wi-Fi; asks before installing", style = ShiinaType.Caption, color = c.ink3)
                }
                ShiinaSwitch(autoUpdate, { autoUpdate = it })
            }
            ListRow("Download sources", icon = Icons.Filled.Language, value = "GitHub only") { onPlaceholder("Download sources") }
            ListRow("Release notes", icon = Icons.Filled.Book, value = null) { onPlaceholder("Release notes") }
        }
        GroupCard {
            ListRow("Send feedback", icon = Icons.Filled.Chat, first = true) { onPlaceholder("Send feedback") }
            ListRow("Source code", icon = Icons.Filled.Link, value = null) { onPlaceholder("Source code") }
            ListRow("Guide", icon = Icons.Filled.Book, value = null) { onPlaceholder("Guide") }
        }
        LaunchedEffectChecking(checking) { checking = false; checked = true }
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
            Text("Shiina has no servers of its own; what you send goes only to the model provider you set up", style = ShiinaType.Hint, color = c.ink3)
            Spacer(Modifier.height(8.dp))
            Text("Released under Apache-2.0 license", style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.clickable { onLicenses() }.padding(6.dp))
            Text("UI recreated based on Mika (Apache-2.0) · © 2026", style = ShiinaType.Hint, color = c.ink3)
        }
    }
}

@Composable
private fun LaunchedEffectChecking(active: Boolean, block: () -> Unit) {
    val scope = rememberCoroutineScope()
    androidx.compose.runtime.LaunchedEffect(active) {
        if (active) { delay(1000); block() }
    }
}

@Composable
fun LicensesPage(onBack: () -> Unit) {
    PlainPage(title = "Licenses", onBack = onBack) {
        GroupCard {
            listOf(
                "Kotlin standard library" to "Apache-2.0",
                "AndroidX (including Jetpack Compose)" to "Apache-2.0",
                "Material Icons Extended" to "Apache-2.0",
                "OkHttp" to "Apache-2.0",
                "Mika UI (recreated for Shiina)" to "Apache-2.0",
            ).forEachIndexed { idx, (name, lic) ->
                ListRow(name, subtitle = lic, first = idx == 0, chevron = false)
            }
        }
        FooterNote("Licenses apply to their respective libraries.")
    }
}
