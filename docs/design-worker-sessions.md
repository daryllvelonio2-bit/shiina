# Design: persistent worker sessions

Status: proposed (2026-12-22). Repo `~/Documents/GitHub/shiina`, HEAD `7095d8b`.

## Want

A named worker the user can keep giving jobs to over days/weeks. Each job
remembers all previous jobs/results in that worker. Today a dispatched
task is one-shot: a fresh `TaskSession` + `ChatLoopRunner` per dispatch
(`ChatModels.kt:1284-1302`), seeded once with the parent chat's last 10
turns (`buildPriorTurns`, `ChatModels.kt:2425`), then forgotten (live
state in RAM only; result persists as a report turn in the parent chat).

## Chosen approach (user decisions 2026-12-22)

- **Surface:** Workers page + open-worker input. No front-desk tool in MVP.
- **Actions while busy:** all of them — steer, answer Needs-you, queue
  next job, interrupt/stop, cancel queued items.
- **Memory:** remember everything. Every job is told the worker's full
  prior transcript (unbounded input; may get slow/expensive — accepted).

## Core idea: worker = its own child conversation

No new loop, no long-lived runner. A worker is a named, persistent
conversation in the existing `ConversationStore`
(`conversations/shiina-chat.json`, `Turn` records). Each job is a normal
one-shot `AgentLoop` run whose:

- `conversationId` / `threadId` = the worker's conversation id
  (so workspace `SandboxWorkspaceDirs.dirFor(ctx, workerId)`, memory
  provenance, and run records all attach to the worker, not the parent chat);
- `priorTurns` = **all** stored turns of the worker conversation
  (today: last 10 of the *parent* chat — change source + count for worker runs);
- result persists as a normal task `Turn(userText=job, outcome=answer,
  status=succeeded/failed/cancelled, runId=…)` in the worker conversation,
  instead of today's `DeskTurn.REPORT_STATUS` turn in the parent chat.

Between jobs there is no live agent — the "session" is the stored
transcript + workspace. This is also what the core already assumes:
`DeskTaskPort` docs call a task id "the task's child-conversation id"
(`DeskTaskPort.kt:6`), and `ChatModels.kt:2422` notes "the child
conversation opens on the parent desk turns; the core renders desk turns
specially" — today that child conversation is never actually opened
persisted per task in the chat path; worker sessions make it real.

## "Remember everything" — the two truncations to lift for worker runs

1. **App:** `buildPriorTurns(...).takeLast(10)` (`ChatModels.kt:2425`)
   → for worker runs pass `store.turns(workerId)` whole.
2. **Core:** `AgentLoopPrep.prepareOpening` calls
   `Conversation.context(priorTurns)` with defaults
   `maxTurns=5, maxTokens=2_500` (`Conversation.kt:85`), then
   `ContextBuilder.start(priorTurns=…)` puts it in the Task (L5) layer
   under `ContextBudget` (`total=8_000`, Task layer `4_000`,
   `ContextBuilder.kt:80-88`; `forWindow` only grows it with huge windows).

   For worker runs, thread a flag through `RunSpec`
   (e.g. `fullHistory: Boolean = false`, `RunContracts.kt:13-40`) →
   `AgentLoop` → `prepareOpening`:
   `Conversation.context(priorTurns, maxTurns=Int.MAX_VALUE,
   maxTokens=Int.MAX_VALUE)` and exempt the `PriorTurns` piece from
   L5/total trimming in `ContextBuilder.fit` (it already has
   `clip = Int.MAX_VALUE` at `ContextBuilder.kt:148`; the layer budget
   in `fit()` is what would still cut it — that is the real gate).

   Guardrail to keep: none on size (user accepted cost), but the piece
   must not crowd out runtime/safety context; `fit()` priority
   (L5 > L2 > L4) already protects knowledge/skills last. Note the
   in-run `ContextCompressor` still folds old *steps within* a job —
   unchanged, and fine.

Non-worker runs (desk dispatch, guest, scheduled) keep today's defaults
byte-identical — gate everything on `RunSpec.fullHistory`.

## Sending to a busy worker: one router, all actions

