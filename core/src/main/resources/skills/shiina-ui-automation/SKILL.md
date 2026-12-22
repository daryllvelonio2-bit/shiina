---
name: shiina-ui-automation
display: Shiina tap-free UI automation and testing
description: Drive Shiina on Android over ADB without manual taps: navigate every screen, switch or create chat sessions, send messages into open/new/background sessions, verify replies from state files, operate the chat composer and drawer, and test cross-workspace branch-gate flows. Use for Shiina UI testing, device automation, session routing, or branch review/merge/discard verification.
aliases: ["shiina automation", "tap-free Shiina", "drive Shiina", "Shiina E2E", "session send", "branch gate test"]
terms: ["shiina-open.sh", "luna-ask.sh", "open_chat", "shiina://prompt", "uiautomator", "adb input tap", "Send button", "New chat", "drawer", "composer", "PendingBranch", "workspace gate"]
---

# Shiina tap-free UI automation

Use this skill to operate the installed Shiina Android app from an external
agent or script. Navigation should normally be tap-free through commands.
Use coordinates only for composer/card actions that have no command form;
always derive them from a fresh `uiautomator dump` when layout may differ.

The detailed source audit lives at `docs/ui-automation-map.md` in the Shiina
repository. This skill is the operational summary agents should follow first.

## 1. Ground rules

1. Prefer command navigation over taps.
2. Prefer `tools/luna-ask.sh` for sending work into the currently open chat.
3. Prefer `open_chat <uuid>` for switching sessions; do not hunt through the drawer.
4. Never assume a command worked. Verify by screenshot, UI dump, or state file.
5. Never use Android accessibility gestures to operate Shiina itself; the app
   intentionally blocks phone tools from touching its own package. External
   ADB input is the supported path.
6. Do not send a chat prompt while the drawer is open: taps intended for the
   composer may hit drawer rows or the update banner.
7. Close unexpected dialogs/drawers before typing.
8. Treat `run-as` state inspection as debug-build-only. Release builds may not
   permit it; fall back to screenshots and UI dumps.
9. One bridge command per intent. Do not wrap a navigation command in prose.
10. A navigation command produces no chat reply and may produce no run record.

## 2. Environment and device coordinates

Reference device used while writing this skill:

```text
adb serial: 192.168.43.1:5555
package:    com.example.shiina
activity:   com.example.shiina/.MainActivity
override:   720x1540, density 272
physical:   1080x2310
```

Coordinates below are in the **720x1540 override space**, not physical pixels.

If another device overrides the display differently, do not reuse numeric
coordinates blindly. Query bounds from a fresh dump:

```bash
adb shell wm size
adb shell wm density
adb shell uiautomator dump /sdcard/win.xml
adb shell cat /sdcard/win.xml
```

## 3. Discovery

From the Shiina repository root:

```bash
tools/shiina-open.sh --list
```

The list is generated from the real route, feature, and settings tables by
`tools/gen-open-commands.py`. Do not guess commands. Refresh after route or
settings changes:

```bash
python3 tools/gen-open-commands.py
python3 tools/gen-open-commands.py --check
```

Command groups:

- `open_<route>` — every screen route whose slug is registered.
- `open_feature_<key>` — feature pages.
- `open_setting_<page>` — all settings destinations.
- `open_file <path>` — file viewer.
- `open_chat <id-or-title>` — switch to an existing conversation.
- Short aliases may exist from real labels; verify with `--list`.

## 4. Navigation without taps

### Open a screen

```bash
tools/shiina-open.sh open_settings
tools/shiina-open.sh open_feature_token-usage
tools/shiina-open.sh open_setting_permissions
tools/shiina-open.sh open_files
tools/shiina-open.sh open_terminal
```

Equivalent raw deep link:

```bash
adb shell am start -a android.intent.action.VIEW \
  -d 'shiina://prompt?text=open_settings&send=false' \
  -n com.example.shiina/.MainActivity
```

### Open a file

