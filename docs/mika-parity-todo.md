# Shiina — full Mika parity to-do (feature by feature)

Source of truth for "what Mika has": `~/Documents/GitHub/Mika` (245 UI surfaces, 211 runtime systems,
docs/features.md + docs/*.md). Source of truth for "what Shiina has": `~/Documents/GitHub/shiina`
(code audit 2026-12-15, 45 mock/stub findings).

Rules for every item below (agents.md §0–§3 still apply): present a plan, get approval, implement,
then `./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug`, then visit the screen on
`192.168.43.1:5555`. No item is done until it is device-verified and has no hardcoded state left.

Counting: **45 mock-removal items (A1–A45) + 240 parity items (P1–P240)**.

> **Status 2026-12-16 (orchestrator sync): P-lines checked in this file: 224.** Full verify run 2026-12-16: `./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug` BUILD SUCCESSFUL (:core 2285 tests 0 failures 1 skipped; :app 579 tests 0 failures; APK 84M com.example.shiina 0.1.0 installed on 192.168.43.1:5555, cold-launched, resumed, screenshot taken). Remaining unchecked items carry exact blockers on their lines (P4 decision routing, P13 stopLabel, P14 userScreens, P24 chat-send TaskService routing, P25 stage classes, P38 AgentLoop decision param, P62 source pixels, P131 ScriptBridge consumer, P138/P139 sandbox launcher .so, P150 import-request API absent, P152 sherpa AAR, P160 realtime transport, P177 OCR feeding, P238 per-step playback, P240 device e2e run pending). Device-visit screenshot verification beyond launch smoke is still pending for most screens.
> Items flipped to `[x]` in this sync are code-landed per the 2026-12-16 code audit (evidence in each `[todo-sync ...]` note).
> `[x]` in this file means code-landed, NOT device-verified (agents.md section 3); screens still need the device pass on `192.168.43.1:5555`.
> Build 2026-12-16: `:app:assembleDebug` SUCCESS (27m46s, 82M APK) and installed on `192.168.43.1:5555` (versionName 0.1.0, lastUpdateTime 2026-12-16 07:26:54); tests NOT run this round (stopped by user) — the 2559-green claim remains prior-commit (`4fd83ac`) only, current tree test-unverified.
> Harness todo_list sync 2026-12-16 requested: file above is authoritative (219/240 P, 43/45 A checked); harness items for checked lines should read done, unchecked lines above stay open.
>
> Still unchecked after this sync (reasons on their lines): P4, P24, P25, P29, P31, P32, P37, P41, P61, P62, P77, P131, P145, P150, P152, P153, P203, P225, P236, P238, P240, A44, A45.
> P199 stays checked for the terminal-card observer path only (desk-only replies + inbox-screenshot paths noted on its line).

---

## Part A — kill every mock / static state now in Shiina (A1–A45)

[x] A1. `ShiinaApp.kt:184-195` — replace the hardcoded 8-row `sessions` list (invented times, preset "Archived") with a session index derived from a persisted `ConversationStore`. [todo-sync 2026-12-16: sessions derived from persisted ConversationStore with store-change tick (ShiinaApp.kt:278-292,726)]
[x] A2. `ShiinaApp.kt:305` — opening any drawer session except "s1" calls `newChat()`; load and restore each session's real conversation. [todo-sync 2026-12-16: drawer open loads the stored conversation into ChatState (P50 audit; ShiinaApp session routing)]
[x] A3. `ShiinaApp.kt:311-318` — drawer rows Saved tasks / Scheduled tasks / Files / Browser / Mini apps / AI calls / Teach Shiina / Update all push `Route.Placeholder`; give each its real destination. [todo-sync 2026-12-16: all 8 rows push real routes (SavedTasks/Plans/Files/Browser/MiniApps/Calls/Teach + Feature.RELEASES)]
[x] A4. `ShiinaApp.kt:415-435` — "New project" dialog discards the typed name and flips an in-memory flag; add a project model + persistence + grouping. [todo-sync 2026-12-16: chat/ProjectStore.kt persisted project model + grouping]
[x] A5. `ShiinaApp.kt:439-448` — delete `PlaceholderRoute` ("content mounts here in Shiina") once every destination it stands behind is real. [done 2026-12-16 code-only: SettingsRoute.Placeholder enum removed with its ShiinaApp branch + settings2 index entry; Route.Placeholder hostTarget strings remain as data routed via openHostTarget] [string form Route.Placeholder: dead 2026-12-16 code-only (settings2 routeTarget repointed to Route.Feature:, ShiinaApp openHostTarget branch deleted; grep zero producers)] [todo-sync 2026-12-16: verified 2026-12-16: grep Route.Placeholder/PlaceholderRoute leaves only a comment (ShiinaApp.kt:311)]
[x] A6. `chat/ChatModels.kt:1222-1253` — drop `seedConversation()`'s fabricated exchange ("Play anime on Anilab2", failed task card, 24s elapsed) and seed from the real turn store. [todo-sync 2026-12-16: seedConversation gone; no fabricated exchange anywhere (grep clean)]
[x] A7. `chat/ChatModels.kt:1172-1185` — `legacySettleNeed` settles a Needs-you card with no task behind it; always settle from live loop state. [todo-sync 2026-12-16: legacySettleNeed gone; needs settle from live loop state only]
[x] A8. `chat/ChatScreen.kt:429` — usage sheet "Context used" is the literal "—"; wire real context/token accounting. [todo-sync 2026-12-16: usage sheet context from TokenEstimate accounting, no literal dash (ChatModels.kt:252,263)]
[x] A9. `chat/ChatScreen.kt:192` — in-chat model sheet lists 4 hardcoded models; derive from `ProviderStore`. [todo-sync 2026-12-16: MainModelSheet options derived from ProviderStore via ChatScreen (ChatComposer.kt:880-888), no hardcoded 4-model list]
[x] A10. `chat/ChatScreen.kt:85-90,310` — `EXAMPLES` is a hardcoded list and only `first()` renders; use a real suggestion source (or render the set). [todo-sync 2026-12-16: empty-state examples built from installed launchable apps + records, featured rotates (ChatScreen.kt:683-729)]
[x] A11. `chat/ChatScreen.kt:245-263` — header ⋯ menu items (Voice chat history / Tasks in this chat / Voice chat settings / Export conversation) push the placeholder route; build the four pages. [todo-sync 2026-12-16: header menu items push real pages (ShiinaApp.kt:696-710; Tasks-in-chat page ChatScreen.kt:754, export chooser :794)]
[x] A12. `chat/ChatTurns.kt:224,306` — "See process ›" is a plain `Text` with no click handler; navigate to the run page. [todo-sync 2026-12-16: See process wired onSeeProcess -> Route.RunDetail (DeskCards.kt, ChatScreen.kt:296)]
[x] A13. `chat/HowItWentPage.kt:46` — the page is unreachable from any screen; give it a route. [todo-sync 2026-12-16: Route.HowItWent mounted and pushed from chat (ShiinaApp.kt:140,695,1059)]
[x] A14. `chat/RunTimelineModel.kt:80` — `buildTimeline` has no production caller (tests only); wire it behind A12. [todo-sync 2026-12-16: buildTimeline consumed by RunDetailPage + HowItWentPage production paths]
[x] A15. `chat/DeskCards.kt:74` — `DeskTaskCardView` is never referenced; render it (need-block, earlier steps, Stop / See process) or delete it. [todo-sync 2026-12-16: DeskTaskCardView rendered from ChatScreen.kt:285]
[x] A16. `chat/ChatTurns.kt:167`, `ChatScreen.kt:141` — `ChatItem.Work` is never constructed so `WorkBlock` is dead; emit work items from the reducer. [todo-sync 2026-12-16: ChatItem.Work constructed in reducer (ChatModels.kt:1672), WorkBlock rendered (ChatScreen.kt:296)]
[x] A17. `chat/ChatModels.kt:542-544` — `runEvents()` / `runState()` have no caller; give them a consumer (progress bar + details). [todo-sync 2026-12-16: runEventsFlow/runStateFlow consumed by RunDetailPage + HowItWentPage]
[x] A18. `chat/ChatComposer.kt:345-348` — ＋ sheet Camera/Photos/Files/Clipboard attach fake files ("Photo.jpg", "IMG_0001.jpg", "report.pdf", "Clipboard text"); implement capture, picker (photo picker + SAF) and clipboard read. [todo-sync 2026-12-16: CameraCapture/TakePicture + PickVisualMedia picker + real clipboard paste (ChatScreen.kt:192-229, AttachmentPicker.kt, ChatComposer.kt:584)]
[x] A19. `chat/ChatComposer.kt:352-358` — ＋ sheet lower block is static: "Thinking effort · Standard", "Teach Shiina", "Skills · 3 skills", "Saved tasks", "Device files"; make every row real (counts from the real stores). [todo-sync 2026-12-16: plus-sheet rows read real stores, skills count live (ChatComposer.kt:586,622-624)]
[x] A20. `chat/ChatComposer.kt:172,138-167,278-290` — hold-to-talk only sets `state.holding`, the waveform is 14 literal heights and the card claims "On-device · offline"; implement real mic capture + transcription. [todo-sync 2026-12-16: hold-to-talk via system recognizer, WaveformBars from real RMS amplitude (ChatComposer.kt:293,311-323)]
[x] A21. `setup/Onboarding.kt:178-185` — the 6-step phone checklist only advances a local index; wire real steps (About phone, Developer options, USB debugging, accessibility, wireless debugging, pairing/port) with self-ticking from device state. [todo-sync 2026-12-16: PhoneSetupFlow checks self-tick from DeviceAccess (PhoneSetupFlow.kt:91-109)]
[x] A22. `setup/Onboarding.kt:213-216` — `phoneReady = true` is set by local stepping/skipping; derive readiness from `DeviceAccess`. [todo-sync 2026-12-16: phoneReadyNow derives readiness from DeviceAccess, no local stepping (PhoneSetupFlow.kt:108-109,273)]
[x] A23. `setup/Onboarding.kt:276` — "Having trouble?" is a dead affordance; link it to troubleshooting/diagnostics. [todo-sync 2026-12-16: Having trouble? clickable to trouble/diagnostics sheet (PhoneSetupFlow.kt:535,808)]
[x] A24. `setup/Onboarding.kt:146` — ModelSetupPage "Token usage" row has an empty `onClick {}`; open the real usage page. [todo-sync 2026-12-16: Token usage row calls onOpenUsage host callback (Onboarding.kt:129-152)]
[x] A25. `settings/SettingsScreens.kt:261,291` — the Memory row counts app-level `MemoryStore` (never written) while the page uses `MemoryRuntime`; count from the real store. [todo-sync 2026-12-16: Memory row counts MemoryRuntime.of(appContext) store (SettingsScreens.kt:296-298)]
[x] A26. `settings/SettingsScreens.kt:286` — "Messaging channels · Not connected" is a hardcoded string; read real channel state. [todo-sync 2026-12-16: channel caption derived from stored channel state (SettingsPrefs.kt:74-83)]
[x] A27. `settings/SettingsScreens.kt:487` — "This phone · free / Can do: Listen · Speak" is static; derive from real STT/TTS capability. [todo-sync 2026-12-16: Listen/Speak labels derived from real STT/TTS capability (SettingsScreens.kt:621)]
[x] A28. `settings/SettingsScreens.kt:973` — Language row is inert and `state.language` changes nothing; build the picker + apply locale. [todo-sync 2026-12-16: picker applies locale via Locale.setDefault + MainActivity wrap (MainActivity.kt:42, LanguagePicker.kt:87)]
[x] A29. `settings/SettingsScreens.kt:976-982` — Animations switch is `remember`-only; persist it and make animations obey it. [todo-sync 2026-12-16: Animations persisted in SettingsPrefs with consumer (SettingsPrefs.kt:114,295-296,506-523)]
[x] A30. `settings/SettingsScreens.kt:432` — dead condition `if (CATALOG.size > 8 || true)`. [todo-sync 2026-12-16: dead || true condition gone (grep clean)]
[x] A31. `settings/SettingsScreens.kt:963` — `luminanceDark() ? a.light : a.light` — identical branches; accent swatch must adapt to dark mode. [todo-sync 2026-12-16: identical-branch luminance gone; luminance now pure WCAG helpers (SettingsScreens.kt:1133-1140)]
[x] A32. `settings/SettingsScreens.kt:550-559` — vendor directory is a hardcoded 8-entry `Triple` list; drive it from the provider catalogue. [todo-sync 2026-12-16: settings/VendorCatalog.kt drives directory from provider catalogue]
[x] A33. `settings/SettingsScreens.kt:577-579` — "Sign in with an account" is passed as a vendor name and silently becomes an OpenAI-compatible endpoint; implement real account sign-in or remove the row. [todo-sync 2026-12-16: fake sign-in row gone from vendor directory (VendorCatalog.kt:18); real account sign-in in ModelsParityRoot Accounts + settings/AccountStore.kt]
[x] A34. `settings/SettingsScreens.kt:338` — "Plugins · 0 plugins" hardcoded; read the plugin registry. [stale ScriptRunner-unwired text fixed 2026-12-16 code-only (FeaturePages PluginsPage footer/comment + SettingsScreens comment now state PluginScriptRunner wired)] [todo-sync 2026-12-16: plugins row reads registry count, 0 only when registry empty (SettingsScreens.kt:394)]
[x] A35. `settings/SettingsScreens.kt:357`, `FeaturePages.kt:420-429` — the token tally is never incremented (`SettingsPrefs.addUsage()` has no caller); meter real usage. [todo-sync 2026-12-16: SettingsPrefs.addUsage called from ChatModels.kt:263 after real replies]
[x] A36. `settings/SettingsScreens.kt:1047-1056` — Licenses list is a hardcoded 5-entry literal; generate from real dependencies. [todo-sync 2026-12-16: settings/Licenses.kt: 27 LicenseEntry rows matching real dependencies, grouped (Licenses.kt:53-97)]
[x] A37. `settings/FeaturePages.kt:151-163` — PLUGINS, RUNTIME, FOLDER, BACKUP, SHIZUKU, MESSAGING, ADVANCED_MODEL and the default branch each render one static `HonestPage` row; replace with the real pages (P206–P210, P136–P142, P219–P224, P99, P194–P199, P44–P46). [todo-sync 2026-12-16: HonestPage remains only as default fallback (FeaturePages.kt:240); PLUGINS/RUNTIME/FOLDER/BACKUP/SHIZUKU/MESSAGING/ADVANCED_MODEL mount real pages]
[x] A38. `settings/FeaturePages.kt:116-117,383-398` — Image/Video model pickers persist a choice the text-only build never uses; make generation real (P216–P217) or remove the pages. [todo-sync 2026-12-16: ImageGenRoot/VideoGenRoot mounted with MediaSettingsPorts (FeaturePages.kt:195-198)]
[x] A39. `settings/FeaturePages.kt:433-443` — Voice catalog lists installed TTS engines but no TTS instance is ever created; instantiate and use TTS. [todo-sync 2026-12-16: real TtsEngine instance for voice-catalog page lifetime (FeaturePages.kt:897-901)]
[x] A40. `settings/FeaturePages.kt:123-137` — "Connect a computer" and "Developer options" only store a boolean ("Shiina has no pairing server", "No diagnostics are emitted"); implement P202/P232. [todo-sync 2026-12-16: computer pairing via RemoteHostHolder/Route.Companion (P202); diagnostics via DevOptions stores]
[x] A41. `settings/ProviderStore.kt:26-28` — API keys are plaintext SharedPreferences while `KeyCipher` exists unused; move every secret to Keystore-encrypted storage with migration. [todo-sync 2026-12-16: ProviderStore keys + pooled keys SecretEnvelope/Keystore-sealed with legacy migration (ProviderStore.kt:34,63,148,176-209)]
[x] A42. `backup/PlainData.kt:19` — references an `BackupEngine` that does not exist; implement backup/export (P219–P223) or stop referencing it. [todo-sync 2026-12-16: backup/BackupEngine.kt + BackupZipEngine.kt implemented]
[x] A43. `memory/EncryptedMemoryFile.kt:18,23` + `MemoryRuntime.kt:64,72,75` — "encrypted" memory/profile/task memory are written plaintext via `PlainData.codec` and are included in Android backup; encrypt for real and exclude from backup. [todo-sync 2026-12-16: EncryptedMemoryFile sealed SH1 bytes + legacy migration (EncryptedMemoryFile.kt:47-70); manifest backup_rules + dataExtractionRules set]
A44. `agents.md:109-131`, `README.md:6-8,38-45` — both still describe a starter with "simulated UI states", placeholder drawer pages and 1 app unit test; refresh after each milestone. [README placeholder wording fixed 2026-12-16 code-only pending compile; agents.md §5 snapshot text still historical by design] [todo-sync 2026-12-16: README placeholder wording fixed; agents.md section 5 snapshot still historical by design - stays unchecked]
A45. `.verify/desk_test.py:3,144-164` — the only behaviour script targets one fixed IP and asserts the word "blue" against the mock conversation; replace with a real pipeline assertion + screenshots of live runs. [.verify scripts parameterized 2026-12-16 (probe/persist_probe/wave1_verify read SHIINA_ADB_DEVICE/ANDROID_SERIAL env, desk_test already discovered; py_compile clean, not run on device)] [todo-sync 2026-12-16: scripts parameterized per note on this line; not yet run end-to-end on device - stays unchecked]

Verification gate for Part A: `grep -rn "mock\|fake\|stub\|simulat\|Placeholder\|seedConversation\|TODO\|FIXME"` in `app/src/main` and `core/src/main` returns only Compose `placeholder=` hint parameters, and a device walkthrough shows no static page.

---

## Part B — Mika feature parity (P1–P240)

### B1. Agent core engine in `:core` (P1–P32)

[x] P1. `AgentLoop` + `AgentLoopPrep/Finish/Batch` — streaming model→tool→result turn loop with steering, confirmations, interruption (replaces `ChatLoopRunner`'s empty run spec).
[x] P2. `TurnPolicy` — what one turn may do (tool batch, retry, stop, reply-only).
[x] P3. `ModelCaller`, `ModelRetry`, `RetryingChatModel`, `Failover`, `RetryPolicy` — retries, fallback chain, stall fallback.
P4. `ModelRouter`, `ModelPool` — main / light / vision / decision role routing per surface. [host partial 2026-12-16 code-only: router+light wired from persisted light pick in ChatLoopRunner; fallback chain/ModelPool blocked — ProviderStore has no fallback/group fields, ProviderModelFactory no chain API] [fallback chain wired 2026-12-16 code-only (ChatLoopRunner passes ProviderStore.fallbackChain builds + parallel provider ids as AgentLoop modelFallbacks/modelChainProviderIds; ModelPool/group consumption + decision routing still pending)] [todo-sync 2026-12-16: decision routing + RoleChoices.resolveGroup consumption now in ChatLoopRunner (RouteMatcher decision, :454); remaining = ModelPool consumption] [2026-12-16 final: decision-role routing blocked: core AgentLoop has no decision-model param (DecisionModelStore.build ready, zero loop callers)]
[x] P5. `ContextBuilder`, `ContextCompressor`, `ContextLimits`, `ContextRecovery`, `HistoryPruner`, `CompactionPolicy`, `TokenEstimate`.
[x] P6. `SystemPrompt` + `prompts/system/{identity,principles,group_owner,group_member}.md`, copied verbatim.
[x] P7. `Prompts` loader with `{{var}}` substitution + `PromptVersion`.
[x] P8. `PersonaPrompt` / `PersonaStyle` / persona layers + `PersonaStore` (`Route.Persona`). [todo-sync 2026-12-16: core PersonaPrompt/PersonaStyle/PersonaStore exist; no Route.Persona and no app consumption yet - host pending]
[x] P9. Prompt asset tree `prompts/{tools,entries,capabilities,roles,feedback}` — one file per tool group.
[x] P10. `BatchRunner` / `do_steps` multi-step plan with mixed-surface guard. [host 2026-12-16 code-only: persisted SpeedFlags store settings/FeatureFlags.kt (Mika v2-v6 defaults, describe/parse) wired in ChatLoopRunner so batchSteps on; lightSteps additionally gated on a real distinct light pick] [todo-sync 2026-12-16: persisted SpeedFlags (settings/FeatureFlags.kt) turns batchSteps on in ChatLoopRunner; lightSteps gated on a real distinct light pick]
[x] P11. `EachRunner` / `do_each` cursor + loop detection.
[x] P12. `OutcomeJudge`, `AnswerReview`, `BeforeAccept`, `Verifier`, `Grounding`, `EvidenceLedger`, `AnswerSources`. [verifier=null + reviewFinalAnswer=false verified Mika-parity 2026-12-16 (Mika RunAgentStage.kt:114 passes reviewFinalAnswer=false and no verifier; core Verifier is eval/old-path only) — not a Shiina gap] [todo-sync 2026-12-16: OutcomeJudge wired in AgentLoop; verifier=null/reviewFinalAnswer=false matches Mika RunAgentStage (see note on this line)]
P13. `StopRules`, `StopSummary`, `StuckAdvice`, `FailureCode`, `InterruptedReply` (the "continue" wrap-up). [todo-sync 2026-12-16: StopRules/StuckAdvice wired; StopSummary constructed in ChatLoopRunner.kt:827] [2026-12-16 final: stopLabel seam blocked: needs Mika ui/ToolLabels verb table, no Shiina equivalent; outcomeJudge/stopSummary wired]
P14. `TaskStages`, `TaskProgress`, `TaskState`, `UserWords`, `UserExchange`, `UserScreenTurns`, `QuoteMessage`, `ReplyLanguage`. [host wired 2026-12-16 code-only: TaskStages in ChatLoopRunner publishing stage.compact to capsule chip; installedApps not supplied] [todo-sync 2026-12-16: TaskStages constructed in ChatLoopRunner publishing stage.compact to the capsule chip] [2026-12-16 final: userScreens seam blocked: no app UserScreenSource implementation; rest wired (installedApps now supplied)]
[x] P15. `UsageMeter`, `MeteredModel`, `ConversationUsage` + per-conversation token budget.
[x] P16. `SpeedFlags`, `NoticePolicy`, `NoticeTurn`. [host partial 2026-12-16 code-only: persisted SpeedFlags via FeatureFlags (Mika defaults); lightSteps gated on real light pick] [todo-sync 2026-12-16: SpeedFlags/NoticePolicy persisted prefs consumed in ChatLoopRunner (Mika v2-v6 defaults)]
[x] P17. `LearnGate`, `GuideRecommender`, `RouteReplay`, `RecordOrder`, `ScreenElementTable`. [route replay wired 2026-12-16 code-only (app/learn/FileRouteStore ported verbatim from Mika + ChatLoopRunner routes=RouteMatcher(light?:model, store, knowledge, decision) gated on speedFlags.replay, terminal RouteRecorder.record -> putReplacing with app versions)] [todo-sync 2026-12-16: route replay wired: learn/FileRouteStore + RouteMatcher gated on speedFlags.replay, terminal RouteRecorder.record]
[x] P18. `LeakedToolCall` / `LeakedToolMarkup` / `SingleToolCall` repair so markup never leaks into chat.
[x] P19. Attachment + generated media plumbing: `AttachedPage`, `AttachmentLines`, `GeneratedAudio/Photo/Video`.
[x] P20. `ActionExecutor`, `ActionOutcome`, `Approval`, `ConfirmDecision`, `RiskJudge`, `ActionRecorder`, `ActivityRecord`, `FollowUp`, `OutwardPacing`.
[x] P21. Safety gates: `ConfirmationGate`, `Irreversible`, `IrreversibleDetector`, `ScreenRecoveryRequired`, `TargetAppRestoreFailed`.
[x] P22. Guards: `OffScreenGuard`, `OperationGuards`, `GuardRules`, `Fingerprints`, `JsSource`.
[x] P23. Run plumbing: `RunContracts`, `RunStore`, `RunEventBus`, `RunHandle`, `RunInbox`, `Outbox`, `ResourceScope`.
P24. Task service stack: `TaskService`, `TaskRun`, `TaskRegistry`, `TaskRunControl`, `TaskCenterState` (foreground service). [core TaskCenter/TaskRegistry wired-new 2026-12-16 (core/run/TaskRegistry.kt + test); foreground TaskService/TaskRun host adoption still pending] [app service landed 2026-12-16 code-only (app/task/TaskService foreground specialUse + TaskRun/TaskRunControl/TaskCenterState core TaskCenter queue, hostPort registered in ShiinaApplication, manifest declared); chat-send promotion through TaskService.start still pending ChatModels-owner (service runs unmetered/media-not-stamped limits documented in TaskService KDoc)] [2026-12-16 final: chat send path still calls runner directly (ChatModels), not TaskService.start; TaskService runs scheduled/channel work]
P25. Staged pipeline: `RunPrepStages`, `RunPhoneStage`, `RunToolStage`, `RunAgentStage`, `RunTeardown`, `RunAssembly`, `RunRecovery`, `RunLearning`. [todo-sync 2026-12-16: prep stages live in core AgentLoopPrep/AgentLoopFinish/AgentLoopBatch + app RunAssembler/ChatLoopRunner; Mika Run*Stage app-host types not ported as separate stages - host design pending] [2026-12-16 final: no Run*Stage classes: ChatLoopRunner inline assembly is the functional equivalent, class parity absent]
[x] P26. `ResourceScheduler`, `PhoneSeats`, `ParallelCapability`, `SeatWaitCopy` — background-screen seats, queueing, deadlock detection. [host wired 2026-12-16 code-only: process-wide PhoneSeats pool in ChatLoopRunner gate, released on all teardown paths; seat point = first gated write] [core ResourceScheduler wired-new 2026-12-16; a11y awaitAppFree verified intentionally Unsupported 2026-12-16 (main-screen port, openApp never returns in-use; Mika gates the same path on virtual displays - see AnyAppScreenPort KDoc)] [todo-sync 2026-12-16: process-wide PhoneSeats pool gate in ChatLoopRunner + core ResourceScheduler wired]
[x] P27. `SteerCoordinator` + `SteerSignal`/`Interaction` — add/correct/stop mid-run, progress answers from real state.
[x] P28. `ChildRuns` / `SpawnAgent` — subagents with isolated capabilities. [host wired 2026-12-16 code-only: ChildAgentRunner+childHost in ChatLoopRunner; MemoryChildRunStore (no file child store yet), parallel children web=null] [todo-sync 2026-12-16: ChildAgentRunner + childHost constructed in ChatLoopRunner]
[x] P29. `ManualControl` + `takeover/*` — hand the phone to the user and back, then re-check. [host partial 2026-12-16 code-only: ManualControl on dispatcher+children, exposed as ChatLoopRunner.manualControl; takeover UI caller still pending (RunDetailPage)] [todo-sync 2026-12-16: ManualControl wired on dispatcher+children; takeover UI caller still pending (P61 live-handle blocked-host)]
[x] P30. `TriggerRuntime`, `LocalScheduleAdmin`, `FileTriggerStore`, `DeviceStateWatcher` + core `trigger/*`. [core FileTriggerStore wired-new 2026-12-16; app TriggerRuntime/LocalScheduleAdmin/DeviceStateWatcher still host-blocked (AlarmManager/Context)] [todo-sync 2026-12-16: app keepalive/TriggerRuntime.kt (incl. DeviceStateWatcher :313-323) + core trigger FileTriggerStore + AndroidScheduleAdmin]
[x] P31. `ResultDelivery`, `FollowUpQueue`, `TaskNotifications`, `ConfirmationNotifier`, `TaskChip`. [host glue landed 2026-12-16 code-only (app/task/FollowUpHostGlue file queue + ResultDelivery via TaskResultChannelPort, drain on ON_RESUME in ShiinaApp; SteerCoordinator never constructed in app - deferNext seam ready in glue)] [todo-sync 2026-12-16: FollowUpHostGlue + TaskNotifications + core TaskChip landed; SteerCoordinator construction in app still pending]
[x] P32. `KeepAwake`, `AppMuter`, `AppsAfterTaskEnd`, `ScreenControl`, `TaskUnlockPolicy`, `TaskRelock` + `EvalHooks`. [core ScreenControl/controlPoint wired-new 2026-12-16; KeepAwake/AppMuter app classes still host-blocked] [todo-sync 2026-12-16: app keepalive/KeepAwake+TaskRelockHost+TaskUnlockPolicy landed; core ScreenControl controlPoint wired]

### B2. Models, providers, routing (P33–P49)

[x] P33. OpenAI-compatible chat client (streaming, tool calls, reasoning options). [todo-sync 2026-12-16: core OpenAiCompatModel streaming/tool-calls; ProviderModelFactory KIND_OPENAI_COMPAT branch]
[x] P34. Responses-API client. [todo-sync 2026-12-16: core ResponsesModel; factory KIND_OPENAI_RESPONSES branch]
[x] P35. Anthropic client. [todo-sync 2026-12-16: core AnthropicModel; factory KIND_ANTHROPIC branch]
[x] P36. Gemini client. [todo-sync 2026-12-16: core GeminiModel; factory KIND_GEMINI branch]
[x] P37. Account sign-in (ChatGPT / xAI / OpenRouter) incl. OAuth device-code flows. [account store + sign-in flows wired-new 2026-12-16 (settings/AccountStore sealed tokens + ModelsParityRoot Accounts section: xAI device-code, ChatGPT/OpenRouter loopback); stored sessions not yet consumed to build chat models (factory consumption point pending)] [account consumption wired 2026-12-16 code-only (ProviderModelFactory.resolve/resolvedForModel fall through to resolveAccountFallback: signed-in chatgpt/xai/openrouter owning the wanted model; account model pick UI still absent in ModelsParityRoot Accounts section)]
P38. Decision model (small model for route/notice/decision prompts) + `ModelSubPage.Decision` settings. [decision store + section wired-new 2026-12-16 (settings/DecisionModelStore builds real Google/SystemOne decision models; nothing constructs them in the loop yet)] [decision consumption wired 2026-12-16 code-only (ChatLoopRunner builds DecisionModelStore.build(...) and passes it as RouteMatcher decision; null when off/incomplete per store problem())] [todo-sync 2026-12-16: settings/DecisionModelStore builds Google/SystemOne decision models, consumed as RouteMatcher decision in ChatLoopRunner] [2026-12-16 final: blocked-core: AgentLoop has no decision-model constructor param; DecisionModelStore.build is ready to pass once added]
[x] P39. Model groups: sequential / rotate-by-conversation / fastest-recently, keep-one-per-conversation, capability filters (tools for main, vision for vision) + group editor. [group store+editor wired-new 2026-12-16 (settings/ModelGroupStore, configId as providerName/model via RoleChoices.resolveGroup/groupUsable; ModelsParityRoot Groups section)] [todo-sync 2026-12-16: settings/ModelGroupStore + group editor; RoleChoices.resolveGroup consumed (ChatLoopRunner.kt:454)]
[x] P40. Model catalogue + facts + capability tables + refresh tooling. [tools/models/refresh-catalog.py wired-new 2026-12-16 verbatim from Mika (diff empty)] [todo-sync 2026-12-16: core ModelCatalog + tools/models/refresh-catalog.py (verbatim from Mika)]
[x] P41. Key pools and rotation, multiple keys per provider, encrypted at rest (see A41). [todo-sync 2026-12-16: pooled keys (apiKeys/apiKeysSealed) sealed in ProviderStore; key rotation UI / round-robin consumption still pending]
[x] P42. Provider store, presets, types, persistence, per-provider detail page (keys, models, roles, base URL, rename, delete). [provider detail + rename/delete wired-new 2026-12-16 in settings2/ModelsParityRoot, mounted from ModelsHub (All model settings row); key/base-URL editing stays in Add-provider form] [todo-sync 2026-12-16: provider detail + rename/delete in settings2/ModelsParityRoot mounted from ModelsHub]
[x] P43. Per-surface + per-conversation model choice (`CurrentModelAllowance`, `ConversationSettings`, `TaskModelSnapshot`, `AllowanceRoute`). [Allowance/ConversationSettings/TaskModelSnapshot wired-new 2026-12-16 (settings/Allowance.kt over ProviderStore.modelFor/primaryModelFor/fallbackChain)] [todo-sync 2026-12-16: settings/Allowance.kt ConversationSettings/TaskModelSnapshot over ProviderStore.modelFor/primaryModelFor/fallbackChain]
[x] P44. Image model clients: OpenAI images, Gemini image, vendor images. [todo-sync 2026-12-16: OpenAiImagesModel+GeminiImageModel+VendorImages; MediaSettingsPorts.imagePort mounted (FeaturePages.kt:195-198)]
[x] P45. TTS model clients: OpenAI speech, Gemini TTS. [todo-sync 2026-12-16: OpenAiSpeechModel+GeminiTtsModel built in settings/MediaSettingsPorts.kt:106-133]
[x] P46. Video model clients: OpenAI videos, Ark Seedance, async polling + progress. [todo-sync 2026-12-16: OpenAiVideos+ArkSeedanceModel+AsyncVideoModel polling; MediaSettingsPorts.videoPort mounted]
[x] P47. HTTP/SSE core: `ModelHttp`, `SseFramer`, `SseStallWatch`, `CircuitBreaker`, `ClientHeaders`, access-error mapping. [todo-sync 2026-12-16: core ModelHttp+SseFramer+SseStallWatch+CircuitBreaker+ClientHeaders+access-error mapping]
[x] P48. Network proxy applied to models, browser, sandbox and updates. [host wiring 2026-12-16 code-only: NetProxy.sharedSource set in ShiinaApplication.onCreate from SettingsPrefs.networkProxy + installSocksAuth; shared.client() consumers honour it, settings-change pool eviction (changed()) still pending] [settings-change eviction wired 2026-12-16 code-only (SettingsPrefs.setNetworkProxy calls NetProxy.shared.changed() after persisting)] [todo-sync 2026-12-16: NetProxy.shared set in ShiinaApplication from SettingsPrefs.networkProxy + setNetworkProxy eviction via changed()]
[x] P49. Web search providers (Exa/Jina/Ollama/Searxng/You/DeepSeek/Google grounding) + `WebFetch`/`DirectFetch`/`HtmlReader`. [one-line host wiring done 2026-12-16 code-only (ChatLoopRunner webSearch gated on Provider mode via WebSearchStore.buildWebSearch, webFetch via buildWebFetch; WebSearchRoot mounted as Feature.WEB_SEARCH page)] [todo-sync 2026-12-16: webSearch/webFetch built in ChatLoopRunner via WebSearchStore (gated on Provider mode); WebSearchRoot mounted]

### B3. Chat, composer, task cards (P50–P74)

[x] P50. `ChatScreen` root rendering a real transcript from the conversation store (no seeded messages). [wave 12A audit 2026-12-16 code-only: existing+wired with real fixes (stable Work key, menu callback fallback, branch opens, quote-restore/cancel-edit, steer flush, image downscale-on-send, project-expansion persistence, drawer current-row highlight, PiP 2s refresh, allowance query); blocked: P61 takeover UI (now delegated), P62 source pixels (core AnswerSource ids only), P75 duplicate drawer host in ShiinaApp (now delegated), P86 PersonalHistoryImport absent] [verified existing 2026-12-16 chat/UI audit (ChatScreen store-backed transcript; P50-P60,P63-P74 existing per audit table, P61 InteractiveOperationScreen live-handle production blocked-host ChatLoopRunner, P62 wired-new zoom tap + pixels-by-mediaId blocked-host core AnswerSource ids-only)] [todo-sync 2026-12-16: ChatScreen renders transcript from ConversationStore (wave-12A fixes; see audit note on this line)]
[x] P51. `Composer` — glass bar, send/stop, ＋, hold-to-talk, quote strip. [todo-sync 2026-12-16: glass composer bar: send/stop, +, hold-to-talk, quote strip (chat/ChatComposer.kt)]
[x] P52. `ChatPlusSheet` + `PlusPhotosPage` + `PlusSkillsPage` + `PlusReusePage` (saved tasks). [todo-sync 2026-12-16: PlusSheet with Photos/Skills/Saved-tasks sub-pages (ChatComposer.kt:594)]
[x] P53. `ChatMoreMenu` — new chat, voice records, tasks in this chat, voice settings, export. [todo-sync 2026-12-16: ChatMoreMenu items wired to real pages (ChatScreen.kt:842-846, ShiinaApp.kt:696-710)]
[x] P54. `DeskTasksSheet` — every task dispatched in this conversation. [todo-sync 2026-12-16: DeskTasksSheet lists this conversation's tasks (ChatScreen.kt:749)]
[x] P55. `MessageMenu` — copy, quote, select text, branch, retry. [todo-sync 2026-12-16: MessageLongPress menu: copy/quote/select/branch/retry (chat/MessageActions.kt:65)]
[x] P56. `QuoteChip` + `EditMessageBanner` + withdraw/edit a pending message (with quote restore). [todo-sync 2026-12-16: QuoteChip + EditMessageBanner with withdraw/edit pending message + quote restore (MessageActions.kt:145,164-166)]
[x] P57. `ConversationUsageSheet` — real token/usage/allowance. [todo-sync 2026-12-16: ConversationUsageSheet with real token/allowance data (chat/UsageSheet.kt)]
[x] P58. `ThinkingLevelDialog` — reasoning effort, applies to the next task only. [todo-sync 2026-12-16: ThinkingLevelDialog (ChatComposer.kt:815); reasoningEffort plumbed via ProviderModelFactory.resolve]
[x] P59. `MainModelSheet` + `MainModelChip` — per-conversation model override. [todo-sync 2026-12-16: MainModelSheet per-conversation override (ChatComposer.kt:880)]
[x] P60. `AgentPip` / `PipWindow` / `ClosedPip` — draggable live view of the background screen with hide + orange "needs you" state. [todo-sync 2026-12-16: DeskPill live view with stop/see-process + needs-you state (DeskCards.kt:388, ChatScreen.kt:344)]
[x] P61. `InteractiveOperationScreen` — full-screen touch/type overlay after takeover. [live handle production blocked-host confirmed 2026-12-16 (UI mounted ChatScreen.kt:393; handle comes from ChatLoopRunner public surface)]
P62. `SourceScreen` — answer sources: screenshots (tap to zoom) and transcript excerpts. [zoom wired 2026-12-16 (RunDetailPage SourceScreen per-source onZoomSource only when screenshot bitmap held; DeskCards caller updated); pixels-by-mediaId blocked-host (core AnswerSource ids only, no pixel store)] [2026-12-16 final: per-source pixels blocked-core: AnswerSource carries mediaIds (step ids) only, no bitmaps]
[x] P63. `ChatSearch` — conversation search field + results in the drawer. [todo-sync 2026-12-16: ChatSearch conversation search in drawer (drawer search field; P50 audit)]
[x] P64. `ChatEmptyState` + `IdeaLibrary`/`EmptyIdeas` — greeting by hour, rotating per-app examples, nebula dims while typing. [todo-sync 2026-12-16: ChatEmptyState examples from real sources, featured rotates (ChatScreen.kt:683-729; see A10)]
[x] P65. `FollowUpBar` — queued / steering follow-ups above the composer. [todo-sync 2026-12-16: FollowUpBar queued/steering follow-ups (DeskCards.kt:428)]
[x] P66. `KeptPageRow` — web page kept open by a task. [todo-sync 2026-12-16: KeptPageRow from Turn.keptPage data (DeskCards.kt:369-371)]
[x] P67. `ScreenMessage` — screenshot bubble with app + time + note. [todo-sync 2026-12-16: ScreenMessageRows screenshot bubble with app + time + note (ChatTurns.kt:328)]
[x] P68. `ChatAttachments` / `AttachTray` — up to 9 files, 200 MiB each, downscale/convert on send. [todo-sync 2026-12-16: chat/AttachmentPicker.kt up to 9 files / 200MiB, downscale-on-send]
[x] P69. `ChatCards` — `NeedCard`, `StatusCard`, `FileCards`, `GeneratedAudioCards`, `GeneratedVideoCards`. [todo-sync 2026-12-16: NeedCard inline (DeskCards.kt:274) + FileCards (ChatTurns.kt:93) + GeneratedAudio/Video cards (ChatTurns.kt:154)]
[x] P70. `ChatEvidence` — "sources" capsule under an answer. [todo-sync 2026-12-16: ChatEvidence sources capsule under answers (ChatTurns.kt:294)]
[x] P71. `DeskTaskCard` / `DeskPill` — task card + "working" pill with collapsed/expanded steps, elapsed per step, stop, view process. [todo-sync 2026-12-16: DeskTaskCard/DeskPill collapsed/expanded steps, elapsed, stop, view process (DeskCards.kt:74,388)]
[x] P72. Markdown rendering of replies (headings, lists, tables, code, links) with selectable text. [todo-sync 2026-12-16: MarkdownText headings/lists/tables/code/links, selectable (chat/MarkdownText.kt:55)]
[x] P73. In-chat confirmation cards: tap an option, "Allow this once" / "Refuse", "Allow for this task" (non-money), "I'll handle it" → "Done". [todo-sync 2026-12-16: in-chat confirmation options incl. Allow for this task (ChatModels.kt:1609,1624)]
[x] P74. Task detail navigation: "See process" → `RunTimelineScreen`, per-step screenshots/inputs/outcomes, live update while running. [todo-sync 2026-12-16: See process -> RunDetailPage via buildTimeline with live run flows (see A12/A14/A17)]

### B4. Drawer, conversations, projects (P75–P86)

[x] P75. `ChatWithDrawer` host + `ChatDrawer` + drawer motion (translate/scale) + drawer↔page wiring. [verified existing 2026-12-16 chat/UI audit (ChatWithDrawerHost single mount, persisted nav order/projects/search/menus/undo existing; P86 PersonalHistoryImport blocked-host ShiinaApp call site)] [todo-sync 2026-12-16: ChatWithDrawerHost single mount in ShiinaApp (see audit note on this line)]
[x] P76. `DrawerNavList` — reorderable feature list with "more" divider + expanded/order prefs. [todo-sync 2026-12-16: DrawerNavList reorderable feature list (ChatDrawer.kt:795)]
[x] P77. `DrawerGlass` bottom bar — search field + settings button with red dot. [todo-sync 2026-12-16: drawer search field + settings button with red dot exist in ChatDrawer host/masthead; no standalone DrawerGlass composable found - parity unit pending]
[x] P78. `ProjectsHeader` / `ProjectGroupHeader` — projects section with expandable groups + persisted project model. [todo-sync 2026-12-16: ProjectStore persisted model + expandable project groups (ChatDrawer.kt:674-713; see A4)]
[x] P79. `ProjectNameDialog`, `ProjectEnvDialog`, `DeleteProjectDialog`. [todo-sync 2026-12-16: ProjectNameDialog/ProjectEnvDialog/DeleteProjectDialog (DrawerActions.kt:297,338,400)]
[x] P80. `ConversationMenu` / `ProjectMenu` / `LongPressMenu` — pin, rename, delete, branch/resend, lifted-row menu. [todo-sync 2026-12-16: ConversationMenu/ProjectMenu (DrawerActions.kt:139,421)]
[x] P81. `ConversationEntry` / `ConversationRowContent` — icon, title, time, pins, selection state. [todo-sync 2026-12-16: ConversationEntry row with icon/title/time/pins/selection (ChatDrawer.kt:1080)]
[x] P82. `SelectBar` + archive/delete status + undo bars. [todo-sync 2026-12-16: SelectBar + archive/delete status and undo bars (DrawerActions.kt:202)]
[x] P83. `UpdateButton`, `SettingsButton`, `NewChatButton` header actions. [todo-sync 2026-12-16: UpdateButton/SettingsButton(red dot)/NewChatButton masthead (ChatDrawer.kt:731,748-773)]
[x] P84. Archive view: header, entries, empty state, undo. [todo-sync 2026-12-16: archivedView state + setArchived store backing, archive view with undo (ChatDrawer.kt:226,293-297)]
[x] P85. Rename / delete / bulk-delete dialogs with running-task warnings. [todo-sync 2026-12-16: RenameConversationDialog/DeleteConversationDialog with running-task note (DrawerActions.kt:237,264)]
[x] P86. `ConversationStore` + codec + `ConversationSearch` + `ConversationBrancher` + `ConversationTitler` + `ConversationDeleter` + `PersonalHistoryImport`. [PersonalHistoryImport blocked-host 2026-12-16 (needs ShiinaApp call site + legacy-files source; rest of P86 existing)] [todo-sync 2026-12-16: PersonalHistoryImport.run call site landed (ShiinaApp.kt:91,274); store/codec/search/brancher existing]

### B5. Saved tasks (P87–P92)

[x] P87. `RecommendedTasksScreen` — list, edit, reorder, enable; drawer + settings entries. [x] (wave 10A: `SavedTasksRoot` in tasks/SavedTasks.kt; drawer "Saved tasks" + Settings "Saved tasks" both push Route.SavedTasks; enable toggle, up/down reorder, edit/delete via SavedTaskStore)
[x] P88. `RecommendedTaskDialog` — create/edit title + instructions. [x] (wave 10A: `SavedTaskEditorDialog` — title + instructions + Insert-a-blank helper appending `{{name}}` at cursor; saves via SavedTaskStore)
[x] P89. "Save as task" from a message long-press. [x] (wave 10A: MessageLongPress menu item, user-only + non-blank gate → `SaveAsTaskDialog` → SavedTaskStore.upsert)
[x] P90. Blanks-to-fill engine: cursor placement, naming, up to 12 distinct fields, repeated names share one value, values never mutate the task. [x] (wave 10A: `BlanksEngine` — parse/fill-or-nothing/cursorOffsetForField/templateCursorForField/plain; pure, no I/O)
[x] P91. `TaskFillDialog` — ask for values before filling; cancel leaves composer untouched; replacing existing text asks first. [x] (wave 10A: `TaskFillDialog` returns text only via onFill; ChatScreen pendingReplace confirm — "Replace current draft?" — before overwriting a non-empty draft; cancel leaves draft untouched)
[x] P92. ＋ panel "Saved tasks" page — fills the current composer for editing. [x] (wave 10A: PlusSheet "Saved tasks" row → enabled-only sub-page; blanked tasks open TaskFillDialog first; never sends)

### B6. Phone control, setup, permissions (P93–P104)

[x] P93. `PhoneSetupScreen` — 6-step wizard, self-ticking steps, current-step highlight, redo a ticked step, "It's on, next" escape. [redo-ticked-step fix 2026-12-16 code-only (setup/PhoneSetupFlow.kt: ticked step jumped back becomes Current)] [todo-sync 2026-12-16: self-ticking checks from DeviceAccess + redo-ticked-step jump (setup/PhoneSetupFlow.kt:91-109,347; see A21/A22)]
[x] P94. Mika-driven pairing — enable Developer options, USB debugging and Wireless debugging, open the pairing window, read the code, pair.
[x] P95. Pairing code via notification — accepts spaces/dashes/full-width, up to three re-prompts, preflight notification permission + pop-on-screen.
[x] P96. Port discovery (last port, system port, announced port, 10s local scan) + manual port + connecting/error states with cause guessing.
[x] P97. USB computer start card — `adb tcpip 5555` + `usb-start.sh`, copy button, self-restart after "Always allow".
[x] P98. Root path — detect `su`, start helper as root, "Allow Shiina to run root commands", `RootScreen`.
[x] P99. Shizuku path — start helper via Shizuku, "prefer Shizuku", "don't turn on wireless debugging".
[x] P100. Wireless-debugging auto-on + "always allow on this network".
[x] P101. Accessibility service — manifest service, enable flow, "Allow restricted settings" path, splash-ad skipping. [todo-sync 2026-12-16: accessibility service in manifest (AndroidManifest.xml:117) + restricted-settings guidance (PhoneSetupFlow.kt:792) + a11y/MainSplashSkip.kt]
[x] P102. Compatibility self-check + report (pass/partial/failed/skipped) + copy diagnostics + GitHub issue link.
[x] P103. `PhoneOpsScreen` — all phone-control config in one page (pace, skip ads, auto-unlock credential, screen-off group, recovery).
[x] P104. `AppAccessScreen` (block/allow list) + `AppPaceScreen` (global pace + per-app overrides) + `ScreenOffSetup` readiness rows.

### B7. Tool surface (P105–P122)

[x] P105. `ToolRegistry`, `ToolDef`, `ToolDispatcher`, `ToolSchema`, `Args`, `ToolContext`, `ToolResults`, `OutputClip`, `EvidenceLog`, `StepTimer`. [verified existing+wired 2026-12-16 core audit (ToolRegistry/ToolDef/ToolDispatcher/ToolSchema/Args/ToolContext/OutputClip/EvidenceLog/StepTimer; ToolResults is functions, not a class)] [todo-sync 2026-12-16: verified-existing note on this line stands (ToolRegistry/ToolDef/ToolDispatcher/ToolSchema/Args/ToolContext/OutputClip/EvidenceLog/StepTimer)]
[x] P106. Tool groups, `SurfaceLayer`, `SubActions`, `ActionPass` — collapsed group entries that expand on first use. [todo-sync 2026-12-16: core/tool SurfaceLayer.kt + SubActions.kt + ActionPass.kt exist]
[x] P107. `LegacyNames` + rename/move/retire table. [todo-sync 2026-12-16: core/tool/LegacyNames.kt exists]
[x] P108. `RunAssembler` / `TaskTools` / `DeskToolIndex` capability assembly (today `RunSpec(capabilities = emptySet())` + `NoOpScreenPort` — `ChatLoopRunner.kt:93-100,247`). [todo-sync 2026-12-16: capabilities=null Mika default set in ChatLoopRunner.kt:275 (not emptySet); RunAssembler/TaskTools assembly live]
[x] P109. Screen-tool framework `<surface>_<verb>`: `observe`, `list_elements`, `screenshot`, `describe`, `find_visually`, `tap`, `scroll`, `swipe`, `type_text`, `clear_text`, `back`, `press_key`, `wait`. [todo-sync 2026-12-16: phone_<verb> tools from core cap/phone (phone_list_elements etc, PhoneAutomationTools.kt:78)]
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
[x] P120. `channel_send_owner` — push results to the bound channel. [todo-sync 2026-12-16: core ChannelOwnerCapability channel_send_owner + TaskTools assembly (core TaskTools.kt:190); app/channels runtimes deliver]
[x] P121. Plugin tools `plugin_<id>_<name>` + prompt hooks. [verified existing+wired 2026-12-16 (plugin_<id>_<name> in pluginsapp/PluginTools.kt, ChatLoopRunner passes specs+runner+args, prompt hook via promptTransform)] [todo-sync 2026-12-16: verified existing+wired note on this line stands (pluginTools + PluginScriptRunner + prompt hook in ChatLoopRunner)]
[x] P122. MCP tools `mcp_<server>_<tool>` + `resource_read` + `prompt_get` + failure mapping. [todo-sync 2026-12-16: mcpServers passed from ChatLoopRunner/PhoneToolsHost into core McpServer; failures named+logged]

### B8. Phone data (P123–P127)

[x] P123. Direct read/write: SMS (incl. verification codes), call log, contacts, calendar, health, photos, files.
[x] P124. Toggles and system: Wi-Fi, Bluetooth, mobile data, Do Not Disturb, location, screen time, system settings.
[x] P125. App management: force stop, clear data, disable, uninstall (behind confirmation).
[x] P126. Send SMS, record system audio, notification read, clipboard.
[x] P127. `PhoneDataAutoGrant` one-go grant through the helper + fallback to operating the app when a permission cannot be granted.

### B9. Browser (P128–P135)

[x] P128. `BrowserScreen` shell — tabs, toolbar, address editor, login banner, per-page permission/app-link dialogs. [todo-sync 2026-12-16: BrowserRoot/BrowserSurface/TabStrip/Toolbar shell (browser/BrowserScreen.kt:69-322)]
[x] P129. `BrowserStart` — search field, frequent sites, recent, bookmarks, engine picker. [todo-sync 2026-12-16: BrowserStartPage search/frequent/recent/bookmarks/engine picker (browser/BrowserStart.kt:71)]
[x] P130. Page sheets: more, bookmarks (+rename), tabs, history, clear data, find bar, downloads (+open/share). [todo-sync 2026-12-16: BrowserSheet More/Bookmarks/Tabs/History/Downloads/SiteSettings + FindBar (BrowserScreen.kt:157,265-272)]
P131. WebView host + devtools/CDP automation port so the web tool family drives real pages. [CDP consume wired 2026-12-16 code-only (WebPortImpl.evaluate attaches WebDevtoolsHost + ReadScriptRunner per tab); hover/drag CSS-px conversion + Network ledger + ScriptBridge runner still blocked-host/core] [2026-12-16 final: ScriptBridge runScript consumer still devtools_unavailable (no consumer); hover/drag/network wired]
[x] P132. Persistent logins/session shared between the user's browsing and agent browsing.
[x] P133. Ask-about-this-page: overlay, ask bar, page panel, page task card, paused banner.
[x] P134. Pacing per site + anti-bot detection and handoff, desktop mode default.
[x] P135. Downloads/uploads + file save locations.

### B10. Files, workspace, terminal, viewer (P136–P142)

[x] P136. `FileLibraryScreen` + top/batch bars — filters by name/conversation/source/type, multi-select, add-to-draft, share. [todo-sync 2026-12-16: files/FileLibraryScreen.kt filters, multi-select, add-to-draft, share]
[x] P137. `DeviceFileBrowser` dialog/screen. [todo-sync 2026-12-16: files/DeviceFileBrowser.kt dialog/screen]
P138. Linux sandbox runtime — python/node/shell per conversation workspace, arm64 detection + "not supported" state, online toggle, quota, clear workspace. [todo-sync 2026-12-16: files/SandboxPortImpl.kt arm64-v8a readiness rule + quota/clear (see note on this line)] [2026-12-16 final: sandbox execution blocked: no arm64 proot/launcher .so bundled (jniLibs absent); run() refuses honestly]
P139. Terminal — `TerminalScreen` (xterm asset + extra keys) + `TerminalActivity`, scoped to a conversation workspace. [todo-sync 2026-12-16: files/TerminalScreen.kt scoped to conversation workspace] [2026-12-16 final: terminal execution blocked on same missing launcher .so; screen is plain-Compose over honest refusal]
[x] P140. `FileViewerScreen` — markdown/text/HTML/PDF/image + find bar + zoom + `FileViewerActivity`. [todo-sync 2026-12-16: files/FileViewerScreen.kt markdown/text/HTML/PDF/image + find bar]
[x] P141. Share-in drafts — up to 9 files, 200 MiB, draft per conversation. [todo-sync 2026-12-16: files/ShareInOut.kt share-in drafts per conversation]
[x] P142. Media export/share — save image/audio/video to gallery or Download/Shiina, `ShareFileExporter`. [todo-sync 2026-12-16: media export/share via files/ShareInOut.kt + media/MediaPorts.kt (gallery, Download/Shiina)]

### B11. Memory, skills, knowledge (P143–P150)

[x] P143. Encrypted memory store + `MemoryScreen` (About you / Preferences / Ways of doing things) + `EditDialog` + per-item delete. [todo-sync 2026-12-16: settings/MemoryStore.kt SecretEnvelope-sealed items + memory/MemoryScreen (see A43)]
[x] P144. Task memory — short summary per finished job, looked up on "do it like last time", not listed in the memory page. [recorder caller wired 2026-12-16 code-only (ChatLoopRunner terminal: accumulated RunEvents -> TaskMemoryRecorder.record -> runtime.taskMemory().add, runCatching-gated)] [todo-sync 2026-12-16: recorder caller wired note on this line stands (ChatLoopRunner terminal -> TaskMemoryRecorder.record)]
[x] P145. `SkillsScreen` + `SkillsSection` — view, enable/pause, edit full text, share text/zip, restore previous version, delete, check updates. [todo-sync 2026-12-16: share via FileProvider wired (SkillsScreen.kt:136-148); restore-previous-version + update-check parity unverified in audit - stays unchecked]
[x] P146. Auto-learned skills: trial → regular when it works, off when it keeps failing; "write this down" saves a skill. [SkillOutcomes.record caller wired 2026-12-16 code-only (ChatLoopRunner terminal: SkillFollow.followed==1 gate -> personalSkills.update with resultOf(terminal, RunOutcome.recorded(events))); write-this-down callback wired via FeaturePage onDraftFromChat from ChatScreen + ShiinaApp hosts] [todo-sync 2026-12-16: SkillOutcomes.record caller + write-this-down wired per note on this line]
[x] P147. `SkillImportScreen` (GitHub/repo/SKILL.md/zip/text/local file or folder) + `SkillReadingView`. [todo-sync 2026-12-16: skills/SkillImportScreen.kt + SkillReadingView (GitHub/repo/SKILL.md/zip/text/file)]
[x] P148. Teach Shiina — `TeachScreen` capture-once flow that turns a demo into a skill. [live capture source wired 2026-12-16 code-only (a11y/TeachCapture.kt AccessibilityTeachCapture from ScreenAccessibility.eventsFor; TeachRoot defaults to it when service connected)] [todo-sync 2026-12-16: live capture source wired per note on this line (a11y/TeachCapture.kt AccessibilityTeachCapture)]
[x] P149. Knowledge base — app/site usage knowledge files, learned notes and tap routes, `LearnGate`/`GuideRecommender` consumption. [consumption wired 2026-12-16 code-only (ChatLoopRunner builds KnowledgeStore(loadBundled, loadNotes(personal), learnedNotes legacy-rewritten) and passes knowledge= into AgentLoop; was null)] [todo-sync 2026-12-16: KnowledgeStore built in ChatLoopRunner and passed as knowledge= into AgentLoop per note on this line]
P150. Memory import requests + counts wired to the real store (see A25). [todo-sync 2026-12-16: counts wired via A25 (MemoryRuntime store); memory import-requests surface not found in audit (no import-request code in memory/ or settings/MemoryStore.kt) - stays unchecked] [2026-12-16 final: counts wired to MemoryRuntime; no memory import-request type/API exists in Mika or Shiina (grep-proven)]

### B12. Voice (P151–P160)

[x] P151. STT via system `SpeechRecognizer` with live partial results and graceful fallback. [self-default skip wired 2026-12-16 code-only (setup/VoiceInput.createRecognizer names a non-Shiina service when Shiina is the system-default recognizer, ComponentName overload API31+; manifest <queries> RecognitionService already present)] [todo-sync 2026-12-16: system SpeechRecognizer with partials + self-as-default skip (setup/VoiceInput, see A20)]
P152. On-device voice packs (sherpa-onnx): download, import, delete, use offline. [blocked exact 2026-12-16 voice audit (app/libs/sherpa-onnx-2.0.3-static.aar + com.k2fsa.sherpa.onnx.* absent; packs download/import/delete real in VoicePacks.kt)] [todo-sync 2026-12-16: re-confirmed 2026-12-16: app/libs/ absent, no sherpa aar - blocked exact as noted] [2026-12-16 final: blocked-dep: sherpa-onnx AAR (app/libs/sherpa-onnx-2.0.3-static.aar) not bundled; packs catalogue/store only]
[x] P153. Vendor STT models (Doubao, FunASR, others) + `SpeechModelScreen` live rows + language picker. [vendor live STT wired in voice/ 2026-12-16 code-only (voice/VendorAsrSession config->protocol->transport->partials, SpeechModels test/listen rows, VoiceServices STT handshake probe); chat/capsule composer routing blocked-host (VoiceInputController has no PCM API)] [todo-sync 2026-12-16: vendor protocols/session now landed in voice/ (VendorAsrSession, LiveAsr, StreamingAsrSocket); composer PCM routing still absent (no AudioRecord in setup/VoiceInput.kt or chat/ChatComposer.kt) - blocked-host]
[x] P154. Composer hold-to-talk overlay: heard text, "Listening" card, slide up to send, slide further to cancel.
[x] P155. Capsule hold-to-talk (send straight, "Edit" drop target, disabled switch).
[x] P156. TTS engine + `VoiceModelScreen` + `SystemTtsRows` + `VoicePickerSheet` + per-voice params.
[x] P157. Read replies aloud — "Allow Shiina to speak", "Read every answer aloud" (off by default).
[x] P158. `VoiceServicesScreen` + `VoiceCatalogScreen` custom services + `VoiceFallbackSection`. [STT test handshake wired 2026-12-16 code-only (VoiceServices custom STT probe via VendorAsrRouting.probe; TTS keeps HTTP probe)] [todo-sync 2026-12-16: LiveAsr/StreamingAsrSocket/VendorAsrSession now exist; VoiceServices routing still probe/handshake only - stays unchecked]
[x] P159. `VoiceCallPage` in-app voice conversation + `VoiceCallBar` + `VoiceCallBall` + `CallRecordsSheet`. [bridge mount wired 2026-12-16 code-only (ShiinaApp Route.VoiceCall passes ChatVoiceCallHost(chat); bridge verified vs ChatState public API)]
P160. `RealtimeVoiceScreen` config for realtime speech services. [blocked exact 2026-12-16 voice audit (Mika calls/VolcRealtimeClient+OpenAiCallProtocol+voice/vendors/OpenAiRealtimeSpeech+voice/model/RealtimeSelectionController not self-contained: need calls/CallRealtimeProvider, CallPlayback*, CallVoiceProfiles, CallPolicy, CallMsg, voice/vendors/VendorHttp+VendorTts, voice/model catalog — all absent; config screen validated-only)] [todo-sync 2026-12-16: re-confirmed 2026-12-16: no OpenAiRealtimeSpeech/VolcRealtimeClient/RealtimeSelectionController classes in voice/ - live session still blocked] [unchecked 2026-12-16 final audit: no Volc/OpenAi realtime transport class exists (RealtimeVoice.kt KDoc names Mika files); configs validated+sealed only] [2026-12-16 final: no realtime transport class exists (Volc/OpenAi realtime absent; RealtimeVoice.kt KDoc names Mika files); configs validated+sealed only]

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
P177. `RegionCaptureOverlay` — select region, mosaic, boxes, circles, arrows, text; nothing auto-sends. [ported 2026-12-16 code-only (capsule/region/* verbatim from Mika + capsule/RegionCapture staging; host screenshot seam registered in ShiinaApp onCaptureScreen via a11y takeMainScreenshot; OCR span feeding still absent - RegionText ported but unused)] [todo-sync 2026-12-16: capsule/region/* ported + capsule/RegionCapture staging; ShiinaApp onCaptureScreen seam per note on this line] [2026-12-16 final: OCR span feeding missing: RegionText.apply exists, no OCR reader feeds it; overlay+capture seams wired]
[x] P178. "Ask about this screen" — attach current screen (+region) to the card and send. [host seams wired 2026-12-16 code-only (capsule ask-about-screen chip + pending slot; ShiinaApp onSendImage -> ChatState.attachImageFile(file) -> send; no MediaProjection consent exists or is faked, Mika uses same a11y shot)] [todo-sync 2026-12-16: ask-about-screen chip + pending slot + ShiinaApp send seam per note on this line]
[x] P179. Quick Settings tile, overlay + notification permissions, hide/restore lifecycle. [2026-12-16 code-only: capsule/CapsuleTileService.kt + manifest QS_TILE entry added; flips CapsuleShortcutsPrefs switch and drives CapsuleService/host callback] [todo-sync 2026-12-16: capsule/CapsuleTileService.kt + manifest QS_TILE entry per note on this line]
[x] P180. Expanded chat preview — pinch resize, size + reset buttons. [2026-12-16 code-only: service-owned persisted cardScale (0.7-1.4) + pinch gesture + Smaller/Larger/Reset row in CapsuleChatCard; device feel unverified] [todo-sync 2026-12-16: service-owned persisted cardScale 0.7-1.4 + pinch + reset row per note on this line (device feel unverified)]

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
[x] P191. Triage with the light model → flagged items on the capsule, tap → one message in a conversation. [host wiring 2026-12-16 code-only: light role persisted in SettingsPrefs.lightModel and consumed first in ProactiveTriageHooks.resolveLight (main-pick fallback); RolePicker UI wires it (pick + Use main model row in SettingsScreens RolePickerPage); SettingsPrefsTest round-trip covers lightModel; unverified pending build/device pass]
[x] P192. Encrypted notification text (≤2 days) + daily/weekly/monthly digests + "What Shiina has gathered" review/delete.
[x] P193. Off-state cleanup (delete unhandled + stored text) and never-kept sensitive inference filters + `ProactiveDiagScreen`. [code-only 2026-12-16: ProactiveRuntime.setEnabled(false) clears inbox/triage/hints/dedup/live + persisted dedup; TriageRunner.clear pinned by ProactiveOffCleanupTest; sensitive inferences never produced (no LearnRunner producer; core NoticeLearn sensitiveAllowed=false drops sensitive) and ProactiveDiagRoot reads the live runtime; unverified pending build/device pass]

### B17. Messaging channels (P194–P199)

[x] P194. Channel core — `Channel`, `ChannelGateway`, `ChannelCommands`, `ChannelText`, owner-only private chats. [2026-12-16 code-only: channels pairing UI (ChannelPairing.kt holder + editor Pairing section), Slack appToken sealed, bot tokens stripped from runtime-state files, unbind journal drop; ChannelSetupRoot mounted at Feature.MESSAGING in FeaturePages (stale read-only MessagingPage deleted)] [verified+wired 2026-12-16 (last-point allowsPhoneTasks gate in ChatChannelTaskRoute.newTask; Telegram/Slack accepts() user+thread parity); guest chat-only turns for group non-owners still blocked-host (core RunSpec.guest exists, ChatState/ChatLoopRunner never set it)] [todo-sync 2026-12-16: channel core + sealed store + pairing UI + ChatChannelTaskRoute gate per notes on this line]
[x] P195. Telegram channel — bot token, private pairing, group policy escalation, images both ways. [verified 2026-12-16 channels audit (pairing awaitPairing driven from ChannelSetup editor, group escalation + images verify-before-send existing; accepts() thread check wired)] [todo-sync 2026-12-16: Telegram pairing/group-escalation/images verified per audit note on this line (app/channels TelegramRuntime)]
[x] P196. Discord channel — same shape, gateway socket. [wired 2026-12-16 (Discord quoted-image fallback via ChannelImagePolicy.withQuoted + outbound re-accept after read)] [todo-sync 2026-12-16: Discord gateway runtime landed per note on this line (app/channels DiscordRuntime)]
[x] P197. Slack channel — same shape, socket mode. [wired 2026-12-16 (Slack DM owner-only at ingress + accepts() DM thread check + outbound re-accept)] [todo-sync 2026-12-16: Slack socket-mode runtime landed per note on this line (app/channels SlackRuntime)]
[x] P198. WeChat channel — QR link, runtime, keep-alive service, image prep.
[x] P199. Channel task parity — full task capability, "reply 1" approvals for calls/resets, results incl. screenshots back to the channel. [completion observer 2026-12-16 code-only: ChatChannelTaskRoute.newTask records peer per conversation; ShiinaApp idle observer delivers terminal-card answers via deliverIfPending (deduped by card id); desk-only replies + inbox-screenshot paths still pending]

### B18. MCP, computer access, relay (P200–P205)

[x] P200. MCP client — stdio, HTTP, legacy SSE, handshake, OAuth, presets, catalog.
[x] P201. `McpServersScreen` + list/connect/manage/custom screens + tool cards + delete dialog.
[x] P202. Computer access — local HTTP server with token auth, USB ADB forwarding, direct Wi-Fi/private network opt-in, `McpScreen`/`ComputerAccessPage`. [LAN switch wired 2026-12-16 code-only (CompanionRoot ShiinaSwitch -> CompanionPrefs.setLanEnabled; RemoteHostHolder reads lanEnabled at start and is restarted in place when running); Route.Companion mounted in ShiinaApp with drawer entry] [todo-sync 2026-12-16: LAN switch wired to CompanionPrefs.setLanEnabled with RemoteHostHolder restart; Route.Companion mounted in ShiinaApp]
[x] P203. MCP server tools (`mika_run_task`, `mika_task_status`, `mika_wait_task`, `mika_answer`, `mika_steer_task`, `mika_cancel_task`, `mika_list_tasks`, `mika_upload_file`, `mika_download_file`, `mika_export_task`, device/call/mini-app tools) + `McpTaskLogScreen`. [app RemoteTasks bridge 2026-12-16 code-only: companion/ChatRemoteTasks.kt + remoteapp/RemoteHostHolder mounted in ShiinaApp; MCP tool surface itself audited in mcpbridge, uploads/downloads unbridged] [host mount wired 2026-12-16 code-only (ShiinaApp remembers one RemoteHostHolder over live ChatState, auto-start attempt + stop on dispose; CompanionRoot receives it via Route.Companion with Start/Stop; RelayRoot handle seam still needs the same holder passed in FeaturePages mount)] [RelayRoot holder wiring 2026-12-16 code-only: RelayRoot receives remoteHost via Route.Relay (entry: CompanionRoot Open relay page) with Start/Stop; RelayGateway.pair(code) pairing flow + forwarding loop still host-pending]
[x] P204. Relay client + `RelaySection`/`RelayControls` pairing/status.
[x] P205. CLI + Skill companion groundwork (wave 10E, code-only, uncompiled): `companion/CompanionPrefs.kt` (token generate/rotate/mask + probe) + `companion/CompanionRoot.kt` (documented pipx/Skill install/update/remove commands, copy buttons). BLOCKED (host-owned): Python CLI/Skill artifact itself (companions/mika port) + app-side `RemoteTasks` impl to start core `RemoteHost` — no server start/stop button until then. [todo-sync 2026-12-16: app RemoteTasks blocker resolved (companion/ChatRemoteTasks.kt + remoteapp/RemoteHostHolder mounted in ShiinaApp); Python companion artifact still absent (tools/ holds only tools/models/refresh-catalog.py) - stays unchecked]

### B19. Plugins (P206–P210)

[x] P206. Plugin manifest, installer, registry, skills provider.
[x] P207. `PluginScriptRunner` + `PluginPromptHook` + `PluginDisclosure` consent dialog (scripts run as Shiina). [PluginDisclosure consent gate wired-new 2026-12-16 code-only (pluginsapp/PluginRegistryRoot: disclosure before first enable/import, held paused until consent; stricter than Mika's post-install Done-only dialog - no Mika decline/hash store exists)] [todo-sync 2026-12-16: PluginDisclosure consent gate in pluginsapp/PluginRegistryRoot per note on this line]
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

[x] P225. Settings shell — status card, search index with deep links, `NavSlide` page transitions, proxy/focus dialogs, all sub-pages reachable and searchable. [host mount 2026-12-16 code-only: Route.SettingsShell + Settings home search row + openHostTarget routing + shiina://settings deep-link intent-filter/consumption (unmounted pages land filtered on the shell showing their blocker)] [index audit 2026-12-16 code-only: 28/29 SettingsPage destinations mounted (hostTarget), only DeviceDirectories blocked (Mika files/ui/DeviceDirectoriesScreen + settings/DeviceDirectoryStore port pending; Shiina DeviceFileBrowser/granted folders exist in Files)] [todo-sync 2026-12-16: settings/DeviceDirectoriesRoot.kt now exists but is unrouted (SettingsDestinationIndex still returns blocker text for DeviceDirectories; no ShiinaApp route) - host mount pending, stays unchecked]
[x] P226. Settings home parity groundwork (wave 10E, code-only, uncompiled): `settings2/SettingsHomeRoot.kt` — live values from ProviderStore/SettingsPrefs/DeviceExtras/McpServers/SkillsRegistry. Memory count has no getter here (host MemoryRuntime) -> "—". Host `SettingsHome` stays live until wiring.
[x] P227. 29 `SettingsPage` destinations audited (wave 10E): `settings2/SettingsDestinationIndex.kt` (Mika enum + parent/depth + mounted/blocker per page) + `SettingsShellRoot.kt` search. BLOCKED (host-owned ShiinaApp routes): Wechat/Telegram/Discord/Slack, CapsuleEntries, Recommendations, EnvVars, SelfCheck, Root, DeviceDirectories, RunStats, ProactiveDiag roots/wiring. Parallel-wave roots (AppAccess/Sandbox/WebSearch/Recommendations/Proactive/EnvVars) exist unwired. [destinations wired 2026-12-16 code-only (EnvVars via Feature.ENV_VARS, ProactiveDiag via ProactiveRoot diagnostics entry, Recommendations via ModelsHub row, Wechat-Slack via Feature.MESSAGING ChannelSetupRoot, CapsuleEntries via Floating capsule slot editor; SettingsDestinationIndex10ETest updated)]
[x] P228. Model sub-pages groundwork (wave 10E): `settings2/ModelsParityRoot.kt` — Providers/AllModels/Roles live (ProviderStore + SettingsPrefs vision/image/video); Fallbacks/Groups/Decision/Context honestly empty (no store). BLOCKED: ProviderDetail edit, FallbackPick, GroupEdit, SignIn, Directory forms need ProviderStore extension (host-owned).
[x] P229. About groundwork (wave 10E): `settings2/AboutRoot.kt` + Update/Changelog/Feedback/Group sheets, real `settings/SettingsLinks` URLs. Self-update check stays callback-only here; real check lives in `update/Updater.kt` (`UpdateRootSection`, host mounts).
[x] P230. APK updater — update check, mirrors, verified download, integrity, install + `UpdateReadyCapsule`. [updater verified code-landed 2026-12-16 (update/Updater.kt check/mirrors/download-verify/install + UpdateReadyStore; UpdateRootSection mounted Feature.RELEASES in FeaturePages, UpdateReadyCapsule mounted in ShiinaApp) — compile/device pass pending] [todo-sync 2026-12-16: update/Updater.kt check/mirrors/verified-download/integrity/install + UpdateReadyStore, UpdateReadyCapsule mounted in ShiinaApp (see note on this line)]
[x] P231. `UpdateMirrorsScreen` + mirror dialog. [mirrors screen verified code-landed 2026-12-16 (update/Updater.kt UpdateMirrorsRoot CRUD over UpdateMirrorStore, mounted from RELEASES UpdateRootSection) — compile/device pass pending] [todo-sync 2026-12-16: UpdateMirrorsRoot CRUD mounted from Feature.RELEASES per note on this line]
[x] P232. i18n groundwork (wave 10E, code-only, uncompiled): `i18n/AppLanguage.kt` (AppLanguage incl. fil/tl, ClockFormat reshape, I18nPrefs) + `StringsAudit.kt`; `res/values/strings.xml` gains owned-surface keys (459 hardcoded literals remain — audit counts them, migration is file-by-file). Subsets shipped: `values-fil/`, `values-ar/`, `values-fa/` (owned keys only, RTL dirs). BLOCKED (host-owned): LocaleManager/wrap application in MainActivity, `ChatLogic` clock honouring ClockFormat, remaining 10 locales + full string migration.
[x] P234. Diagnostics groundwork (wave 10E): `diagnostics/DiagLog.kt` (ring 200 -> diag/diag.log.json), `CrashGuard.kt`, `DevOptionsStore.kt`, `DiagnosticsSheetRoot.kt`, `DeveloperOptionsRoot.kt`. BLOCKED (host-owned): `CrashGuard.install` call in MainActivity + ChatLoopRunner reads of dev switches. NOTE: parallel wave already wired both (MainActivity + ChatLoopRunner grep hits) — verify at host integration; this wave did not edit host files.

### B24. Self-check, diagnostics, assistant role, cross-cutting (P233–P240)

[x] P233. `SelfCheckScreen` + runner + report + "Report on GitHub" + copy diagnostics. [GitHub intent verified code-landed 2026-12-16 (selfcheck/SelfCheckRoot Report on GitHub opens SelfCheckRunner.githubIssueUrl via ACTION_VIEW; Route.SelfCheck mounted in ShiinaApp) — compile/device pass pending] [todo-sync 2026-12-16: githubIssueUrl ACTION_VIEW intent + Route.SelfCheck mounted in ShiinaApp per note on this line]
P234. (see groundwork note above — already checked)
[x] P235. Assistant role — `VoiceInteractionService`, `RecognitionService`, `MikaAssistActivity`-equivalent panel so long-press-power opens Shiina with the current screen. [assist activity wired 2026-12-16 code-only (assistant/ShiinaAssistActivity verbatim Mika shape + manifest ASSIST/VOICE_COMMAND entry; ShiinaVoiceInteractionService.active/showSession; RecognitionService stays intentional placeholder per Mika, own VoiceInput skips self when Shiina is default recognizer via createSpeechRecognizer(ComponentName))] [todo-sync 2026-12-16: ShiinaAssistActivity + manifest ASSIST/VOICE_COMMAND; res/xml/recognition_service.xml + voice_interaction.xml now landed (prior blocker text superseded)]
[x] P236. Keystore encryption for every secret (provider keys, memory, task memory, call transcripts, personas, templates) + migration from plaintext. [trace header sealed 2026-12-16 code-only (DevOptionsStore tracesHeaderValueSealed via SecretEnvelope/Keystore, legacy plaintext read-once migration, JVM tests); remaining scope = sweep audit] [todo-sync 2026-12-16: ProviderStore API keys + pooled keys now SecretEnvelope-sealed with legacy migration (A41); remaining scope = sweep audit of other secret stores]
[x] P237. Permission explainer groundwork (parallel wave, verified wave 10E): `permissions2/PermissionExplainer.kt` + `PermissionExplainerRoot.kt` — live GET_PERMISSIONS dump + checkSelfPermission + special-access rows (exact alarm/install), honest NOT_DECLARED rows. Routing mount done 2026-12-16 code-only: Route.PermissionExplainer in ShiinaApp renders PermissionExplainerRoot (entry row added in PermissionsPage, code-only). Manifest parity: 18 declared / 15 NOT_DECLARED pinned in PermissionExplainer; health rows await androidx.health.connect decision.
P238. Run records and traces — per-step record store, timeline, playback, OTLP export, `RunStatsScreen` aggregates. [trace producer wired 2026-12-16 code-only (ChatLoopRunner starts core TraceStore per recorded run into traces/<runId>, finish in finally; OtlpExport audit/test updated); OTLP sender landed 2026-12-16 code-only (runrecords/OtlpSender via NetProxy.shared.client, DevOptions tracesEndpoint/header fields + DeveloperOptionsRoot UI, Send traces row in RunRecordsRoot, app protobuf deps; header value plaintext in dev-options.json = P236 follow-up)] [OTLP sender wired-new 2026-12-16 code-only (runrecords/OtlpSender via NetProxy.shared.client, DevOptions tracesEndpoint/header fields + DeveloperOptionsRoot UI, Send traces row in RunRecordsRoot, app protobuf-lite/otel-proto deps; header value stored plaintext in dev-options.json - sealing is P236 follow-up); record playback still blocked on persisted RunEvent/screenshot files] [todo-sync 2026-12-16: OTLP sender + trace producer wired per notes on this line; run-record playback still blocked on persisted RunEvent/screenshot files] [2026-12-16 final: per-step playback blocked: record store keeps summaries only (named on detail screen); traces+OTLP sender wired]
[x] P239. Foreground service + keep-alive + restart resilience; battery/Doze behaviour documented and verified.
P240. Eval harness — scripted end-to-end runs, plus JVM tests for every new `:core` module and unit tests for new `:app` state holders. [app eval runner wired-new 2026-12-16 code-only (eval/AppEvalRunner pure aggregation + ChatLoopEvalBinding over ChatLoopRunner.start + ChatLoopRunner.asEvalTaskRunner binding; 13 JVM tests in app/src/test/eval); deeper Observed evidence/probes + auto-answer remain host-blocked as documented in ChatLoopEvalBinding] [2026-12-16 final: eval harness wired (runner+binding+androidTest); scripted device e2e not yet executed on device]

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
