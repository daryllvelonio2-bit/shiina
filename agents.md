# Shiina — agent rules

Project: **Shiina**, a Kotlin Android personal-assistant app by xyn
(`daryllvelonio2-bit/shiina`). This repo lives at `~/Documents/GitHub/shiina`.
This file governs all work in this repo until the user replaces it.

## 0. Always ask before implementing (hard rule)

- Never start implementation on a new feature, screen, module, dependency,
  refactor, rename, or behavior change without first presenting a plan and
  getting the user's explicit approval ("go", "approved", or equivalent).
- A plan must state: goal, files/modules to create or change, new dependencies
  (if any), what will deliberately NOT be touched, and how it will be verified.
- Read-only work needs no approval: reading files, exploring Shiina, running
  `git status`/`git diff`, swarm teardowns, and answering questions.
- Approval covers only that plan. If scope changes mid-task, stop, present the
  change, and ask again. No opportunistic refactors, no "while I'm here" fixes.
- Asking includes commits and pushes: show `git status`/`git diff` first, and
  commit or push only when the approved plan includes it.
- If a request is genuinely ambiguous, ask one focused question (with options)
  instead of guessing.

## 1. Structure and modularization

Current modules (from `settings.gradle.kts`): `:core` + `:app`. Do not add,
remove, or rename modules without an approved plan.

- **`:core` — pure Kotlin/JVM.** Business logic, models, and pure state
  transforms only. No Android SDK, no Compose, no `android.*` imports.
  Everything here must be testable with plain JVM unit tests (`:core:test`).
  Current content: `Greeter`/`ChatLogic` plus the agent loop, run records,
  tools/capabilities, prompt, trigger, safety-gate, screen observation and
  eval packages under `com.example.shiina.core.*` (see `core/src/main`).
- **`:app` — Android + Compose.** UI, navigation, and Android glue only.
  Depends on `:core`; `:core` must never depend on `:app`.
- `MainActivity` stays a thin host: theme + root composable. Feature UI lives
  in its own package under `com.example.shiina.ui.<feature>` (proposed
  packages must appear in the approved plan before creation).
- One responsibility per file. No god-files, no logic buried in composables:
  pure logic goes to `:core` or a testable state holder in `:app`, and
  composables render state and emit events.
- Shared UI (theme, typography, shapes, common components) goes to
  `ui/theme` / `ui/components` — screens must not scatter ad-hoc hex colors,
  radii, or type styles.
- User-facing strings belong in `res/values/strings.xml` (`stringResource`),
  not hardcoded in composables.
- Dependencies only via `gradle/libs.versions.toml` (versions catalog). No
  hardcoded versions in `build.gradle.kts`. Check Shiina's catalog before
  adding anything; pinned baseline: Kotlin 2.1.20, AGP 8.7.3, Compose BOM
  2024.12.01, Gradle 8.11.1, Java 17, compileSdk 36 / minSdk 29 / targetSdk 35.
- Do not copy Shiina wholesale. Its accessibility service, sandbox/Shizuku,
  protobuf, ML Kit, sherpa-onnx, and large permission set enter Shiina only
  when an approved feature needs them.
- Shiina is Apache-2.0. Recreating its UI/UX means matching layout, states, and
  flows; do not paste large Shiina code blocks verbatim into Shiina without
  flagging it in the plan.

## 2. Workflow per task

1. Present the plan; wait for approval (see §0).
2. Implement exactly the approved plan, nothing extra.
3. Run the modular check: `:core` still Android-free, `:app` → `:core`
   direction intact, no new dependency outside the catalog, no stray files.
4. Verify end to end (§3). If verification fails, fix only within the approved
   scope; if the fix needs scope change, stop and ask.
5. Report: what changed (paths), build/test outcomes, and explicitly what was
   NOT verified. Only then may the task be called done (§3).

## 3. Definition of done — verified end to end before saying "done"

A task is **done** only when every applicable check passes. Until then, say
"in progress" or "partial", never "done".