Paths not starting with `/` resolve under the app workspace:

```bash
tools/shiina-open.sh open_file files/runs/shiina-123/events.jsonl
```

### Settings deep links

```bash
adb shell am start -a android.intent.action.VIEW \
  -d 'shiina://settings/phoneops?focus=shizuku' \
  -n com.example.shiina/.MainActivity
```

Known limitation: focus keys currently travel to the page but may not scroll
or highlight the target row.

### Verify navigation

There is no acknowledgement reply. Always verify:

```bash
adb exec-out screencap -p > /tmp/shiina-screen.png
adb shell uiautomator dump /sdcard/win.xml
adb shell cat /sdcard/win.xml
```

A durable sign of success is the expected visible title/content-desc in the
dump, or the expected screenshot.

## 5. Sessions: identify, switch, create

### Identify a session by UUID

Conversation UUIDs are the reliable selector because titles repeat:

```bash
adb exec-out run-as com.example.shiina cat \
  files/conversations/shiina-chat.json > /tmp/shiina-chat.json

python3 - <<'PY'
import json
p = "/tmp/shiina-chat.json"
d = json.load(open(p))
for c in d.get("conversations", []):
    print(c.get("id"), "|", c.get("title"), "| turns:", len(c.get("turns", [])))
PY
```

Debug builds only: `run-as` may fail on release builds.

### Switch to an existing session

Prefer the exact UUID:

```bash
tools/shiina-open.sh open_chat 822fe916-b6f5-4f30-8092-f2700f84ee9a
```

Aliases `switch_chat`, `open_conversation`, and `switch_conversation` use the
same target resolution. Resolution order is approximately exact ID, exact
title, slug, then title substring with newest match winning.

Quote titles containing spaces:

```bash
tools/shiina-open.sh open_chat "Open Calculator"
```

Bare `open_chat` only moves to the chat screen; it does not create a new
session and does not prove the requested session opened.

Verification is mandatory after switching:

```bash
adb shell uiautomator dump /sdcard/win.xml >/dev/null
adb shell cat /sdcard/win.xml | grep -o 'text="[^"]*"' | head -30
adb exec-out screencap -p > /tmp/shiina-after-switch.png
```

Pitfall: an unknown `open_chat` target silently does nothing. It does not
create a turn or a session. Retry with the exact UUID.

### Create and use a new foreground session manually

There is no generally reliable `new_chat` bridge command in the current map.
Use the header New chat control only after identifying it from a fresh dump.

Reference-device behavior:

- Drawer/header New chat icon is at top around `(132,126)` in the 720x1540
  screenshot when the header layout matches the reference build.
- A header dump may expose it as content-desc `New chat`.
- If coordinates differ, calculate the center from dump bounds.

Safer sequence when a script specifically needs a fresh session:

1. Dump the current window.
2. Find the node with content-desc `New chat` or the visible pencil/new-chat
   icon in the top header cluster.
3. Tap its bounds center once.
4. Dump/screenshot and confirm the empty chat/composer state.
5. Send the prompt with `tools/luna-ask.sh` or the composer procedure below.
6. Read back the resulting conversation from `shiina-chat.json` to capture its
   UUID and turns.

Do not repeatedly tap New chat. A second tap can create another empty session
or interact with another header surface.

### Send into a background/non-open session

`luna-ask.sh` sends into the currently open conversation. To target another
session reliably:

1. Resolve its exact UUID from `shiina-chat.json`.
2. `tools/shiina-open.sh open_chat <uuid>`.
3. Verify the switch by screenshot/dump or by the next persisted turn.
4. Run `tools/luna-ask.sh "<prompt>" 300`.
5. Verify the new turn landed in that same conversation ID, not merely that
   some conversation changed.

Do not assume a bridge prompt automatically routes to a named session unless
the application explicitly does so in the installed build. Check the built
behavior on the device and the resulting state file.

## 6. Sending chat messages

### Preferred: send and poll for completion

```bash
tools/luna-ask.sh "Your exact prompt" 300
```

