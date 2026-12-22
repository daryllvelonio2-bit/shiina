# Plan: Luna-style memory for Shiina (SQLite store, Luna semantics)

Status: SHIPPED (2026-12-22, P0–P7 in-tree). P8 notes below.
Storage revised 2026-12-22 per user decision: SQLite instead of Markdown files.
Repo `~/Documents/GitHub/shiina`. Builds on `docs/design-worker-sessions.md`.

## 1. Goal

Replace Shiina's encrypted whole-file memory blob with Luna's **model**,
stored in SQLite (one `memory.db` file; rows = records, folders = scopes):

- **Canonical storage is a SQLite database** (`filesDir/memory/memory.db`)
  the user can open in any SQLite browser; one row per memory/saver record
  with Luna's trimmed frontmatter fields as columns. Folders are **scopes**:
  `global` (all sessions) and `sessions/<conversationId>` (follows that
  session). No whole-file rewrites — writes touch one row.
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
- **RAM-light by construction** (§9): SQLite pages from disk (OS page
  cache), in-RAM only a metadata index (id/topic/object/active/pending) —
  bodies are read on demand; injection is capped; writes touch one row.
  The DB never loads itself into RAM.

## 2. Luna spec being ported (minimal phone subset)

From `rust-agent-harness`: `docs/MEMORY_STORE.md`, `docs/MEMORY_SAVER_PLAN.md`,
`crates/harness-memory/src/{store,saver,tools}.rs`, live `~/.luna/memory`.

| Luna piece | Port? | Phone adaptation |
|---|---|---|
| One record per memory item, fields `id, domain, topic, subject, predicate, object, category, confidence, created_at, updated_at, is_active, superseded_by, name, path` | **Yes, trimmed (§4)** | Fields become SQLite columns; drop miner-only fields (`chunk_index`, `line_start/end`, `entities`, `body_hash`) |
| Atomic writes, single-writer lock | Yes | SQLite transactions + WAL; one `MemoryDb` lock in-process |
| L0 `identity.md` always injected | Yes | `identity` row / `identity.md` sidecar, user-editable in Memory page |
| L1 essential: ≤15 records / 3,200 chars / 200 per record, fenced with stored-memory notice | Yes | Same caps; fenced (injection defense) |
| L2 on-demand recall by domain/topic, ≤300 chars/record | Yes | Scope-filtered recall |
| L3 `memory_search` deep search | Yes, BM25 first | Hash vectors deferred (§9) |
| `save_memory / update_memory / forget_memory / memory_search` tools | Yes | Existing `memory_save/memory_edit/memory_search` rewired + talker tool |
| `(subject, predicate)` uniqueness, supersession | Yes | Per scope; update instead of duplicate (UNIQUE index) |
| Background saver: every 3 turns + 15 s idle debounce + `/remember`; inventory ≤200 cards/18k chars; ops `add/update/delete/merge/noop` with evidence quote + confidence; four tests (durability, actionability, evidence, novelty); apply caps 3 memory + 2 note + 6 total; conf ≥0.65; secret scan; deny/suppression | Yes, phone-sized | Inventory ≤60 cards / 6,000 chars; caps 2 ops/pass; proposals go to **pending inbox** (§7), not straight to disk |
| BM25 + 384-d `hash-fnv-v1` vectors, blend 0.6/0.4, abstention rules | BM25 now, vectors later | FTS5 BM25 built into SQLite; corpus cap ~2–5k records |
| KG triples, links/crosslinks graph, journal/events, miners, daemon/MCP, `records_cache.db` | **No** | Not needed on phone v1; the DB *is* the index (no derived cache to rebuild) |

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

## 4. Canonical record + folder layout (SQLite)

One database, `filesDir/memory/memory.db` (WAL mode). Tables:

