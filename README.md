# Shiina

A Kotlin Android personal-assistant app whose UI/UX is recreated from Mika
(github.com/wangzan101/Mika, Apache-2.0). Layout, states and flows match
Mika's; brand, name and content are Shiina's. Provider calls are real
(ProviderModelFactory). Code is split `:core` (pure Kotlin/JVM: agent
loop, run records, tools/capabilities, prompt, triggers, safety gate,
screen observation, eval) + `:app` (Android/Compose UI and host ports;
`:core` never depends on `:app`). Backend areas are code-landed —
accessibility service, sandbox/Shizuku transports, protobuf/OTLP trace
export, voice vendor transports (`voice/**`), calls and the browser
WebView — build/test-verified 2026-12-16 (see Verification status);
individual screens are pending device screenshot pass. Not ported: ML Kit (no
dependency or code in this repo). Offline recognition is bundled: the
sherpa-onnx 2.0.3 AAR is pinned in `app/libs/` (SHA-256 in its README,
arm64-v8a only), `voice/SherpaOnnxBackend.kt` transcribes enabled packs
(SenseVoice/Whisper shapes; catalog downloads are complete multi-file
packs), and Speech models offers Listen (offline pack). The Linux sandbox
executor is ported (`files/sandbox/`, MikaRunExecutor over bundled
libproot/libmikarun + `assets/runtime/rootfs.tar.xz`); its phone bridge
(`mika phone/share` inside the sandbox) is the one omitted piece.

Package `com.example.shiina`, label **Shiina**, folder `~/Documents/GitHub/shiina`.

## Structure (follows Mika)

| Mika | Here |
|---|---|
| `settings.gradle.kts`: google + mavenCentral + GCS mirror, `FAIL_ON_PROJECT_REPOS`, `:core` + `:app` | same |
| `gradle/libs.versions.toml`: Kotlin 2.1.20, AGP 8.7.3, Compose BOM 2024.12.01, Gradle 8.11.1 | same versions |
| `:core` pure Kotlin/JVM | agent loop, run records, tools/capabilities, prompt/trigger/safety-gate/screen/eval packages; `Greeter`/`ChatLogic` retained + JVM tests |
| `:app` single-activity Compose, no Scaffold/bottom bar, custom token theme | same: `ShiinaRoot` nav stack rooted at Chat, `ShiinaColors` (accent is a token, not Material primary) |
| Chat: glass header (Menu/New · wordmark · Wave/More), 16dp bubbles, morphing composer (＋/mic/send-stop), empty state, task cards, drawer | recreated in `chat/` — empty state, user/assistant bubbles, Thinking → running task → Needs-you → Done/Failed/Cancelled flow, ＋ sheet, in-chat model sheet, hold-to-talk Listening card, drawer with search + settings |
| Plain-list pages: grey `#F2F2F4` bg, white 22dp group cards, 56dp TopBar | Settings home (searchable), Advanced, Models hub, role picker, providers + add-provider form, Permissions, Phone control, Appearance (`ThemeMode` app-side → `AppearanceMode` in `:core` `theme`, accent), About, Licenses |
| Onboarding Welcome → Model → Phone control, 3 progress dots | recreated in `setup/`; model step gates Next until a main model is picked; phone step is a 6-step checklist with Not now |

Drawer destinations open real screens: Saved tasks, Scheduled tasks, Files,
Browser, Mini apps, AI calls, Teach Shiina, and CLI companion. Navigation
and back behavior follow Mika's shell; those screens are build/test-verified
and pending the device screenshot pass described below.

## Build

```bash
./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

Requires JDK 17 and Android SDK 36 at `~/Android/Sdk` (`local.properties`
is git-ignored).

## Verification status

- Parity waves code-landed 2026-12-16 and verified the same day:
  `./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug`
  BUILD SUCCESSFUL (`:core` 2285 tests, 0 failures, 1 skipped; `:app`
  579 tests, 0 failures). APK (84 MB, `com.example.shiina` 0.1.0)
  installed on 192.168.43.1:5555, cold-launched to the chat home with
  the persisted conversation intact (screenshot). See
  `docs/mika-parity-todo.md` for per-item status (224/240 P-lines
  checked; remaining items carry exact blockers on their lines).
- Previous fully verified build at commit `4fd83ac` (2559 tests green,
  installed on device).
- Device-verified screens so far: Welcome and Model-setup (at
  `4fd83ac`), plus chat home launch smoke (2026-12-16 round). Most
  chat/task/drawer/settings states are code-landed and compile/test
  green but not individually screenshot-verified yet.