Exit behavior documented by the helper:

- `0`: reply or run succeeded.
- `1`: run/turn ended unsuccessfully.
- `2`: timeout or bridge error.

The helper polls conversation turns and run records. It is the preferred
method for normal work.

Important: prompts containing spaces must go through the helper or a fully
percent-encoded deep link. Raw `adb shell --es prompt "two words"` can be
split by the device shell and truncated.

### Direct bridge send

```bash
encoded=$(printf '%s' "$PROMPT" | python3 -c \
  'import sys, urllib.parse; print(urllib.parse.quote(sys.stdin.read(), safe=""))')

adb shell am start -a android.intent.action.VIEW \
  -d "shiina://prompt?text=$encoded" \
  -n com.example.shiina/.MainActivity
```

This enters/sends in the open chat according to bridge semantics. Verify the
persisted turn.

### Fill draft without sending

```bash
tools/shiina-open.sh open_chat
```

That navigates only. For arbitrary text, use a fully encoded
`shiina://prompt?text=...&send=false` deep link. Verify the draft text in a
dump/screenshot before pressing Send.

### Composer coordinates on the reference device

Keyboard-open state, 720x1540:

- Composer field: tap around `(300,895)` when the keyboard is open and the
  send button is visible at right.
- Send button: around `(656,895)`; in the composer row at the far right.
- Enter/newline keyevent `66` usually inserts a newline while editing; do not
  treat it as Send.

Keyboard-closed state:

- Composer begins near `(300,1455)` on the reference device.
- Tapping it opens the keyboard.
- After typing, the composer and Send button move upward.

Because keyboard state moves targets, prefer this sequence:

1. Ensure drawer/dialog is closed.
2. Dump the window and locate the composer by placeholder/class/content-desc.
3. Tap the composer center.
4. Type using `adb shell input text` with `%s` for spaces, or use
   `luna-ask.sh` instead.
5. Dump again; find content-desc `Send` and tap its bounds center.
6. Screenshot/dump to confirm the user bubble and thinking/task state.

For simple text:

```bash
adb shell input text "hello%sfrom%sluna"
```

Avoid shell metacharacters in raw `input text`; use the percent-encoded
bridge for punctuation-heavy prompts.

## 7. Chat-screen control map

Reference layout, 720x1540, keyboard closed unless noted:

| Control | How to find it | Typical location/action |
|---|---|---|
| Drawer/Menu | content-desc `Menu`; top-left hamburger | Opens session drawer |
| New chat | content-desc `New chat`; pencil icon in top-left cluster | Creates/opens a fresh chat surface |
| Wordmark | visible text `Shiina` | Decorative |
| Voice chat | content-desc `Voice chat`; waveform icon top-right | Opens voice surface |
| More | content-desc `More`; `...` top-right | Models, saved tasks, calls, voice settings, export, terminal, settings fallback |
| Composer | `EditText`, placeholder resembles “Type, or hold to talk” | Tap to focus |
| Add attachment | content-desc `Add attachment`; `+` at composer left | Attachment sheet |
| Hold to talk | content-desc `Hold to talk`; waveform at composer right | Gesture state machine only |
| Send | content-desc `Send`; up-arrow button far right | Sends draft |
| Stop | content-desc `Stop` while running | Stops the live run |
| Scroll to bottom | content-desc `Scroll to bottom` | Jumps to latest message |
| Task stop/process | Visible task-card buttons/links | Stop, See process, How it went, takeover/steer actions |
| Message actions | Long-press a message in-app | Copy, quote, edit, retry, branch, save as task, etc. |

Do not rely solely on these approximate coordinates if the dump provides
bounds. Prefer bounds-center taps.

## 8. Drawer: open, navigate, close

Open:

- Tap content-desc `Menu`, or swipe from the left edge into the chat:
  `adb shell input swipe 150 800 650 800 300` worked on the reference device.

Close:

- Swipe right-to-left across the chat surface:
  `adb shell input swipe 650 800 150 800 300`