```sql
meta(key TEXT PRIMARY KEY, value TEXT)           -- schema: 1, embedder: fts5-bm25-v1
identity(id INTEGER PRIMARY KEY CHECK (id = 1), body TEXT NOT NULL, updated_at INTEGER NOT NULL)
records(
  id            TEXT PRIMARY KEY,               -- slug(subject).slug(predicate); dupes get -2, -3
  scope         TEXT NOT NULL,                  -- 'global' or 'session:<conversationId>'
  folder        TEXT NOT NULL,                  -- user subfolder inside the scope ('' = root)
  subject       TEXT NOT NULL,
  predicate     TEXT NOT NULL,
  object        TEXT NOT NULL,                  -- short value ≤120 chars, shown in lists/L1
  category      TEXT NOT NULL,                  -- fact|user_profile|preference|procedure|workflow_rule|code_pattern
  confidence    REAL NOT NULL DEFAULT 1.0,
  pinned        INTEGER NOT NULL DEFAULT 0,
  source_type   TEXT NOT NULL,                  -- user_said|inferred|manual|saver
  quote         TEXT,                           -- verbatim evidence, ≤500 chars
  conversation_id TEXT,                         -- origin session
  body          TEXT NOT NULL,                  -- one third-person sentence ≤1,000 chars (procedures ≤200)
  created_at    INTEGER NOT NULL,               -- epoch ms
  updated_at    INTEGER NOT NULL,
  is_active     INTEGER NOT NULL DEFAULT 1,     -- 0 = soft-deleted/superseded/trash
  pending       INTEGER NOT NULL DEFAULT 0,     -- 1 = saver proposal awaiting the 3-choice gate
  superseded_by TEXT,
  replaces      TEXT,                           -- UI "was: …", as today
  tags          TEXT                            -- comma-separated tags (was: keywords)
);
CREATE UNIQUE INDEX records_active_sp ON records(scope, subject, predicate) WHERE is_active = 1 AND pending = 0;
CREATE INDEX records_scope_folder ON records(scope, folder, is_active);
CREATE VIRTUAL TABLE records_fts USING fts5(object, body, subject, predicate, tags,
  content='records', content_rowid='rowid');    -- BM25 search, kept in sync by triggers/writes
denied(scope TEXT, subject TEXT, predicate TEXT, object_hash TEXT, until_ms INTEGER,
       PRIMARY KEY (scope, subject, predicate, object_hash));
trash(scope TEXT PRIMARY KEY, deleted_at INTEGER NOT NULL);  -- session scopes, 30-day recovery
```

Rules: the row is truth; `object` is the short projection for lists/L1 (no
body reads needed for injection). One active record per
`(scope, subject, predicate)` — a re-save updates + supersedes. Timestamps
are epoch-ms integers (ISO only at display). Because the DB *is* the index,
there is no manifest/rebuild step: schema migrations are versioned `meta`
checks, and `PRAGMA integrity_check` replaces the audit walk.

**Driver seam:** `:core` is pure JVM — the store sits behind a tiny
`MemoryDb` interface (`query/update/insert/delete/transaction`) with two
implementations: JDBC `sqlite-jdbc` on JVM (already a test dependency,
promoted to `implementation` for `:core` tests/tooling only) and Android's
built-in `SQLiteOpenHelper`/`SQLiteDatabase` in `:app` (framework-provided,
no new APK dependency, no Room/KSP). The `:app` implementation is the one
shipped; tests run against real SQLite via JDBC.

## 5. Scopes, folders, move/paste (session picker integration)

Concepts: a **memory folder** = the `global` scope, a `sessions/<id>`
scope, or any user subfolder (`folder` column) inside those. Folders are
logical (rows where `folder = '<path>'`); transfer = one `UPDATE` per row.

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
- **Move = cut:** sets the in-process memory clipboard (record id or folder
  scope+path); **Paste** = one `UPDATE` (scope/folder changed, id collision
  at target → `<id>-copy-<n>` + provenance kept, index is the DB itself).
- Clipboard is in-memory v1 (survives navigation, not process death);
  pasting after restart is not offered. Folder delete cascades with
  confirm (soft-delete: `is_active = 0`); session delete moves its scope
  to `trash` (30 days, then purge).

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
  `denied` table (cap 200 rows/scope, 30-day expiry). Saver/tools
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
| Talker (front desk), every turn via `deskBackground` | L0 `identity` head (≤600 chars) + L1 essential: global+current-session top ≤15 (pinned, profile/workflow first, then recency; ≤200 chars each) ≈ ≤800 tok |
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
| Search | SQLite **FTS5** BM25 (`records_fts`), kept in sync on write; no rebuild step exists (the DB is the index). Vectors deferred (384-d = 1.5 KB/record) unless BM25 proves weak. |
| Injection | L0+L1 ≤ ~1,000 tok/turn always; L2 ≤800. Old 32k full injection deleted. |
| Writes | One row `INSERT`/`UPDATE` in a transaction; no whole-store rewrite/encryption pass. FTS5 sync is automatic. |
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
  `profile.bin` → `identity` row. Legacy blob left untouched as backup;
  new writes go only to SQLite. Report counts in Memory page banner.
