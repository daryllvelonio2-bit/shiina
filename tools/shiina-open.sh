#!/usr/bin/env bash
# External-agent direct trigger: open any Shiina screen in one adb command.
#
# Usage:
#   tools/shiina-open.sh open_mini-app
#   tools/shiina-open.sh open_file files/runs/shiina-123/events.jsonl
#   tools/shiina-open.sh --list
#
# The command is sent through the same shiina://prompt bridge as luna-ask.sh.
# A registered command navigates immediately and never becomes a chat turn.
# Unknown text only fills the chat draft (send=false), so a typo cannot start
# an agent run. Env: ANDROID_SERIAL (default first adb device), ADB.
set -u

ADB="${ADB:-adb}"
PKG="com.example.shiina"
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"

if [ "${1:-}" = "--list" ]; then
  cat "$SCRIPT_DIR/shiina-open-commands.txt"
  exit 0
fi

COMMAND="${1:?usage: shiina-open.sh <open_...> [args...] | --list}"
shift
[ "$#" -gt 0 ] && COMMAND="$COMMAND $*"

serial="$("$ADB" devices | awk 'NR>1 && $2=="device" {print $1; exit}')"
[ -n "${ANDROID_SERIAL:-}" ] && serial="$ANDROID_SERIAL"
[ -n "$serial" ] || { echo "shiina-open: no adb device connected" >&2; exit 2; }

# Fully percent-encoded: adb shell re-splits arguments, the URI has no spaces.
encoded="$(printf '%s' "$COMMAND" | python3 -c 'import sys, urllib.parse; print(urllib.parse.quote(sys.stdin.read(), safe=""))')"
"$ADB" -s "$serial" shell am start -a android.intent.action.VIEW \
  -d "shiina://prompt?text=$encoded&send=false" -n "$PKG/.MainActivity" >/dev/null \
  || { echo "shiina-open: am start failed (is Shiina installed?)" >&2; exit 2; }
echo "sent: $COMMAND"
