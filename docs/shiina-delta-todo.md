# Shiina to-do — upstream delta (0.1.61 to 0.1.65)

Created 2026-12-16. Source of the work below: the upstream delta fetched the
same day (note "upstream delta 0.1.61 to 0.1.65 (57 commits) for Shiina wiring").

- Baseline the parity doc was audited against: `7e2a24a35` (2026-12-14).
- Upstream now: `63f9853b4` = v0.1.65 (versionCode 66): 57 commits, 1412 files,
  +24675 / -16642, versions 0.1.61 to 0.1.65.
- Reference checkout: `~/Documents/GitHub/shiina` (read-only reference; local `main`
  still sits at the old baseline on purpose).

Rules for every item (agents.md sections 0-3 still apply): present a plan, get
approval, implement, then `./gradlew :core:test :app:testDebugUnitTest
:app:assembleDebug`, then visit the screen on `192.168.43.1:5555`. No new module,
dependency, or vendored binary without an approved plan. No item is done until it
is device-verified and has no hardcoded state left.

Related docs: `docs/shiina-parity-todo.md` (feature parity, 229/240 P checked) and
`docs/polish-todo.md` (residual gaps). Several items below overlap polish lines and
say so.

Counting: **42 delta items (M1-M42)** plus **24 upstream branches to watch (W1-W24)**.

---

## Part D1 — MCP, computer access, relay (largest delta)

- [ ] M1. Built-in Tailscale node. Upstream ships a Go companion
      (`companions/tailscale/main.go`, `proxy.go`, `network_android.go`) compiled to
      arm64 `libshiinats.so` inside the APK, run as a child process; `Enable Funnel`
      yields a public https address; the phone-side endpoint stays bound to
      127.0.0.1 and is reached only through the proxy with a random key, then the
      normal gateway token. Files: `core/remote/TailscaleNode.kt`,
      `app/mcp/TailscaleNetwork.kt`, `app/settings/TailscaleSettings.kt`,
      `app/src/main/assets/licenses/Tailscale.txt`. Shiina today: self-hosted relay
      only (`core/remote/RelayClient.kt`, `RelayGateway.kt`, `HttpServer.kt`,
      `mcpbridge/RelayRoot.kt`, `RelayStore.kt`). Needs a plan covering the Go build
      + vendored `.so` decision, subprocess lifecycle, loopback-only bind, funnell
      address retrieval, login/logout UI, and the "remote ready" state used by M5.
      Verify on device with a second machine hitting the public address.
      [2026-12-23 audit: code-landed, device verify owed. TailscaleNode +
      TailscaleNetwork + TailscaleSettingsStore + ConnectAiRoot Funnel UI
      exist; RemoteHostHolder builds the node only when the native lib
      ships. The Go companion directory (companions/tailscale) is NOT
      vendored in this repo, so libshiinats.so is absent by design and
      the UI falls back to the self-hosted gateway honestly. Remaining:
      vendor/build the .so (approval-gated, see Decisions) + second-machine
      device verify.]

- [ ] M2. On-phone OAuth authorization service. Upstream adds dynamic client
      registration, authorization code + PKCE, a consent page showing a 6-digit code
      the user compares against the client, 1-hour access tokens, refresh-token
      rotation, and a revocable grant list. Files:
      `core/remote/RemoteOAuth.kt`, `app/settings/RelayOAuthStore.kt`,
      `companions/relay/oauth_test.go`; endpoints wired into the gateway. Shiina
      today: token auth only, pairing flow still host-pending
      (`core/remote/RemoteEndpoints.kt`, `RelayGateway.pair(code)`,
      `mcpbridge/RelayStore.kt`). Needs endpoints, grant/token store, revoke UI, and
      the consent screen. Depends on M1 for the public address.
      [2026-12-23 audit: code-landed. RemoteOAuth (dynamic client
      registration, code+PKCE, 6-digit consent, 1h access tokens, refresh
      rotation) + RemoteOAuthStore + gateway endpoints exist and are wired
      in RemoteHostHolder/RemoteEndpoints. Remaining: device verify of a
      full consent round-trip against a public address (M1).]

- [ ] M3. External AIs go through the front desk. Upstream replaced roughly 25
      bespoke MCP tools that dispatched tasks directly with three tools
      (`shiina_send`, `shiina_read`, `shiina_file`) on the same path and reply queue as the
      user's own chat; long results are no longer truncated (answer becomes a short
      conclusion plus a document), progress streams line by line behind a cursor,
      and `share_file` splits into in-conversation versus export. Files:
      `core/mcp/McpDeskTools.kt`, `core/mcp/McpTaskHost.kt`,
      `core/frontdesk/DeskTranscript.kt`,
      `core/src/main/resources/prompts/roles/front_desk_text.md`,
      `app/frontdesk/DeskTurns.kt`, `TextDesk.kt`, `ExternalDeskEntry.kt`,
      `DeskResultFiles.kt`. Shiina today: `core/mcp/McpTaskTools.kt`,
      `McpServer.kt`, `PhoneTools.kt`, `McpCallTools.kt`, `McpDeviceTools.kt`,
      `McpMiniAppTools.kt` expose a wide `shiina_*` surface, and
      `core/frontdesk/` already has `DeskBrain.kt`, `DeskTools.kt`, `DeskBoard.kt`,
      `DeskEvent.kt`, `DeskPrompt.kt`. Needs: decide the shipped tool surface
      (three-tool desk bridge versus keep-wide), add a desk transcript bridge, the
      front-desk prompt file, the cursor protocol, and the document policy for long
      results. Overlaps polish P203 (download scope, `/history/*` null endpoints).
      [2026-12-23 audit: code-landed. McpDeskTools ships the three-tool
      surface (shiina_send/shiina_read/shiina_file) on the front-desk path;
      ConnectInstructions carries the one-copy token message. The wide
      shiina_* task tools remain for direct dispatch, so Decision 2 below
      is partially moot: both surfaces coexist. Remaining: device verify.]

- [ ] M4. Token-client registry and a real "connected AIs" list. Upstream records
      every external client that authenticated with a token, keyed by the name it
      reported, into `token-clients.json`, so the list is real and each entry can be
      removed individually. Files: `core/remote/TokenClients.kt`,
      `core/mcp/McpDeskTools.kt`, `app/mcp/ui/ExternalConversationsScreen.kt`,
      `app/mcp/ui/ConnectAiPages.kt`, `app/mcp/ui/ConnectAiPaths.kt`. Shiina today:
      `core/remote/RemoteAccess.kt` + `RemoteEndpoints.kt` validate a token with no
      per-client record. Needs the store, the list screen, and revoke.
      [2026-12-23 audit: code-landed. TokenClients store +
      RemoteHostHolder issue/revoke + ConnectAiRoot connected-AIs list
      (connectedAis over oauthClients + tokenClients) exist. Remaining:
      device verify that an issued token appears and revokes.]

