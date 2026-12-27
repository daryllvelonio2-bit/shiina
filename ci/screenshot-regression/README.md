# Screenshot / a11y regression (IMP-198)

Runs on every PR (the `a11y-screenshot` job in `build.yml`) and on manual
`workflow_dispatch` — not on push to main (emulator boot dominates CI time;
the JVM suite plus a PR-time emulator run already catch regressions).

Two halves, both honest about what they cover:

1. **JVM (Robolectric)** — `app/src/test/.../a11yregression/A11yRobolectricTest.kt`
   pins the pure pixel-diff logic (`ScreenshotGolden`) without an emulator.
   Runs in `:app:testDebugUnitTest` (the `build` job, every push + PR).
2. **Emulator (instrumented)** — `app/src/androidTest/.../a11yregression/`
   renders `LanguagePickerPage` and `FreeDownloadRoot`, asserts the tree is
   displayed (a11y smoke), captures a PNG, and diffs it against a golden
   with a 1% changed-pixel gate. Runs in the `a11y-screenshot` job
   (PRs + manual dispatch only, so main stays fast).
3. **Eval harness** — the same emulator job also runs
   `com.example.shiina.evalharness.*` (`EvalHarnessTest`: real filesDir
   stores, SharedPreferences, diag logs, backup zip sizes). Same exclusions
   as `.verify/eval-harness.md` (live network, Telecom, system services,
   provider round-trips stay out).

## Goldens

Checked-in baselines live in `app/src/androidTest/assets/screenshots/`
(`.gitkeep` placeholder until the first baseline is blessed). The test's
`@Before` seeds them into the instrumentation target's
`filesDir/screenshots/` and diffs against them; when no baseline exists it
captures one into `filesDir` and passes (first run writes, review before
blessing). Goldens stay on the device/emulator — they are NOT pulled into
CI artifacts automatically; bless a baseline by running with update mode,
retrieving the capture from the emulator's `filesDir/screenshots/`, and
committing it under `assets/screenshots/`.

Because baselines are emulator/rendering-dependent, pixel drift is gated at
1% changed pixels (see `ScreenshotGolden.matches`); an intentional UI change
requires re-blessing the PNG in the same PR, not loosening the gate.

Update mode: `-Pandroid.testInstrumentationRunnerArguments.shiina.updateGoldens=true`
(rewrites the `filesDir` golden; copy it into `assets/screenshots/` to bless).

Download confirmation is covered by the `FreeDownloadRoot` tree display
assert; the actual download progress text renders from
`ZenFreeTransport.downloadState` (IO-bound, not faked here).

## What is NOT covered

Live network, Telecom, system services, and any provider round-trip —
same exclusions as `.verify/eval-harness.md`. The emulator job cannot
fake those honestly, so they stay out. The `screenshot-goldens` CI artifact
carries only the instrumented test results, not device files.