`ChatState.sendToWorker(workerId, text)` picks by live state of the
worker's current `TaskSession` (found via a new `workerSessions:
MutableMap<workerId, TaskSession>` in `ChatState`, one live run per worker):

| Worker state | Action | Existing seam |
|---|---|---|
| Idle / finished | Start new job run (seeded with full transcript) | `startTaskRunner` path (`ChatModels.kt:2210`), with `conversationId=workerId`, result → worker store |
| `WaitingInput` | Answer the question | `RunInput.Answer(text, runner.activeAskId())` via `deliverToTask` (`ChatModels.kt:1146-1167`) |
| `WaitingConfirmation` / `WaitingTakeover` | Answer via Need options / `resolveNeed` | `ChatState.resolveNeed` (`ChatModels.kt:2919`) — UI buttons, not free text |
| Running (not waiting) | **Steer** into the live run | `RunInput.Steer(msgId, text)` (`deliverToTask` else-branch); if `NextTask/Closed` → fall through to queue |
| At finish boundary / between jobs | **Queue** as next job | Persistent `FollowUpQueue` (`core/run/FollowUpQueue.kt`, file-backed): `TaskCenter.deferOrStart` (`TaskRegistry.kt:191`) → `takeReady` claims one item only when the worker conversation has no live run; drained on finish/ON_RESUME (`TaskService.drainFollowUps`) |
| Queued steer not yet sent | Held in `queuedSteers` pill bar, per-item cancel | `queueSteer/flushQueuedSteers/cancelSteer` (`ChatModels.kt:650-686`, `DeskCards.kt:469`) — already worker-shaped (`QueuedSteer.taskId`) |
| User taps Stop on the worker's card | **Interrupt** that run only | Per-task stop — depends on `docs/bugfix-cancel-stops-all-workers.md` (`stopTask(taskId)`); do not reuse conversation-wide `state.stop()` |

Concurrency rules that already exist and must not be bypassed:
- One live run per conversation (worker conversation included):
  `TaskCenter.tryStart` → `AlreadyRunningInConversation`
  (`TaskRegistry.kt:69-72`). The chat direct-fallback
  (`awaitServiceClaim`, `ChatModels.kt:2303-2335`) must **not** fire for
  worker jobs — a second simultaneous run against one transcript is
  exactly the state corruption to avoid; queue instead.
- Global caps still apply across workers: 4 running (2 low-RAM,
  `TaskCapacity`, `PhoneSeats.kt:114-118`), phone seats 1–3
  (`ParallelCapability`) — excess jobs sit `Queued`/`Held`, which the
  Workers page shows as the worker's status.
- Queue order is strict FIFO per worker (`FollowUpQueue`); steers that
  miss a finishing run defer into the same queue via
  `SteerCoordinator.deferNext` (`FollowUpHostGlue.kt:84-129`) so nothing
  is lost at the boundary.

## Surface (MVP)

- **Drawer:** new `DrawerNavItem("workers", "Workers", …)`
  (`ChatDrawer.kt:208-219` pattern) → `Route.Workers` in `ShiinaApp.kt`
  nav enum (`:154-171`, next to `Route.SavedTasks`).
- **Workers page** (`chat/WorkersPage.kt`, new): list workers
  (name, last job, status chip: Idle / Running + step / Needs you /
  Queued n), [+ New worker], rename, delete (drops its queued follow-ups
  via `FollowUpHostGlue.dropConversation`), archive = reuse
  `ConversationStore.setArchived`.
- **Open worker:** transcript view reusing chat rendering
  (`renderTurns` logic, `ChatModels.kt:1934+`: user bubbles, answer
  bubbles, collapsed job cards with `liveRun` flag; live job shows the
  live `DeskTaskCardView` + FollowUpBar) + composer wired to
  `sendToWorker`. Reuse `ChatScreen` pieces; do not build a second
  renderer. Worker conversations must be excluded from the normal chat
  drawer list (or grouped under Workers) — decide at build time; store
  already has `archived/pinned` flags to filter on.
- **Registry:** tiny `WorkerStore` mirroring `SavedTaskStore`
  (`tasks/SavedTaskStore.kt`: org.json, atomic tmp+rename,
  `filesDir/tasks/workers.json`): `{id (=conversation id), name,
  createdAt, updatedAt}`. The conversation id *is* the worker id —
  no second id space.

## Persistence matrix

| Thing | Today | Worker MVP |
|---|---|---|
| Job prompt + answer | Report turn in parent chat | Task `Turn` in worker conversation |
| Full step/tool detail | Run record (`RunRecordStore`, events) | Same, keyed by run id; "See process" unchanged |
| Workspace files | Parent chat dir | Worker conversation dir (automatic via `threadId`) |
| Queued next jobs | `FollowUpQueue` file | Same queue, `conversationId=workerId` |
| Live runner/steps | RAM `TaskSession` | RAM `TaskSession`, one per worker — unchanged |
| Process death mid-job | Card restored as Failed (`ChatModels.kt:2045-2066`) | Same transcript restore; job turn lands as failed/cancelled — acceptable MVP, note in UI copy |

## Out of scope (follow-ups, in order)

1. Front-desk tool `send_to_worker` (desk brain routes to a named
   worker) — needs the bugfix doc's per-task stop first if the desk
   must also cancel one worker.
2. Worker templates/sub-agents (seed a worker from a SavedTask/persona).
3. Transcript compaction when "everything" exceeds the model window
   (summarise oldest jobs) — only if real usage hits provider limits.

## Build order

1. `stopTask(taskId)` per bugfix doc (prerequisite for correct Interrupt).
2. Core: `RunSpec.fullHistory` + `Conversation.context` params +
   `ContextBuilder` exemption + tests (defaults unchanged).
3. App: `WorkerStore`, `sendToWorker` router, worker job start/finish
   persistence into the worker conversation, queue-on-busy.
4. UI: drawer entry, Workers page, open-worker transcript + composer.
5. Verify per `agents.md`: push → GitHub Actions `build.yml`
   (`:app:assembleDebug`), install `shiina-debug-apk` on
   `192.168.43.1:5555`; device-repro: two jobs in sequence on one
   worker (2nd references 1st), steer mid-run, queue while busy,
   answer a Needs-you, stop one of two workers, restart app mid-job
   and reopen worker.
