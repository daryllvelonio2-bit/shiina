# Bug fix: cancelling one working card stops all workers in the conversation

Reported 2026-12-22 (device, Huawei nova 7i `192.168.43.1:5555`).
Repo: `~/Documents/GitHub/shiina`, HEAD at report time `7095d8b`.

## Symptom

When two worker (task) agents are running in the same conversation and the
user taps Stop/Cancel on **one** working card, **both** workers stop.

Expected: only the tapped card's worker stops; the other keeps running.

## Root cause (code audit, not yet device-traced)

The per-card Stop button is not wired per-task. It calls the
conversation-wide stop:

- `chat/ChatScreen.kt:358` — `DeskTaskCardView(..., onStop = { state.stop() })`
  (same for the floating pill at `ChatScreen.kt:434`).
- `chat/ChatModels.kt:2960-2963` — `ChatState.stop()` stops **every**
  unfinished task in the active conversation:
  `tasksById.values.filter { !it.finished && it.inActiveConversation() }`
  → `stopRequested = true; runner?.stop()` for each, plus `stopReplies()`.

A correct per-task cancel already exists and is used by the desk's
`cancel_task` tool: `ChatModels.kt:1333-1338` (`DeskTaskPort.cancel`) and
`channelStop(runId)` at `ChatModels.kt:3043-3046` — both stop only the
session with the given `taskId`.

Note this only bites when 2+ workers run concurrently in one conversation.
That is reachable today: the desk can `dispatch_task` repeatedly, and the
in-chat direct fallback (`awaitServiceClaim`, `ChatModels.kt:2303-2335`)
runs a second task in-process when the service refuses it
(`AlreadyRunningInConversation` from `TaskCenter.tryStart`,
`core/run/TaskRegistry.kt:69-72`).

## Fix

1. Add `ChatState.stopTask(taskId: String)` (or reuse the
   `DeskTaskPort.cancel` body): stop only `tasksById[taskId]`
   (`stopRequested = true; runner?.stop()`), then `refreshBusy()`.
   Map card → session: `TaskCard.id` is the card id; the session is found
   via `session.cardId == card.id` (see `reduceTask` / `named()` at
   `ChatModels.kt:1305-1309` for the existing lookup pattern).
2. Wire `DeskTaskCardView.onStop` and `DeskPill.onStop`
   (`ChatScreen.kt:358, 434`) to `stopTask(card.id)` instead of `state.stop()`.
3. Keep `state.stop()` (stop-all) for the composer Stop button
   (`ChatComposer.kt:536`) and any other intentionally global stop —
   do not change its behavior.
4. Consider the same audit for `stopEverything()` (`ChatModels.kt:2971`)
   callers: app-quit only, keep as-is.

## Verification

- Repro steps: dispatch two tasks in one chat (e.g. ask for two jobs;
  if the second queues instead of running, note that — the bug needs two
  live cards). Tap Stop on one card.
- Expected after fix: tapped card → Cancelled; other card keeps running
  and finishes normally; composer Stop still stops all.
- Existing tests to check/run: `app/src/test/.../chat/` (card/stop
  reduction), `core` frontdesk `DeskToolExecutor` cancel tests.
- Build/verify per `agents.md`: push → GitHub Actions
  `.github/workflows/build.yml` (`:app:assembleDebug`), install
  `shiina-debug-apk` on `192.168.43.1:5555`, re-run repro on device.
  No local Gradle.

## Open question for the fixer

Confirm on device which path produced the second concurrent worker
(service-claimed vs direct fallback) — if the service path is taken,
the card Stop may also need `TaskService.cancel(runKey)` with the
session's run key, not just `runner.stop()`. Check
`TaskService.kt` `ACTION_CANCEL` handling (`TaskRunControl`) before
assuming the in-process stop is sufficient for service-owned runs.
