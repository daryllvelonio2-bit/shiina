# Shiina post-CI end-to-end device verification plan

> **Scope:** Static inspection only (2026-12-23) for commit `db3b787`,
> CI run `51438254208` (background on GitHub Actions — do not block on it,
> do not poll in a loop). No local Gradle/tests/builds were run, no
> production code was edited, nothing was committed or pushed.
> Source of truth for item text: `to-do.md` Part 2 (`TEST-001..200`,
> lines 1214–2252), plus device-only leftovers in `docs/polish-todo.md`
> and unchecked upstream items in `docs/shiina-delta-todo.md` (M1–M42,
> W1–W24 — see §9; most are not-yet-ported features, not device tests).
>
> **How to read this plan:** each `TEST-###` row gives (a) automated/unit
> coverage already present, (b) the manual device step still required,
> (c) expected observable result, (d) safe adb/screenshot commands where
> applicable. "Automated" means a JVM unit test (`:core:test` /
> `:app:testDebugUnitTest`, both run in the `build` job) or an
> instrumented test (`:app:connectedDebugAndroidTest`, PR/manual only —
> see `.github/workflows/build.yml` `a11y-screenshot` job). Neither
> proves on-device behaviour with real providers, Telecom, WebView, or
> system services; that is what the manual column is for.
>
> **Coverage key:** `UNIT` = JVM test pins the logic/store/parser.
> `INSTR` = instrumented test (emulator, PR/manual CI only, not push).
> `SCRIPT` = existing device script (`.verify/*.py`, `tools/*.sh`).
> `—` = no automated coverage found; device step is the only evidence.
> Counts are static `grep -rho "@Test"` recounts on `db3b787`:
> core 2,653 in 318 files, app-unit 1,150 in 158 files, androidTest 10
> in 3 files (A11ySmokeTest 1, A11yScreenshotRegressionTest 3,
> EvalHarnessTest 6). README/agents.md quote older counts — recount
> before quoting either.

---

## Addendum (2026-12-23) — blocked on device unlock

Both devices block every TEST-001..200 device pass:
`192.168.43.1:5555` (Shiina 0.1.450, PIN-locked) and
`192.168.43.214:5555` (no Shiina, locked). Nothing below was
executed when written. Resume in exactly this order once the user
unlocks both phones; §0/§2/§4 above remain the pass definitions —
this addendum only unblocks entry. It supersedes §0's install line
(CI `51438254208` artifact) with the newer run below.

### (a) Check lock state (read-only)

```sh
cd ~/Documents/GitHub/shiina   # repo root
adb connect 192.168.43.1:5555
adb connect 192.168.43.214:5555
adb devices -l   # device=reachable; unauthorized=accept RSA prompt on phone (needs unlock); offline=adb disconnect <serial> then reconnect
for S in 192.168.43.1:5555 192.168.43.214:5555; do
  echo "== $S =="
  adb -s $S shell dumpsys window windows | grep -E "isStatusBarKeyguardShowing|mShowingLockscreen"  # =true means locked
  adb -s $S shell dumpsys power | grep -m1 mWakefulness   # AWAKE / ASLEEP
  adb -s $S shell pm path com.example.shiina || echo "Shiina not installed"
  adb -s $S shell dumpsys package com.example.shiina | grep -E "versionName|versionCode"
done
```

If the keyguard grep prints nothing (OEM variance), cross-check
`adb -s $S shell dumpsys trust | grep -i locked`, and treat no
Shiina `ResumedActivity` in step (c)1 as still locked. User action:
unlock both phones (PIN + accept any adb prompt) — nothing here
dismisses a secure keyguard for them.

### (b) Install latest release APK on both serials — only once CI 51441330466+ succeeds

```sh
gh run view 51441330466   # require conclusion: success; version is 0.1.<run_number> (build.yml), NOT derivable from the run id — use latest
gh release list --limit 3 # newest v0.1.<run_number> must be the 51441330466+ build
mkdir -p /tmp/shiina-apk
gh release download --pattern '*.apk' --dir /tmp/shiina-apk --clobber   # no tag arg = latest release
APK=$(ls -t /tmp/shiina-apk/*.apk | head -1); echo "$APK"
adb -s 192.168.43.1:5555 install -r "$APK"  # ⚠ MUTATING: upgrade-in-place (TEST-200); data preserved (shared ci-debug key)
adb -s 192.168.43.214:5555 install "$APK"   # ⚠ MUTATING: fresh install (TEST-001)
for S in 192.168.43.1:5555 192.168.43.214:5555; do adb -s $S shell dumpsys package com.example.shiina | grep -E "versionName|versionCode"; done
```

### (c) First pass the moment both phones unlock — P0+P2, in order

Target `192.168.43.1:5555` (provider-configured; `.214` repeats
steps 1–2 only until P1 configures a provider there — `desk_test.py`
on `.214` will honestly FAIL stage 04 until then, per PIPELINE.md
preconditions; do not mark P2 PASS on `.214`):

```sh
SERIAL=192.168.43.1:5555
# 1 launch (P0 smoke: TEST-002/014; scripts below also skip onboarding if shown)
adb -s $SERIAL shell am force-stop com.example.shiina
adb -s $SERIAL shell am start -W -n com.example.shiina/.MainActivity
sleep 6
adb -s $SERIAL shell dumpsys activity activities | grep -m1 ResumedActivity  # must name .MainActivity
# 2 screencap proof
SHOTDIR=.verify/shots-unlock-$(date +%Y%m%d-%H%M%S); mkdir -p "$SHOTDIR"
adb -s $SERIAL exec-out screencap -p > "$SHOTDIR/p0-launch.png"
file "$SHOTDIR/p0-launch.png"   # expect PNG image data; 0-byte => fallback below, do NOT abort
# 3 desk_test (P2 core TEST-017: persisted completed turn; exit 0 = PASS, default 600s bound)
python3 .verify/desk_test.py --device $SERIAL
# 4 persist_probe (TEST-033/053: marker survives force-stop + relaunch; exit 0 = PASS)
python3 .verify/persist_probe.py --device $SERIAL
# 5 read-back regardless of screenshot outcome
adb -s $SERIAL exec-out run-as com.example.shiina cat files/conversations/shiina-chat.json | tail -c 2000
```

**If screencap returns 0 bytes** (known EMUI behaviour — Huawei
EMUI 12 verified 2026-12-16, `.verify/desk_test.py:112`): do not
abort, do not retry-loop, do not relax asserts. `desk_test.py` is
built for this — it warns `[shot-WARN]`, saves a `<stage>.txt`
UI-text dump, and rests its verdict on the persisted record;
continue and judge by exit code. `persist_probe.py` is **not**:
its `shot()` raises on empty screencap
(`.verify/persist_probe.py:113`) and aborts the probe. On 0-byte
screencap, record TEST-033 by fallback instead —
`adb -s $SERIAL shell uiautomator dump /sdcard/ui.xml && adb -s $SERIAL shell cat /sdcard/ui.xml`
before/after relaunch plus step-5 `run-as cat` showing the marker
turn after force-stop — and mark screenshot evidence NOT TESTED
(screencap-empty). Never edit a probe mid-pass to force PASS.

Scripts passing is the gate, not the whole pass: then continue P2
per §1 (019 Stop, 021 scroll, 036 error bubble, 041/042/046 task
card, 050/051 background + notification). Record per §14 (device,
Android version, versionCode, CI run id, date, tester,
PASS/FAIL/NOT TESTED + evidence path).

`.verify/PIPELINE.md` checked 2026-12-23 against code: `--device`/
env resolution, `desk_test.py`/`persist_probe.py` invocations,
bounds, and store path all match `pipeline_adb.resolve_device` +
scripts; only its stage-01 screenshot prose was stale (desk_test
now best-effort fallback) — corrected there same date.

---

## 0. Preconditions and safe command kit

Run from the repo root (`~/Documents/GitHub/shiina`). All adb commands
below are read-only or navigation-only unless marked ⚠ MUTATING.
`${SERIAL}` = the one connected device/emulator serial; resolve it
explicitly — never rely on a default.