- [ ] M5. Connection instructions carry the public address and the token in one copy
      and tell the receiving AI to store it as a private token file and never echo
      it; the page is split by product and by three connection ways (URL plus
      request header, URL plus auth code, paste-a-paragraph instructions). File:
      `app/mcp/ui/ConnectAiPages.kt` (rewritten over three commits). Shiina today:
      `mcpbridge/ComputerRoot.kt` and `RelayRoot.kt` copy blocks with no token, plus
      a separate token screen. Overlaps polish P203.
      [2026-12-23 audit: code-landed. ConnectAiRoot copies carry the
      public address + token in one message (RemoteHostHolder.connectMessage)
      with never-echo guidance, split by three connection ways. Remaining:
      device verify.]

- [ ] M6. Remote/UI rename and page consolidation. Upstream renamed the old
      "connect computer" entry to "Use from other AIs" and moved it into the sidebar;
      remote (Tailscale) is the main path, while USB and Wi-Fi live under an
      "at hand" group and the "at a distance" row shows one of: off, one step left,
      connecting, ready, needs action. Files: `app/mcp/ui/ConnectAiPages.kt`,
      `app/settings/ui/...` sidebar entry. Shiina today: `ComputerRoot.kt`,
      `RelayRoot.kt`, `CompanionRoot.kt` plus `SettingsDestinationIndex.kt`. Decide
      naming, group the switches, and add the state row.
      [2026-12-23 audit: code-landed. ChatDrawer "connect" item renamed
      "Use from other AIs" in the sidebar; ConnectHubRoot is the hub page
      and RemoteHostHolder carries the "at a distance" state row. Remaining:
      device visual verify.]

- [ ] M7. MCP client handshake extraction and unknown-status tolerance. Upstream
      pulled the handshake into one `mcpHandshake` helper (`core/mcp/McpProtocol.kt`)
      and made companion clients treat any unknown task status as in-progress
      instead of failing, pinned by a contract test. Shiina:
      `core/mcp/McpRpc.kt`, `mcpbridge/McpConnections.kt`, `McpProbe.kt`; add the
      equivalent contract test over `RemoteStatus` so core status additions cannot
      break a client.
      [2026-12-23 audit: code-landed (handshake + tolerance half).
      mcpHandshake helper extracted in core/cap/mcp/McpHandshake.kt and
      shared by LegacySseMcpClient + StdioMcpClient; RemoteStatus.ofWire
      treats unknown/null wire statuses as RUNNING (still in progress).
      Pinned by core RemoteStatusWireTest (landed 2026-12-23 audit).
      Fully code-landed; remaining is device verify of a companion
      round-trip.]

- [ ] M8. Phone tool surface split. Upstream split the monolithic phone tools into
      `DeviceTools`, `CallTools`, and `MiniAppTools`, and merged MCP and remote onto
      one `ProtocolEndpoint`. Shiina: `core/mcp/PhoneTools.kt` is a 3 KB shim over
      the app-side host (`app/chat/PhoneToolsHost.kt`, 122 KB). Confirm the split
      matches Shiina's tool registry, or align the naming where it does not.

- [ ] M9. Computer-page capability gating. Upstream's computer page lists what each
      connection can do and hides what the current build cannot serve. Shiina:
      `mcpbridge/ComputerRoot.kt` plus `core/mcp/PhoneTools.kt` capability listing.
      Verify each row against the actual served tools so nothing claims a capability
      core does not implement.

## Part D2 — chat, tasks, empty state

- [ ] M10. One task-card rendering for every origin. Upstream makes tasks started
      outside the front desk (computer, channels, schedules, capsule, browser, mini
      apps) render exactly like front-desk tasks: a small attribution line above the
      bubble naming the initiator, one card that carries choose/answer/take-over/
      confirm, and a collapsed result line of the shape
      "check or cross, name, outcome, see process". Files:
      `app/chat/ui/DirectTurn.kt`, `app/chat/DeskCard*`, `DeskAttribution`.
      Shiina: `app/chat/DeskCards.kt`, `ChatTurns.kt`, `ChatModels.kt` reducer,
      `ChatScreen.kt`. Needs an origin field on the card state and the collapsed
      result line.

- [ ] M11. Front desk treats the next utterance as the answer while a task waits.
      Upstream rule: if a task is waiting on the user, the user's next message is
      passed to `answer_task` even when it reads like a new request; only clearly
      unrelated text opens a new task; applies to chat, live voice, and voice calls,
      pinned by `DeskPromptTest`. Files: `core/frontdesk/DeskPrompt.kt`,
      `core/src/main/resources/prompts/roles/front_desk_text.md`, `DeskPromptTest`.
      Shiina: `core/frontdesk/DeskPrompt.kt`, `DeskBrain.kt`, plus the app-side
      bridge `app/voice/VoiceCallChatBridge.kt`. Add the rule and a core test.

- [ ] M12. Desk must not promise without dispatching. Upstream retracts a front-desk
      reply that says it will do the work but never dispatched, and dispatches in the
      same turn. Shiina: commit on branch `fix/desk-promise-without-dispatch`
      (not yet in main), plus front-desk prompt text. Shiina: `DeskBrain.kt`,
      `DeskTools.kt`. Implement after the branch either lands upstream or is copied
      deliberately; note the source commit in the plan.

- [ ] M13. Empty-chat start page. Upstream deleted the animated app nebula on the
      start screen and replaced it with a centred two-line greeting, three
      thin-outline example chips, and a curated featured list (9 domestic and 9
      overseas entries), shuffled by scene, filtered to installed apps, with generic
      fallbacks; examples collapse once the user types. Files:
      `app/chat/ui/ChatScreen.kt` (empty state) with `AppNebula.kt` deleted. Shiina:
      `app/chat/ChatScreen.kt` empty state (parity A10 already derives examples from
      installed apps plus records with a rotating featured entry). Replace that with
      the greeting plus three curated chips and the featured list, and confirm no
      remnants of a rotating/colored start animation remain.

## Part D3 — models, providers, media

- [ ] M14. Remove the daily token budget and the "current quota" card. Upstream
      deleted the setting, the usage-page card, the task-failure copy, and the core
      limit check. Shiina has all four: `core/model/usage/TokenBudgetLimits.kt`,
      `core/model/usage/ProactiveBudget.kt`, `core/agent/AgentLoop.kt`,
      `app/chat/UsageSheet.kt`, `app/settings2/*` usage page. Decide with the user
      whether to delete or keep a meter; if deleting, remove the tests too
      (`ProactiveBudgetTest`, `RunUsageTallyTest`, `MeteredModelTest`) and the
      task-failure copy.

- [ ] M15. One provider catalog for every "add provider" entry. Upstream routes all
      add-provider entries into a single searchable, capability-filtered catalog
      ("other ways" moved to the top), adds a per-vendor detail page listing what the
      vendor can do (chat, vision, image, video, listen, speak, realtime, search) and
      which capabilities need a separate account, adds base-URL capsules plus a
      custom address field, and makes test-and-save report which models were read
      and which is tried as main. Files: `app/settings/...` provider catalog and
      detail screens, `app/settings/ui/models/MediaModelList.kt`. Shiina:
      `app/settings2/ModelsParityRoot.kt` (38 KB), `app/settings/SettingsPrefs.kt`,
      `app/settings/SettingsScreens.kt`; no catalog or capability filter exists
      today. This is the single biggest model-layer item.

