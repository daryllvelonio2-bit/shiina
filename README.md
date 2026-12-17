# Shiina

Shiina by xyn (Apache-2.0). A Kotlin Android personal-assistant app.
Provider calls are real
(ProviderModelFactory). Code is split `:core` (pure Kotlin/JVM: agent
loop, run records, tools/capabilities, prompt, triggers, safety gate,
screen observation, eval) + `:app` (Android/Compose UI and host ports;
`:core` never depends on `:app`). Backend areas are code-landed —
accessibility service, sandbox/Shizuku transports, protobuf/OTLP trace
export, voice vendor transports (`voice/**`), calls and the browser
WebView — build/test-verified 2026-12-16 (see Verification status);
individual screens are pending device screenshot pass. Offline recognition is bundled: the
sherpa-onnx 2.0.3 AAR is pinned in `app/libs/` (SHA-256 in its README,
arm64-v8a only), `voice/SherpaOnnxBackend.kt` transcribes enabled packs
(SenseVoice/Whisper shapes; catalog downloads are complete multi-file
packs), and Speech models offers Listen (offline pack). The Linux sandbox
executor (`files/sandbox/`, ShiinaRunExecutor over bundled
libproot/libshiinarun + `assets/runtime/rootfs.tar.xz`) runs commands inside
the sandbox; the in-sandbox `shiina phone/share` bridge is not included.

Package `com.example.shiina`, label **Shiina**, folder `~/Documents/GitHub/shiina`.

## Structure

| Area | Here |
|---|---|
| `settings.gradle.kts`: google + mavenCentral + GCS mirror, `FAIL_ON_PROJECT_REPOS`, `:core` + `:app` | same |
| `gradle/libs.versions.toml`: Kotlin 2.1.20, AGP 8.7.3, Compose BOM 2024.12.01, Gradle 8.11.1 | same versions |
| `:core` pure Kotlin/JVM | agent loop, run records, tools/capabilities, prompt/trigger/safety-gate/screen/eval packages; `Greeter`/`ChatLogic` retained + JVM tests |
| `:app` single-activity Compose, no Scaffold/bottom bar, custom token theme | same: `ShiinaRoot` nav stack rooted at Chat, `ShiinaColors` (accent is a token, not Material primary) |
| Chat: glass header (Menu/New · wordmark · Wave/More), 16dp bubbles, morphing composer (+/mic/send-stop), empty state, task cards, drawer | in `chat/` — empty state, user/assistant bubbles, Thinking → running task → Needs-you → Done/Failed/Cancelled flow, + sheet, in-chat model sheet, hold-to-talk Listening card, drawer with search + settings |
| Plain-list pages: grey `#F2F2F4` bg, white 22dp group cards, 56dp TopBar | Settings home (searchable), Advanced, Models hub, role picker, providers + add-provider form, Permissions, Phone control, Appearance (`ThemeMode` app-side → `AppearanceMode` in `:core` `theme`, accent), About, Licenses |
| Onboarding Welcome → Model → Phone control → App access, 4 progress dots | in `setup/`; model step gates Next until a main model is picked; phone step is a 6-step checklist with Not now; App access (`PermissionsSetupPage`) lists every requirement live (essential + phone/personal-data groups from `PermissionExplainerData.snapshots` + `DeviceAccess`), each row opening its runtime prompt or exact system settings page and ticking itself on return |

Drawer destinations open real screens: Saved tasks, Scheduled tasks, Files,
Browser, Mini apps, AI calls, Teach Shiina, and CLI companion. Navigation
and back behavior follow the app's shell; those screens are build/test-verified
and pending the device screenshot pass described below.

## Build

CI only (agents.md §6 — local Gradle is forbidden; the Kotlin daemon
stack-overflows on `ChatLoopRunner` locally):

```bash
git push origin main   # triggers .github/workflows/build.yml
gh run watch           # :core:test :app:testDebugUnitTest :app:assembleDebug
# APK: shiina-debug-apk artifact in the Actions run
```

The workflow installs Android SDK 36 on a JDK 17 runner; no local SDK
setup is needed to verify a change.

## Verification status

- Latest CI run `93306f7` (Actions run 49730297555, 2026-12-16):
  `:core:test :app:testDebugUnitTest :app:assembleDebug` green.
  `@Test` annotations recounted: core 2,389 (273 files) + app 777
  (94 files) + 6 androidTest. An earlier same-day local build
  (84 MB, `com.example.shiina` 0.1.0) installed on
  192.168.43.1:5555 and cold-launched to the chat home with the
  persisted conversation intact (screenshot) — historical, predates
  the CI-only rule. See `docs/shiina-parity-todo.md` for per-item
  status; remaining unchecked items carry exact blockers (carried
  to `docs/polish-todo.md`).
- Previous fully verified build at commit `4fd83ac` (2559 tests green,
  installed on device).
- Device-verified screens so far: Welcome and Model-setup (at
  `4fd83ac`), plus chat home launch smoke (2026-12-16 round). Most
  chat/task/drawer/settings states are code-landed and compile/test
  green but not individually screenshot-verified yet.