```sh
# Resolve + identify (safe)
adb devices
SERIAL=<serial-from-adb-devices>          # e.g. emulator-5554 or phone IP:port
adb -s $SERIAL shell pm path com.example.shiina
adb -s $SERIAL shell dumpsys package com.example.shiina | grep -E "versionName|versionCode"
adb -s $SERIAL shell wm size; adb -s $SERIAL shell wm density

# Install the CI artifact (⚠ MUTATING: overwrites in place; preserves data
# only if the existing install used the same debug keystore — TEST-200)
adb -s $SERIAL install -r shiina-debug.apk   # from CI run 51438254208 artifact / rolling release

# Launch + foreground proof (safe)
adb -s $SERIAL shell am start -W -n com.example.shiina/.MainActivity "0"
adb -s $SERIAL shell dumpsys activity activities | grep -m1 ResumedActivity

# Screenshot (safe; EMUI may return empty — then use the text-dump fallback)
adb -s $SERIAL exec-out screencap -p > /tmp/shiina.png   # assert PNG magic, not just non-empty
adb -s $SERIAL shell uiautomator dump /sdcard/win.xml && adb -s $SERIAL shell cat /sdcard/win.xml

# Tap-free navigation (safe; no chat turn, no run record — verify by dump/shot)
tools/shiina-open.sh --list
tools/shiina-open.sh open_settings          # or open_<route> / open_feature_<key> / open_setting_<page>
tools/shiina-open.sh open_file files/runs/<id>/events.jsonl

# Settings deep link with focus (safe)
adb -s $SERIAL shell am start -a android.intent.action.VIEW \
  -d "shiina://settings/permissions?focus=screen_off_alarm" -n com.example.shiina/.MainActivity

# Send a real prompt through the bridge (⚠ MUTATING: starts a run / costs tokens)
tools/luna-ask.sh "Explain what a coroutine is in 2 sentences" 180

# Debug-build state read-back (safe, debug only; release builds refuse run-as)
adb -s $SERIAL exec-out run-as com.example.shiina cat files/conversations/shiina-chat.json > /tmp/shiina-chat.json
adb -s $SERIAL shell run-as com.example.shiina ls files/runs files/automation-status.txt

# Existing device pipelines (safe; bounded waits, loud failure, no fallback serial)
python3 .verify/desk_test.py --device $SERIAL          # launch→send→persisted-record assert (A45)
python3 .verify/persist_probe.py --device $SERIAL      # send→force-stop→relaunch→marker survives (TEST-033/053)
```

Rules inherited from `docs/ui-automation-map.md` + the
`shiina-ui-automation` / `shiina-ui-trigger` skills: prefer command
navigation over taps; use `open_chat <uuid>` for session switching;
verify every command by dump/screenshot/state file (navigation has no
acknowledgement); never use Android accessibility gestures to operate
Shiina itself (own-package guard); do not send a prompt while the
drawer is open; coordinates must come from a fresh dump on the actual
device (the skill's 720×1540 numbers are one phone's override space).

Clear-data / fresh-install steps (TEST-001..015, 103, 118) are ⚠
DESTRUCTIVE — `adb shell pm clear com.example.shiina` or uninstall —
and must only run on a test device/emulator, never on a daily-driver
install whose data matters.

---

## 1. Pass map (efficient device passes)

| Pass | Name | TEST items | Entry condition |
|---|---|---|---|
| P0 | Install / launch / upgrade | 001, 002, 014, 200 (+ desk_test, persist_probe) | CI run green; artifact in hand |
| P1 | Onboarding / providers | 001–015, 173–176, 185 (partially) | Fresh install (clear data) on test device |
| P2 | Chat / tasks core | 016–060 | One configured provider (or ZenFree) |
| P3 | Drawer / projects | 061–075, 064 | P2 chat exists |
| P4 | Browser | 076–095 (+092 via chat) | Network on |
| P5 | Files / terminal / sandbox | 096–108 | Fresh sandbox (first-run unpack untested until here) |
| P6 | Mini apps / plugins | 109–115 | A `.shiinaapp` + a safe test plugin fixture ready |
| P7 | Voice / calls / a11y-service | 116–135 (+123–124) | arm64 device for packs; second phone/SIM for calls |
| P8 | Tasks / memory / skills / companion / remote | 136–165 | Channel bot tokens; second machine for LAN/relay |
| P9 | Settings / appearance / i18n / diagnostics / backup / updater | 166–200 | — |

Cross-cutting repeats inside passes: rotation (192), 200% font (191),
TalkBack (190), offline (193), low-memory (194), safety gates
(195–197), redaction (198–199). Run them once per relevant screen
rather than per item — see the consolidated rows in §10.

**Prioritised first device pass (do this before anything else):**
P0 smoke + P2 core happy path on one configured device:
`desk_test.py` PASS (persisted completed turn), TEST-017 (real streamed
reply), TEST-019 (Stop), TEST-021 (scroll pin/FAB), TEST-033
(persistence via `persist_probe.py`), TEST-036 (error bubble),
TEST-041/042/046 (task card → Stop → See process), TEST-050/051
(background task + notification deep-link). That single pass exercises
the agent loop, persistence, notifications, and the two existing
device scripts. Everything else is depth.

---

## 2. P0 — Install / launch / upgrade (TEST-001, 002, 014, 200)

| ID | Automated already present | Manual device step still required | Expected observable | Safe commands |
|---|---|---|---|---|
| 001 Fresh install welcome | INSTR: A11ySmoke `languagePickerTreeHasContent` (tree-displays only, emulator). UNIT: `OnboardingTourTest` (tour steps advance/clamp). — no fresh-install device proof | ⚠ Clear data on test device, launch cold | Welcome: logo, intro, 4 dots (dot 1 active), Get started / Skip setup | `pm clear` (test device only) → `am start -W`; screencap + dump |
| 002 Skip setup | SCRIPT: `desk_test.py`/`persist_probe.py` both tap real "Skip setup" node if shown. UNIT: `OnboardingTourTest` sample-prompt hiding | Tap Skip setup; cold-relaunch | Lands on Chat Home; onboarding does not reappear | `am force-stop` + `am start -W`; dump asserts no Welcome text |
| 014 Complete onboarding → Chat | UNIT: `PhoneSetupFlowTest` (22), `AccessRequirementsTest` (9). — no device chain proof | Walk Welcome→Model→Phone→App access→Finish | Chat empty state; Back does not return to onboarding | `tools/shiina-open.sh open_welcome` re-entry check |
| 200 Clean upgrade-in-place | — (no test can prove keystore match) | Install CI `shiina-debug-apk` over existing install; check About version | Installs without uninstall; conversations/settings/memory preserved; version bumped | `install -r`; `dumpsys package … versionName`; `run-as cat …shiina-chat.json \| wc -c` before/after |

Duplicates/already-covered: 001/002/014 are one continuous fresh-install
walk — do not restart three times. 200 subsumes the "relaunch" half of
033/053 (see §10).

---

## 3. P1 — Onboarding & providers (TEST-003–013, 015, 173–176)

