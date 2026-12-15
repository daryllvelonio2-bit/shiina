# Verification pipeline (A45)

`desk_test.py` — the behaviour script for Shiina's chat desk. It drives
the real app on a real device and asserts on the **persisted record** of
one finished exchange. It never asserts on the words a model happens to
say (the old script's `"blue" in joined.lower()` check passed against
the mock conversation and proved nothing).

Replaces the previous fixed-IP script: no hardcoded serial, no word
assertion, bounded waits everywhere, timestamped per-stage screenshots.

## Files

| File | Role |
|---|---|
| `desk_test.py` | The pipeline: launch → send marker → settle → assert persisted record → verdict. |
| `pipeline_adb.py` | Helper: adb execution (every call time-bounded) + device discovery. Imported by `desk_test.py`; do not run directly. |
| `shots-<YYYYMMDD-HHMMSS>/` | Per-run output: `01-launch.png`, `02-sent.png`, `03-reply-settled.png`, `04-persisted-check.png`, `99-failure.png` on error. |

## Usage

```sh
python3 .verify/desk_test.py                      # auto-discover the device
python3 .verify/desk_test.py --device emulator-5554
SHIINA_ADB_DEVICE=192.168.1.20:5555 python3 .verify/desk_test.py
python3 .verify/desk_test.py --timeout 300        # overall deadline (default 600s)
```

Device resolution order (`pipeline_adb.resolve_device`):

1. `--device` argument
2. `$SHIINA_ADB_DEVICE`
3. `$ANDROID_SERIAL`
4. `adb devices` — first device/emulator in state `device`; if several
   are ready, the first is used and the choice is printed

If nothing is ready the script prints the `adb devices` states it saw
and exits `2` immediately — no hangs, no guessing.

Exit codes: `0` PASS, `1` FAIL (run completed, assertion unmet or a
stage errored — see `99-failure.png`), `2` no device.

## The marker (what PASS actually means)

Per run the script generates a unique token (`deskcheckNNNNN`), sends it
as a normal chat message, and then polls the app-private store file

```
files/conversations/shiina-chat.json        (ConversationStore DIR/FILE)
```

read via `adb shell run-as com.example.shiina cat …` (debug builds).
PASS requires a turn in `conversations[].turns[]` with **all** of:

- `status == "desk"` (`DeskTurn.STATUS`)
- `runId` starts with `"desk:"` (`DeskTurn.RUN_PREFIX`) — set only when
  a reply actually lands (`ChatModels.answerDesk`); the pending row
  written at send time has `runId: null`, `outcome: ""` and fails this
- `outcome` non-blank — the assistant's reply text, whatever it says
- `userText` contains this run's marker token
- `atMs >= pipeline start time` — rules out stale records from earlier runs

So PASS proves end to end: composer → send → desk/agent reply → turn
persisted to the real store. The reply's wording is printed for the
record but never asserted.

Why not `runs/records.json` (`RunRecordStore`)? `recordRun()` currently
has **no host call site** (`ChatLoopRunner` does not call it yet), so
that file is honestly empty even after a real run. Asserting on it
would make the pipeline permanently red for an unrelated reason. When
the host wires `recordRun`, add it as a second, optional check — do not
replace the conversation-store assertion.

## Stages & bounds

| Stage | What happens | Bound |
|---|---|---|
| 01 launch | force-stop, start `MainActivity`, tap "Skip setup" if shown | 6s settle, 2 probes |
| 02 send | focus composer (EditText → desc → placeholder → widest low field), type marker, verify it reached the field, tap Send (desc `Send`/`Send message`, else Enter) | 5 probes max |
| 03 settle | poll UI snapshots until visible texts are unchanged 3× running | 180s |
| 04 persist | poll `shiina-chat.json` for the completed turn above | 60s |
| any adb call | `subprocess` timeout | 30s each |
| whole run | overall deadline, checked before every sleep | `--timeout`, default 600s |

There are no unbounded loops: every `while`/`for` retry is capped by a
try-count, a per-stage timeout, or the overall deadline.

## Preconditions

- Debug build installed (`run-as` requires a debuggable package —
  release builds will fail stage 04 by design, loudly).
- A provider/model configured in the app, so the desk can actually
  reply; without one the app shows "Add a model provider first…" and
  no completed turn is persisted → honest FAIL at stage 04.
- `adb` on PATH (or `--adb <path>`).

## Troubleshooting

- **`FAIL: no usable adb device…`** — `adb devices` shows nothing in
  state `device`; connect/unlock the device or pin `--device`.
- **`composer not found`** — the hierarchy changed; stage 01/02
  screenshots + the printed texts show what the screen actually held.
  Fix the selectors in `Desk.tap_composer` (they mirror
  `ChatComposer.kt`'s content descriptions/placeholder).
- **`marker never reached the composer field`** — keyboard/IME race;
  the checker refuses to tap Send with an empty draft (a silent no-op
  in the app, which is what made earlier probes inconclusive).
- **Stage 04 timeout** — reply may have failed (no provider, network):
  `03-reply-settled.png` shows the on-screen failure text, and the
  store file simply has no completed turn. Check the app's provider
  settings; do not relax the marker to make it pass.
- **`run-as` refused** — non-debuggable build; install the debug APK.

## Status

Written code-only in wave 8D (A45). **Not yet executed** — no python
syntax check, no device run (this wave forbids running anything).
First manual run: `python3 .verify/desk_test.py`, confirm stage 04
finds the turn; if the composer selectors or `run-as` path differ on
the target device, adjust `Desk.tap_composer` / `STORE_REL` only.
