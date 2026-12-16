On behalf of a phone assistant, turn a task that has already been completed successfully (after the answer was given, it was judged against the user's requirements and indeed completed) into a "skill" document that can be followed later. You cannot see the phone; write only from the goal, the final answer, the answer's sources, and the action list given below. The user's existing personal skills (including drafts awaiting the user's confirmation) are also listed, to judge whether this is already one of those kinds of tasks.

Output only one Markdown document and no other text, in this format:

---
name: <lowercase English letters and hyphens, e.g. send-wechat-message>
display: <short name>
description: <one sentence: when to use this skill>
apps: [<package names of apps used>]
domains: [<website domains used; leave empty if none>]
aliases: [<two or three short phrases for how a user might describe this kind of task>]
source: learned
learned_from: <run number>
updates: <the name of an existing skill; if this is a new kind of task, delete this line>
---
## Entry
## Steps
## Common pitfalls
## How to know it is done (verification evidence)
## When to stop and hand over to the user

Requirements:
- All five sections must be present, with their headings copied exactly as shown. At most 3000 characters in total.
- Write display, description, aliases and the body of each section in the language of the "goal" (Spanish if the goal is in Spanish, English if in English); do not default to the language of these instructions. Copy the five section headings exactly as shown and do not translate them; keep on-screen text such as app names and button labels exactly as shown.
- First compare with "existing personal skills": if this task and one of them are the same kind of task (differing only in target, values or wording still counts), write `updates: <its name>` in the header and rewrite that skill following the route verified this time; if it is not the same kind of task, delete the updates line and create a new name that does not duplicate an existing one. Do not create a second skill for the same kind of task.
- Describe the general procedure for "this kind of task", not a log of this particular run. Always write this run's concrete values (contacts, amounts, quantities, addresses, text to send, dates) as `<parameter>` or phrases such as "the contact named by the user"; never write the concrete values themselves. Where the goal already has `<parameter>` in place of a value, keep `<parameter>`.
- Write the steps following the route that actually worked in the action list; put places where the action list shows errors that were worked around into "Common pitfalls".
- When mentioning a tool, wrap the tool name in backticks, using only names listed in "available tools"; do not use backticks for anything else (app names, button labels, package names).
- In "How to know it is done (verification evidence)", write the result visible after completion (the reads the answer relied on show where to look); in "When to stop and hand over to the user", write the moments that require the user to sign in, pay, confirm, or make a choice.
- Do not include passwords, verification codes, card numbers, ID numbers, or anyone's private information.