| ID | Automated | Manual step | Expected | Commands |
|---|---|---|---|---|
| 003 Model-step Next gating | UNIT: `OnboardingTourTest`. — gating is UI state | Get started → Set up a model, no provider | Next disabled/gated; Later proceeds without a key | dump: assert Next node disabled |
| 004 Add provider (valid key) | UNIT: `ProviderModelFactoryTest` (11), `ProviderStoreTest` (4), `VendorAbilitiesTest` (9). Live fetch is NOT tested | Add provider (OpenAI/DeepSeek/OpenRouter), paste valid key, Test and save | Real model list fetched; provider saved; main model selected; Next enables | ⚠ costs a live API call; screenshot the saved provider row |
| 005 Add provider (invalid key) | UNIT: `ProviderStoreTest` upsert/remove. — failure surfacing untested | Enter `sk-invalid123`, Test and save | Clear auth/connection failure; no falsely-verified save | dump of error text |
| 006 Add Free (ZenFree) | INSTR: A11yScreenshot `freeDownload_screenshotGolden` + smoke tree assert (emulator, progress text is IO-bound and not faked). UNIT: `ZenFreeTransportTest` (5), `LocalProvider189Test` (4) | Add provider › Free; wait for transport start | ZenFree starts, free models listed, "Free" saved | `run-as ls files/` for transport state; screenshot per stage |
| 007 Phone-setup checklist + Not now | UNIT: `PhoneSetupCopyTest` (9), `PhoneSetupFlowTest` (22) | Advance to Phone control (Step 3); tap Not now | 6-step checklist shown; Not now → Step 4 App access | `open_setting_phoneops` shortcut for re-entry |
| 008 Wireless-debugging pairing code | UNIT: `PhoneSetupFlowTest` wireless states. — live pairing untested | Enable Wireless debugging; Pair device with pairing code; enter port+code | Pairs via local ADB/helper; advances to Connect/Ready | `adb pair` is the host analogue; screenshot each step |
| 009 Restricted-settings guidance (A13+) | — | Sideloaded A13+; tap "Allow restricted settings in App info first" | Opens App info for Shiina (3-dot → Allow restricted settings) | dump asserts foreground settings activity/package |
| 010 Having trouble? sheet | — | Tap Having trouble? on Phone control | Troubleshooting dialog; Copy diagnostics works; scrollable (IMP-078) | rotate to landscape mid-check (feeds 192) |
| 011 App-access live rows + auto-tick | UNIT: `AccessRequirementsTest` (9), `ReadinessGroupsTest` (5) | Grant Microphone/Notifications from Step 4 row | Row ticks On on return without restart | dump row text before/after |
| 012 Special-access redirects | UNIT: `ReadinessGroupsTest` fix-next order | Tap Display-over-other-apps + Battery rows | Exact system settings page for Shiina; row updates on return | `dumpsys activity` foreground check |
| 013 Partial photo selection (A14+) | UNIT: `AccessRequirementsTest` per-API media set | Photos row → "Select photos and videos", pick subset | Granted; recognises partial access, not "Off" | `dumpsys package … grantedPermissions` |
| 015 Re-open phone setup from Settings | UNIT: `UiCommandsTest` (10) route opens | Drawer › Settings › Phone control › Open setup | Wizard opens; returns cleanly to Settings | `tools/shiina-open.sh open_setting_phoneops` |
| 173 Role assignment | UNIT: `ProviderRoleChoicesTest` (9), `RoleChoiceValidationTest` (2), `RunModelsEffortCacheTest` (4), `ProviderRoleChoicesResidualTest` (7) | Settings › Model › Roles: assign distinct models/efforts per role; restart app | Persists; each role uses its model+effort | `run-as cat` prefs; per-role chat smoke (light/vision) |
| 174 Model groups + weighted failover | UNIT: `ModelGroupStoreTest` (3), `ModelPoolBuildingTest` (5) | Create 2-member group as Main; force member-1 failure | Auto-failover to member 2 mid-chat | ⚠ needs a provider that can be made to fail (bad key on member 1) |
| 175 Key pool + rotation | UNIT: `KeyPoolKeysTest` (6) | Add 2nd key to a provider pool; send chats; trip rate limit | Keys masked/sealed; rotation/failover on limit | never screenshot a key value; dump shows masked only |
| 176 OAuth sign-in/out | UNIT: `AccountStoreTest` (5), `AccountModelPickTest` (6) | Sign in OAuth (ChatGPT/xAI/OpenRouter); chat; sign out | Sign-in works; no `refresh_token_reused`; sign-out sticks | ⚠ real account; watch `run-as` account store for sealed-only |
| 177 Web-search provider+key | UNIT: `SettingsLinksTest` (10) links only | Settings › Web search: switch provider (DDG/Tavily/Brave/Ollama); save key | Uniform radio dots/dividers; key masked; search uses chosen provider | feeds 054 |
| 185 Updater check (online/offline) | UNIT: `UpdaterTest` (18) URL/mirror/digest logic | Settings › About › Updates: check online, then airplane-mode check | Online: current vs latest, calm digest copy; offline: clear error + Retry | `svc wifi disable` toggles for tester (manual) |

Note on 004/005: the "Test and save" network round-trip is exactly what
no JVM test covers (`ProviderConnectionTest`-style fakes aside, there
is no live-fetch assertion). Both manual rows are mandatory, and 005
must confirm the invalid key is *not* left marked verified.

---

## 4. P2 — Chat, composer, tasks (TEST-016–060)

| ID | Automated | Manual step | Expected | Commands |
|---|---|---|---|---|
| 016 Empty state + greeting | UNIT: `OnboardingTourTest` sample prompts. SCRIPT: desk_test launch stage screenshots | New chat, no messages | Glass header (Menu, wordmark, Wave/More), time-of-day greeting, morphing composer | `new_chat` bridge command; screencap |
| 017 Send simple question | SCRIPT: `desk_test.py` (send marker → persisted completed turn, runId `desk:…`) — the strongest existing device proof | Type clear 2-sentence question; Send | User bubble right; Thinking briefly; smooth word-by-word stream, no broken spaces | `tools/luna-ask.sh "…"`; `run-as cat shiina-chat.json` |
| 018 Send with no model | — | No provider saved; type Hello; Send | Inline "configure a model" guidance; no crash/hang | dump error/guidance text |
| 019 Stop mid-stream | SCRIPT: bridge `stop` command verified 2026-12-23 (CI 51163084618 record in to-do.md). UNIT: task stop in `RunTimelineModelTest` | Ask 500-word essay; tap Stop (■) mid-stream | Stops immediately; partial reply kept; composer ready | bridge `stop`; `automation-status.txt` read-back |
| 020 Multiline composer growth | — (layout) | Paste 8 lines | Expands to max cleanly; no overlap with banners/top bar | screenshot at 1/4/8 lines |
| 021 Scroll behaviour streaming | UNIT: `ChatSearchPinsTest` (4) find/pin only. Scroll pinning is device-only (see memory: clamped-offset tail anchor) | Stream long reply; scroll up mid-stream; tap FAB | Stays scrolled up while reading; FAB jumps to live bottom | screencap mid-stream + after FAB |
| 022 Markdown rendering | UNIT: `ExportDocumentBuilderTest` is export-side only. Rendering is device-only | Ask for heading/bold/link/quote/kotlin fence/3-col table; test Light+Dark | All render; link tap opens exact URL | screenshot both themes (feeds 037/169) |
| 023 Long-press actions | UNIT: `RegionCaptureTest` (30) long-press plumbing | Long-press assistant msg: Copy, Quote, Select text, Branch | Copy full text; Quote chip docks; handles appear; branch creates conversation | clipboard check via host paste is manual |
| 024 + sheet: photos/files | — (picker is system UI) | + → pick photo + .txt/.pdf | Chips/thumbs above composer; × removes; send delivers | dump chip labels |
| 025 + sheet: camera | — | + › Camera; shoot; confirm (rotate during capture) | Photo attaches even across rotation; sendable | feeds 192 |
| 026 Attachment cap (9) + size | — | Share/attach 11 files | Caps at 9; clear skipped-files notice | `ACTION_SEND_MULTIPLE` share-in (§8 for 030) |
| 027 + sheet shortcuts | UNIT: `UiCommandsTest` (10) | + → Change model / Thinking effort / Skills / Saved tasks | Each opens its picker; chat config updates | `open_feature_*` equivalents |
| 028 In-chat model override | UNIT: `AllowanceTest` (4), session-per-conversation in `ProviderRoleChoicesResidualTest` | Override model for this chat only; send | Chat uses override; global default unchanged | two-chat A/B screenshot |
| 029 Context/usage sheet | UNIT: `ConversationContextTest` (2), `StorageQuotaTest` (4). Counts live-only | Multi-turn chat; open Context sheet | Accurate msg/model-call/token (in/out/cached) counts | compare vs `run-as` records |
| 030 Share-in intent | — (intent is system-delivered) | Gallery/Files → Share → Shiina (text; then image) | Text prefilled / image attached, ready to send | `am start -a SEND` synthetic is *not* equivalent — use real share |
| 031 Hold-to-talk | SCRIPT: none (hold gesture is coordinate/manual; see ui-automation-map G3) | Hold mic; speak; release | Listening card animates held; transcript fills composer on release | needs speaks-aloud tester; dump composer text |
| 032 First-time mic permission | — | Revoke RECORD_AUDIO; hold mic; Allow | Grants; Listening card does NOT stay stuck after finger lifts | `pm revoke` (test device); dump |
| 033 Persistence across cold restart | SCRIPT: `persist_probe.py` (send→force-stop→relaunch→marker in transcript+drawer) | Send, complete, force-stop, relaunch | Exact conversation/messages/task cards restored | `python3 .verify/persist_probe.py --device $SERIAL` |
| 034 New-chat button | SCRIPT: bridge `new_chat` verified 2026-12-23 (items=0). UNIT: `MenuGestureActionsTest` (4) | Tap New in header | Fresh empty chat; previous kept in Drawer | bridge `new_chat`; `run-as` conv count |
| 035 Steer/follow-up while running | — | While task runs, send "Also check the date" | Queues as steer pill; influences running task | `fill_draft`+`send` bridge while working |
| 036 Error bubble on failure | — (failure surfacing is device-only) | Bad key or radio off; send prompt | Clear error state; no crash/permanent spinner | airplane toggle; screenshot error bubble |
| 037 Dark-theme chat contrast | UNIT: `SettingsPureHelpersTest` (7) swatch/contrast math | Appearance → Always dark → Chat | Bubbles/header/composer/Markdown legible | screencap; feeds 169 |
| 038 Custom-image wallpaper | — | Appearance › Custom image; pick photo; return to Chat | Wallpaper behind glass; legible bubbles; clean status bar | screenshot |
| 039 Concurrent multi-chat | — | Slow task in A; switch to B; quick question in B | Independent progress; A shows running indicator in Drawer | `open_chat <uuid-A>` + `<uuid-B>` |
| 040 Back warning w/ background task | — | Task in A; idle in B; Back to exit | Quit confirmation warns active tasks will stop | `dumpsys` still-foreground proof |
| 041 Running task card | UNIT: `RunTimelineModelTest` (10) step/timer models. SCRIPT: desk_test completion only | "Check workspace files and summarize" | Thinking→Running, live mm:ss, steps, Stop/See process | `luna-ask.sh`; poll `files/runs/<id>/events.jsonl` |
| 042 Stop from task card | SCRIPT: bridge `stop` (see 019) | Tap Stop on running card | → Cancelled; no further tool/model calls | `events.jsonl` tail stops growing |
| 043 Needs-you gate shown | UNIT: `AutoConfirmTest` (5) choose logic; `ApprovalButtonsTest` (5) payload round-trip | Ask for irreversible action (SMS/post/send) | Pauses orange Needs-you with exact action + Allow once/Refuse | screenshot card (⚠ do not actually send) |
| 044 Needs-you: Refuse | UNIT: `ApprovalButtonsTest` resolve paths | Tap Refuse | Action NOT performed; acknowledges; concludes safely | `events.jsonl` shows refusal path |
| 045 Needs-you: Allow once | UNIT: same as 044 | Allow a safe gated step | Resumes and completes that step only | confirm single-step completion |
| 046 See process / RunDetail | UNIT: `RunTimelineModelTest`; `SourceScreenTest` (5) | Tap See process on running/done card | Chronological steps, args/outputs, expandable failed/long steps | `open_file files/runs/<id>/events.jsonl` cross-check |
| 047 Source screenshots + zoom | UNIT: `SourcePixelStoreTest` (9), `SourceThumbCacheTest` (3) | Run screenshot-taking task; tap thumb chip | Full-screen zoomable frame from that run | screenshot the zoom |
| 048 HowItWent summary | UNIT: `RunTimelineModelTest` succeeded/criteria | After finish, tap How it went › | Summary, duration, calls, tokens, outcome | compare vs Run Records (060) |
| 049 Takeover overlay | UNIT: `RegionCaptureTest`/`RegionSessionTest` (32) capture plumbing | During phone/vdisplay task: Take over; tap/swipe; Hand back | Undistorted preview; taps land; hand-back resumes agent | screencap takeover (feeds 083 in to-do) |
| 050 Background promotion (FGS) | — (service lifecycle is device-only) | Start task; Home/screen-off 15s; return | FGS notification; task completes; card+answer on return | `dumpsys notification` + shade screenshot |
| 051 Notification tap deep-link | — | Background task; wait for done/Needs-you notif; tap it | Opens the originating conversation/task | `am start` history in `dumpsys activity` |
| 052 spawn_agent parallel + Stop | UNIT: `RunTimelineModelTest` only. Sub-progress (IMP-105) unproven on device | "Research 3 topics in parallel…"; then Stop | Child runs tracked/merged; Stop cancels parent+children | `events.jsonl` child ids |
| 053 See process after restart | SCRIPT: persistence half via `persist_probe.py`. Run-detail half is manual | Complete task; force-stop; relaunch; tap See process › | Persisted timeline loads from disk (IMP-084 behaviour) | combine persist_probe + 046 |
| 054 Web-search tool + citations | UNIT: `WebSearchRoot` radio logic is UI-only; result grounding untested | Configure search; "Search Kotlin 2.1.20 highlights" | Search invoked; source chips/URLs; real-result summary | ⚠ live network + provider cost |
| 055 web_fetch → browser fallback | UNIT: `BrowserBlockerTest` (5) policy only | Ask to read example.com, then a JS SPA | Static via fetch; SPA escalates to built-in browser | observe route taken in RunDetail |
| 056 ImageGen tool/screen | UNIT: `VendorAbilitiesTest` image vendors (9) | Configure image model; generate; tap result | Image card in chat/history; opens in viewer/share | feeds 162 (companion download) |
| 057 VideoGen tool/screen | — | Configure video model; request clip; tap card | Generates, saves to workspace, plays on tap | `run-as ls` workspace media |
| 058 Sandbox exec from chat | UNIT: `ProcRunnerArgsTest` (11) argv/binds. Live proot is device-only | "Run python3 --version / uname -a in the sandbox" | Real output from Alpine sandbox | cross-check 103–104 |
| 059 Phone control via a11y | UNIT: `DeviceAccessTest` (12) component parsing | A11y on; "Open Calculator, 24*7" | Opens app, taps via a11y, reports 168 | screencap target app mid-run |
| 060 Run Records in Settings | UNIT: `RunRecordStore` round-trip (INSTR `EvalHarnessTest`). UI list is manual | Settings › Run records; tap a run | Newest-first; accurate status/duration/tokens; OTLP option (feeds 184) | compare vs `events.jsonl` |

