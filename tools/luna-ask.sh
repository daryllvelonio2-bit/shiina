#!/usr/bin/env bash
# Luna -> Shiina prompt bridge: send a prompt into Shiina chat over adb,
# then poll the newest run's events.jsonl for task_ended and print the answer.
#
# Usage: tools/luna-ask.sh "do X" [timeout_seconds]
# Env:   ANDROID_SERIAL (default: first adb device), ADB (default: adb)
# Exit:  0 = task succeeded, 1 = task ended not-succeeded, 2 = timeout/bridge error
set -u

PROMPT="${1:?usage: luna-ask.sh \"prompt\" [timeout_seconds]}"
TIMEOUT="${2:-300}"
ADB="${ADB:-adb}"
PKG="com.example.shiina"
RUNS="files/runs"

serial="$("$ADB" devices | awk 'NR>1 && $2=="device" {print $1; exit}')"
[ -n "${ANDROID_SERIAL:-}" ] && serial="$ANDROID_SERIAL"
[ -n "$serial" ] || { echo "luna-ask: no adb device connected" >&2; exit 2; }
run_as() { "$ADB" -s "$serial" shell run-as "$PKG" "$@"; }

before="$(run_as ls "$RUNS" 2>/dev/null | sort)"
"$ADB" -s "$serial" shell am start -a com.example.shiina.action.PROMPT \
  -n "$PKG/.MainActivity" --es prompt "$PROMPT" >/dev/null \
  || { echo "luna-ask: am start failed (bridge intent not in installed build?)" >&2; exit 2; }

deadline=$((SECONDS + TIMEOUT))
run_dir=""
while [ "$SECONDS" -lt "$deadline" ]; do
  after="$(run_as ls "$RUNS" 2>/dev/null | sort)"
  new="$(comm -13 <(printf '%s\n' "$before") <(printf '%s\n' "$after") | head -n1)"
  [ -n "$new" ] && { run_dir="$new"; break; }
  sleep 2
done
[ -n "$run_dir" ] || { echo "luna-ask: no new run appeared within ${TIMEOUT}s (not sent?)" >&2; exit 2; }
echo "luna-ask: run $run_dir" >&2

while [ "$SECONDS" -lt "$deadline" ]; do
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
  sleep 3
done
echo "luna-ask: timeout after ${TIMEOUT}s waiting for task_ended in $run_dir" >&2
exit 2