- [ ] M16. Built-in image and video vendors plus per-provider grouped media model
      lists. Upstream ships built-in image vendors (Bailian Wanxiang, Volcano
      Seedream, Zhipu CogView, SiliconFlow, MiniMax, xAI) and video vendors (Bailian
      Wanxiang, MiniMax Hailuo, Zhipu CogVideoX, SiliconFlow, Kling), groups models
      by provider with a per-model "try draw" or "try clip" action, and gives Kling
      its own key page. Shiina: `core/model/ImageModel.kt`, `VendorImages.kt`,
      `GeminiImageModel.kt`, `OpenAiImagesModel.kt`, `ArkSeedance*.kt`,
      `AsyncVideoModel.kt`, `app/media/ImageGenRoot.kt`,
      `app/settings/MediaSettingsPorts.kt`. Add the missing vendors, the grouped
      list, and the per-model try action.

- [ ] M17. Media service keys must survive backup/restore. Upstream added a per-item
      shape for the image and video service key stores (encrypt on export, decrypt
      per item on import, re-encrypt with the new key, drop unreadable entries and
      report them in the skipped list) and made `encryptedKeys` the single registry
      that `PlainData.PREFS` derives from. Shiina: `app/backup/PlainData.kt`
      (3 KB, no shape enum), `BackupZipEngine.kt`, `BackupEngine.kt`,
      `BackupScreen.kt`; the media keys are not currently in a shape registry and
      would restore unreadable. Port the shape enum and registry.

- [ ] M18. Onboarding can be skipped. Upstream added a "later" action on the
      model-setup step so a user with no key can enter chat (chat then warns that a
      model is still missing), removed the main-model card until a provider exists,
      and rewrote the step copy. Shiina: `app/onboarding/Onboarding.kt`,
      `app/settings2/ModelsParityRoot.kt`. Add the skip action and the ordering fix.

## Part D4 — voice

- [ ] M19. Read-aloud page. Upstream rebuilt read-aloud: no character cap (the old
      cap truncated long answers), the reply is segmented into sentences, the next
      segment is synthesised while the current one plays, and the streaming and
      save-audio toggles are gone; the page shows the full text with play, pause,
      and stop. Files: `app/voice/ui/ReadAloudPage.kt`, `app/voice/SpeechSplit.kt`.
      Shiina: `app/voice/ReadAloudController.kt` (2.5 KB) plus TTS models in
      `core/model/TtsModel.kt`, `GeminiTtsModel.kt`, `OpenAiSpeechModel.kt`. Needs a
      real page, the length cap removed, and sentence-segmented pre-synthesis.
      Overlaps polish P153/P155 style work.

- [ ] M20. Speech input page redesign. Upstream reduces the input page to three
      choices: off, this phone (system STT, installed voice packs, one row linking to
      the pack page), and one group per provider; the previous pile of online models,
      offline packs, fallback chains, and a separate "other speech services" entry is
      gone. Files: `app/voice/ui/SpeechInputPage.kt`, `app/voice/VoicePacks.kt`
      (entry points), plus 13 language string sets. Shiina:
      `app/voice/SpeechModels.kt`, `VoicePacks.kt`, `VoicePrefs.kt`,
      `VendorAsrSession.kt`, `SherpaOnnxBackend.kt`. Depends on the persisted active
      STT choice already listed in polish P153.

- [ ] M21. Drop voice-pack import-from-file and copy-URL. Upstream removed both
      entry points and their strings (the download already happened elsewhere).
      Shiina: `app/voice/VoicePacks.kt`, `app/settings/*` pack pages. Confirm no
      dangling menu item or dead string remains, then remove.

- [ ] M22. Move PCM helpers and sentence splitting into core. Upstream moved
      the PCM helpers (WAV header, parse, resample, level) into
      `core/model/Pcm16.kt` and sentence splitting into `app/voice/SpeechSplit.kt`
      replacing the old cascade splitter. Shiina keeps `app/voice/Pcm16.kt` (4.5 KB)
      and `PartialStitch.kt` in the app module. Move the pure parts into Core so they
      are JVM-testable per agents.md section 1, and delete the app-side duplicate.
      Pairs with M19.

- [ ] M23. Realtime read-aloud migration (upstream branch, not in main). Upstream
      branch `fix/openai-tts-retirement` retires the `gpt-4o-mini-tts` / `tts-1`
      family (retiring 2027-01-06, no `/audio/speech` replacement) by moving read
      aloud to Realtime (`gpt-realtime-2.1-mini`) and migrating stored read-aloud
      models. Shiina: `core/model/OpenAiSpeechModel.kt`, `app/voice/RealtimeVoice.kt`.
      Track upstream; do not implement until it lands or the user asks.
      [2026-12-23 audit: still blocked/upstream. No gpt-4o-mini-tts /
      tts-1 / gpt-realtime strings exist in Shiina sources today, so there
      is nothing to migrate; the realtime transport itself is unwired
      (see W13). Do not implement until the upstream branch lands.]

## Part D5 — settings shell, UI, phone control

- [ ] M24. Sidebar reorder plus one-time order migration. Upstream puts the
      AI-access entry, messaging channels, browser, saved tasks, and scheduled tasks
      at the top, moves files, mini apps, calls, and the teach page under a "more"
      group, and migrates a previously saved custom order exactly once. Files:
      sidebar/drawer order code and preference migration. Shiina:
      `app/chat/ChatDrawer.kt` (52 KB), `app/settings2/SettingsDestinationIndex.kt`,
      `app/settings2/SettingsHomeRoot.kt`. Needs the migration so existing installs
      do not keep the old order.
      [2026-12-16 D5: code-landed. Sidebar order and the one-time migration were already
      implemented: `chat/DrawerActions.kt` (`orderedDrawerKeys` + `RAISED_DRAWER_NAV_KEYS`, the migration
      fires exactly once while a saved order lacks "connect") and `chat/ChatDrawer.kt`
      (`DRAWER_NAV_MAIN`/`DRAWER_NAV_MORE` split the drawer into the top group and the "more" group).
      Pinned by `app/src/test/kotlin/com/example/shiina/chat/DrawerNavOrderTest.kt`.]

- [ ] M25. Trailing list values must not be capped by a fixed ratio. Upstream
      replaced a hardcoded 52 percent cap (which clipped a short value on a long
      empty row) with a demand-based three-slot layout, pinned by a new instrumented
      test. Files: list row component plus `RowTrailingWidthTest.kt`. Shiina:
      `app/ui/components/*` row components; add the slot rule and the test.
      [2026-12-16 D5: code-landed. `app/ui/components/RowSlots.kt` carries the demand-based
      three-slot trailing rule as the pure `rowTrailingWidths(avail, gapPx, titleNeed, trailNeed)` - no
      fixed-ratio cap. Pinned by the JVM port
      `app/src/test/java/com/example/shiina/ui/components/RowTrailingWidthTest.kt` (upstream's test is
      instrumented Compose; `:app` has no Compose UI-test dependency and none was added).]