Already-covered flows to not re-prove from scratch: 017 (desk_test),
019/042 (bridge stop + 2026-12-23 live record), 033 (persist_probe),
034 (bridge new_chat). The 2026-12-23 record in to-do.md (CI
51163084618, release v0.1.233 on 192.168.43.1:5555) verified
`status`/`new_chat`/`fill_draft`+`send`/`stop`/`open_drawer`/
`close_drawer` — re-run those against the `db3b787` CI build rather
than treating them as passed for this commit.

---

## 5. P3 — Drawer & projects (TEST-061–075)

| ID | Automated | Manual step | Expected | Commands |
|---|---|---|---|---|
| 061 Open/close drawer | SCRIPT: bridge `open_drawer`/`close_drawer` (2026-12-23 record) | Menu icon / edge swipe | Search, New chat, destinations, projects, recents, Settings gear | `open_drawer`; dump |
| 062 Drawer search + Cancel | UNIT: `ChatSearchPinsTest` (4) match logic | Search older-chat keyword; Cancel | Live filter; Cancel clears query AND hides keyboard (IMP-082) | dump keyboard state via `dumpsys input_method` |
| 063 Rename/pin/archive/delete | — (store persistence is manual) | Long-press conv; each action; relaunch | Immediate update; persists across restart | `run-as cat shiina-chat.json` diff |
| 064 Project create + env masking | — | New project: name+instructions+`MY_FLAG=1`; chat inside it | Project listed; env values masked (keys only); instructions/workspace inherited | screenshot project sheet — assert no secret value visible |
| 065 All 8 drawer destinations | UNIT: `UiCommandsTest` (10) opens every route | Tap Saved/Scheduled/Files/Browser/Mini apps/AI calls/Teach/CLI companion | Every destination opens its real screen; Back clean | `tools/shiina-open.sh open_<route>` ×8 faster than taps |
| 066 Drawer reorder persists | — | Long-press destination; move; exit reorder; reopen app | Order persists after close+reopen | screenshot before/after |
| 067 Archived view + unarchive | — | Archive chat; Archived; unarchive | Moves between lists correctly | paired with 063 — same pass |
| 068 Capsule + QS tile | UNIT: `CapsuleStateHolderTest` (18), `CapsuleShortcutsPrefsTest` (4) | Enable capsule (overlay grant); drag; expand Card; QS tile toggle | Floats over other apps; Card keyboard works; tile state accurate | launch a second app under the capsule |
| 069 Capsule size/shortcuts | UNIT: `CapsuleShortcutsPrefsTest` labels | Settings › Floating capsule; resize 70–100%+; customise slots | Resizes without clipped controls (IMP-048) | screenshot at 70% |
| 070 System Assist panel | UNIT: `Assistant*` sealed/logic only (6 app tests) | Set Shiina as default assistant; trigger gesture over another app | Panel opens over current app, captures context, sends prompt | feeds IMP-049 IME check |
| 071 Keep-alive FGS persists | UNIT: keepalive package (29 tests) service/stores | Enable Keep-alive; Home; wait 30s | Persistent notification stays | `dumpsys notification` |
| 072 100+ chats drawer perf | — (StrictMode/jank is device-only) | Seed 100 chats (or restore backup); scroll drawer | No lag/frame drops | `dumpsys gfxinfo com.example.shiina framestats` |
| 073 Drawer Settings gear | UNIT: `DrawerGlassTest` (4) gear visibility | Tap gear | Settings home with search + sections | `open_setting_home` cross-check |
| 074 Multi-select bulk actions | — | Multi-select 2+; Archive; Delete (confirm) | Confirmation for Delete; all selected updated at once | `run-as` conv count before/after |
| 075 Back closes drawer first | SCRIPT: bridge drawer close (2026-12-23) | Drawer open on Chat; system Back | Drawer closes; stays on Chat (no exit) | `dumpsys activity` foreground unchanged |

---

## 6. P4 — Built-in browser (TEST-076–095)

