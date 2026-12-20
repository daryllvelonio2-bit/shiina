<div align="center">

<img src="docs/screenshots/hero.png" alt="Shiina - an Android assistant you give real jobs to" width="760">

[![License: Apache-2.0](https://img.shields.io/badge/license-Apache--2.0-DB2777?style=flat-square)](LICENSE)
![Platform](https://img.shields.io/badge/platform-Android-3DDC84?style=flat-square)
![Language](https://img.shields.io/badge/language-Kotlin-A97BFF?style=flat-square)
![UI](https://img.shields.io/badge/UI-Jetpack%20Compose-4285F4?style=flat-square)
[![Build](https://github.com/daryllvelonio2-bit/shiina/actions/workflows/build.yml/badge.svg)](https://github.com/daryllvelonio2-bit/shiina/actions/workflows/build.yml)

[What it does](#what-it-does) · [See it](#see-it) · [Quick start](#quick-start) · [Design](#design) · [Under the hood](#under-the-hood) · [Build](#build) · [Verification status](#verification-status)

</div>

> **Shiina** by xyn — Apache-2.0. An Android personal assistant app. Package `com.example.shiina`, label **Shiina**, source folder `~/Documents/GitHub/shiina`.

## What it does

Shiina is an assistant that lives on your phone and does real work, not just conversation. You give it a job in plain language — *"pull my repo"*, *"fix this UI bug"*, *"post this draft with the screenshots"*, *"watch CI until it's green"* — and it browses, reads and writes files, runs commands in a sandbox, drives the phone's apps, schedules follow-ups and reports back. It pauses to ask you before anything irreversible: sending, posting, paying, confirming.

Provider calls are real (`ProviderModelFactory`), and the chat shows the real model-call and token counts for the current conversation — no simulated demo.

### Things you can actually ask for

| You say | Shiina does |
| --- | --- |
| "Pull shiina repo" | Pulls `origin main` and reports the branch, latest commit and working-tree state. |
| "Fix the long empty area at the end of my replies" | Reads the chat code, makes the edit and reports what changed. |
| "Draft a post about Shiina with these screenshots" | Reads your images, writes the post, then offers *post now*, *give me the files* or *tweak the wording*. |
| "Open YouTube in the browser" | Opens `youtube.com` in Shiina's built-in browser and leaves it on screen for you. |
| "Remind me in 30 minutes to check the post and reply to messages" | Creates a scheduled task and checks back on that schedule. |
| "Hold to talk" | Transcribes with a bundled offline speech pack and fills the composer. |

## See it

Real screens from the app:

| | |
| --- | --- |
| <img src="docs/screenshots/chat-empty.jpg" alt="Chat home with quiet empty state and composer" width="280"> | <img src="docs/screenshots/chat-task.jpg" alt="Chat with a running task, steps and source chips" width="280"> |
| **Chat home** — glass header, quiet start, morphing composer | **A running task** — steps, sources, Stop and See process |
| <img src="docs/screenshots/needs-you.jpg" alt="Task card asking the user to choose an action" width="280"> | <img src="docs/screenshots/attachments.jpg" alt="Attachment sheet with camera, photos, files and clipboard" width="280"> |
| **Needs you** — a decision card with clear choices before acting | **Attach anything** — camera, photos, files, clipboard and quick actions |
| <img src="docs/screenshots/context-sheet.jpg" alt="Conversation usage and context sheet" width="280"> | <img src="docs/screenshots/browser-dark.jpg" alt="Built-in browser in dark theme" width="280"> |
| **Context at a glance** — messages, model, calls and tokens | **Built-in browser** — dark theme, page left open for you |

## Quick start

1. Install the `shiina-debug-apk` artifact from the latest [Actions run](https://github.com/daryllvelonio2-bit/shiina/actions/workflows/build.yml) (see [Build](#build)).
2. Open Shiina and pick a main model, or choose *later* to enter chat without a key.
3. Work through the setup checklist for phone control and app access; Shizuku and the Linux sandbox are available as transports.
4. Type a task, attach files with **+**, or hold the mic to talk. Shiina asks when it needs a decision.

## Design

The UI is deliberately quiet: an illustrated wallpaper behind translucent surfaces, a glass header (Menu / New · wordmark · Wave / More), 16dp bubbles, 22dp white group cards on a `#F2F2F4` canvas, and a custom token accent (not Material primary) that follows the app theme. It is a single-activity Compose app with no Scaffold or bottom bar.

- Light and dark themes, including a dark browser surface.
- Hold-to-talk Listening card, task cards with a Needs-you state, an in-chat model sheet, and a drawer with Saved tasks, Scheduled tasks, Files, Browser, Mini apps, AI calls, Teach Shiina and CLI companion.
- Design references and the prototype index live in [`docs/design/README.md`](docs/design/README.md); per-screen decisions are tracked in `docs/shiina-parity-todo.md` and `docs/polish-todo.md`.

## Under the hood

- `:core` — pure Kotlin/JVM: agent loop, run records, tools/capabilities, prompt, triggers, safety gate, screen observation and eval. It never depends on `:app`.
- `:app` — Android/Compose UI and host ports.
- Backend areas are code-landed and build-verified 2026-12-16: accessibility service, sandbox/Shizuku transports, protobuf/OTLP trace export, voice vendor transports (`voice/**`), calls and the browser WebView. Individual screens are still pending a device screenshot pass.
- Offline recognition is bundled: the sherpa-onnx 2.0.3 AAR is pinned in `app/libs/` (SHA-256 in its README, arm64-v8a only), `voice/SherpaOnnxBackend.kt` transcribes enabled packs (SenseVoice/Whisper shapes; catalog downloads are complete multi-file packs), and Speech models offers Listen (offline pack).
- The Linux sandbox executor (`files/sandbox/`, `ShiinaRunExecutor` over bundled libproot/libshiinarun + `assets/runtime/rootfs.tar.xz`) runs commands inside the sandbox; the in-sandbox `shiina phone/share` bridge is not included.

### Structure

| Area | Here |
|---|---|
| `settings.gradle.kts`: google + mavenCentral + GCS mirror, `FAIL_ON_PROJECT_REPOS`, `:core` + `:app` | same |
| `gradle/libs.versions.toml`: Kotlin 2.1.20, AGP 8.7.3, Compose BOM 2024.12.01, Gradle 8.11.1 | same versions |
| `:core` pure Kotlin/JVM | agent loop, run records, tools/capabilities, prompt/trigger/safety-gate/screen/eval packages; `Greeter`/`ChatLogic` retained + JVM tests |
| `:app` single-activity Compose, no Scaffold/bottom bar, custom token theme | `ShiinaRoot` nav stack rooted at Chat, `ShiinaColors` (accent is a token, not Material primary) |
| Chat: glass header (Menu/New · wordmark · Wave/More), 16dp bubbles, morphing composer (+/mic/send-stop), empty state, task cards, drawer | `chat/` — empty state, user/assistant bubbles, Thinking → running task → Needs-you → Done/Failed/Cancelled flow, + sheet, in-chat model sheet, hold-to-talk Listening card, drawer with search + settings |
| Plain-list pages: grey `#F2F2F4` bg, white 22dp group cards, 56dp TopBar | Settings home (searchable), Advanced, Models hub, role picker, providers + add-provider form, Permissions, Phone control, Appearance (`ThemeMode` app-side → `AppearanceMode` in `:core` `theme`, accent), About, Licenses |
| Onboarding Welcome → Model → Phone control → App access, 4 progress dots | `setup/`; model step gates Next until a main model is picked; phone step is a 6-step checklist with Not now; App access (`PermissionsSetupPage`) lists every requirement live, each row opening its runtime prompt or exact system settings page and ticking itself on return |

Drawer destinations open real screens: Saved tasks, Scheduled tasks, Files, Browser, Mini apps, AI calls, Teach Shiina and CLI companion. They are build-verified and pending the device screenshot pass noted above.

## Build

CI only (agents.md §6 — local Gradle is forbidden; the Kotlin daemon stack-overflows on `ChatLoopRunner` locally):

```bash
git push origin main   # triggers .github/workflows/build.yml
gh run watch           # :app:assembleDebug (unit tests not run in CI)
# APK: shiina-debug-apk artifact in the Actions run
```

The workflow installs Android SDK 36 on a JDK 17 runner; no local SDK setup is needed to verify a change.

## Verification status

- Latest CI run `93306f7` (Actions run 49730297555, 2026-12-16): `:core:test :app:testDebugUnitTest :app:assembleDebug` green (historical — unit tests no longer run in CI; CI now runs `:app:assembleDebug` only). `@Test` annotations recounted: core 2,389 (273 files) + app 777 (94 files) + 6 androidTest. An earlier same-day local build (84 MB, `com.example.shiina` 0.1.0) installed on 192.168.43.1:5555 and cold-launched to the chat home with the persisted conversation intact (screenshot) — historical, predates the CI-only rule. See `docs/shiina-parity-todo.md` for per-item status; remaining unchecked items carry exact blockers (carried to `docs/polish-todo.md`).
- Previous fully verified build at commit `4fd83ac` (2559 tests green, installed on device).
- Device-verified screens so far: Welcome and Model-setup (at `4fd83ac`), plus a chat home launch smoke (2026-12-16 round). Most chat/task/drawer/settings states are code-landed and build-green but not individually screenshot-verified yet.

## License

Apache-2.0 — see [LICENSE](LICENSE) and [NOTICE](NOTICE).
