# Screenshot / a11y regression (IMP-198)

Two halves, both honest about what they cover:

1. **JVM (Robolectric)** — `app/src/test/.../a11yregression/A11yRobolectricTest.kt`
   pins the pure pixel-diff logic (`ScreenshotGolden`) without an emulator.
   Runs in `:app:testDebugUnitTest` (the `build` job).
2. **Emulator (instrumented)** — `app/src/androidTest/.../a11yregression/`
   renders `LanguagePickerPage` and `FreeDownloadRoot`, asserts the tree is
   displayed (a11y smoke), captures a PNG, and diffs it against a golden
   with a 1% changed-pixel gate. Runs in the `a11y-screenshot` job
   (PRs + manual dispatch only, so main stays fast).

## Goldens

Goldens are written under the instrumentation target's `filesDir/screenshots/`
on first run (no golden = capture + pass) and uploaded as the
`screenshot-goldens` artifact. To bless a new baseline, pull that artifact's
PNGs into `app/src/androidTest/assets/screenshots/` in a follow-up commit;
the test reads `filesDir` first, so seed it from assets in `setUp` when
checking in a golden (one-line copy). Update mode:
`-Pandroid.testInstrumentationRunnerArguments.shiina.updateGoldens=true`.

Download confirmation is covered by the `FreeDownloadRoot` tree display
assert; the actual download progress text renders from
`ZenFreeTransport.downloadState` (IO-bound, not faked here).

## What is NOT covered

Live network, Telecom, system services, and any provider round-trip —
same exclusions as `.verify/eval-harness.md`. The emulator job cannot
fake those honestly, so they stay out.
