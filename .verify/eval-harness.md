# P240 eval harness — design outline (NOT executed)

Status: written in the code-only wave (8C). Nothing in this document has
been run: no `./gradlew`, no `adb`, no device install. All commands below
are the future runbook for whoever executes the harness. Do not treat any
section as a result.

Scope: unit tests + eval harness for the new app-side state holders in
`app/src/main/java/com/example/shiina/{tasks,voice,capsule,notifications,
channels,mcpbridge,pluginsapp,calls,assistant,media,exporting,backup,
diagnostics,runrecords,i18n,selfcheck,permissions2,keepalive,settings2}`.
Existing tests, sources, build files and `:core` were not edited.

## 1. What was written

| Layer | Location | Needs |
|---|---|---|
| JVM unit tests (19 packages) | `app/src/test/java/com/example/shiina/<pkg>/*Test.kt` | JUnit 4 only (already declared); `org.json:json:20240303` test dep already declared for org.json paths |
| Instrumented harness | `app/src/androidTest/java/com/example/shiina/evalharness/EvalHarnessTest.kt` | `androidx.test` runner already configured (`AndroidJUnitRunner` in `app/build.gradle.kts`); **verify test deps before running** — see §6 |
| This design doc | `.verify/eval-harness.md` | — |

Rule applied throughout: test only pure logic on the JVM (data holders,
codecs with injected ciphers, parsers, decision predicates, temp-dir
`java.io.File` work, StateFlow state machines). Where a holder needs
Android `Context`/Service/Keystore, the JVM side asserts only its pure
members and the Context half is named as device-bound in the harness.
No Android stub is faked, no `Context` is mocked.

## 2. JVM unit coverage per package (pure functions)

Run target (future): `./gradlew :app:testDebugUnitTest`

- **tasks** — `BlanksEngineTest`: `parse`/`fields` distinct order, spaced
  names, blank/malformed/overlong markers, `validName`, 12-field limit,
  `fill` (trimmed substitution, null-not-partial, over-limit null,
  template never mutated), `cursorOffsetForField` /
  `templateCursorForField`, `plain`, `hasBlanks`.
  `PlanStoreTest`: `Plan` view (title Elvis incl. empty-reminder behaviour,
  one-time rule, group precedence, lastResult), `planDueState` (scheduled/
  paused/interval missed slots/due-now/minute label/calendar=1),
  `planWhenLabel` (paused `—`, overdue branch, interval/once prefixes),
  `weekdayShort`, `formatPlanTime` (explicit zones + bogus-zone fallback),
  `historyFromWindows` (newest-first, cap 10, lowercased status, null
  reason). `SavedTaskStoreTest`: `parseForTest` only (sort, derived
  fields, skips, defaults, garbage→empty) + `FilledTaskResult`.
  `PlanSchedulerTest`: `PlanBootReceiver.BOOT_ACTIONS`, action strings,
  `ExactAlarmState`, `DueEntry`.
- **voice** — `VoiceEndpointTestTest`: `validationProblems` (all/only/
  order), kind constants, config-record defaults, `VoiceCallRecord`
  defaults. `VoicePacksStoreTest`: `modelFiles` over temp dirs
  (non-empty regular files, sorted, nested excluded, missing dir),
  `PackAvailability` holder.
- **capsule** — `CapsuleStateHolderTest`: defaults, publish visual/chip/
  title/thread (copy-on-publish, append), `publishNeedsYou` trim+clamp,
  `clearNeedsYou` only-from-NeedsYou, notes, every unwired dispatcher
  note text, blank send/answer no-ops, wired dispatch incl. answer-clears-
  NeedsYou, open-full→open-app fallback, unregister. Reset via public
  APIs in `@Before/@After` (singleton holder). `CapsuleShortcutsPrefsTest`:
  slot constants, `labelFor` fixed/saved-task/unknown.