- Or press Back when the drawer owns back handling.
- Or tap the exposed chat area/scrim after a dump identifies it.

Drawer contents include:

- Search chats field (`testTag drawer-search-field` in source; test tags are
  not reliably visible to `uiautomator`).
- Session rows with title, relative time, pinned/archived sections, and
  running/working state.
- Settings gear (`drawer-settings-button` in source; content-desc `Settings`).
- New chat and New project.
- Project groups.
- Per-row pin/archive/delete/resend actions.

For automation, drawer rows are a last resort. Use `open_chat <uuid>`.

Critical pitfall: while the drawer is open, taps near the bottom/composer can
hit drawer search or rows. Always screenshot after opening/closing the drawer
before typing.

## 9. Verify sends and work completion

### Conversation state

```bash
adb exec-out run-as com.example.shiina cat \
  files/conversations/shiina-chat.json > /tmp/shiina-chat.json
```

Parse for:

- conversation UUID;
- exact `userText`;
- non-empty `outcome`;
- `deskTasks` and any following `desk_report` outcome;
- branch markers with `status == "branch_notice"` and run IDs prefixed
  `branch:`.

A desk turn that dispatched a task may initially have an interim outcome such
as “still running”; completion can arrive later as a report turn or run
record. Wait/poll rather than immediately declaring failure.

### Run records

```bash
adb shell run-as com.example.shiina ls files/runs/
adb exec-out run-as com.example.shiina cat \
  files/runs/<run-id>/events.jsonl
```

Look for terminal `task_ended`, outcome, and answer/reason fields.

### UI verification

Use the screenshot as evidence for what the user sees, but state files are
ground truth for persistence and routing.

## 10. Settings and plain-list screens

Navigation: use `open_setting_<page>`, `open_feature_<key>`, or the settings
deep link. Verify the visible page title.

In-page controls currently have weak automation identifiers:

- `ListRow`: identify by visible title text.
- `ShiinaButton`: identify by button text.
- `ShiinaSwitch`: bounds only; dump cannot reliably report checked state.
- `RadioRow`/`SelectChip`: visible text; selected state may be visual only.
- `SearchField`: placeholder text or `EditText` class.

Before tapping a switch/radio, dump and screenshot. After tapping, dump again
and, when available, verify persisted state outside the UI. Do not infer a
toggle succeeded merely because a tap was issued.

## 11. Files, terminal, and run detail

- Files: navigate with `open_files`; open a known file with `open_file`.
- Terminal: navigate with `open_terminal`; content is a WebView/xterm, so UI
  dumps do not expose reliable per-key controls. Drive the sandbox through
  chat tools or state files instead of terminal keystrokes when possible.
- Run detail: navigate from a task card’s visible process link or by an
  available route/command if registered. Verify by screenshot.
- Mini-apps: navigation is command-based; running app content may be WebView.

## 12. Cross-workspace branch-gate testing

Use this protocol only when explicitly testing branch behavior. It mutates
test workspaces and may need consent interaction.

### Roles

- **Owner session A:** owns the target workspace and its original file.
- **Visitor session B:** a different conversation whose sandbox tool call
  supplies `workspace=<A id or resolved wire>`.

### Setup in owner A

Ask A, in its own open session, to create a known file in its own workspace:

```text
Use the sandbox to create branchtest.txt with the text
branchgate-original inside this session workspace.
```

Verify from state/files that the owner workspace contains exactly the known
content. Capture A's UUID from `shiina-chat.json`.

Note: display may show `branch test.txt` if spaces are introduced by typing;
state/file inspection is authoritative.

### Visitor action in B

Switch to B or create B, then ask it to:

1. List A’s workspace using the sandbox `workspace` argument.
2. Read `branchtest.txt`.
3. Edit only `branchgate-original` to `branchgate-visitor-edited` in A’s
   workspace via the tool’s `workspace` argument.

Expected gate behavior:

- First foreign access asks for consent unless a standing decision exists.
- Choices: Temporary/session-only, Permanent branch link, Deny.
- If a present user does not answer within 15 seconds, the intended behavior
  is Temporary.
- If nobody can be asked (unattended/no ask port), fail closed/Deny.
- Mutations must land in an isolated branch copy, never directly in A.
- Reads after branching should consistently see the branch snapshot.
- Deny decisions are remembered by fingerprint for 30 days.

### Verify isolation before owner review

Inspect, without relying only on chat prose:

```bash
adb shell run-as com.example.shiina ls files/workspaces/.branches/
adb shell run-as com.example.shiina ls files/workspaces/c-<A-UUID>/
adb shell run-as com.example.shiina cat \
  files/workspaces/c-<A-UUID>/.shiina-handoffs/<B-UUID>.jsonl
```

Expected:

- Owner file still contains `branchgate-original`.
- Branch copy contains `branchgate-visitor-edited`.
- Base manifest exists beside the branch.
- Journal records visitor identity and mutation/merge/discard events.

Exact directory naming is implementation-defined; list first, then inspect.

### Owner notification

Return to A by exact UUID, or send any next message in A—even a greeting.
Expected: a branch card appears proactively with:

- visitor session/title;
- added/modified/deleted/conflict counts;
- Review, Merge, and Discard actions.

Reloading/opening A should also restore undecided cards and decided history.
Branch notice turns are persisted with status `branch_notice`; treat them as
UI records, not ordinary model conversation unless the build says otherwise.

### Merge verification

After choosing Merge:

1. Verify non-conflicted branch changes were applied to A.
2. Verify conflicted paths were not silently overwritten.
3. Verify a conflict remains reported/attributable where applicable.
4. Verify the branch base was rebased to post-merge owner state so the same
   applied changes are not reported again as a new diff.
5. Verify the card settles with an honest outcome.

### Discard verification

After choosing Discard:

1. Verify owner files did not receive branch edits.
2. Verify branch copy/manifest/journal cleanup matches intended semantics.
3. Verify the card settles as discarded.

### Review verification

Review should be read-only. It must not merge, discard, or modify owner files.
Use diff counts plus actual branch/owner file inspection.

### Attendance cases

- Foreground send: Present; consent may wait up to 15 seconds and timeout is
  Temporary.
- Background/channel/worker dispatch for a non-open conversation: Unattended;
  foreign-workspace consent should fail closed rather than auto granting.
- Service-claimed chat reruns must preserve the original attendance through
  `ChatRunSpec`, host runner creation, and the final `RunProvenance`.

Test these separately; a foreground success does not prove unattended safety.

## 13. Reliable end-to-end sequences

### A. Navigate and prove it

```bash
tools/shiina-open.sh open_settings
sleep 2
adb shell uiautomator dump /sdcard/win.xml >/dev/null
adb shell cat /sdcard/win.xml | grep -o 'text="Settings"' | head
```

### B. Switch session and send work

```bash
tools/shiina-open.sh open_chat <session-uuid>
sleep 2
adb exec-out screencap -p > /tmp/after-switch.png
tools/luna-ask.sh "Your prompt" 300
```

Then parse `shiina-chat.json` and confirm the turn’s conversation ID.

### C. Manual composer send

1. Close drawer/dialogs.
2. Dump; tap composer bounds center.
3. Type with `%s` spaces or bridge text.
4. Dump; tap `Send` bounds center.
5. Screenshot; poll state file for the matching user turn/outcome.

### D. New-session smoke test

1. Identify current session ID.
2. Trigger New chat once from a verified dump target.
3. Screenshot the empty chat.
4. Send a harmless prompt through `luna-ask.sh`.
5. Read back state and capture the new conversation ID/title.
6. Switch back by UUID if continuing owner-session work.

### E. Background-session routing test

1. Resolve target UUID.
2. Switch by exact UUID and screenshot.
3. Send a harmless prompt.
4. Confirm in state that the turn belongs to that UUID.
5. Confirm the previously open session received no new user turn.

