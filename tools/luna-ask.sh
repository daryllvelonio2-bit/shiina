#!/usr/bin/env bash
# Luna -> Shiina prompt bridge: send a prompt into Shiina chat over adb,
# then poll for the reply (run record if a task ran, conversation turn if not)
# and print the answer.
#
# Usage: tools/luna-ask.sh "do X" [timeout_seconds]
# Env:   ANDROID_SERIAL (default: first adb device), ADB (default: adb)
# Exit:  0 = replied/succeeded, 1 = ended not-succeeded, 2 = timeout/bridge error
set -u

PROMPT="${1:?usage: luna-ask.sh \"prompt\" [timeout_seconds]}"
TIMEOUT="${2:-300}"
ADB="${ADB:-adb}"
PKG="com.example.shiina"
RUNS="files/runs"
CHAT="files/conversations/shiina-chat.json"

serial="$("$ADB" devices | awk 'NR>1 && $2=="device" {print $1; exit}')"
[ -n "${ANDROID_SERIAL:-}" ] && serial="$ANDROID_SERIAL"
[ -n "$serial" ] || { echo "luna-ask: no adb device connected" >&2; exit 2; }
run_as() { "$ADB" -s "$serial" shell run-as "$PKG" "$@"; }
cat_chat() { "$ADB" -s "$serial" exec-out run-as "$PKG" cat "$CHAT" 2>/dev/null; }

before_runs="$(run_as ls "$RUNS" 2>/dev/null | grep '^shiina-' | sort)"
before_max_at="$(cat_chat | python3 -c '
import json, sys
try: d = json.load(sys.stdin)
except Exception: print(0); raise SystemExit
mx = 0
for c in d.get("conversations", []):
    for t in c.get("turns", []):
        mx = max(mx, t.get("atMs") or 0)
print(mx)
' 2>/dev/null)"
[ -n "$before_max_at" ] || before_max_at=0

# Deep link with a fully percent-encoded prompt: adb shell re-splits its
# arguments on the device, so a raw multi-word --es prompt arrives truncated
# at the first space. The encoded URI contains no spaces or shell metachars.
encoded="$(printf '%s' "$PROMPT" | python3 -c 'import sys, urllib.parse; print(urllib.parse.quote(sys.stdin.read(), safe=""))')"
"$ADB" -s "$serial" shell am start -a android.intent.action.VIEW \
  -d "shiina://prompt?text=$encoded" -n "$PKG/.MainActivity" >/dev/null \
  || { echo "luna-ask: am start failed (bridge intent not in installed build?)" >&2; exit 2; }

deadline=$((SECONDS + TIMEOUT))
run_dir=""
while [ "$SECONDS" -lt "$deadline" ]; do
  # Conversation path: a foreground (desk) reply has no run record; if it
  # dispatched a task, the final word arrives as a later desk_report turn
  # (or as a run's task_ended below).
  reply="$(cat_chat | BEFORE_MAX="$before_max_at" PROMPT_TEXT="$PROMPT" python3 -c '
import json, os, sys
prompt = os.environ["PROMPT_TEXT"].strip()
before = int(os.environ.get("BEFORE_MAX") or 0)
try: d = json.load(sys.stdin)
except Exception: raise SystemExit
for c in d.get("conversations", []):
    turns = c.get("turns", [])
    for i, t in enumerate(turns):
        if (t.get("atMs") or 0) <= before: continue
        if (t.get("userText") or "").strip() != prompt: continue
        outcome = (t.get("outcome") or "").strip()
        if not outcome: continue
        if t.get("deskTasks"):
            report = next((r for r in turns[i+1:] if r.get("status") == "desk_report" and (r.get("outcome") or "").strip()), None)
            if report is None: continue
            outcome = report["outcome"].strip()
        print(outcome)
        raise SystemExit
' 2>/dev/null)"
  if [ -n "$reply" ]; then
    printf '%s\n' "$reply"
    case "$reply" in "Not finished"*) exit 1;; esac
    exit 0
  fi

  # Run path: an agent task writes files/runs/<id>/events.jsonl.
  if [ -z "$run_dir" ]; then
    after_runs="$(run_as ls "$RUNS" 2>/dev/null | grep '^shiina-' | sort)"
    run_dir="$(comm -13 <(printf '%s\n' "$before_runs") <(printf '%s\n' "$after_runs") | head -n1)"
    [ -n "$run_dir" ] && echo "luna-ask: run $run_dir" >&2
  fi
  if [ -n "$run_dir" ]; then
    ended="$("$ADB" -s "$serial" exec-out run-as "$PKG" cat "$RUNS/$run_dir/events.jsonl" 2>/dev/null \
      | python3 -c '
import json, sys
for line in sys.stdin:
    try: e = json.loads(line)
    except Exception: continue
    if e.get("type") == "task_ended":
        print(e.get("outcome", ""))
        print(e.get("answerOrReason", ""))
        break
' 2>/dev/null)"
    if [ -n "$ended" ]; then
      outcome="$(printf '%s\n' "$ended" | head -n1)"
      printf '%s\n' "$ended" | tail -n +2
      [ "$outcome" = "succeeded" ] && exit 0
      echo "luna-ask: outcome=$outcome" >&2
      exit 1
    fi
  fi
  sleep 3
done
echo "luna-ask: timeout after ${TIMEOUT}s waiting for a reply (prompt sent, no matching turn/run)" >&2
exit 2
