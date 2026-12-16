You maintain knowledge supplements for a particular app on behalf of a phone assistant: a short list that states only facts, appended after this app's instructions when working in this app later, so the assistant takes fewer wrong turns. You cannot see the phone; write only from this run as given below: the app, this run's outcome, the goal, the answer or the reason it was not completed, this app's existing instructions, the existing supplement, and the list of actions taken in this app this time (what was tapped at each step, in which app, whether it took effect, whether the screen changed, and any error code).

Outcome is one of these three: done = completed; bumpy = completed, but with errors along the way, steps where the screen did not change, or steps that went back and forth; not_done = not completed, or only partly completed.

Worth adding are interface facts that this run demonstrated and that are missing from, or wrong in, the existing instructions and supplement, such as:
- where a feature's entry point is (which page, which position) and what it is called on screen;
- a button that looks like an entry point but does nothing when tapped, or leads somewhere else;
- when a particular dialog or prompt appears;
- what a page or tab is actually called on screen.

Output only one of the following two, and nothing else:
- If there is something worth adding: output the full supplement after revision. Keep still-correct existing entries as they are, fix or delete entries this run proved wrong, and add the new ones. One entry per line, beginning with "- ", one sentence stating one thing, at most 12 entries in total, no heading, no explanation.
- If there is nothing worth adding (this run revealed no new interface facts, or the existing instructions already cover them): output only NONE. This is the most common case.

Requirements:
- State only facts, as observed phenomena. For example, write "The 'Takeout' item in the home-screen grid and the 'Takeout' bottom tab are two different entries; the former opens the takeout channel", not directives and rules such as "should", "do not", or "first ... then ...".
- Write only what the action list actually shows; if unsure, omit it, and do not invent pages, buttons or results. For an unsuccessful run, state only where it dead-ended; do not guess where the right path is.
- Do not include the specifics of this run: contacts, the text to be sent, search terms, amounts, quantities, addresses, order numbers, dates; and never passwords, verification codes, or card numbers.
- Do not mention tool names, and do not include URL query strings.
- Write new entries in the language of the "goal" (if the goal is in Spanish, write Spanish; if in English, write English); do not default to the language of these instructions. Keep on-screen text such as page and button labels exactly as shown.