- **notifications** — `NotificationRulesTest`: `parseMinute`, quiet-hours
  (same-day, wrap-midnight, equal/unparseable ends), `passes` package +
  keyword (case-insensitive, null title/text), `applyRules` order,
  `dedupByKey` via core `NoticeDedup` (same key+time dropped, newer post
  fresh), `groupByApp` ordering, `catchUpGroups` watermark gates + strict
  `>` both-watermarks via core `CatchUp`, `displayTitle` fallbacks for
  non-chat packages, `toCoreRecord`, `CatchUpWatermarks.known`.
- **channels** — `ChannelStoreTest`: `ChannelConfig.statusLine` all
  branches incl. `hasToken` flag, `probeLine`/`sendLine` absence + suffix,
  `ChannelCatalog` ids/labels/bases/hints, probe early exits (blank token
  per channel, malformed Telegram token, unknown channel — none touch the
  network), `canSendTest`, `sendTestMessage` guards (WeChat refusal,
  connect-off, no-token, no-owner), `wechatSendUnavailableLine`,
  `newClientId`.
- **mcpbridge** — `McpServerStoreTest`: `fromJson` with injected JVM
  AES-GCM `KeyCipher` (round-trip incl. sealed headers/OAuth/probe
  fields, defaults, skips, garbage, wrong-key/plaintext→absent),
  `McpServerConfig` defaults, `McpProbeOutcome`. `RelayProbeTest`: blank/
  malformed/non-HTTP refusals (pre-network), `RelayConfig` defaults.
- **pluginsapp** — `PluginStoreTest`: `entryFor` over temp dirs (manifest
  fields, no-manifest fallback, blank-name fallback, corrupt manifest,
  recursive `fileCount`), `PluginPrefs.isEnabled` default-on,
  `safeDirName`/`safeEntryName`.
- **calls** — `AnswerPolicyTest`: `normalizeNumber`, `shouldAutoAnswer`
  (disabled, withheld, always-mine beats all, ALL/UNKNOWN/LISTED/NONE,
  rule substrings, blank-rule guard), who ids/labels.
  `CallStateHolderTest`: `Checklist.firstBlocker` order + `ready`,
  simError non-blocking, `formatCallDuration`, `toCoreTemplates` filter/
  mapping, persona/summary defaults, `CallAudioMode` ids,
  `StandardAudioPipeline.rmsOf` + `State.realtimeStatus`.
- **assistant** — `AssistPanelHolderTest`: register/unregister callbacks,
  defaults hidden, extra key, recognition-stub constants
  (`UNSUPPORTED_MESSAGE`, `ERROR_NOT_WIRED`==5 inlined const),
  `engineWired` toggle restored to false.
- **media** — `MediaPortsTest`: `MutableVideoGenStagePort` mapping +
  terminal hooks, `VideoGenResult` poster-byte equality/hash,
  `imageGenResultOf` mapping, `routeVision` (no-image, primary, fallback
  skip missing/non-vision, unknown-vision flagged, no host list, no vision
  models, unassigned, blank candidates), `hostVisionModels`, history
  rows, stage enum has no percent.
- **exporting** — `ExportDocumentBuilderTest`: markdown inclusion flags,
  JSON shape via org.json, HTML escaping, escapeHtml/Xml, DOCX real zip
  (`[Content_Types].xml`, `_rels/.rels`, `word/document.xml`, escaped
  text, PK signature), report DOCX, PDF refusal in `bytes`/`previewText`,
  format facts, `fileName`, `plainLines`, `ExportShare.mimeOf`, empty
  conversation. `ExportRedactorTest`: literal secrets longest-first +
  <4 guard, credential shapes, known key shapes (sk/JWT/GitHub/AWS/Slack),
  innocuous text untouched, PII only with `hidePii` (email, intl/PH/
  dashed phones), `redactMessages` all fields, `exportMessageId`
  stability, manifest JSON + distinct formats, `ExportPackage.entriesFor`
  (PDF filtered, deduped), `writeZip` entries+manifest hashes,
  `writeSingleFile` PDF refusal.
- **backup** — `PlainDataTest`: FILES ledger, `legacyPlain` (bare-cipher
  decrypt, plaintext→null, short→null, wrong-key→null, locked-keystore
  propagates, bad-tag→null), envelope byte recognition, `dirBytes`
  recursion/missing/file, `ZipImportReport` counters + kind constants,
  `BackupInfo`, `BackupEngine.DIR`.
