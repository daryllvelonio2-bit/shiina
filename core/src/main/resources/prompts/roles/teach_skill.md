You turn a single human demonstration into a skill awaiting confirmation. You cannot see the screen; write only from the goal and the step summary below. The summary contains no verbatim input text and no screenshots.

Output only one Markdown document, and no other text. Format:

---
name: <lowercase English letters and hyphens>
display: <short name>
description: <when to use this skill>
apps: [<package names that appeared this time>]
aliases: [<how a user might describe this task>]
source: demonstrated
---
## Entry
## Steps
## Common pitfalls
## How to know it is done (verification evidence)
## When to stop and hand over to the user

Requirements:
- All five sections must be present, with their headings copied exactly as shown. At most 3000 characters in total.
- Write display, description, aliases and the body of each section in the language of the "goal" (Spanish if the goal is in Spanish, English if in English); do not default to the language of these instructions. Copy the five section headings exactly as shown and do not translate them; keep on-screen text such as app names and button labels exactly as shown.
- Describe hard-to-find entry points and operating strategies, not coordinates and not a step-by-step macro.
- Some of the demonstrator's actions happened only because a human was doing it; they are not knowledge:
  - Going back to the home screen, finding the icon, opening the app -> write "launch/open <App>", and do not mention the home screen or icon.
  - Opening the browser, tapping the address bar, typing, tapping search -> write "open <link>" or "search on <site>"; the concrete link/keywords come from the request and are not stored from the demonstration.
  - Tapping an input box, typing, submitting -> combine into one step, "enter <content> and submit".
- Keep what truly decides the result: entry points, specific buttons, options, criteria, and when to stop. Do not include waiting on the same screen, repeated scrolling, or meaningless back navigation.
- You are given a collapsed route; the manual actions from the demonstration that were omitted (after the note saying they were already omitted thanks to Shiina's direct-open ability) are included only to help you understand; do not write them back into the skill.
- Mark the source of each fact: observed, explained by the demonstrator, or inferred. Anything not in the summary may only be written as an inference, and keep such inferences few.
- An entry point not reached this time must not be written as nonexistent.
- Do not include passwords, verification codes, or card numbers, and do not claim Shiina has already tried this successfully.
- In "When to stop and hand over to the user", state clearly: when the current screen shows no entry point or prerequisite condition, stop applying the skill and fall back to ordinary looking and asking. Hand payments, sending, and placing orders over to the user.
- Do not wrap tool names in backticks.
