# Shiina — polish to-do (created 2026-12-16, after Mika parity residuals)

Parity items that remain honestly open after the 2026-12-16 residual pass,
plus polish/device-verification work. Each item carries its exact seam.
Builds/tests run ONLY on GitHub Actions (`.github/workflows/build.yml`);
never build locally (Kotlin daemon stack-overflows on ChatLoopRunner).

## Architectural residuals (from docs/mika-parity-todo.md)

- [ ] **P24 chat-send promotion through TaskService.** TaskService stack,
  TaskRun/TaskRunControl/TaskCenterState, host port and
  `TaskService.liveCenter`/`liveSnapshot()` all exist, but chat sends still
  construct ChatLoopRunner directly in ChatModels (metered model, media
  callbacks, guest flag, reducer callbacks live there). Extend
  task/TaskHostPort.kt with per-run seams (model supplier per
  conversation/goal, media + state/activity/event callbacks, guest) and
  route ChatModels sends via TaskService.start; give
  TaskService.startChannel a real caller (channel route). Until then
  service runs are unmetered and unstamped (documented in
  ShiinaApplication KDoc).
- [ ] **P25 staged-pipeline class extraction.** Core StagedPipeline exists
  (core/run/StagedPipeline.kt + tests) and TaskService references it, but
  ChatLoopRunner.start() is still one ~800-line inline assembly with data
  flowing between Mika's stage equivalents (prep → models → tools → loop →
  terminal). Extract RunPrepStages/RunPhoneStage/RunToolStage/
  RunAgentStage/RunTeardown/RunAssembly as stage blocks over
  StagedPipeline.executePerRun. Bonus: removes the local-daemon
  StackOverflow headroom problem.
- [ ] **P139 xterm terminal.** app/files/TerminalScreen.kt is a
  plain-Compose terminal over the now-real MikaRunExecutor.openShell
  (P138). Port Mika's assets/terminal/* (xterm.js + addons + main.js) and
  the WebView TerminalScreen/TerminalActivity hosting, scoped to the
  conversation workspace.
- [ ] **P160 realtime voice live session.** voice/RealtimeVoice.kt is a
  validated config screen only. Mika's session clients
  (calls/VolcRealtimeClient.kt, calls/OpenAiCallProtocol.kt) drag in
  CallRealtimeProvider, CallPlayback*, CallPcmBridge, CallVoiceProfiles,
  CallPolicy, voice/vendors/* — port that chain or formally retire the
  item as config-only parity.
- [ ] **Sandbox phone bridge.** files/sandbox/MikaRunExecutor runs
  bridgeless: in-sandbox `mika phone/share/progress` fails honestly.
  Port Mika cap/sandbox SandboxBridge + BridgeProtocol + ShareExporter
  and ship assets/sandbox/mika client script (installer already keeps
  the rootfs-bundled script when the APK asset is absent).
- [ ] **Sandbox tree singleton + lease-safe clears.** SandboxPortImpl
  builds its own SandboxTree per instance; TerminalScreen's ad-hoc port
  does not share it, so cross-instance lease cancellation can race.
  Make the tree (and port) process-singleton, and route
  clearWorkspace/clearAllWorkspaces through SandboxDirs.exclusiveWrite.

## Content gaps inside finished items

- [ ] **OCR span feeding (P177 follow-up).** Region/user-screen lines come
  from the a11y tree only; `fromOcr` is always false. Mika supplements
  sparse trees with PhoneOcr (ML Kit). Decide the ML Kit dependency
  (libs.versions.toml), port PhoneOcr, feed spansOf(ocr=...).
- [ ] **ToolLabels i18n (P13 follow-up).** app/ui/ToolLabels.kt holds
  Mika's Chinese strings verbatim (no R.string/tr() layer in Shiina yet,
  P232 groundwork). When the resource layer lands, swap BY_NAME/BY_VERB
  values to R.string ids; constructor/label() API stays identical.
- [ ] **Voice-pack integrity (P152 follow-up).** Pack downloads verify
  size/non-empty only. Mika's catalog carries per-file sha256 + a LICENSE
  file per pack; add both (verify after download, fail the staging tree
  on mismatch).
- [ ] **SkillsSync personal skills (P138 follow-up).**
  files/sandbox/SkillsSync.imported is empty: personal/imported skills are
  not mirrored into the sandbox skill dir yet.

## Device verification (agents.md §3 — nothing is "done" until visited)

- [ ] **A45 + P240 device e2e.** Download the CI `shiina-debug-apk`
  artifact, install on 192.168.43.1:5555, run
  `python3 .verify/desk_test.py` (real persisted-record assertion +
  screenshots), then run the eval harness scripted tasks on device.
- [ ] **Screen-state screenshot pass.** Every chat/task/drawer/settings/
  voice/sandbox state (empty/loading/error included) visited and
  screenshotted on device; fix what the pass exposes.
- [ ] **First-run smokes.** Sandbox rootfs first-run install completes
  (status → Ready, `echo` in a workspace runs); sherpa pack downloads,
  enables, and transcribes a mic recording offline; region capture
  sends crop-local lines (no mosaic-covered text leaks).
- [ ] **Warnings cleanup.** CI log: deprecated `recycle()` /
  `Icons.Filled.*` / `SmsManager.getDefault()` / `LocalLifecycleOwner`
  relocation, redundant Json instance creation, always-true/false
  conditions. Sweep file-by-file; keep behavior identical.

## Release hygiene

- [ ] Version bump beyond 0.1.0 + versionName suffix policy (Mika BETA
  buildConfigField parity decision).
- [ ] APK size review: rootfs.tar.xz (58 MB) + sherpa AAR (~40 MB arm64)
  roughly double the APK. Mika bundles both; keep parity unless a
  download-on-first-use split is explicitly approved.
