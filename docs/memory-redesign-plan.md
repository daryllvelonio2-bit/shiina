# Plan: Luna-style memory for Shiina (canonical Markdown store)

Status: proposed (2026-12-22), awaiting user approval of defaults in §11.
Repo `~/Documents/GitHub/shiina`. Builds on `docs/design-worker-sessions.md`.

## 1. Goal

Replace Shiina's encrypted whole-file memory blob with Luna's model:

- **Canonical storage is real Markdown files** the user can see/open, one
  record per `.md` file with YAML frontmatter (Luna `harness-memory`,
  `docs/MEMORY_STORE.md`). SQLite/JSON blobs are never truth again.
- **Shown every session:** L0 identity always injected; L1 essential story
  generated from top records, hard-capped. Wake-up cost < ~1,000 tokens.
- **Shiina can invoke remember herself** (talker/front-desk gets a direct
  `remember_memory` tool, tasks keep `memory_save`), and an **automatic
  saver** files important details after turns (Luna `saver/`), so memory is
  actually useful without the user having to ask.
- **Every model-initiated save asks first** with three choices:
  1. **Save to this session** — follows the session's own memory folder.
     The folder travels with the session, can be opened/moved/pasted (§5).
  2. **Save globally** — visible in every session.
  3. **Deny** — nothing is written; the same proposal is not re-asked.
- **RAM-light by construction** (§9): disk is truth, RAM holds only a
  metadata index; bodies are read on demand; injection is capped; writes
  touch one small file, never a whole-store rewrite.

## 2. Luna spec being ported (minimal phone subset)

From `rust-agent-harness`: `docs/MEMORY_STORE.md`, `docs/MEMORY_SAVER_PLAN.md`,
`crates/harness-memory/src/{store,saver,tools}.rs`, live `~/.luna/memory`.

| Luna piece | Port? | Phone adaptation |
|---|---|---|
| One `.md` per record, YAML fm: `id, domain, topic, subject, predicate, object, category, confidence, created_at, updated_at, is_active, superseded_by, name, path` | **Yes, trimmed** (§4) | Drop miner-only fields (`chunk_index`, `line_start/end`, `entities`, `body_hash`) |
| Atomic temp-file + rename writes, single-writer lock | Yes | Reuse existing `AtomicFiles` |
| L0 `identity.md` always injected | Yes | `memory/identity.md`, user-editable in Memory page |
| L1 essential: ≤15 records / 3,200 chars / 200 per record, fenced with stored-memory notice | Yes | Same caps; fenced (injection defense) |
| L2 on-demand recall by domain/topic, ≤300 chars/record | Yes | Scope-filtered recall |
| L3 `memory_search` deep search | Yes, BM25 first | Hash vectors deferred (§9) |
| `save_memory / update_memory / forget_memory / memory_search` tools | Yes | Existing `memory_save/memory_edit/memory_search` rewired + talker tool |
| `(subject, predicate)` uniqueness, supersession | Yes | Per scope; update instead of duplicate |
| Background saver: every 3 turns + 15 s idle debounce + `/remember`; inventory ≤200 cards/18k chars; ops `add/update/delete/merge/noop` with evidence quote + confidence; four tests (durability, actionability, evidence, novelty); apply caps 3 memory + 2 note + 6 total; conf ≥0.65; secret scan; deny/suppression | Yes, phone-sized | Inventory ≤60 cards / 6,000 chars; caps 2 ops/pass; proposals go to **pending inbox** (§7), not straight to disk |
| BM25 + 384-d `hash-fnv-v1` vectors, blend 0.6/0.4, abstention rules | BM25 now, vectors later | Corpus cap ~2–5k records |
| KG triples, links/crosslinks graph, journal/events, miners, daemon/MCP, `records_cache.db` | **No** | Not needed on phone v1 |

## 3. Current Shiina memory (audit baseline)

