# Shiina polish todo (created at parity close-out, 2026-12-16)

> **Polish sync 2026-12-23 (code pass, no local build):** most items below
> were already code-landed in later IMP waves and are now annotated inline
> with `[code-landed]`; the remaining `[ ]` items are device-only or
> new-dependency (Haze/ktlint) decisions. See git diff for this pass:
> Role->group pools, TaskModelSnapshot decision consumption, per-role
> efforts store+UI, child router/routes/fallbacks + child media sink,
> unlock-drive gate + relock arming, AppMuter.check feed,
> AppsAfterTaskEnd.finish caller (virtual-display path), account model
> pick UI, key-pool rotation UI, run-scoped media ids, /history +
> companion console wired, STT selection + VoiceSource routing,
> shiina_download_file scope (photos/screens/out), lazy network tracker
> start, in-page focus consumption (incl. Feature `#focus:` carrier),
> coarse channel/Sandbox/Recommendations routing, DeviceDirectories
> mount params aligned. Device-only leftovers stay unchecked below.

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
     [2026-12-23 audit: CI half already landed — build.yml `a11y-screenshot`
     job runs connectedDebugAndroidTest for a11yregression.* + evalharness.*
     (PRs + manual only; promote-to-push is a CI-cost decision). Remaining:
     actual emulator/device execution + scripted end-to-end runner
     (EvalTask -> ChatLoopRunner) with core/eval JVM tests. Blocked: needs device.]
- [ ] Device screenshot pass: chat states (empty/streaming/Needs-you/
      done/failed), task cards, drawer (open/search), settings shell
      + sub-pages, run detail + sources zoom, takeover overlay,
      voice packs enable + offline Listen on arm64, SpeechModels
      vendor Listen row. Install the CI `shiina-debug-apk` artifact.
     [2026-12-23 audit: emulator golden half already landed
     (A11yScreenshotRegressionTest + ci/screenshot-regression/README.md).
     Remaining is the physical-device pass (arm64 voice packs, takeover).
     Blocked: needs device.]
- [ ] P24: device-verify chat-send promotion (send from chat with
      screen off / app backgrounded; service run completes, card
      updates via the ChatRunSpec bridge; watchdog fallback when the
      service start is refused).
     [2026-12-23 audit: code already landed (awaitServiceClaim +
     ShiinaApplication.createRunner claim bridge + direct fallback).
     Only device verification owed. Blocked: needs device.]

## P4 residuals (model routing)

- [x] Role->group binding: [code-landed] Shiina persists `RoleChoice` per role
      (Off / SameAsMain / Config / Group) in `RoleChoices`; Shiina
      stores only model-id strings (`SettingsPrefs.lightModel`,
      `visionChoice`). Persist light/vision group ids, add group
      options to the role picker, and build Light/Vision `GroupPool`s
      in `ChatLoopRunner` (today: single builds; Main already pools).
- [x] Consume `TaskModelSnapshot`/`RunModels` in the runner: [code-landed; decision now on RunModels.decision] extend
      `RunModels` with `decision` + `visionFallbacks` (Shiina parity),
      replace the hand-rolled resolution block in `ChatLoopRunner`
      (~430-622), or delete the dead types + their tests.
- [x] Per-role reasoning efforts: [code-landed] Shiina persists
      `RoleChoices.reasoningEfforts` (map per role, validated against
      model levels). Shiina has only a global effort
      (`ThinkingChoice.globalEffort`); `effectiveRoles` accepts a
      `reasoningEffortByRole` map nothing feeds. Needs store + UI.
- [x] Child runs: [code-landed; router/routes/fallbacks + media sink] child `AgentLoop` in `ChatLoopRunner` gets no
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

- [x] ConfirmationNotifier stale-request guard [code-landed] (Shiina
      `EXTRA_REQUEST` + per-request intent data): Shiina confirm
      PendingIntents carry only the run key, so a tap on a superseded
      confirmation notification can answer the *next* confirmation.
      Add `ConfirmationNotifier.intentData`, stamp it on confirm
      intents in `TaskNotifications.serviceAction`, and check it in
      `TaskService` ACTION_CONFIRM against `requestKey(state)`.
- [x] Unlock-drive gate [code-landed; Channel peer producer now landed] (Shiina `TaskGate` LOCKED): Shiina never emits
      `GateReason.locked()`/WAITING_UNLOCK and nothing calls core
      `DeviceAccess.unlock*`. Wire: lock-state check at run start /
      screen-observe -> park at WAITING_UNLOCK ->
      `TaskUnlockPolicy.authorization(...)` as the `authorized`
      lambda -> on success `TaskRelockHost.onUnlocked()` so the
      relock obligation actually arms. Origin mapping: Ui=local
      levers, Mcp=RemoteUnlockStore, Trigger=core rule, Channel=
      per-channel check (`ShiinaChannels`).
     [2026-12-23 audit: producer landed — `ChatState.channelUnlockProducer`
     (owner-DM only: private chat + bound owner + phone-task allowed +
     M29 switch on + stored credential) is stamped onto runners (direct
     and service-claim via `ChatRunSpec`; worker/local runs keep null),
     `ChatLoopRunner` carries Channel provenance when a peer is set, and
     `ChatChannelTaskRoute.newTask` records the peer via
     `sendInBackground(channelPeer=...)`. Pinned by
     `ChannelUnlockProducerTest` + core `TaskRelockEvalHooksTest`.
     Device verify (locked-phone channel task unlocks, then relocks)
     still owed.]
