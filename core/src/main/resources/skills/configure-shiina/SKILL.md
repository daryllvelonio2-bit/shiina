---
name: configure-shiina
display: Change Shiina's own settings
description: Use it to view and change Shiina's own settings when the user asks; models, keys, and data deletion are not included
aliases: ["set yourself up", "change your settings", "make it faster", "stop muting", "change the look", "hide the header"]
terms: ["settings", "configure", "faster", "slower", "mute", "appearance", "dark", "light", "pill", "header", "top bar", "back button", "hide header", "turn off header"]
---
## First see what can be changed

Call `settings_list` first. It lists every item that can be changed right now: the key, the human-readable name, the current value, and (when only a few values are possible) all the choices.

**Use only the keys and values the list gives**; do not guess a word yourself. When what the user says does not match what you see (say, the user says "make it black" but the list calls it "appearance"), pick the item by name and read its `label` back to the user to confirm.

## Say one line before changing

When the user clearly said what to change, use `settings_set` to change it directly and then tell the user the current value. When the user's wording is vague ("make it faster"), first state which item you plan to change and to what, then change it:

> I changed the action pacing to "fast"; it takes effect from the next task.

**Do not change things the user did not mention**. When changing several items, state each one.

## Things you cannot change

- **Models, API keys, sign-in**: not in the list. If the user asks for these, tell them to go to "Settings > Models"; you cannot do this step.
- **Deleting data** (clearing the workspace, resetting the runtime, deleting conversations): also not in the list; ask them to do it themselves the same way.
- **The container's network and proxy**: not in the list. Both of these let data leave the phone; the user must switch them on or fill them in themselves under "Settings > Advanced > Files & computing environment". Do not change them for the user.

These exclusions are deliberate: the first is effectively letting the model swap out its own brain and touch the user's money; the second is irreversible; the network line has to be drawn by the user.

## Default header

"Default header" (or "top bar") is the standard bar with the back button, page title and the buttons on the right. `settings_set` can turn it `off` or back `on`. When it is off the bar disappears from the next screen onward; the Android back gesture still works, so navigation is not lost. The chat home header is a different bar and is not affected.

## When changes take effect

Most changes take effect from the next task; appearance (dark/light) switches on the spot. Mention it when you finish, so the user does not think nothing happened.