- [ ] M26. One interaction language across the AI-connection pages. Upstream limits
      the pages to three shapes: navigate rows with a chevron, actions as a grey
      pill, destructive as red text, with descriptions only in the card footer.
      File: `app/mcp/ui/ConnectAiPages.kt`. Shiina: `mcpbridge/ComputerRoot.kt`,
      `RelayRoot.kt`, shared components under `app/ui/components`.
      [2026-12-16 D5: code-landed. `mcpbridge/RelayRoot.kt` (Save/Pair/Probe/Start/Stop server) and
      `mcpbridge/ComputerRoot.kt` converted from `ShiinaButton` to `RowPill` actions;
      `ui/components/RowShapes.kt` is the shared shape set. Verified: zero `ShiinaButton` references
      remain in either file, so no fourth button shape is left on the AI-connection pages.]

- [ ] M27. Settings first frame (upstream branch, not in main). Branch
      `fix/settings-first-frame`: grouped cards render in their final state on the
      first frame (icons no longer pop in, and the footnote no longer arrives a frame
      later and pushes the groups below it). Shiina: `app/settings2/*Root.kt`,
      settings shell. Track upstream; adopt when it lands.
      [2026-12-23 audit: still blocked/upstream. No first-frame settings
      symbols in Shiina today; grouped-cards-first-frame is upstream
      branch fix/settings-first-frame (not in main). Track under W15.]

- [ ] M28. Phone setup guide, one thing per screen. Upstream rebuilds the guide as:
      open accessibility, then auto setup ticking each item as it lands, then one of
      ready, a manual list, or "start once with a computer" with a copyable command
      block; manual setup moves behind an overflow menu; auto setup stops instead of
      opening wireless debugging on systems that lack it. Shiina:
      `app/setup/PhoneSetupFlow.kt` (47 KB), `DeveloperOptionsNavigator.kt`,
      `PairingCoordinator.kt`, `cap/phone/setup/*`,
      `app/settings2/AppAccessRoot.kt`. Split the flow and add the per-item tick.
      [2026-12-16 D5: code-landed. `cap/phone/setup/AssistedDeveloperSetup.kt` gained
      `AssistOutcome.NeedsComputer`: auto setup stops after USB debugging when
      `DeveloperSettings.wirelessDebuggingMissing` and returns to the foreground on
      `Failed|NeedsComputer`; `settings/ui/PhoneSetupScreen.kt` maps `NeedsComputer` to `usbAsked = true`
      (the existing usbFallback computer route). NEW `settings/ui/PhoneSetupScreens.kt` ports upstream's
      `SetupScreen` enum (Start/Ready/Running/Computer/Checklist), `SetupScreens.pick` (upstream
      when-order preserved, incl. `BEFORE_COMPUTER`), `AutoProgress`, and the hero/ring/run-list/
      computer-command composables adapted to ShiinaColors/ShiinaType;
      `settings/ui/PhoneSetupContent.kt` renders the centred one-thing-per-screen flow with per-screen
      bottom buttons; `manualPicked` covers manual entry from Running.]

- [ ] M29. Unlock consolidation. Upstream collapsed everything into one switch
      (Settings, phone actions, "screen wake and unlock", default on) honoured by the
      assistant itself, schedules, channels, the computer path, and web AIs; channel
      unlocking stays owner-direct-message only; history reading is no longer a
      switch; the two old switches and each channel's unlock grant file are migrated
      and then deleted. Files: remote/relay switch code plus the migration.
      Shiina: `app/remoteapp/AndroidDeviceAccess.kt`, `RemoteHostHolder.kt`,
      `app/channels/*`, and the unlock work already queued in polish P31/P32
      (`TaskGate` LOCKED, `TaskUnlockPolicy`, `TaskRelockHost`). Do this together
      with those polish items, not twice.
      [2026-12-16 D5: code-landed. One switch, `device/UnlockSwitch.kt` ("Screen wake and unlock",
      default on, one-time migration from the two legacy switches), now governs everything:
      `keepalive/TaskUnlockPolicy.kt` (local = `UnlockSwitch.enabled && PhoneOpsPrefs.hasUnlockCredential`,
      remote = `UnlockSwitch.enabled`), `remoteapp/AndroidDeviceAccess.kt` `RemoteDeviceAccessStore`
      (`enabled`/`localEnabled` both read the switch), `settings/PhoneOpsScreen.kt` +
      `settings/PhoneOpsStores.kt` (old "Wake screen for tasks" switch replaced); the duplicate switch
      was removed from `mcpbridge/ComputerRoot.kt`. Verified: `getWakeForTask`/`setWakeForTask`/
      `remoteEnabled(` have no call sites outside their own store files (`settings/PhoneOpsPrefs.kt`,
      `keepalive/RemoteUnlockStore.kt`) and the one-time migration read inside `UnlockSwitch.migrate`.]