- CI green: push to `main` builds on GitHub Actions
  (`.github/workflows/build.yml`, §6) — local Gradle is forbidden
  (Kotlin daemon stack-overflow), so this check is the Actions run,
  never a local `./gradlew` invocation. Unit tests are not run in CI
  (build time); the `src/test` files remain in the repo.
- The APK exists at `app/build/outputs/apk/debug/app-debug.apk` and
  `aapt dump badging` shows package `com.example.shiina` with the expected
  version.
- New tests are optional (not run in CI).
- For UI work: the APK is installed on a connected device (`adb devices`),
  launched, and each approved screen/state is actually visited (including
  empty/loading/error states in the plan). Note rotation/fold/resize behavior
  if the layout is size-sensitive. Screenshot evidence when a device is
  available.
- If no device is connected, state plainly "not device-verified" — do not
  claim done for UI behavior.
- `git status` shows only intended files: no `build/`, `.gradle/`,
  `local.properties`, secrets, or leftover rename references (grep for the old
  name after any rename).
- Docs touched by the change (`README.md`, this file's snapshot) are updated
  in the same task, if the approved plan includes them.

## 4. Git

- Never commit build artifacts or `local.properties`; `.gitignore` covers them.
- Commit messages: imperative, one logical change per commit.
- No push, no force-push, no history rewrite without explicit approval.

## 5. Historical snapshot (2026-12-15 rename time — kept for history, not current state)

Current state lives in the code, README "Verification status" and
`docs/shiina-parity-todo.md`; the entries below are the rename-time record
and are superseded where they conflict with those sources.

- 2026-12-15: renamed from `my-shiina-app` to Shiina — folder
  `~/Documents/GitHub/shiina`, package `com.example.shiina`, label "Shiina",
  `rootProject.name = "Shiina"`. (Rename committed long ago; this
  snapshot is history only.)
- Rename-time verification: `:core:test`, `:app:testDebugUnitTest`,
  `:app:assembleDebug` BUILD SUCCESSFUL; APK installed and launched on device.
- Shiina UI/UX teardown (swarm) completed 2026-12-15 (main shell, chat,
  settings/setup specs). Recreation proceeded on the user's direct
  instruction in chat ("swarm and recreate the same ui/ux state of shiina,
  name it shiina") although this file was added to the repo mid-task.
- Historical (2026-12-15 recreation, since superseded — not current state):
  token theme (`forChat`/`forPlainList`, accent variants, theme modes —
  today `ThemeMode` in `ui/theme` maps to `AppearanceMode` in
  `:core` `theme`), custom nav stack rooted at Chat with slide
  transitions, drawer host (translate/scale card, search, settings gear),
  chat screen (glass header, empty nebula state, bubbles, work/task
  cards with Needs-you, morphing composer, plus/model sheets,
  hold-to-talk), plain-list Settings/Advanced/Models/RolePicker/
  Providers/AddProvider form/Permissions/Phone control/Appearance/
  About/Licenses, onboarding Welcome → Model → Phone checklist.
  Provider test/save fetch the real model list (ProviderModelFactory).
  At that time drawer destinations without a screen said "not built yet"
  plainly (ShiinaApp.kt PlaceholderRoute); that placeholder is gone —
  drawer destinations now open real screens (see README).
- Verification (current, 2026-12-16): builds/tests run ONLY on GitHub
  Actions (`.github/workflows/build.yml` on push to main; locally the
  Kotlin daemon stack-overflows on ChatLoopRunner, so never build
  locally). Latest green run: `93306f7` (Actions run 49730297555,
  2026-12-16) — see README "Verification status"; do not quote the
  rename-time counts (5 + 1) ever again. `@Test` annotations recounted
  2026-12-16: 3,166 unit (core 2,389 in 273 files + app 777 in 94
  files) + 6 androidTest — recount before quoting.
  Device partial: Welcome + Model-setup screenshots verified on
  192.168.43.1:5555, chat-home launch smoke verified; most
  chat/task/drawer/settings states are code-landed + CI-green but not
  individually screenshot-verified. Task status: **partial**, not done
  per §3 until those states are visited.
- `:core` holds `ChatLogic` (greeting by hour, composer hint text, clock
  format) and `Greeter`, both retained, alongside the agent/run/prompt/
  trigger/safety/eval packages; all with JVM tests under `core/src/test`.
- Known deviations from §1 (pending approved restructure): feature
  packages are largely `chat/`, `settings/`, `setup/` at top level rather
  than under `ui/<feature>` (`ui/theme` and `ui/components` do hold
  shared UI); many visible strings are still hardcoded in composables
  rather than `strings.xml` (owned-surface keys are resourced, with
  `values-fil`/`values-ar`/`values-fa` subsets; migration is file-by-file).

## 6. Build environment

- JDK 17, Android SDK at `~/Android/Sdk` (via git-ignored `local.properties`).
- Build/test command (CI only): `./gradlew :app:assembleDebug` runs exclusively on
  GitHub Actions — push to `main` triggers
  `.github/workflows/build.yml`, which uploads `shiina-debug-apk`.
  Unit tests (`:core:test` and `:app:testDebugUnitTest`) run in CI's
  Build and test step; test files remain in the repo.
  Local Gradle runs are forbidden (user rule + Kotlin daemon
  stack-overflow on the large ChatLoopRunner.start): push, then read
  failures from `gh run view <id> --log-failed`.
- **Run CI in the background; never wait for it to finish.** After every push,
  start the run watcher with `background: true` (for example
  `gh run watch <id> --exit-status --interval 30`) and immediately continue
  implementing the next to-do. Never poll, sleep, or block on CI. CI is
  background work only; do other tasks while it runs.
- **Keep implementing to-dos with subagents; never stop or idle.** Spawn at most
  2 subagents at a time on disjoint to-do items/files; when either finishes,
  spawn the next one. While subagents work, do your own task in parallel — do
  not wait for them, do not end progress, and do not sit idle. If no
  independent task is left, audit, fix a defect, or advance the next to-do
  yourself. Read CI results later only when needed; if a background run fails,
  fix and push again without waiting. Install the APK on the device when the
  run succeeds and a device is connected.
- **Every subagent prompt must say to read `agents.md` first.** Instruct each
  subagent (in its task context, as the first instruction) to read
  `/home/janelle/Documents/GitHub/shiina/agents.md` and follow all rules in it
  before inspecting or changing any code.
- **Mark every to-do an agent is currently targeting (hard rule).** Before
  any agent or subagent starts work on a to-do item in `to-do.md`, it must
  claim the item in that file: change its checkbox `- [ ]` to `- [~]` and
  append a `targeted` tag with the owner and start time, e.g.
  `- [~] **IMP-095** targeted by <agent/session id> <YYYY-MM-DD HH:MM> — …`.
  - `[~]` alone means "someone is working on this now" — never start on a
    `[~]` item, never overwrite another agent's tag, and never reset it.
    If the item looks stale (claimed only by a dead session, no diff after
    a long wait), report it to the user instead of taking over silently.
  - When the work lands (diff made, CI/device verification still pending),
    keep `[~]` and append the existing `Fixed …` / `Landed …` note; only
    flip to `- [x]` when the item's own Test line passes per §3.
  - When an item is abandoned, revert `[~]` to `- [ ]` and remove the tag.
  - Claims are first-come-first-served: `git status`/`git diff` first, and
    if the file is already dirty for that item, treat it as claimed.
  - Every subagent prompt must include the claim line for its item (see
    the subagent rule above) so the claim lands before editing starts.
- **Finish every to-do task before testing.** Implement all pending items in
  the to-do list/TODO state first; only once all implementation items are
  done and CI is green, run the full test pass (unit + device/a11y/E2E as
  applicable). Do not stop at a partial batch or switch to tests while
  implementation work remains.
- APK: `app/build/outputs/apk/debug/app-debug.apk` locally;
  `shiina-debug-apk` artifact in CI.
