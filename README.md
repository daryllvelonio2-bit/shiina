# Shiina

A Kotlin Android personal-assistant app whose UI/UX is recreated from Mika
(github.com/wangzan101/Mika, Apache-2.0). Layout, states and flows match
Mika's; brand, name and content are Shiina's. Mika's backend systems
(accessibility control, sandbox/Shizuku, protobuf, ML Kit, sherpa-onnx,
voices/calls/browser engines) are **not** ported — provider calls are real
(ProviderModelFactory), while destinations without a screen say so plainly.

Package `com.example.shiina`, label **Shiina**, folder `~/Documents/GitHub/shiina`.

## Structure (follows Mika)

| Mika | Here |
|---|---|
| `settings.gradle.kts`: google + mavenCentral + GCS mirror, `FAIL_ON_PROJECT_REPOS`, `:core` + `:app` | same |
| `gradle/libs.versions.toml`: Kotlin 2.1.20, AGP 8.7.3, Compose BOM 2024.12.01, Gradle 8.11.1 | same versions |
| `:core` pure Kotlin/JVM | `Greeter`, `ChatLogic` (greeting-by-hour, composer hint text, clock) + JVM tests |
| `:app` single-activity Compose, no Scaffold/bottom bar, custom token theme | same: `ShiinaRoot` nav stack rooted at Chat, `ShiinaColors` (accent is a token, not Material primary) |
| Chat: glass header (Menu/New · wordmark · Wave/More), 16dp bubbles, morphing composer (＋/mic/send-stop), empty state, task cards, drawer | recreated in `chat/` — empty state, user/assistant bubbles, Thinking → running task → Needs-you → Done/Failed/Cancelled flow, ＋ sheet, in-chat model sheet, hold-to-talk Listening card, drawer with search + settings |
| Plain-list pages: grey `#F2F2F4` bg, white 22dp group cards, 56dp TopBar | Settings home (searchable), Advanced, Models hub, role picker, providers + add-provider form, Permissions, Phone control, Appearance (theme mode + accent), About, Licenses |
| Onboarding Welcome → Model → Phone control, 3 progress dots | recreated in `setup/`; model step gates Next until a main model is picked; phone step is a 6-step checklist with Not now |

Drawer destinations without a full screen yet (Saved tasks, Scheduled tasks,
Files, Browser, Mini apps, AI calls, Teach Shiina) open a plain page that
says the destination is not built yet, so navigation/back behavior matches
Mika's shell without pretending to be content.

## Build

```bash
./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

Requires JDK 17 and Android SDK 36 at `~/Android/Sdk` (`local.properties`
is git-ignored).

## Verification status

- Build + unit tests pass (at rename time: `:core:test` 5 tests,
  `:app:testDebugUnitTest` 1 test; counts have grown since — see the
  test sources under `app/src/test` / `core/src/test`).
- Device-verified on 192.168.43.1:5555: Welcome and Model-setup screens
  (screenshots). Chat/task/drawer/settings states were built and compile,
  but were not screenshot-verified — the device was in active use by its
  owner during the pass.
- Uncommitted: commit only after explicit approval (see `agents.md`).