- [x] `AppsAfterTaskEnd.finish(...)` [code-landed, virtual-display path] needs the
      virtual-display host (shell + displayId + marks) that Shiina's
      main-screen a11y path does not have. Revisit with P131-style
      virtual display work.
- [x] `AppMuter.check(displayId)` periodic feed [code-landed] (only
      beforeOpen/opened/notOpened + restoreAll are). Call site: the
      runner's observe/screen-refresh path with the main display id.
- [x] `ScreenControl` UI routing: [decided — default longPressScreen + A11y override] takeover UI drives `ManualControl`
      directly (keeps long-press). `A11yScreenControl` exists as the
      host surface; routing the UI through `touchScreen` would lose
      long-press unless the interface grows it. Decide explicitly.
- [x] P37 residual: [code-landed] signed-in account model pick UI in
      `ModelsParityRoot` Accounts section (consumption exists in
      `ProviderModelFactory.resolveAccountFallback`).
- [x] P41 residual: [code-landed] key-pool rotation UI / round-robin consumption
      (pooled sealed keys exist; rotation surface does not). P236
      remainder: sweep audit of other secret stores (memory, personas,
      templates, call transcripts) for SecretEnvelope coverage.

## P62 residual

- [x] Run-scope core media ids: [code-landed] `ActionRecorder.nextShot()` restarts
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

- [x] Network ledger starts lazily [polish: eager start at attach] on first capture/wait, so
     navigate-settled can miss earlier traffic. Start the tracker at
      tab attach if the cost is acceptable.
- [ ] `devtools_unavailable` remains the honest answer whenever
      neither the direct socket nor the Shizuku relay attaches;
      verify on device with WebView debugging enabled.

## P153 residual (composer voice routing)

- [x] STT selection model [code-landed] + composer/capsule PCM routing. Shiina has a
      voice-model catalog (`SttSelection`: Auto/Off/System/Model(ref))
      feeding `HoldToTalk` a `SpeechSession`. Shiina needs: persisted
      active STT choice (device-offline pack vs named vendor config
      vs system), precedence rules, then `VoiceInputController`
      branches to sherpa (`transcribeEnabledPack` streaming) or
      `vendorSttSession(...)` instead of `SpeechRecognizer` only.
      `VoicePrefs` has vendor configs but no active-selection pref.

## P203 residuals (MCP/relay)

- [x] Download scope: [code-landed] `shiina_download_file` currently serves only
      card/bubble audio+video of the active conversation (photos
      excluded). Widen via the run-record export source.
- [x] `/history/*` + web companion console [code-landed] (honest 404s).
      Implement `RemoteHistory`/`RemoteCompanion` over
      `ConversationStore` if the web companion is wanted.

## P225 residuals (settings shell)

- [x] In-page focus consumption: [code-landed incl. Feature carrier] shell/deep links now carry the
      focus entry id as the nav param, but target pages ignore it.
      Shiina's `FocusTargetHost` scrolls+highlights the named control.
      Feature routes cannot carry it yet (param = feature key).
- [x] Coarse host targets [polish: channel ids + Sandbox + Recommendations] Wechat/Telegram/
      Discord/Slack -> Messaging channels (needs channel param),
      `SandboxRoot` unwired (target Runtime), `Recommendations` ->
      SavedTasks, `ProactiveDiag` -> Read notifications,
      `CapsuleEntries` -> Floating capsule. Give each its own route.
- [x] FeaturePages mount of DeviceDirectories [code-landed]
      `onBack` (Route mount opens Files; align both).

## Housekeeping

- [x] `docs/shiina-parity-todo.md` still contains mid-flight sync
      annotations that contradict final lines (e.g. P62 "[x] ...
      blocked" within one line). Optional cleanup pass mapping each
      line to its close-out note. [done 2026-12-25 (P473): top sync-note
      records actual counts (275 [x], 2 unchecked P4/P240) and marks
      contradicting bracket notes superseded; per-line history kept]
- [x] Lint/format: no ktlint/detekt is configured. Consider adding
      ktlint to CI (new dependency — approved plan per agents.md §0).
      [done 2026-12-25 (P474): org.jlleitschuh.gradle:ktlint-gradle 12.1.2
      + ktlint 1.5.0 in the catalog, report-only
      (ignoreFailures=true, seeded-empty ci/ktlint-baseline.xml,
      .editorconfig with max-line-length off and wildcard-imports
      disabled), CI `ktlint-reports` artifact; flip to hard failures
      once the baseline drains]