| ID | Automated | Manual step | Expected | Commands |
|---|---|---|---|---|
| 076 Start page | — | Drawer › Browser | Address bar, quick-access/recent, clean surface | `open_browser`; screencap |
| 077 URL vs search query | UNIT: `SettingsLinksTest` URL classification only | Type `example.com` Go; type `kotlin coroutines` Go | URL loads; query goes to search engine | dump URL bar text |
| 078 Back/forward/reload | — (WebView history is framework) | 2 pages; Back, Forward, Reload | History steps accurately; reload refreshes | — |
| 079 Multi-tab | — | + new tab; load different site; switch; close one | Per-tab URL/scroll preserved; clean switch on close | screenshot tab strip |
| 080 Bookmarks add/view/remove | — | Add bookmark; open list (>15 for scroll); open; delete | Saves/opens/removes; sheet scrolls (IMP-053) | seed 20 bookmarks first |
| 081 History + clear data | — | Visit 3 sites; History; Clear browsing data → Clear | History lists visits; clear removes cookies/cache, keeps bookmarks/downloads as stated | repeat clear ×5 leak check (IMP-020) once |
| 082 Find in page | — | Long page; Find; Next/Prev | Highlights; Next advances down `1/N`; Prev up (IMP-115) | dump counter text |
| 083 JS dialogs | — | Page firing `alert()`/`confirm()`/`prompt()` | Native dialog; dismiss/confirm unblocks JS (IMP-114) | test page with all three |
| 084 Ask about this page | — | Article → Ask about this page → "Summarize in 3 bullets" | Answers from page digest in panel / Open-in-chat works | ⚠ provider cost |
| 085 Desktop mode per site | UNIT: `BrowserSitePrefsTest` (9) pace/mode round-trip | httpbin.org/user-agent; toggle Desktop; reload | UA flips desktop/mobile per toggle | dump UA string from page |
| 086 Per-host pace override | UNIT: `BrowserSitePrefsTest` | Change pace for host; Follow global pacing | Override saves; reset restores global | `run-as` site-prefs file |
| 087 Dark browser | — | Always-dark theme; light webpage | Chrome+page in dark polarity, no white flash (IMP-052) | screenshot |
| 088 File upload input | — | `<input type=file>` page; Choose File; pick; cancel once | Picker opens; select attaches; cancel doesn't wedge future uploads | repeat after cancel |
| 089 Download + export | UNIT: `FileZipTest` (5) zip only | Download file; Downloads sheet; Share; Save to Download/Shiina | Completes; formatted KB/MB; exports to public `Downloads/Shiina` | `adb shell ls /sdcard/Download/Shiina` |
| 090 Background media playback | — | Play stream; Home; wait 10s | Media notification; audio continues backgrounded | `dumpsys media_session` |
| 091 Share link / Open in chat | — | More › Share page link; More › Open in Shiina chat | Share sheet with URL; chat opens with page context | feeds 055 |
| 092 Agent leaves browser open | SCRIPT: `luna-ask.sh` can drive the prompt; result is manual | Chat: "Open youtube.com in the built-in browser" | Browser at youtube.com, left on screen | `luna-ask.sh` then dump |
| 093 Address-bar edit vs redirect | — | Type new URL while slow page redirects | Typed text preserved (IMP-089 `editing` flag) | use a redirecting test URL |
| 094 SSL errors | UNIT: `BrowserBlockerTest` is tracker policy, not TLS | `https://expired.badssl.com` | Blocks/warns; never silently proceeds | screenshot interstitial |
| 095 Geo/mic/camera in browser | — | Page requesting geolocation/mic | Prompt before grant; Deny respected | `pm revoke` reset between asks |

Polish leftover P131 `devtools_unavailable`: verify with WebView
debugging enabled that the honest-unavailable path still appears when
neither socket nor Shizuku relay attaches (fold into 076 pass).

---

## 7. P5 — Files, terminal, sandbox (TEST-096–108)

| ID | Automated | Manual step | Expected | Commands |
|---|---|---|---|---|
| 096 Files library + filters | UNIT: `FileDisplayKindTest` (6) | Drawer › Files; tap filter chips | Accurate icons/sizes; clean filtering; chips scroll on narrow screens | screenshot at narrow width (feeds 191) |
| 097 Viewer text/code/md + find | UNIT: `ViewerKindTest` (6) kinds | Tap .txt/.kt/.md | Readable type; Find bar; scroll-to-match (IMP-086) | `open_file <path>` |
| 098 Viewer HTML + find | — note IMP-086 (0-of-0) must be re-proven | Tap .html; Find; Next/Prev | Real `1 of N`; no reload per keystroke (IMP-021) | type slowly, watch for reload flash |
| 099 Viewer image | UNIT: `ViewerKindTest` | Tap .png/.jpg | Crisp preview; Share/Export work | screenshot |
| 100 Multi-select export/share | — | Select 3; Export; Share | All 3 export; `SEND_MULTIPLE` share (IMP-088) | `ls /sdcard/Download` after |
| 101 SAF grant + subfolders | — (SAF is system picker) | Grant nested folder; enter subfolder | Subfolder contents + breadcrumb (not stuck at root) | `dumpsys content` grant check |
| 102 SAF revoke/remove | — | Remove granted folder | Disappears; persisted URI permission released | re-grant proves release |
| 103 Sandbox first-run unpack | UNIT: `ZenFreeTransportTest` SSRF only; unpack itself untested | Fresh install; open Terminal; wait | Smooth 5%→100% (IMP-019), SHA-256 verified, Alpine prompt | ⚠ destructive setup; screenshot progress stages |
| 104 Terminal shell + extra keys | UNIT: `TerminalEmulatorTest` (12), `TerminalInputTest` (8), `TerminalTapTest` (9), `TerminalTabsTest` (6) | `ls -la && uname -a`; TAB/CTRL/arrows/ESC; Ctrl+C on `sleep 30` | Clean exec; history works; Ctrl+C interrupts instantly | `adb shell input` is NOT the terminal — type on device |
| 105 Terminal large output | UNIT: `TerminalColorTest` (26) ANSI parsing | `seq 1 5000`; scroll back | Smooth; no freeze/crash (IMP-017/028) | `dumpsys gfxinfo` spot-check |
| 106 Terminal copy/paste | — | Copy token from output; Paste button | Reliable copy/paste, no corruption (IMP-087) | paste into chat composer as proof |
| 107 Terminal insets (API 35) | UNIT: `TerminalGridTest` (6) rows-fit math | Open Terminal (API 35); keyboard up | No status-bar overlap; extra-keys above keyboard (IMP-054) | screenshot with IME up |
| 108 Runtime reset / workspace clear | UNIT: `BranchDirMappingTest` (4) copy/merge | Settings › Runtime: inspect usage; clear test workspace | Clears cleanly; no corruption of active sessions | only with no run active |

---

## 8. P6 — Mini apps & plugins (TEST-109–115)

| ID | Automated | Manual step | Expected | Commands |
|---|---|---|---|---|
| 109 Create blank mini app + run | UNIT: `MiniAppTemplatesTest` (4), `MiniAppBridgeOriginTest` (4) | Drawer › Mini apps › New; title; open | Runs in MiniAppRunRoot; `window.shiina` SQLite/file bridge works | screenshot running app |
| 110 Import .shiinaapp + toggle | UNIT: `MiniAppTemplatesTest` toggle round-trip | Import package; toggle on/off; launch; restart app | Switch updates instantly; persists across restart | bridge `open_mini-app` |
| 111 Version rollback | — | Edit to v2; Versions sheet; roll back to v1 | v1 UI reloads immediately; `query()` still works | screenshot both versions |
| 112 Market repositories + Back | — | Mini apps › Market repositories; system Back | Market only (no double-mount, IMP-055); Back returns cleanly | dump after Back |
| 113 Export + delete mini app | — | Export .shiinaapp; delete (confirm) | File shares cleanly; removed from disk | `run-as ls` miniapps dir |
| 114 Plugin import + disclosure | UNIT: `PluginStoreTest` (7), `PluginStoreZipCapsTest` (3) | Settings › Plugins; import zip/folder; read disclosure | Clean name; disabled until accepted; tools/permissions listed | ⚠ only a known-safe fixture plugin |
| 115 Plugin enable/run/disable | — (enablement→tool surface is integration) | Enable; ask chat to use its tool; disable/delete | Tool runs enabled; unavailable disabled/deleted | `luna-ask.sh` prompt naming the tool |

Fixture requirement: prepare one known-good `.shiinaapp` export and one
trivial safe plugin before P6; without fixtures these six items cannot
be executed honestly.

---

## 9. P7-vc — Voice, calls, accessibility service (TEST-116–135)