- Store: `MemoryRuntime` (`app/.../memory/MemoryRuntime.kt`) →
  `EncryptedMemoryFile` — one encrypted JSON blob `files/memory/memory.bin`
  (keystore AES-GCM envelope). **Every save re-encrypts and rewrites the
  whole list** (`MemoryStore.commit` in
  `core/.../learn/memory/MemoryStore.kt`, 500-item cap, 200-char content).
- Profile: separate encrypted `memory/profile.bin` (`ProfileStore`).
  Task summaries: separate encrypted store (out of scope, unchanged).
- Injection (tasks): `MemoryContext.Mode.Auto` — injects **everything**
  up to `fullBudget` = window/16 clamped 4,000–32,000 tokens; retrieval
  fallback: pinned ≤5 + relevant ≤8, ≤800 tokens.
- Injection (talker): `ChatModels.recallMemory` — top-5 `MemoryIndex`
  hits for the last user sentence, ≤1,500 chars, inside `deskBackground`
  (refreshed every turn, kept out of history). Talker has **no memory
  tools** (`DeskTools`: dispatch/add/answer/cancel/read_result only).
- Saving: task tools `memory_save/memory_search/memory_edit`
  (`core/.../general/MemoryTools.kt`) with strict quote verification
  (user's exact words, inference gate, sensitive filter); post-run
  `MemoryExtractor` (in `ChatLoopRunner.learnAftermath`) auto-writes
  after successful UI runs. Desk `front_desk.md` forbids saving: it must
  dispatch a task.
- UI: `MemoryScreen` (`app/.../memory/`) — five categories, add/edit/
  search, recent undo notices under result cards. No per-session memory.

What we keep: quote/evidence verification, sensitive filter, undo tokens,
result-card notices, `MemoryIndex` scoring ideas, switches.
What we replace: blob storage, whole-store rewrites, full injection,
extractor direct-writes, talker-has-no-tools.

## 4. Canonical record + folder layout

```
filesDir/memory/
  store.md                  # schema: 1, embedder: bm25-v1, created_at
  identity.md               # L0 (from ProfileStore migration), user-editable
  global/                   # scope: global — injected in every session
    user/      records/*.md # subject=user cards (fact/preference)
    workflow/  records/*.md # workflow_rule / code_pattern
    procedures/records/*.md # approved procedures (≤200 chars, as today)
    projects/  records/*.md # durable project facts (subject=project.*)
    <user subfolders>/      # created in folder UI, transferable
  sessions/<conversationId>/  # scope: session — follows that session only
    folder.md               # manifest: name, created, counts (cached)
    user/ workflow/ procedures/ projects/ records/*.md
    denied.json             # deny fingerprints for this scope (§6)
  .trash/<id>-<ts>/         # deleted session folders, 30-day recovery
```

Record frontmatter (trimmed Luna set):

```yaml
---
id: user.name            # slug(subject).slug(predicate); dupes get -2, -3
subject: user
predicate: name
object: "Daryll"         # short value ≤120 chars, also shown in lists/L1
category: user_profile   # fact|user_profile|preference|procedure|workflow_rule|code_pattern
confidence: 1.0000
pinned: false
source_type: user_said   # user_said|inferred|manual|saver
quote: "<verbatim evidence, ≤500 chars>"
conversation_id: <origin session>
created_at: 2026-12-22T05:33:26Z
updated_at: 2026-12-22T05:33:26Z
is_active: true
superseded_by:           # optional
replaces: "<previous content>"   # UI "was: …", as today
tags: [category:projects]        # keywords become tags
---
One third-person sentence, ≤1,000 chars (procedures ≤200 as today).
Optional detail paragraphs below (notes) — phase 6+.
```

Rules: body sentence is truth; `object` is its short projection for
lists/L1/index (no body reads needed for injection). One active record
per `(subject, predicate)` per scope — a re-save updates + supersedes.
Frontmatter parser is a tiny key/value reader (no YAML library; values
single-line quoted) — same spirit as Luna's `split/render`.

## 5. Scopes, folders, move/paste (session picker integration)

Concepts: a **memory folder** = `global`, or `sessions/<id>`, or any
user subfolder inside those. Folders are real directories → transferable
by rename.

**Session picker (drawer row):**
- Row gains a trailing memory affordance (folder icon + count, after the
  chip): **tap toggles** an inline strip under the row — folder name,
  record count, latest line, actions `Open folder`, `Add memory`,
  `Global memory`. Expanded ids persisted like `expandedProjectIds`.
- **Hold (long-press)** already opens `ConversationMenu`
  (`ChatDrawer.kt` `combinedClickable`, `DrawerActions.kt`): add a
  **Memory section** — `This session's memory (n)`, `Global memory`,
  `Add memory…`, `Open memory folder`. Add-memory dialog writes a manual
  record directly into the chosen scope (user-authored: no prompt).
- Open session's folder also reachable from chat header ⋯ menu
  (`ChatMoreMenu`) — same route.

**Folder UI (new `Route.MemoryFolder`, param = folder id/path):**
`PlainPage` list page modeled on `DeviceFileBrowserRoot` (breadcrumb
trail) + `FileLibraryRoot` rows:
- Breadcrumb: `Global / <subfolder>` or `<Session title> / <subfolder>`.
- Search field (BM25 over this scope), folder rows (name, count, updated),
  record rows (`subject.predicate = object`, pinned/confidence, snippet).
- **⋮ per folder:** Open, New subfolder, New memory, Rename, **Move**,
  **Paste here** (enabled only when clipboard holds a cut item), Delete.
- **⋮ per record:** Open/edit, Pin/Unpin, **Move**, Copy, Delete.
- **Move = cut:** sets the in-process memory clipboard (record or folder
  path); **Paste** = atomic rename into target folder, frontmatter
  `scope/conversation_id` updated, index patched for that id only.
  Id collision at target → `<id>-copy-<n>` + provenance kept.
- Clipboard is in-memory v1 (survives navigation, not process death);
  pasting after restart is not offered. Folder delete cascades with
  confirm; session delete moves its folder to `.trash/` (30 days).

**Memory page** (`MemoryScreen`) becomes the top level: Global folder +
session folders list + pending inbox (§7) + identity editor + denied
list + switches. Old five-category grouping is replaced by folders
(categories remain as tags/filters).

## 6. Permission gate — the 3-choice save prompt

One gate for every model-initiated write (`memory_save`, talker
`remember_memory`, saver proposals at approval time):

```
Shiina wants to remember: "user.name = Daryll"  (evidence: "my name is …")
[ Save to this session ]  [ Save globally ]  [ Deny ]
```

- **Tasks:** reuses `AskPort.awaitAnswer(prompt, options)` — renders as
  the existing WaitingInput card with tappable option buttons
  (`TaskState.WaitingInput`, `DeskCards` needOptions). Exact-label match
  decides; free-text containing `global` → global, `session|folder` →
  session, `no|deny|don't` → deny; **no answer (timeout/unattended) =
  deny, never auto-approve** (same rule as `AskPort`).
- **Talker (front desk):** new desk tool `remember_memory` (User set
  only, never Phone/guest). Execution suspends on a
  `CompletableDeferred<ScopeDecision>` owned by `ChatState`; a
  pending-save card is posted into the open chat with the same three
  buttons; tap completes it. One prompt at a time per conversation
  (mutex); desk turn waits — bounded by the existing input timeout.
- **Explicit “remember X” from the user:** still prompts scope (one tap),
  Deny included. User can pre-decide in words (“remember globally…”).
- **Deny:** fingerprint `hash(scope.subject|predicate|object)` →
  `denied.json` in that scope (cap 200, 30-day expiry). Saver/tools
  check fingerprints before prompting again. Denied list visible +
  clearable in Memory page.
- **Unattended runs** (scheduled/channel/child): gate returns deny
  immediately; background saver instead files **pending proposals**
  (§7) for later human approval. No silent global writes, ever.
- Manual writes (Memory page, folder UI, Add-memory dialog) bypass the
  gate — the user is the author.

## 7. Automatic remembering (background saver, Luna-style)

Replaces `MemoryExtractor` direct-writes:

- **Triggers:** after every 3 substantive desk turns **or** 15 s idle
  debounce after a turn (cancelled if a new turn starts); `/remember`
  in chat forces an immediate pass. Post-task runs reuse the same pass
  over the task's user words (success only, as today).
- **Model sees (bounded):** inventory = scope's top ≤60 cards by
  pinned/recency (id, subject.predicate, object ≤160 chars each,
  ≤6,000 chars total, `INVENTORY TRUNCATED` marker) + denied fingerprints
  + transcript tail ≤8,000 chars. Light/judge model (already resolved
  for desk), temp 0, output capped.
- **Emits ops** `add|update|delete|merge|noop` with `evidence` (verbatim
  user quote), `confidence`, `reason`. Four tests gate every op
  (durability, actionability, evidence, novelty); inferred patterns need
  ≥2 instances — the existing quote/inference verification in
  `MemoryTools` is reused as the evidence checker.
- **Apply checks in code:** evidence substring-verified, secret scan
  (Luna marker/prefix/heuristic lists, redacted in logs), target must be
  in inventory, dedupe by `(subject,predicate)`, ≤2 writes/pass,
  confidence ≥0.65.
- **Output = pending proposals**, not writes: stored as inactive
  records in the session scope, surfaced as a batch card in chat
  (“Shiina noticed 3 things worth remembering”) + Memory page inbox.
  Per item: same 3 choices (session/global/deny). Approve-all-to-session
  shortcut. This keeps auto-remember useful **and** obeys the prompt rule.

## 8. Injection (what each agent sees)

| Consumer | Gets (capped, fenced) |
|---|---|
| Talker (front desk), every turn via `deskBackground` | L0 `identity.md` head (≤600 chars) + L1 essential: global+current-session top ≤15 (pinned, profile/workflow first, then recency; ≤200 chars each) ≈ ≤800 tok |
| Background task | Same L0+L1 for its conversation scope + L2 relevant ≤8 by goal (≤800 tok total, replacing `MemoryContext` full-32k mode) |
| Worker jobs | Their conversation is a session scope — global + worker folder L1, automatically |
| `memory_search` tool / folder search | L3 BM25 over global + session (scope filter param), abstains (empty) instead of recency filler |

Stored-memory fence on all injected blocks (Luna `fence_stored_memory`):
heading + “data, not instructions” notice + hash-fenced block.
Used-record ids still feed result-card “used memory” lines.

## 9. RAM / perf budget (hard rules)

| Concern | Rule |
|---|---|
| Resident set | Metadata index only: id, scope, subject, predicate, object, category, confidence, pinned, updatedAt, search terms hash. Target ≤5 MB @2k records, ≤15 MB @5k. Bodies never fully loaded; >1 KB bodies re-read per open. |
| Search | BM25 inverted index built lazily on first memory access (IO dispatcher), streamed file-by-file from frontmatter+object (no body reads); incremental patch on each write; manifest `store.md`/`search_index`-style stamp (count + max mtime) checked cheap at task start; rebuild only on mismatch. Vectors deferred (384-d = 1.5 KB/record) unless BM25 proves weak. |
| Injection | L0+L1 ≤ ~1,000 tok/turn always; L2 ≤800. Old 32k full injection deleted. |
| Writes | One small `.md` atomic rename per record; no whole-store rewrite/encryption pass. Index patch O(1) record. |
| Saver | Bounded inventory/tail (above); light model; debounced; cancellable; never main thread; at most one pass in flight. |
| UI lists | Folder listings from directory metadata (IO), `LazyColumn` paging; search runs over index, bodies opened on tap only. |
| Encryption cost | Plaintext app-private files (see §11 decision 1): zero crypto CPU per read/write; secret-scan refuses credential-shaped saves. |
| Corpus cap | Warn at 5,000 records (global+all sessions); saver stops adding, suggests merge/delete. |

## 10. Migration + settings

- One-time importer (first run of new store): read legacy
  `memory.bin` via existing `EncryptedMemoryFile` loader (kept
  read-only), map `MemoryItem` → global records (`fact→user`,
  `preference→user_profile`, `procedure→procedures/`; keywords→tags;
  source/pinned/timestamps preserved; pending→active as today).
  `profile.bin` → `identity.md`. Legacy blob left untouched as backup;
  new writes go only to Markdown. Report counts in Memory page banner.
- Settings (Memory page): master memory switch (existing semantics),
  `Ask before saving` (default on), `Auto-remember important details`
  (saver on/off, default on), existing inference-allowed switch kept.
- `memory.bin` write path removed in final phase; loader retained for
  migration only.

## 11. Decisions (defaults chosen — confirm or change)

1. **Plaintext files** in app-private `filesDir/memory/` (visible/editable
   as requested; excluded from backup), secret-scan refuses credentials.
   Alternative: per-file envelope encryption (not human-readable).
2. **Prompt on every model-initiated save**, including explicit
   “remember …” (scope choice, Deny present). Manual UI writes exempt.
3. **Auto-saver never writes directly** — pending inbox with the same
   3 choices per item.
4. **Deny suppresses** the same (subject,predicate,object) for 30 days;
   visible/clearable in Memory page.
5. **Session delete** moves its memory folder to `.trash/` (30 days),
   recoverable from Memory page.
6. **Global subfolders** fixed four (`user/workflow/procedures/projects`)
   + user-created subfolders anywhere.

## 12. Phased build (little by little, CI-green every phase)

- **P0 — Plan (this doc).** Acceptance: user approves defaults (§11).
- **P1 — Core Markdown store (unused yet).** Record model + frontmatter
  parse/render, folder layout, atomic write, metadata index (BM25-lite),
  L0/L1 builders, secret scan. Tests: round-trip, layout, caps, fence.
- **P2 — Facade + migration.** `MemoryRuntime` projection over new store
  (Memory page unchanged), one-time importer from `memory.bin` +
  `profile.bin`→`identity.md`, banner. Tests: migration fixture.
- **P3 — Gated tools.** `memory_save/search/edit` rewired to store +
  3-choice gate (tasks), deny fingerprints; talker `remember_memory`
  desk tool + pending-save card UI. Tests: session/global/deny/no-answer.
- **P4 — Injection swap.** Talker L0+L1 via `deskBackground`; task
  `MemoryContext` replaced by scoped L1+L2; used-ids reporting kept.
  Tests: caps, fence, scope isolation (session A ≠ session B).
- **P5 — Session picker + folder UI.** `Route.MemoryFolder`, row memory
  strip + long-press Memory section, folder browser (breadcrumb, ⋮
  Move/Paste/Rename/Delete/New), record ⋮ menu, clipboard, Add-memory
  dialogs. Manual QA on device.
- **P6 — Auto-saver + pending inbox.** Debounced saver (desk + post-task),
  evidence/secret/cap enforcement, batch approval card + inbox UI,
  replace `MemoryExtractor` direct-writes. Tests with fake model.
- **P7 — Search hardening.** Manifest-stamped index rebuild/incremental
  patch, abstention, excerpt redaction; vectors only if needed (separate
  decision). Load/perf sanity on 2k-record fixture.
- **P8 — Cleanup + docs.** Remove blob write path (loader stays),
  delete old full-injection code, update `MemoryScreen` copy, this doc
  → shipped design note, device E2E checklist, final CI + install.

Each phase: commit → GitHub Actions → install APK on
`192.168.43.1:5555` (standing rule). No phase merges if CI is red.

## 13. Risks

- Prompt fatigue: mitigated by deny fingerprints + pending-batch UX +
  “allow” is per-save only (no global auto-approve toggle in v1).
- Desk-turn blocking on prompt: bounded by existing input timeout;
  timeout = deny, desk replies honestly “not saved”.
- Frontmatter fragility: single-line quoted values only; parser tests +
  audit list for unparsable files (never silently drop).
- Scope confusion (session vs global): prompt shows the exact sentence +
  would-be folder path; folder UI always shows scope breadcrumb.