- **diagnostics** — `DevOptionsStoreTest`: defaults, `toJson`/`fromJson`
  round-trip, missing-key defaults, unknown/wrong-type tolerance,
  constants. `DiagLogTest`: unbound ring (newest-first `recent`,
  window/non-positive, blank-event drop + trim, detail cap, capacity
  drop-oldest, clear/exportText oldest-first JSON), `CrashGuard`
  not-installed initial state. Ring is singleton: tests clear in
  `@Before/@After` and use unique event names.
- **runrecords** — `RunRecordStoreTest`: `durationMs` clamp,
  `toJson`/`fromJson` round-trip (null modelId key absent), defaults +
  blank-status→failed, tool trim/drop, modelId trim/blank→null, store
  constants, `computeRunStats` (empty, counts/averages, succeeded-null,
  first-seen order), `formatRunDuration` ms/s/min boundaries.
- **i18n** — `AppLanguageTest`: `fromTag` exact→primary→SYSTEM,
  tags/labels, `ClockFormat.fromId`, fixed patterns,
  `ClockFormat.format` under pinned UTC default zone (restored),
  shipped-locales facts, `enumerateResourceDirs` over temp `res/`
  (locale vs qualifier vs file). `StringsAuditTest`: temp-tree scan
  (uppercase `Text("` only, build/ skipped, missing→[], file-root→[]),
  sort order, `totalCount`, `summary`.
- **selfcheck** — `SelfCheckRunnerTest`: `reportText` (lowercase
  statuses, optional resource-count line, empty), `formatBytes`
  (B/KiB/MiB/GiB, negative), status enum.
- **permissions2** — `PermissionExplainerTest`: SPECS size/order/no-dupes,
  special-row kinds, rationale↔specs key equality,
  `actionFor` table (undeclared→null, denied-dangerous→RUNTIME,
  granted→APP_DETAILS, special rows always their page),
  `actionLabel`, `GrantState` enum.
- **keepalive** — `KeepAliveServiceTest`: constants, `KeepAliveState`
  holder incl. nullable exact-alarm fact.
- **settings2** — `SettingsDestinationIndexTest`: blank-query identity,
  id/label/keyword matching (case-insensitive, query trimmed),
  no-match empty, route coverage (9 routes, no Placeholder), no duplicate
  ids, human labels, Feature/SettingsPage sources, Skills dedupe.

## 3. Instrumented (adb-less unit core vs device steps)

The JVM unit core above is the adb-less part: it must pass with no
device/emulator. The device half (`EvalHarnessTest`) covers only
file/prefs round-trips that are safe to run against the test app's own
storage and restore prior state afterwards:

1. `SavedTaskStore` upsert→load→remove under real filesDir.
2. `DueLedger` record dedupe on (planId, dueAtMs) + clear.
3. `RunRecordStore.recordRun` normalisation (tool trim/distinct, modelId
   trim) + load newest-first. Note: no delete API exists; this leaves one
   tiny eval record — acceptable harness residue, documented in-test.
4. `DiagLog` bind/record/recent + file exists + clear; `DevOptionsStore`
   save/load round-trip, restored to defaults.
5. `NotificationRulesStore` save/load round-trip, restored to defaults.
6. `BackupZipEngine.dirBytes` on a real temp tree.

Future device steps (not in the harness file; add only with explicit
scope): PlanStore setEnabled canToggle gate, ChannelStore sealed-token
save/load with the real KeystoreKeyCipher, McpServerStore/RelayStore/
CallStores sealed round-trips, McpProbe/ChannelProbe/VoiceEndpointTest/
RelayProbe live-network honesty checks against unreachable endpoints
(refusal text only, never success claims), BackupZipEngine
export→import round-trip on a throwaway zip, MediaHistoryStore/
VisionGroupsStore file round-trips, PluginStore.scan/entryFor under
filesDir/plugins, VoicePrefs SharedPreferences defaults.

## 4. Blocked / Android-bound holders (named, not faked)

These have no honest JVM test without faking Android; several also have
no honest device test without grants/services/live counterparties:

- **tasks**: `PlanStore`/`SavedTaskStore`/`DueLedger` file I/O (Context
  filesDir) — device half in harness (SavedTask/DueLedger); `PlanScheduler.
  rearm/cancel/recordDue`, `PlanReadiness.rows`, receivers — AlarmManager/
  PendingIntent/PowerManager/Keyguard. Seam needed: injectable Clock +
  AlarmManager port, or accept device-only.
- **voice**: all `VoicePrefs` (SharedPreferences + KeystoreKeyCipher
  sealing), `VoicePacksStore` Context halves (ApplicationInfo nativeLib),
  `ReadAloudController` (TtsEngine), `CapsuleVoiceCallbacks` factory
  (VoiceInputController), `VoiceCallStore` file I/O, `VoiceEndpointTest.
  probe` (live HTTP). Seam: cipher/prefs injection exists only for MCP.
- **capsule**: `CapsuleShortcutsPrefs` load/save/move (SharedPreferences),
  `CapsuleService` (Service + WindowManager), Compose roots.
- **notifications**: `NotificationRulesStore`/`CatchUpWatermarksStore`
  file I/O (device half for rules), listener access checks, `passes`
  quiet-hours branches (default-zone dependent — device-run only),
  `ShiinaNotificationListener` itself.
- **channels**: `ChannelStore` (KeystoreKeyCipher file I/O + SettingsPrefs
  mirror), `ChannelProbe.probe/sendTestMessage` network paths (Telegram/
  Discord/Slack/WeChat APIs), `ChannelSetup` UI.
- **mcpbridge**: `McpServerStore`/`RelayStore`/`ComputerPrefs` Context +
  Keystore file I/O, `McpProbe.probe` (real core handshake over OkHttp),
  `RelayProbe` live GET.
- **pluginsapp**: `PluginStore.scan/delete/importTree/importZip`
  (filesDir + ContentResolver/SAF + ZipInputStream over picked URIs),
  `PluginPrefs` file I/O.
- **calls**: `AnswerPolicyStore` prefs, `CallStateHolder` Telecom
  (`Call`, TelecomManager, SubscriptionManager, ContextCompat checks),
  `ShiinaInCallService`, `StandardAudioPipeline` (AudioRecord/AudioTrack/
  ToneGenerator), `CallPersonaStore`/`CallTemplatesStore`/
  `CallInstructionsStore`/`CallSummariesStore` (Context + sealing),
  `OutgoingCallRoot.realSimList`, intent builders in `CallSettingsRoot`.
- **assistant**: `ShiinaVoiceInteractionService`/
  `ShiinaVoiceInteractionSessionService`/`AssistSession` (system voice
  services), `AssistPanelHolder.onSessionShown` fallback launch,
  `ShiinaRecognitionService` callbacks (RecognitionService), `AssistPanelRoot`.
- **media**: `MediaGallerySaver` (MediaStore/ContentResolver),
  `ImageGenResult.decodeBitmap/contentUri`, `MediaHistoryStore`,
  `VisionGroupsStore`, `availableModelsFromProviderStore` (ProviderStore),
  all Compose roots, host `generate()` implementations (none exist).
- **exporting**: `ExportShare.shareFileIntent/shareTextIntent/
  copyToClipboard/writeTempExport/fileProviderAuthority` (Context,
  FileProvider, ClipboardManager), all dialogs/menus. `writeZip` temp-file
  write path is JVM-tested; SAF destinations are device-only.
- **backup**: `BackupEngine` (ConversationStore/MemoryRuntime/SettingsPrefs/
  Base64 file I/O), `BackupZipEngine.exportBackup/importBackup/
  storageBreakdown/clearSection` (Context orchestration; private zip-slip
  and allowlist guards exercised only end-to-end), `RestoreGate` +
  `BootRestoreReceiver` (filesDir + Log + boot broadcasts),
  `PlainData.cipher` (AndroidKeyStore), `BackupScreen`.
- **diagnostics**: `DiagLog.bind` file merge/persistence, `DevOptionsStore`
  file I/O, `CrashGuard.install` (default handler + `Process.killProcess`),
  all roots.