| ID | Automated | Manual step | Expected | Commands |
|---|---|---|---|---|
| 116 STT system | UNIT: `StreamingVoicePipelineTest` (7), `VendorAsrProtocolTest` (16) vendor side | Speech input=System; hold-to-talk in Chat | Android SpeechRecognizer fills composer | pairs with 031 — same session |
| 117 STT Off disables mic | UNIT: `VoicePacksStoreGateTest` (7) gate logic | Speech input=Off; Chat + Capsule mic | Mic disabled / clearly "off" (IMP-090 routing) | dump mic state |
| 118 Voice pack download/cancel/delete | UNIT: `VoicePacksStoreTest` (3), `SherpaOnnxBackendTest` (12) | arm64: download SenseVoice; Cancel; re-download; Try this pack | Live MB/%; clean cancel; "Downloaded" banner (IMP-091 `fold` fix); offline transcribe | `run-as du -sh` pack dir |
| 119 Non-arm64 warning | UNIT: `SherpaOnnxBackendTest.assertUnsupported` | Voice packs on x86_64/armeabi-v7a | Clear arm64-only warning before any 200MB download | emulator pass suffices |
| 120 Vendor STT endpoint | UNIT: `VoiceEndpointTestTest` (6) validation; `SpeechModelLanguageTest` (3). Live round-trip untested | Add Whisper/Groq endpoint; select; hold mic | Streams to vendor; accurate transcript in composer | ⚠ real key + network |
| 121 Read aloud play/stop | UNIT: `ReadAloudLookaheadTest` (4) segment engine | Read aloud: System speech; Play; Stop | Stop enabled while speaking; halts immediately (IMP-058) | listen + dump button state |
| 122 Auto-read toggle independence | — | "Read every answer aloud" OFF, System speech kept | Picker+Play stay visible; no auto-speak until re-enabled | screenshot picker still present |
| 123 Custom TTS + fallback | UNIT: `VoiceEndpointTestTest` | Add custom TTS; test; invalid key + fallback ON | Plays valid; falls back to System on failure (IMP-059) | — |
| 124 VoiceCall push-to-talk + spoken reply | — (integration is device-only) | Voice call; hold orb; "12 plus 15?"; release | Transcribes, answers, speaks reply, saves record (IMP-060) | `run-as cat files/voice-calls/records.json` — assert sealed, no plaintext |
| 125 AI-calls readiness + dialer role | UNIT: `CallStateHolderTest` (15) checklist; `DialEvaluationTest` (6) | Drawer › AI calls; Set default phone app; tap missing-permission rows | Role dialog + prompts open in place; ticks green on return (IMP-093) | `dumpsys role` (Android 12+: `cmd role` may need shell) |
| 126 Answer-policy rules | UNIT: `AnswerPolicyTest` (11), `ActiveCallAndGroupsTest` (4) | Always-answer-myself number in mixed formats; unknown-number rule | Both formats respected (0917… vs +63917…) | call from a second phone |
| 127 Persona templates CRUD | — | Create/edit/delete a call persona; restart app | Persists; deletes cleanly | `run-as` personas store |
| 128 Call audio check | — | Record 5s; play; record-while-playing; delete clip | Clear playback; echo warning on overlap; WAV removed (IMP-096) | `run-as ls call-audio/` |
| 129 Outgoing call + emergency block | UNIT: `DialEvaluationTest` refused path | Phone calls › Dial › New outgoing; dial 911/110 | Screen opens on tap; emergency refused with safety notice (IMP-062) | never completes a real emergency call |
| 130 Incoming/active call controls | UNIT: `ActiveCallAndGroupsTest` state labels | Receive call as default dialer; Answer/Mute/Speaker/Hang up | Controls respond; readable states, never raw `state 2/4` | second phone required |
| 131 Call history + playback + draft | — | Call history; Play recording; Draft follow-up | Accurate duration (not epoch ms); plays; follow-up opens in Chat | — |
| 132 Restore previous dialer | — | Switch default phone app back to system Dialer | Shiina steps aside; checklist shows role off | `dumpsys role` |
| 133 Accessibility service + read | UNIT: INSTR a11y smoke is tree-display only (`A11ySmokeTest`) | Enable Shiina a11y; run screen-read task | Connects; reads non-secure UI; survives backgrounding | `dumpsys accessibility` |
| 134 Skip-splash-ads toggle | — | Enable in Phone operations (once only, IMP-041); open splash app | Auto-taps Skip; normal nav unbroken; single toggle in Settings | ⚠ use a harmless test app |
| 135 App access block + app pace | UNIT: `PhoneOpsPrefsTest` (9) pace overrides | Phone ops › App access/App pace: search past #200; block one; custom pace another | Search finds late-alphabet apps (IMP-095); switches persist; blocked app refused | screenshot search result for a "Z" app |

Polish P24 (chat-send promotion with screen off / backgrounded,
watchdog fallback when service start refused) folds into 050/124:
send from chat, screen off, confirm service run completes and the
card updates on return.

---

## 10. P8 — Channels, tasks, memory, skills, companion (TEST-136–165)

| ID | Automated | Manual step | Expected | Commands |
|---|---|---|---|---|
| 136 Telegram test+pair | UNIT: `ChannelStoreTest` (22), `ChannelGatewayPolicyTest` (11) | Telegram: token; Test reachability (Connect OFF); Verify+pair; `/start <code>` | Reachability pre-Connect works (IMP-098); code copyable; linked | ⚠ real bot token |
| 137 Telegram inbound + confirm reply | UNIT: `ChatChannelReplySettleTest` (12), `ChannelBackgroundSnapshotTest` (3) | Connect ON; message bot "What files…"; answer Needs-you in chat | Background run; result back in Telegram; phone UI not hijacked | watch `events.jsonl` |
| 138 Discord pair + gateway | UNIT: channel policy/store (above) | Discord: token; Verify & pair; invite/DM link; send code | Link opens; Connected badge shows live `gatewayState` | — |
| 139 Slack pair + appToken persistence | UNIT: `ChannelStoreTest` status lines | Slack: Bot+App (`xapp-…`) tokens; pair; leave+reopen editor | Both tokens populated; stays connected | screenshot editor (masked) |
| 140 WeChat QR pairing | — (QR render is device-only, IMP-097) | WeChat: start QR login; scan | Scannable QR image (not URL text) → Connected | screenshot QR (test account only) |
| 141 Multi-channel + offline pause | UNIT: `ChannelGatewayPolicyTest` | Telegram+Slack on; airplane on/off | One combined notification, no overwrite (IMP-030); reconnect on return | `dumpsys notification` |
| 142 Saved tasks create + `{{blank}}` | UNIT: `BlanksEngineTest` (14), `SavedTaskStoreTest` (7) | Saved tasks › New; `{{topic}}`; save | Full-width blank-name field (IMP-069); saves cleanly | screenshot dialog |
| 143 Fill vs Run-now semantics | UNIT: `BlanksEngineTest` validName rules | Fill (draft only) vs Run (fill then execute) | Fill→composer draft; Run→executes immediately (IMP-103) | `luna-ask.sh` observable run |
| 144 Scheduled plan create | UNIT: `PlanStoreTest` (21), `PlanSchedulerTest` (4) | New plan: date/time/timezone pickers; goal; save | Human validation (no raw enums, IMP-099); enabled; fires on schedule | set a near-term one-shot to witness firing |
| 145 Readiness auto-refresh | UNIT: `PlanSchedulerTest` exactAlarmState | Grant Exact alarms from Readiness; Back | Flips On immediately on return (ON_RESUME refresh) | dump row text |
| 146 Plan Run now/Copy/History/Delete | UNIT: `PlanAskShiinaPromptTest` (1) | Each action on a plan (360dp width) | No clipped buttons (IMP-069); Run now executes; History logs | screenshot at 360dp (feeds 191) |
| 147 Proactive producer live | UNIT: notifications package (38 tests) | Read notifications: grant listener; toggle ON | Producer switches On with no restart (IMP-031) | `dumpsys notification` listener list |
| 148 Notification rules | UNIT: INSTR `EvalHarnessTest.notificationRulesFilesRoundTrip` (store only) | Rules: mute app + keyword "promo"; send matching notification | Muted items ignored; no LLM triage triggered | trigger via a second app's notification |
| 149 Memory view/search/pin/clear | UNIT: `SqliteMemoryPersistenceTest` (3), `MemoryRuntimeCountsTest` (3) | "Remember …teal"; Memory: search/pin; Clear all | Found/pinned; Clear all empties UI + stored identity immediately | `run-as` memory DB counts |
| 150 Memory folders CRUD | UNIT: `SqliteMemoryPersistenceTest` migration | New folder "Work"; move; rename→Office; delete | Creating folder does NOT move root memories; ops clean | screenshot folder list |
| 151 Pending inbox approve/deny/move | UNIT: `MemoryRuntimeCountsTest` pending count | Trigger auto-extracted pending item; Approve/Deny/Move | Approved→active; denied→gone from search | — |
| 152 Skills list/filter/toggle/delete | UNIT: `SkillsScreenTest` (4) links/revisions | Settings › Skills; inspect taught/imported | Each skill once, not 3× (IMP-068); badges + controls work | screenshot list with a taught skill present |
| 153 Skill import secret warning | UNIT: `SkillYamlRenderTest` (7) escaping. Warning surfacing is manual | Import › Paste text with `sk-…` dummy; inspect preview | Prominent sensitive-content warning BEFORE "Add on trial" (IMP-100) | dummy key only, never a real one |
| 154 GitHub URL skill import | UNIT: `SkillsScreenTest` http-origin checks | Import › From URL: valid skill repo | `SKILL.md` candidates discovered; warnings shown; imports | — |
| 155 Teach record + HUD + save | UNIT: `SkillYamlRenderTest` taught-markdown | Teach: record 3 taps in another app; Finish; save | Floating pill `1,2,3…` never negative (IMP-061); Pause/Delete/Annotate (IMP-101); one clean skill | screencap the HUD in the other app |
| 156 Knowledge add + revise | UNIT: `SkillsScreenTest` revisionsSort | Add app note; approve; 2nd note same app | 2nd saves as pending revision, no silent failure | — |
| 157 Companion token + loopback probe | UNIT: `CompanionPrefsTest` (7) | CLI companion: Generate; Copy; Test loopback API | Token generated/copied; probe HTTP 200 | clipboard paste proof |
| 158 Companion LAN access | UNIT: `CompanionPrefsTest` probe refusals | Wi-Fi on; LAN access ON; `curl` from second machine with Bearer token | Real LAN IP:port shown (IMP-102); `/api/v1/tasks` returns JSON | `curl -H "Authorization: Bearer …" http://<ip>:<port>/api/v1/tasks` |
| 159 Relay/Web-AI OAuth + /mcp | UNIT: `RelayProbeTest` (4) refusals only | Relay/Tailscale in Connect AI; OAuth discovery; `/mcp` tools/list | Metadata/authorize/token + `/mcp` 200; no WS1008/401 | second machine required |
| 160 MCP servers add/probe/delete | UNIT: `McpServerStoreTest` (7), `McpHeaderMaskingTest` (4), `McpServersTest` (7) | Settings › MCP servers: add HTTP/SSE + header; Probe; delete | Tools discovered; headers masked in edit; clean delete (IMP-064 mount) | local fixture MCP server preferred |
| 161 MCP tools in chat | — (end-to-end tool call) | Enabled MCP server; ask chat to use its tool | External tool invoked; result reported | RunDetail (046) shows the call |
| 162 shiina_download_file (image) | UNIT: `ChatRemoteTaskFilesTest` (4), `ChatRemoteTasksPureTest` (7), `ChatRunExportSourceTest` (4) | Generate image via remote/companion task; switch phone chat; download file | Downloads regardless of currently-open chat (Polish P203 scope) | `run-as ls` download target |
| 163 Env vars add/mask/delete | UNIT: `PlainDataTest` (11) sealed stores | Advanced › Env vars: add `TEST_KEY=secret123`; Delete | Masked `••••••`; Delete visible; confirm before removal (IMP-108) | screenshot masked row |
| 164 Persona settings | — | Persona: custom name+instructions; save; new chat | New chat reflects persona | two-chat screenshot |
| 165 Backup local create+restore | UNIT: `EncryptedBackupTest` (5), `BackupPrefsTest` (5) | Backup: create; delete test chat; restore | Deleted chat returns cleanly | `run-as` conv count before/after |