## 14. Troubleshooting

| Symptom | Likely cause | Action |
|---|---|---|
| Command appears as composer text | Installed build lacks `UiCommands`, handler not foregrounded, or command not exact | Confirm installed version; foreground Shiina; use `--list`; send exactly one registered command |
| `am start` says activity not started/delivered to top instance | Single-instance activity already running | This is often harmless; verify by dump/screenshot |
| `open_chat` seems ignored | Unknown/ambiguous target, or switch happened but UI did not repaint | Use exact UUID; dump/screenshot; check persisted active conversation |
| Tap opens drawer instead of composer | Drawer open or swipe-interpreted tap | Close drawer, screenshot, then tap composer bounds from fresh dump |
| Enter does not send | Composer treats Enter as newline while editing | Tap content-desc `Send` bounds center |
| Send button not where expected | Keyboard open/closed state moved composer | Dump in current keyboard state; locate `Send` by content-desc |
| Prompt text joins words | Raw adb shell splitting/quoting | Use `luna-ask.sh` or fully percent-encoded deep link |
| Model times out before tool call | Provider/network delay, not necessarily gate behavior | Check run record/turn; retry once after confirming no branch/journal was created |
| No `.branches` after visitor prompt | Gate never invoked, consent denied, or task failed before sandbox call | Inspect B’s turn/run events; verify prompt explicitly requires sandbox `workspace` argument |
| UI dump lacks expected labels | Wrong screen, drawer/dialog overlay, login/onboarding, update banner | Screenshot first; close overlay; navigate by command |
| `run-as` fails | Release/non-debuggable build or wrong serial/package | Use dump/screenshot; do not claim state-file verification |
| Coordinate tap misses | Display override changed or keyboard moved layout | Recompute from current dump bounds; never reuse stale coordinates blindly |

## 15. Known gaps agents must not paper over

- Bridge commands now cover navigation, new chat, draft fill, send, stop,
  drawer, send-into-background-session, and status. There are still no generic
  tap-free commands for toggling switches, selecting radios, filling arbitrary
  forms, pressing in-page buttons, or confirming every dialog. Use fresh-dump
  coordinates for those actions.
- Most Compose controls lack stable test tags/semantics. Visible text,
  content-description, class, bounds, clickable, enabled, and checked flags
  are the available selectors.
- `testTag` values in source are not reliably exposed as Android view IDs in
  `uiautomator` output.
- Switch/radio selected state is often visual only.
- Settings focus keys may not scroll/highlight.
- Hold-to-talk and some attachment flows are gesture/system-picker based.
- Terminal and mini-app interiors are WebViews.
- Navigation commands have no machine-readable acknowledgement.
- Release automation cannot assume `run-as` state reads.

When a required action is a gap, say so explicitly, use the safest verified
coordinates, and verify the post-action state. Do not invent a bridge command.

## 16. Safety and test hygiene

- Use harmless prompts for routing/smoke tests.
- Capture session UUIDs before and after each send.
- Keep a before-state snapshot of relevant files/turn counts.
- Do not merge/discard branches unless the test explicitly calls for it.
- Do not treat a consent timeout in an unattended run as approval.
- Close drawers and keyboards predictably between steps when they obscure
  targets.
- Remove temporary screenshots from the repository worktree after use unless
  evidence retention is requested.
- Report exact IDs, files, counts, and outcomes—not just “it worked.”

## 17. Minimal checklist

Before acting:

- [ ] Correct adb serial and package foreground.
- [ ] Current screenshot/dump understood.
- [ ] Drawer/dialog state known.
- [ ] Target session UUID known if routing matters.
- [ ] Command exists in `--list` if navigating.

After acting:

- [ ] Screenshot or dump verifies the visible result.
- [ ] State file/run record verifies persistence when available.
- [ ] Correct conversation ID received the turn if sessions were involved.
- [ ] No unintended session/file mutation occurred.
- [ ] Temporary artifacts cleaned up.