- **runrecords**: `RunRecordStore.load/recordRun/size` file I/O,
  `RunRecordsRoot` UI.
- **i18n**: `AppLanguage.current/save/isRtl` (SettingsPrefs + TextUtils),
  `systemTag`, `I18nPrefs` file I/O, `LocalePickerRoot`.
- **selfcheck**: `SelfCheckRunner.run` (PackageManager, Settings.Secure,
  StatFs, ProviderStore, DeviceAccess, TtsEngine query), `hasTtsEngine`,
  `SelfCheckRoot`.
- **permissions2**: `declaredPermissions/snapshots/intentFor`,
  `PermissionIntents` (PackageManager/AlarmManager/Settings intents),
  `PermissionExplainerRoot`.
- **keepalive**: `KeepAliveService` lifecycle/FGS/notification,
  `isRunning/readState`, `batteryExemptionIntent/exactAlarmIntent`,
  `KeepAliveRoot`.
- **settings2**: every root is Compose over Context/prefs/stores;
  `EnvVarsRoot` private seal helpers (real KeystoreKeyCipher, filesDir) —
  fail-closed behaviour is device-only.

## 5. Scripted runbook (outline only — not executed)

```bash
# 0. Preflight (read-only): confirm the org.json test dependency and the
#    instrumentation runner are present in app/build.gradle.kts, and that
#    `git status` shows only the intended new test files + this doc.

# 1. JVM unit core (adb-less):
./gradlew :app:testDebugUnitTest
#    Expected: all *Test classes in the 19 packages above pass;
#    DiagLogTest/CapsuleStateHolderTest reset singleton state per test.

# 2. Device half (requires a connected device/emulator + adb):
adb devices
./gradlew :app:connectedDebugAndroidTest \
  --tests "com.example.shiina.evalharness.EvalHarnessTest"
#    Expected: 6 tests pass; eval rows cleaned up except one documented
#    RunRecordStore row. Re-run must also pass (idempotent labels).

# 3. Full gates per agents.md §3 (separate approved task):
./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug
#    + APK badging check. Device-visit UI states if the task includes UI.
```

Failure triage order: (1) compile errors from API drift — fix tests to
the shipped signatures only, never edit sources in this wave; (2) JVM
stub crashes (`not mocked`) — move that assertion to the device half
instead of mocking; (3) order/timezone flakes — check singleton resets
(CapsuleStateHolder, DiagLog) and default-zone pinning (ClockFormat,
quiet-hours branches intentionally device-only).

## 6. Open risks / verification debt (honest)

- **Not compiled, not run.** Signatures were taken from source reads in
  this wave, but kotlinc has not checked these files. Highest-risk spots:
  `android.R.drawable` / `Intent.ACTION_*` constant access,
  `RecognizerIntent.RESULT_CLIENT_ERROR` inlining, `VideoCapabilities()`
  defaults, `TriggerDefinition` init constraints for calendar fixtures,
  org.json `JSONArray(JSONObject)` constructors in fixtures.
- **Instrumented deps unverified.** `connectedDebugAndroidTest` needs
  `androidx.test.ext:junit` / runner on the androidTest classpath; only
  the runner string is confirmed in `app/build.gradle.kts`. Check
  `gradle/libs.versions.toml` before step 2 — adding deps is a separate
  approved change, not part of this wave.
- **Singleton leakage across JVM tests.** `CapsuleStateHolder` and
  `DiagLog` are process-wide; resets use public APIs. If test ordering
  ever runs `DiagLogTest` after a bound-context test in the same JVM,
  `clear()` still empties the ring but persistence stays bound —
  `exportText` assertions assume the unbound JVM fork; keep the harness
  device tests in `androidTest` (separate process) only.
- **Timezone-sensitive assertions avoided on JVM** (`passes` quiet
  branches, probe/send line clocks, `planWhenLabel` calendar/daily
  strings, `formatPlanTime` system-zone fallback length-only). These are
  device-run or structurally asserted, per §2 notes in each test file.
- **`run` self-check, live probes, Telecom, overlay, FGS, SAF** remain
  unverified by design (§4). Claiming them covered would be faking.