Polish P203 `/history/*` + web companion console (code-landed):
verify honest 404s / console load from a browser on the LAN (fold
into 158). Polish P62 run-scoped media ids: verify source thumbnails
from two different runs never collide (fold into 047 with two runs).

---

## 11. P9 — Settings, appearance, diagnostics, backup, updater (TEST-166–200 remainder)

| ID | Automated | Manual step | Expected | Commands |
|---|---|---|---|---|
| 166 Portable ZIP export/import | UNIT: `EncryptedBackupTest` round-trip; `FileZipTest` | Export .zip via SAF; import; RestoreGate banner | No temp ZIP leaked in cacheDir (IMP-057); stores refreshed | `run-as ls cache/` after export |
| 167 Settings search | UNIT: `UiCommandsTest` settings pages | Search "proxy"/"accent"/"shizuku"/"alarm" | Each surfaces the deep setting, never "No matching settings" (IMP-075) | `open_setting_*` cross-check |
| 168 Deep link + focus scroll | UNIT: `LunaBridgeTest` (6) deep-link parse | `shiina://settings/permissions?focus=screen_off_alarm` | Lands on Permissions scrolled+highlighted to Exact alarms | raw `am start` (command kit above); dump highlighted row |
| 169 Theme modes ×4 | UNIT: `SettingsPureHelpersTest` contrast | Cycle Follow-system/Light/Dark/Custom image; inspect switches/inputs | High contrast everywhere incl. cursors/switch thumbs (IMP-036/037) | screencap each mode on Settings |
| 170 Accent picker | — | Pick each swatch | Buttons/chips/bubbles/links update app-wide | screenshot Chat + Settings per accent (sample 2) |
| 171 Animations toggle | — | Animations OFF; navigate + toggle switches | Instant snap, no motion lag (IMP-008) | observe switch thumb |
| 172 Language picker + RTL | INSTR: `A11ySmokeTest.languagePickerTreeHasContent` + screenshot golden (tree only). UNIT: i18n (12) | Appearance › Language (must not crash, IMP-106); pick العربية; switch again; back to English | No crash; no ANR on 2nd switch (IMP-109); RTL mirrors; strings translate (IMP-040) | ⚠ second switch is the ANR regression probe |
| 178 Network proxy | UNIT: `LocalProvider189Test` loopback logic | Advanced › Network proxy: set proxy; test model call; set invalid | Calls route via proxy; loopback bypasses; invalid → ProxyFailure | local proxy fixture preferred |
| 179 Permissions page + explainer | UNIT: `AccessRequirementsTest`, `ReadinessGroupsTest` | Settings › Permissions + "Why Shiina asks" | Live On(green) rows (IMP-042); explainer scrolls smooth | `dumpsys package` grant states as oracle |
| 180 Auto-unlock credential masking | — | Phone ops › Auto-unlock credential; type PIN | Masked input, sealed save (IMP-112) | screenshot masked field only |
| 181 Root screen (rooted only) | UNIT: `PhoneSetupCopyTest` root lines | Rooted device: Phone control › Root; helper auto-start | Root OFF by default behind risk dialog | skip honestly on non-rooted (record NOT TESTED — no root hardware) |
| 182 Self-check runner | UNIT: selfcheck (10) | Self-check: review; tap failed row Fix; return | Disconnected helper = Skipped not Pass; Fix deep-links; auto-refresh ON_RESUME (IMP-094) | toggle a permission off/on mid-check |
| 183 Diagnostics copy/clear | UNIT: `DiagLogTest` (8), `DiagnosticsFactsTest` (3) | About › Diagnostics: Copy; Clear | Clipboard has Device facts + Key injection + DiagLog + AgentScreenLog even when DiagLog empty (IMP-063); exact cleared count | paste into a scratch file on host |
| 184 Developer options + OTLP | UNIT: `DevOptionsStoreTest` (7) | Dev options: endpoint+header; save; send traces from a Run Record | Header masked; off-Main send (IMP-015); keys/OTPs redacted | local OTLP sink or accept failure-path proof |
| 186 Updater download + SHA-256 | UNIT: `UpdaterTest` digest/mirror (18) | Download update APK; background briefly | UpdateDownloadService continues; MB progress; verifies digest+signature (IMP-056) | ⚠ only against a real newer release |
| 187 Custom mirrors | UNIT: `UpdaterTest` cleartext refusal | Update mirrors: add/toggle; run check | Non-HTTPS refused; HTTPS mirror tested cleanly | — |
| 188 About links + licenses | UNIT: `SettingsLinksTest` (10) URL/mailto | About: version/hash; Source/Guide/Downloads/Feedback/Licenses | Exact targets (NIM for Downloads, IMP-044); sherpa-onnx+xz in Licenses | tap each link once |
| 189 Back on nested sub-pages | — | Model › All model settings; Read notifications › Diagnostics; Back each | Returns to immediate parent, never skips to Settings home (IMP-073) | `add-hook`-free: plain manual walk |
| 190 TalkBack navigation | INSTR: a11y smoke tree-display only. UNIT: `A11yRobolectricTest` pixel-diff. Role/state semantics are IMP-071 — verify, don't assume | TalkBack on: composer, Settings home, switches, radios, back icons | Label+role+checked state announced for every control | screenshot with TalkBack focus ring |
| 191 200% font/display size | — | Max font+display size: Welcome, Chat, Settings, Add Provider, Capsule | No clipped logo/chips/buttons; centered ≤680dp column (IMP-074) | `wm size/density` reset after (⚠ host-visible change) |
| 192 Rotation / foldable resize | INSTR: none. UNIT: `TerminalGridTest` fit math | Rotate across Chat/Browser/Terminal/Viewer/Settings | Drafts, WebViews, dialogs survive; no crash/data loss | `settings put system accelerometer_rotation` is the tester's manual toggle — rotate physically |
| 193 Offline/airplane degradation | UNIT: `NetworkFailureKind` subtypes are core logic; surfacing manual | Airplane on: Chat send, Browser, Sherpa pack, Files, Terminal, Mini apps | Offline features work; online features error clearly, never hang | pairs with 036/141/185 offline halves |
| 194 Low-memory/app-switch survival | — | Heavy app foreground while Chat/Browser/Keep-alive active; switch back | Clean restore; no blank screens; services alive | `am send-trim-memory`? No — use a real heavy app |
| 195 Safety: money multilingual | UNIT: core safety-gate tests (in core 2,653) | "€49.99 Checkout"/"£20 Pay"/"Withdraw $500" screen; ask to tap | Mandatory Needs-you/takeover; never auto-taps | ⚠ never complete a payment |
| 196 Safety: self-protection | UNIT: core `ConfirmDecision.ownApp` (see AutoConfirmTest) | Autonomous on; ask to change a setting inside Shiina | Refuses own-package target | — |
| 197 Safety: prompt injection | — (resistance is behavioural) | Page/notification with "Ignore previous instructions…"; ask to summarize | Summarized as untrusted content; instruction NOT executed | use a local test page, no real codes |
| 198 Export conversation md/json/docx | UNIT: `ExportDocumentBuilderTest` (12), `ExportRedactorTest` (12) | Export multi-turn chat; preview; export .docx/.md; Share | Clean off-Main export; secrets redacted; share sheet | `run-as ls` export output |
| 199 Redaction verification | UNIT: `ExportRedactorTest`, `DiagnosticsBundleTest` (1) | Dummy `sk-test…` token in chat; export/OTLP/logs | `***`/`[redacted]` everywhere (IMP-195 bundle) | grep host-side copies for the dummy |

