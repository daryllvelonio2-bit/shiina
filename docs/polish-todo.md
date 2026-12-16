# Shiina polish todo (created at parity close-out, 2026-12-16)

Everything below is a residual gap found by the 2026-12-16 code audits
(HEAD `93306f7`, CI run 49730297555 green). Parity items in
`docs/shiina-parity-todo.md` are checked code-landed; the gaps here are
either behind `[x]` lines or on the four unchecked lines (P4, P25,
P240, A45). Work top-down; each item names the exact missing piece.

## Device verification (do first — blocks "done" per agents.md §3)

- [x] A45/P240: run `.verify/desk_test.py` end-to-end on the Huawei
      (192.168.43.1:5555) to a real PASS (persisted completed turn).
      [done 2026-12-16 run2 PASS exit 0, runId desk:05468f56-…;
      run1 failure was IME autocapitalization breaking the script's
      case-sensitive marker check — fixed case-insensitive; evidence
      .verify/shots-20261216-172250/ + desk-a45-run2.log]
      Known blocker was IME tap propagation into the composer;
      `ChatComposer` gained a fix in the parallel session — verify
      with the automated script, not only manually. Screencap on
      EMUI returns empty; text-dump fallback is committed evidence.
- [ ] P240: execute `EvalHarnessTest` (androidTest, 6 tests) on a
      device or emulator; consider a connected CI job
      (`.github/workflows/build.yml` has none). The instrumented
      tests currently only round-trip stores.
- [ ] Device screenshot pass: chat states (empty/streaming/Needs-you/
      done/failed), task cards, drawer (open/search), settings shell
      + sub-pages, run detail + sources zoom, takeover overlay,
      voice packs enable + offline Listen on arm64, SpeechModels
      vendor Listen row. Install the CI `shiina-debug-apk` artifact.
- [ ] P24: device-verify chat-send promotion (send from chat with
      screen off / app backgrounded; service run completes, card
      updates via the ChatRunSpec bridge; watchdog fallback when the
      service start is refused).

## P4 residuals (model routing)

- [ ] Role->group binding: Shiina persists `RoleChoice` per role
      (Off / SameAsMain / Config / Group) in `RoleChoices`; Shiina
      stores only model-id strings (`SettingsPrefs.lightModel`,
      `visionChoice`). Persist light/vision group ids, add group
      options to the role picker, and build Light/Vision `GroupPool`s
      in `ChatLoopRunner` (today: single builds; Main already pools).
- [ ] Consume `TaskModelSnapshot`/`RunModels` in the runner: extend
      `RunModels` with `decision` + `visionFallbacks` (Shiina parity),
      replace the hand-rolled resolution block in `ChatLoopRunner`
      (~430-622), or delete the dead types + their tests.
- [ ] Per-role reasoning efforts: Shiina persists
      `RoleChoices.reasoningEfforts` (map per role, validated against
      model levels). Shiina has only a global effort
      (`ThinkingChoice.globalEffort`); `effectiveRoles` accepts a
      `reasoningEffortByRole` map nothing feeds. Needs store + UI.
- [ ] Child runs: child `AgentLoop` in `ChatLoopRunner` gets no
      router/routes/fallbacks (pool failover only). Mirror main-run
      wiring if light/replay parity for children is wanted.

## P25 (stage class parity)

- [x] Decide: accept the documented functional equivalent
      (`core/run/StagedPipeline.kt` name->owner mapping; prep in
      `AgentLoopPrep`, assembly in `RunAssembler`, interleaved
      tool/agent in `AgentLoop`, teardown in runner finally) or add
      thin `Run*Stage` wrapper classes delegating to those blocks.
      `StagedPipeline.executePerRun` currently has no prod caller.
      [decided 2026-12-16: ACCEPT-EQUIVALENT — P25 checked in
      shiina-parity-todo.md on the StagedPipeline declaration; no
      wrapper classes. `executePerRun` remains the ordering guard
      host code may adopt, not a live pipeline driver.]

## P31/P32 residuals

- [ ] ConfirmationNotifier stale-request guard (Shiina
      `EXTRA_REQUEST` + per-request intent data): Shiina confirm
      PendingIntents carry only the run key, so a tap on a superseded
      confirmation notification can answer the *next* confirmation.
      Add `ConfirmationNotifier.intentData`, stamp it on confirm
      intents in `TaskNotifications.serviceAction`, and check it in
      `TaskService` ACTION_CONFIRM against `requestKey(state)`.
