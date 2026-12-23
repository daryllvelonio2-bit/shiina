# Shiina Android UI map — for tap-free automation

**App:** `com.example.shiina` (label "Shiina"), single-activity Jetpack Compose
(`MainActivity` → `ShiinaRoot` in `ShiinaApp.kt`). No Scaffold, no bottom bar,
no Navigation Compose — navigation is a hand-rolled `NavEntry` stack.

**Generated from:** source audit 2026-12-22 (`Route` enum, `Feature.all`,
`SETTINGS_DESTINATION_INDEX`, `UiCommands`, manifest, `.verify/` helpers) plus
one live `uiautomator dump` on the connected device (192.168.43.1:5555).

**Bottom line:** navigation is already tap-free (245 commands). In-page
*actions* are not — they still need coordinates or a new command surface.
This document maps both, and names the gaps precisely.

---

## 1. How to drive Shiina without taps today

Every tap-free path goes through adb. There is no HTTP API, no app widget
surface, and no broadcast receiver you can fire from outside adb shell.

| # | Path | Entry point | What it does | Verified |
|---|------|-------------|--------------|----------|
| 1 | **Luna prompt bridge** (deep link) | `adb shell am start -a android.intent.action.VIEW -d "shiina://prompt?text=<enc>" -n com.example.shiina/.MainActivity` | Whole-prompt match against the UI-command table → navigates, never a chat turn. Otherwise fills the draft (`send=false`) or sends (`send=true`, default). Max 4 000 chars. | Yes — `LunaBridge.kt`, `tools/shiina-open.sh` |
| 2 | **Luna prompt bridge** (intent action) | `adb shell am start -a com.example.shiina.action.PROMPT -n com.example.shiina/.MainActivity --es prompt "…" [--ez send false]` | Same as #1. Warn: `adb shell` re-splits args, so multi-word `--es` truncates at the first space — use the percent-encoded deep link (#1). | Yes |
| 3 | **Settings deep links** | `shiina://settings/<page>[?focus=<key>]` (VIEW/BROWSABLE, manifest) | Resolves via `parseSettingsDeepLink` / `parseSettingsSearchDeepLink` → mounted page directly, or the Settings shell filtered to that page. 29 pages, 29 focus keys. | Yes — `SettingsDestinationIndex.kt`, `SettingsSearch.kt` |
| 4 | **Share-in** | `ACTION_SEND` / `ACTION_SEND_MULTIPLE` (`*/*`) | Files → chat attachments (or Skills import preview for a single skill file); text-only → draft fill. Consumed once per intent. | Yes — `ShareInHandler` |
| 5 | **Self-screen intents** (in-app) | extras `shiina.self_screen` / `shiina.self_file` on `MainActivity` intents | The agent's `shiina_open_screen` tool (8 whitelisted screens, see §5) and `shiina_open_file`. Falls back to a detached intent when no foreground handler is registered. | Yes — `PhoneToolsHost.kt`, `SelfPort.kt` |
| 6 | **State files** (read-back) | `run-as com.example.shiina cat files/conversations/shiina-chat.json`, `files/runs/<id>/events.jsonl` | Poll for turn outcome / `task_ended`. This is how `tools/luna-ask.sh` closes the loop. Debug builds only (`run-as`). | Yes — live device |
| 7 | **Assistant / capsule** (user-facing, not automation) | `ACTION_ASSIST`, `ACTION_VOICE_COMMAND`, QS tile, overlay capsule | Voice panel and floating shortcuts. Useful as *surfaces*, not as automation entry points. | Declared in manifest |

**Helpers already on disk:**

