# Shiina — full Mika parity to-do (feature by feature)

Source of truth for "what Mika has": `~/Documents/GitHub/Mika` (245 UI surfaces, 211 runtime systems,
docs/features.md + docs/*.md). Source of truth for "what Shiina has": `~/Documents/GitHub/shiina`
(code audit 2026-12-15, 45 mock/stub findings).

Rules for every item below (agents.md §0–§3 still apply): present a plan, get approval, implement,
then `./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug`, then visit the screen on
`192.168.43.1:5555`. No item is done until it is device-verified and has no hardcoded state left.

Counting: **45 mock-removal items (A1–A45) + 240 parity items (P1–P240)**.

> **Status 2026-12-16 (todo_list + here kept in sync by orchestrator): 75/285 done, 12 in_progress, rest pending.** Items below marked `[x]` are code-created/compiled (`:core:test :app:testDebugUnitTest :app:assembleDebug` green, 2559 tests 0 failures, 1 skipped, installed on `192.168.43.1:5555` at `versionName 0.1.0`) — device-visit/screenshot verification is still pending for most, so “done” here means code landed + tests green, NOT device-verified. Wave 9 (P110–P122 phone/web/sandbox/general/media/channel/plugin/MCP tools) landed code-only, uncompiled/unverified batch pending a build pass. 9E (P123–P127) failed to start (subagent read_file failure loop, no edits) and remains pending.

---

## Part A — kill every mock / static state now in Shiina (A1–A45)

A1. `ShiinaApp.kt:184-195` — replace the hardcoded 8-row `sessions` list (invented times, preset "Archived") with a session index derived from a persisted `ConversationStore`.
A2. `ShiinaApp.kt:305` — opening any drawer session except "s1" calls `newChat()`; load and restore each session's real conversation.
A3. `ShiinaApp.kt:311-318` — drawer rows Saved tasks / Scheduled tasks / Files / Browser / Mini apps / AI calls / Teach Shiina / Update all push `Route.Placeholder`; give each its real destination.
A4. `ShiinaApp.kt:415-435` — "New project" dialog discards the typed name and flips an in-memory flag; add a project model + persistence + grouping.
A5. `ShiinaApp.kt:439-448` — delete `PlaceholderRoute` ("content mounts here in Shiina") once every destination it stands behind is real.
A6. `chat/ChatModels.kt:1222-1253` — drop `seedConversation()`'s fabricated exchange ("Play anime on Anilab2", failed task card, 24s elapsed) and seed from the real turn store.
A7. `chat/ChatModels.kt:1172-1185` — `legacySettleNeed` settles a Needs-you card with no task behind it; always settle from live loop state.
A8. `chat/ChatScreen.kt:429` — usage sheet "Context used" is the literal "—"; wire real context/token accounting.
A9. `chat/ChatScreen.kt:192` — in-chat model sheet lists 4 hardcoded models; derive from `ProviderStore`.
A10. `chat/ChatScreen.kt:85-90,310` — `EXAMPLES` is a hardcoded list and only `first()` renders; use a real suggestion source (or render the set).
A11. `chat/ChatScreen.kt:245-263` — header ⋯ menu items (Voice chat history / Tasks in this chat / Voice chat settings / Export conversation) push the placeholder route; build the four pages.
A12. `chat/ChatTurns.kt:224,306` — "See process ›" is a plain `Text` with no click handler; navigate to the run page.
A13. `chat/HowItWentPage.kt:46` — the page is unreachable from any screen; give it a route.
A14. `chat/RunTimelineModel.kt:80` — `buildTimeline` has no production caller (tests only); wire it behind A12.
A15. `chat/DeskCards.kt:74` — `DeskTaskCardView` is never referenced; render it (need-block, earlier steps, Stop / See process) or delete it.
A16. `chat/ChatTurns.kt:167`, `ChatScreen.kt:141` — `ChatItem.Work` is never constructed so `WorkBlock` is dead; emit work items from the reducer.
A17. `chat/ChatModels.kt:542-544` — `runEvents()` / `runState()` have no caller; give them a consumer (progress bar + details).
A18. `chat/ChatComposer.kt:345-348` — ＋ sheet Camera/Photos/Files/Clipboard attach fake files ("Photo.jpg", "IMG_0001.jpg", "report.pdf", "Clipboard text"); implement capture, picker (photo picker + SAF) and clipboard read.
A19. `chat/ChatComposer.kt:352-358` — ＋ sheet lower block is static: "Thinking effort · Standard", "Teach Shiina", "Skills · 3 skills", "Saved tasks", "Device files"; make every row real (counts from the real stores).
A20. `chat/ChatComposer.kt:172,138-167,278-290` — hold-to-talk only sets `state.holding`, the waveform is 14 literal heights and the card claims "On-device · offline"; implement real mic capture + transcription.
A21. `setup/Onboarding.kt:178-185` — the 6-step phone checklist only advances a local index; wire real steps (About phone, Developer options, USB debugging, accessibility, wireless debugging, pairing/port) with self-ticking from device state.
A22. `setup/Onboarding.kt:213-216` — `phoneReady = true` is set by local stepping/skipping; derive readiness from `DeviceAccess`.
A23. `setup/Onboarding.kt:276` — "Having trouble?" is a dead affordance; link it to troubleshooting/diagnostics.
A24. `setup/Onboarding.kt:146` — ModelSetupPage "Token usage" row has an empty `onClick {}`; open the real usage page.
A25. `settings/SettingsScreens.kt:261,291` — the Memory row counts app-level `MemoryStore` (never written) while the page uses `MemoryRuntime`; count from the real store.
A26. `settings/SettingsScreens.kt:286` — "Messaging channels · Not connected" is a hardcoded string; read real channel state.
A27. `settings/SettingsScreens.kt:487` — "This phone · free / Can do: Listen · Speak" is static; derive from real STT/TTS capability.
A28. `settings/SettingsScreens.kt:973` — Language row is inert and `state.language` changes nothing; build the picker + apply locale.
A29. `settings/SettingsScreens.kt:976-982` — Animations switch is `remember`-only; persist it and make animations obey it.
A30. `settings/SettingsScreens.kt:432` — dead condition `if (CATALOG.size > 8 || true)`.
A31. `settings/SettingsScreens.kt:963` — `luminanceDark() ? a.light : a.light` — identical branches; accent swatch must adapt to dark mode.
A32. `settings/SettingsScreens.kt:550-559` — vendor directory is a hardcoded 8-entry `Triple` list; drive it from the provider catalogue.
A33. `settings/SettingsScreens.kt:577-579` — "Sign in with an account" is passed as a vendor name and silently becomes an OpenAI-compatible endpoint; implement real account sign-in or remove the row.
A34. `settings/SettingsScreens.kt:338` — "Plugins · 0 plugins" hardcoded; read the plugin registry.
A35. `settings/SettingsScreens.kt:357`, `FeaturePages.kt:420-429` — the token tally is never incremented (`SettingsPrefs.addUsage()` has no caller); meter real usage.
A36. `settings/SettingsScreens.kt:1047-1056` — Licenses list is a hardcoded 5-entry literal; generate from real dependencies.
A37. `settings/FeaturePages.kt:151-163` — PLUGINS, RUNTIME, FOLDER, BACKUP, SHIZUKU, MESSAGING, ADVANCED_MODEL and the default branch each render one static `HonestPage` row; replace with the real pages (P206–P210, P136–P142, P219–P224, P99, P194–P199, P44–P46).
A38. `settings/FeaturePages.kt:116-117,383-398` — Image/Video model pickers persist a choice the text-only build never uses; make generation real (P216–P217) or remove the pages.
A39. `settings/FeaturePages.kt:433-443` — Voice catalog lists installed TTS engines but no TTS instance is ever created; instantiate and use TTS.
A40. `settings/FeaturePages.kt:123-137` — "Connect a computer" and "Developer options" only store a boolean ("Shiina has no pairing server", "No diagnostics are emitted"); implement P202/P232.
A41. `settings/ProviderStore.kt:26-28` — API keys are plaintext SharedPreferences while `KeyCipher` exists unused; move every secret to Keystore-encrypted storage with migration.
A42. `backup/PlainData.kt:19` — references an `BackupEngine` that does not exist; implement backup/export (P219–P223) or stop referencing it.
A43. `memory/EncryptedMemoryFile.kt:18,23` + `MemoryRuntime.kt:64,72,75` — "encrypted" memory/profile/task memory are written plaintext via `PlainData.codec` and are included in Android backup; encrypt for real and exclude from backup.
A44. `agents.md:109-131`, `README.md:6-8,38-45` — both still describe a starter with "simulated UI states", placeholder drawer pages and 1 app unit test; refresh after each milestone.
A45. `.verify/desk_test.py:3,144-164` — the only behaviour script targets one fixed IP and asserts the word "blue" against the mock conversation; replace with a real pipeline assertion + screenshots of live runs.

Verification gate for Part A: `grep -rn "mock\|fake\|stub\|simulat\|Placeholder\|seedConversation\|TODO\|FIXME"` in `app/src/main` and `core/src/main` returns only Compose `placeholder=` hint parameters, and a device walkthrough shows no static page.

---

## Part B — Mika feature parity (P1–P240)

### B1. Agent core engine in `:core` (P1–P32)

P1. `AgentLoop` + `AgentLoopPrep/Finish/Batch` — streaming model→tool→result turn loop with steering, confirmations, interruption (replaces `ChatLoopRunner`'s empty run spec).
P2. `TurnPolicy` — what one turn may do (tool batch, retry, stop, reply-only).
P3. `ModelCaller`, `ModelRetry`, `RetryingChatModel`, `Failover`, `RetryPolicy` — retries, fallback chain, stall fallback.
P4. `ModelRouter`, `ModelPool` — main / light / vision / decision role routing per surface.
P5. `ContextBuilder`, `ContextCompressor`, `ContextLimits`, `ContextRecovery`, `HistoryPruner`, `CompactionPolicy`, `TokenEstimate`.
P6. `SystemPrompt` + `prompts/system/{identity,principles,group_owner,group_member}.md`, copied verbatim.
P7. `Prompts` loader with `{{var}}` substitution + `PromptVersion`.
P8. `PersonaPrompt` / `PersonaStyle` / persona layers + `PersonaStore` (`Route.Persona`).
P9. Prompt asset tree `prompts/{tools,entries,capabilities,roles,feedback}` — one file per tool group.
P10. `BatchRunner` / `do_steps` multi-step plan with mixed-surface guard.
P11. `EachRunner` / `do_each` cursor + loop detection.
P12. `OutcomeJudge`, `AnswerReview`, `BeforeAccept`, `Verifier`, `Grounding`, `EvidenceLedger`, `AnswerSources`.
P13. `StopRules`, `StopSummary`, `StuckAdvice`, `FailureCode`, `InterruptedReply` (the "continue" wrap-up).
P14. `TaskStages`, `TaskProgress`, `TaskState`, `UserWords`, `UserExchange`, `UserScreenTurns`, `QuoteMessage`, `ReplyLanguage`.
P15. `UsageMeter`, `MeteredModel`, `ConversationUsage` + per-conversation token budget.
P16. `SpeedFlags`, `NoticePolicy`, `NoticeTurn`.
P17. `LearnGate`, `GuideRecommender`, `RouteReplay`, `RecordOrder`, `ScreenElementTable`.
P18. `LeakedToolCall` / `LeakedToolMarkup` / `SingleToolCall` repair so markup never leaks into chat.
P19. Attachment + generated media plumbing: `AttachedPage`, `AttachmentLines`, `GeneratedAudio/Photo/Video`.
P20. `ActionExecutor`, `ActionOutcome`, `Approval`, `ConfirmDecision`, `RiskJudge`, `ActionRecorder`, `ActivityRecord`, `FollowUp`, `OutwardPacing`.
P21. Safety gates: `ConfirmationGate`, `Irreversible`, `IrreversibleDetector`, `ScreenRecoveryRequired`, `TargetAppRestoreFailed`.
P22. Guards: `OffScreenGuard`, `OperationGuards`, `GuardRules`, `Fingerprints`, `JsSource`.
P23. Run plumbing: `RunContracts`, `RunStore`, `RunEventBus`, `RunHandle`, `RunInbox`, `Outbox`, `ResourceScope`.
P24. Task service stack: `TaskService`, `TaskRun`, `TaskRegistry`, `TaskRunControl`, `TaskCenterState` (foreground service).
P25. Staged pipeline: `RunPrepStages`, `RunPhoneStage`, `RunToolStage`, `RunAgentStage`, `RunTeardown`, `RunAssembly`, `RunRecovery`, `RunLearning`.
P26. `ResourceScheduler`, `PhoneSeats`, `ParallelCapability`, `SeatWaitCopy` — background-screen seats, queueing, deadlock detection.
P27. `SteerCoordinator` + `SteerSignal`/`Interaction` — add/correct/stop mid-run, progress answers from real state.
P28. `ChildRuns` / `SpawnAgent` — subagents with isolated capabilities.
P29. `ManualControl` + `takeover/*` — hand the phone to the user and back, then re-check.
P30. `TriggerRuntime`, `LocalScheduleAdmin`, `FileTriggerStore`, `DeviceStateWatcher` + core `trigger/*`.
P31. `ResultDelivery`, `FollowUpQueue`, `TaskNotifications`, `ConfirmationNotifier`, `TaskChip`.
P32. `KeepAwake`, `AppMuter`, `AppsAfterTaskEnd`, `ScreenControl`, `TaskUnlockPolicy`, `TaskRelock` + `EvalHooks`.

### B2. Models, providers, routing (P33–P49)

P33. OpenAI-compatible chat client (streaming, tool calls, reasoning options).
P34. Responses-API client.
P35. Anthropic client.
P36. Gemini client.
P37. Account sign-in (ChatGPT / xAI / OpenRouter) incl. OAuth device-code flows.
P38. Decision model (small model for route/notice/decision prompts) + `ModelSubPage.Decision` settings.
P39. Model groups: sequential / rotate-by-conversation / fastest-recently, keep-one-per-conversation, capability filters (tools for main, vision for vision) + group editor.
P40. Model catalogue + facts + capability tables + refresh tooling.
P41. Key pools and rotation, multiple keys per provider, encrypted at rest (see A41).
P42. Provider store, presets, types, persistence, per-provider detail page (keys, models, roles, base URL, rename, delete).
P43. Per-surface + per-conversation model choice (`CurrentModelAllowance`, `ConversationSettings`, `TaskModelSnapshot`, `AllowanceRoute`).
P44. Image model clients: OpenAI images, Gemini image, vendor images.
P45. TTS model clients: OpenAI speech, Gemini TTS.
P46. Video model clients: OpenAI videos, Ark Seedance, async polling + progress.
P47. HTTP/SSE core: `ModelHttp`, `SseFramer`, `SseStallWatch`, `CircuitBreaker`, `ClientHeaders`, access-error mapping.
P48. Network proxy applied to models, browser, sandbox and updates.
P49. Web search providers (Exa/Jina/Ollama/Searxng/You/DeepSeek/Google grounding) + `WebFetch`/`DirectFetch`/`HtmlReader`.

### B3. Chat, composer, task cards (P50–P74)

P50. `ChatScreen` root rendering a real transcript from the conversation store (no seeded messages).
P51. `Composer` — glass bar, send/stop, ＋, hold-to-talk, quote strip.
P52. `ChatPlusSheet` + `PlusPhotosPage` + `PlusSkillsPage` + `PlusReusePage` (saved tasks).
P53. `ChatMoreMenu` — new chat, voice records, tasks in this chat, voice settings, export.
P54. `DeskTasksSheet` — every task dispatched in this conversation.
P55. `MessageMenu` — copy, quote, select text, branch, retry.
P56. `QuoteChip` + `EditMessageBanner` + withdraw/edit a pending message (with quote restore).
P57. `ConversationUsageSheet` — real token/usage/allowance.
P58. `ThinkingLevelDialog` — reasoning effort, applies to the next task only.
P59. `MainModelSheet` + `MainModelChip` — per-conversation model override.
P60. `AgentPip` / `PipWindow` / `ClosedPip` — draggable live view of the background screen with hide + orange "needs you" state.
P61. `InteractiveOperationScreen` — full-screen touch/type overlay after takeover.
P62. `SourceScreen` — answer sources: screenshots (tap to zoom) and transcript excerpts.
P63. `ChatSearch` — conversation search field + results in the drawer.
P64. `ChatEmptyState` + `IdeaLibrary`/`EmptyIdeas` — greeting by hour, rotating per-app examples, nebula dims while typing.
P65. `FollowUpBar` — queued / steering follow-ups above the composer.
P66. `KeptPageRow` — web page kept open by a task.
P67. `ScreenMessage` — screenshot bubble with app + time + note.
P68. `ChatAttachments` / `AttachTray` — up to 9 files, 200 MiB each, downscale/convert on send.
P69. `ChatCards` — `NeedCard`, `StatusCard`, `FileCards`, `GeneratedAudioCards`, `GeneratedVideoCards`.
P70. `ChatEvidence` — "sources" capsule under an answer.
P71. `DeskTaskCard` / `DeskPill` — task card + "working" pill with collapsed/expanded steps, elapsed per step, stop, view process.
P72. Markdown rendering of replies (headings, lists, tables, code, links) with selectable text.
P73. In-chat confirmation cards: tap an option, "Allow this once" / "Refuse", "Allow for this task" (non-money), "I'll handle it" → "Done".
P74. Task detail navigation: "See process" → `RunTimelineScreen`, per-step screenshots/inputs/outcomes, live update while running.

### B4. Drawer, conversations, projects (P75–P86)

P75. `ChatWithDrawer` host + `ChatDrawer` + drawer motion (translate/scale) + drawer↔page wiring.
P76. `DrawerNavList` — reorderable feature list with "more" divider + expanded/order prefs.
P77. `DrawerGlass` bottom bar — search field + settings button with red dot.
P78. `ProjectsHeader` / `ProjectGroupHeader` — projects section with expandable groups + persisted project model.
P79. `ProjectNameDialog`, `ProjectEnvDialog`, `DeleteProjectDialog`.
P80. `ConversationMenu` / `ProjectMenu` / `LongPressMenu` — pin, rename, delete, branch/resend, lifted-row menu.
P81. `ConversationEntry` / `ConversationRowContent` — icon, title, time, pins, selection state.
P82. `SelectBar` + archive/delete status + undo bars.
P83. `UpdateButton`, `SettingsButton`, `NewChatButton` header actions.
P84. Archive view: header, entries, empty state, undo.
P85. Rename / delete / bulk-delete dialogs with running-task warnings.
P86. `ConversationStore` + codec + `ConversationSearch` + `ConversationBrancher` + `ConversationTitler` + `ConversationDeleter` + `PersonalHistoryImport`.

### B5. Saved tasks (P87–P92)

P87. `RecommendedTasksScreen` — list, edit, reorder, enable; drawer + settings entries. [x] (wave 10A: `SavedTasksRoot` in tasks/SavedTasks.kt; drawer "Saved tasks" + Settings "Saved tasks" both push Route.SavedTasks; enable toggle, up/down reorder, edit/delete via SavedTaskStore)
P88. `RecommendedTaskDialog` — create/edit title + instructions. [x] (wave 10A: `SavedTaskEditorDialog` — title + instructions + Insert-a-blank helper appending `{{name}}` at cursor; saves via SavedTaskStore)
P89. "Save as task" from a message long-press. [x] (wave 10A: MessageLongPress menu item, user-only + non-blank gate → `SaveAsTaskDialog` → SavedTaskStore.upsert)
P90. Blanks-to-fill engine: cursor placement, naming, up to 12 distinct fields, repeated names share one value, values never mutate the task. [x] (wave 10A: `BlanksEngine` — parse/fill-or-nothing/cursorOffsetForField/templateCursorForField/plain; pure, no I/O)
P91. `TaskFillDialog` — ask for values before filling; cancel leaves composer untouched; replacing existing text asks first. [x] (wave 10A: `TaskFillDialog` returns text only via onFill; ChatScreen pendingReplace confirm — "Replace current draft?" — before overwriting a non-empty draft; cancel leaves draft untouched)
P92. ＋ panel "Saved tasks" page — fills the current composer for editing. [x] (wave 10A: PlusSheet "Saved tasks" row → enabled-only sub-page; blanked tasks open TaskFillDialog first; never sends)

### B6. Phone control, setup, permissions (P93–P104)

P93. `PhoneSetupScreen` — 6-step wizard, self-ticking steps, current-step highlight, redo a ticked step, "It's on, next" escape.
P94. Mika-driven pairing — enable Developer options, USB debugging and Wireless debugging, open the pairing window, read the code, pair.
P95. Pairing code via notification — accepts spaces/dashes/full-width, up to three re-prompts, preflight notification permission + pop-on-screen.
P96. Port discovery (last port, system port, announced port, 10s local scan) + manual port + connecting/error states with cause guessing.
P97. USB computer start card — `adb tcpip 5555` + `usb-start.sh`, copy button, self-restart after "Always allow".
P98. Root path — detect `su`, start helper as root, "Allow Shiina to run root commands", `RootScreen`.
P99. Shizuku path — start helper via Shizuku, "prefer Shizuku", "don't turn on wireless debugging".
P100. Wireless-debugging auto-on + "always allow on this network".
P101. Accessibility service — manifest service, enable flow, "Allow restricted settings" path, splash-ad skipping.
[x] P102. Compatibility self-check + report (pass/partial/failed/skipped) + copy diagnostics + GitHub issue link.
[x] P103. `PhoneOpsScreen` — all phone-control config in one page (pace, skip ads, auto-unlock credential, screen-off group, recovery).
[x] P104. `AppAccessScreen` (block/allow list) + `AppPaceScreen` (global pace + per-app overrides) + `ScreenOffSetup` readiness rows.

### B7. Tool surface (P105–P122)

P105. `ToolRegistry`, `ToolDef`, `ToolDispatcher`, `ToolSchema`, `Args`, `ToolContext`, `ToolResults`, `OutputClip`, `EvidenceLog`, `StepTimer`.
P106. Tool groups, `SurfaceLayer`, `SubActions`, `ActionPass` — collapsed group entries that expand on first use.
P107. `LegacyNames` + rename/move/retire table.
P108. `RunAssembler` / `TaskTools` / `DeskToolIndex` capability assembly (today `RunSpec(capabilities = emptySet())` + `NoOpScreenPort` — `ChatLoopRunner.kt:93-100,247`).
P109. Screen-tool framework `<surface>_<verb>`: `observe`, `list_elements`, `screenshot`, `describe`, `find_visually`, `tap`, `scroll`, `swipe`, `type_text`, `clear_text`, `back`, `press_key`, `wait`.
[x] P110. Phone app tools: `launch_app`, `list_apps`, `ask_app_ai`, `take_user_app`, `present_to_user`, `system_command`, `diagnose`, `collect`, `extract`, `query`, `run`, `dialog`, `gesture`, `event`, `app_after_task`, `task_recovery`.
[x] P111. Phone share tools: `share_text`, `share_image`, `share_video`, `share_audio`, `open_link`.
[x] P112. Alarms/calendar tools: `set_alarm`, `set_timer`, `show_alarms`, `set_wheel`, `add_calendar_event`, `calendar_bulk_insert`.
[x] P113. Web tools: `navigate`, `read_page`, `interact`, `evaluate_js`, `script`, `run_site_command`, `tabs`, `fetch`, `downloads`, `upload`, `files`, `keep_open`, `site_mode`, `test`, `diagnose`, `wait_for`, `search`, `capture`.
[x] P114. Sandbox tool group (13 tools: run python/node/shell, read/write files, list dir, etc.) + the `mika` CLI asset.
[x] P115. General tools (~19: ask user, do_steps, do_each, wait, notify, clipboard, memory ops…).
[x] P116. Self tools (~12): open Settings / Browser / Memory / Plans / Files / a report / image / PDF in the viewer, notification, clipboard, visible browser link, sign-in-for-Shiina page.
[x] P117. Audio/image/video/transcribe tools: `speak`, image generate, video generate, transcribe.
[x] P118. Mini-app tools (list/query/run/authoring/open/save/import).
[x] P119. Device-file + granted-folder tools.
P120. `channel_send_owner` — push results to the bound channel.
P121. Plugin tools `plugin_<id>_<name>` + prompt hooks.
P122. MCP tools `mcp_<server>_<tool>` + `resource_read` + `prompt_get` + failure mapping.

### B8. Phone data (P123–P127)

[x] P123. Direct read/write: SMS (incl. verification codes), call log, contacts, calendar, health, photos, files.
[x] P124. Toggles and system: Wi-Fi, Bluetooth, mobile data, Do Not Disturb, location, screen time, system settings.
[x] P125. App management: force stop, clear data, disable, uninstall (behind confirmation).
[x] P126. Send SMS, record system audio, notification read, clipboard.
[x] P127. `PhoneDataAutoGrant` one-go grant through the helper + fallback to operating the app when a permission cannot be granted.

### B9. Browser (P128–P135)

P128. `BrowserScreen` shell — tabs, toolbar, address editor, login banner, per-page permission/app-link dialogs.
P129. `BrowserStart` — search field, frequent sites, recent, bookmarks, engine picker.
P130. Page sheets: more, bookmarks (+rename), tabs, history, clear data, find bar, downloads (+open/share).
P131. WebView host + devtools/CDP automation port so the web tool family drives real pages.
[x] P132. Persistent logins/session shared between the user's browsing and agent browsing.
[x] P133. Ask-about-this-page: overlay, ask bar, page panel, page task card, paused banner.
[x] P134. Pacing per site + anti-bot detection and handoff, desktop mode default.
[x] P135. Downloads/uploads + file save locations.

### B10. Files, workspace, terminal, viewer (P136–P142)

P136. `FileLibraryScreen` + top/batch bars — filters by name/conversation/source/type, multi-select, add-to-draft, share.
P137. `DeviceFileBrowser` dialog/screen.
P138. Linux sandbox runtime — python/node/shell per conversation workspace, arm64 detection + "not supported" state, online toggle, quota, clear workspace.
P139. Terminal — `TerminalScreen` (xterm asset + extra keys) + `TerminalActivity`, scoped to a conversation workspace.
P140. `FileViewerScreen` — markdown/text/HTML/PDF/image + find bar + zoom + `FileViewerActivity`.
P141. Share-in drafts — up to 9 files, 200 MiB, draft per conversation.
P142. Media export/share — save image/audio/video to gallery or Download/Shiina, `ShareFileExporter`.

### B11. Memory, skills, knowledge (P143–P150)

P143. Encrypted memory store + `MemoryScreen` (About you / Preferences / Ways of doing things) + `EditDialog` + per-item delete.
P144. Task memory — short summary per finished job, looked up on "do it like last time", not listed in the memory page.
P145. `SkillsScreen` + `SkillsSection` — view, enable/pause, edit full text, share text/zip, restore previous version, delete, check updates.
P146. Auto-learned skills: trial → regular when it works, off when it keeps failing; "write this down" saves a skill.
P147. `SkillImportScreen` (GitHub/repo/SKILL.md/zip/text/local file or folder) + `SkillReadingView`.
P148. Teach Shiina — `TeachScreen` capture-once flow that turns a demo into a skill.
P149. Knowledge base — app/site usage knowledge files, learned notes and tap routes, `LearnGate`/`GuideRecommender` consumption.
P150. Memory import requests + counts wired to the real store (see A25).

### B12. Voice (P151–P160)

P151. STT via system `SpeechRecognizer` with live partial results and graceful fallback.
P152. On-device voice packs (sherpa-onnx): download, import, delete, use offline.
P153. Vendor STT models (Doubao, FunASR, others) + `SpeechModelScreen` live rows + language picker.
P154. Composer hold-to-talk overlay: heard text, "Listening" card, slide up to send, slide further to cancel.
P155. Capsule hold-to-talk (send straight, "Edit" drop target, disabled switch).
P156. TTS engine + `VoiceModelScreen` + `SystemTtsRows` + `VoicePickerSheet` + per-voice params.
P157. Read replies aloud — "Allow Shiina to speak", "Read every answer aloud" (off by default).
P158. `VoiceServicesScreen` + `VoiceCatalogScreen` custom services + `VoiceFallbackSection`.
P159. `VoiceCallPage` in-app voice conversation + `VoiceCallBar` + `VoiceCallBall` + `CallRecordsSheet`.
P160. `RealtimeVoiceScreen` config for realtime speech services.

### B13. AI phone calls (P161–P170)

[x] P161. `InCallService` + telecom access + incoming call interception + call state.
[x] P162. `CallSettingsScreen` — Answer / Dial / History tabs + phone settings gear + setup checklist.
[x] P163. Answer policy — auto-answer unknown/listed/all/certain kinds, always-answer-myself list, number rules, wait time.
[x] P164. Outgoing AI call task screen — goal, questions, dial pad, SIM choice, review + dial.
[x] P165. Standard mode audio pipeline — PCM bridge, STT, chat model turn, TTS reply, DTMF, pacing.
[x] P166. Realtime mode — OpenAI Realtime and Volc protocols.
[x] P167. Call persona store + `CallPersonaScreen` + voice profiles + encrypted "what to call you"/details.
[x] P168. Call instructions store/screen + call templates store/screen (+ template row in Dial).
[x] P169. Call audio check + voice setup stage rows + recording player + audio conflict handling.
[x] P170. Call summary + follow-up message draft + call history with transcripts.

### B14. Floating capsule (P171–P180)

[x] P171. Overlay service + `CapsuleContent` states: dot, half circle, idle, working, orange "needs you", count.
[x] P172. `CapsuleArc` + `ArcLayout` — status entry, four swappable slots, Hide, tap-blank-to-close without leaking the tap.
[x] P173. Capsule shortcuts prefs — drag to reorder, swap for New chat / Voice call / Teach / Open Shiina / a saved task, fixed top+bottom rows, hold-to-talk switch.
[x] P174. `CapsuleChatCard` + `CapsuleThread` + `CapsuleInputRow` + card actions.
[x] P175. `CapsuleEdgeContent` handover strip ("hand it to you / don't do it / done") + `CapsuleCardFrames`.
[x] P176. `CapsuleSettingsScreen` (mode, opacity, card scale, fullscreen hiding) + `CapsuleEntriesScreen`.
P177. `RegionCaptureOverlay` — select region, mosaic, boxes, circles, arrows, text; nothing auto-sends.
P178. "Ask about this screen" — attach current screen (+region) to the card and send.
P179. Quick Settings tile, overlay + notification permissions, hide/restore lifecycle.
P180. Expanded chat preview — pinch resize, size + reset buttons.

### B15. Scheduled and conditional tasks (P181–P188)

[x] P181. `PlansScreen` — grouped on/off/one-time, per-row what/when/last result, run now, pause, copy, delete, menu.
[x] P182. `PlanEditorDialog` — what to do + when, plus More options (condition, time window, timezone, wait until idle, allow calling one number).
[x] P183. Time/date/timezone pickers, multiple local times per plan (e.g. `08:00, 12:30, 20:00`), first-run date + time wheels.
[x] P184. Condition engine — compare with last run, "at most once a day", "every time", equality/threshold checks.
[x] P185. Exact alarms, battery exemption, screen-off/locked readiness rows + "may not run on time" footer link.
[x] P186. Run history (last 10 runs with status) + catch-up after downtime.
[x] P187. Run in the original conversation and post the result back; editable from chat ("change its condition/reminder/recurrence").
[x] P188. Notifications for finished/failed/needs-you scheduled runs.

### B16. Notification reading (P189–P193)

[x] P189. `ProactiveScreen` switch + `ProactiveAppsScreen` per-app read/not-read checks, defaults (SMS app + messaging-category apps).
[x] P190. Notification listener + notification access grant via helper or system settings.
P191. Triage with the light model → flagged items on the capsule, tap → one message in a conversation.
[x] P192. Encrypted notification text (≤2 days) + daily/weekly/monthly digests + "What Shiina has gathered" review/delete.
P193. Off-state cleanup (delete unhandled + stored text) and never-kept sensitive inference filters + `ProactiveDiagScreen`.

### B17. Messaging channels (P194–P199)

P194. Channel core — `Channel`, `ChannelGateway`, `ChannelCommands`, `ChannelText`, owner-only private chats.
P195. Telegram channel — bot token, private pairing, group policy escalation, images both ways.
P196. Discord channel — same shape, gateway socket.
P197. Slack channel — same shape, socket mode.
P198. WeChat channel — QR link, runtime, keep-alive service, image prep.
P199. Channel task parity — full task capability, "reply 1" approvals for calls/resets, results incl. screenshots back to the channel.

### B18. MCP, computer access, relay (P200–P205)

P200. MCP client — stdio, HTTP, legacy SSE, handshake, OAuth, presets, catalog.
[x] P201. `McpServersScreen` + list/connect/manage/custom screens + tool cards + delete dialog.
P202. Computer access — local HTTP server with token auth, USB ADB forwarding, direct Wi-Fi/private network opt-in, `McpScreen`/`ComputerAccessPage`.
P203. MCP server tools (`mika_run_task`, `mika_task_status`, `mika_wait_task`, `mika_answer`, `mika_steer_task`, `mika_cancel_task`, `mika_list_tasks`, `mika_upload_file`, `mika_download_file`, `mika_export_task`, device/call/mini-app tools) + `McpTaskLogScreen`.
[x] P204. Relay client + `RelaySection`/`RelayControls` pairing/status.
P205. CLI + Skill companion (own endpoints, documented install/update/remove).

### B19. Plugins (P206–P210)

[x] P206. Plugin manifest, installer, registry, skills provider.
P207. `PluginScriptRunner` + `PluginPromptHook` + `PluginDisclosure` consent dialog (scripts run as Shiina).
[x] P208. `PluginsScreen` + `PluginDetail`.
[x] P209. `EnvVarSettingsScreen` + editor/delete dialogs, values hidden by default.
[x] P210. Plugin packaging tooling (zip build + tests) for third-party authors.

### B20. Mini apps (P211–P215)

[x] P211. Mini-app runtime — WebView host, per-app data store, schema, actions, chat record/query/undo.
[x] P212. `MiniAppsScreen` list + new/import + `MiniAppMarketScreen` + repo dialog.
[x] P213. `MiniAppImportScreen` + `.mikaapp` export/import without data by default.
[x] P214. `MiniAppLogSheet` (undo batches) + `MiniAppVersionsSheet` (version history/rollback).
[x] P215. `MiniAppFeedsSheet` data sources (scheduled / web condition / notification) + home-screen shortcut + capsule pin.

### B21. Image and video generation (P216–P218)

[x] P216. Image generation tool + result card + save to gallery/chat.
[x] P217. Video generation tool + async progress + playback + save.
[x] P218. Vision role routing so screenshots go to a vision-capable model, with per-group fallback.

### B22. Backup, export, storage (P219–P224)

[x] P219. `BackupEngine` + `BackupScreen` + `StorageSection` — export/import a backup, storage breakdown with clear actions.
[x] P220. Restore gate + boot restore receiver + backup/data-extraction rules.
[x] P221. `ExportConversationDialog` — tick messages, Markdown/JSON/HTML/PDF, include tool steps/attachments/screenshots/times/models, hide secrets always, optional PII hiding.
[x] P222. Export core — `ExportDocumentBuilder`, `ExportManifest`, `ExportPackage`, `ExportRedactor`, `ExportSource`, json + markdown writers.
[x] P223. `ExportPreviewDialog` + `HtmlPreview` + zip output + save-anywhere.
[x] P224. Report export (text/docx, copy, share) + `ReportExportMenu`.

### B23. Settings shell, pages, about, updates, i18n (P225–P232)

P225. Settings shell — status card, search index with deep links, `NavSlide` page transitions, proxy/focus dialogs, all sub-pages reachable and searchable.
P226. Settings home parity — models, capabilities, reach, identity/memory, interface, backup, advanced, about cards with live values.
P227. The 29 `SettingsPage` destinations, each fully real: Home, Advanced, AppAccess, PhoneOps, MessagingChannels, Wechat, Telegram, Discord, Slack, AppPace, Capsule, CapsuleEntries, Language, Recommendations, Sandbox, Plugins, EnvVars, SelfCheck, ComputerAccess, McpServers, Root, Developer, DeviceDirectories, RunStats, Proactive, ProactiveDiag, Backup, WebSearch, Permissions.
P228. Model sub-pages parity: Providers, ProviderDetail, AllModels, RolePick, Fallbacks, FallbackPick, Advanced, Groups, GroupEdit, Decision, AddProvider, SignIn, Context/Reasoning, Directory/vendor form.
P229. `AboutScreen` — version, update card, contact/project, license row; `UpdateSheet`, `ChangelogSheet`, `FeedbackSheet`, `GroupSheet`.
P230. APK updater — update check, mirrors, verified download, integrity, install + `UpdateReadyCapsule`.
P231. `UpdateMirrorsScreen` + mirror dialog.
P232. i18n — `strings.xml` for every user-facing string, `AppLanguage` + `ClockFormat`, locale picker, the 13 Mika locales as feasible, RTL (`ar`, `fa`) layout check.

### B24. Self-check, diagnostics, assistant role, cross-cutting (P233–P240)

P233. `SelfCheckScreen` + runner + report + "Report on GitHub" + copy diagnostics.
P234. Diagnostics — `MikaLog`-equivalent logging, crash guard/records, `DiagnosticsSheet`, `DeveloperOptionsScreen` switches.
P235. Assistant role — `VoiceInteractionService`, `RecognitionService`, `MikaAssistActivity`-equivalent panel so long-press-power opens Shiina with the current screen.
P236. Keystore encryption for every secret (provider keys, memory, task memory, call transcripts, personas, templates) + migration from plaintext.
P237. Permission set + manifest parity (SMS, call log, contacts, calendar, media, health, camera, audio, location, exact alarm, notifications, install packages, boot) with honest in-app explanations.
P238. Run records and traces — per-step record store, timeline, playback, OTLP export, `RunStatsScreen` aggregates.
[x] P239. Foreground service + keep-alive + restart resilience; battery/Doze behaviour documented and verified.
P240. Eval harness — scripted end-to-end runs, plus JVM tests for every new `:core` module and unit tests for new `:app` state holders.

---

## Suggested order (dependency-correct)

1. Part A in full — nothing else matters while mocks remain (A41/A43 first, they are secrets/storage).
2. B1 → B2 (engine + models) so chat stops being single-shot.
3. B7 + B6 + B8 (tools, phone control, phone data) — the first real "it does things" milestone.
4. B3, B4, B5, B14 (chat surface, drawer, saved tasks, capsule).
5. B9, B10, B15, B16 (browser, files/sandbox, scheduling, notifications).
6. B11, B12, B13 (memory/skills, voice, calls).
7. B17–B22 (channels, MCP, plugins, mini apps, media, backup).
8. B23, B24 (settings parity, about/updates/i18n, self-check, hardening).

## Per-item definition of done

- `:core` module logic Android-free with JVM tests; `:app` holds UI + state holders only.
- No hardcoded values, no `remember`-only toggles, no placeholder routes, no dead handlers on the touched screen.
- Strings in `res/values/strings.xml`; new dependency in `libs.versions.toml` only.
- `./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug` green, APK installed on `192.168.43.1:5555`, every state of the screen visited (empty/loading/error included) and screenshotted.
- `agents.md` §5 snapshot and this file updated with the item id.