- Settings (Memory page): master memory switch (existing semantics),
  `Ask before saving` (default on), `Auto-remember important details`
  (saver on/off, default on), existing inference-allowed switch kept.
- `memory.bin` write path removed in final phase; loader retained for
  migration only.

## 11. Decisions (defaults chosen — confirm or change)

1. **Unencrypted SQLite** in app-private `filesDir/memory/memory.db`
   (openable in any SQLite browser; not encrypted — RAM/CPU win, human
   visibility as requested; excluded from backup). Secret-scan refuses
   credential-shaped saves. Alternative: SQLCipher (adds a native dep,
   not human-readable).
2. **Prompt on every model-initiated save**, including explicit
   “remember …” (scope choice, Deny present). Manual UI writes exempt.
3. **Auto-saver never writes directly** — pending inbox with the same
   3 choices per item.
4. **Deny suppresses** the same (subject,predicate,object) for 30 days;
   visible/clearable in Memory page.
5. **Session delete** moves its memory scope to `trash` (soft-delete,
   30 days), recoverable from Memory page.
6. **Global subfolders** fixed four (`user/workflow/procedures/projects`)
   + user-created subfolders anywhere.

## 12. Phased build (little by little, CI-green every phase)

- **P0 — Plan (this doc).** Acceptance: user approves defaults (§11).
- **P1 — Core SQLite store (unused yet).** `MemoryDb` driver seam (JDBC on
  JVM, framework SQLite in `:app`), record model, folder/scope layout,
  atomic single-row writes, FTS5 BM25 search, L0/L1 builders, secret scan.
  Tests: round-trip, layout, caps, fence.
- **P2 — Facade + migration.** `MemoryRuntime` projection over new store
  (Memory page unchanged), one-time importer from `memory.bin` +
  `profile.bin`→`identity` row, banner. Tests: migration fixture.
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
- **P7 — Search hardening.** FTS5 query tuning, abstention, excerpt
  redaction; vectors only if needed (separate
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

## Shipped (P0-P7)

- P1: `MemoryStoreDb` SQLite store (records/denied/trash/identity tables,
  FTS5 BM25, metadata-only RAM index, L0/L1/L2 layers, SecretScan).
- P2: `SqliteMemoryPersistence` backend under the existing `MemoryStore`
  API; one-time migration from `memory.bin`/`profile.bin` (blobs left as
  backup). `AndroidMemoryDb` over framework SQLite (no Room/driver dep).
- P3: gated writes — `memory_save` asks 3 choices (session/global/deny,
  no-answer = deny) and writes scoped rows; talker `remember_memory`
  shows a pending-save card; deny fingerprints (30d); read-only runs
  stripped of `memory_save`.
- P4: scoped injection — talker L0+L1, tasks L0+L1+L2 (Global + thread
  session), `layer1WithIds` for used-reporting; profile prefix dropped.
- P5: folder UI — `Route.MemoryFolder`, drawer memory strip, long-press
  Memory section, cut/paste clipboard, session picker.
- P6: background saver (`MemorySaver`: Luna prompt, evidence/secret/caps)
  → pending inbox with 3-choice approval; extractor direct-writes retired.
- P7: search abstention (coverage rules), per-entity shaping, redacted
  excerpts; 2k-record perf fixture; RAM is metadata-only by construction.

P8 remaining (safe follow-ups, not required for correctness):
- `EncryptedMemoryFile` write path is now migration-only in practice
  (loader kept); delete `settings/MemoryStore.kt` (dead, comments only);
  `MemoryContext.Mode.Auto` full injection is unreachable from
  `prepareOpening` but still referenced by tests/legacy tool paths.
