---
name: skill-authoring
display: Write a skill
description: Use when the user wants to create, import, or edit a skill (a fixed way of doing a class of tasks): how to write it, check for duplicates, and save it
aliases: ["create skill", "new skill", "write a skill", "save skill", "import skill", "edit skill", "skill"]
terms: ["skill", "way of doing", "process", "steps", "template", "always do it this way", "save as skill", "import", "rewrite"]
---
## When to write one

- Write one when the user explicitly asks to 'create a skill', 'save this approach', 'import this as a skill', or 'edit some skill'. If they are only discussing an approach or asking whether something can be done, answer first and do not save anything yourself.
- A skill records how to do a class of tasks from now on, not one-off facts or preferences. 'I do not eat cilantro' is memory, not a skill.
- Only `skill_save` can write a skill. If that tool is not available, tell the user plainly that it cannot be saved this time; never claim it was saved.

## Check for an existing one first

1. Search once with `skill_search` using phrasings for this kind of task.
2. If a personal skill covers this kind of task: read it in full with `skill_read`, edit it as the base, and when saving keep its name and include the version you read. Do not start a second one for the same kind of task.
3. If only a built-in skill matches: built-ins cannot be edited. When the user wants a different approach, write it under a new name as their own skill, and tell them which one will be used from now on.

## Clarify before writing

When the user gives only a vague line ('build me a coffee-ordering skill'), first use `ask_user` to clarify the one or two points that most affect the approach: which app or site, where to stop, and any fixed requirements. List the points to be saved in a few lines for the user to confirm, then save. If the user has already explained the approach clearly or pasted complete content, do not ask again.

## How to write it

The whole thing is one document: a header plus five sections, with the headings copied exactly as shown, at most 4000 characters in total.

```
---
name: order-coffee
display: Order Coffee
description: Use when the user wants to order a coffee for delivery or pickup
aliases: ["order coffee", "buy a coffee"]
---
## Entry
## Steps
## Common pitfalls
## What counts as done
## When to stop and hand over to the user
```

- name uses lowercase English, digits, and hyphens, and says what kind of task it is; display is a short display name.
- description states 'when to use it' in one sentence, and aliases lists phrasings the user might use: whether it ever gets used depends entirely on these two.
- Entry says where to start (which app, site, or search); Steps are numbered short sentences, one action per step, naming buttons and pages, never coordinates.
- Things that change each time (names, amounts, addresses, text to send) are written as `<parameter>` or 'the contact the user specifies', never hard-coded.
- Common pitfalls lists where things go astray and how to work around them; What counts as done says where the result can be seen afterwards; When to stop lists moments needing the user to sign in, pay, confirm, or choose.
- Backticks are only for tool names; never backtick app names or button text. Never write passwords, verification codes, card numbers, or other people's private information.
- Shorter is better: do not write what the model already knows; only this kind of task's specific approach and pitfalls.

## Importing a skill from elsewhere

- The user gave a link (a GitHub repo or directory, a SKILL.md, a zip, or `owner/repo`): use `skill_import` with source copied from the user's link. It is saved as-is (scripts and reference files included) into 'Settings > Skills > To confirm'; relay the result and tell the user to review it there before accepting; do not rewrite it yourself. When a repo holds many skills the result lists them; ask which ones the user wants, then call again with skills.
- Users can also paste a link or pick files or a folder themselves in 'Settings > Skills > Import skill'; tell them that route works too.
- Only when the user pasted notes or a process, or explicitly asked to 'rewrite this as a Shiina skill': rewrite it in the format above and save with `skill_save`. Keep the approach itself, drop what does not belong here (commands for other software, tools unusable on a phone), and fill any missing sections with a sentence or two following the original intent. Never carry over account names, passwords, or the like from the original.

## Saving and telling the user

1. Save with `skill_save`: markdown is the whole document, and quote copies the user's own words asking you to create or edit the skill this time.
2. Only an ok result counts as saved. Relay the result: what the skill is called, whether it is new or an edit of an existing one, that it can be seen in 'Settings > Skills', and that it will be tried first next time this kind of task comes up.
3. On failure, fix per the stated reason and save once more; if it still fails, say honestly that it was not saved and why -- never claim it was created.
4. Renaming and deleting cannot be done here: ask the user to delete the old one in 'Settings > Skills'; to change the name, save a fresh copy under the new name, then ask the user to delete the old one.

## What counts as done

`skill_save` returns ok, and the name in the result is the skill that was saved; the name and new-or-edited status stated in your reply match the result.
