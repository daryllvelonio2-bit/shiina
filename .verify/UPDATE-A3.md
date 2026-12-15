# UPDATE-A3 — P230/P231 approval-gated audit (no code edited this wave)

Date: 2026-12-15 audit wave. Scope honoured: read-only except this file.
Governing rule read first: `shiina/agents.md` §0 (no implementation without
explicit approval; plan must state goal, files, deps, NOT-touched, verification).
Requirements from `shiina/docs/mika-parity-todo.md:366-367`:
P230 "APK updater — update check, mirrors, verified download, integrity,
install + `UpdateReadyCapsule`"; P231 "`UpdateMirrorsScreen` + mirror dialog".

## Current state per requirement

All Shiina update code lives in ONE untracked file:
`app/src/main/java/com/example/shiina/update/Updater.kt` (828 lines, `??` in
git status). Nothing in `:core`, no `update/` tests, no
`aria2`/`youdao` anywhere in Shiina or Mika `about/`+`download/` (grep empty
both repos; Mika uses Android `DownloadManager`/OkHttp — `ApkUpdater.kt`).

### 1. Update check — EXISTS (manual only), one wrong default
- `Updater.checkForUpdate` (Updater.kt:311-343): sequential over mirrors,
  first parseable release wins, earlier `MirrorFailure`s retained.
  `UpdateCheckResult.UpToDate|Available|Failed` — `Failed` is explicitly NOT
  "up to date" (:87-88, :573-574 UI). `parseRelease` (:250-277) reads
  tag/title/html_url/assets{name,browser_download_url,digest,size};
  `compareVersionNames` (:283-297) pure dotted-numeric, null=incomparable
  (counted as that mirror's failure, never equal).
- `apiUrlFor` (:233-247) accepts only api.github.com, github.com/<o>/<r>/…
  (converted to `repos/<o>/<r>/releases/latest`), or any `*/releases/latest`.
  Mika-style proxy-prefix mirrors (ghfast.top etc.) are rejected.
- WRONG DEFAULT: `UpdateMirrorStore.DEFAULT_MIRROR` (:114) =
  `SettingsLinks.RELEASES_URL` = `https://github.com/wangzan101/Mika/releases`
  (`settings/SettingsLinks.kt:15,51`). A fresh install checks Mika's releases
  and `preferredApk` (:351-354) falls back to Mika's first .apk. If Mika
  publishes a digest, SHA-256 passes and the UI offers installing a Mika APK.
- Missing vs Mika `UpdateChecker.kt`: no auto-check on launch, no persisted
  state/red-dot, no 2-min gap (`UpdateSchedule` :50-54), no parallel sources,
  no releases-page-HTML fallback probe. Shiina = manual tap in
  `UpdateRootSection` only (:567-589).
- Contradiction: `settings/SettingsScreens.kt:1122-1126` About page
  "Check for updates" calls stub `AppFacts.checkForUpdates()` (:225,
  `NoSelfUpdateChannel`) and tells the user nothing can be checked, while the
  real checker hides behind `Feature.RELEASES`. Same stale claim in
  unmounted `settings2/AboutRoot.kt` `UpdateSheet` (:152-177).

### 2. Mirrors CRUD (P231) — PARTIAL, different model from Mika
- Store `UpdateMirrorStore` (:109-170): SharedPreferences JSON array of
  plain URL strings; load/add (:139-143)/replace-by-index (:145-151)/
  remove (:153-160, empty→default)/setPrimary (:163-169). UI
  `UpdateMirrorsRoot` (:723-828): list with "Primary ·" label, trailing
  Primary/Edit/Delete actions, Add button, `AlertDialog` with URL field,
  validation = non-empty + `apiUrlFor()!=null` (:810-820).
- Missing vs Mika `UpdateMirrors.kt`/`UpdateMirrorsScreen.kt`: no
  id/name/enabled fields (Mika: `UpdateMirror(id,name,prefix)`,
  `MirrorSettings.enabled`), no HTTPS-only normalizePrefix (:251-259 Mika),
  no dedupe, no MAX=8 (:234), no error enum (Duplicate/TooMany/SaveFailed/
  Unreadable), no file-unreadable guard, no reset-to-presets, no
  "Test mirror" probe, no drag reorder (Shiina has Primary-button only),
  no delete confirmation. Model differs semantically: Mika mirrors are
  download URL *prefixes* prepended to the official URL with official always
  last (`candidates` Mika :267-270); Shiina mirrors are alternative release
  *endpoints* for the check, and downloads use `browser_download_url` as-is.

### 3. Verified download SHA-256 — PARTIAL
- `Updater.download` (:361-423): direct HttpURLConnection to
  `cacheDir/updates/shiina-<tag>.apk`, progress callback, empty-file check.
  If asset digest present: strip scheme (`substringAfter(":")` :402-405),
  compare `sha256Hex` (:453-464), mismatch deletes file +
  `UpdateError.ChecksumMismatch` (:410-413), match → `markReady(verified=true)`.
  No digest → `Done(verified=false)` and UI still marks ready with honest
  "Checksum unavailable — signature not verified" label (:668-670,
  `verificationLabel` :300-304).
- Missing vs Mika `ApkIntegrity.verify` (:34-41): digest format not validated
  (`sha256:[0-9a-fA-F]{64}`), asset size never equality-checked
  (`sizeBytes` used only for progress/display), no trusted-URL check
  (Mika `requireTrustedDownloadUrl`/:30-31 + `DownloadUrls.requireRelease`).
  No resume/cancel/pause; progress lives in `remember` state; `cacheDir` is
  evictable (Mika: DownloadManager + external files dir + persisted ids).

### 4. Integrity beyond SHA-256 — MISSING
No package-name check, no archive-version==release-tag check, no signer-cert
comparison vs installed app (`ApkIntegrity.requireReleaseVersion` :43-45,
`requireSameSigner` :51-54, `ApkRejected.Corrupt|NotNewer|Signer` :8-17 in
Mika). Shiina `UpdateError` (:71-79) has no Signer/NotNewer/Corrupt cases.
This is what would stop the wrong-default Mika APK in (1) before install.

### 5. Install intent — PARTIAL (intent correct, permission flow missing)
- `Updater.install` (:437-451): verifies provider resolves, `FileProvider`
  URI, `ACTION_VIEW` + `application/vnd.android.package-archive` +
  `FLAG_GRANT_READ_URI_PERMISSION|NEW_TASK`. Provider IS declared:
  `AndroidManifest.xml:100-108` (`${applicationId}.fileprovider`),
  `res/xml/file_paths.xml:9` cache-path "." covers `cache/updates/`.
- Missing: no `canRequestPackageInstalls()` gate and no
  `Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES` flow (Mika
  `UpdateDownloadControls.kt:96,125-127`); manifest declares no
  `REQUEST_INSTALL_PACKAGES`. On Android 8+ without the grant the installer
  intent fails/blocks with only generic "Install could not be opened" text.

### 6. UpdateReadyCapsule — EXISTS but DEAD CODE (never mounted)
- `UpdateReadyCapsule` (:503-540): card with tag name, verified/unverified
  caption, Install/Dismiss buttons; `UpdateReadyStore` (:177-212) persists
  tag/file/verified/dismissed-per-tag across restarts, `ready()` rechecks
  file existence. Grep: definition only — zero call sites in `ShiinaApp.kt`,
  `MainActivity.kt`, or `FeaturePages.kt` (Mika mounts its glass capsule at
  `MainActivity.kt:821`).
- Stale-state bug if mounted as-is: `remember { UpdateReadyStore.ready }`
  (:506) reads once per composition — a download finishing while the capsule
  host is already composed (or file deleted externally) is not re-read; no
  resume/lifecycle refresh, no 5s auto-dismiss, no disable-auto-update
  confirm dialog (Mika `UpdateReadyCapsule.kt:63-163`).

### Wiring that does exist
`settings/FeaturePages.kt:42-43` imports; `ReleasesPage` (:232-242) toggles
`showMirrors` → `UpdateMirrorsRoot`, else `PlainPage` +
`UpdateRootSection(onOpenMirrors={showMirrors=true})`. Reachable via
`Feature.RELEASES` (:99,166) from About "Release notes" row
(`SettingsScreens.kt:1132`). `ShiinaApp.kt` has no update imports/mounts.
No tests: `app/src/test/java/com/example/shiina/` has only `chat/`,
`settings/` — pure `parseRelease`/`compareVersionNames`/`apiUrlFor`/
`verificationLabel` are untested (agents.md §3 requires tests for new logic).

## APPROVAL REQUEST — proposed implementation wave (edit nothing until "go")

Goal: make P230/P231 real and safe: honest check entry points, integrity
before install, install-permission flow, mounted capsule, mirror hardening,
JVM tests. Recommend two phases; approve Phase 1, defer Phase 2 decision.

### Phase 1 (recommended core)
1. `app/.../update/Updater.kt` (patch, same file):
   - Strict digest gate: accept only `sha256:<64 hex>`; size equality when
     `sizeBytes>0`; mismatch/short file deletes + fails (mirror Mika
     `ApkIntegrity.verify` semantics, rewritten — no verbatim Mika paste).
   - New integrity step before install-ready: `PackageManager
     .getPackageArchiveInfo` → packageName == own, archive versionName ==
     release tag (via existing `compareVersionNames`==0), signer certs ==
     installed certs/history; new `UpdateError` cases (WrongPackage/
     VersionMismatch/Signer) surfaced in UI text.
   - Trusted-URL gate: asset URL must be https and (official github release
     asset of the checked repo OR the exact URL the mirror JSON returned);
     reject non-https.
   - Install permission flow: if `!canRequestPackageInstalls()` launch
     `ACTION_MANAGE_UNKNOWN_APP_SOURCES` (`package:` URI) and show
     "allow installs for Shiina, then tap Install again"; add
     `InstallResult.NotPermitted`.
2. `app/src/main/AndroidManifest.xml`: add
   `android.permission.REQUEST_INSTALL_PACKAGES` (decision point below).
3. `app/.../settings/SettingsLinks.kt`: fix `RELEASES_URL` (×2 consts,
   :15/:51) — NEEDS OWNER INPUT: Shiina's own releases URL, or blank/honest
   until Shiina publishes releases (do not invent a repo URL). Same decision
   drives `Updater.kt:114` `DEFAULT_MIRROR`.
4. `app/.../ShiinaApp.kt`: mount `UpdateReadyCapsule` in the Chat route host
   (top of chat content, above `ChatScreen` :382) + lifecycle-resume re-read
   of `UpdateReadyStore` (patch capsule :506 to re-read on resume).
5. `app/.../settings/SettingsScreens.kt` AboutPage (:1122-1126): "Check for
   updates" routes to `Feature.RELEASES` via existing `onPlaceholder`
   instead of stub label; `settings/AppFacts.kt:225-231` stub removed or
   left unused (specify at approval). `settings2/AboutRoot.kt` UpdateSheet
   copy (:162-166) corrected only if that root gets mounted — else leave.
6. NEW `app/src/test/java/com/example/shiina/update/UpdaterTest.kt`:
   JVM tests for `parseRelease`, `compareVersionNames`, `apiUrlFor`,
   `verificationLabel`, digest-format/size validators (extracted pure).

### Phase 2 (only if approved separately)
- Mirror hardening in `Updater.kt` store+dialog: dedupe, MAX=8, https-only
  normalize, name field, Test-mirror probe, delete-confirm, reset-defaults.
  (Keeps Shiina endpoint model; adopting Mika prefix model = bigger change,
  needs its own plan.)
- Auto-check on launch with persisted `UpdateState` (new file
  `update/UpdateChecker.kt`?) + capsule auto-dismiss/disable-confirm parity.
- Split 828-line god-file (`ApkIntegrity.kt`, `UpdateMirrorStore.kt`,
  roots) per agents.md §1; move strings to `strings.xml` (P232 overlap).

New dependencies: NONE (`PackageManager`, `org.json`, `Settings` intents are
platform/existing). NOT touched: `:core`, gradle/catalog, Mika repo,
`docs/mika-parity-todo.md` (P230/P231 ticked only after §3 verification),
background service/DownloadManager migration, signing config.

Verification after approval (agents.md §3, this audit ran none of it):
`./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug`; aapt
badging `com.example.shiina`; install on 192.168.43.1:5555; visit RELEASES
states (up-to-date/available check-failed/no-APK/progress/verified/
unverified/checksum-mismatch-deletes/wrong-package+signer blocked/
install-permission settings round-trip), mirrors add/edit/delete/primary/
invalid, capsule shows after download, survives relaunch, dismiss persists;
screenshots. Note: user preference on file is GitHub-Actions builds — owner
to confirm local-gradle (§6) vs Actions for this wave.

Decisions needed from approver: (a) Shiina releases URL for `RELEASES_URL`/
default mirror, or none yet? (b) `REQUEST_INSTALL_PACKAGES` in manifest OK?
(c) Phase 2 in or out? (d) About stub removal vs leave `AppFacts` untouched?

Status this wave: AUDIT ONLY — no file edited except this `.verify/UPDATE-A3.md`.
