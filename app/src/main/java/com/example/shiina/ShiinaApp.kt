package com.example.shiina

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.example.shiina.chat.ChatScreen
import com.example.shiina.chat.ChatState
import com.example.shiina.chat.DrawerContent
import com.example.shiina.chat.SessionRow
import com.example.shiina.settings.AboutPage
import com.example.shiina.settings.AdvancedSettings
import com.example.shiina.settings.AppearancePage
import com.example.shiina.settings.LicensesPage
import com.example.shiina.settings.ModelsHub
import com.example.shiina.settings.PermissionsPage
import com.example.shiina.settings.PhoneControlPage
import com.example.shiina.settings.ProviderInfo
import com.example.shiina.settings.ProviderStore
import com.example.shiina.settings.StoredProvider
import com.example.shiina.settings.ProvidersPage
import com.example.shiina.settings.RolePickerPage
import com.example.shiina.settings.SettingsHome
import com.example.shiina.settings.SettingsRoute
import com.example.shiina.settings.SettingsState
import com.example.shiina.settings.VendorDirectoryPage
import com.example.shiina.settings.VendorFormPage
import com.example.shiina.setup.ModelSetupPage
import com.example.shiina.setup.PhoneSetupPage
import com.example.shiina.setup.WelcomePage
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.core.theme.Appearance
import com.example.shiina.core.theme.AppearanceMode
import com.example.shiina.ui.theme.AppBackground
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaAccent
import com.example.shiina.ui.theme.ShiinaTheme
import com.example.shiina.ui.theme.ThemeMode
import com.example.shiina.ui.theme.ThemeStore
import com.example.shiina.ui.theme.rememberCustomBackground
import kotlin.math.roundToInt

enum class Route { Chat, Settings, Advanced, Models, Providers, AddProvider, VendorForm, RolePicker, Permissions, PhoneControl, Appearance, About, Licenses, Welcome, ModelSetup, PhoneSetup, Placeholder }

data class NavEntry(val route: Route, val param: String = "")

private val PLAIN_ROUTES = setOf(
    Route.Settings, Route.Advanced, Route.Models, Route.Providers, Route.AddProvider, Route.VendorForm,
    Route.RolePicker, Route.Permissions, Route.PhoneControl, Route.Appearance, Route.About, Route.Licenses,
    Route.PhoneSetup, Route.Placeholder,
)