- `tools/shiina-open.sh <command>` — percent-encodes and fires one command; `--list` prints the table.
- `tools/shiina-open-commands.txt` — 245 commands, **generated** by `tools/gen-open-commands.py` from the real tables (CI `--check` catches drift).
- `tools/luna-ask.sh "<prompt>" [timeout]` — sends a prompt, then polls the state files (#6) for the reply; exit 0 = replied, 1 = ended not-succeeded, 2 = timeout.
- Skill: `shiina-ui-trigger` (`~/.luna/skills/shiina-ui-trigger/SKILL.md`, source copy in `core/.../resources/skills/shiina-ui-trigger/`).

**Hard rules of the bridge** (from the skill + `UiCommands`): the whole
prompt must be exactly one registered command (case-insensitive); no
sentence wrapping, no chaining; unknown text becomes a normal chat prompt
with `send=false` filling the draft only — a typo cannot start a run, but
it also cannot navigate. There is **no acknowledgement reply** for a
navigation command: verify by screenshot or `uiautomator dump`.

---

## 2. Command table (245 commands)

Generated from three tables — never hand-guessed:

| Group | Count | Form | Source table |
|-------|-------|------|--------------|
| Routes | 54 | `open_<route-slug>` | `Route` enum in `ShiinaApp.kt:157` |
| Features | ~49 ×2 | `open_<key>` and `open_feature_<key>` | `Feature.all` in `settings/FeaturePages.kt` |
| Settings pages | 29 ×3 | `open_<page>`, `open_<label>`, `open_setting_<page>`, `open_setting_<label>` | `SETTINGS_DESTINATION_INDEX` |
| Files | 1 | `open_file <path>` | workspace-relative → `filesDir/workspace/<path>`; absolute used as-is |
| Chats | 4 prefixes | `open_chat` / `switch_chat` / `open_conversation` / `switch_conversation` `<id-or-title>` | exact id → exact title → slug → substring, newest wins |

Prefixed forms (`open_feature_…`, `open_setting_…`) always win over plain
forms on collisions. Bare `open_chat` (no argument) just shows the chat
screen. An unknown chat argument resolves to `ChatTarget(null)` and does
**nothing** — no chat turn, no error — so always verify on screen.

Refresh the list after any route/feature/page change:

```bash
python3 tools/gen-open-commands.py        # rewrites tools/shiina-open-commands.txt
python3 tools/gen-open-commands.py --check # CI drift check
tools/shiina-open.sh --list
```

---

## 3. Screen map

`Route` enum (54 entries) is the master list. `Chat` is the root
(`stack = [Chat]` after onboarding, `[Welcome]` before). `PLAIN_ROUTES`
(51 of the 54) render on the grey `#F2F2F4` plain-list surface; `Chat`,
`Welcome` and `ModelSetup` do not.

### 3.1 Onboarding chain (first launch only)

`Welcome → ModelSetup → PhoneSetup(param=onboarding) → PermissionsSetup(param=onboarding) → Chat`

| Route | Composable | Notes |
|-------|-----------|-------|
| `Welcome` | `setup/Onboarding.kt` (`WelcomePage`) | "Hi, I'm Shiina", Get started / Skip setup. Back is disabled on this route (`stack.size > 1 && route != Welcome` guard). |
| `ModelSetup` | `setup/Onboarding.kt` (`ModelSetupPage`) | Gates Next until a main model is picked; Later = skip. |
| `PhoneSetup` | `setup/PhoneSetupFlow.kt` (`PhoneSetupPage`) | 6-step phone-readiness checklist; `param=onboarding` continues to PermissionsSetup, `param=settings` pops back. |
| `PermissionsSetup` | `setup/PermissionsSetupPage.kt` | Live requirement rows; each row opens its runtime prompt / system settings page and ticks on return. |

`onboardingDone` persists in `SharedPreferences("shiina_onboarding")`.
All four are reachable by command (`open_welcome`, `open_modelsetup`, …)
but a returning install with onboarding done still *hosts* them — the
command pushes them onto the stack regardless.

### 3.2 Chat (the hub)

`Route.Chat` → `ChatWithDrawerHost` (`chat/ChatDrawer.kt`) wrapping
`ChatScreen` (`chat/ChatScreen.kt`). This is where almost all automation
action happens; see §4.1 for the control inventory.

Chat-menu entries (top-right "More" sheet) map to: Models, Tasks in this
chat (`Route.SavedTasks`), Voice chat history (`Route.Calls`), Voice chat
settings (`Feature.VOICE_HUB`), Export conversation (`Feature.BACKUP`),
Terminal (`Route.Terminal` with the open conversation id as param);
unknown actions fall back to Settings.

### 3.3 Drawer destinations

Opened from the chat drawer (Menu button). `pushFromDrawer` closes the
drawer, sets `reopenDrawerOnBack`, and pushes — Back to Chat reopens the
drawer. Keys: Update (`Feature "Update"`), Connect (`Route.ConnectAi`),
Channels (`Feature.MESSAGING`), Saved tasks, Workers, Plans, Files,
Browser, Mini apps, Calls, Teach, Companion; unknown → Settings.

### 3.4 Plain-list pages (Settings family)

All use `PlainPage` (56dp `TopBar` + scrolling column, 16dp padding,
22dp-radius white `GroupCard`s). Mounted roots:

| Route | Composable / file |
|-------|-------------------|
| `Settings` | `SettingsHome` (`settings/SettingsScreens.kt`) — searchable home; rows: Advanced, Models, Permissions, PhoneControl, Appearance, About, Backup (Feature), Proactive (Feature NOTIFICATIONS), Skills (Feature), SavedTasks |
| `Advanced` | `AdvancedSettings` |
| `Models` | `ModelsHub` — role rows → `RolePicker`; Providers below |
| `Providers` | `ModelsParityRoot` (alias mount, `settings2/ModelsParityRoot.kt`) — Speech row + Chat providers list with Detail edits + Add provider |
| `AddProvider` | `VendorDirectoryPage` — Free → `FreeDownload` directly; others → `VendorDetail` |
| `VendorDetail` | `VendorDetailPage` (param = vendor name) → `VendorForm` (`"name|url"`) |
| `FreeDownload` | `FreeDownloadPage` — saves a `StoredProvider` |
| `RolePicker` | `RolePickerPage` (param = role, default "Main model") |
| `Permissions` | `PermissionsPage` → `PermissionExplainer`, `PhoneControl`, `AppAccess` |
| `PermissionExplainer` | `permissions2/PermissionExplainerRoot` |
| `PhoneControl` | `PhoneControlPage` → `PhoneSetup("settings")` |
| `PhoneOps` | `PhoneOpsScreen` → `PhoneSetup("settings")`, `AppPace` |
| `AppAccess` | `AppAccessScreen` |
| `AppPace` | `AppPaceScreen` |
| `SelfCheck` | `selfcheck/SelfCheckRoot` |
| `Appearance` | `AppearancePage` — theme mode/accent/custom-image picker (ActivityResult) |
| `About` | `AboutPage` → `Licenses` |
| `Licenses` | `LicensesPage` |
| `SettingsShell` | `settings2/SettingsShellRoot` — searchable index of all 29 pages; landing spot for unmounted deep links; `param` = initial query |
| `DeviceDirectories` | `settings2/DeviceDirectoriesRoot` → `Files` with `content://` or absolute-path param |
| `Feature` | `FeaturePage` dispatcher (param = feature key, §3.5) |

### 3.5 Feature pages (`Route.Feature`, param = key)

50 keys in `Feature.all` (`settings/FeaturePages.kt`), each with a real
branch in `FeaturePage`. Unknown keys render the honest
"not part of this build" page — commands for unmounted keys still land
somewhere testable.

| Key (constant) | Mounted root |
|----------------|--------------|
| `MCP servers` | `mcpbridge/McpServersRoot` (full editor; `McpServersPage` migrates legacy then mounts it, #76) |
| `Skills` | `skills/SkillsRoot` |
| `Persona` | `PersonaPage` |
| `Memory` | `memory/MemoryRoot` |
| `Network proxy` | `TextPrefPage` (SettingsPrefs + `NetProxy`) |
| `Operating pace` | `SingleChoicePage` (Standard/Careful/Slow) |
| `Web search` | `settings2/WebSearchRoot` |
| `Environment variables` | `settings2/EnvVarsRoot` |
| `Image model` / `Video model` | `media/ImageModelPage` / `VideoModelPage` (→ generation roots) |
| `Generate image` / `Generate video` | `media/ImageGenRoot` / `VideoGenRoot` |
| `Vision routing` | `media/VisionRoutingRoot` |
| `Language` | `LanguagePickerPage` |
| `Floating capsule` | `CapsuleSettingsHostPage` |
| `Capsule settings` | `capsule/CapsuleSettingsRoot` |
| `Connect a computer` | `ConnectComputerPage` |
| `Read notifications` | `settings2/ProactiveRoot` |
| `Developer options` | `DeveloperOptionsHostPage` → `diagnostics/DeveloperOptionsRoot` |
| `Diagnostics` | `diagnostics/DiagnosticsSheetRoot` |
| `Run records` | `runrecords/RunRecordsRoot` |
| `Keep-alive` | `keepalive/KeepAliveRoot` |
| `Portable backup` | `backup/BackupScreen` |
| `Skip splash ads` | `TogglePage` |
| `Token usage` | `TokenUsagePage` |
| `Voice catalog` | `VoiceCatalogPage` |
| `Voice · hub` | `VoiceHubPage` |
| `Speech models` | `voice/SpeechInputScreen` (Off / This phone / per-provider) |
| `Voice model` | `voice/ReadAloudScreen` |
| `Voice services` | `voice/VoiceServicesScreen` |
| `Voice packs` | `voice/VoicePacksScreen` |
| `Realtime voice` | `voice/RealtimeVoiceScreen` |
| `App access` | `AppAccessPage` |
| `Plugins` | `pluginsapp/PluginRegistryRoot` |
| `Runtime` | `RuntimePage` (sandbox/workspace facts) |
| `Folder access` | alias key → `settings2/DeviceDirectoriesRoot` (canonical "Device directories" title) |
| `Device directories` | `settings2/DeviceDirectoriesRoot` |
| `Backup & data` | `BackupPage` |
| `Start from a computer` | computer-start page |
| `Shizuku` | shizuku setup page |
| `Root` | `settings/ui/RootScreen` |
| `Messaging channels` | channels page (Telegram/Discord/Slack/WeChat) |
| `Source code` | external via `SettingsLinks.open` (About row; `Feature.SOURCE` alias re-opens + pops, #98) |
| `Guide` | `skills/KnowledgeRoot` |
| `Release notes` | `ReleasesPage` |
| `Update` | `update/UpdateAppPage` (check → download → installer hand-off) |
| `Download sources` | external via `SettingsLinks.open` (About row; `Feature.DOWNLOAD` alias re-opens + pops, #99) |
| `Send feedback` | external via `SettingsLinks.open` (About row; `Feature.FEEDBACK` alias re-opens + pops, #102) |

### 3.6 Drawer / task / file / media pages

| Route | Composable | Param |
|-------|-----------|-------|
| `SavedTasks` | `tasks/SavedTasksRoot` (`tasks/SavedTasks.kt`) | conversation id (menu entry) or `""` |
| `Plans` | `tasks/PlansRoot` (`tasks/Plans.kt`) | thread id from open chat |
| `Files` | `files/FileLibraryRoot` (`files/FileLibraryScreen.kt`) | `content://…` tree URI or absolute path (pre-filter) |
| `FileViewer` | `files/FileViewerRoot` (`files/FileViewerScreen.kt`) | absolute file path; missing file → honest "File not found" plain page |
| `Browser` | `browser/BrowserRoot` (`browser/BrowserScreen.kt` + `BrowserStart.kt`) | — |
| `MiniApps` | `miniapps/MiniAppsRoot` (`miniapps/MiniAppsScreen.kt`) | — |
| `MiniAppRun` | `miniapps/MiniAppRunRoot` | app id |
| `Calls` / `CallSettings` (alias) | `calls/CallSettingsRoot` (one Phone calls page; Calls canonical, CallSettings kept legacy alias, #38) | conversation id (ignored by screen) |
| `CallHistory` | `calls/CallHistoryRoot` | — |
| `CallPersona` | `calls/CallPersonaRoot` | — |
| `CallTemplates` | `calls/CallTemplatesRoot` | — |
| `CallAudioCheck` | `calls/CallAudioCheckRoot` | — |
| `VoiceCall` | `voice/VoiceCallRoot` (via `ChatVoiceCallHost`) | — |
| `Teach` | `skills/TeachRoot` | — |
| `Terminal` | `files/TerminalRoot` (`files/TerminalScreen.kt`, plain-Compose VT emulator — the xterm.js WebView asset was deleted as dead, checklist #17) | workspace = conversation id or `"shiina-chat"` |
| `RunDetail` | `chat/RunDetailPage` | task id |
| `HowItWent` | `chat/HowItWentRoute` (`chat/HowItWentPage.kt`) | task id |
| `Workers` | `chat/WorkersRoot` (`chat/WorkersPage.kt`) | — |
| `WorkerDetail` | `chat/WorkerDetailPage` | worker id |
| `MemoryFolder` | `memory/MemoryFolderRoot` | `"global"` or `"session:<id>"` (blank session id is refused) |
| `Companion` | `companion/CompanionRoot` → `Relay`, `Computer` | — |
| `Relay` | `mcpbridge/RelayRoot` | — |
| `Computer` | `mcpbridge/ComputerRoot` → `McpTaskLog`, `ConnectAi` | — |
| `ConnectAi` | `mcpbridge/ConnectAiRoot` | — |
| `McpTaskLog` | `mcpbridge/McpTaskLogRoot` | — |

### 3.7 Settings deep-link index (29 pages)

Every page has a stable `shiina://settings/<page-lowercase>` link.
`mounted=true` pages route directly; the rest land on `SettingsShell`
filtered to that page (never a fake navigation).

| Page | Label | Target | Mounted |
|------|-------|--------|---------|
| Home | Settings | `Route.Settings` | ✓ |
| Advanced | Advanced | `Route.Advanced` | ✓ |
| AppAccess | App access | `Route.AppAccess` | ✓ |
| PhoneOps | Phone control | `Route.PhoneOps` | ✓ |
| MessagingChannels | Messaging channels | `Route.Feature:Messaging channels` | ✓ |
| Wechat / Telegram / Discord / Slack | — | `Route.Feature:Messaging channels` | ✓ |
| AppPace | Operating pace | `Route.AppPace` | ✓ |
| Capsule | Floating capsule | `Route.Feature:Floating capsule` | ✓ |
| CapsuleEntries | Capsule entries | `Route.Feature:Floating capsule` | ✓ |
| Language | Language & appearance | `Route.Feature:Language` | ✓ |
| Recommendations | Recommendations | `Route.SavedTasks` | ✓ |
| Sandbox | Sandbox | `Route.Feature:Runtime` | ✓ |
| Plugins | Plugins | `Route.Feature:Plugins` | ✓ |
| EnvVars | Environment variables | `Route.Feature:Environment variables` | ✓ |
| SelfCheck | Compatibility self-check | `Route.SelfCheck` | ✓ |
| ComputerAccess | Connect a computer | `Route.Feature:Connect a computer` | ✓ |
| McpServers | MCP servers | `Route.Feature:MCP servers` | ✓ |
| Root | Root | `Route.Feature:Root` | ✓ |
| Developer | Developer options | `Route.Feature:Developer options` | ✓ |
| DeviceDirectories | Device directories | `Route.DeviceDirectories` | ✓ |
| RunStats | Run statistics | `Route.Feature:Run records` | ✓ |
| Proactive | Read notifications | `Route.Feature:Read notifications` | ✓ |
| ProactiveDiag | Notification diagnostics | `Route.Feature:Read notifications` | ✓ |
| Backup | Backup & data | `Route.Feature:Backup & data` | ✓ |
| WebSearch | Web search | `Route.Feature:Web search` | ✓ |
| Permissions | Permissions | `Route.Permissions` | ✓ |

All 29 currently have a mounted target (re-audited 2026-12-16). Parent
hierarchy for search paths: `Home` → {Advanced, PhoneOps, MessagingChannels,
Capsule, Language, Recommendations, Proactive, Backup, WebSearch,
ComputerAccess, McpServers, Permissions}; `MessagingChannels` → {Wechat,
Telegram, Discord, Slack}; `Capsule` → CapsuleEntries; `Advanced` →
{Sandbox, Plugins, Root, Developer}; `Plugins` → EnvVars; `PhoneOps` →
{AppAccess, SelfCheck, AppPace}; `Permissions` → DeviceDirectories
(checklist #74: canonical door is the Permissions sub-row); `Developer` →
{RunStats, ProactiveDiag}.

**In-page focus keys** (`shiina://settings/<page>?focus=<key>`, 29 keys in
`SettingsFocusKey.ALL`): `operating_pace`, `accessibility`, `shizuku`,
`wireless_debugging`, `splash_skip`, `lock_screen_tasks`,
`lock_screen_credential`, `screen_off_battery`, `screen_off_alarm`,
`perm_notifications`, `perm_notification_access`, `perm_phone`,
`perm_contacts`, `appearance`, `accent_color`, `background_skin`,
`custom_logo`, `app_language`, `capsule_idle_opacity`, `capsule_card_size`,
`capsule_hide_at_edge`, `capsule_hide_fullscreen`, `capsule_quick_settings`,
`capsule_hold_to_talk`, `sandbox_network`, `sandbox_usage`, `sandbox_reset`,
`mcp_history`, `remote_device_access`. Appearance-family keys
(`appearance`, `accent_color`, `background_skin`, `custom_logo`) route to
`Route.Appearance`. **Caveat:** sub-pages do not yet scroll/highlight to a
focus key — the key travels in the deep link and the shell callback, but
the page itself does not consume it (documented in `SettingsSearch.kt`).

### 3.8 Back behaviour

Three `BackHandler`s, in priority order: assist panel visible → hide panel;
drawer open → close drawer; stack > 1 (and not Welcome) → pop; stack == 1 →
`QuitPrompt` (Move to background / Totally close — totally close stops all
work, the task service and any update download). `TopBar` can be hidden
entirely via `SettingsPrefs.getDefaultHeader()` — Android back still works.

---

## 4. Control inventory (what a tap-finder sees)

### 4.1 Chat screen (live-dumped 2026-12-22)

Header (glass, 4 hit targets):

| Control | content-desc (uiautomator) | Action |
|---------|----------------------------|--------|
| Menu | `Menu` | opens drawer |
| New chat | `New chat` | `chat.newChat()` |
| Wordmark | text `Shiina` | (decorative) |
| Voice chat | `Voice chat` | opens voice call |
| More | `More` | menu sheet (§3.2) |

Composer (morphing + / mic / send-stop):

| Control | Identifiable as | Notes |
|---------|-----------------|-------|
| Text field | `EditText`, placeholder "Type to the task, or hold to talk" | `.verify` probes also match class=EditText, then desc "Message input", then placeholder. **No testTag.** |
| Add attachment | content-desc `Add attachment` | opens attach sheet (camera/photos/files/clipboard) |
| Hold to talk | content-desc `Hold to talk` | press-and-hold → Listening card → speech pack → fills draft. **Gesture-only state machine** (slide up = send, slide down = cancel) — not reachable by a discrete command today. |
| Send | content-desc `Send` | sends draft |
| Stop | content-desc `Stop` | stops the live run |
| Attachment chips | content-desc `Remove` / `Dismiss` | per-chip remove |
| Model reset | content-desc `Reset model`, `Reset thinking effort` | in the model sheet |

Task / desk cards (in the message list):

- `Stop`, `See process ›` (→ `RunDetail`), `How it went ›` (→ `HowItWent`),
  `Take over`, `Steer queued` / Cancel steer (content-desc `Cancel steer`).
- Message actions (long-press): Copy, Quote, Select text, Branch from here,
  "Try again from here" (→ chooser: Send again here / New chat, edit first /
  New chat · send again), Edit, Save as task.
- `Scroll to bottom` (content-desc) — scroll-to-bottom FAB.
- `Open task` (content-desc on the chevron) — opens the run.

Drawer (`chat/ChatDrawer.kt` + `DrawerGlass.kt`): search field
(`testTag drawer-search-field`), search cancel (`drawer-search-cancel`),
session rows (title + relative time + Pinned/Running/Archived section +
"Working" subtitle), Settings gear (`testTag drawer-settings-button`,
content-desc `Settings`, dot `drawer-settings-dot`), New chat
(content-desc `New chat`), New project (content-desc `New project`),
project groups, nav entries (Update, More/Show more, …), per-row pin/
archive/delete/resend actions.

### 4.2 Shared plain-list components (`ui/components/Controls.kt`)

Every settings/feature page is built from these. **None carry `testTag`,
`semantics`, `role`, or `stateDescription`** — identification is by visible
text + bounds only (see §6, gap G1/G2).

| Component | Behaviour | Automation identifier |
|-----------|-----------|----------------------|
| `PlainPage(title, onBack, right)` | 56dp TopBar + scroll column | page title text |
| `TopBar` | back IconButton (content-desc = `R.string.ui_back` = "Back"), centred title | text + "Back" desc |
| `GroupLabel(text)` | section header | text |
| `GroupCard(note?)` | 22dp white card, optional footer note | container (bounds) |
| `ListRow(title, subtitle, value, …)` | clickable row (min 52dp), chevron tail | **title text** (primary key) |
| `ShiinaSwitch(checked)` | 44×26 pill, clickable Box | **no label at all** — bounds only; state not exposed as checked semantics |
| `ShiinaButton(text)` | primary button (52dp/42dp) | **button text** |
| `RadioRow(title, selected)` | radio row (56dp) | title text; selected state is visual only |
| `SelectChip(text, selected)` | 34dp chip | text |
| `SearchField(placeholder)` | 40dp field, clear icon (desc `R.string.ui_clear` = "Clear") | placeholder text / EditText class |
| `StatusPill(text, tone)` | non-interactive pill | text |
| `AlertCard(title, detail, buttonText)` | tonal pill button | button text |
| `ProgressDots` | onboarding indicator (3 dots, 4th segment for setup) | bounds only |

### 4.3 Per-screen control highlights

- **Browser** (`BrowserScreen.kt`/`BrowserStart.kt`): address bar
  ("Search or enter address" / "Search or type a URL"), content-descs
  `Back`, `Forward`, `Reload`, `More`, `Close tab`, `Add favorite`,
  `Remove favorite`, `Close find`, tab strip ("Tabs (n)", New tab, Close
  all), Favorites/Bookmarks/History/Downloads sections, find-in-page
  (Next/Prev), site-access Allow/Block dialog.
- **Files** (`FileLibraryScreen.kt`): "Search files" field, Folder /
  Terminal / Add to chat / Share / Delete; selection count text.
  **FileViewer**: Share, Find in file, Open with, page controls, zoom −/+.
- **Terminal** (`TerminalScreen.kt`): plain-Compose VT emulator (no
  WebView; the dead xterm.js asset bundle is deleted, checklist #17);
  auto-opens a shell when Ready, "Open shell" is the retry only; finished
  runs listed when no shell is live; Termux extra-key rows (ESC/TAB/
  CTRL/ALT/ENTER/arrows/PGUP/PGDN/HOME/END).
- **SavedTasks / Plans**: Title/Instructions/count fields, Insert blank,
  Preview/Fill task, Run/Edit/Delete/Up/Down (content-descs `Move up`,
  `Move down`); Plans: schedule fields (yyyy-MM-dd HH:mm, weekdays, times),
  Run now / Edit from chat / History / Delete, `New plan` content-desc.
- **MiniApps**: list with Enabled filter, Export/Delete per app,
  New mini app, Import from URL; run screen is a WebView.
- **Calls**: Auto-answer toggle, persona/templates/history/audio-check
  sub-pages; CallHistory delete-all confirm. **VoiceCall** is a live-call
  surface (mic/speaker/headset actions), not a form.
- **RunDetail** (`RunDetailPage.kt`): step screenshots, "Take over /
  Hand back", "Tap centre", "Type into the focused field…", "Send as
  steer", Skip step, Stop task — this is the manual-intervention surface
  for a running agent task.
- **Workers**: New/Rename/Delete, job composer ("Give this worker a job…",
  content-desc `Send`), Cancel queued job / Stop job content-descs.
- **Capsule region capture**: the only screen with a full testTag set —
  `region-overlay`, `region-cancel`, `region-editor`, `region-editor-cancel`,
  `region-brush`, `region-text-field`.

### 4.4 Global identifier census

Across 431 Kotlin files in `:app`: **11 unique `testTag`s** (drawer ×4,
region capture ×6, one more), 4 `semantics {}` blocks, 89 literal
`contentDescription`s, 73 strings in `strings.xml` (most UI text is
hardcoded literals, not resources). Compose `testTag` does **not** become
an Android view-id, so `uiautomator dump` cannot see tags — it sees
text, content-desc, class, bounds, clickable/enabled/checked flags.

---

## 5. Tap-free paths ranked (use in this order)

1. **Navigate** — `shiina-open.sh open_<…>` (or the raw `shiina://prompt`
   deep link). Covers every screen in §3. One command per screen.
2. **Switch chat** — `open_chat <id>` (prefer the UUID from
   `shiina-chat.json`; titles repeat). Replaces drawer tap-scrolling.
3. **Open a file** — `open_file <path>` (workspace-relative or absolute).
4. **Settings focus** — `shiina://settings/<page>?focus=<key>` for the
   29-page index (page-level only until G4 is fixed).
5. **Send work** — `luna-ask.sh "<prompt>"` (sends; polls `shiina-chat.json`
   + `files/runs/*/events.jsonl` for the outcome). Use `send=false` +
   draft fill when you want the human/automation to press Send itself —
   but note there is **no tap-free Send command** (gap G3).
6. **Read state directly** — `run-as … cat` the conversation/run files.
   This is the ground truth; the UI is a view over it.
7. **In-app agent tools** (when driving *inside* Shiina, not from adb):
   `shiina_open_screen` (wires: `chat`, `settings`, `memory`, `plans`,
   `browser`, `models`, `usage`, `about` — 8 only), `shiina_open_file`,
   `shiina_status`, `shiina_notify`, clipboard. Registered in
   `ShiinaApp` via `SelfScreenRegistry`; detached-intent fallback otherwise.
8. **Last resort: coordinates** — `.verify/desk_test.py` pattern:
   `uiautomator dump` → find node by text/desc/class → `input tap <x> <y>`
   centre. Works, but brittle across themes/locales/rotation. The
   accessibility service (`AnyAppAccessibilityService`,
   `canRetrieveWindowContent` + `canPerformGestures` +
   `flagIncludeNotImportantViews`) can also drive *other* apps tap-free
   via node actions (`ACTION_CLICK`, `ACTION_SET_TEXT`, `dispatchGesture`)
   — but **phone tools must never touch Shiina's own package**
   (`ConfirmDecision.ownApp` guard in `:core`), so the a11y path cannot be
   used to operate Shiina itself. That is exactly why paths 1–4 exist.

---

## 6. Gaps — what still requires a tap (or coordinates)

| # | Gap | Evidence | Fix direction |
|---|-----|----------|---------------|
| G1 | **No stable node identifiers.** Only 11 `testTag`s in the app; `uiautomator` sees text/desc/bounds only. Any copy change, locale, or font-scale change breaks coordinate/text targeting. | §4.4 census; live dump (§4.1) | Add `Modifier.testTag(...)` (and/or semantics) to every interactive element in `Controls.kt` components + chat chrome; propagate a tag naming scheme (e.g. `chat/send`, `settings/row/<slug>`). Test-only cost, zero prod behaviour change. |
| G2 | **Switch/radio selected state invisible to automation.** `ShiinaSwitch` and `RadioDot` are plain clickable `Box`es — no `semantics { role = Role.Switch; stateDescription; selected }`. A dump cannot tell on from off. | `Controls.kt` (0 semantics blocks) | Add semantics to the shared components once (fixes every settings page at once): switch → `Role.Switch` + `stateDescription = On/Off`; radio → `selected`. |
| G3 | **No in-page action commands.** The bridge navigates and sends chat prompts only. There is no `tap <control>`, `set <setting> <value>`, `toggle <…>` command. Toggling a switch, picking a radio, filling a form field, confirming a dialog all still need coordinates. | `UiCommands.resolve` returns only Route/File/Chat targets | Extend `UiCommands` with an action family, e.g. `act_send`, `act_stop`, `act_toggle <row-title>`, `act_pick <option>`, `act_fill <hint> <text>` — resolved against the *current* screen's registered actions. Keep whole-prompt-exact semantics. |
| G4 | **Settings focus keys don't scroll.** `?focus=<key>` reaches the page but sub-pages ignore it (no scroll/highlight). | `SettingsSearch.kt` KDoc | Host consumes the param: `LazyListState` scroll-to + row highlight keyed by focus key. |
| G5 | **Composer affordances are gesture/draft-only.** Hold-to-talk is a slide gesture (up=send, down=cancel); attachment picking needs the system picker; Send/Stop exist as buttons but have no command form (see G3). | `ChatComposer.kt` | Add bridge commands for send/stop/attach-file-by-path; consider a non-gesture "dictate once" entry. |
| G6 | **No navigation acknowledgement.** A UI command produces no result the caller can read back — verification is screenshot/dump only, and a no-match `open_chat` silently stays put. | `ShiinaApp` intent collector (`continue` paths) | (Optional) publish the resolved target/current route to a state file or `UiCommands` result channel the bridge caller can poll, mirroring the run-record pattern. |
| G7 | **Screen content is WebView in places.** MiniAppRun renders inside a WebView — `uiautomator` sees one node; per-control targeting inside it needs JS injection, not taps. (Terminal was listed here; it is plain Compose now — the xterm.js WebView asset bundle was dead code and is deleted, checklist #17.) | `MiniAppRunScreen.kt` | Accept as-is for navigation; drive mini-app content via JS injection / the bridge instead of taps. |
| G8 | **`run-as` state polling is debug-only.** Release builds cannot read `files/conversations/…` from adb; the read-back loop (path 6 in §5) disappears. | `luna-ask.sh` relies on `run-as` | For release automation, expose read-back through the bridge itself (e.g. a `state` query command) or accept screenshot/dump verification only. |

### Recommended order

1. **G1+G2** (semantics + tags in shared components) — unblocks reliable
   targeting everywhere with one small, contained change.
2. **G3** (action commands) — the real tap-free leap: navigation today,
   control operation tomorrow, same bridge, same safety property
   (unknown command = draft fill, never a run).
3. **G4** (focus scroll) — small, makes the 29 deep links land precisely.
4. **G6/G8** only if release-build (non-debug) automation is required.

---

## 7. Quick reference

```bash
# Discover
tools/shiina-open.sh --list | head

# Navigate (no chat turn, no run record)
tools/shiina-open.sh open_mini-app
tools/shiina-open.sh open_settings
tools/shiina-open.sh open_feature_token-usage
tools/shiina-open.sh open_setting_permissions
tools/shiina-open.sh open_file files/runs/shiina-123/events.jsonl
tools/shiina-open.sh open_chat "Open Calculator"     # quote titles with spaces

# Settings deep link with focus (raw)
adb shell am start -a android.intent.action.VIEW \
  -d 'shiina://settings/phoneops?focus=shizuku' -n com.example.shiina/.MainActivity

# Ask Shiina to do work (sends; polls for the reply)
tools/luna-ask.sh "Pull the shiina repo and report the branch" 300

# Read ground-truth state
adb shell run-as com.example.shiina cat files/conversations/shiina-chat.json
adb shell run-as com.example.shiina ls files/runs/

# Verify what's on screen (the only ack a navigation command gives)
adb shell uiautomator dump /sdcard/ui.xml
adb exec-out cat /sdcard/ui.xml | python3 .verify/listui.py /dev/stdin
adb exec-out screencap -p > /tmp/screen.png
```

Environment: `ANDROID_SERIAL` (default: first adb device), `ADB`.
Device serial resolution in `.verify/`: `--device` > `$SHIINA_ADB_DEVICE` >
`$ANDROID_SERIAL` > single-ready-device auto-discovery.

---

## 8. Implemented bridge actions + automation semantics (v0.1.230 target)

Implemented in the Luna bridge (`UiCommands.ActionTarget`, handled in `ShiinaApp`):

| Command | Effect |
|---|---|
| `new_chat` | Pop to chat, close drawer, create a fresh conversation |
| `send` | Pop to chat, close drawer, send current draft |
| `stop` | Stop work in the open conversation |
| `open_drawer` / `close_drawer` / `toggle_drawer` | Drawer visibility |
| `fill_draft <text>` | Fill draft without sending (aliases: `fill`, `draft`) |
| `send_in <chat-id-or-title> <text>` | Send text into the matched conversation; if it is open, fill+send there; otherwise `sendInBackground` into that conversation (aliases: `send_to`) |
| `status` | Pop to chat and write `files/automation-status.txt` (conversation, working, thinking, needsAnswer, canSend, draft length, attachments, items, conversation count, working conversations) |

No-match `send_in` does nothing and never becomes a chat turn. Unknown text
still fills/sends as a normal prompt, preserving the original bridge contract.

Stable semantics/test tags added for automation and accessibility: shared
`ListRow` (`settings/row/<slug>`), `ShiinaSwitch` (`settings/switch`, Role.Switch,
On/Off), `ShiinaButton` (`settings/button/<slug>`), `RadioRow` (`settings/radio/<slug>`),
`SelectChip` (`settings/chip/<slug>`), chat header (`chat/menu`, `chat/new-chat`),
composer (`chat/composer`), Send/Stop (`chat/send`, `chat/stop`), save/branch
cards (`chat/pending-save/<id>`, `chat/pending-branch/<id>`), and choice buttons
(`chat/choice/<slug>`). Compose test tags are most useful to in-app Compose tests;
`uiautomator` still primarily sees text, content-description, role/state semantics
where exposed, class, bounds, and flags.

Settings focus: mounted Permissions/Phone/Appearance pages consume the nav
`entry.param` as focus key. `PlainPage(..., focusKey, focusTargetY)` scrolls the
target into view (72dp below top); `Modifier.settingsFocus(key, focusKey, onPosition)`
tags/reacches the target. Mapped targets include accessibility, notifications,
battery, exact alarms, notification access, phone, contacts, wireless debugging,
operating pace, splash skip, appearance, accent color, background skin, and app
language on the mounted pages. Unmounted/feature pages keep the existing shell
behavior; G4 is therefore mounted-page complete, not universal.

Remaining gaps: generic toggle/pick/fill-by-row bridge commands, dialog/button
text actions outside chat cards, WebView interiors, hold-to-talk/attachment picker,
and release-build `run-as` state reads.
