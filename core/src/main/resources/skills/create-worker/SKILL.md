---
name: create-worker
display: Create a worker
description: Use when the user wants a persistent worker (a named agent that remembers its jobs) created by telling Shiina: ask for its name, its description (when to use it), and any fixed requirements, then create it with create_worker
aliases: ["create a worker", "new worker", "make a worker", "add a worker", "persistent worker", "worker"]
terms: ["worker", "persistent agent", "named agent", "remembers jobs", "create worker", "new worker"]
---
## When to use this

Use when the user asks to create a worker — a named, persistent agent that keeps giving jobs to over days/weeks and remembers every earlier job. Creating one by hand is also possible in Drawer > Workers > New worker; this skill is the "tell Shiina" route. Do not create one unasked: same class-only rule as the other skills here — if the user is only discussing workers, answer first and create nothing.

## Steps

1. **Ask for the name first.** If the user has not given one, use `ask_user` to ask for the worker's name (for example "Shiina app coder"). Do not invent a name yourself.
2. **Ask for the description.** The description says when Shiina should use this worker (for example "Use when coding the Shiina Kotlin app"). If it is missing or vague, use `ask_user` to ask: when should this worker be used, and for what? Turn the answer into one short sentence starting with "Use when …" and read it back for confirmation. A worker with no description never gets chosen well, so do not skip this step.
3. **Ask what is necessary.** Use `ask_user` for anything else that shapes the worker's jobs: fixed requirements, tools or apps it must use or avoid, and where it should stop and ask. List what you learned in a few lines for the user to confirm. Save nothing yet.
4. **Create it with `create_worker`.** Call `create_worker` with the confirmed name and description. This is the step that actually creates the worker (its own conversation under Workers) — a reply saying you will create one does not count.
5. **Report honestly.** Only an ok result counts as created. Tell the user the worker's name, that it lives under Workers (Drawer > Workers), and that Shiina asks before using it unless they turn on "allow until I turn it off" for it on the worker's page. To give it a first job, use `send_to_worker`.

## Permission, and sending jobs

- Shiina always asks before using a worker (Allow this time / Allow until I turn it off / Use temporary agent), unless the worker's "allow until I turn it off" is on. The user can switch that off again on the worker's page. Never promise to use a worker silently.
- **Use a temporary agent unless told otherwise.** When the user has not said to use the named worker, route the job to a temporary agent (one-off, no transcript kept) rather than the worker. When they do name the worker, `send_to_worker` asks as above.
- After creating, do not also send a job unless the user asked for one. Creation and the first job are two separate asks.

## What counts as done

`create_worker` returned ok, and the name and description in your reply match what was created. On failure, say honestly that it was not created and why — never claim a worker exists when the call failed.