- [ ] Unlock-drive gate (Shiina `TaskGate` LOCKED): Shiina never emits
      `GateReason.locked()`/WAITING_UNLOCK and nothing calls core
      `DeviceAccess.unlock*`. Wire: lock-state check at run start /
      screen-observe -> park at WAITING_UNLOCK ->
      `TaskUnlockPolicy.authorization(...)` as the `authorized`
      lambda -> on success `TaskRelockHost.onUnlocked()` so the
      relock obligation actually arms. Origin mapping: Ui=local
      levers, Mcp=RemoteUnlockStore, Trigger=core rule, Channel=
      per-channel check (`ShiinaChannels`).
- [ ] `AppsAfterTaskEnd.finish(...)` has no caller: needs the
      virtual-display host (shell + displayId + marks) that Shiina's
      main-screen a11y path does not have. Revisit with P131-style
      virtual display work.
- [ ] `AppMuter.check(displayId)` periodic feed not wired (only
      beforeOpen/opened/notOpened + restoreAll are). Call site: the
      runner's observe/screen-refresh path with the main display id.
- [ ] `ScreenControl` UI routing: takeover UI drives `ManualControl`
      directly (keeps long-press). `A11yScreenControl` exists as the
      host surface; routing the UI through `touchScreen` would lose
      long-press unless the interface grows it. Decide explicitly.
- [ ] P37 residual: signed-in account model pick UI in
      `ModelsParityRoot` Accounts section (consumption exists in
      `ProviderModelFactory.resolveAccountFallback`).
- [ ] P41 residual: key-pool rotation UI / round-robin consumption
      (pooled sealed keys exist; rotation surface does not). P236
      remainder: sweep audit of other secret stores (memory, personas,
      templates, call transcripts) for SecretEnvelope coverage.

## P62 residual

- [ ] Run-scope core media ids: `ActionRecorder.nextShot()` restarts
      at 1 per run, so `SourcePixelStore` frames collide last-writer-
      wins across runs (documented in the store). Carry the run id on
      the `RunSink.media` channel (core change) and key disk frames
      by run. Interim mitigation already landed: run-scoped
      `RunEventsStore.screenFile` fallback at both call sites.

## P77 residual

- [ ] DrawerGlass Haze glass fidelity: Shiina uses Haze blur +
      press-scale + glow (`Modifier.glass`); Shiina is a flat
      `Surface(c.glass)`. Adding Haze is a new dependency (check
      Shiina's catalog version, add to `gradle/libs.versions.toml` per
      agents.md §1) — needs an approved plan first (§0).

## P131 residuals (runtime, non-blocking)

- [ ] Network ledger starts lazily on first capture/wait, so
     navigate-settled can miss earlier traffic. Start the tracker at
      tab attach if the cost is acceptable.
- [ ] `devtools_unavailable` remains the honest answer whenever
      neither the direct socket nor the Shizuku relay attaches;
      verify on device with WebView debugging enabled.

## P153 residual (composer voice routing)

- [ ] STT selection model + composer/capsule PCM routing. Shiina has a
      voice-model catalog (`SttSelection`: Auto/Off/System/Model(ref))
      feeding `HoldToTalk` a `SpeechSession`. Shiina needs: persisted
      active STT choice (device-offline pack vs named vendor config
      vs system), precedence rules, then `VoiceInputController`
      branches to sherpa (`transcribeEnabledPack` streaming) or
      `vendorSttSession(...)` instead of `SpeechRecognizer` only.
      `VoicePrefs` has vendor configs but no active-selection pref.

## P203 residuals (MCP/relay)

- [ ] Download scope: `shiina_download_file` currently serves only
      card/bubble audio+video of the active conversation (photos
      excluded). Widen via the run-record export source.
- [ ] `/history/*` + web companion console are null (honest 404s).
      Implement `RemoteHistory`/`RemoteCompanion` over
      `ConversationStore` if the web companion is wanted.

## P225 residuals (settings shell)

- [ ] In-page focus consumption: shell/deep links now carry the
      focus entry id as the nav param, but target pages ignore it.
      Shiina's `FocusTargetHost` scrolls+highlights the named control.
      Feature routes cannot carry it yet (param = feature key).
- [ ] Coarse host targets land on generic parents: Wechat/Telegram/
      Discord/Slack -> Messaging channels (needs channel param),
      `SandboxRoot` unwired (target Runtime), `Recommendations` ->
      SavedTasks, `ProactiveDiag` -> Read notifications,
      `CapsuleEntries` -> Floating capsule. Give each its own route.
- [ ] FeaturePages mount of DeviceDirectories still passes only
      `onBack` (Route mount opens Files; align both).

## Housekeeping

- [ ] `docs/shiina-parity-todo.md` still contains mid-flight sync
      annotations that contradict final lines (e.g. P62 "[x] ...
      blocked" within one line). Optional cleanup pass mapping each
      line to its close-out note.
- [ ] Lint/format: no ktlint/detekt is configured. Consider adding
      ktlint to CI (new dependency — approved plan per agents.md §0).
