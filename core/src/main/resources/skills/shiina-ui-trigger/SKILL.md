---
name: shiina-ui-trigger
display: Direct UI triggers (external agents)
description: Open any Shiina screen in one command instead of tapping through the UI or running a chat task; switch between chat sessions by title/id with open_chat; for external agents driving Shiina through the Luna prompt bridge
aliases: ["direct UI trigger", "open screen", "open mini app", "jump to page", "skip navigation"]
terms: ["open_mini-app", "open_settings", "open_feature_", "open_setting_", "open_file", "open_chat", "switch_chat", "conversation switch", "session switch", "direct trigger", "screen", "navigation", "UI command", "adb"]
---
## When to use this

Use these commands when an external agent (Luna over `adb`) needs to **inspect or test a Shiina screen fast**. One command opens the screen directly; it does not run a chat task and produces no run record. Normal requests still go to chat unchanged.

Requires a Shiina build that includes `UiCommands.kt` (installed from CI). If a command only appears as text in the composer, the installed build is older — rebuild through GitHub Actions and install that APK.

## Discover commands

Run `tools/shiina-open.sh --list` (or read `tools/shiina-open-commands.txt`). The list is generated from the real route, feature and settings-page tables; do not guess names. There are about 250 commands in five groups:

- `open_<route>` — every `Route.*` that has a screen, e.g. `open_mini-app`, `open_settings`, `open_files`, `open_browser`, `open_models`, `open_calls`, `open_terminal`.
- `open_feature_<slug>` — every key in `Feature.all`, e.g. `open_feature_memory`, `open_feature_plugins`, `open_feature_token-usage`, `open_feature_voice-catalog`.
- `open_setting_<page>` — all 29 settings destinations, e.g. `open_setting_home`, `open_setting_permissions`, `open_setting_developer`.
- `open_file <workspace-relative path>` — opens the file viewer; paths not starting with `/` resolve under `filesDir/workspace`.
- `open_chat <id-or-title>` / `switch_chat <id-or-title>` — switch to an existing conversation (aliases: `open_conversation`, `switch_conversation`). Matched by exact id, exact title, slug, or title substring (most recently updated wins); quote titles with spaces. Unknown chats do nothing and never become a chat turn — verify by screenshot/dump. Prefer the conversation id (from `files/conversations/shiina-chat.json`) when titles repeat. Bare `open_chat` with no argument just goes to the chat screen.

Short aliases from each screen's real label also work (for example `open_memory`, `open_plugins`, `open_web-search`). A bare page name without a registered alias is **not** guessed — check the list.

## Fire one command

```bash
# From the Shiina repo root (script percent-encodes the command for adb):
tools/shiina-open.sh open_mini-app
tools/shiina-open.sh open_file files/runs/shiina-123/events.jsonl
tools/shiina-open.sh open_chat "Open Calculator"
```

Equivalent raw deep link, when no helper script is at hand:

```bash
adb shell am start -a android.intent.action.VIEW \
  -d 'shiina://prompt?text=open_mini-app&send=false' \
  -n com.example.shiina/.MainActivity
```

The whole prompt must be exactly one registered command (case-insensitive, hyphens/spaces normalized). Text sent alongside a command is ignored. Unknown text is treated as a normal chat prompt and sent to Shiina.

## Verify, then act

After firing, take a screenshot or `uiautomator dump` to confirm the intended page is on screen. There is no assistant reply to read: this is navigation, not a task. Fire another command to move elsewhere; Android's back gesture still works even when the in-app header is switched off.

## Pitfalls

- Do not wrap the command in a sentence ("please open mini app") — that becomes a chat prompt.
- Do not chain commands in one prompt; one command per intent.
- Settings destinations that are not mounted in this build land on the filtered Settings shell instead of a dedicated page. That is expected and still testable.
- Session switching replaces drawer tap-scrolling in python scripts: use `open_chat` instead. A no-match `open_chat` silently stays put (no chat turn is created) — check the screenshot/dump, then retry with the exact id.
- `shiina_open_screen` inside the app is a separate, whitelisted tool (8 screens); these commands are for the external Luna agent only.
