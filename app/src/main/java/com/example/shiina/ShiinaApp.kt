package com.example.shiina

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.shiina.chat.ChatScreen
import com.example.shiina.chat.ChatState
import com.example.shiina.chat.ChatWithDrawerHost
import com.example.shiina.ui.components.QuitPrompt
import com.example.shiina.chat.ChatItem
import com.example.shiina.chat.WorkersRoot
import com.example.shiina.chat.WorkerDetailPage
import com.example.shiina.chat.WorkerStore
import com.example.shiina.chat.Role
import com.example.shiina.chat.HowItWentRoute
import com.example.shiina.chat.RunDetailPage
import com.example.shiina.chat.AndroidSelfPort
import com.example.shiina.chat.AttachmentPicker
import com.example.shiina.chat.LunaBridge
import com.example.shiina.chat.UiCommands
import com.example.shiina.chat.Picked
import com.example.shiina.chat.SelfScreenRegistry
import com.example.shiina.assistant.AssistPanelHolder
import com.example.shiina.assistant.AssistPanelRoot
import com.example.shiina.capsule.CapsuleActions
import com.example.shiina.capsule.CapsuleService
import com.example.shiina.capsule.CapsuleShortcutsPrefs
import com.example.shiina.capsule.CapsuleStateHolder
import com.example.shiina.capsule.CapsuleVisualState
import com.example.shiina.calls.CallAudioCheckRoot
import com.example.shiina.calls.CallHistoryRoot
import com.example.shiina.calls.ActiveCallScreen
import com.example.shiina.calls.CallStateHolder
import com.example.shiina.calls.CallPersonaRoot
import com.example.shiina.calls.CallSettingsRoot
import com.example.shiina.calls.CallTemplatesRoot
import com.example.shiina.calls.OutgoingCallHostScreen
import com.example.shiina.remoteapp.TelecomCallPort
import com.example.shiina.files.FileLibraryRoot
import com.example.shiina.files.FileViewerRoot
import com.example.shiina.files.SandboxPortImpl
import com.example.shiina.files.ShareInHandler
import com.example.shiina.files.ShareInResult
import com.example.shiina.files.TerminalRoot
import com.example.shiina.skills.TeachRoot
import com.example.shiina.browser.BrowserRoot
import com.example.shiina.tasks.SavedTasksRoot
import com.example.shiina.tasks.PlansRoot
import com.example.shiina.tasks.Plan
import com.example.shiina.tasks.SavedTask
import com.example.shiina.miniapps.MiniAppsRoot
import com.example.shiina.miniapps.MiniAppRunRoot
import com.example.shiina.update.UpdateReadyCapsule
import com.example.shiina.voice.ChatVoiceCallHost
import com.example.shiina.voice.VoiceCallRoot
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.example.shiina.chat.ConversationStore
import com.example.shiina.chat.PersonalHistoryImport
import com.example.shiina.chat.DrawerContent
import com.example.shiina.chat.ProjectStore
import com.example.shiina.chat.SessionRow
import com.example.shiina.settings.AboutPage
import com.example.shiina.settings.AdvancedSettings
import com.example.shiina.settings.AppearancePage
import com.example.shiina.settings.Feature
import com.example.shiina.settings.FeaturePage
import com.example.shiina.settings.LicensesPage
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.settings.ModelsHub
// Checklist #67/#69: Route.Permissions mounts permissions2/PermissionsRoot
// and Route.PhoneControl mounts phonecontrol/PhoneControlRoot; the old
// settings/ page bodies are no longer mounted (deleted below).
import com.example.shiina.settings.AppAccessScreen
import com.example.shiina.selfcheck.SelfCheckRoot
import com.example.shiina.settings.ProviderInfo
import com.example.shiina.settings.ProviderStore
import com.example.shiina.settings.StoredProvider
import com.example.shiina.settings.RolePickerPage
import com.example.shiina.settings.SettingsHome
import com.example.shiina.settings.SettingsRoute
import com.example.shiina.settings.SettingsState
import com.example.shiina.settings.VendorDetailPage
import com.example.shiina.settings.VendorDirectoryPage
import com.example.shiina.settings.VendorFormPage
import com.example.shiina.setup.ModelSetupPage
import com.example.shiina.setup.phoneReadyNow
import com.example.shiina.setup.PermissionsSetupPage
import com.example.shiina.setup.PhoneSetupPage
import com.example.shiina.setup.WelcomePage
import com.example.shiina.device.DeviceProfiles
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.core.chat.ChatTitles
import com.example.shiina.core.theme.Appearance
import com.example.shiina.core.theme.AppearanceMode
import com.example.shiina.core.theme.BackgroundKind
import com.example.shiina.ui.theme.AppBackground
import com.example.shiina.ui.theme.GlassBackdropSource
import com.example.shiina.ui.theme.GradientBackground
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaAccent
import com.example.shiina.ui.theme.darkColors
import com.example.shiina.ui.theme.lightColors
import com.example.shiina.ui.theme.ShiinaTheme
import com.example.shiina.ui.theme.ThemeMode
import com.example.shiina.ui.theme.ThemeStore
import com.example.shiina.ui.theme.rememberCustomBackground
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Route.CallSettings is a kept legacy alias of Route.Calls (#38): the enum
// entry stays so Route.valueOf("CallSettings") (openHostTarget, UiCommands
// "Route.CallSettings"/"open_callsettings"), saved back stacks, and any
// external Route.* target keep resolving to the one Phone calls page.
// Canonical for new code: Route.Calls.
// Route.Language is likewise a kept legacy alias of Route.Appearance
// (#65/#66): AppearancePage is now the one "Language & appearance" page
// (language picker inline as its Language group), so saved stacks and any
// external Route.Language target keep resolving — to the same page, with
// the APP_LANGUAGE focus param carried through. Canonical: Route.Appearance.
enum class Route { Chat, Settings, Advanced, Models, Providers, AddProvider, VendorDetail, VendorForm, FreeDownload, RolePicker, Permissions, PhoneControl, PhoneOps, AppAccess, AppPace, SelfCheck, Readiness, Appearance, Language, About, Licenses, Welcome, ModelSetup, PhoneSetup, PermissionsSetup, Tour, Feature, SavedTasks, Plans, Files, Browser, MiniApps, Calls, Teach, Terminal, RunDetail, HowItWent, MiniAppRun, FileViewer, CallHistory, ActiveCall, CallSettings, CallPersona, CallTemplates, CallAudioCheck, VoiceCall, PermissionExplainer, SettingsShell, DeviceDirectories, Companion, Relay, Computer, ConnectAi, McpTaskLog, Workers, WorkerDetail, MemoryFolder, OutgoingCall, ModelsParity, Recommendations, Sandbox, SafetyPolicies }

/** Intents MainActivity hands to the root (share-in, self-screen): offered in onCreate/onNewIntent, consumed once each by the root's collector. A channel (not a polled slot) so the root never busy-polls and no intent arriving mid-handling is overwritten. */
object PendingIntents {
    val intents = Channel<Intent>(Channel.UNLIMITED)
}

data class NavEntry(val route: Route, val param: String = "")

private val PLAIN_ROUTES = setOf(
    Route.Settings, Route.Advanced, Route.Models, Route.Providers, Route.AddProvider, Route.VendorDetail, Route.VendorForm, Route.FreeDownload,
    Route.RolePicker, Route.Permissions, Route.PhoneControl, Route.PhoneOps, Route.AppAccess, Route.AppPace,
    Route.SelfCheck, Route.Readiness, Route.Appearance, Route.Language, Route.About, Route.Licenses,
    Route.PhoneSetup, Route.PermissionsSetup, Route.Feature, Route.Tour,
    Route.SavedTasks, Route.Plans, Route.Files, Route.Browser, Route.MiniApps, Route.Calls, Route.Teach,
    Route.Terminal, Route.RunDetail, Route.HowItWent,
    Route.MiniAppRun, Route.FileViewer, Route.CallHistory, Route.ActiveCall, Route.CallSettings, Route.CallPersona,
    Route.CallTemplates, Route.CallAudioCheck, Route.VoiceCall, Route.PermissionExplainer, Route.SettingsShell, Route.DeviceDirectories, Route.Companion, Route.Relay, Route.Computer, Route.McpTaskLog, Route.Workers, Route.WorkerDetail, Route.MemoryFolder, Route.OutgoingCall, Route.ModelsParity, Route.Recommendations, Route.Sandbox, Route.SafetyPolicies,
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

    // IMP-161: live studio state, hoisted so slider moves apply to the root
    // background immediately (persisted via ThemeStore on every change).
    var backgroundKind by remember {
        mutableStateOf(ThemeStore.loadBackgroundKind(context))
    }
    var gradientStartArgb by remember {
        mutableIntStateOf(ThemeStore.loadGradientStartArgb(context))
    }
    var gradientEndArgb by remember {
        mutableIntStateOf(ThemeStore.loadGradientEndArgb(context))
    }
    var gradientAngle by remember {
        mutableFloatStateOf(ThemeStore.loadGradientAngle(context))
    }
    var blurDp by remember { mutableFloatStateOf(ThemeStore.loadBlurDp(context)) }
    var cropZoom by remember { mutableFloatStateOf(ThemeStore.loadCropZoom(context)) }
    var cropX by remember { mutableFloatStateOf(ThemeStore.loadCropX(context)) }
    var cropY by remember { mutableFloatStateOf(ThemeStore.loadCropY(context)) }
    var scrimExtra by remember { mutableFloatStateOf(ThemeStore.loadScrimExtra(context)) }
    var dimExtra by remember { mutableFloatStateOf(ThemeStore.loadDimExtra(context)) }

    fun updateBackgroundKind(kind: BackgroundKind) {
        backgroundKind = kind
        ThemeStore.saveBackgroundKind(context, kind)
    }
    fun updateGradientStart(argb: Int) {
        gradientStartArgb = argb
        ThemeStore.saveGradientStartArgb(context, argb)
    }
    fun updateGradientEnd(argb: Int) {
        gradientEndArgb = argb
        ThemeStore.saveGradientEndArgb(context, argb)
    }
    fun updateGradientAngle(degrees: Float) {
        gradientAngle = Appearance.clampGradientAngle(degrees)
        ThemeStore.saveGradientAngle(context, gradientAngle)
    }
    fun updateBlur(dp: Float) {
        blurDp = Appearance.clampBlurDp(dp)
        ThemeStore.saveBlurDp(context, blurDp)
    }
    fun updateCropZoom(zoom: Float) {
        cropZoom = Appearance.clampCropZoom(zoom)
        ThemeStore.saveCropZoom(context, cropZoom)
    }
    fun updateCropX(position: Float) {
        cropX = Appearance.clampCropPosition(position)
        ThemeStore.saveCropX(context, cropX)
    }
    fun updateCropY(position: Float) {
        cropY = Appearance.clampCropPosition(position)
        ThemeStore.saveCropY(context, cropY)
    }
    fun updateScrimExtra(extra: Float) {
        scrimExtra = extra.coerceIn(0f, 1f)
        ThemeStore.saveScrimExtra(context, scrimExtra)
    }
    fun updateDimExtra(extra: Float) {
        dimExtra = extra.coerceIn(0f, 1f)
        ThemeStore.saveDimExtra(context, dimExtra)
    }

    val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
    val coreMode = when (themeMode) {
        ThemeMode.System -> AppearanceMode.SYSTEM
        ThemeMode.Light -> AppearanceMode.LIGHT
        ThemeMode.Dark -> AppearanceMode.DARK
        ThemeMode.Custom -> AppearanceMode.CUSTOM
        ThemeMode.Gradient -> AppearanceMode.GRADIENT
    }
    // IMP-161: gradient background luminance is the mean of its endpoint
    // luminances; it drives polarity and the readability scrim like an image.
    val gradientLuminance: Float = Appearance.gradientLuminance(
        (gradientStartArgb shr 16) and 0xFF,
        (gradientStartArgb shr 8) and 0xFF,
        gradientStartArgb and 0xFF,
        (gradientEndArgb shr 16) and 0xFF,
        (gradientEndArgb shr 8) and 0xFF,
        gradientEndArgb and 0xFF,
    ) ?: 0f
    val studioLuminance = when (backgroundKind) {
        BackgroundKind.GRADIENT -> gradientLuminance
        BackgroundKind.IMAGE -> bgLuminance
    }
    val effectiveDark = Appearance.resolveEffectiveDark(coreMode, systemDark, studioLuminance)
    val hasCustomBg = themeMode == ThemeMode.Custom &&
        backgroundKind == BackgroundKind.IMAGE && bgBitmap != null && bgLuminance != null
    val hasGradientBg = themeMode == ThemeMode.Gradient &&
        backgroundKind == BackgroundKind.GRADIENT
    // IMP-161: the studio dim/scrim sliders bump the automatic scrim; the
    // contrast guard in AppearancePage offers a stronger scrim when the
    // combined alpha still fails WCAG for the ink in use.
    val studioScrimExtra = Appearance.combinedScrimAlpha(dimExtra, scrimExtra)
    val scrimColor = (if (effectiveDark) Color.Black else Color.White)
        .copy(
            alpha = Appearance.combinedScrimAlpha(
                Appearance.scrimAlpha(coreMode, systemDark, studioLuminance),
                studioScrimExtra,
            ),
        )
    // IMP-161 glass backdrop: real backdrop blur behind the floating chat
    // header/composer glass. The pure rule gates it — API 31+ RenderEffect
    // only, and only over a custom studio background (image or gradient);
    // otherwise glassBlur resolves to 0 and every glass surface keeps its
    // plain translucent colour (graceful fallback, pre-31 included).
    val glassBlurDp = Appearance.glassBlurDp(
        backgroundBlurDp = blurDp,
        apiSupportsBlur = android.os.Build.VERSION.SDK_INT >= 31,
        hasCustomBackground = hasCustomBg || hasGradientBg,
    )
    val glassHazeState = if (glassBlurDp > 0f) {
        dev.chrisbanes.haze.rememberHazeState()
    } else {
        null
    }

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
    // Hydrate from ProviderStore + SettingsPrefs: the list holds only what was
    // really saved, so an untouched install shows the empty state.
    remember(context) {
        settings.bind(context)
        val stored = ProviderStore.load(context)
        settings.providers.clear()
        settings.providers += stored.map { ProviderInfo(it.name, it.models, baseUrl = it.baseUrl, apiKey = it.apiKey, kind = it.kind) }
        ProviderStore.loadMainModel(context)?.let { settings.mainModel = it }
        // Hydrate the rest of Settings from real persisted prefs and device state.
        val p = SettingsPrefs.load(context)
        settings.webSearch = p.webSearch
        settings.readNotifications = p.readNotifications
        settings.connectComputer = p.connectComputer
        settings.floatingCapsule = if (SettingsPrefs.getFloatingCapsule(context)) "On" else "Off"
        settings.language = p.language
        settings.personaName = p.personaName
        settings.visionChoice = p.visionChoice
        settings.imageModel = p.imageModel
        settings.videoModel = p.videoModel
        settings.operatingPace = p.operatingPace
        // Phone control readiness uses the single setup definition
        // (phoneReadyNow: accessibility on + wireless on-or-absent on this
        // phone) so onboarding, the Settings pill, and PhoneControlSection
        // agree. Notification access is a separate row, not a readiness gate.
        settings.phoneReady = phoneReadyNow(context)
        Unit
    }
    // One shared sandbox port (also mounted by TerminalRoot and forwarded to
    // ChatLoopRunner via ChatState): terminal state and task runs share it.
    val sandboxPort = remember(context) { SandboxPortImpl(context.applicationContext) }
    val chat = remember { ChatState(scope, context.applicationContext, sandbox = sandboxPort) }
    // P203 host mount: one RemoteHostHolder over the live ChatState. It
    // stops with the composition; auto-start is gated by IMP-067 on the
    // canonical Computer Access pref (SettingsPrefs.connectComputer,
    // legacy ComputerPrefs read as fallback) so the hub toggle genuinely
    // gates listening — no token yet still refuses honestly at start().
    val remoteHost = remember(context, chat) {
        com.example.shiina.remoteapp.RemoteHostHolder(context.applicationContext, chat)
    }
    LaunchedEffect(remoteHost) {
        val computerOn = SettingsPrefs.getConnectComputer(context) ||
            com.example.shiina.mcpbridge.ComputerPrefs.accessEnabled(context)
        if (computerOn) withContext(Dispatchers.IO) { remoteHost.start() }
    }
    // P203: the relay client is holder-owned (app lifetime); start it from
    // the saved relay config so forwarding survives leaving the Relay page.
    LaunchedEffect(remoteHost) {
        withContext(Dispatchers.IO) {
            val cfg = com.example.shiina.mcpbridge.RelayStore.load(context)
            remoteHost.syncRelay(
                cfg.pairToken?.takeIf { it.isNotBlank() }
                    ?.let { com.example.shiina.core.remote.RelayPairing(cfg.gatewayUrl, it) },
            )
        }
    }
    DisposableEffect(remoteHost) { onDispose { remoteHost.stop() } }
    var onboardingDone by rememberSaveable {
        mutableStateOf(
            context.getSharedPreferences("shiina_onboarding", Context.MODE_PRIVATE)
                .getBoolean("done", false)
        )
    }
    // IMP-004: persist only when the flag actually changes. The old
    // SideEffect rewrote the same boolean on every recomposition.
    var lastPersistedOnboardingDone by remember { mutableStateOf(onboardingDone) }
    SideEffect {
        if (onboardingDone != lastPersistedOnboardingDone) {
            lastPersistedOnboardingDone = onboardingDone
            context.getSharedPreferences("shiina_onboarding", Context.MODE_PRIVATE)
                .edit().putBoolean("done", onboardingDone).apply()
        }
    }

    val stack = remember { mutableStateListOf(if (onboardingDone) NavEntry(Route.Chat) else NavEntry(Route.Welcome)) }
    // IMP-043: nav direction from the stack-depth change (push vs pop), read
    // by the AnimatedContent below. Derived synchronously from the current
    // size vs the size at the last committed composition: a shrinking stack
    // is a pop (slides left-to-right), anything else is a push. The previous
    // size catches up in SideEffect after the transition-starting
    // composition, so rapid successive pops each compare correctly.
    var navPrevDepth by remember { mutableIntStateOf(stack.size) }
    val navForward = stack.size >= navPrevDepth
    SideEffect { navPrevDepth = stack.size }
    // Per-destination saveable state (scroll positions included): AnimatedContent
    // disposes the covered page, so keying a holder by route+param (below) is
    // what lets Back return a page to where it was scrolled instead of the top.
    // The key must be Bundle-storable (a String here): NavEntry itself is not,
    // and SaveableStateProvider rejects it at composition with an
    // IllegalArgumentException, crashing the app on launch.
    val saveableStateHolder = rememberSaveableStateHolder()
    var drawerOpen by remember { mutableStateOf(false) }
    var reopenDrawerOnBack by remember { mutableStateOf(false) }
    // Checklist #12: the one-sheet conversation export lives at the host level
    // (ChatScreen.kt is main-agent-owned). The chat More-menu callback sets
    // this instead of routing to Backup; the sheet reads chat.exportMessages().
    var exportSheetOpen by remember { mutableStateOf(false) }
    // Leaving the app asks first: back at the root opens QuitPrompt instead of
    // finishing the activity, so a running task is never ended by a stray tap.
    var quitPrompt by remember { mutableStateOf(false) }
    var createProjectOpen by remember { mutableStateOf(false) }

    // Drawer rows come from the persisted store only: pinned first, then most
    // recently changed, each dated from its own updatedAt. Nothing is invented —
    // a fresh install has no conversations and the drawer lists none. Project
    // membership lives in ProjectStore (the conversation record has no
    // project field); run state comes from ChatState for the open chat only.
    val conversations = remember(context) { ConversationStore.of(context) }
    val projectStore = remember(context) { ProjectStore.of(context) }
    // P86: retired personal-assistant history import — exactly once per
    // store (keyed LaunchedEffect), off the main thread, failures
    // swallowed. The importer leaves an unreadable legacy file untouched
    // and importConversation never overwrites an existing id, so a
    // second call (or a missing legacy dir) is simply inert.
    LaunchedEffect(conversations) {
        withContext(Dispatchers.IO) {
            runCatching {
                PersonalHistoryImport.run(context.filesDir, conversations, "Personal assistant")
            }
        }
    }
    var sessionsTick by remember { mutableIntStateOf(0) }
    DisposableEffect(conversations, projectStore) {
        val onStoreChange: () -> Unit = { sessionsTick++ }
        conversations.observe(onStoreChange)
        projectStore.observe(onStoreChange)
        onDispose {
            conversations.unobserve(onStoreChange)
            projectStore.unobserve(onStoreChange)
        }
    }
    // Keeps the relative times honest ("Today 12:33" → "Yesterday") only while the drawer is open.
    LaunchedEffect(drawerOpen) {
        if (!drawerOpen) return@LaunchedEffect
        while (true) {
            delay(30_000)
            sessionsTick++
        }
    }
    // M33 — prewarm the one device-identity read: the first feedback/diagnostics/self-check/
    // update-ABI consumer must not pay the Build + getprop reads later (off the main thread).
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            runCatching {
                DeviceProfiles.identity
                DeviceProfiles.family
                DeviceProfiles.current
            }
        }
    }
    val currentSessionId = chat.conversationId.orEmpty()

    // IMP-179: manual-return suppression flag for the in-call page.
    // Declared before push/pop (which read/write it); set when the user
    // leaves ActiveCall during a live call, cleared on manual re-open
    // and when the call ends.
    var callAutoNavSuppressedForId by remember { mutableStateOf<String?>(null) }

    fun push(route: Route, param: String = "") {
        val entry = NavEntry(route, param)
        // IMP-179: a manual open of the in-call page clears any earlier
        // auto-nav suppression for the live call, so the user can return.
        if (route == Route.ActiveCall) callAutoNavSuppressedForId = null
        if (stack.lastOrNull() != entry) stack += entry
    }
    fun pop() {
        // IMP-179: manually leaving the in-call page during a live call
        // suppresses auto-navigation back to it for this call only.
        val leaving = stack.lastOrNull()
        if (leaving?.route == Route.ActiveCall) {
            val liveId = CallStateHolder.current.value?.telecomId
            if (liveId != null) callAutoNavSuppressedForId = liveId
        }
        if (stack.size > 1) {
            stack.removeAt(stack.lastIndex)
            if (stack.last().route == Route.Chat && reopenDrawerOnBack) {
                drawerOpen = true; reopenDrawerOnBack = false
            }
        }
    }
    // P225/A5: route a SettingsDestination hostTarget ("Route.X" or
    // "Route.Feature:<key>") into the same nav stack the settings rows use.
    // The legacy "Route.Placeholder:<title>" form is dead (zero producers).
    fun openHostTarget(target: String, param: String? = null) {
        when {
            target.startsWith("Route.Feature:") -> {
                // IMP-075: carry an in-page focus key into the Feature param
                // (`<key>#focus:<focus>`) so FeaturePage's focusKey lands.
                // Channel suffixes already in the target (`#telegram`,
                // `#focus:diagnostics`) are kept; a param that IS a known
                // focus key (shell search / deep link pass the entry id)
                // becomes the focus suffix. Page names (no focus entry)
                // never match SettingsFocusKey.ALL and pass through untouched.
                val base = target.removePrefix("Route.Feature:")
                val focusParam = param?.takeIf {
                    it.isNotBlank() && !it.startsWith("#") &&
                        com.example.shiina.settings2.SettingsFocusKey.ALL.contains(it)
                }
                push(Route.Feature, if (focusParam != null && !base.contains("#focus:")) "$base#focus:$focusParam" else base)
            }
            target.startsWith("Route.") -> {
                // P225: direct routes carry the caller's param (settings
                // shell passes the page name / search-focus entry id);
                // Feature routes keep the key as their param, so focus is
                // not carried there yet.
                runCatching { Route.valueOf(target.removePrefix("Route.")) }.getOrNull()
                    ?.let { push(it, param.orEmpty()) }
            }
        }
    }
    fun openFileViewer(path: String) {
        // Workspace-relative paths resolve under filesDir/workspace (the same
        // contract as the self-file port); absolute paths are used as-is.
        val file = java.io.File(path).let { f ->
            if (f.isAbsolute) f else java.io.File(context.filesDir, "workspace/$path")
        }
        if (file.isFile) push(Route.FileViewer, file.absolutePath)
    }
    fun resetChat() { stack.clear(); stack += NavEntry(Route.Chat) }
    fun popToChat() {
        val idx = stack.indexOfLast { it.route == Route.Chat }
        if (idx >= 0) { while (stack.size > idx + 1) stack.removeAt(stack.lastIndex) }
        else resetChat()
    }
    // IMP-179: auto-open the full-screen in-call UI while a Telecom call
    // is live. The holder is the single source: `non-null current` means
    // ShiinaInCallService has a live call. Declared here (after `push`)
    // because it calls it; `callAutoNavSuppressedForId` is hoisted above
    // `push`/`pop` which also touch it. Auto-navigation fires once per
    // call (tracked by telecomId); if the user leaves the ActiveCall page
    // manually during the same call, suppression keeps us from yanking
    // them back — a later manual open (Settings, capsule) clears it.
    // When the call ends the flag resets so the next call reopens.
    val liveCallForNav by CallStateHolder.current.collectAsState()
    LaunchedEffect(liveCallForNav?.telecomId) {
        val live = liveCallForNav ?: run {
            callAutoNavSuppressedForId = null
            return@LaunchedEffect
        }
        if (live.isEnded) return@LaunchedEffect
        if (callAutoNavSuppressedForId == live.telecomId) return@LaunchedEffect
        if (stack.lastOrNull()?.route != Route.ActiveCall) {
            push(Route.ActiveCall)
        }
    }
    fun newChat() {
        // The store creates the row and the page opens it empty; this is the only
        // action that starts a conversation with no turns.
        chat.newChat()
    }
    fun pushFromDrawer(route: Route, param: String) {
        // Guard: a blank session id would open a bogus scope; never push it.
        if (route == Route.MemoryFolder && param.removePrefix("session:").isBlank()) return
        drawerOpen = false
        reopenDrawerOnBack = true
        push(route, param)
    }
    // if onboarding finished externally ensure stack sane
    androidx.compose.runtime.LaunchedEffect(onboardingDone) {
        if (onboardingDone && stack.none { it.route == Route.Chat }) { stack.clear(); stack += NavEntry(Route.Chat) }
        if (!onboardingDone && stack.size == 1 && stack.first().route == Route.Chat) { /* returning user in same process: keep chat */ }
    }

    // Arriving intents (MainActivity holder): share-in files land in the
    // draft; self-screen extras (PhoneToolsHost) open their page. Each is
    // consumed once — cleared before any work so a recomposition or a
    // resume can never attach the same share twice.
    //
    // Host integration: the self-screen registry (PhoneToolsHost contract)
    // is registered here, once, pointing at this nav stack. A handler
    // returning true means the page really opened in the foreground, so
    // AndroidSelfPort.openScreen reports opened+foreground instead of the
    // detached-intent fallback. Handlers are removed on dispose.
    DisposableEffect(Unit) {
        val wires = listOf("chat", "settings", "memory", "plans", "browser", "models", "usage", "about")
        for (wire in wires) {
            SelfScreenRegistry.register(wire) { _, _ ->
                when (wire) {
                    "chat" -> { popToChat(); true }
                    "settings" -> { push(Route.Settings); true }
                    "memory" -> { push(Route.Feature, Feature.MEMORY); true }
                    "plans" -> { push(Route.Plans); true }
                    "browser" -> { push(Route.Browser); true }
                    "models" -> { push(Route.Models); true }
                    "usage" -> { push(Route.Feature, Feature.TOKEN); true }
                    "about" -> { push(Route.About); true }
                    else -> false
                }
            }
        }
        onDispose { for (wire in wires) SelfScreenRegistry.unregister(wire) }
    }

    // Host integration (P171–P180 capsule): register the capsule actions
    // once. Slots: NEW_CHAT / VOICE_CALL / TEACH / OPEN_SHIINA navigate;
    // SAVED_TASK:<id> fills that task's instructions into the chat draft
    // (the host picker that assigns ids does not exist yet, so stored ids
    // are honoured but never invented). Chat send goes through the real
    // send path; stop stops the live runs. The master switch starts/stops
    // CapsuleService (overlay gate is re-checked by the service itself).
    DisposableEffect(Unit) {
        CapsuleStateHolder.registerActions(
            CapsuleActions(
                onSlotAction = { slotId ->
                    when {
                        slotId == CapsuleShortcutsPrefs.SLOT_NEW_CHAT -> { newChat(); popToChat() }
                        slotId == CapsuleShortcutsPrefs.SLOT_VOICE_CALL -> push(Route.VoiceCall)
                        // IMP-168 dock Voice note tile: same destination
                        // as Voice call; the dock distinguishes the
                        // one-tap note intent in its label/icon only.
                        slotId == CapsuleShortcutsPrefs.SLOT_VOICE_NOTE -> push(Route.VoiceCall)
                        slotId == CapsuleShortcutsPrefs.SLOT_TEACH -> push(Route.Teach)
                        slotId == CapsuleShortcutsPrefs.SLOT_OPEN_SHIINA -> popToChat()
                        // IMP-168 quick-action dock tiles: Ask Screen stages a
                        // full-screen capture through the capsule host seam
                        // (CapsuleService hides its window, host screenshots);
                        // Clipboard Ask carries the clipboard text into chat.
                        slotId == CapsuleShortcutsPrefs.SLOT_ASK_SCREEN ->
                            CapsuleStateHolder.requestAskAboutScreen()
                        slotId == CapsuleShortcutsPrefs.SLOT_CLIPBOARD_ASK -> {
                            val clip = (context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                                as? android.content.ClipboardManager)
                                ?.primaryClip?.takeIf { it.itemCount > 0 }
                                ?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                            if (clip.isNotBlank()) {
                                chat.fillDraft(clip.take(4000))
                                popToChat()
                            } else {
                                CapsuleStateHolder.publishNote("Clipboard is empty — nothing to ask.")
                            }
                        }
                        slotId.startsWith(CapsuleShortcutsPrefs.SAVED_TASK_PREFIX) -> {
                            val id = slotId.removePrefix(CapsuleShortcutsPrefs.SAVED_TASK_PREFIX).trim()
                            val task = runCatching {
                                com.example.shiina.tasks.SavedTaskStore.load(context).firstOrNull { it.id == id }
                            }.getOrNull()
                            if (task != null) {
                                chat.requestFillDraft(task.instructions)
                                popToChat()
                            } else {
                                CapsuleStateHolder.publishNote("Saved task not found — nothing opened.")
                            }
                        }
                        else -> CapsuleStateHolder.publishNote("Unknown capsule shortcut — nothing opened.")
                    }
                },
                onSend = { text ->
                    chat.fillDraft(text)
                    chat.send()
                    popToChat()
                },
                onStop = { chat.stop() },
                onOpenFull = { popToChat() },
                onAnswer = { text ->
                    chat.fillDraft(text)
                    chat.send()
                    popToChat()
                },
                onDismissNeedsYou = { CapsuleStateHolder.clearNeedsYou() },
                onOpenHints = {
                    // P191: flagged tap -> one-message hint talk in today's
                    // notices conversation, then open it here.
                    scope.launch {
                        val runtime = com.example.shiina.notifications.ProactiveRuntime.current()
                        val talkId = runtime?.openHintTalk()
                        if (talkId != null) {
                            chat.openConversation(talkId)
                            popToChat()
                        } else {
                            CapsuleStateHolder.publishNote("Nothing flagged to open right now.")
                        }
                    }
                },
                onOpenApp = { popToChat() },
                onSetEnabled = { enabled ->
                    // IMP-131: a rejected background start (or a throwing
                    // stop) must propagate so fireSetEnabled reports the
                    // rejection and the tile rolls its wish back instead
                    // of claiming STATE_ACTIVE for a service that never
                    // started. The honest note is still published here.
                    runCatching {
                        if (enabled) {
                            context.startService(Intent(context, CapsuleService::class.java))
                        } else {
                            context.stopService(Intent(context, CapsuleService::class.java))
                            CapsuleStateHolder.publishVisualState(CapsuleVisualState.Closed)
                        }
                    }.onFailure { failure ->
                        CapsuleStateHolder.publishNote("Capsule service could not be ${if (enabled) "started" else "stopped"}: ${failure.message ?: failure.javaClass.simpleName}")
                        throw failure
                    }
                },
                // P177/P178: real screenshot seam (a11y main shot, API 30+;
                // the service hides its own window around this call).
                onCaptureScreen = {
                    when (val shot = com.example.shiina.a11y.ScreenAccessibility.instance.value?.takeMainScreenshot()) {
                        is com.example.shiina.a11y.ScreenAccessibility.MainShot.Ok ->
                            com.example.shiina.capsule.CapsuleCaptureShot.Ok(shot.bitmap)
                        com.example.shiina.a11y.ScreenAccessibility.MainShot.Secure ->
                            com.example.shiina.capsule.CapsuleCaptureShot.Secure
                        is com.example.shiina.a11y.ScreenAccessibility.MainShot.Failed ->
                            com.example.shiina.capsule.CapsuleCaptureShot.Failed(shot.code)
                        null -> com.example.shiina.capsule.CapsuleCaptureShot.Failed(-1)
                    }
                },
                // P14: staging-time registration reads the active conversation.
                activeConversationId = { chat.conversationId },
                // P177/P178: send the held capture with the capsule text.
                // P14: a registered user screen composes by id (the loop's
                // UserScreenTurns/view_user_screen resolve it); unregistered
                // stagings keep the generic file-attach path.
                onSendImage = { text, image ->
                    val screenId = image.screenId
                    val path = image.filePath
                    if (screenId != null) {
                        chat.fillDraft(
                            com.example.shiina.core.screen.user.UserScreenMessage.compose(screenId, text),
                        )
                        chat.send()
                        popToChat()
                    } else if (path != null && chat.attachImageFile(path)) {
                        if (text.isNotBlank()) chat.fillDraft(text)
                        chat.send()
                        popToChat()
                    } else {
                        CapsuleStateHolder.publishNote("Could not attach the captured image — nothing sent.")
                    }
                },
            ),
        )
        onDispose { CapsuleStateHolder.registerActions(null) }
    }

    // Host integration (P191/P199): install the ChatState-backed channel
    // task route once (channel threads map to their own conversations);
    // mirror chat working state into the application busy gate that
    // proactive triage + restore-wish read.
    val channelRoute = remember(context, chat) {
        com.example.shiina.channels.ChatChannelTaskRoute(context, chat, scope)
    }
    DisposableEffect(channelRoute) {
        runCatching {
            com.example.shiina.channels.ShiinaChannels.installTaskRoute(context, channelRoute)
        }
        onDispose { }
    }
    LaunchedEffect(chat.working) {
        (context.applicationContext as? ShiinaApplication)?.setTaskBusy(chat.working)
    }

    // P199: channel completion observer — when the chat goes idle, deliver
    // each pending channel turn's settled reply back to its originating
    // thread (ChatChannelTaskRoute.deliverSettledIfPending): plain desk
    // chats and guest turns (no task card), task results, and terminal
    // Failed/Cancelled cards alike, exactly once per bubble/card. Keyed on
    // working/conversation/items-size: the working true->false edge is what
    // marks a streamed bubble settled, and opening the channel conversation
    // again re-triggers for a reply that settled while it was not open.
    LaunchedEffect(chat.working, chat.conversationId, chat.items.size) {
        if (chat.working) return@LaunchedEffect
        val cid = chat.conversationId ?: return@LaunchedEffect
        if (!channelRoute.hasPendingResult(cid)) return@LaunchedEffect
        channelRoute.deliverSettledIfPending(cid)
    }

    // Host integration (P171): the capsule service is a plain started
    // service the system may kill while backgrounded; when Shiina returns
    // to the foreground with the master switch on, restart it (the service
    // re-checks the overlay grant on every start).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                // P24/P31: claim persisted follow-ups now the app is
                // foreground (a background startService would be rejected
                // on API 31+; TaskService.drainFollowUps reports failure
                // honestly instead of queueing anything itself).
                runCatching {
                    com.example.shiina.task.TaskService.drainFollowUps(context.applicationContext)
                }
                // Worker next-jobs queue here too (they are worker-owned, so
                // the service drain above never claims them).
                runCatching { chat.promoteQueuedWorkerJobs() }
                if (CapsuleShortcutsPrefs.isCapsuleEnabled(context)) {
                    runCatching {
                        context.startService(Intent(context, CapsuleService::class.java))
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Host integration (P235 assistant): register the panel callbacks.
    // screenTextProvider stays null — Android gives assistant sessions no
    // screen capture, and the panel says so honestly. onSendToChat goes
    // through the real chat send path and returns the honest line that no
    // synchronous reply exists (the reply lands in the chat itself).
    DisposableEffect(Unit) {
        AssistPanelHolder.register(
            screenTextProvider = null,
            onSendToChat = { text ->
                chat.fillDraft(text)
                chat.send()
                "Sent to chat — Shiina's reply appears in the chat."
            },
            onBack = { AssistPanelHolder.onSessionHidden() },
        )
        onDispose { AssistPanelHolder.onBack = null; AssistPanelHolder.onSendToChat = null; AssistPanelHolder.screenTextProvider = null }
    }

    LaunchedEffect(Unit) {
        for (intent in PendingIntents.intents) {
            // IMP-084: task-notification taps deep-link into their conversation.
            val deepLinked = intent.getStringExtra(com.example.shiina.task.TaskService.EXTRA_CONVERSATION)
                ?.takeIf { it.isNotBlank() }?.let { conversationId ->
                    chat.openConversation(conversationId)
                    popToChat()
                    // IMP-084 deep link: highlight the tapped run's card in
                    // the chat (ChatScreen emphasis-scroll), or arm the
                    // takeover shell when the run waits on the user.
                    val runId = intent.getStringExtra(com.example.shiina.task.TaskService.EXTRA_RUN_ID)
                        ?.takeIf { it.isNotBlank() }
                    if (runId != null) chat.taskIdForRunId(runId)?.let { chat.chatHighlightedTaskId = it }
                    if (intent.getBooleanExtra(com.example.shiina.task.TaskService.EXTRA_OPEN_TAKEOVER, false)) {
                        chat.takeoverRequested = true
                    }
                    true
                } ?: false
            if (deepLinked) continue
            val action = intent.action
            // Luna bridge: adb prompt intent / shiina://prompt deep link goes
            // straight into chat (auto-sent unless send=false). The run lands
            // in files/runs/<id>/events.jsonl for Luna to poll back.
            val lunaPrompt = LunaBridge.promptOf(intent)
            if (lunaPrompt != null) {
                // External agent direct trigger: a whole prompt that is a
                // registered UI command navigates immediately and never
                // becomes a chat turn (or an agent run).
                val chats = withContext(Dispatchers.IO) { chat.conversationRefs() }
                val command = UiCommands.resolve(lunaPrompt.text, chats)
                if (command != null) {
                    when (command) {
                        is UiCommands.Target.RouteTarget ->
                            if (command.route == Route.Chat) popToChat()
                            else push(command.route, command.param)
                        is UiCommands.Target.FileTarget -> openFileViewer(command.path)
                        is UiCommands.Target.ChatTarget -> {
                            val id = command.conversationId
                            if (id != null) {
                                popToChat()
                                chat.openConversation(id)
                            }
                            // No matching chat: do nothing (never a chat turn).
                        }
                        is UiCommands.Target.ActionTarget -> when (command) {
                            UiCommands.Target.ActionTarget.NewChat -> { popToChat(); drawerOpen = false; newChat() }
                            UiCommands.Target.ActionTarget.SendDraft -> { popToChat(); drawerOpen = false; chat.send() }
                            UiCommands.Target.ActionTarget.StopWork -> { popToChat(); chat.stop() }
                            UiCommands.Target.ActionTarget.OpenDrawer -> { popToChat(); drawerOpen = true }
                            UiCommands.Target.ActionTarget.CloseDrawer -> drawerOpen = false
                            UiCommands.Target.ActionTarget.ToggleDrawer -> { popToChat(); drawerOpen = !drawerOpen }
                            is UiCommands.Target.ActionTarget.FillDraft -> { popToChat(); drawerOpen = false; chat.fillDraft(command.text) }
                            is UiCommands.Target.ActionTarget.SendIn -> {
                                val targetId = command.conversationId
                                if (targetId != null) {
                                    if (targetId == chat.conversationId) {
                                        popToChat(); drawerOpen = false; chat.fillDraft(command.text); chat.send()
                                    } else {
                                        chat.sendInBackground(command.text, targetId)
                                    }
                                }
                            }
                            UiCommands.Target.ActionTarget.StatusQuery -> {
                                popToChat()
                                val status = chat.automationStatus()
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        val f = java.io.File(context.filesDir, "automation-status.txt")
                                        f.parentFile?.mkdirs()
                                        f.writeText(status)
                                    }
                                }
                            }
                        }
                    }
                    continue
                }
                chat.fillDraft(lunaPrompt.text)
                if (lunaPrompt.send) chat.send()
                popToChat()
                continue
            }
            if (action == Intent.ACTION_SEND || action == Intent.ACTION_SEND_MULTIPLE) {
                // IMP-085: copyShared already runs on IO (its own withContext).
                // Everything below that touches Compose snapshot state
                // (chat.attachments, the composer note) must run on Main:
                // LaunchedEffect here is Main-confined, so only the
                // resolver/file reads hop to IO and the validated picks are
                // attached back on Main.
                val result = ShareInHandler.copyShared(context, intent)
                if (result is ShareInResult.Ok) {
                    // P150: a single shared skill file opens the Skills import preview instead of a chat draft.
                    val skillRequest = withContext(Dispatchers.IO) {
                        val f = result.files.singleOrNull() ?: return@withContext null
                        val bytes = runCatching { f.readBytes() }.getOrNull() ?: return@withContext null
                        if (com.example.shiina.skills.SkillImportFlow.looksLikeSkill(f.name, bytes)) {
                            com.example.shiina.skills.SkillImportRequest(fileName = f.name, bytes = bytes)
                        } else null
                    }
                    if (skillRequest != null) {
                        com.example.shiina.memory.MemoryRuntime.of(context).requestOpen(
                            com.example.shiina.memory.MemoryOpen(import = skillRequest))
                        push(Route.Feature, Feature.SKILLS)
                        continue
                    }
                    // Validate + read on IO (200 MiB per file, like the
                    // picker path in ChatScreen.attachPicked); attach on Main.
                    val roomAtStart = com.example.shiina.core.chat.AttachmentNames.remaining(chat.attachments.size)
                    val validated = withContext(Dispatchers.IO) {
                        val out = mutableListOf<Picked.Ok>()
                        var failure: String? = null
                        var room = roomAtStart
                        for (file in result.files) {
                            if (room <= 0) break
                            val uri = runCatching {
                                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                            }.getOrNull() ?: continue
                            when (val read = AttachmentPicker.read(context, uri)) {
                                is Picked.Ok -> {
                                    val size = read.picked.sizeBytes ?: file.length()
                                    if (size > 200L * 1024 * 1024) {
                                        failure = "${read.picked.name} is ${size shr 20} MiB; at most 200 MiB can be attached."
                                    } else {
                                        out += read; room--
                                    }
                                }
                                is Picked.Failed -> failure = read.message
                            }
                        }
                        out to failure
                    }
                    // Main: snapshot-state mutation + overflow note (never silent).
                    var added = 0
                    validated.first.forEach { ok ->
                        AttachmentPicker.attach(chat, ok.picked); added++
                    }
                    val roomSkipped = result.files.size - validated.first.size
                    val notes = listOfNotNull(
                        validated.second,
                        com.example.shiina.core.chat.AttachmentNames.overflowNote(
                            added = added,
                            skipped = result.skipped + roomSkipped.coerceAtLeast(0),
                        ),
                    )
                    if (notes.isNotEmpty()) chat.requestComposerNote(notes.joinToString(" "))
                    ShareInHandler.sharedText(intent)?.let { chat.requestFillDraft(it) }
                    popToChat()
                } else if (result is ShareInResult.Refused) {
                    // IMP-085: an oversize/unreadable share used to vanish
                    // silently; park the reason as a composer note instead.
                    chat.requestComposerNote(result.reason)
                    popToChat()
                } else if (result is ShareInResult.NotAShare) {
                    // Text-only share (no stream): fill the draft instead of dropping it.
                    ShareInHandler.sharedText(intent)?.let { chat.requestFillDraft(it); popToChat() }
                }
                continue
            }
            // P225 deep link: shiina://settings/<page> resolves against the
            // destination index; mounted targets route directly, unmounted
            // land on the settings shell filtered to that page (its exact
            // blocker is shown there, never a fake navigation).
            // P225: ?focus= deep links resolve over the extended search
            // index first, so a focus entry lands on its page with the
            // focus id as the nav param; plain page links keep the
            // page-index path below.
            val searchEntry = com.example.shiina.settings2.parseSettingsSearchDeepLink(intent.dataString)
            val searchPage = searchEntry?.destination as?
                com.example.shiina.settings2.SettingsSearchDestination.Page
            if (searchEntry != null && searchPage != null) {
                val indexEntry = com.example.shiina.settings2.SETTINGS_DESTINATION_INDEX
                    .firstOrNull { it.page == searchPage.page }
                if (indexEntry != null && indexEntry.mounted) {
                    openHostTarget(indexEntry.hostTarget, searchPage.item ?: searchEntry.id)
                    continue
                }
            }
            val deepDest = com.example.shiina.settings2.parseSettingsDeepLink(intent.dataString)
            if (deepDest != null) {
                if (deepDest.mounted) openHostTarget(deepDest.hostTarget)
                else push(Route.SettingsShell, deepDest.page.name)
                continue
            }
            val selfFile = intent.getStringExtra(AndroidSelfPort.EXTRA_SELF_FILE)?.takeIf { it.isNotBlank() }
            if (selfFile != null) {
                // PhoneToolsHost.openFile fallback contract: open the real
                // file viewer for the requested path (sandbox-workspace
                // relative paths resolve under filesDir/workspace).
                openFileViewer(selfFile)
                continue
            }
            when (intent.getStringExtra(AndroidSelfPort.EXTRA_SELF_SCREEN)) {
                "chat" -> popToChat()
                "settings" -> push(Route.Settings)
                "memory" -> push(Route.Feature, Feature.MEMORY)
                "plans" -> push(Route.Plans)
                "browser" -> push(Route.Browser)
                "models" -> push(Route.Models)
                "usage" -> push(Route.Feature, Feature.TOKEN)
                "about" -> push(Route.About)
                "update" -> push(Route.Feature, Feature.UPDATE)
                "phone_control" -> push(Route.PhoneControl)
                "shizuku_setup" -> push(Route.Feature, Feature.SHIZUKU)
                "phone_setup" -> push(Route.PhoneSetup, "settings")
                else -> Unit // not a self-screen intent: ignore
            }
        }
    }

    val current = stack.last()
    // Registered before the drawer and pop handlers so those still win first;
    // only a root back press (nothing left to leave) reaches this one.
    BackHandler(enabled = stack.size == 1) { quitPrompt = true }
    BackHandler(enabled = drawerOpen) { drawerOpen = false }
    BackHandler(enabled = stack.size > 1 && current.route != Route.Welcome) { pop() }

    ShiinaTheme(
        darkTheme = effectiveDark,
        accent = accent,
        plainList = current.route in PLAIN_ROUTES,
        chat = current.route == Route.Chat,
        hasCustomBg = hasCustomBg,
        hasGradientBg = hasGradientBg,
        glassBlurDp = glassBlurDp,
        customScrim = scrimColor,
    ) {
        val c = LocalShiinaColors.current
        // The window is fitted (no edge-to-edge), so colour the system bars
        // with the app background instead of the theme default dark scrub.
        // IMP-043: with a custom image/gradient the page bg is transparent,
        // which rendered as solid black bars; use the opaque base-theme
        // polarity bg instead (same accent resolution as ShiinaTheme).
        val barBg = if (hasCustomBg || hasGradientBg) {
            (if (effectiveDark) darkColors(accent.dark) else lightColors(accent.light)).bg
        } else c.bg
        SideEffect {
            (context as? Activity)?.window?.let { w ->
                w.statusBarColor = barBg.toArgb()
                w.navigationBarColor = barBg.toArgb()
            }
        }
        // IMP-161: when a live glass blur is resolved, everything inside
        // this root box is captured as the Haze backdrop source the glass
        // header blurs; with no live blur the wrapper is a plain Box.
        GlassBackdropSource(hazeState = glassHazeState, modifier = Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().background(
                if (hasCustomBg || hasGradientBg) Color.Transparent else c.bg,
            ),
        ) {
            when {
                hasGradientBg -> GradientBackground(
                    startArgb = gradientStartArgb,
                    endArgb = gradientEndArgb,
                    angleDegrees = gradientAngle,
                    scrim = scrimColor,
                )
                hasCustomBg -> AppBackground(
                    bitmap = bgBitmap, scrim = scrimColor,
                    blurDp = blurDp,
                    cropZoom = cropZoom,
                    cropX = cropX,
                    cropY = cropY,
                )
                else -> Unit
            }
            if (quitPrompt) {
                QuitPrompt(
                    stopsWork = chat.working || chat.workingConversationIds.isNotEmpty(),
                    onDismiss = { quitPrompt = false },
                    onMoveToBackground = {
                        quitPrompt = false
                        context.hostActivity()?.moveTaskToBack(true)
                    },
                    onClose = {
                        quitPrompt = false
                        // Totally close: end every conversation's work and stop
                        // the foreground task service, so no runner and no
                        // notification outlive the screen.
                        chat.stopEverything()
                        com.example.shiina.task.TaskService.stop(context)
                        // A running update download is foreground work too: totally
                        // close means it stops as well ("move to background" above
                        // is the choice that lets downloads keep going).
                        context.stopService(
                            Intent(context, com.example.shiina.update.UpdateDownloadService::class.java),
                        )
                        context.hostActivity()?.finishAffinity()
                    },
                )
            }
            // Auto update check: silent mirror check on open/resume; a newer
            // release pops the collapsed UpdateAvailableDialog (suppressed
            // while its own page, the drawer, or the quit prompt is showing).
            com.example.shiina.update.UpdateAutoPromptHost(
                enabled = onboardingDone,
                suppress = quitPrompt || drawerOpen ||
                    (current.route == Route.Feature && current.param == Feature.UPDATE),
            )
            // Checklist #12: one-sheet conversation export. Messages come from
            // the persisted turns via ChatState.exportMessages(); secretValues
            // are the configured provider keys (primary + pools) so the
            // always-on redactor strips them literally as well as by shape.
            // Share is the sheet's own action; no host save handler exists.
            // ProviderStore.load decrypts via Keystore, so it runs on IO in a
            // LaunchedEffect rather than in composition; until it lands the
            // shape-based credential patterns still redact (fail-closed only
            // for a key pasted verbatim in the first frame — acceptable).
            if (exportSheetOpen) {
                var exportSecrets by remember { mutableStateOf<List<String>>(emptyList()) }
                LaunchedEffect(context, exportSecrets.isEmpty()) {
                    if (exportSecrets.isNotEmpty()) return@LaunchedEffect
                    exportSecrets = withContext(Dispatchers.IO) {
                        runCatching { ProviderStore.load(context) }
                            .getOrDefault(emptyList())
                            .flatMap { listOf(it.apiKey) + it.apiKeys }
                            .filter { it.isNotBlank() }
                    }
                }
                com.example.shiina.exporting.ExportConversationSheet(
                    messages = chat.exportMessages(),
                    onDismiss = { exportSheetOpen = false },
                    secretValues = exportSecrets,
                    baseName = "conversation",
                )
            }
            // App-wide safe area: MainActivity does not enable edge-to-edge,
            // so the window is fitted between the system bars and no route
            // can draw under them. The insets are consumed here so pages
            // that also apply statusBars/navigationBars padding do not pad
            // twice on top of the fitted window. IME insets are deliberately
            // not consumed: screens that need them (chat, terminal) apply
            // imePadding themselves.
            // IMP-196: reconnect banner sits above every route (hidden while
            // running/never paired). Retry re-attaches without redoing setup.
            Column(Modifier.fillMaxSize()) {
                com.example.shiina.cap.phone.setup.ReconnectBanner()
                Box(Modifier.weight(1f)) {
            AnimatedContent(
                modifier = Modifier.fillMaxSize()
                    .consumeWindowInsets(WindowInsets.systemBars.union(WindowInsets.displayCutout)),
                targetState = current,
                transitionSpec = {
                    // IMP-043: forward (push) enters from the right and the
                    // covered page drifts left; backward (pop) is the mirror
                    // image. Durations unchanged.
                    if (navForward) {
                        (androidx.compose.animation.slideInHorizontally(tween(com.example.shiina.settings.SettingsMotion.millis(220))) { it } + androidx.compose.animation.fadeIn(tween(com.example.shiina.settings.SettingsMotion.millis(140)))) togetherWith
                            (androidx.compose.animation.slideOutHorizontally(tween(com.example.shiina.settings.SettingsMotion.millis(220))) { -it / 4 } + androidx.compose.animation.fadeOut(tween(com.example.shiina.settings.SettingsMotion.millis(200))))
                    } else {
                        (androidx.compose.animation.slideInHorizontally(tween(com.example.shiina.settings.SettingsMotion.millis(220))) { -it } + androidx.compose.animation.fadeIn(tween(com.example.shiina.settings.SettingsMotion.millis(140)))) togetherWith
                            (androidx.compose.animation.slideOutHorizontally(tween(com.example.shiina.settings.SettingsMotion.millis(220))) { it / 4 } + androidx.compose.animation.fadeOut(tween(com.example.shiina.settings.SettingsMotion.millis(200))))
                    }
                },
                label = "nav",
            ) { entry ->
                saveableStateHolder.SaveableStateProvider("${entry.route.name}:${entry.param}") {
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
                        onOpenUsage = { push(Route.Feature, Feature.TOKEN) },
                        onSkipSetup = { onboardingDone = true; resetChat() },
                    )
                    Route.PhoneSetup -> {
                        val fromOnboarding = entry.param == "onboarding"
                        // Wired screen (pairing coordinator, assisted setup,
                        // live polls) — PhoneSetupPage was a stub whose
                        // onPair/onConnect defaulted to null, so pairing
                        // could never run from this route.
                        com.example.shiina.settings.ui.PhoneSetupScreen(
                            // IMP-076: onboarding Step 3 terminal button reads "Next" (advance to Step 4).
                            onboarding = fromOnboarding,
                            onClose = {
                                if (fromOnboarding) push(Route.PermissionsSetup, "onboarding") else pop()
                            },
                            onOpenSettingsPage = { intent ->
                                runCatching { context.startActivity(intent) }
                            },
                        )
                    }
                    Route.PermissionsSetup -> {
                        val fromOnboarding = entry.param == "onboarding"
                        PermissionsSetupPage(
                            onBack = { pop() },
                            onDone = {
                                if (fromOnboarding) push(Route.Tour, "onboarding") else pop()
                            },
                            onSkip = {
                                if (fromOnboarding) { onboardingDone = true; resetChat() } else pop()
                            },
                        )
                    }
                    Route.Tour -> {
                        val fromOnboarding = entry.param == "onboarding"
                        com.example.shiina.setup.OnboardingTourRoot(
                            onBack = { pop() },
                            onDone = {
                                if (fromOnboarding) { onboardingDone = true; resetChat() } else pop()
                            },
                            chatState = chat,
                            onOpenModels = { push(Route.Models) },
                            modelConfigured = (settings.mainModel != null),
                        )
                    }
                    Route.Chat -> ChatWithDrawerHost(
                        drawerOpen = drawerOpen,
                        onDrawerOpenChange = { drawerOpen = it },
                        content = {
                            Column(Modifier.fillMaxSize()) {
                                // Downloaded update waiting to install (P230):
                                // re-read on resume so a download that finished
                                // in Settings appears here without a relaunch.
                                var updateTick by remember { mutableIntStateOf(0) }
                                DisposableEffect(lifecycleOwner) {
                                    val observer = LifecycleEventObserver { _, event ->
                                        if (event == Lifecycle.Event.ON_RESUME) updateTick++
                                    }
                                    lifecycleOwner.lifecycle.addObserver(observer)
                                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                                }
                                key(updateTick) {
                                    UpdateReadyCapsule(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    )
                                }
                                Box(Modifier.fillMaxSize()) {
                            ChatScreen(
                                onOpenRunDetail = { taskId -> push(Route.RunDetail, taskId) },
                                onOpenHowItWent = { taskId -> push(Route.HowItWent, taskId) },
                                onOpenVoiceHistory = { push(Route.Calls, entry.param) },
                                onOpenVoiceSettings = { push(Route.Feature, Feature.VOICE_HUB) },
                                onExportConversation = { exportSheetOpen = true },
                                onOpenTerminal = { push(Route.Terminal, chat.conversationId ?: "shiina-chat") },
                                onOpenKeptPage = { chat.openKeptPage(); push(Route.Browser) },
                                // IMP-161: live glass backdrop for the chat
                                // header; null when no studio blur is live.
                                glassBackdrop = glassHazeState,
                                state = chat,
                                // A switch no longer stops the chat being left:
                                // any other conversation with live work lights the dot.
                                hasRunningOtherChats = chat.workingConversationIds.any { it != chat.conversationId },
                                onOpenDrawer = { drawerOpen = true },
                                onNewChat = { newChat() },
                                onMenuAction = { action ->
                                    when (action) {
                                        "Models" -> push(Route.Models)
                                        "Tasks in this chat" -> push(Route.SavedTasks, entry.param)
                                        "Voice chat history" -> push(Route.Calls, entry.param)
                                        "Voice chat settings" -> push(Route.Feature, Feature.VOICE_HUB)
                                        "Export conversation" -> exportSheetOpen = true
                                        "Terminal" -> push(Route.Terminal, chat.conversationId ?: "shiina-chat")
                                        // A5: unknown menu actions land on Settings instead of a placeholder page.
                                        else -> push(Route.Settings)
                                    }
                                },
                            )
                                }
                            }
                        },
                        drawer = {
                            // Read the real store every time the drawer opens (so it is
                            // fresh after a resume) and on every store change.
                            val now = System.currentTimeMillis()
                            val openId = chat.conversationId.orEmpty()
                            val working = chat.working
                            // Chats still working in the background keep their
                            // "Working" marker: leaving one no longer stops it.
                            val workingIds = chat.workingConversationIds
                            // IMP-023: drawer memory badges read the SQLite DB.
                            // remember{} must not open it on Main — start the
                            // idempotent IO warm-up instead and load counts on
                            // IO (the effect runs on open; storeDb() there
                            // blocks on the same synchronized lazy init if the
                            // warm-up is still in flight). Counts stay empty
                            // (badge 0) until the first load lands, same
                            // honest-degrade as the old runCatching default.
                            val memoryRuntime = remember(context) { com.example.shiina.memory.MemoryRuntime.of(context) }
                            LaunchedEffect(memoryRuntime) { memoryRuntime.ensureDbWarm() }
                            var memoryCounts by remember(context) { mutableStateOf<Map<String, Int>>(emptyMap()) }
                            LaunchedEffect(drawerOpen, sessionsTick) {
                                if (!drawerOpen) return@LaunchedEffect
                                withContext(Dispatchers.IO) {
                                    memoryCounts = runCatching {
                                        val db = memoryRuntime.storeDb()
                                        // IMP-004: one batched GROUP BY scope query
                                        // instead of one forScope() per conversation.
                                        val counts = db.activeCountsByScope()
                                        conversations.list().associate { rec ->
                                            rec.id to (counts[com.example.shiina.core.learn.memory.RecordScope.Session(rec.id).wire] ?: 0)
                                        }
                                    }.getOrDefault(emptyMap())
                                }
                            }
                            val rows = remember(drawerOpen, sessionsTick, openId, working, workingIds) {
                                // Worker conversations live under Workers, not the chat list.
                                val workerIds = WorkerStore.load(context).map { it.id }.toSet()
                                conversations.list().filterNot { it.id in workerIds }.map { record ->
                                    val running = record.id in workingIds || (working && record.id == openId)
                                    SessionRow(
                                        id = record.id,
                                        title = record.title.ifBlank { ChatTitles.NEW_TITLE },
                                        time = ChatTitles.relativeTime(record.updatedAtMs, now),
                                        section = when {
                                            record.archived -> "Archived"
                                            running -> "Running"
                                            record.pinned -> "Pinned"
                                            else -> "Recent"
                                        },
                                        current = record.id == openId,
                                        running = running,
                                        subtitle = if (running) "Working" else null,
                                        chip = if (record.archived) "Archived" else null,
                                        pinned = record.pinned,
                                        archived = record.archived,
                                        projectId = projectStore.projectOf(record.id),
                                        memoryCount = memoryCounts[record.id] ?: 0,
                                    )
                                }
                            }
                            DrawerContent(
                                sessions = rows,
                                currentSessionId = openId,
                                setupIncomplete = !settings.phoneReady || settings.mainModel == null,
                                store = conversations,
                                projectsStore = projectStore,
                                conversationWorking = working,
                                onClose = { drawerOpen = false },
                                onNewChat = { newChat(); drawerOpen = false },
                                onOpenSession = { row ->
                                    // That conversation's own stored turns, not a fresh chat.
                                    chat.openConversation(row.id)
                                    drawerOpen = false
                                },
                                onNav = { key ->
                                    when (key) {
                                        "update" -> pushFromDrawer(Route.Feature, "Update")
                                        // M24: reaching Shiina from outside the phone leads the drawer.
                                        "connect" -> pushFromDrawer(Route.ConnectAi, "")
                                        "channels" -> pushFromDrawer(Route.Feature, Feature.MESSAGING)
                                        "saved" -> pushFromDrawer(Route.SavedTasks, "")
                                        "workers" -> pushFromDrawer(Route.Workers, "")
                                        "plans" -> pushFromDrawer(Route.Plans, "")
                                        "files" -> pushFromDrawer(Route.Files, "")
                                        "browser" -> pushFromDrawer(Route.Browser, "")
                                        "mini" -> pushFromDrawer(Route.MiniApps, "")
                                        "calls" -> pushFromDrawer(Route.Calls, "")
                                        "teach" -> pushFromDrawer(Route.Teach, "")
                                        // A5: unknown drawer keys land on Settings instead of a placeholder page.
                                        else -> pushFromDrawer(Route.Settings, "")
                                    }
                                },
                                onOpenSettings = { pushFromDrawer(Route.Settings, "") },
                                onOpenUpdate = { pushFromDrawer(Route.Feature, "Update") },
                                onResendLast = { row, text ->
                                    // Resend goes through the real send path: open that
                                    // chat, put its last user words in the draft, send.
                                    chat.openConversation(row.id)
                                    chat.fillDraft(text)
                                    chat.send()
                                    drawerOpen = false
                                },
                                onOpenTerminal = { id -> pushFromDrawer(Route.Terminal, id) },
                                onOpenSessionMemory = { id -> pushFromDrawer(Route.MemoryFolder, "session:$id") },
                                onConversationDeleted = { id ->
                                    // The open chat was deleted: leave the page on a
                                    // fresh chat instead of writing its next turn to a
                                    // ghost row (ChatState recreates one on send).
                                    if (id == openId) newChat()
                                },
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
                                SettingsRoute.Backup -> push(Route.Feature, Feature.BACKUP)
                                SettingsRoute.Proactive -> push(Route.Feature, Feature.NOTIFICATIONS)
                                SettingsRoute.Skills -> push(Route.Feature, Feature.SKILLS)
                                SettingsRoute.SavedTasks -> push(Route.SavedTasks, "")
                                SettingsRoute.SafetyPolicies -> push(Route.SafetyPolicies)
                            }
                        },
                        onPlaceholder = { key ->
                            when (key) {
                                "PhoneOps" -> push(Route.PhoneOps)
                                "SelfCheck" -> push(Route.SelfCheck)
                                "Readiness" -> push(Route.Readiness)
                                "SettingsShell" -> push(Route.SettingsShell)
                                "AppPace" -> push(Route.AppPace)
                                else -> push(Route.Feature, key)
                            }
                        },
                        onOpenSavedTasks = { push(Route.SavedTasks, "") },
                        onOpenSettingsSearch = { q -> push(Route.SettingsShell, q) },
                        onOpenSafetyPolicies = { push(Route.SafetyPolicies) },
                    )
                    Route.SettingsShell -> com.example.shiina.settings2.SettingsShellRoot(
                        onBack = { pop() },
                        onOpenDestination = { pageName, target -> openHostTarget(target, pageName) },
                        initialQuery = entry.param,
                    )
                    Route.DeviceDirectories -> com.example.shiina.settings2.DeviceDirectoriesRoot(
                        onBack = { pop() },
                        // Checklist #74: canonical door (also the Permissions
                        // sub-row). SAF rows carry a content:// tree URI and
                        // app rows an absolute path; both open in Files (see
                        // the Route.Files mount's param handling).
                        onOpenDirectory = { push(Route.Files, it) },
                    )
                    // Polish (P225 coarse host targets): Sandbox has its own
                    // route now (settings2/SandboxRoot) instead of landing on
                    // the generic Runtime page. RuntimePage stays reachable
                    // via its Feature key; this door opens the sandbox facts.
                    Route.Sandbox -> com.example.shiina.settings2.SandboxRoot(onBack = { pop() }, focusKey = entry.param.takeIf { it.isNotBlank() })
                    // IMP-190: per-app / per-action safety rules editor.
                    Route.SafetyPolicies -> com.example.shiina.settings.SafetyPoliciesScreen(onBack = { pop() })
                    // Connect hub (checklist #84/#103/#104/#105): all four former
                    // pages mount the one hub; the route enums stay as aliases
                    // so deep links / open_* commands keep resolving.
                    Route.Companion, Route.Relay, Route.Computer, Route.ConnectAi ->
                        com.example.shiina.mcpbridge.ConnectHubRoot(
                            onBack = { pop() },
                            remoteHost = remoteHost,
                            onOpenTaskLog = { push(Route.McpTaskLog) },
                            settingsState = settings,
                            focusKey = entry.param.takeIf { it.isNotBlank() },
                        )
                    Route.McpTaskLog -> com.example.shiina.mcpbridge.McpTaskLogRoot(
                        onBack = { pop() },
                    )
                    Route.Advanced -> AdvancedSettings(settings, onBack = { pop() }, onPlaceholder = { push(Route.Feature, it) })
                    Route.Models -> ModelsHub(
                        state = settings, onBack = { pop() },
                        onOpenRole = { push(Route.RolePicker, it) },
                        onProviders = { push(Route.ModelsParity) },
                        onPlaceholder = { push(Route.Feature, it) },
                        onOpenRecommendations = { push(Route.Recommendations) },
                    )
                    // Checklist #48: one Providers list home — the parity
                    // page (speech row + chat providers + Detail edits).
                    // Route.Providers stays as an alias mount so saved
                    // stacks, open_providers, and Route.* targets resolve;
                    // its Add provider now goes straight to the directory.
                    Route.ModelsParity, Route.Providers -> com.example.shiina.settings.AppLockGateHost("Providers", onBack = { pop() }) {
                    com.example.shiina.settings2.ModelsParityRoot(
                        onBack = { pop() },
                        onAddProvider = { push(Route.AddProvider) },
                        onPlaceholder = { push(Route.Feature, it) },
                    )
                    }
                    Route.Recommendations -> com.example.shiina.settings2.RecommendationsRoot(
                        onBack = { pop() },
                        onOpenMainModel = { push(Route.RolePicker, "Main model") },
                        onOpenProviders = { push(Route.ModelsParity) },
                        onAddProvider = { push(Route.AddProvider) },
                    )
                    // IMP-197: the directory itself reveals no keys, but gate it
                    // so the AddProvider entry path matches Providers protection.
                    Route.AddProvider -> com.example.shiina.settings.AppLockGateHost("AddProvider", onBack = { pop() }) {
                    VendorDirectoryPage(
                        settings,
                        onBack = { pop() },
                        // Free needs no form: tapping it goes straight to the download page.
                        // IMP-189: Local is likewise keyless — its directory
                        // row opens the keyless localhost form directly,
                        // bypassing the keyed-vendor detail page.
                        onPickVendor = { name ->
                            if (name == com.example.shiina.settings.ProviderModelFactory.FREE_PROVIDER_NAME) {
                                push(Route.FreeDownload)
                            } else if (name == com.example.shiina.settings.ProviderModelFactory.LOCAL_PROVIDER_NAME) {
                                push(Route.VendorForm, name)
                            } else {
                                push(Route.VendorDetail, name)
                            }
                        },
                        onPlaceholder = { push(Route.Feature, it) },
                        onPickWay = { push(Route.VendorForm, it) },
                    )
                    }
                    // Checklist #52: settings2 FreeDownloadRoot saves Free
                    // immediately (static bundled catalog) and downloads the
                    // sandbox in a detached scope — leaving mid-download no
                    // longer loses the save.
                    Route.FreeDownload -> com.example.shiina.settings2.FreeDownloadRoot(
                        onBack = { pop() },
                        onSaved = { p: ProviderInfo ->
                            val at = settings.providers.indexOfFirst { it.name == p.name }
                            if (at >= 0) settings.providers[at] = p else settings.providers += p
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
                            val idx = stack.indexOfLast { it.route == Route.Models }
                            if (idx >= 0) { while (stack.size > idx + 1) stack.removeAt(stack.lastIndex) } else pop()
                        },
                    )
                    // IMP-197: vendor detail/form can reveal/edit provider keys.
                    Route.VendorDetail -> com.example.shiina.settings.AppLockGateHost("VendorDetail", onBack = { pop() }) {
                    VendorDetailPage(
                        vendorName = entry.param,
                        onBack = { pop() },
                        onContinue = { name, url -> push(Route.VendorForm, if (url.isBlank()) name else "$name|$url") },
                    )
                    }
                    Route.VendorForm -> {
                        // M15: the detail page hands over the address it picked as
                        // "name|url"; a plain param stays the vendor name (older callers).
                        val param = entry.param
                        val vendorName = param.substringBefore('|').ifBlank { "OpenAI" }
                        val pickedUrl = param.substringAfter('|', "").takeIf { it.isNotBlank() }
                        com.example.shiina.settings.AppLockGateHost("VendorForm", onBack = { pop() }) {
                        VendorFormPage(
                            vendor = vendorName,
                            presetBaseUrl = pickedUrl,
                            onBack = { pop() },
                            onSaved = { p: ProviderInfo ->
                                // Upsert in the live list (same display name replaces, like ProviderStore.save).
                                val at = settings.providers.indexOfFirst { it.name == p.name }
                                if (at >= 0) settings.providers[at] = p else settings.providers += p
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
                        }
                    }
                    Route.RolePicker -> RolePickerPage(
                        state = settings, role = entry.param.ifBlank { "Main model" },
                        onBack = { pop() }, onAddProvider = { push(Route.AddProvider) },
                        onOpenSafetyPolicies = { push(Route.SafetyPolicies) },
                    )
                    // Checklist #67/#74: the Permissions page is real controls
                    // only (permissions2/PermissionsRoot: rememberAccessRows
                    // toggles + Default assistant + explainer), plus (#74)
                    // the one Device directories sub-row — folder grants are
                    // a real permission. The old
                    // settings/SettingsScreens.kt PermissionsPage mixed in
                    // navigation rows to Phone control / App access / Folder
                    // access / Shizuku / Root / Read notifications; those
                    // destinations stay reachable from Settings home, the
                    // search shell and deep links, Shizuku also from the
                    // shizuku_setup intent. The settings/ copy is left
                    // untouched (concurrent subagent owns that tree).
                    Route.Permissions -> com.example.shiina.permissions2.PermissionsRoot(onBack = { pop() }, onOpenExplainer = { push(Route.PermissionExplainer) }, onOpenDeviceDirectories = { push(Route.DeviceDirectories) }, focusKey = entry.param.takeIf { it.isNotBlank() })
                    Route.PermissionExplainer -> com.example.shiina.permissions2.PermissionExplainerRoot(onBack = { pop() })
                    // IMP-197: Phone control + app access share the phone_ops area
                    // with PhoneOps (same gate key, so one unlock per mount).
                    Route.PhoneControl -> com.example.shiina.settings.AppLockGateHost("PhoneControl", onBack = { pop() }) {
                        com.example.shiina.phonecontrol.PhoneControlRoot(settings, onBack = { pop() }, onOpenSetup = { push(Route.PhoneSetup, "settings") }, onOpenWireless = { push(Route.PhoneSetup, "settings") }, focusKey = entry.param.takeIf { it.isNotBlank() })
                    }
                    // Checklist #69/#70/#72 (integrated): Phone operations is
                    // pace only (phoneops/PhoneOpsRoot: global radios + inline
                    // per-app section); Splash/screen-off/recovery live on
                    // Phone control. Route.AppPace stays as an alias of the
                    // same page so saved stacks/deep links keep resolving.
                    Route.PhoneOps, Route.AppPace -> com.example.shiina.settings.AppLockGateHost("PhoneControl", onBack = { pop() }) {
                    com.example.shiina.phoneops.PhoneOpsRoot(
                        state = settings,
                        onBack = { pop() },
                        focusKey = entry.param.takeIf { it.isNotBlank() },
                    )
                    }
                    Route.AppAccess -> com.example.shiina.settings.AppLockGateHost("AppAccess", onBack = { pop() }) {
                        AppAccessScreen(onBack = { pop() })
                    }
                    Route.SelfCheck -> SelfCheckRoot(onBack = { pop() })
                    // IMP-163: the guided readiness wizard/score screen. It reuses
                    // the setup page's live permission rows plus the transport
                    // checks (storage, Shizuku/wireless ADB, network, provider).
                    Route.Readiness -> com.example.shiina.setup.ReadinessWizardRoot(
                        onBack = { pop() },
                        onOpenPhoneSetup = { push(Route.PhoneSetup, "settings") },
                        onOpenModels = { push(Route.Models) },
                    )
                    // Checklist #65/#66: one "Language & appearance" page —
                    // AppearancePage carries the language picker inline as
                    // its Language group (no separate route hop). The
                    // "All languages & clock format" row swaps in
                    // LocalePickerRoot inside the page. A pushed focus
                    // param (search/deep link) still lands on its group.
                    Route.Appearance -> AppearancePage(
                        state = settings, mode = themeMode, accent = accent,
                        onMode = { updateMode(it) }, onAccent = { updateAccent(it) }, onBack = { pop() },
                        hasCustomImage = bgBitmap != null,
                        customPreview = bgBitmap,
                        customEffectiveDark = effectiveDark,
                        customLuminance = bgLuminance,
                        backgroundKind = backgroundKind,
                        onBackgroundKind = { updateBackgroundKind(it) },
                        gradientStartArgb = gradientStartArgb,
                        onGradientStart = { updateGradientStart(it) },
                        gradientEndArgb = gradientEndArgb,
                        onGradientEnd = { updateGradientEnd(it) },
                        gradientAngle = gradientAngle,
                        onGradientAngle = { updateGradientAngle(it) },
                        blurDp = blurDp,
                        onBlurDp = { updateBlur(it) },
                        cropZoom = cropZoom,
                        onCropZoom = { updateCropZoom(it) },
                        cropX = cropX,
                        onCropX = { updateCropX(it) },
                        cropY = cropY,
                        onCropY = { updateCropY(it) },
                        scrimExtra = scrimExtra,
                        onScrimExtra = { updateScrimExtra(it) },
                        dimExtra = dimExtra,
                        onDimExtra = { updateDimExtra(it) },
                        gradientLuminance = gradientLuminance,
                        onPickImage = {
                            picker.launch(
                                PickVisualMediaRequest.Builder()
                                    .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    .build(),
                            )
                        },
                        onRemoveImage = { ThemeStore.removeImage(context); bgVersion++ },
                        focusKey = entry.param.takeIf { it.isNotBlank() },
                        onOpenAllLanguages = {},
                    )
                    // Legacy alias (#65/#66): Route.Language stays so saved
                    // stacks and external Route.Language targets keep
                    // resolving — it mounts the same unified page, with the
                    // language group focused (the pushed param still wins
                    // when the caller aimed at a specific group).
                    Route.Language -> AppearancePage(
                        state = settings, mode = themeMode, accent = accent,
                        onMode = { updateMode(it) }, onAccent = { updateAccent(it) }, onBack = { pop() },
                        hasCustomImage = bgBitmap != null,
                        customPreview = bgBitmap,
                        customEffectiveDark = effectiveDark,
                        customLuminance = bgLuminance,
                        backgroundKind = backgroundKind,
                        onBackgroundKind = { updateBackgroundKind(it) },
                        gradientStartArgb = gradientStartArgb,
                        onGradientStart = { updateGradientStart(it) },
                        gradientEndArgb = gradientEndArgb,
                        onGradientEnd = { updateGradientEnd(it) },
                        gradientAngle = gradientAngle,
                        onGradientAngle = { updateGradientAngle(it) },
                        blurDp = blurDp,
                        onBlurDp = { updateBlur(it) },
                        cropZoom = cropZoom,
                        onCropZoom = { updateCropZoom(it) },
                        cropX = cropX,
                        onCropX = { updateCropX(it) },
                        cropY = cropY,
                        onCropY = { updateCropY(it) },
                        scrimExtra = scrimExtra,
                        onScrimExtra = { updateScrimExtra(it) },
                        dimExtra = dimExtra,
                        onDimExtra = { updateDimExtra(it) },
                        gradientLuminance = gradientLuminance,
                        onPickImage = {
                            picker.launch(
                                PickVisualMediaRequest.Builder()
                                    .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    .build(),
                            )
                        },
                        onRemoveImage = { ThemeStore.removeImage(context); bgVersion++ },
                        focusKey = entry.param.takeIf { it.isNotBlank() }
                            ?: com.example.shiina.settings2.SettingsFocusKey.APP_LANGUAGE,
                        onOpenAllLanguages = {},
                    )
                    Route.About -> AboutPage(BuildConfig.VERSION_NAME, BuildConfig.GIT_HASH, onBack = { pop() }, onLicenses = { push(Route.Licenses) }, onPlaceholder = { push(Route.Feature, it) })
                    Route.Licenses -> LicensesPage(onBack = { pop() })
                    Route.Feature -> {
                        // Polish (P225 coarse host targets + in-page focus):
                        // the param may carry a `#`-separated suffix:
                        //  - channel id (`Messaging channels#telegram`) opens
                        //    that channel editor directly;
                        //  - a focus key (`<feature>#focus:<key>`) is consumed
                        //    by the page via [featureFocus] below and by the
                        //    dedicated mounts in ShiinaApp (Permissions/PhoneOps/
                        //    Appearance already take focusKey params).
                        val featureParam = entry.param
                        val featureKey = featureParam.substringBefore('#')
                        val featureChannel = featureParam.substringAfter('#', "")
                            .takeUnless { it.startsWith("focus:") } ?: ""
                        val featureFocus = featureParam.substringAfterLast('#')
                            .takeIf { it.startsWith("focus:") }
                            ?.removePrefix("focus:")
                        val feature = when (featureKey) {
                            "Update" -> "Update"
                            else -> featureKey
                        }
                        // A5: every key routes through FeaturePage; unknown keys get its
                        // honest "not part of this build" page (settings/FeaturePages.kt).
                        // IMP-197: sensitive Feature pages gate behind the device credential.
                        val lockArea = when (feature) {
                            Feature.MEMORY -> "Memory"
                            Feature.BACKUP, Feature.BACKUP_ZIP -> "Backup & data"
                            else -> null
                        }
                        if (lockArea != null) {
                            com.example.shiina.settings.AppLockGateHost(lockArea, onBack = { pop() }) {
                        FeaturePage(
                            feature, settings,
                            onBack = { pop() },
                            channelId = featureChannel.takeIf { it.isNotBlank() },
                            focusKey = featureFocus,
                            // P146 "write this down" from Settings > Skills:
                            // draft from the live chat's last user message
                            // and land on the chat page with it in the composer.
                            onDraftFromChat = { _ ->
                                val lastUser = chat.items.filterIsInstance<ChatItem.Msg>()
                                    .lastOrNull { it.msg.role == Role.User }?.msg?.text.orEmpty()
                                if (lastUser.isNotBlank()) {
                                    chat.requestFillDraft("Write this down as a skill to reuse later: $lastUser")
                                }
                                popToChat()
                            },
                            // D3/M15-M16: the media model pages open the shared
                            // add-provider catalogue and the generation roots.
                            onOpenAddProvider = { push(Route.AddProvider) },
                            onOpenFeature = { key -> push(Route.Feature, key) },
                            onOpenRole = { push(Route.RolePicker, it) },
                            onOpenDirectory = { push(Route.Files, it) },
                            // Checklist #85: Read notifications "Needs you"
                            // rows open today's hint talk here (host owns
                            // navigation + ChatState; runtime owns the talk).
                            onOpenHints = {
                                scope.launch {
                                    val talkId = com.example.shiina.notifications.ProactiveRuntime.current()?.openHintTalk()
                                    if (talkId != null) {
                                        chat.openConversation(talkId)
                                        popToChat()
                                    } else {
                                        CapsuleStateHolder.publishNote("Nothing flagged to open right now.")
                                    }
                                }
                            },
                            // Connect hub: the Feature CONNECT/COMPUTER pages
                            // mount the same hub (with holder + task log).
                            remoteHost = remoteHost,
                            onOpenTaskLog = { push(Route.McpTaskLog) },
                            // Checklist #65/#66: Feature.LANGUAGE aliases to
                            // the unified page (replaces the stack entry so
                            // Back from it pops to the previous page, not
                            // back onto the alias).
                            onOpenLanguageAppearance = {
                                val idx = stack.lastIndex
                                if (idx >= 0 && stack[idx].route == Route.Feature) {
                                    stack[idx] = NavEntry(
                                        Route.Appearance,
                                        com.example.shiina.settings2.SettingsFocusKey.APP_LANGUAGE,
                                    )
                                } else {
                                    push(
                                        Route.Appearance,
                                        com.example.shiina.settings2.SettingsFocusKey.APP_LANGUAGE,
                                    )
                                }
                            },
                        )
                            }
                        } else {
                            FeaturePage(
                                feature, settings, onBack = { pop() },
                                channelId = featureChannel.takeIf { it.isNotBlank() },
                                focusKey = featureFocus,
                                onOpenAddProvider = { push(Route.AddProvider) },
                                onOpenFeature = { key -> push(Route.Feature, key) },
                                onOpenRole = { push(Route.RolePicker, it) },
                                onOpenDirectory = { push(Route.Files, it) },
                                remoteHost = remoteHost,
                                onOpenTaskLog = { push(Route.McpTaskLog) },
                            )
                        }
                    }
                    // Drawer destinations whose screens are built by other
                    // agents in parallel: the route is real and carries the
                    // same feature string the page is registered under, so
                    // each opens its FeaturePage (honest not-built page)
                    // today and the real screen tomorrow without rewiring.
                    Route.SavedTasks -> SavedTasksRoot(
                        onBack = { pop() },
                        onFillDraft = { text -> chat.requestFillDraft(text); popToChat() },
                        onRunTask = { task: SavedTask ->
                            // Real run path: instructions become the chat goal.
                            chat.fillDraft(task.instructions)
                            popToChat()
                            chat.send()
                        },
                    )
                    // Persistent workers (docs/design-worker-sessions.md):
                    // list/create/rename/delete, then one worker's transcript.
                    Route.Workers -> WorkersRoot(
                        state = chat,
                        onBack = { pop() },
                        onOpenWorker = { id -> push(Route.WorkerDetail, id) },
                    )
                    Route.WorkerDetail -> WorkerDetailPage(
                        state = chat,
                        workerId = entry.param,
                        onBack = { pop() },
                        onOpenRunDetail = { taskId -> push(Route.RunDetail, taskId) },
                    )
                    // Memory folder browser (P5): param = "global" or "session:<id>".
                    // IMP-197: folder browser shows the same notes as Memory —
                    // gate under the memory area.
                    Route.MemoryFolder -> com.example.shiina.settings.AppLockGateHost("MemoryFolder", onBack = { pop() }) {
                    com.example.shiina.memory.MemoryFolderRoot(
                        scopeWire = entry.param.ifBlank { "global" },
                        onBack = { pop() },
                        onOpenFolder = { wire -> push(Route.MemoryFolder, wire) },
                        onOpenSessionMemory = { id -> push(Route.MemoryFolder, "session:$id") },
                    )
                    }
                    Route.Plans -> PlansRoot(
                        onBack = { pop() },
                        threadId = chat.conversationId ?: "local",
                        onEditFromChat = { plan: Plan ->
                            chat.requestFillDraft(plan.what)
                            popToChat()
                        },
                        onAskShiina = { text: String ->
                            // "Ask Shiina" plan: send the instruction so Shiina
                            // creates the plan itself with schedule_task, in chat.
                            chat.fillDraft(text)
                            popToChat()
                            chat.send()
                        },
                    )
                    Route.Files -> FileLibraryRoot(
                        onBack = { pop() },
                        // P225: content:// params (DeviceDirectories SAF
                        // rows) open that tree; absolute-path params
                        // (app-directory rows) pre-filter the library.
                        initialTreeUri = entry.param.takeIf { it.startsWith("content://") }
                            ?.let { runCatching { android.net.Uri.parse(it) }.getOrNull() },
                        initialPath = entry.param.takeIf { it.startsWith("/") },
                        onAddToDraft = { files ->
                            scope.launch(Dispatchers.IO) {
                                var room = AttachmentPicker.MAX_ATTACHMENTS - chat.attachments.size
                                for (file in files) {
                                    if (room <= 0) break
                                    val uri = runCatching {
                                        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                                    }.getOrNull() ?: continue
                                    val picked = AttachmentPicker.read(context, uri)
                                    if (picked is Picked.Ok) {
                                        AttachmentPicker.attach(chat, picked.picked)
                                        room--
                                    }
                                }
                            }
                        },
                        onOpenTerminal = { push(Route.Terminal) },
                    )
                    Route.Browser -> BrowserRoot(
                        onBack = { pop() },
                        onOpenInChat = { url, title ->
                            chat.requestFillDraft(
                                listOf(title, url).filter { it.isNotBlank() }.joinToString("\n"),
                            )
                            popToChat()
                        },
                        onAskPage = { draft ->
                            chat.requestFillDraft(draft)
                            popToChat()
                        },
                    )
                    Route.MiniApps -> MiniAppsRoot(
                        onBack = { pop() },
                        onOpenRun = { appId -> push(Route.MiniAppRun, appId) },
                    )
                    Route.MiniAppRun -> MiniAppRunRoot(
                        appId = entry.param,
                        onBack = { pop() },
                    )
                    Route.FileViewer -> {
                        val file = java.io.File(entry.param)
                        if (file.isFile) {
                            FileViewerRoot(file = file, onBack = { pop() })
                        } else {
                            // A5: missing file says so plainly on a plain page.
                            PlainPage(title = "File not found", onBack = { pop() }) {
                                GroupCard {
                                    ListRow(
                                        "File not found",
                                        subtitle = "This file is no longer at that place on this phone.",
                                        first = true, chevron = false,
                                    )
                                }
                            }
                        }
                    }
                    // Checklist #38: Calls is the canonical mount of the one
                    // Phone calls page; CallSettings below is a legacy alias
                    // landing on the same page (same callbacks, no second copy).
                    Route.Calls -> CallSettingsRoot(
                        onBack = { pop() },
                        onOpenPersona = { push(Route.CallPersona) },
                        onOpenTemplates = { push(Route.CallTemplates) },
                        onOpenAudioCheck = { push(Route.CallAudioCheck) },
                        onOpenHistory = { push(Route.CallHistory) },
                        onOpenOutgoingCall = { push(Route.OutgoingCall) },
                        onOpenActiveCall = { push(Route.ActiveCall) },
                    )
                    Route.CallHistory -> CallHistoryRoot(
                        onBack = { pop() },
                        transcriptProvider = null,
                        onDraftFollowUp = { record ->
                            // IMP-180: shared pure helper — who/when/duration/
                            // outcome from the sealed record, plus its summary
                            // and transcript when present. Nothing is sent.
                            chat.requestFillDraft(com.example.shiina.calls.callFollowUpDraft(record))
                            popToChat()
                        },
                    )
                    // Legacy alias (#38): Route.CallSettings stays so saved
                    // stacks, UiCommands "Route.CallSettings"/"open_callsettings",
                    // and any external Route.* target keep resolving — it mounts
                    // the same one page as Route.Calls above, no second copy.
                    Route.CallSettings -> CallSettingsRoot(
                        onBack = { pop() },
                        onOpenPersona = { push(Route.CallPersona) },
                        onOpenTemplates = { push(Route.CallTemplates) },
                        onOpenAudioCheck = { push(Route.CallAudioCheck) },
                        onOpenHistory = { push(Route.CallHistory) },
                        onOpenOutgoingCall = { push(Route.OutgoingCall) },
                        onOpenActiveCall = { push(Route.ActiveCall) },
                    )
                    Route.CallPersona -> CallPersonaRoot(onBack = { pop() })
                    Route.OutgoingCall -> OutgoingCallHostScreen(
                        onBack = { pop() },
                    )
                    Route.CallTemplates -> CallTemplatesRoot(onBack = { pop() })
                    Route.CallAudioCheck -> CallAudioCheckRoot(onBack = { pop() })
                    // IMP-179: live Telecom call controls (answer/mute/route/hold/DTMF).
                    Route.ActiveCall -> ActiveCallScreen(onBack = { pop() })
                    Route.VoiceCall -> VoiceCallRoot(onBack = { pop() }, host = ChatVoiceCallHost(chat))
                    Route.Teach -> TeachRoot(onBack = { pop() }, onSaved = { pop() })
                    Route.Terminal -> TerminalRoot(
                        // Per-conversation entry (drawer long-press) passes its id as
                        // the route param; header/Files entries pass none and land
                        // on the open chat, as before.
                        workspace = entry.param.ifBlank { chat.conversationId ?: "shiina-chat" },
                        onBack = { pop() },
                        port = sandboxPort,
                    )
                    Route.RunDetail -> RunDetailPage(
                        state = chat,
                        taskId = entry.param,
                        onBack = { pop() },
                    )
                    // A13: "See how it went" reads the same run through buildTimeline.
                    Route.HowItWent -> HowItWentRoute(
                        state = chat,
                        taskId = entry.param,
                        onBack = { pop() },
                    )
                }
                }
                }
            }
        }
        }
        } // GlassBackdropSource (IMP-161)

        if (createProjectOpen) {
            com.example.shiina.chat.ProjectNameDialog(
                onDismiss = { createProjectOpen = false },
                onSave = { name ->
                    // Real create: trimmed, non-blank (the dialog disables
                    // blank saves), persisted by ProjectStore. The drawer
                    // refreshes itself from the store's change notification.
                    projectStore.create(name)
                    createProjectOpen = false
                },
            )
        }

        // Host integration (P235 assistant): when the voice-interaction session
        // shows the panel (long-press power as default assistant), render it
        // over the current route inside ShiinaTheme so it takes the live theme
        // (IMP-042). AssistPanelRoot reads the holder callbacks registered
        // above; hardware back hides the panel (never pops the nav stack).
        val assistVisible by AssistPanelHolder.visible.collectAsState()
        if (assistVisible) {
            Box(Modifier.fillMaxSize()) {
                AssistPanelRoot(
                    onBack = { AssistPanelHolder.onSessionHidden() },
                )
            }
        }
        BackHandler(enabled = assistVisible) {
            AssistPanelHolder.onSessionHidden()
        }
    }
}

// P75: the drawer host is the shared chat/ChatDrawer.kt ChatWithDrawerHost
// (identical signature/body to the private copy deleted here); imported above.

/** The Activity behind a (possibly wrapped) Compose [Context]. */
private fun Context.hostActivity(): Activity? {
    var ctx: Context? = this
    while (ctx is android.content.ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