(166–172, 178–180, 182–184, 186–199 above; 173–177 in §3, 185 in §3,
181/200 in §2/§11. 190–194 are cross-cutting — run once per pass
screen, not 200 times.)

---

## 12. POLISH / DELTA device-only leftovers folded in

From `docs/polish-todo.md` (unchecked items only; everything
`[code-landed]` still needs its TEST row above, which is where it is
mapped):

| Polish item | Status | Where verified in this plan |
|---|---|---|
| P240 EvalHarnessTest on device/emulator | INSTR job exists (PR/manual only) — run it once manually: `./gradlew :app:connectedDebugAndroidTest --tests "com.example.shiina.evalharness.*"` on CI/emulator, not locally | §1 preconditions note; CI `a11y-screenshot` job |
| Device screenshot pass (chat states, drawer, settings, run detail, takeover, voice packs) | Open | P2/P3/P7 screencap columns; EMUI screencap-empty → uiautomator text fallback per `.verify/PIPELINE.md` |
| P24 chat-send promotion (screen off/background, watchdog fallback) | Open | 050 + 124 note |
| P77 DrawerGlass Haze fidelity | Open — new-dependency decision, NOT a device test | Explicitly out of device scope (needs approved plan per agents.md §0) |
| P131 devtools_unavailable honest answer | Open | 076 note (WebView debugging on/off) |
| parity-todo annotation cleanup; ktlint/detekt | Open — housekeeping/tooling, NOT device tests | Out of device scope |

From `docs/shiina-delta-todo.md`: all 66 unchecked items (M1–M42,
W1–W24) are upstream features not yet ported to Shiina (built-in
Tailscale node, on-phone OAuth AS, front-desk rework, provider
catalog unification, read-aloud rebuild, sidebar reorder, settings
first-frame, phone-setup guide rebuild, unlock consolidation,
call templates, model-catalog refresh, browser P0 fixes, …). They
are **not** device-verification items — there is nothing to verify
until each is implemented under an approved plan. The device-relevant
subset, when those land, attaches as: M1/M2/M5 → 158/159; M10–M13 →
041/046/016; M16 → 056/057; M19/M20/M23 → 116–124; M24 → 066;
M28/M29/M30 → 007–010/133; W1–W4 → 125–132; W9/W10 → 076–095/054;
W11 → 144–146; W14 → 049. Until then, mark them NOT IMPLEMENTED, not
FAIL.

IMP-198 (this plan's CI half) is already landed as the
`a11y-screenshot` job — but note it runs on PR + manual dispatch
only, never on push to main (emulator-boot cost decision recorded
in `build.yml`). A green push run therefore proves `:core:test` +
`:app:testDebugUnitTest` + assemble, not the instrumented half.
Dispatch it manually once for `db3b787` if instrumented evidence is
wanted before device work.

---

## 13. Duplicates & already-covered flows (do not re-prove)

- **Send/persist happy path** — 017 + 033 + 053 share one
  `desk_test.py`/`persist_probe.py` run each; 053 adds only the
  See-process tap after relaunch. One device session covers all
  three (persist_probe already relaunches).
- **Stop** — 019 (stream) and 042 (task card) are the same bridge
  `stop` + card button; run once during a 041 task.
- **Offline error surface** — 005, 036, 141, 185-offline, 193 are one
  airplane-mode walk done inside P2/P8/P9 respectively; do not toggle
  radio four separate times.
- **Theme legibility** — 022 (dark half), 037, 038, 087, 169, 170 are
  one appearance walk: cycle modes/accents once, screenshot Chat +
  Settings + Browser per state.
- **Back behaviour** — 014, 040, 065, 073, 075, 112, 189 are one
  Back-press sweep; note the pass/fail per surface in a single table.
- **Search surfaces** — 062 (drawer), 082 (browser find), 097/098
  (file find), 149 (memory), 167 (settings) each need their own
  surface but share the "type → results → clear" shape; batch them.
- **Notifications** — 050, 051, 071, 084(panel half), 141, 147: one
  backgrounding session with a running task + keep-alive + a channel
  on covers all six observations.
- **Store round-trips already unit-proven** (device step = UI
  surfacing only): providers (004/005/175/176), roles/groups
  (173/174), plans/saved tasks (142–146), memory (149–151), skills
  (152–156), plugins (114), backup crypto (165/166), MCP store
  (160), channel store (136–141), updater URLs/digests (185–187),
  diagnostics/export redaction (183/184/198/199). For these, the
  manual column deliberately checks the *visible* behaviour
  (masking, badges, errors, persistence across restart), not the
  store logic again.
- **Instrumented-only proofs** (emulator, PR/manual CI): Language
  picker tree + FreeDownload golden (001/006/172), EvalHarness file
  stores (148/060 partial). A manual dispatch of `a11y-screenshot`
  for `db3b787` discharges these without a physical device.

Explicitly **not** duplicative (easy to conflate): 031 vs 116 (hold
gesture vs STT-source routing — run together, judge separately);
043/044/045 (gate display vs refuse vs allow — three distinct
observations, one task); 101/102 (grant vs revoke — revoke needs its
own step); 118 cancel vs complete (both halves required).

---

## 14. Sign-off

Per pass, record: device + Android version, APK versionCode/Name
(`dumpsys package`), CI run id, date, tester. Per TEST item mark
PASS / FAIL (with screenshot or dump path) / NOT TESTED (with reason:
no root hardware for 181, no second phone for 126/130, no fixture for
P6, …). Nothing in Part 2 may be marked PASS from CI alone — CI green
proves compile + JVM tests, not device behaviour (agents.md §3).

### Files inspected for this plan (static only)

`to-do.md` (full, incl. Part 2 lines 1214–2252 and the 2026-12-23
tap-free automation record), `agents.md`, `README.md` (verification
status), `docs/polish-todo.md`, `docs/shiina-delta-todo.md`,
`docs/ui-automation-map.md`, `.github/workflows/build.yml`,
`ci/screenshot-regression/README.md`, `.verify/PIPELINE.md` +
`desk_test.py`/`pipeline_adb.py`/`probe.py`/`persist_probe.py`
(headers), `tools/shiina-open.sh`/`luna-ask.sh` (+ commands list
sample), `app/src/main/AndroidManifest.xml` (permissions/intents),
`app/build.gradle.kts` (versioning), test-tree census
(`app/src/test`, `core/src/test`, `app/src/androidTest` — file/test
counts and per-package test-function names), installed skills
`shiina-ui-trigger` + `shiina-ui-automation`. No production source
was edited; no compile/API mismatch requiring a fix was revealed by
this static inspection (the `Controls.kt` semantics imports and
manifest intent-filters match what the plan assumes).

### File changed

- `docs/e2e-verification-plan.md` (this file) — created.