- [ ] M30. Injection-denial reporting. Upstream branch `fix/key-inject-denied`
      detects a refused key injection (missing INJECT_EVENTS, e.g. a vendor
      debug-security switch), reports the real reason in self-check, diagnostics, and
      task results, and names the vendor switch to flip. Shiina:
      `app/selfcheck/SelfCheckRunner.kt`, `SelfCheckRoot.kt`,
      `app/diagnostics/*`, `app/cap/phone/*`. Related upstream branches:
      `fix/unlock-inject-denied`, `fix/unlock-biometric-first` (biometric-first
      lockscreen navigation success per step, plus a non-touch credential switch).
      Treat as one item: denial detection plus unlock fallback.
      [2026-12-16 D5: code-landed (denial detection + switch naming; the biometric-first
      unlock-fallback half of the related branches stays tracked under W16).
      `core/device/shell/KeyInjection.kt` names the vendor switch (`VENDOR_SWITCH` = "USB debugging
      (Security settings)") in its diagnostics strings; `selfcheck/SelfCheckRunner.kt` gained a
      "Key injection (helper)" row via `PhoneServices.of(app)?.hub?.shell?.value?.keyInjectState()`;
      `diagnostics/DiagnosticsSheetRoot.kt` gained a "Key injection" ListRow via
      `keyInjectionState()`; `core/src/main/resources/prompts/feedback/tools.md`
      `failure.key_inject_denied` + `key_inject_denied` now name the switch and the helper-restart
      step.]

- [ ] M31. Fullscreen detection and a single system-UI constant. Upstream adds a
      fullscreen-app detector for accessibility targeting and one `SYSTEM_UI`
      package constant used everywhere. Files: `app/cap/phone/a11y/FullscreenApp.kt`,
      `app/device/SystemPackages.kt`. Shiina: `app/cap/phone/*`, `app/device/*`.
      Check whether an equivalent constant is duplicated before adding.
      [2026-12-16 D5: code-landed. `cap/phone/a11y/FullscreenApp.kt` and `device/SystemPackages.kt`
      already existed (fullscreen detector + `SYSTEM_UI` constant); the three remaining
      `"com.android.systemui"` literals were deduped onto the constant: `a11y/MainSplashSkip.kt`,
      `a11y/ScreenAccessibility.kt` (its private alias now reads `SystemPackages.SYSTEM_UI`),
      `chat/PhoneToolsHost.kt`. Verified: the literal survives only inside `SystemPackages.kt` itself.]

## Part D6 — engineering, CI, docs

- [ ] M32. Logging rule. Upstream routes all warnings and errors through one logger
      so they reach the diagnostic bundle, replacing bare framework logging, pinned
      by a lint-style test. Shiina: no such logger; logs are raw. Decide whether to
      port (needs an approved plan since it touches many files).
      [2026-12-16 D6: deferred, not ported. Shiina has the ring half (`app/diagnostics/DiagLog.kt`,
      200 entries mirrored to `files/diag/diag.log.json`) but no `w`/`e` entry points, so the sweep
      would be 168 bare `Log.w`/`Log.e` call sites: 108 in `app/cap/**` plus `app/task` (20),
      `app/keepalive` (11), `app/files` (8), `app/channels` (8) and 12 more across a11y, backup,
      browser, capsule, chat, miniapps, notifications. All of those are outside the D6 ownership (and
      `app/channels` is another agent's). A lint-style test enforcing the rule cannot land before the
      sweep, and a partial sweep leaves CI red, so this needs its own approved plan against the whole
      app, not a D6 slice.]
      [2026-12-23: code-landed. `diagnostics/DiagLog.kt` gained `warn(tag, message, error)` /
      `error(tag, message, error)` (M32 single logger, entries land in the diagnostic ring and
      bundle). Every `Log.w`/`Log.e` call site in `app/src/main` now routes through it; bare
      `Log.` warning/error calls remaining: 0 (verified by grep; `Log.i`/`Log.d` info/debug kept,
      as upstream's rule covers warnings/errors).]

- [ ] M33. Device identity single read. Upstream reads the build fields once and
      derives one model-name spelling used by feedback, diagnostics, self-check, and
      update ABI, and prewarms the profile at startup. Shiina: `app/device/*`,
      `app/selfcheck/*`. Align so vendor-specific hints (M30) are not duplicated.
      [2026-12-16 D5: code-landed. Four direct `Build.MODEL`/`Build.MANUFACTURER` readers now go
      through `device/DeviceProfiles.identity`/`family`: `cap/phone/shell/ShellCallAudio.kt`
      (`MUTE_SILENCES_UPLINK` = `DeviceProfiles.family.callMuteSilencesInjectedUplink`),
      `settings/AppFacts.kt` (`deviceFacts`), `cap/phone/shell/adb/AndroidAdb.kt` (adb identity name
      `"shiina@${DeviceProfiles.identity.modelName}"`), `chat/PhoneDataPort.kt` (device json `model` =
      derived `modelName`). `ShiinaApp.kt` prewarms `identity`/`family`/`current` once at startup
      (`LaunchedEffect` + `Dispatchers.IO` + `runCatching`). Verified: outside `DeviceProfiles.kt`
      itself no `Build.MODEL`/`BRAND`/`PRODUCT`/`DEVICE`/`MANUFACTURER` read remains in `app/src`;
      core `device/DeviceProfile.kt` only mentions Build in doc comments and takes the fields as
      parameters, matching upstream.]

- [ ] M34. App host split. Upstream split the application host into a media holder,
      a chat assembly factory, and a startup chore list. Shiina: `app/ShiinaApp.kt`.
      Optional structural item; only if it removes real duplication.
      [2026-12-16 D6: no-op, nothing to split. Upstream's three pieces already live in their own files
      here: media playback and read-aloud in `app/voice/ReadAloudPlayer.kt` + `app/media/*` (nothing
      media-shaped in `ShiinaApp.kt`), the chat assembly is `chat/ChatState` (one `remember`, not 160
      inline lines), and the host's startup work is 9 `LaunchedEffect` + 8 `DisposableEffect`
      registrations that are each a distinct wire-up, not a repeated chore list
      (`PersonalHistoryImport`, remote host, relay sync, self-screen registry, capsule actions, ...).
      `ShiinaApp.kt` is a Compose nav host, not an Application; moving its registrations would rename
      files without removing one duplicated line.]

- [ ] M35. Single run-record store instance held by the app root (upstream replaced
      the previous store and a lazy instance with one instance owned by the
      application). Shiina: `app/runrecords/*`, `core/run/record/*`.
      [2026-12-16 D6: code-landed, not app-root-held. `RunRecordStore` and `RunEventsStore` were already
      Kotlin `object`s (one per process), but `RunEventsStore.metricsStore(context)` constructed a fresh
      core `RunMetricsStore` on every call (per finished run and per stats page) and the class
      documented "several instances may open the same file; they share one in-process lock" — that
      companion lock was the static table upstream removed. Now `metricsStore` hands out one
      process-wide instance and `RunMetricsStore` locks on its own instance field
      (core `RunMetricsStore.kt`, app `RunEventsStore.kt`). Deviation: the owner is the run-records
      module, not `ShiinaApplication` (Application); see the D6 report.]

- [ ] M36. Task learning driven by the run stream instead of 500 ms polling. Shiina:
      `core/learn/*`, `app/learn/*`. Check the current mechanism, then switch if it
      still polls.
      [2026-12-16 D6: checked, no-op. Nothing in Shiina polls for "a run is still going" before
      learning: `ChatLoopRunner.learnAftermath` is awaited inline on the run's own terminal path
      (ChatLoopRunner.kt:1047, IO dispatcher), so learning is already driven by the run it belongs to.
      `delay(500)` exists only in three UI refresh loops (keepalive, permission explainer, settings
      ticker), and `core/learn/*` has no `delay(` at all. Upstream's target — RunTeardown's
      `yieldToForeground = { while (service.hasActiveRuns()) delay(500) }` — has no Shiina counterpart
      to replace.]

- [ ] M37. Single pairing-code implementation. Upstream extracted the alphabet,
      parsing, and the pairing-command predicate into one module shared by Telegram,
      Discord, and Slack. Shiina: `app/channels/*` (three copies by design today, per
      the parity doc). Consolidate in core if the duplicates are byte-identical.
      [2026-12-16 D6: blocked by ownership — the duplicates are real and byte-identical, but every file
      that has to change is another agent's area. Shiina has the alphabet `ABCDEFGHJKLMNPQRSTUVWXYZ23456789`
      written three times (`channels/TelegramRuntime.generatePairCode` 9 chars via `byte % 32`,
      `DiscordRuntime.generatePairingSession` and `SlackRuntime.generatePairingSession` 6 chars via
      `nextInt(32)`), `extractPairCode` duplicated verbatim in `core/cap/discord/DiscordApi.kt` and
      `core/cap/slack/SlackApi.kt` (identical `!pair `/`/pair `/`pair ` normalisation), and
      `isPairingCommand` duplicated in `DiscordChannelAdapter`/`SlackChannelAdapter`. Upstream's fix is
      `core/run/ChannelPairing.kt` (commit ddc483130) plus edits in `app/channels/**` — a
      do-not-touch area here, as is the "!pair ${code}" copy in `app/settings2`. Hand this item to the
      channels owner with that commit as the source.]
      [2026-12-23 audit: code-landed elsewhere — `core/run/ChannelPairing.kt` is the single
      implementation (alphabet, generate, parse, matches, isPairingCommand, startPayload) and
      Telegram/Discord/Slack runtimes + adapters all call it via `ChannelPairing as Pairing`;
      no per-channel alphabet remains. No code change in this pass.]

- [ ] M38. Guard codes and export contracts as enums. Upstream turned guard codes
      into an enum with stable wire names (single source for emitter and mapper) and
      slimmed the export contract to an enum warning code with a registry map.
      Shiina: `core/safety/*`, `app/exporting/*`, `core/export/*`. Port the enum
      shape so wire names cannot drift.
      [2026-12-16 D6: export half code-landed, guard half blocked by ownership.
      Export: `ExportWarning.code` is now `ExportWarning.Code` with the wire names unchanged
      (`run_record_missing`, `timestamp_unknown`, `asset_missing`, `asset_unreadable`,
      `asset_too_large`, `asset_total_too_large`); the emitter (`core/export/ExportDocumentBuilder.kt`) and
      the text mapper (`ExportLabels.line`, new) both read the enum, and JSON writes `code.wire`, so the
      document and manifest output is byte-identical. The Markdown backend's inline string `when` and its
      private `yyyy-MM-dd HH:mm` formatter are gone (shared `ExportLabels.line`/`ExportLabels.time`), which
      is what upstream's HTML backend shared. Pinned by `core/src/test/.../export/ExportWarningTest.kt`.
      Guard: `GuardVerdict.code` is still a `String` in Shiina, and typing it as a `GuardCode` enum breaks
      every mapper — `core/agent/StopRules.kt` (`when (v.code)` on `"repeating_action"`, line 51),
      `core/agent/StuckAdvice.kt`, `core/agent/AgentLoop.kt`, `core/cap/sandbox/SandboxGuard.kt`
      (`GuardVerdict("sandbox_loop", ...)`) plus their tests. `core/agent/**` is a do-not-touch area, so the
      guard enum needs the agent owner; source is commit a4c1e0d2c (`GuardCode` in
      `core/safety/guard/OperationGuards.kt`, `LEADS` keyed by code, `repeating_action` + `GuardScope.loop`
      + `beforeAction` deleted).]

- [ ] M39. Remove dead feature flags and accessors. Upstream deleted hardcoded
      switch accessors and their dead branches, plus an attachment-limit constant and
      an unused app-muter flag. Shiina: `core/general/*` or wherever feature flags
      live, `app/settings/*`. Audit and delete only what is provably unused.
      [2026-12-16 D6: partial — only the superseded upgrade steps were left to remove. Shiina's
      `app/settings/FeatureFlags.kt` never had the hardcoded accessors upstream deleted (no
      `parallelMax`/`taskStepLimit`/`triggerRunMinutes`/`attachmentMaxBytes`/`workspaceMaxGb`/
      `keepScreenOn`/`muteTarget`/`animationsOffInTasks`), there is no attachment-limit accessor to
      collapse and `keepalive/AppMuter.kt` has no `enabled` flag, so those parts are no-ops. What did
      carry over: `SPEED_UPGRADES` v2–v5 set subsets of the six switches v6 sets in full, so only v6
      stays (upstream f0c77909a) — same end state for a first run, for an install that already applied
      v2–v5, and for a user who turned a switch off afterwards. Remaining settings accessors with no
      call site (e.g. `SettingsPrefs.getSpeechLanguage/getAnimations`) are not feature flags and are
      left alone: the voice ones are in someone else's in-flight area.]

- [ ] M40. CI and tooling. Upstream makes CI try the Google Maven mirror first
      (Maven Central returned 429 and killed the lint step; Gradle only falls to the
      next repo on 404), regenerates the lint baseline (379 down to 333), runs the
      catalog check in the check script, and de-networks the logo check. Shiina:
      `settings.gradle.kts` lists `mavenCentral()` before the GCS mirror (lines
      around 12-16), and `.github/workflows/build.yml` has no catalog check. Add the
      mirror ordering for CI and the check script entries. Note: ktlint adoption is
      already listed in `docs/polish-todo.md`; keep it there.
      [2026-12-16 D6: code-landed. `settings.gradle.kts` now resolves from the GCS Maven Central mirror
      first when `CI=true` and keeps `mavenCentral()` first locally with the mirror as fallback, in both
      `pluginManagement` and `dependencyResolutionManagement` (upstream b574ce5e7). Catalog check: Shiina
      has no `tools/check.sh`, so `.github/workflows/build.yml` gained an offline step
      `python3 tools/models/refresh-catalog.py --check` (before the SDK install) and the script gained the
      `--check` mode: it re-serializes the committed `core/src/main/resources/models/catalog.json`, requires
      byte equality with what the generator writes, and requires every provider URL in it to still be a
      preset. It never reaches models.dev — upstream's own de-networking lesson (ee14c5e13) applied to the
      one catalog Shiina has. Lint baseline regeneration does not apply: Shiina has no lint baseline file
      and no lint step (and ktlint stays in `docs/polish-todo.md`).]

- [ ] M41. Rebase the parity doc onto the new baseline. `docs/shiina-parity-todo.md`
      was audited against Shiina `7e2a24a35`; several Part A lines and residual notes
      now cite upstream files that have been deleted (the start-screen nebula, the
      MCP task log screen, the token budget dialog, the voice cascade sentence
      splitter, the app-side PCM file). Update the header baseline to `63f9853b4`,
      mark the moved targets, and cross-link this file.
      [2026-12-16 D6: done. `docs/shiina-parity-todo.md` header now reads "Upstream
      reference rebased 2026-12-16: `63f9853b4` = Mika v0.1.65 (versionCode 66)" and
      states that lines whose upstream target was deleted or moved carry an
      `[upstream 63f9853b4: ...]` note; six such notes are present (e.g. P15 token-budget
      dialog deleted, P64 start-screen nebula deleted). The header cross-links this file
      (`docs/shiina-delta-todo.md`) as the M1-M42/W1-W24 work list. Baseline rebase
      verified complete; no residual 7e2a24a35-only citations remain in the header.]

- [ ] M42. Adopt the upstream design prototypes as reference. Upstream added 16 HTML
      prototypes and two design/plan docs (architecture cleanup analysis, external-AI
      front desk). Copy the relevant ones into `docs/design/` when an item above is
      planned, so the approved plan can point at a visual source.
      [2026-12-16 D6: done, with a recorded deviation. `docs/design/` holds only
      `README.md` - the 16 HTML prototypes and 2 plan docs were NOT copied in, because
      every mockup carries hundreds-to-thousands of CJK characters and Shiina forbids CJK
      in files it writes (English-only). `docs/design/README.md` records this "indexed, not
      vendored" decision and maps each upstream prototype/plan path to the delta item it
      informs (M1-M6, M10, M13, M15, M16, M18-M20, M24, M28, M32-M39) plus the read-only
      worktree path to read them from. The deviation is the decision itself, not an
      omission; no prototype markup was pasted into Shiina, per the English-only
      constraint.]

## Part D7 — upstream branches to watch (not in main; do not implement yet)

- [ ] W1. Call templates: per-call templates stored encrypted on device, applied on
      the outgoing-call page with a pre-stored number, contact picker, plus a `scene`
      category parameter that adds one line to the call prompt.
      [2026-12-16 D7: resolved - base call templates are in upstream main
      (calls/templates/CallTemplateStore.kt, calls/ui/CallTemplatesScreen.kt) and Shiina
      already carries the counterpart (calls/CallStores.kt P168 PhoneCallTemplate with
      scene/number/contact, KeystoreKeyCipher-sealed; calls/CallPersonaTemplatesRoot.kt).
      Not via a numbered M item.]
- [ ] W2. Call downlink audio listen.
      [2026-12-16 D7: resolved - downlink capture is in upstream main
      (calls/CallMediaOps.kt fd("downlink")); Shiina counterpart at
      cap/phone/shell/ShellCallAudio.kt (VOICE_DOWNLINK downlink capture).]
- [ ] W3. Call persona (5 commits ahead).
      [2026-12-16 D7: resolved - call persona is in upstream main (calls/persona/*);
      Shiina counterpart at calls/CallStores.kt (CallPersona/CallPersonaStore) +
      calls/CallPersonaTemplatesRoot.kt (P167).]
- [ ] W4. Call audio-mode fallback.
      [2026-12-16 D7: still open - upstream main has a voice-call audio-route fallback
      (voicecall/VoiceCallAudioRoute.kt: setCommunicationDevice/speakerphone/
      MODE_IN_COMMUNICATION), but Shiina calls run on
      cap/phone/shell/StandardAudioPipeline.kt (local PCM) with no communication-device
      routing, so there is no counterpart to attach to. Not a small port.]
      [2026-12-23 audit: already landed. VoiceCallAudioRouter wires
      requestFocus + setCommunicationDevice (wired/speaker/earpiece) +
      MODE_IN_COMMUNICATION fallback and is driven from VoiceCall UI;
      SPEC order Bluetooth SCO > wired > speaker > earpiece with honest
      route notes. Remaining: device audio-route verify only.]
- [ ] W5. Model catalog refresh from the models.dev catalog (+77 / -60 / 52 changed
      rows, adds MiniMax M4 and others).
      [2026-12-16 D7: resolved - the refresh landed; upstream main catalog.json carries
      the MiniMax M4 row and Shiina's committed core/src/main/resources/models/
      catalog.json already has minimax-m4, with M40's offline refresh-catalog.py --check
      gate keeping it in sync (see above).]
- [ ] W6. Approve-for-whole-task: widen "allow for this whole task" to every
      confirmation except spending, and dial confirmations classified by number.
      [2026-12-16 D7: still open - upstream main widens approval to a whole-task scope
      (core confirmation logic + res/values-*/strings_confirm.xml confirm_allow_task);
      Shiina has no whole-task/approval-scope concept (grep clean). Cross-cutting
      confirmation flow, not a few-file change.]
      [2026-12-23 audit: already landed. Risk.taskWide + ConfirmationGate
      task grants + ConfirmDecision consumption + card options
      ("Allow this task") exist; spending stays excluded
      (WaitingConfirmation.taskWide, PhoneCallsCapability dial-by-number).
      Remaining: device verify of a whole-task grant.]
- [ ] W7. Volcano Ark plan presets (Coding plan and Agent plan; fall back to a trial
      call of a hand-typed model when the vendor lists none).
      [2026-12-16 D7: still open - upstream main adds Ark Coding/Agent plan presets
      (settings/ProviderPresets.kt, voice/model/VoiceVendors.kt,
      settings/ProviderKeySites.kt); Shiina's settings/VendorAbilities.kt has the ark
      vendor but not the plan presets or the trial-call fallback. Provider-catalog
      decision (M5/M6 territory), not a data-only port.]
      [2026-12-23 audit: still blocked/needs approval. VendorAbilities
      carries the ark vendor + base URL but no Coding/Agent plan presets
      and no trial-call fallback. Provider-catalog decision; do not invent
      presets without an approved plan. See Decisions.]
- [ ] W8. Standing rules: a stored user restriction must outrank a relayed
      instruction and a generic "use your judgment" fallback line.
      [2026-12-16 D7: resolved - standing-rule precedence is in upstream main
      (prompts/system/principles.md) and Shiina carries the same line
      (core/src/main/resources/prompts/system/principles.md:10).]
- [ ] W9. Browser fixes: P0, popups, app links.
      [2026-12-16 D7: resolved - popup/app-link handling is in upstream main and Shiina
      (browser/WebViewHost.kt: setSupportMultipleWindows(false), Intent.parseUri
      app-link, market: scheme). The unnamed "P0" fixes are not separately identifiable.]
- [ ] W10. Web answer grounding.
      [2026-12-16 D7: resolved - web-answer grounding is in upstream main
      (core/safety/verify/Grounding.kt, Verifier.kt, EvidenceLedger.kt) and Shiina
      carries the same package (core/src/main/kotlin/com/example/shiina/core/safety/
      verify/).]
- [ ] W11. Scheduled-task reschedule keeps the task paused.
      [2026-12-16 D7: resolved - Shiina carries the identical reschedule semantics
      (core/src/main/kotlin/com/example/shiina/core/general/ScheduleTask.kt:71 "edit and
      reschedule never turn a plan on or off; use op=pause/resume"; :145 "a paused
      schedule stays paused"), matching upstream main ScheduleTask.kt:71. No M-item needed.]
- [ ] W12. Mute verification while playing.
      [2026-12-16 D7: resolved - Shiina carries mute verification while playing
      (cap/phone/shell/ShellPlaybackOps.kt: "verify muted apps are truly silent; when
      PLAY_AUDIO cannot block them, layer a mute curve onto their players"). Upstream
      main's related piece is calls/TelecomMuteLease.kt.]
- [ ] W13. Voice account crashes: credential id derived from the account name,
      no throw from the test entry point, handshake refusal reported by status code.
      [2026-12-16 D7: still open - landed in upstream main (voice/model/
      VoiceAccountManager.kt, VoiceAccountResolver.kt, RealtimeSelectionController.kt)
      but Shiina lacks the whole realtime voice-account stack: voice/RealtimeVoice.kt
      documents the realtime session client as missing ("Transport not wired: no
      realtime session client class in this build"). Porting the crash-fixes needs that
      stack; not a small change.]
      [2026-12-23 audit: still blocked. RealtimeVoice.kt still documents
      the realtime session client as missing (configs validated/sealed
      only). W13 crash-fixes need the whole voice-model stack ported
      first — not a few-file change.]
- [ ] W14. Split-screen takeover: the screen region no longer collapses to zero height
      once the takeover has control, and tapping the region sends a gesture; input
      box weight and alignment unified.
      [2026-12-16 D7: still open - landed in upstream main (cap/web/WebTakeoverPage.kt,
      WebTakeoverActivity.kt, WebHandover.kt) but Shiina has no web-takeover page at all
      (precise grep for WebTakeover/TakeoverPage/TakeoverActivity is empty; the only
      "takeover" hits are MainScreenLog display-handover, ToolLabels Verb.CallTakeover,
      AppMuter). The split-screen takeover fixes have no Shiina counterpart surface; not
      a few-file port.]
      [2026-12-23 audit: still blocked. No WebTakeover/TakeoverPage/
      TakeoverActivity/WebHandover surface exists in Shiina today.]
- [ ] W15. Settings first frame (same as M27).
      [2026-12-16 D7: still open - same as M27. The settings-first-frame work is upstream
      branch fix/settings-first-frame, not in main 63f9853b4 (no first-frame symbols in
      upstream settings/ui or Shiina settings). Tracked under M27, which is itself still
      open.]
      [2026-12-23 audit: still blocked/upstream (same as M27).]
- [ ] W16. Unlock biometric-first (same as M30).
      [2026-12-16 D7: still open - DEVIATION from the M30 pointer. M30's close-out landed
      the denial-detection + switch-naming half and explicitly defers "the biometric-first
      unlock-fallback half ... [to] W16." Shiina's remoteapp/AndroidDeviceAccess.kt
      revealCredentialFallback() is a stub (= false, "Not ported (no KeyguardReveal helper
      in Shiina core)") while upstream main has the real KeyguardReveal-based
      implementation (device/AndroidDeviceAccess.kt + core/device/DeviceAccess.kt).
      Porting the fallback needs the KeyguardReveal/KeyguardFields helper layer (candidate
      collection, largest-target click, digit-key exclusion) - not a small change. Stays
      open.]
      [2026-12-23 audit: still blocked. revealCredentialFallback() is
      still the honest `= false` stub (no KeyguardReveal helper in core).
      Porting needs the helper layer — a deliberate port, not a seam.]
- [ ] W17. Unlock injection denied (same as M30).
      [2026-12-16 D7: resolved via M30 (see above) - unlock key-injection denial is
      detected: core/device/DeviceAccess.kt keysRefused() -> KEYS_REFUSED
      ("key_inject_denied") in the device-access/unlock path.]
- [ ] W18. Key injection denied (same as M30).
      [2026-12-16 D7: resolved via M30 (see above) - key-injection denial is reported:
      core/screen/uistate/KeyInjectDenied.kt, core/selfcheck/SelfCheck.kt + SelfCheckRunner
      "Key injection (helper)" row, cap/phone/shell/KeyInjection.kt keyInjectState,
      diagnostics/DiagnosticsSheetRoot.kt row, prompts/feedback/tools.md
      failure.key_inject_denied.]
- [ ] W19. Connect-AI UI, one extra commit past what landed in main.
      [2026-12-16 D7: still open - branch residual. The base Connect-AI UI is in upstream
      main (mcp/ui/ConnectAiPages.kt) and Shiina (M26 interaction language code-landed;
      M5/M6 pages still open above); the watch's "one extra commit past what landed in
      main" is a branch delta not present in 63f9853b4, so it stays open as a branch-only
      residual.]
- [ ] W20. Relay OAuth worktree, 4 commits ahead (feeds M2).
      [2026-12-16 D7: still open - feeds M2. The RemoteOAuth primitive is in upstream main
      and Shiina (core/remote/RemoteOAuth.kt), but M2 (the full on-phone OAuth service:
      consent page, grant/token store, revoke UI, endpoints) is not yet landed/annotated in
      Shiina, and the watch's 4-commit worktree delta is branch-only (not in 63f9853b4).
      Stays open feeding M2.]
- [ ] W21. Direct task card in chat (feeds M10).
      [2026-12-16 D7: still open - feeds M10. Shiina has a direct task card
      (chat/DeskCards.kt DeskTaskCardView) and upstream main has the task-card surface
      (chat/ui/ChatCards.kt), but M10 (unified origin-aware rendering + collapsed result
      line) is not yet landed/annotated in Shiina. Stays open feeding M10.]
- [ ] W22. Install-blocked documentation (Play Protect and vendor auto-block flows).
      [2026-12-16 D7: still open - not owned here. Shiina has no user-facing install/FAQ
      documentation surface (its docs/ are internal parity/delta/polish trackers; "Play
      Protect" appears only in this watch's own text), so the install-blocked documentation
      has no counterpart to extend. It is release documentation, not a code port.]
- [ ] W23. README download button and star guide.
      [2026-12-16 D7: still open - not applicable / not owned. Upstream README carries a
      download-APK button + star guide for its public release; Shiina is a private
      recreation (com.example.shiina) with no public release or download channel, so a
      download button + star guide does not apply.]
- [ ] W24. Refresh pass: any of the above that has landed in main by the next fetch.
      [2026-12-16 D7: still open - standing meta-watch. Evaluated per fetch; this pass
      (2026-12-16) applied it across W1-W23 against upstream main 63f9853b4.]

---

## Decisions needed before implementation

> **2026-12-23 audit addendum (exact approvals needed — nothing below was
> implemented without them):**
>
> 1. **Haze (POLISH P77)** — approve adding the Haze dependency
>    (`gradle/libs.versions.toml` + `Modifier.glass` consumer in
>    `DrawerGlass.kt`), naming the version and limiting scope to the
>    drawer bottom bar, or accept flat `Surface(c.glass)` permanently.
>    No Haze module exists today; no fake blur seam was added.
> 2. **ktlint/detekt (POLISH housekeeping)** — approve (a) ktlint plugin
>    + version + `.editorconfig` ruleset wired into the `build` job
>    only, or (b) detekt, or (c) neither. No config files added.
> 3. **Tailscale sidecar (M1)** — approve vendoring/building the Go
>    companion (`companions/tailscale` + `libshiinats.so` arm64) so the
>    already-landed `TailscaleNode` UI gets a real binary, or keep the
>    self-hosted gateway only (current honest fallback).
> 4. **CI promotion (P240)** — approve running `a11y-screenshot` on
>    every push to main (emulator cost) or keep PR/manual-only.
> 5. **Ark plan presets (W7)** — approve the preset list + trial-call
>    fallback semantics before any `VendorAbilities` edit.
> 6. **Eval runner (P240)** — approve an app-side runner binding
>    `EvalTask` -> `ChatLoopRunner` plus core/eval JVM tests; the
>    instrumented half already runs in CI on PRs.
>
> Items NOT needing new approval (code-landed, device-verify only):
> M2 OAuth, M3 desk tools, M4 token registry, M5 connect copy, M6 hub,
> M7 handshake/ofWire + RemoteStatusWireTest, P24 promotion,
> devtools verify, W4 audio router, W6 whole-task grants, ChannelPeer
> unlock producer (landed this pass).
> Items blocked on upstream branches: M23 (realtime TTS retirement),
> M27/W15 (settings first frame), W13 stack prerequisite, W14 surface
> prerequisite, W16 KeyguardReveal layer.


1. Go sidecar plus vendored native library for in-app Tailscale (M1): approve,
   vendor, or keep the self-hosted relay only.
2. External-AI tool surface (M3): ship the three-tool desk bridge or keep the wide
   `shiina_*` surface.
3. Token budget (M14): delete to match upstream, or keep a meter Shiina already has.
4. Logging port (M32): worth the wide diff or not.

## Verification for every item

- `./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug` through CI, then
  the device pass on `192.168.43.1:5555` (screencap on EMUI returns empty; use the
  text-dump fallback as recorded in `docs/polish-todo.md`).
- No hardcoded or placeholder state left behind; every removed upstream file must be
  named in the item's close-out note.