@Composable
fun ShiinaRoot() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Persisted appearance (SharedPreferences via ThemeStore): mode, accent, custom image.
    var themeMode by remember { mutableStateOf(ThemeStore.loadMode(context)) }
    var accent by remember { mutableStateOf(ThemeStore.loadAccent(context)) }
    var bgVersion by remember { mutableIntStateOf(0) }
    val imageFile = remember { ThemeStore.imageFile(context) }
    val bgState = rememberCustomBackground(
        file = if (ThemeStore.hasImage(context)) imageFile else null,
        version = bgVersion,
    )
    val bgBitmap = bgState.value.first
    val bgLuminance = bgState.value.second
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && ThemeStore.savePickedImage(context, uri)) bgVersion++
    }
    fun updateMode(m: ThemeMode) { themeMode = m; ThemeStore.saveMode(context, m) }
    fun updateAccent(a: ShiinaAccent) { accent = a; ThemeStore.saveAccent(context, a) }

    val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
    val coreMode = when (themeMode) {
        ThemeMode.System -> AppearanceMode.SYSTEM
        ThemeMode.Light -> AppearanceMode.LIGHT
        ThemeMode.Dark -> AppearanceMode.DARK
        ThemeMode.Custom -> AppearanceMode.CUSTOM
    }
    val effectiveDark = Appearance.resolveEffectiveDark(coreMode, systemDark, bgLuminance)
    val hasCustomBg = themeMode == ThemeMode.Custom && bgBitmap != null && bgLuminance != null
    val scrimColor = (if (effectiveDark) Color.Black else Color.White)
        .copy(alpha = Appearance.scrimAlpha(coreMode, systemDark, bgLuminance))

    SideEffect {
        val activity = context as? Activity
        activity?.window?.let { w ->
            androidx.core.view.WindowCompat.getInsetsController(w, w.decorView).apply {
                isAppearanceLightStatusBars = !effectiveDark
                isAppearanceLightNavigationBars = !effectiveDark
            }
        }
    }

    val settings = remember { SettingsState() }
    // Restore persisted providers + main model (ProviderStore) over the mock defaults.
    remember(context) {
        val stored = ProviderStore.load(context)
        if (stored.isNotEmpty()) {
            settings.providers.clear()
            settings.providers += stored.map { ProviderInfo(it.name, it.models, baseUrl = it.baseUrl, apiKey = it.apiKey, kind = it.kind) }
        }
        ProviderStore.loadMainModel(context)?.let { settings.mainModel = it }
        Unit
    }
    val chat = remember { ChatState(scope, context.applicationContext) }
    var onboardingDone by rememberSaveable { mutableStateOf(false) }

    val stack = remember { mutableStateListOf(if (onboardingDone) NavEntry(Route.Chat) else NavEntry(Route.Welcome)) }
    var drawerOpen by remember { mutableStateOf(false) }
    var reopenDrawerOnBack by remember { mutableStateOf(false) }
    var hasProjects by remember { mutableStateOf(false) }
    var showNewProject by remember { mutableStateOf(false) }

    val sessions = remember {
        mutableStateListOf(
            SessionRow("s1", "Play anime on Anilab2", "12:33", "Recent", current = true),
            SessionRow("s2", "Watch Tower Climb Survival gameplay", "Yesterday", "Recent", subtitle = "m.youtube.com", chip = "Web"),
            SessionRow("s3", "Access Anilab2 anime site", "Yesterday", "Recent"),
            SessionRow("s4", "Summarize my inbox", "Yesterday", "Recent"),
            SessionRow("s5", "Plan a trip to Manila", "Mon", "Recent"),
            SessionRow("s6", "Tower Climb Survival tips", "Mon", "Recent"),
            SessionRow("s7", "Book a flight to Manila", "Last week", "Recent"),
            SessionRow("s8", "Old project notes", "Last week", "Archived"),
        )
    }
    var currentSessionId by remember { mutableStateOf("s1") }

    fun push(route: Route, param: String = "") {
        val entry = NavEntry(route, param)
        if (stack.lastOrNull() != entry) stack += entry
    }
    fun pop() {
        if (stack.size > 1) {
            stack.removeAt(stack.lastIndex)
            if (stack.last().route == Route.Chat && reopenDrawerOnBack) {
                drawerOpen = true; reopenDrawerOnBack = false
            }
        }
    }
    fun resetChat() { stack.clear(); stack += NavEntry(Route.Chat) }
    fun newChat() {
        chat.newChat()
        val id = "new-${System.currentTimeMillis()}"
        currentSessionId = id
        sessions.add(0, SessionRow(id, "New chat", "now", "Recent", current = true))
        // mark previous current off is cosmetic via currentSessionId compare in drawer
    }
    fun pushFromDrawer(route: Route, param: String) {
        drawerOpen = false
        reopenDrawerOnBack = true
        push(route, param)
    }
    // if onboarding finished externally ensure stack sane
    androidx.compose.runtime.LaunchedEffect(onboardingDone) {
        if (onboardingDone && stack.none { it.route == Route.Chat }) { stack.clear(); stack += NavEntry(Route.Chat) }
        if (!onboardingDone && stack.size == 1 && stack.first().route == Route.Chat) { /* returning user in same process: keep chat */ }
    }

    val current = stack.last()
    BackHandler(enabled = drawerOpen) { drawerOpen = false }
    BackHandler(enabled = stack.size > 1 && current.route != Route.Welcome) { pop() }

    ShiinaTheme(
        darkTheme = effectiveDark,
        accent = accent,
        plainList = current.route in PLAIN_ROUTES,
        chat = current.route == Route.Chat,
        hasCustomBg = hasCustomBg,
        customScrim = scrimColor,
    ) {
        val c = LocalShiinaColors.current
        Box(Modifier.fillMaxSize().background(if (hasCustomBg) Color.Transparent else c.bg)) {
            AppBackground(bitmap = if (hasCustomBg) bgBitmap else null, scrim = scrimColor)
            AnimatedContent(
                targetState = current,
                transitionSpec = {
                    (androidx.compose.animation.slideInHorizontally(tween(220)) { it } + androidx.compose.animation.fadeIn(tween(140))) togetherWith
                        (androidx.compose.animation.slideOutHorizontally(tween(220)) { -it / 4 } + androidx.compose.animation.fadeOut(tween(200)))
                },
                label = "nav",
            ) { entry ->
                when (entry.route) {
                    Route.Welcome -> WelcomePage(
                        onGetStarted = { push(Route.ModelSetup) },
                        onSkipSetup = { onboardingDone = true; resetChat() },
                    )
                    Route.ModelSetup -> ModelSetupPage(
                        state = settings,
                        onBack = { pop() },
                        onNext = { push(Route.PhoneSetup, "onboarding") },
                        onOpenRole = { push(Route.RolePicker, it) },
                        onProviders = { push(Route.Providers) },
                        onSkipSetup = { onboardingDone = true; resetChat() },
                    )
                    Route.PhoneSetup -> {
                        val fromOnboarding = entry.param == "onboarding"
                        PhoneSetupPage(
                            state = settings,
                            onBack = { pop() },
                            onNotNow = {
                                if (fromOnboarding) { onboardingDone = true; resetChat() } else pop()
                            },
                            onDone = {
                                if (fromOnboarding) { onboardingDone = true; resetChat() } else pop()
                            },
                        )
                    }
                    Route.Chat -> ChatWithDrawerHost(
                        drawerOpen = drawerOpen,
                        onDrawerOpenChange = { drawerOpen = it },
                        content = {
                            ChatScreen(
                                state = chat,
                                hasRunningOtherChats = sessions.any { it.running && it.id != currentSessionId },
                                onOpenDrawer = { drawerOpen = true },
                                onNewChat = { newChat() },
                                onMenuAction = { action ->
                                    when (action) {
                                        "Models" -> push(Route.Models)
                                        else -> push(Route.Placeholder, action)
                                    }
                                },
                            )
                        },
                        drawer = {
                            DrawerContent(
                                sessions = sessions.toList(),
                                currentSessionId = currentSessionId,
                                hasProjects = hasProjects,
                                setupIncomplete = !settings.phoneReady || settings.mainModel == null,
                                onClose = { drawerOpen = false },
                                onNewChat = { newChat(); drawerOpen = false },
                                onOpenSession = { row ->
                                    currentSessionId = row.id
                                    if (row.id == "s1") chat.seedConversation() else chat.newChat()
                                    drawerOpen = false
                                },
                                onNav = { key ->
                                    when (key) {
                                        "update" -> pushFromDrawer(Route.Placeholder, "Update")
                                        "saved" -> pushFromDrawer(Route.Placeholder, "Saved tasks")
                                        "plans" -> pushFromDrawer(Route.Placeholder, "Scheduled tasks")
                                        "files" -> pushFromDrawer(Route.Placeholder, "Files")
                                        "browser" -> pushFromDrawer(Route.Placeholder, "Browser")
                                        "mini" -> pushFromDrawer(Route.Placeholder, "Mini apps")
                                        "calls" -> pushFromDrawer(Route.Placeholder, "AI calls")
                                        "teach" -> pushFromDrawer(Route.Placeholder, "Teach Shiina")
                                        else -> pushFromDrawer(Route.Placeholder, key)
                                    }
                                },
                                onOpenSettings = { pushFromDrawer(Route.Settings, ""); },
                                onNewProject = { drawerOpen = false; showNewProject = true },
                            )
                        },
                    )
                    Route.Settings -> SettingsHome(
                        state = settings, version = BuildConfig.VERSION_NAME,
                        onBack = { pop() },
                        onOpen = { r ->
                            when (r) {
                                SettingsRoute.Advanced -> push(Route.Advanced)
                                SettingsRoute.Models -> push(Route.Models)
                                SettingsRoute.Permissions -> push(Route.Permissions)
                                SettingsRoute.PhoneControl -> push(Route.PhoneControl)
                                SettingsRoute.Appearance -> push(Route.Appearance)
                                SettingsRoute.About -> push(Route.About)
                                SettingsRoute.Backup -> push(Route.Placeholder, "Backup & data")
                                SettingsRoute.Proactive -> push(Route.Placeholder, "Read notifications")
                                SettingsRoute.Skills -> push(Route.Placeholder, "Skills")
                                SettingsRoute.Placeholder -> push(Route.Placeholder, "Settings")
                            }
                        },
                        onPlaceholder = { push(Route.Placeholder, it) },
                    )
                    Route.Advanced -> AdvancedSettings(settings, onBack = { pop() }, onPlaceholder = { push(Route.Placeholder, it) })
                    Route.Models -> ModelsHub(
                        state = settings, onBack = { pop() },
                        onOpenRole = { push(Route.RolePicker, it) },
                        onProviders = { push(Route.Providers) },
                        onPlaceholder = { push(Route.Placeholder, it) },
                    )
                    Route.Providers -> ProvidersPage(settings, onBack = { pop() }, onAddProvider = { push(Route.AddProvider) }, onPlaceholder = { push(Route.Placeholder, it) })
                    Route.AddProvider -> VendorDirectoryPage(settings, onBack = { pop() }, onPickVendor = { push(Route.VendorForm, it) }, onPlaceholder = { push(Route.Placeholder, it) })
                    Route.VendorForm -> VendorFormPage(
                        vendor = entry.param.ifBlank { "OpenAI" },
                        onBack = { pop() },
                        onSaved = { p: ProviderInfo ->
                            if (settings.providers.none { it.name == p.name }) settings.providers += p
                            ProviderStore.save(
                                context,
                                StoredProvider(
                                    name = p.name,
                                    baseUrl = p.baseUrl,
                                    apiKey = p.apiKey,
                                    models = p.models,
                                    kind = p.kind,
                                ),
                            )
                        },
                        onDone = {
                            // pop back to Models hub if present, else pop
                            val idx = stack.indexOfLast { it.route == Route.Models }
                            if (idx >= 0) { while (stack.size > idx + 1) stack.removeAt(stack.lastIndex) } else pop()
                        },
                    )
                    Route.RolePicker -> RolePickerPage(
                        state = settings, role = entry.param.ifBlank { "Main model" },
                        onBack = { pop() }, onAddProvider = { push(Route.AddProvider) },
                    )
                    Route.Permissions -> PermissionsPage(settings, onBack = { pop() }, onPlaceholder = { push(Route.Placeholder, it) })
                    Route.PhoneControl -> PhoneControlPage(settings, onBack = { pop() }, onPlaceholder = { push(Route.Placeholder, it) }, onOpenSetup = { push(Route.PhoneSetup, "settings") })
                    Route.Appearance -> AppearancePage(
                        state = settings, mode = themeMode, accent = accent,
                        onMode = { updateMode(it) }, onAccent = { updateAccent(it) }, onBack = { pop() },
                        hasCustomImage = bgBitmap != null,
                        customPreview = bgBitmap,
                        customEffectiveDark = effectiveDark,
                        onPickImage = {
                            picker.launch(
                                PickVisualMediaRequest.Builder()
                                    .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    .build(),
                            )
                        },
                        onRemoveImage = { ThemeStore.removeImage(context); bgVersion++ },
                    )
                    Route.About -> AboutPage(BuildConfig.VERSION_NAME, BuildConfig.GIT_HASH, onBack = { pop() }, onLicenses = { push(Route.Licenses) }, onPlaceholder = { push(Route.Placeholder, it) })
                    Route.Licenses -> LicensesPage(onBack = { pop() })
                    Route.Placeholder -> PlaceholderRoute(title = entry.param.ifBlank { "Shiina" }, onBack = { pop() })
                }
            }
        }
    }

    if (showNewProject) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewProject = false },
            title = { Text("New project") },
            text = {
                Column {
                    Text("Give this project a name. Chats can be grouped under it.")
                    Spacer(Modifier.height(12.dp))
                    androidx.compose.foundation.text.BasicTextField(
                        value = name, onValueChange = { name = it }, singleLine = true,
                        decorationBox = { inner -> Box { if (name.isEmpty()) Text("Project name", color = Color.Gray); inner() } },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { hasProjects = true; showNewProject = false }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showNewProject = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun PlaceholderRoute(title: String, onBack: () -> Unit) {
    PlainPage(title = title, onBack = onBack) {
        GroupCard {
            ListRow(title, subtitle = "Recreated shell state — content mounts here in Shiina.", first = true, chevron = false)
        }
        FooterNote("Built with Mika’s plain-list layout: white groups on grey, back-chevron top bar.")
        Spacer(Modifier.height(8.dp))
        Text("Build ${BuildConfig.VERSION_NAME} (${BuildConfig.GIT_HASH})", color = LocalShiinaColors.current.ink3)
    }
}

@Composable
private fun ChatWithDrawerHost(
    drawerOpen: Boolean,
    onDrawerOpenChange: (Boolean) -> Unit,
    content: @Composable () -> Unit,
    drawer: @Composable () -> Unit,
) {
    val progress by animateFloatAsState(if (drawerOpen) 1f else 0f, tween(256), label = "drawer")
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val maxW = maxWidth
        val density = LocalDensity.current
        val drawerWidthDp = minOf(360.dp, maxW * 0.85f, maxW - 48.dp)
        var dragProgress by remember { mutableFloatStateOf(-1f) }
        val effective = if (dragProgress >= 0f) dragProgress else progress

        if (effective > 0.01f) {
            Box(Modifier.width(drawerWidthDp).fillMaxSize()) { drawer() }
        }
        Box(
            modifier = Modifier.fillMaxSize()
                .offset { IntOffset((with(density) { drawerWidthDp.toPx() } * effective).roundToInt(), 0) }
                .graphicsLayer {
                    scaleY = 1f - 0.04f * effective
                    shadowElevation = 16.dp.toPx() * effective
                }
                .clip(RoundedCornerShape((32 * effective).dp))
                .pointerInput(drawerOpen) {
                    var accumulated = 0f
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            val w = with(density) { drawerWidthDp.toPx() }
                            val target = accumulated / w
                            onDrawerOpenChange(effective + target > 0.4f)
                            dragProgress = -1f; accumulated = 0f
                        },
                        onDragCancel = { dragProgress = -1f; accumulated = 0f },
                    ) { change, amount ->
                        change.consume()
                        accumulated += amount
                        val w = with(density) { drawerWidthDp.toPx() }
                        dragProgress = (effective + amount / w).coerceIn(0f, 1f)
                    }
                },
        ) {
            content()
            if (effective > 0.02f) {
                val c = LocalShiinaColors.current
                Box(
                    Modifier.fillMaxSize()
                        .background(
                            if (c.hasCustomBg) c.customScrim.copy(alpha = 0.45f * effective)
                            else c.bg.copy(alpha = 0.45f * effective),
                        )
                        .clickable { onDrawerOpenChange(false) },
                )
            }
        }
    }
}
