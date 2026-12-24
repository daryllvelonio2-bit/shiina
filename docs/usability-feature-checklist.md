# Shiina usability feature checklist (audit, 2026-12-23)

Inventory only — no UI changes in this pass. Later simplification passes
work from this list top-down. Paths are relative to
`app/src/main/java/com/example/shiina/` unless noted. Every section names
its route/screen plus the file/composable evidence behind the claim.

Memory (#45/#46) storage wording: the live store is plaintext SQLite
at `memory/memory.db` inside the backup-excluded `memory/` directory
(`backup_rules.xml` + `data_extraction_rules.xml` exclude `file/memory`
and the legacy root-level `memory.db*` from both cloud backup and
device transfer; the sealed blobs beside it are AES-GCM). The page
footer says only "excluded from cloud backup" — honest for live
records, which never enter cloud backup or D2D transfer.

Audited: 108 features · Simplifiable: 68 · Already minimal: 40

## Coverage note

Source lists enumerated and cross-checked against the code:

- `Route` enum (`ShiinaApp.kt`): **54 entries**, every one of which has a
  `Route.X ->` mount in the same file (verified: no entry lacks a mount).
  `PLAIN_ROUTES` covers 50 of 54 (exceptions: `Chat`, `Welcome`,
  `ModelSetup`, `ConnectAi`).
- `Feature.all` (`settings/FeaturePages.kt` `object Feature`): **49 keys**,
  and `FeaturePage` has exactly 49 unique `Feature.X ->` branches — an
  exact match (no key without a branch, no branch outside `all`). The file
  also defines 4 non-`Feature` copy constants (`PhoneSetupCopyShizuku*`,
  used by `ShizukuPage`), excluded from the 49.
- Settings destinations (`settings2/SettingsDestinationIndex.kt`):
  **29 `SettingsPage` entries**, all with a real host target
  (`hostTarget()`); several pages alias onto one screen (WeChat/Telegram/
  Discord/Slack → Messaging channels; CapsuleEntries → Floating capsule;
  Sandbox → Runtime; Recommendations → Saved Tasks). `SettingsRoute`
  (`settings/SettingsScreens.kt`) has 10 entries.
- Drawer (`chat/ChatDrawer.kt`): **11 nav keys** — 6 main
  (`connect`, `channels`, `browser`, `saved`, `workers`, `plans`) + 5 under
  More (`files`, `mini`, `calls`, `teach`, `companion`); the `onNav` key map
  in `ShiinaApp.kt` resolves all 11.
- Agent commands (`chat/UiCommands.kt`, `tools/shiina-open-commands.txt`):
  the text file lists **245 lines**, but the resolver also accepts 9 action
  commands (`new_chat`, `send`, `stop`, `open_drawer`, `close_drawer`,
  `toggle_drawer`, `fill_draft`, `send_in`, `status`) that are absent from
  the file (grep count 0) — the file is stale relative to `allCommands()`.
- Surfaces with no `Route` (traced in place): chat composer sheets, drawer
  conversation menu, message long-press menu, browser sheets, capsule
  overlay, assist panel, quit prompt, export dialogs.

Dead/duplicate mounts found during the trace (evidence in the sections):
`OutgoingCallRoot` (`calls/OutgoingCallRoot.kt:101`) has no call site;
`settings2/AboutRoot.kt`,
`settings2/LanguageRoot.kt`, `settings2/AppAccessRoot.kt` and
`settings2/SettingsHomeRoot.kt` have no call sites; `Route.Calls` (canonical) and
`Route.CallSettings` (kept legacy alias, #38) both mount the one
`CallSettingsRoot` page — same callbacks, no second copy.

Not fully traced: the export dialog chain (`exporting/`) and
`CallHistoryRoot`/`ReleasesPage` internals were identified by
route/composable/file evidence but not read line-by-line; their sections
say so. Everything else below was read at the composable/string level.

## Ranked Top simplification candidates

1. **Plans manual form** (#14) — ~15-field manual editor next to a 1-line
   "Ask Shiina" path.
2. **Vendor (add-provider) form** (#51) — preset chips + Base URL + key +
   nickname + typed-model fallback, three different save paths.
3. **New outgoing AI call dead-end** (#43) — the Dial tab's main row is
   inert (`chevron = false`, no action) and `OutgoingCallRoot` is unmounted.
4. **Models hub vs "All model settings" duplication** (#47, #54) — role
   picking exists in three places (hub rows, `RolePickerPage`, parity page).
5. **Voice setup spread** (#30–#33) — hub + speech input + read aloud +
   voice services re-ask endpoint/model/key in overlapping forms.
6. **Memory root flows** (#45) — add/edit, category picker, pending-inbox
   approval, auto-saved review and clear-all share one crowded page.
7. **Messaging channels editor** (#97) — credentials, connect toggle,
   pairing, test and owner delivery all gate each other in one form.
8. **Connect-from-computer cluster** (#84, #103, #105) — computer access,
   CLI companion and "Use from other AIs" repeat token/server/status jobs.
9. **Teach two modes** (#26) — demonstration capture and write-it-down are
   two full flows for the same "teach a skill" job.

## Already minimal (leave alone)

Sections whose main job is already one step, or read-only/single-purpose
with no safe collapse: #1 Welcome, #4 Permissions setup, #10 How it went,
#11 Sources, #15 Workers list, #19 File viewer, #34 Voice
catalog, #35 Voice packs, #37 Voice call, #39 Call persona, #40 Call
templates, #41 Call audio check, #42 Call history, #44 Assist panel,
#52 Free download, #55 Recommendations, #59 Generate image,
#60 Generate video, #64 Advanced hub, #66 Language picker, #68 Permission
explainer, #73 Self-check, #77 Persona, #78 Network proxy, #79 Operating
pace, #83 Capsule overlay, #88 Run records, #89 Keep-alive,
#93 Skip splash ads, #96 Root, #101 Update,
#100 Release notes, #106 Computer task log,
#107 Shared chrome, #108 Quit prompt. (36 sections.)

## Onboarding

- [x] 1. Welcome — `Route.Welcome` → `WelcomePage` (`setup/Onboarding.kt`)
  - Purpose: explain value and enter first-run setup.
  - Current flow: feature list, one primary "Get started" button, "Skip setup" text link.
  - Friction: none found; dots promise steps 2–4 and the wizard delivers them.
  - 1-step candidate: already minimal — leave alone; the main job is a single tap and skipping is one tap.
  - Risk/decision needed: none.
  - Priority: Low — nothing to collapse.

- [x] 2. Model setup — `Route.ModelSetup` → `ModelSetupPage` (`setup/Onboarding.kt`)
  - Purpose: connect a first provider and pick the main model.
  - Current flow: "Providers" row → full providers flow → back; role card appears only after a provider exists; "Next" disabled until a main model is picked; "Later" and "Skip setup" both exit.
  - Friction: navigate-away-and-back to add a provider; two exit labels ("Later", "Skip setup") for one action; disabled "Next" with no stated reason on-screen beyond helper text.
  - 1-step candidate: inline the add-provider entry (or a "not set — tap to add" row) so provider + main model finish without leaving the step; keep one exit label.
  - Risk/decision needed: letting users in with no model is deliberate (chat warns later) — preserve the "Later" escape.
  - Priority: High — this is the first-run gate; every new user pays the detour.

- [x] 3. Phone setup — `Route.PhoneSetup` → `PhoneSetupWizard` (`setup/PhoneSetupFlow.kt`, hosted by `PhoneSetupPage`)
  - Purpose: enable developer options, USB/wireless debugging, pairing and accessibility.
  - Current flow: polled step badges; "Pair with a code" (code + port fields, "Pair"), "Connect automatically" (port field, "Connect"), USB-start card, troubleshooting sheet, "Skip this step"/"Start using Shiina".
  - Friction: two credential inputs (pairing code, connect port) plus copy-pasted `adb` commands; several steps duplicate the status cards on Phone control and Computer access (#69, #84); failure text is the only guidance.
  - 1-step candidate: one "Connect" action per transport with the code/port fields collapsed into a single optional "advanced" expansion; keep per-step Skip.
  - Risk/decision needed: pairing codes are security credentials — keep them explicit, never auto-filled or shared.
  - Priority: High — longest, most failure-prone setup step.

- [x] 4. Permissions setup — `Route.PermissionsSetup` → `PermissionsSetupPage` (`setup/PermissionsSetupPage.kt`, `AccessRowUi`)
  - Purpose: grant Android permissions Shiina needs.
  - Current flow: one row per access item, each opening the system settings screen; "Start using Shiina" primary, "Skip setup" link.
  - Friction: minimal — system-owned toggles force a settings round-trip per row, but rows are direct and resumable.
  - 1-step candidate: already minimal — leave alone; Android owns these switches, so fewer steps are not honestly available.
  - Risk/decision needed: keep "Skip setup" — permissions must stay optional at first run.
  - Priority: Low — platform constraint, not app friction.

## Chat

- [x] 5. Chat screen — `Route.Chat` → `ChatScreen`/`ChatHeader`/`ChatMoreMenu` (`chat/ChatScreen.kt`)
  - Purpose: hold the conversation and surface chat-level actions.
  - Current flow: header icons (drawer, + menu); "More" menu holds New chat, Search in chat, Voice chat history, Tasks in this chat, Terminal, Voice chat settings, Export conversation; empty state shows idea chips (`EmptyIdeas.kt`); task cards from `DeskCards.kt`.
  - Friction: hidden actions — Terminal, Tasks and Export exist only inside the More menu; "Voice chat history" and "Tasks in this chat" are destinations buried two levels deep.
  - 1-step candidate: keep the menu, but promote the two destinations users hunt for (Terminal, Tasks in this chat) to header icons or the composer + sheet where task actions already live.
  - Risk/decision needed: header space is limited — product choice on which two actions earn icons.
  - Priority: Med — discoverability cost on every chat.

- [x] 6. Chat drawer — `ChatWithDrawerHost` in `Route.Chat` (`chat/ChatDrawer.kt`, `chat/DrawerActions.kt`, `chat/DrawerGlass.kt`)
  - Purpose: switch/new/search conversations, projects, archived chats, and jump to tools.
  - Current flow: 11 nav rows (main + More, persisted order + long-press reorder, `DrawerNavPrefs`); conversation list with search; projects with create/rename/env/delete; Archived view; long-press opens `ConversationMenu` — Pin/Unpin, Rename, Archive/Unarchive, Delete, Memories/New memory and project assign at top level, Branch/Resend last message/Terminal one tap deeper under "More actions".
  - Friction: menu button cluster — the three rare actions sat at the same level as Rename; the unreachable selection mode (long-press no longer enters it) still threaded `selecting`/`selectedIds` through every row and owned a dead batch bar + batch-delete dialog.
  - 1-step candidate: elected for the menu half — demote Branch/Resend/Terminal behind one "More actions" entry (same actions when tapped); the chats/tools split is already the MAIN/More nav sections, left as-is.
  - Risk/decision needed: none structural; search, pin and archive semantics preserved (same `handleAction` branches, host drag gesture and nav prefs untouched).
  - Priority: High — the drawer is the app's second home screen.
  - Done (2026-12-23, local uncommitted on main): `ConversationMenu` demotes Branch/Resend/Terminal under an inline "More actions" expansion (identical `onAction` calls when tapped); unreachable selection mode deleted (`selecting`/`selectedIds` state and params on `ConversationEntry`/`ChatSearch`/`ProjectsSection`/`ArchiveEntry`/`ArchivedBody`, the row check circle, dead `SelectBar`, dead `DeleteSelectedDialog` + `deleteSelectedConfirm`, unused `settingsAttention`/`hasProjects`/`border` import) — it was never enterable: long-press only opens the menu and `SelectBar` had no call sites. `onOpenSessionMemory` now reaches project, search and archived rows too (the handler existed but was dropped there; the memory strip now works on all row surfaces). `DrawerGlass.kt`, `ChatWithDrawerHost`'s drag host, `DrawerNavPrefs` keys/formats and `orderedDrawerKeys` untouched; no new persistence keys/formats, no core change. No build verified locally (CI-only). Deferred: splitting nav/projects/chats into separate surfaces is a product call beyond this pass; the selection-mode deletion assumes batch archive/delete stays out (single-conversation actions cover it today).

- [x] 7. Composer & + sheet — `DockedComposer`/`PlusSheet`/`MainModelSheet`/`ThinkingLevelDialog`/`ContextWindowDialog` (`chat/ChatComposer.kt`)
  - Purpose: type/dictate, attach media/tasks, pick model, thinking effort and context size for the next turn.
  - Current flow: text field, mic (slide-up-to-send voice), + button opens `PlusSheet` (photos page, saved-tasks page); model chip opens a per-chat model sheet; thinking chip opens effort levels; context dialog takes a custom token count; photo access has its own permission prompt inside the photos page.
  - Friction: button/sheet cluster — three separate chips (model, thinking, context) each open a dialog for what is conceptually one "next-turn settings" choice; the + sheet nests a second full page (photos, saved tasks); custom-token entry is a raw number field capped at 500,000.
  - 1-step candidate: one "Next turn" sheet combining model + effort + context with presets first and the custom field last; keep + for attachments only.
  - Risk/decision needed: per-chat model/effort must not disturb a running task (already stated in copy) — preserve that guard.
  - Priority: High — touched on every single turn.

- [x] 8. Message actions — `MessageLongPress` (`chat/MessageActions.kt`)  <!-- done: collapse #8; the three ambiguous re-ask entries are now one "Try again from here" menu item opening a small chooser; same ChatState calls, same guards, no ChatModels/store change. User turn: "Send again here" -> retryMessage (in-place resend, history kept); "New chat, edit first" -> branchRetryMessage (copy up to just before this message, draft prefilled, never sends; hidden while working). Assistant turn: "New chat · send again" -> regenerateMessage (copy up to just before the answered turn, asks same question at once, opens new chat; hidden while working). "Branch from here" -> branchFromMessage unchanged as its own item (copy up to and including this answer, opens it, no send). Risk/decision matched: the three differ in history rewriting (in-place vs branch+send vs branch+draft), so semantics are kept and only labels/nesting changed — blank user text hides the entry (Retry was previously shown but a silent no-op); Edit (in-place prefill incl. queued withdraw-and-edit banner), queued "Edit", Quote, Copy, Select text, Pin/Unpin, Save as task (User non-blank gate) unchanged; no new persistence keys/formats -->
  - Purpose: quote, edit, regenerate or branch from any message.
  - Current flow: long-press menu — Copy, Quote, Select text, Pin/Unpin message, Edit (user, in-place prefill; queued bubble keeps its replace-draft banner), "Try again from here" → chooser ("Send again here" / "New chat, edit first" on your message; "New chat · send again" on an answer), Branch from here (answer only), queued Edit, Save as task.
  - Friction: none remaining; the three look-alike entries are one entry (blank text hides it instead of offering a silent no-op).
  - 1-step candidate: done — one "Try again from here" with the keep-history vs branch choice named in plain words.
  - Risk/decision needed: none. The three paths were confirmed different before merging labels (in-place resend vs branch+immediate-send vs branch+draft-prefill); no branch semantics changed.
  - Priority: Med — done.

- [x] 9. Run detail — `Route.RunDetail` → `RunDetailPage` (`chat/RunDetailPage.kt`)
  - Purpose: inspect a running/finished task step-by-step and intervene.
  - Current flow: step list with screenshots, expandable step detail, steer field ("Add details for the running task"), PiP agent screen with Take over/Hand back, Tap centre, Type, Send as steer, Skip step, Stop task.
  - Friction: many controls for two jobs (watch, intervene); steer-by-typing and "Type into the focused field" are two similar text entries on one screen.
  - 1-step candidate: one primary intervention field (steer) with Take over as a single toggle; keep screenshots/step evidence as-is.
  - Risk/decision needed: manual takeover pauses the agent — keep the explicit Hand back step; do not auto-resume.
  - Priority: Med — power surface used mainly when a task stalls.

- [x] 10. How it went — `Route.HowItWent` → `HowItWentPage` (`chat/HowItWentPage.kt`)  <!-- done: 2026-12-23, local diff — CI pending, not committed; already-minimal read-only page (one route, one "More details" expansion, no inputs) simplified in place: the two duplicate outcome-tone whens (colour pair + icon) merge into one exhaustive tone table with identical mapping; two stale KDoc claims corrected (route reads runEventsFlow/runStateFlow, said renders via MarkdownText). Flow unchanged: summary card → criteria (only when recorded) → collapsed More details (model calls, check verdict, memory used) → step list with per-step expansion; Route.HowItWent mount, buildTimeline/RunTimelineModel fields (detail/output/changes/argumentLines/mediaIds/observed consumed by RunDetailPage), PlainPage/ListRow/StatusPill chrome and rememberSaveable expansion state untouched; no new persistence keys/formats. Deferred: sharing SummaryStat/DetailStat and the step/plural labels with RunDetailPage (#9) — cross-page extraction, not a page edit -->
  - Purpose: plain-language summary of a finished run (steps, model calls, memory used).
  - Current flow: read-only timeline rows, "More details" expansion; no inputs.
  - Friction: none remaining — single expansion on a read-only report; only the duplicate tone mapping and stale docs were removed.
  - 1-step candidate: done — already minimal; leave alone beyond the in-place cleanup.
  - Risk/decision needed: none.
  - Priority: Low — addressed.

- [x] 11. Sources — `SourceScreen`/`SourceList` (`chat/SourceScreen.kt`, shown from chat tool output)  <!-- done: merge #11; already-minimal read-only viewer (thumbnail list → full-screen zoom, no inputs) simplified in place by deleting the dead parallel plumbing in ChatModels.kt: `sourcesForTask`/`evidenceForTask` had zero callers (the capsule builds evidence inline in resultReport; the run page reads RunEvent.Sources directly), and `TaskCard.sourceExcerpts` + `sourceExcerptsOf` were written at every card construction but read nowhere — the run page builds its excerpts from RunEvent.Observed itself. `TaskCard.sources` kept: its only reader is ChatScreen.kt:560's pin-screen-pill "a screen existed" check, now documented as such. Flow unchanged: core AnswerSources → RunEvent.Sources on the record → capsule (ChatEvidence) opens RunDetailPage → SourceList/SourceScreen rows (place/title/step, transcript excerpt only when no pixels held, downsampled thumbnails via SourcePixelStore → pinch/drag/double-tap zoom, undecodable shows an honest message); no new persistence keys/formats, no core change -->
  - Purpose: view the screenshot evidence behind a step.
  - Current flow: thumbnail list → full-screen zoom (`SourceZoomDialog`), pinch/drag, Close; undecodable images show an honest message.
  - Friction: none remaining; view-only with one gesture model. The only duplication was dead state plumbing on the task card pointing at the same sources the run page already reads — deleted.
  - 1-step candidate: done — already minimal; leave alone beyond the in-place cleanup.
  - Risk/decision needed: none.
  - Priority: Low — addressed.

- [x] 12. Export conversation — `ReportExportMenu`/`ExportConversationSheet` (`exporting/`)  <!-- done: merge #12; one ModalBottomSheet (ExportConversationSheet) holds format chips + "Hide emails & phone numbers" toggle + live inline preview + Share as the single primary button, replacing the sequential ExportConversationDialog → ExportPreviewDialog chain (both deleted; zero callers remained — the live chat path routed to Backup, never to the dialog). Host wiring in ShiinaApp.kt (ChatScreen.kt untouched, main-agent-owned): onExportConversation and the "Export conversation" menu action now set exportSheetOpen instead of pushing Feature.BACKUP; messages come from the new ChatState.exportMessages() adapter over persisted turns (same blank-skip rule and atMs as exportMarkdown; tool steps/attachments/screenshots/model stay empty — turns carry none reliably, never invented); secretValues are the configured provider keys (primary + pools from ProviderStore.load). Guardrails kept: secrets always redacted via ExportRedactor (literal host values + credential shapes) regardless of the PII toggle, toggle adds email/phone masking only, the same redacted list feeds preview and shared file; PDF stays an honest disabled chip with its reason (no PDF library in build); share via the existing FileProvider temp file in cacheDir/exports, honest note when no provider/app resolves; ReportExportMenu untouched (zero callers retained as-is); no new persistence keys/formats, no core change -->
  - Purpose: share a conversation/report as a file.
  - Current flow: chat More menu "Export conversation" → one sheet (format, hide-PII toggle, live preview) → Share (system chooser over the FileProvider temp file).
  - Friction: none remaining in this pass — the sequential choose → preview → redact → share dialogs are one sheet; redaction stays visible (always-on secrets note + PII toggle) instead of a step to miss.
  - 1-step candidate: done — one sheet with format + redact toggle + Share as the single primary button (preview inline, same redacted content).
  - Risk/decision needed: redaction is a privacy decision — kept visible: secrets always removed (stated in the sheet), PII toggle labelled plainly; PDF remains honestly unavailable.
  - Priority: Low — addressed.

## Tasks, workers, terminal

- [x] 13. Saved tasks — `Route.SavedTasks` → `SavedTasksRoot` (`tasks/SavedTasks.kt`)
  - Purpose: reusable task templates with fill-in blanks (`{{name}}`).
  - Current flow: list (Edit/Up/Down/Run/Delete); "Add task" editor dialog (Title + Instructions + blank-name insert with validation msg); "Fill task" dialog per run; "Save as task" from chat.
  - Friction: reorder is two buttons per row (Up/Down) instead of drag; editor mixes title/instructions/blank-insertion mechanics in one dialog; Fill and Edit are near-identical forms.
  - 1-step candidate: drag reorder (the drawer already drag-reorders) and one form with an Edit/Fill mode switch.
  - Risk/decision needed: blank-name validation (1–N chars, no braces) is real — keep it in the merged form.
  - Priority: Med — daily-driver surface with small but constant friction.

- [x] 14. Plans (scheduled tasks) — `Route.Plans` → `PlansRoot` (`tasks/Plans.kt`)  <!-- done: 2026-12-23, local uncommitted diff — CI pending; (a) new-plan dialog opens on Ask Shiina (1-line prompt → schedule_task in chat) as the primary entry, manual form behind "Set it myself"; "More options" renamed "Show all fields"/"Hide fields" and stays auto-expanded when any advanced value is non-default (condition/cooldown/execution window/idle/preauthorized call/non-default zone); every field, the live preview, and the save path (editedTrigger → PlanStore.upsert → PlanScheduler.rearm) are unchanged; (b) Run now wired through LocalScheduleAdmin.runNow (claims a window, dispatches via the registered handler — reminders post notifications, goals start TaskService; condition/idle/execution-window handling matches a due fire) with honest outcome text, replacing the disabled "not connected yet" dead-end and the old chat-draft path that bypassed the ledger (ShiinaApp mount passes onRunNow=null; the param remains as a host override seam); stale "until host wires it" empty/footer/history copy corrected; (c) row actions wrap in FlowRow (IMP-069 clip fix) with all six actions kept; delete-with-explicit-confirm and verbatim core validation errors ("Cannot save: <reason>") preserved; no new persistence keys/formats, no core/store change. Deferred: date/time pickers (IMP-099) and calendar/dry-run views (IMP-183) are separate to-do items, untouched here -->
  - Purpose: run a task on a schedule or condition.
  - Current flow: "Ask Shiina" (one text box, examples) is the primary new-plan entry; "Set it myself" opens the manual editor (what/when visible, advanced fields behind "Show all fields", auto-expanded when a plan already uses them); list rows offer Edit/Run now/History/Copy/"Edit from chat"/Delete, wrapped so all actions stay reachable on narrow phones.
  - Friction: none remaining in this pass — the 1-line path is primary, advanced knobs survive as options (not the opening screen), and Run now really runs through the trigger runtime instead of a dead-end note.
  - 1-step candidate: done — Ask-first entry, advanced behind one expansion, Run now wired or honestly reported.
  - Risk/decision needed: conditions/windows/idle gates survive as options, just not as the opening screen — preserved; date/time pickers and calendar views remain deferred (IMP-099/IMP-183).
  - Priority: High — addressed.

- [x] 15. Workers list — `Route.Workers` → `WorkersRoot` (`chat/WorkersPage.kt`)  <!-- done: 2026-12-23, local uncommitted diff — CI pending; removed the duplicate top-bar "New" entry (the bottom full-width "New worker" button is now the single create entry, shown in both empty and non-empty states) and made the whole worker row (icon, name/description/status, chevron) open the detail instead of only the text column, keeping the separate Rename/Delete button row outside the clickable row so those taps never navigate; per-worker single-field Rename dialog and the explicit Delete confirmation (stop worker, drop RAM queue, delete conversation + registry row) are unchanged; no new persistence keys/formats, no WorkerStore/ConversationStore change. Deferred: none for #15 — Worker detail create-flow/description (#16) is a separate item untouched here -->
  - Purpose: manage named background workers.
  - Current flow: list with one "New worker" button (top duplicate removed); whole row opens a worker; per-worker Rename/Delete (Delete confirms first); "No workers yet" empty state.
  - Friction: none remaining in this pass — one create entry instead of two doing the same job, and the full row (not just the text) is the tap target its chevron promises.
  - 1-step candidate: done — single create entry, whole-row open, one-field dialogs kept.
  - Risk/decision needed: delete confirmation kept (irreversible); Rename/Delete stayed outside the row click so they never also navigate.
  - Priority: Low — addressed.

- [x] 16. Worker detail — `Route.WorkerDetail` → `WorkerDetailPage` (`chat/WorkersPage.kt`)  <!-- done: 2026-12-23, local uncommitted on main — CI pending; create is now name-only (the former WorkerCreateDialog asking name + "When should Shiina use this worker?" is deleted; WorkersRoot reuses the one-field WorkerNameDialog already used for Rename, then lands straight in the new worker's detail via onOpenWorker so the job composer is the next thing on screen); the description lives in exactly one place — the inline WorkerDescriptionField on the detail card (tap the text/placeholder to edit, then Save; blank clears it via the same WorkerStore.setDescription write + trim semantics, replacing the dialog opened from both the tap-text (0aa7c95) and "Edit description" button) → before: create-then-describe two steps, description editable in three surfaces (create dialog, detail dialog, rename dialog); after: name-only create → detail/composer, description one optional inline field; WorkerStore.create(name-only overload), rename, setAllowAuto, delete-confirm (stopWorker + dropWorkerRamQueue + conversation delete + registry remove), queued-job cancel (48dp targeted), composer sendToWorker routing (Started/Answered/Steered/Queued/NoModel/Blank), live card Stop/Need/See-process and Route.WorkerDetail mount untouched; no new persistence keys/formats, no core/store change. Deferred: none in this file — the queued-cancel target (0aa7c95) and whole-row open are already in; no local builds/tests (CI-only), no commit/push -->
  - Purpose: give one worker a job and follow its turns.
  - Current flow: name-only create lands in the worker's detail (job composer next); detail shows queued turns, job composer ("Give this worker a job…"), the description as one inline field (tap to edit, Save; blank clears), allow-auto switch.
  - Friction: none remaining — description editing lives in one place (the inline field); create no longer asks it before any job exists.
  - 1-step candidate: done — create with name only, then land directly in the job composer with the description as one optional inline field.
  - Risk/decision needed: the description routes future jobs — kept editable, just not mandatory upfront (blank placeholder says Shiina won't know when to use it).
  - Priority: Med — addressed.

- [x] 17. Terminal — `Route.Terminal` → `TerminalRoot` (`files/TerminalScreen.kt`)  <!-- done: 2026-12-23, local uncommitted on main — CI pending; already minimal as a flow (shell auto-opens when sandbox Ready, no header, Termux extra-key rows) so no step was collapsed — the one real simplification is deleting the dead xterm.js WebView asset bundle `app/src/main/assets/terminal/` (index.html/xterm.js/xterm.css/addon-fit.js/LICENSE, ~293 KB, IMP-018): zero references in Kotlin/XML/tests/build files (repo-wide grep for assets/terminal, terminal/index, AndroidTerminal, __writeB64 — only the asset files themselves and to-do.md IMP-018 named it); the live screen has been plain-Compose (TerminalEmulator) since 38d0fc5 and the assets were orphaned by that rewrite, last touched 5ef645e. Docs corrected where they still described the dead WebView: ui-automation-map route row/Terminal inventory/G7 and shiina-parity-todo P139 (also drops the non-existent TerminalActivity). Before: 293 KB dead WebView bundle shipped + docs claiming Terminal is a WebView; after: bundle gone, docs describe the plain-Compose terminal. TerminalRoot, TerminalEmulator, extra keys, auto-open, finished-runs log surface and the "Open shell" retry untouched; no new persistence keys/formats, no core change. Deferred: IMP-018's packages.json/BundledRuntime version sync (separate runtime item, unrelated to Terminal); removing the unused `shell`/`onBack` params on TerminalRoot (API cleanup needs a ShiinaApp mount edit — main-agent-owned file, flagged not done) -->
  - Purpose: run/inspect the per-conversation Linux sandbox shell.
  - Current flow: shell auto-opens when the sandbox is Ready (finished sandbox runs listed only before/without a live shell); "Open shell" retry; Termux extra-key rows; invisible IME editor drives the shell.
  - Friction: none remaining in this pass — the flow was already minimal; the dead ~293 KB xterm.js WebView bundle (and docs describing it) was the only removable weight.
  - 1-step candidate: done — deleted the dead asset bundle; no flow step to collapse (auto-open already removed the extra tap).
  - Risk/decision needed: none — nothing referenced the assets.
  - Priority: Low — addressed.

## Files

- [x] 18. File library — `Route.Files` → `FileLibraryRoot` (`files/FileLibraryScreen.kt`)  <!-- done: 2026-12-23, local uncommitted on main — CI pending; search-first list kept (Search files field over LibraryScanner scan), the two stacked source/kind chip rows collapse into one horizontally scrollable chip row (same sourceFilter/kindFilter toggles, same LibraryFilter, same present-in-scan-only chips); Folder (SAF tree via rememberOpenDocumentTreeLauncher → DeviceFileBrowserRoot) and Terminal (onOpenTerminal) header entries kept; RecentFoldersSection kept; long-press selection, tap-to-open viewer, Add-to-chat 9-file cap unchanged. Selection bar: Add to chat / Export / Share stay primary, Delete demoted into a "•••" DropdownMenu overflow (MoreDots) that opens the same explicit multi-file delete confirmation (unchanged dialog, per-file delete, refresh, notice). Also fixed IMP-088 selection Export/Share dropping files 2..N: Export loops every selected file (image→gallery, else downloads, honest "Exported X of Y" / first-failure notice, refreshing only when ≥1 landed) and Share sends one ACTION_SEND_MULTIPLE chooser over all selected files (new ShareFileExporter.shareMultipleIntent in ShareInOut.kt; single file keeps ACTION_SEND; null keeps "Sharing is not available on this build."). Route.Files mount, LibraryScanner/LibraryFilter, FileViewerRoot, DeviceFileBrowserRoot and RecentFolders prefs untouched; no new persistence keys/formats, no core change. IMP-088 completed 2026-12-24 (code-only, CI pending): header Sort dropdown (LibrarySort newest/oldest/name A-Z-Z-A/size largest-smallest via pure applySort, active checked, default scan order) + Refresh button re-running LibraryScanner.scan via refreshTick (Refreshing… disabled state); selection overflow Rename for a single chosen file (RenameFileDialog -> IO renameLibraryFile, plain-name/fitName validation, same-folder renameTo, never overwrites, LibraryRenameError notices); FileLibrarySortRenameTest pins sort orders + rename validation/move/no-overwrite/missing-source; Export-loop/SEND_MULTIPLE share already landed above, untouched -->
  - Purpose: browse device/workspace files and bring them into chat.
  - Current flow: search-first list with one scrollable source/kind chip row; Folder and Terminal header entries; long-press selection with Add to chat/Export/Share primary and Delete inside the "•••" overflow (explicit multi-file confirm kept).
  - Friction: none remaining in this pass — one chip row instead of two stacked filter rows, Delete no longer sits at the same level as Add to chat, and multi-file Export/Share no longer silently drop files 2..N.
  - 1-step candidate: done — search-first list, filters as one chip row, Delete in the selection overflow; Terminal entry kept.
  - Risk/decision needed: multi-delete confirmation is destructive — kept explicit and unchanged.
  - Priority: Low — addressed.

- [x] 19. File viewer — `Route.FileViewer` → `FileViewerRoot` (`files/FileViewerScreen.kt`)  <!-- done: simplify #19; already-minimal viewer kept as-is (one viewer per kind, honest Unsupported fallback, no wizard to collapse) and simplified in place: the HTML find bar's count/step locals could never update — only findAllAsync ran, no FindListener was ever registered, so count stayed 0, the label read "0 of 0" and prev/next were gated off forever. HtmlViewer now registers a real setFindListener (cleared on dispose, same plumbing as the browser find bar) fed by `count`/`stepped`, calls findAllAsync on every query change (empty query clears highlights), and drops the dead post-hoc findNext block. The two near-identical capped readers (text 2 MB / HTML 4 MB inline loop) collapse into one readBytesCapped shared by both viewers, and ImageViewer reuses the existing thumbnailSampleSize downsample helper at 2048px instead of its own inline loop. Routing (`viewerKindFor`/`ViewerKind`), text/markdown find+highlight, PDF zoom/pages, image pinch zoom, Share/Open-with and the missing-file states (Route.FileViewer PlainPage + in-root "no longer there") are unchanged; new ViewerKindTest pins the routing incl. uppercase extensions and the Unsupported fallback; no new persistence keys/formats, no core change -->
  - Purpose: read text/HTML/image/PDF files in-app.
  - Current flow: kind-specific viewer (Text/Html/Image/Pdf), Find in file bar, image zoom bar, "Open with" fallback when no viewer exists.
  - Friction: none found; one viewer per kind with an honest fallback.
  - 1-step candidate: already minimal — leave alone; viewing needs no wizard.
  - Risk/decision needed: none.
  - Priority: Low — nothing to collapse.

## Browser

- [x] 20. Browser start page — `BrowserStartPage` in `Route.Browser` (`browser/BrowserStart.kt`)
  - Purpose: start browsing from favorites, bookmarks and recent pages.
  - Current flow: "Search or type a URL" field, search-engine picker sheet, Favorites, Bookmarks sheet, Recently opened, "Add favorite" (site address field + Save).
  - Friction: three overlapping collections (Favorites vs Bookmarks vs Recently opened) reached three different ways; adding a favorite is its own tiny form.
  - 1-step candidate: one Pinned list (favorites = bookmarks, one model) with recents below; "+" on any open page pins it in one tap.
  - Risk/decision needed: confirm Favorites and Bookmarks store different things today before merging the models.
  - Priority: Med — start-page confusion on every browser open.

- [x] 21. Browser chrome & tabs — `BrowserRoot`/`BrowserHeader`/`BrowserTabStrip`/`FindBar` (`browser/BrowserScreen.kt`)
  - Purpose: navigate, switch tabs, find in page, answer site prompts.
  - Current flow: address/search field, tab strip + Tabs sheet with Close all confirm, Find bar (Next/Prev), login banner (Sign in/Settings), permission prompt (Allow/Block), "Open in another app?" (Open).
  - Friction: prompt cluster — permission, login and external-app prompts interrupt the same header area with different button pairs; Close-all needs its own confirm dialog.
  - 1-step candidate: one prompt slot with consistent Allow once/Always/Block choices; tab close-all stays, butgrpuped under the tabs sheet only (already true) — main win is prompt consistency.
  - Risk/decision needed: site permission defaults are privacy choices — never collapse Allow/Block into a single-country default.
  - Priority: Med — frequent interruptions, moderate confusion.

- [x] 22. Browser sheets (bookmarks, history, downloads, site settings, reader) — `BookmarksSheet`/`TabsSheet`/`HistorySheet`/`DownloadsSheet`/`SiteSettingsSheet`/`ReaderSheet`/`MoreMenuSheet` (`browser/BrowserStart.kt`)
  - Purpose: manage browser data and per-site behavior without leaving the page.
  - Current flow: bookmarks (Title field, Rename, Delete confirm); history (Clear all confirm); downloads list; site settings (Keep me signed in, per-site pacing, Desktop mode with reload note); reader view with "No readable article text" empty state and Try again.
  - Friction: five near-identical list+clear flows behind one More menu; downloads live in the browser while files live in Files (#18) — same job, two homes; site-settings toggles reload the tab without being labeled as such up front.
  - 1-step candidate: unify downloads into Files with a "from browser" filter; merge the list sheets into one Library sheet with tabs; label desktop-mode reload on the toggle itself.
  - Risk/decision needed: clear-history/bookmark deletes are destructive — keep their confirms (already present).
  - Priority: High — five surfaces, one repeated pattern, one split-brain (downloads).

- [x] 23. Ask about this page — `AskPagePanel`/`AskBar` (`browser/BrowserAskPage.kt`)
  - Purpose: chat about the current page without leaving the browser.
  - Current flow: "Ask about this page…" bar opens a panel; paused state shows Resume banner; page card summarizes context.
  - Friction: a second composer-like input duplicating the chat composer's job (#7); pausing/resuming a side chat is a state users must learn.
  - 1-step candidate: button that hands the page context to the main chat composer (one tap, context attached) instead of a parallel panel.
  - Risk/decision needed: page context can be large/sensitive — keep the visible page card so users see what is being sent.
  - Priority: Med — duplicate-input pattern, niche audience.

## Mini apps

- [x] 24. Mini apps list & market — `Route.MiniApps` → `MiniAppsRoot` + `MiniAppAddSheet` (one Add sheet; `MiniAppMarketScreen` is a thin alias opening on Market) (`miniapps/MiniAppsScreen.kt`)  <!-- done: merge #24; the four list rows (New mini app / Import package / Import from URL / Market repositories) become one "Add mini app" row opening a single ModalBottomSheet with Blank / From device / From URL / Market modes (SelectChip switch, SavedTasks #13 pattern); drafts hoisted in the sheet (blank name, URL, saved repos/drafts) survive mode switches; every path keeps its validation — blank via MiniAppSaver+probe (createBlank), device/URL via MiniAppTransfer.preview + ManifestCheck + 5 MB capped reads before install (URL failures stay visible inline in the sheet), market sync still size/SHA-256-checked then validated install; honest no-built-in-catalog empty state preserved in Market mode; export include-data choice is now inline in MiniAppExportDialog (toggle + real row-count warning, no second confirm dialog); Delete confirm, Enabled filter, export/default-off-data and stripBindings unchanged; no new deps, no core changes -->
  - Purpose: install, import, export and browse mini-app packages.
  - Current flow: "New mini app" (blank page), "Import package" (device .shiinaapp/zip picker), "Import from URL" (URL field + Fetch and validate), market repositories list + sync, per-app Export (include-data warning dialog) and Delete (data-loss confirm), Enabled filter.
  - Friction: four create/import paths before one app exists; export asks an include-data question in a separate warning dialog; market starts empty with no built-in catalog (honest, but a dead end for first run).
  - 1-step candidate: one "Add" sheet with three rows (Blank / From device / From URL) and the include-data choice as a checkbox inside the export dialog, not a second dialog.
  - Risk/decision needed: package validation (5 MB cap, zip checks) and the data-carrying export warning must stay explicit.
  - Priority: High — the most button-heavy creation flow for a first app.

- [x] 25. Mini app run — `Route.MiniAppRun` → `MiniAppRunRoot` + `MiniAppActivitySheet` (one Activity sheet; `miniapps/MiniAppRunScreen.kt`, `miniapps/MiniAppSheets.kt`)  <!-- done: merge #25; the three management sheets (Change log / Versions / Data sources) and the under-page Chat actions panel become the four sections of one "Activity" ModalBottomSheet (Actions / Change log / Versions / Data sources SelectChips; Export…/Delete rows at the foot route to the existing dialogs); Run top bar drops the chat toggle and the three menu items keep one Activity entry (+Delete); messages hoisted in the sheet survive section switches and "What can I undo?" now jumps to the Change log section with its answer; every guardrail kept — per-batch Undo button (port.undo, source user), Use this version → rollback(useSnapshot=false) with NeedsSnapshot opening the shape-compatibility warning dialog verbatim ("data shape is not a subset… rows written since then will be lost", Restore snapshot/Cancel, never silent-restore) and NoSnapshot reported honestly, Delete confirm, Export via MiniAppExportDialog unchanged; no new deps, no core changes -->
  - Purpose: use one mini app and inspect its log, versions and data sources.
  - Current flow: embedded page, Chat actions panel ("What can I undo?"), Log sheet (undo batch), Versions sheet (Restore snapshot with subset warning), Feeds/Sources sheet, Export/Delete with confirms.
  - Friction: three management sheets (log/versions/sources) plus a chat panel — four ways to ask "what did this app do"; restore needs a shape-compatibility warning dialog.
  - 1-step candidate: one "App" sheet with Log/Versions/Sources as sections; keep the restore warning.
  - Risk/decision needed: undo/restore semantics are safety features — collapse presentation, not the confirmations.
  - Priority: Med — power surface; presentation can merge safely.

## Teach, skills, knowledge

- [x] 26. Teach — `Route.Teach` → `TeachRoot` (`skills/TeachScreen.kt`)
  - Purpose: teach Shiina a repeatable skill, by demonstration or by writing steps.
  - Current flow: "Teach me once" (Start demonstration → Finish → per-step rows "Step N", Annotate step…) vs "Write it down instead" (instruction field, Example steps, Add a step, Save as skill); Pause/Resume during capture.
  - Friction: two full modes for one job; step-by-step annotation is required-feeling busywork; the same skill ends up described twice (goal text + steps).
  - 1-step candidate: one entry ("Teach a skill") offering Watch me / I'll type it as a single segmented choice, with annotation optional after capture.
  - Risk/decision needed: demonstration capture records real screen actions — keep the explicit Start/Finish consent steps.
  - Priority: High — flagship learning feature with a forked front door.

- [x] 27. Skills — `Feature.SKILLS` → `SkillsRoot` (`skills/SkillsScreen.kt`) + `SkillAddSheet` (one "Add skill" button → one ModalBottomSheet with Import / Write instructions / Add-by-name SelectChip modes, mini-app #24 pattern; drafts hoisted in `SkillsRoot` survive mode switches)  <!-- done: merge #27; the three stacked entries (Import a skill / Write instructions (Teach) / Add skill) become one "Add skill" button opening SkillAddSheet; every save keeps its own write — import/Teach route to their pages unchanged, Add-by-name keeps the exact former inline form + SkillsRegistry.add (pending-review, name/description only, sheet says so); "Check updates" dead end hidden: PersonalSkillDetailDialog no longer prints the no-upstream text (button already only present when canCheckUpdate passes; registry-only rows keep their honest note); pending-inbox Approve/Reject, trial/auto-learned sections, revisions restore and the one core import save path (SkillImporter.addTrial, #28) unchanged; no new persistence keys/deps -->
  - Purpose: review, import, write, edit and share skills.
  - Current flow: Device skills list with "Share as zip", "Import a skill", "Write instructions (Teach)", "Add skill"; Pending review section (Approve/Reject); saved-with-full-text personal skills (Edit, Share .md); auto-learned skills (Make regular, revisions restore, Check updates); multiple near-identical edit/detail dialogs.
  - Friction: four skill provenances (installed, pending, personal, auto-learned) on one page with separate dialogs each; "Import a skill", "Add skill" and "Write instructions (Teach)" are three entries to overlapping outcomes; updates check exists where no upstream link is stored (honest dead end shown inline).
  - 1-step candidate: one list with provenance filters and one editor; Import/Write/Add behind a single "+" menu; hide Check-updates when no upstream exists.
  - Risk/decision needed: pending-review approval is a trust gate — keep Approve/Reject first-class, never auto-approve imported code.
  - Priority: High — the busiest management page in settings.

- [x] 28. Skill import — `SkillImportRoot` (`skills/SkillImportScreen.kt`, reached from Skills via the one Add sheet; already one segmented File/Paste/GitHub page with one preview list)  <!-- done: merge #28 (save path); UI SkillImportFlow.add() and chat SkillImportTool duplicated place→isShiinaFormat→build(trial)→putImported — both now call the one core SkillImporter.addTrial (core/learn/skills/SkillImport.kt) which owns placement, format check, trial build and putImported; callers keep only their own gates (UI preview/picks/blocked-first in SkillImportScreen; chat quote/utterance check + >30 pick handling in SkillImportTool); blocked reasons stay inline in the single preview before selection, trial wording + installs-needed line unchanged; applyUpdate/exportZip unchanged; no new persistence keys/formats, no status change (both paths already installed trial) -->
  - Purpose: bring a skill in from a folder, paste, GitHub link or catalog.
  - Current flow: "Choose a folder" picker; paste/URL preview ("Preview pasted skill"); catalog loading with candidate list, blocked-item reasons, "Add N skill(s) on trial", install hints.
  - Friction: three import doors (folder, paste, URL/catalog) with three previews before the same trial-add decision; blocked reasons appear only after selection.
  - 1-step candidate: one import sheet with a segmented source choice and a single preview list that flags blocked candidates before selection.
  - Risk/decision needed: trial-mode install and blocked reasons are safety information — keep them, earlier.
  - Priority: Med — security-relevant, but a 3-door pattern fixable without behavior change.

- [x] 29. Knowledge (Guide) — `Feature.GUIDE` → `KnowledgeRoot` (`skills/KnowledgeScreen.kt`)
  - Purpose: browse the app/site guide catalog and approve learned notes.
  - Current flow: "Search apps and sites" over bundled catalog ("Catalog unavailable/empty" honest states), entry detail with tap routes, "Write a learned note" dialog, Learned notes section (Approve/Reject, Used it — worked / did not work), Saved memories + Pending approvals import sections.
  - Friction: approval decisions exist here and again in Memory's inbox (#45) — same "should Shiina keep this?" job in two places; catalog-empty state is a dead end with no next step.
  - 1-step candidate: learned-note approvals single-home in Memory inbox; Knowledge keeps catalog + write-note with a link to the inbox count.
  - Risk/decision needed: product choice on where note approval lives — decide once, then remove the duplicate surface.
  - Priority: Med — duplicate trust decisions confuse more than duplicated browsing.

## Voice & calls

- [x] 30. Voice hub — `Feature.VOICE_HUB` → `VoiceHubPage` (`settings/FeaturePages.kt`)
  - Purpose: one index into all voice settings.
  - Current flow: six rows (Speech input, Read aloud, Voice services, Voice packs, Realtime voice, Voice catalog), each swapping the page body to that section and back.
  - Friction: index-page tax — every voice job is hub-tap → section, while the same sections are also deep-linkable as their own Feature keys; two levels for one settings family.
  - 1-step candidate: drop the hub as a navigation level (keep it only as the search landing), linking sections directly from Models hub / Settings search.
  - Risk/decision needed: none — sections keep their own routes/keys.
  - Priority: Med — one extra tap on every voice change.

- [x] 31. Speech input (Speech models) — `Feature.SPEECH_MODELS` → `SpeechInputScreen` (`voice/SpeechInputPage.kt`)
  - Purpose: pick how the mic button transcribes: off, on-device, a pack, or a provider service.
  - Current flow: mode choice (Off / This phone / vendor); vendor form fields Endpoint, Model, Language, Key; "Try this service" (handshake test, no audio), Edit/Delete per service, "Add provider", "Save provider".
  - Friction: button cluster — mode picker + provider CRUD + test/edit/delete all on one page; the same endpoint/model/key form reappears in Read aloud (#32) and Voice services (#33).
  - 1-step candidate: one shared service picker/editor component used by all three voice pages; test stays a single icon button per service.
  - Risk/decision needed: keys are sealed credentials — keep masking; "no audio sent" test copy must stay with the test action.
  - Priority: High — core setup for a headline feature, form duplicated 3×.

- [x] 32. Read aloud (Voice model) — `Feature.VOICE_MODEL` → `ReadAloudScreen` (`voice/ReadAloudPage.kt`)
  - Purpose: pick the TTS engine/voice/speed and when replies are spoken.
  - Current flow: Off/This phone/provider modes; Engine picker, Voice field, Speed row, multiline test-text field ("Read this text"), "Try this voice", "When to read" mode, cross-link "Add provider" to the services form.
  - Friction: five decisions (mode, engine, voice, speed, when) plus a free-text test box on one page; provider mode detours to a different page to enter the key (#33).
  - 1-step candidate: mode segmented control on top; provider selection becomes the shared picker from #31 inline, removing the detour; test text collapses to a "Hear a sample" button with fixed text.
  - Risk/decision needed: none beyond keeping the "Read every answer aloud" explicit opt-in.
  - Priority: High — most-decisions-per-screen voice page.

- [x] 33. Voice services — `Feature.VOICE_SERVICES` → `VoiceServicesScreen` (`voice/VoiceServices.kt`)
  - Purpose: manage custom STT/TTS services and fallbacks.
  - Current flow: custom services list (Kind, Enabled, Test endpoint, Edit/Delete), fallback toggles for STT and TTS, link out to Voice catalog.
  - Friction: overlaps #31/#32 forms (same service concept edited in three homes); fallback ordering is implicit (list order) with no visible priority number.
  - 1-step candidate: services become one canonical list (this page); #31/#32 only *pick* from it. Show fallback order numbers next to the toggles.
  - Risk/decision needed: sealed keys stay masked everywhere; fallback semantics must be confirmed before reordering UI.
  - Priority: Med — cleanup follows naturally from #31/#32 fixes.

- [x] 34. Voice catalog — `Feature.VOICE` → `VoiceCatalogPage` (`settings/FeaturePages.kt`)
  - Purpose: see installed TTS engines and pick/test one.
  - Current flow: installed engines from PackageManager, pick = tap, one-line test text speaking through the same engine instance.
  - Friction: none found in the engine page itself; the duplicate was a second same-titled "Voice catalog" screen in `voice/VoiceServices.kt` (`VoiceCatalogScreen`) showing a read-only custom-services list that only forwarded to Voice services — two pages answering to one name, different jobs.
  - 1-step candidate: one Voice catalog only — the installed-engine page stays the catalog; custom services stay single-homed in Voice services.
  - Done (code-only, no route/key/persistence change): removed the callerless `VoiceCatalogScreen` from `voice/VoiceServices.kt`; `Feature.VOICE`, `SettingsPrefs` TTS-engine key, and the Voice services page are untouched. Before: "Voice catalog" could mean the engine picker (Hub/Models row) or the dead services mirror. After: it means only the engine picker; services are managed only on Voice services.
  - Risk/decision needed: none for this step. Deferred: the engine picker shell itself repeats in Read aloud's sheet (`SystemTtsRows`/`VoicePickerSheet` in `voice/VoiceModel.kt`) — both persist via the same `SettingsPrefs` TTS-engine key, so unifying those two pickers is a safe follow-up but touches `settings/FeaturePages.kt` (main-owned here).
  - Priority: Low — read-and-pick surface.

- [x] 35. Voice packs — `Feature.VOICE_PACKS` → `VoicePacksRoot` (`voice/VoicePacks.kt`)  <!-- done: one screen (former one-line VoicePacksScreen wrapper gone; FeaturePages + SpeechInputPage mount VoicePacksRoot directly), dead trailing RowValue("") + import gone, download-in-progress is its own downloadingId state (was overloaded through the notice string; a second tap while downloading now says so instead of starting a parallel transfer into the same staging dir), sherpa/enable copy stated once in the below-list note instead of repeating in the empty state; same PlainPage title/back, packs scan + enable toggle + Delete row, catalog download rows, .enabled-pack marker and files/voice-packs staging/commit/delete untouched; no route/key/persistence change -->
  - Purpose: download/delete on-device voice packs.
  - Current flow: "On-device packs" list with Delete pack, "Download packs" section; honest empty state.
  - Friction: the screen body had a second one-line named wrapper, and download-in-progress was inferred by string-matching the notice text; the sherpa-missing explanation was repeated in the empty state and the below-list note.
  - 1-step candidate: done — one mount (`VoicePacksRoot`), one download state, one sherpa explanation; the job itself (download / enable / delete) is unchanged.
  - Done (code-only, no route/key/persistence change): `voice/VoicePacks.kt` — `VoicePacksScreen` deleted, its 3 call sites (`settings/FeaturePages.kt` ×2, `voice/SpeechInputPage.kt` ×1) now mount `VoicePacksRoot`; dead `RowValue("")` + import removed (the 24dp end spacer in `PlainPage` already gives the tail room — other voice pages keep the same no-op row, left for their owners); `downloadingId` state replaces the `notice == "Downloading …"` string test (also covers the parallel-download case the string test missed, same notice copy); empty-state copy trimmed to what the below-list sherpa note doesn't already say (that note now carries the "turned on only with runtime + model files" sentence). `Feature.VOICE_PACKS`, title/back, `VoicePacksStore` (scan/availability/setEnabledPack/downloadPack/delete, `.enabled-pack`, staging) untouched. Before: two names for one screen, download state smuggled through user-facing text, sherpa explained twice. After: one name, one state, one explanation.
  - Risk/decision needed: pack removal breaks selections pointing at it (Speech input already warns) — keep that warning. Deferred: the duplicate enable rows in Voice packs vs Speech input ("This phone" pack radios, same availability probe + `setEnabledPack`) stay two doors by design — different jobs (manage vs pick-to-listen) and Speech input additionally writes the choice key; unifying them would change Speech input's flow, not this page's. Likewise the `RowValue("")` no-op on the other voice pages (`VoiceServices.kt` main-owned, `ReadAloudPage`/`RealtimeVoice`/`SpeechInputPage`, `FeaturePages` hub) — visual no-op, sweep with their owners.
  - Priority: Low — addressed; nothing else to collapse on this page.

- [x] 36. Realtime voice — `Feature.REALTIME_VOICE` → `RealtimeVoiceScreen` (`voice/RealtimeVoice.kt`)
  - Purpose: configure a realtime voice provider endpoint.
  - Current flow: providers list with Test endpoint, Edit/Delete, `RealtimeForm` for entry.
  - Friction: same provider-form pattern a fourth time (cf. #31–#33); Edit/Delete/Test as three text actions per row.
  - 1-step candidate: reuse the shared service editor from #31 with a realtime kind; row actions become icon buttons.
  - Risk/decision needed: endpoint test may incur provider cost — confirm copy stays honest.
  - Priority: Low — niche surface, fix rides along with #31.

- [x] 37. Voice call (in chat) — `Route.VoiceCall` → `VoiceCallRoot` (`voice/VoiceCall.kt`)
  - Purpose: talk back-and-forth with the model by voice.
  - Current flow: one big call surface (`VoiceCallBall`/`VoiceCallBar`); "Connect a model" empty state is honest (words still recorded); Records sheet lists past calls with Delete record.
  - Friction: none found on the call surface itself; records management is a simple list + delete.
  - 1-step candidate: already minimal — leave alone; the call is one persistent control by design.
  - Risk/decision needed: recording consent/copy on the records sheet must stay.
  - Priority: Low — nothing to collapse.

- [x] 38. AI calls settings — `Route.Calls` canonical + `Route.CallSettings` legacy alias → `CallSettingsRoot` (`calls/CallSettingsRoot.kt`)  <!-- done: one readiness-first scroll page (setup checklist → current call → auto-answer policy → dial actions → call voice → single History row); Answer/Dial/History tab strip + CallSettingsTab enum gone; every control kept (checklist rows + Re-check + Set-as-default-phone-app, phone-settings gear, auto-answer switch/who/wait 0/3/5/10/20 chips/Always-mine/Listed fields, New outgoing AI call/templates/persona/audio-check rows) with the same AnswerPolicyStore writes and intents; history is one row → routed Route.CallHistory (draft follow-up + confirm-delete preserved), the in-tab second surface is gone, no reset; Route.CallSettings enum entry kept as alias (Route.valueOf via openHostTarget/UiCommands, plain-list theme, drawer/settings use Route.Calls) so saved stacks and Route.* targets keep resolving; no shiina://settings page for calls exists -->
  - Purpose: prepare phone-call answering/dialing (default phone app, auto-answer policy, readiness).
  - Current flow: one page — setup checklist with "Re-check now" and "Set Shiina as default phone app" (gear too), current call when live, auto-answer switch + who + wait-seconds + always-mine + listed rules, then Dial actions (New outgoing AI call, templates, persona), call voice (persona/audio check), and one History row opening the routed history screen.
  - Friction: none remaining on this page; the two former tabs and the in-tab history copy are merged.
  - 1-step candidate: done — one readiness-first page; merge the two routes into one mount (CallSettings kept as alias).
  - Risk/decision needed: auto-answer and default-phone-app changes are high-consequence — explicit controls and system chooser kept, no confirm added/removed.
  - Priority: High — addressed; the Dial row now sits on the same page and wires to OutgoingCall (#43).

- [x] 39. Call persona — `Route.CallPersona` → `CallPersonaRoot` (`calls/CallPersonaTemplatesRoot.kt`)  <!-- done: #39/#40 both screens share one private CallListCrud list-CRUD shell (label/list-or-empty/per-item rows/Add/Edit/Delete/form slot with tick+editing+showForm owned by the shell); PersonaForm moved verbatim (save gate name.isNotBlank(), trim name/voice/callName/details, enabled switch) and the Turn on/off toggle stays in the persona item rows with its refresh; sealed callName/details still stored only via CallPersonaStore.save and shown only in the form; no store/route/persistence change -->
  - Purpose: name/voice/details Shiina uses when speaking on calls.
  - Current flow: personas list, Add persona, per-item Edit/Delete, Turn on/Turn off switch rows — now the shared shell over PersonaForm.
  - Friction: none remaining; the duplicated tick/editing/showForm + list/Add/form shell is gone.
  - 1-step candidate: done — one CRUD shell for #39/#40, each form kept verbatim.
  - Risk/decision needed: sealed personal details stay in the edit form only — preserved; CallListCrud is generic over the item type and never touches the sealed fields.
  - Priority: Low — addressed.

- [x] 40. Call templates — `Route.CallTemplates` → `CallTemplatesRoot` (`calls/CallPersonaTemplatesRoot.kt`)  <!-- done: same one private CallListCrud shell as #39 (see #39 note); TemplateForm moved verbatim (save gate name+task non-blank, trim name/task/number/contact, scene picker incl. No scene clears sceneId, saved number/contact plain as before) and the standing-instructions editor (load once, Save instructions row → CallInstructionsStore.save, footer note that template numbers only dial after confirmation) stays on the page outside the CRUD shell; toCoreTemplates() and both stores untouched, no persistence change -->
  - Purpose: save repeatable call scripts (number + scene).
  - Current flow: templates list, Add/Edit/Delete; rows show scene and number; standing instructions editor below — now the shared shell over TemplateForm.
  - Friction: none remaining; the duplicated CRUD shell is gone.
  - 1-step candidate: done — one CRUD shell for #39/#40, each form kept verbatim.
  - Risk/decision needed: none — no dial/confirmation behaviour here changed; saving still never calls anyone.
  - Priority: Low — addressed.

- [x] 41. Call audio check — `Route.CallAudioCheck` → `CallAudioCheckRoot` (`calls/CallAudioCheckRoot.kt`)
  - Purpose: verify mic/TTS/recording before trusting calls.
  - Current flow: mic meter, TTS preview, recording playback on one diagnostic screen.
  - Friction: none found; it is a test bench by design.
  - 1-step candidate: already minimal — leave alone; diagnostics are exempt from wizard patterns.
  - Risk/decision needed: recording playback consent copy belongs here — keep.
  - Priority: Low — nothing to collapse.

- [x] 42. Call history — `Route.CallHistory` → `CallHistoryRoot` (`calls/CallHistoryRoot.kt`)  <!-- done: compact list (one row per call: number/contact, date · direction · outcome · duration, duration value) → tap opens the one in-file CallHistoryDetail (summary when saved, transcript from host provider/stored record or the honest no-source line, Play call recording via FileProvider when an audio file exists, Draft follow-up message, Delete record); back returns to the list; Delete-all + its confirm stay on the list; no route/store/persistence change -->
  - Purpose: review past AI calls.
  - Current flow: "Calls" list, newest first, empty state when no finished calls are recorded; tap a row → "Call details" with the call's summary/transcript, recording playback when present, Draft follow-up (host callback, nothing sent from here), and Delete record; Delete all history (+ confirm) stays under the list.
  - Friction: none remaining; the former every-row-inline expansion (summary + transcript + playback + follow-up + delete under each list row) is one detail tap now.
  - 1-step candidate: done — list + one detail tap; no new route needed.
  - Risk/decision needed: delete affordances confirmed during implementation — per-record Delete lives on the detail, Delete-all confirm kept on the list; transcript is never fabricated (host/stored only).
  - Priority: Low — addressed.

- [x] 43. New outgoing AI call — `OutgoingCallRoot` (`calls/OutgoingCallRoot.kt`, mounted via `OutgoingCallHostScreen` from the readiness page's Dial row, #38) + one pure evaluation surface (`calls/DialEvaluation.kt`: `evaluateDial`/`dialNumberBlocker`, #43 follow-up)  <!-- done: wire Dial row to OutgoingCallRoot (733dfce) + shared outgoing fields/SIM list (d08c4aa); follow-up: the port's inline gate (emergency/shape/AI-brief/readiness/SIM-selection) is extracted to pure evaluateDial with byte-identical messages and refusal order, TelecomCallPort.dial only supplies live checklist+SIM ids and dialler, dialBlocker kept as delegating entry point for TelecomCallPortTest, DialEvaluationTest covers order+messages; readiness-page Dial row now states the plain-vs-brief outcome honestly; Review step on the untouched form stays mandatory; no core/route/dep changes -->
  - Purpose: place a scripted outgoing AI call (number, SIM, goal, questions).
  - Current flow: the readiness page's "New outgoing AI call" row pushes `Route.OutgoingCall` → `OutgoingCallHostScreen` → `OutgoingCallRoot` (Number + dial pad, SIM picker, Call task goal/questions up to 8, Review, "Review and dial"); the host dials through `TelecomCallPort`, which evaluates via the one pure `evaluateDial` (region-aware emergency gate first, then shape/AI-brief/readiness/SIM-selection) and refuses AI briefs honestly in this build (no host runtime yet) — plain dialling proceeds only when the verdict is Ready.
  - Friction: none remaining on the navigation path; the former three divergent pre-dial checks (readiness page, form Review, port gate) are one surface now.
  - 1-step candidate: done — wire the Dial row (kept) and evaluate every dial in one pure function before placement.
  - Risk/decision needed: dialing costs money/places real calls — the Review/confirm step must remain mandatory (preserved, form untouched).
  - Priority: High — a headline action is currently a dead end.

- [x] 44. Assist panel — `AssistPanelRoot` overlay (`assistant/AssistPanelRoot.kt`, rendered over the current route in `ShiinaApp.kt`)
  - Purpose: quick ask from the default-assistant gesture without opening the app.
  - Current flow: panel over current screen; type, then Send (or IME send) routes to chat (`onSendToChat`), result shows as one line; the panel scrolls above the keyboard, and back/tap-outside hides it without popping the route stack.
  - Friction: panel rendered outside `ShiinaTheme` (forced light), no IME padding/scroll so keyboard clipped it, recognition-stub line cluttered the panel, back popped the nav stack instead of hiding; providers were snapshotted at composition instead of read live.
  - 1-step candidate: elected — already one gesture deep (long-press opens, type, Send); 2026-12-23 kept the one-step shape and fixed the surrounding defects only: render inside `ShiinaTheme` (IMP-042), `imePadding` + scroll (IMP-049), drop the stub line, back/tap-outside hides the panel, providers read live at send time.
  - Risk/decision needed: screen-text attachment consent stays visible in the panel; real screen capture remains blocked on host/platform APIs (panel shows the honest unavailable line).
  - Priority: Low — nothing to collapse.

## Memory

- [x] 45. Memory root — `Feature.MEMORY` → `MemoryRoot`/`MemoryScreen` (`memory/MemoryScreen.kt`): one page, segmented Memories / Inbox (count badge) / Auto-saved tabs; scope moves are inline `Move…` menus on each row (Global + session list in place, never a picker dialog); the former stacked PendingInboxSection is now the Inbox tab, auto-saved its own tab; Add/Edit merged into one `MemoryEditDialog`; deny/forget/clear confirms kept; source quote + confidence labels kept on every row — Memories tab shows the `MemoryItem` source quote ("You said: …") + status/pinned/updated meta, and the Inbox / Auto-saved / scoped-folder rows now re-read each record's stored quote ("You said: …") and show `confidence NN%` whenever the stored confidence is below 1.0 (full 1.0 user-written records show nothing extra, as before)  <!-- done: dedupe #45/#46; Knowledge #29 learned-note approvals are a separate store (`AppKnowledgeFiles`) and stay there — this page is the one home for memory-record approvals (inbox) -->
  - Purpose: view, add, edit, approve and forget what Shiina remembers.
  - Current flow: "Search memories" field; category picker; Add/Edit dialogs ("Write one yourself"); Pending inbox ("Shiina noticed a few things…", Keep in session, Move to Global/Session…, Deny, session picker, "You said: …" quote); auto-saved items ("Auto-saved · scope"); Forget confirm; Clear all memory (double confirm).
  - Friction: five jobs on one page (recall, author, triage inbox, scope moves, wipe); the same approval decision appears here and in Knowledge (#29); moving scope requires a picker dialog per item.
  - 1-step candidate: tabs or a segmented control — Memories / Inbox (with count badge) / Auto-saved — with scope as an inline menu on each row instead of a dialog.
  - Risk/decision needed: deny/forget/clear are privacy actions — keep their confirms and the source quote context.
  - Priority: High — trust-critical surface with the densest action clustering.

- [x] 46. Memory folder (per-session) — `Route.MemoryFolder` → `MemoryFolderRoot` (`memory/MemoryFolderScreen.kt`) is now a thin alias mounting `MemoryRoot(initialScope = …)` (`memory/MemoryScreen.kt`): scope + folder are filters inside the one Memory page (`ScopeFilterBar` + `ScopedRecordsSection` with the former ⋯ New folder/memory, Paste here / Paste to session…, per-row Pin/Edit/Move/Rename/Delete), drawer "open session memory" lands on the same page at that session's scope (page title names the scope: "Memory · <session title>" / "Session memory", as the former folder page did); session isolation stays explicit (scope wire + folder shown on every row, plus the stored quote and sub-1.0 confidence), "send to session" is an inline row menu, the former "Paste to session…" picker dialog is gone (its session list now pastes the cut inline from the ⋯ menu), no separate folder page or dialog-within-a-dialog  <!-- done: dedupe #45/#46; former standalone `MemoryFolderRoot` page + breadcrumb drawer removed, all folder CRUD preserved as the scoped section; `MemoryClipboard` kept in `MemoryFolderScreen.kt` -->
  - Purpose: browse/edit the memory files of one session, in folders.
  - Current flow: folder tree drawer; ⋯ menu adds folder/memory; NamePromptDialog and MemoryRecordDialog (paste text, "Paste to session…" with SessionPickerDialog); per-item Open/Move/Rename/Delete/Edit dialogs.
  - Friction: two memory homes (root #45 vs folder #46) with overlapping CRUD dialogs; session assignment is a dialog-within-a-dialog (paste → picker).
  - 1-step candidate: folder becomes a filter inside Memory root; "send to session" becomes a row action with an inline session list.
  - Risk/decision needed: session isolation is the point of folders — keep scoping explicit even if presentation merges.
  - Priority: Med — conceptual duplication with #45, safe presentation merge.

## Models & providers

- [x] 47. Models hub — `Route.Models` → `ModelsHub` (`settings/SettingsScreens.kt`)
  - Purpose: configure which models do what.
  - Current flow: Providers row; Token usage row; "All model settings" row (opens parity page #54 in-place); Recommendations row (opens #55 in-place); Main/Vision/Decision role rows (→ #53); Profiles (one-tap apply + "Save current as profile"); Image/Video model rows; Web search row; "Advanced settings" row ("Light model, thinking effort, backup models…").
  - Friction: button cluster — one job ("set up my models") is split across 4 sub-pages and 3 in-place state swaps (`showParity`, `showReco`) with no route of their own; role choices repeat inside #54.
  - 1-step candidate: hub shows only the three role rows + Providers; parity sections (groups/decision/accounts) become real routes linked from Models search; profiles stay.
  - Risk/decision needed: none — navigation restructuring only; preserve every store/write path.
  - Priority: High — the center of configuration, reached by every new user.

- [x] 48. Providers list — `Route.Providers` alias + `Route.ModelsParity` → `ModelsParityRoot` (`settings2/ModelsParityRoot.kt`), one list home (the former simple `ProvidersPage` in `settings/SettingsScreens.kt` is deleted)  <!-- done: dedupe #48; speech row ("This phone · free", real listen/speak labels) sits first under a Speech header and the chat providers under a Chat providers header — no longer one undifferentiated list; each provider row's Detail is the edit entry (base URL, kind, key pool, rename, models, roles — formerly parity-only detail); removal keeps its confirm verbatim ("Removing it deletes the saved key and its model list from this phone", Remove/Close) and on confirm clears a held main model (ProviderStore.saveMainModel(null)) + drops the key-pool registration, exactly as the former simple page did; Route.Providers enum kept as an alias mount (open_providers, saved stacks, Route.* targets keep resolving), parity's Add provider now pushes Route.AddProvider directly (was a hop through the deleted page); no store/route/persistence/dep change -->
  - Purpose: see connected providers and remove them.
  - Current flow: "Speech" header with the "This phone · free" row (real on-device listen/engine labels → voice catalogue); "Chat providers" header with the Providers section — each row (kind · base URL · N models · saved keys · main-hold tag) toggles its Detail (base URL/kind, masked key pool with add/remove/reactivate, roles, model list, rename, base-URL edit, Delete behind the remove confirm); "+ Add provider" → vendor directory.
  - Friction: none remaining; the duplicate list and its remove-only dead end are gone.
  - 1-step candidate: done — group headers + Detail edit entry in the one list; removal confirm kept.
  - Risk/decision needed: removal confirm must stay (sealed keys are deleted) — kept verbatim, main-model clearing preserved.
  - Priority: Med — works, but management dead-ends at remove.

- [x] 49. Add-provider directory — `Route.AddProvider` → `VendorDirectoryPage` (`settings/SettingsScreens.kt`)
  - Purpose: choose a provider/vendor to connect.
  - Current flow: "Search providers" field + capability filter chips (All/Chat/Images/Video/Voice); rows for catalog vendors, "Local models" (Ollama · LM Studio), "Custom endpoint" ("enter the URL and key"); "Added" state per vendor.
  - Friction: minimal structural friction — one search field + chips; the cost is downstream in the vendor form (#51), not here.
  - 1-step candidate: keep shape; optionally surface "Free · on this phone" first (see #52) since it needs no key at all.
  - Risk/decision needed: none.
  - Priority: Low — the directory itself is fine; fix #51 instead.
  - Classifier note: counted under #47's family simplifications via #51; this section's own friction is low.

- [x] 50. Vendor detail — `Route.VendorDetail` → `VendorDetailPage` (`settings/SettingsScreens.kt`)
  - Purpose: confirm a vendor's capability, address choice and key needs before the form.
  - Current flow: capability row ("Can do"), "This key / Uses the chat key / Needs its own account", official-address capsules vs "Enter your own" Base URL field with validation, "Get an API key ↗", Continue → vendor form (#51); "Not in the catalogue" path opens the form directly.
  - Friction: navigate-away-and-back pattern — address is chosen here, then re-shown/editable in the form's chips and Base URL field (#51); two-step requirement (detail → form) for one credential entry.
  - 1-step candidate: fold detail into the form's first card (capability + address capsules + key field on one screen), keeping the custom-URL validation.
  - Risk/decision needed: shared-key vs own-account distinction is billing-relevant — keep it visible in the merged card.
  - Priority: Med — one redundant screen in the critical first-connect path.

- [x] 51. Vendor form — `Route.VendorForm` → `VendorFormPage` (`settings/SettingsScreens.kt`)
  - Purpose: save a provider by testing its key against the real model list.
  - Current flow: up to five inputs — preset chips (official URLs / "Custom URL"), Base URL field, API key (show/hide), Nickname, and (only after a failed list) typed-model fallback; three exits: fetch-and-test save, "Don't test, save anyway" (which still fetches), trial-call save with typed model; success card → Done.
  - Friction: 2-inputs-could-be-1 — Base URL is both chip-selected and typed; three save buttons for one save job, with labels that contradict their behavior ("Don't test" still tests); nickname is asked before the user knows if the key works.
  - 1-step candidate: one primary "Save provider" that tests with the listed models and auto-falls back to typed-model trial on empty lists; nickname becomes an optional trailing field on the success card; chips remain as URL presets feeding the single field.
  - Risk/decision needed: trial-call fallback spends provider quota — keep it user-triggered (or clearly labeled); never save an untested typed model silently.
  - Priority: High — the exact spot new users abandon setup.

- [x] 52. Free download — `Route.FreeDownload` → `FreeDownloadPage` (`settings/SettingsScreens.kt`)
  - Purpose: set up the keyless sandbox "Free" provider in one tap.
  - Current flow: "Download" → progress ("Nothing to type — this finishes on its own", works in background) → "Saved · models read: N" → Done; failure state with Try again.
  - Friction: none found; zero-input automation with honest progress.
  - 1-step candidate: already minimal — leave alone; it is the model the other provider flows should imitate.
  - Risk/decision needed: none.
  - Priority: Low — exemplary flow.

- [x] 53. Role picker — `Route.RolePicker` → `RolePickerPage` (`settings/SettingsScreens.kt`, role strings incl. Light model)
  - Purpose: pick the model for a role (main / vision / decision / light).
  - Current flow: per-role intro line; "Type part of a model name" search field over connected providers' models; manual "Model name" field (e.g. gpt-5-mini) + Use; "+ Add provider" entry.
  - Friction: two inputs that could be one — searching and typing a raw name are the same "choose a model" job split across a filter and a fallback field; decision role also exists in specialized form inside #54.
  - 1-step candidate: single field: type to filter, Enter/Use accepts the typed text as a manual pick; keep per-role intros (they carry real guidance).
  - Risk/decision needed: manual names bypass provider lists — keep the honest "not from the provider" framing already used for efforts.
  - Priority: Med — small form, high repetition across roles.

- [x] 54. All model settings (parity) — in-place page from Models hub (`settings2/ModelsParityRoot.kt`, `ModelsParityRoot`)
  - Purpose: provider detail editing, key pool, all role picks, model groups, specialized decision config, account sign-ins.
  - Current flow: provider sections (Save name, Save base URL, Delete provider), "Key pool" (per-key remove, Add key, Reactivate rejected keys), roles list (Main/Vision/Decision/Light/Image/Video/Speech pickers), groups (New group from all saved models, priority, Delete group), decision form (Enabled, protocol, endpoint, model, key, Save), accounts (Sign in, account-model pick, Sign out); footer admits keys are really edited in the add-provider form or here.
  - Friction: mega-page duplicating #47/#53/#57/#58 — seven role pickers re-implemented; credential editing split between this page and #51; decision model has two homes (role picker vs specialized form) with a precedence rule users must infer.
  - 1-step candidate: split by job into real routes — Provider detail (name/URL/keys), Groups, Decision, Accounts — each linking to the shared #53 picker; remove the in-page re-implementations.
  - Risk/decision needed: decision-model precedence (provider pick wins vs specialized) is behavioral — document it in the UI wherever it resolves; do not change semantics while restructuring.
  - Priority: High — largest settings surface; every duplicate picker is maintenance + confusion.

- [x] 55. Recommendations — in-place page from Models hub (`settings2/RecommendationsRoot.kt`, `RecommendationsRoot`)  <!-- done: 2026-12-23, local diff — CI pending, not committed; navigation already a real route (#47, Route.Recommendations); page simplified in place, read-only content kept: every row now opens the existing destination that acts on it instead of dead-ending (No-main-model/Main-model row → Route.RolePicker "Main model"; provider rows → Route.ModelsParity; empty-state "Add a provider" row → Route.AddProvider), so the honest derived lines gain their one-tap fix; footer drops the internal "ProviderStore" name ("From your saved providers on this phone…"). Search: the `provider_recommendations` hit (SettingsSearchIndex) gains its own SettingsSearchDestination.ProviderRecommendations resolving to Route.Recommendations instead of dumping users on the Models hub to re-tap (SettingsDestinationIndex.searchHostTarget); the unrelated `recommendations` sidebar hit still routes to Route.SavedTasks (Shiina-parity index entry, test-pinned). No ranking/scoring/fetch added — rows derive only from ProviderStore.load/loadMainModel reads, and the page writes nothing (all writes stay in RolePicker/providers/add-provider); no new persistence keys/formats, no core change, no new route (Route.Recommendations pre-exists) -->
  - Purpose: show what saved providers support (pick suggestions).
  - Current flow: read-only suggestion list from saved providers; honest empty states ("Add a provider…", "No main model chosen yet"); each row now opens its existing fix destination (role picker / providers / add provider).
  - Friction: none remaining in-page — derived lines with one-tap existing destinations; search deep-links straight to this page.
  - 1-step candidate: done — already minimal content; dead-end rows became taps, search lands on the page.
  - Risk/decision needed: suggestions stay derived from saved providers only (still true).
  - Priority: Low — content is fine.

- [x] 56. Advanced model settings — `Feature.ADVANCED_MODEL` → `AdvancedModelPage` (`settings/FeaturePages.kt`)  <!-- done: fold-in #56; Vision/Light radios gone — Models group rows link to the one role picker (RolePickerPage via FeaturePage.onOpenRole → Route.RolePicker, same rows/values as the Models hub: vision = state.visionChoice live, blank→"Use main model"; light = SettingsPrefs.lightModel, null→"Use main model"); full thinking-effort radios kept (all 8 global levels incl. none) with precedence stated on the page (per-chat +sheet pick for next task only > this global default > model's own default; Vision/Light use their picker efforts); pace radios + honesty note kept (ChatLoopRunner still does not read pace); persona link kept (#77); temperature row kept as the honest no-key/no-consumer explanation (no faked control); no new persistence keys/formats (visionChoice/lightModel/global_effort unchanged), no core change -->
  - Purpose: light model, thinking effort, backup models, temperature.
  - Current flow: separate page reached from the hub's "Advanced settings" row; Persona link (#77), role-picker links for Vision/Light (#56), pace radios, full global-effort radios with stated precedence, temperature explained-not-faked.
  - Friction: none remaining in-page; backup chain stays derived (ProviderStore.fallbackChain), never a stored picker.
  - 1-step candidate: done — light + vision folded into the role system; only temperature/effort defaults remain here. <!-- backup/temp deferred: no stored backup pick or temperature key exists to fold; adding either is a persistence decision, not a page edit -->
  - Risk/decision needed: per-chat effort override precedence is now stated on the page (per-chat > global > model default; per-role overrides per role).
  - Priority: Med — addressed.

- [x] 57. Image model — `Feature.IMAGE_MODEL` → `ImageModelPage` (`media/MediaModelPages.kt`)
  - Purpose: pick (or none) the image generation model/service.
  - Current flow: catalog rows filtered to image-capable services, ManualModelRow with Address + API Key fields ("Get an API key ↗"), Save, "Remove this service" (deletes saved key), "+ Add provider", "Open the generate page".
  - Friction: duplicates the #54 image-role picker and partially the #51 form (address+key again); "Other model / Use" manual path repeats the role-picker pattern.
  - 1-step candidate: pick from saved providers first (shared #53 picker); service-key entry only when no saved provider qualifies.
  - Risk/decision needed: removing a service deletes its sealed key — keep that confirm-level explicitness.
  - Priority: Med — third copy of the same pick-a-model pattern.

- [x] 58. Video model — `Feature.VIDEO_MODEL` → `VideoModelPage` (`media/MediaModelPages.kt`)
  - Purpose: pick (or none) the video generation model/service.
  - Current flow: same shape as #57 (catalog rows, manual address+key, remove-service, open generate page).
  - Friction: identical duplication to #57, one page over.
  - 1-step candidate: same shared picker fix as #57; consider one "Media models" page with Image/Video sections.
  - Risk/decision needed: same key-deletion explicitness as #57.
  - Priority: Med — rides with #57.

- [x] 59. Generate image — `Feature.IMAGE_GEN` → `ImageGenRoot` (`media/ImageGenRoot.kt`)  <!-- done: 2026-12-23, local diff — CI pending, not committed; already-minimal page (prompt + one choice + Generate) simplified in place to the #60 shape, no route/core/storage change: the Aspect Row becomes one wrapping FlowRow in its card (the #60 clip fix) so a wide aspect set stays reachable on narrow phones; the preview's double decode (handler-level lastBitmap copy + ImagePreview decode) collapses to one source — the result's own bitmap or its file decoded once in ImagePreview; the storage-path footer (filesDir/media/images.json …) and the preview/history absolute-path leaks (Image file:/<path>, date · full path) become the shared FooterNote short line + date-only rows; the null-provider empty-history wording collapses to the one "No images generated yet." line. Honest no-provider gate kept exactly (Connect an image provider card, Generate unreachable, nothing generated/saved); provider.generate(prompt, aspect, count=1), persistImageResult → MediaHistoryStore.appendImage (filesDir/media/images.json {id,prompt,path,createdAtMs}) and MediaGallerySaver save/Add-to-chat are untouched; no new persistence keys/formats. Deferred: the mounted port still aliases every Generate-image mount to the #57 saved pick — per-mount model choice is a #57 decision, not a page edit; no count/edit/reference controls (port maxCount/supportsEdit are not rendered as fake choices) -->
  - Purpose: generate an image from a prompt.
  - Current flow: prompt field ("Describe the image…"), Aspect choice (wrapping chips), Generate; result with revised-prompt note; History list; honest "Connect an image provider" gate when unconfigured.
  - Friction: none remaining — prompt + one wrapping choice + generate is the job.
  - 1-step candidate: done — already minimal; only the #60 parity clip fix, single decode source, and path-leak removals were needed.
  - Risk/decision needed: none. <!-- per-mount model choice stays with the #57 saved pick; adding count/edit/reference controls is deferred (no fake choices) -->
  - Priority: Low — addressed.

- [x] 60. Generate video — `Feature.VIDEO_GEN` → `VideoGenRoot` (`media/VideoGenRoot.kt`)  <!-- done: 2026-12-23, local diff — CI pending, not committed; already-minimal page (prompt + Duration/Aspect/Resolution + Generate) simplified in place to one wrapping Options card (chips wrap in FlowRows so long duration ranges stay reachable on narrow phones instead of clipping); follow-up (#59 parity): history rows become lightweight — prompt + date · duration · aspect · resolution + Open externally / "File missing on device." — instead of embedding an autoplaying VideoView per row (the newest result already plays in the Result card) and printing the full device path; the result meta drops the raw filename, the footer uses the shared FooterNote, and "Status: queued" no longer shows permanently (Queued is the port's idle stage). Honest no-provider gate kept exactly (Connect a video provider card, Generate unreachable, nothing generated/saved); provider.stage remains the only progress source (no percent/timer) and provider.generate(prompt, durationSec, aspect, resolution), persistVideoResult → MediaHistoryStore.appendVideo (filesDir/media/videos.json {id,prompt,path,durationSec,aspect,resolution,createdAtMs}) and MediaGallerySaver save-to-movies are untouched; platform VideoView kept (no ExoPlayer/Media3 dep); no new persistence keys/formats. Deferred: nothing — intrinsic video parameters stay as the three wrapping chip groups; per-mount provider choice is a #57 decision, not a page edit -->
  - Purpose: generate a video from a prompt.
  - Current flow: prompt, Duration, Aspect, Resolution (one Options card, wrapping chips), Generate; status stages; result player (platform VideoView); lightweight History rows; honest unconfigured gate.
  - Friction: none remaining — prompt + intrinsic parameters + generate is the job.
  - 1-step candidate: done — one Options card; history rows no longer embed a player per row or leak device paths.
  - Risk/decision needed: none.
  - Priority: Low — addressed.

- [x] 61. Vision routing — `Feature.VISION_ROUTING` → `VisionRoutingRoot` (`media/VisionRoutingRoot.kt`)
  - Purpose: route vision requests across model groups with fallbacks.
  - Current flow: groups editor — Group id field, Primary model (host list or typed "Custom primary model id…"), Fallbacks comma-separated text field, Add/Remove group, Test routing; honest "host shared an empty model list" states.
  - Friction: free-text model lists (comma-separated fallbacks, typed custom ids) where pickers exist everywhere else (#53); group-id typing is a raw identifier field.
  - 1-step candidate: primary/fallbacks become ordered picker chips from the shared model list; group id auto-derived from the primary pick with edit on demand.
  - Risk/decision needed: when the host supplies no model list, typing is the only path — keep the manual field as fallback, not the default UI.
  - Priority: Med — power feature with spreadsheet-era inputs.
  - Done (2026-12-23, local diff — CI pending, not committed): when a model list exists, primary is the existing radio rows, fallbacks are ordered picker chips (`FlowRow`, tap-to-add / re-tap-to-remove, fallback-order readout), and Add-group is pick-a-model with `suggestedVisionGroupId` auto-deriving (and allowing edit of) the group id; pickers commit immediately like the old radio rows. Typed primary/fallback fields render only when `modelIds` is empty (typing is then the only path). No persistence change (`{groupId, primaryModelId, fallbackModelIds}` JSON untouched); `routeVision` untouched. Chip cap (6 rows) kept for parity with the old editor.

## Settings home & pages

- [x] 62. Settings home — `Route.Settings` → `SettingsHome` (`settings/SettingsScreens.kt`)
  - Purpose: every settings entry, grouped, with on-device status values.
  - Current flow: `SearchField` filters only the home rows inline ("No matching settings"); phone-not-ready AlertCard; grouped row cards (Model, Phone control/operations/Permissions/Self-check/Search all settings/MCP/Skills, Messaging/Computer, Persona/Memory/Capsule/Saved tasks/Language, Backup/Advanced, About).
  - Friction: two searches — this inline row filter and the full Settings shell search (#63) — with different coverage; "Search all settings" row admits the home search is incomplete.
  - 1-step candidate: home search routes into the shell index (#63) instead of filtering home rows; keep status values (real counts) — they are the home's value.
  - Risk/decision needed: none — search consolidation only.
  - Priority: Med — duplicate search is a daily papercut.

- [x] 63. Settings shell & search — `Route.SettingsShell` → `SettingsShellRoot` (`settings2/SettingsShellRoot.kt`, index in `settings2/SettingsDestinationIndex.kt`)
  - Purpose: searchable access to all 29 settings destinations plus status/storage facts.
  - Current flow: header (version/build/storage), search over `SETTINGS_DESTINATION_INDEX` with ancestor paths; unmounted pages land on the shell filtered (per `UiCommands`); a stale string still reads "Search only — navigation not wired. The host has not connected these destinations yet." although `hostTarget()` now mounts all 29.
  - Friction: dead copy — the "not wired" text contradicts the mounted index; shell overlaps home search (#62); several destinations alias to one screen with nothing on the shell saying so.
  - 1-step candidate: remove/rewrite the stale string; make the shell the single settings search (absorbing #62's field); show the alias target on aliased rows.
  - Risk/decision needed: deep links (`shiina://settings/<page>`) are a public contract — keep them resolving identically.
  - Priority: Med — correctness of copy plus search dedupe.

- [x] 64. Advanced hub — `Route.Advanced` → `AdvancedSettings` (`settings/SettingsScreens.kt`)  <!-- done: follow-up simplification (local uncommitted diff, CI pending); before: two groups (Extensions/Other) with five rows, Developer options showing SettingsPrefs.developerOptions On/Off — a dead field (setDeveloperOptions has no caller), Environment variables subtitle-only though EnvVarsRoot publishes loadEnvNames. After: one group, one row per existing destination; Plugins keeps its live PluginStore.scan count, Runtime keeps its live SandboxPortImpl presence probe (Present/Not included), Network proxy shows the credential-free proxyRowValue() of the live SettingsPrefs.getNetworkProxy read (editor bypasses SettingsState.update, so state.* would show the pre-edit value), Developer options now shows no value instead of the dead-field On/Off, Environment variables shows the live sealed-names count (0/1/N variables via the existing loadEnvNames, values stay sealed). Targets unchanged (Feature.PLUGINS/RUNTIME/PROXY/DEV/ENV_VARS), so Route.Advanced, settings search Advanced › Developer options path, shiina://settings/advanced|developer deep links and open_* keep resolving; no new persistence keys/formats. Deferred: SettingsPage.Sandbox parent (Advanced) vs Runtime grouped as Extensions in the index — settings2 owner's follow-up, not touched here -->
  - Purpose: index for extensions/developer settings.
  - Current flow: five rows — Plugins (live count), Runtime (presence value), Network proxy (live stored value), Developer options (no value — the former snapshot On/Off was a dead field), Environment variables (live sealed-names count).
  - Friction: none remaining; a five-row index with honest values.
  - 1-step candidate: done — one group, one row per existing destination; indexes are allowed to be lists.
  - Risk/decision needed: none.
  - Priority: Low — addressed.

- [x] 65. Appearance — `Route.Appearance` → `AppearancePage` (`settings/SettingsScreens.kt`)
  - Purpose: theme mode, accent, custom background image and blur.
  - Current flow: mode/accent choices, background preview, image picker (Replace/Choose image), blur control; reached from home row "Language & appearance" and from Phone control.
  - Friction: split with Language (#66) under one home label — users land on Appearance from a row named "Language & appearance" and must hunt for locale; image replacement is a multi-tap picker flow for a cosmetic choice (acceptable, but discoverability of reset is low).
  - 1-step candidate: one "Language & appearance" page with two sections (Appearance card on top, Language below) instead of two routes.
  - Risk/decision needed: none — cosmetic grouping only.
  - Priority: Low — cosmetic surface, minor hunt cost.
  - Done (2026-12-23, local uncommitted): one page — `AppearancePage` now carries the language picker inline as its Language group (`LanguageSection` in `settings/LanguagePicker.kt`, plain column content, no nested page/scroll); `Route.Language` and `Feature.LANGUAGE` are kept as aliases landing on the same page (language group focused); no build verified locally (CI-only).

- [x] 66. Language picker — `Route.Language`/`Feature.LANGUAGE` → `LanguagePickerPage` (`settings/LanguagePicker.kt`)
  - Purpose: choose shipped locale and clock format.
  - Current flow: radio list of shipped locales + clock-format choice; also reachable inside Appearance flow; `settings2/LanguageRoot.kt` is an unmounted duplicate.
  - Friction: none in the mounted page itself (one radio list); duplication is the unwired twin.
  - 1-step candidate: already minimal — leave alone; delete-the-twin is code hygiene, not a UX flow change.
  - Risk/decision needed: none.
  - Priority: Low — page is minimal.
  - Done (2026-12-23, local uncommitted): picker content extracted to `LanguageSection` and mounted inline in the unified Appearance page (#65); `LanguagePickerPage` kept as a thin standalone host for the no-host Feature-alias case; unmounted `settings2/LanguageRoot.kt` twin deleted; no build verified locally (CI-only).

- [x] 67. Permissions — `Route.Permissions` → `PermissionsPage` (`settings/SettingsScreens.kt`)
  - Purpose: review/grant every Android permission and access family.
  - Current flow: grouped rows (needed grants, phone/personal data, access & device control) opening system settings; sub-rows jump to Phone control, App access, Folder access, Shizuku, Root, Read notifications; "Why Shiina asks" → explainer (#68).
  - Friction: long grouped list mixing real permission toggles with navigation rows to other settings pages; same destinations also reachable from Phone control (#69) and home (#62) — three doors, inconsistent groupings.
  - 1-step candidate: keep toggles here, replace navigation sub-rows with deep links into the grouped home cards; one "why" entry point (#68) suffices.
  - Risk/decision needed: permission rows must keep showing real state; never fake-grant in-app.
  - Priority: Med — trust surface; clarity matters more than brevity here.

- [x] 68. Permission explainer — `Route.PermissionExplainer` → `PermissionExplainerRoot` (`permissions2/PermissionExplainerRoot.kt`)
  - Purpose: explain what each permission is used for and what Shiina does not ask for.
  - Current flow: read-only rows with real declared/granted state per permission.
  - Friction: none found.
  - 1-step candidate: already minimal — leave alone; explanations should be a flat read-only list.
  - Risk/decision needed: claims must stay tied to manifest truth (already the design).
  - Priority: Low — nothing to collapse.

- [x] 69. Phone control (status) — `Route.PhoneControl` → `PhoneControlPage` (`settings/SettingsScreens.kt`)
  - Purpose: show whether Shiina can operate the phone and finish setup.
  - Current flow: status card ("can use this phone" / "can't yet"), Wireless debugging + USB-start cards, "Open setup" → PhoneSetup (#3), rows for Operating pace, Skip splash ads, Language & appearance.
  - Friction: duplicates #3's step content (debug cards) and #70/#93 toggles; status page and setup wizard split one job across two screens.
  - 1-step candidate: status page keeps only state + "Finish setup" (deep-linked step), with pace/ads rows removed (they live in Phone operations #70).
  - Risk/decision needed: none.
  - Priority: Med — dedupe three placements of the same switches.

- [x] 70. Phone operations — `Route.PhoneOps` → `PhoneOpsRoot` (`phoneops/PhoneOpsRoot.kt`)  <!-- done: pace-only page + splash/screen-off moved to Phone control section; old settings/PhoneOpsScreen.kt mounting + cleanup deferred to settings owner (see Done note) -->
  - Purpose: pace, per-app pace, splash-skip, screen-off/lock behavior, auto-unlock credential.
  - Current flow: Operating pace radios; Per-app pace overrides; Skip splash ads switch; Screen off and locked section (wake/unlock switch, "Auto-unlock credential" Set/Change with Save/Remove/Cancel, battery/lock-screen notes).
  - Friction: five jobs on one page; pace also appears as its own Feature page (#79) and AppPace page (#72); credential entry is a buried sub-flow inside a scrolling list.
  - 1-step candidate: page = pace only; splash-skip and screen-off move to Phone control (#69) where their prerequisites (phone control on) are already explained.
  - Risk/decision needed: auto-unlock credential handling is sensitive — any move must preserve the explicit Save/Remove confirmations.
  - Priority: High — the most overloaded settings page after #54.
  - Done (2026-12-23, local uncommitted on main): new pace-only `phoneops/PhoneOpsRoot.kt` (`PhoneOpsRoot` global radios + inline per-app cycle list, same `SettingsPrefs`/`PhoneOpsPrefs` fields); splash-skip + screen-off moved to `phoneops/PhoneSplashAndScreenOffSection.kt` (`PhoneSplashAndScreenOffSection`, plain column content for the Phone control #69 page, credential `Save`/`Remove`/`Cancel` + PIN/Password chips verbatim, blank-and-Save removes); Recovery extracted as `PhoneRecoverySection` in `PhoneOpsRoot.kt` beside the moved group ("If the lock screen cannot be handled"), not on the pace page. Deferred (owner-gated, intentionally not done here): swapping `Route.PhoneOps` mounting in `ShiinaApp.kt` to `PhoneOpsRoot`, mounting the moved section + recovery inside `PhoneControlPage` (`settings/SettingsScreens.kt`, which already has its own splash switch — mounting both would duplicate it), deleting/retiring `settings/PhoneOpsScreen.kt` + `AppPaceScreen`, and repointing `settings2` search/index focus keys (SPLASH_SKIP / LOCK_SCREEN_* currently aim at `SettingsPage.PhoneOps`). No build verified locally (CI-only per agents.md §3).

- [x] 71. App access — `Route.AppAccess` → `AppAccessScreen` (`settings/PhoneOpsScreen.kt`)
  - Purpose: block/allow Shiina per installed app.
  - Current flow: installed-apps list with per-app access toggles, Done; the Feature-key twin (`AppAccessPage` in `settings/FeaturePages.kt`) is a read-only 3-row summary (count, accessibility, overlay).
  - Friction: duplicate surfaces for one concept — interactive list (#71 route) vs read-only summary (Feature page) reachable from different doors with no cross-link stating which is authoritative.
  - 1-step candidate: Feature key opens this screen directly; delete the read-only twin page.
  - Risk/decision needed: none — same data, one editor.
  - Priority: Med — obvious dedupe once noticed.

- [x] 72. App pace — `Route.AppPace` → per-app section inside `PhoneOpsRoot` (`phoneops/PhoneOpsRoot.kt`)  <!-- done: merged into the pace-only Phone operations page with #70; Route.AppPace alias + old AppPaceScreen kept until owner swaps mounting (see #70 Done note) -->
  - Purpose: per-app operating-pace overrides over the global pace.
  - Current flow: Global pace value + per-app override list ("Per app"), reached from PhoneOps (#70).
  - Friction: third home of "pace" (cf. #70, #79) — global in #70, per-app here, standalone radios in #79.
  - 1-step candidate: pace becomes one page (global radios + per-app section) under Phone operations; remove the separate route.
  - Risk/decision needed: none — merge presentation, keep values.
  - Priority: Med — rides with #70.
  - Done (2026-12-23, local uncommitted): the per-app cycle list (Standard → Careful → Slow → follows global, `PhoneOpsPrefs.setAppPace`) is now the "Per app" section of `PhoneOpsRoot` below the global radios — no `Route.AppPace` hop needed to reach it. `Route.AppPace` and `AppPaceScreen` stay mounted as the alias until the settings owner swaps `Route.PhoneOps` mounting (see #70 Done note); `Feature.PACE` (#79) is unchanged and reads/writes the same global field.

- [x] 73. Self-check — `Route.SelfCheck` → `SelfCheckRoot` (`selfcheck/SelfCheckRoot.kt`)
  - Purpose: one-tap devicecompatibility verdict.
  - Current flow: overall verdict line, checks list, Re-run button(s); no inputs.
  - Friction: none found.
  - 1-step candidate: already minimal — leave alone; diagnostics should be one button deep.
  - Risk/decision needed: none.
  - Priority: Low — nothing to collapse.

- [x] 74. Device directories / Folder access — `Route.DeviceDirectories` + `Feature.FOLDER`/`Feature.DEVICE_DIRECTORIES` → `DeviceDirectoriesRoot` (`settings/DeviceDirectoriesRoot.kt`, package `settings2`)  <!-- done: one canonical door + title; aliases kept resolvable (see Done note) -->
  - Purpose: grant/revoke whole-folder read access (SAF) and show app directories.
  - Current flow: "Grant a folder" (system picker), granted-folders list with "Remove access" (+ confirm), "App directories (filesDir)" list with remove access; reached via three aliases (route + two Feature keys).
  - Friction: three doors, one page (aliasing is invisible to users/deep links); granted folders don't open in Files from this route (index comment notes `onOpenDirectory` stays null here).
  - 1-step candidate: one door (Permissions sub-row, #67) + tap a granted folder to open it in Files.
  - Risk/decision needed: folder grants are broad permissions — the remove-access confirm must stay.
  - Priority: Med — alias cleanup plus one missing navigation link.
  - Done (checklist #74): one canonical door and title. `permissions2/PermissionsRoot` gained the "Device directories" sub-row in "Access & device control" (`onOpenDeviceDirectories` → `Route.DeviceDirectories` in `ShiinaApp`); `Route.DeviceDirectories`, the Permissions row, and both Feature keys all mount the one `DeviceDirectoriesRoot` under the canonical "Device directories" title — the old per-key `title = Feature.FOLDER` override is gone (`FeaturePages` now branches `FOLDER, DEVICE_DIRECTORIES` to the same call). Every alias stays resolvable: `Feature.FOLDER`/`DEVICE_DIRECTORIES` remain in `Feature.all` (open_* commands, saved stacks, deep links), `Route.DeviceDirectories` stays, and the destination's search parent/keywords moved PhoneOps→Permissions with "folder access / granted folders / saf" added. Granted and app folders already opened in Files from every door (`onOpenDirectory = { push(Route.Files, it) }` at both mounts; `content://`/absolute-path params handled by the `Route.Files` mount) — verified, unchanged. The remove-access confirm dialog and SAF revoke (`TreeBrowser.revokePermission` + `RecentFolders.forget`, only from the dialog's confirm button) are untouched. No new persistence keys or formats.

- [x] 75. About — `Route.About` → `AboutPage` (`settings/SettingsScreens.kt`)
  - Purpose: version/build/device facts and project links.
  - Current flow: logo header, version/build, rows — Check for updates (→ #101), Device, Android, Storage, Shiina data, Download sources, Release notes; second card — Send feedback, Source code, Guide; license text link → #66-adjacent Licenses page.
  - Friction: duplicate About implementation exists unwired (`settings2/AboutRoot.kt` with `UpdateSheet`/`ChangelogSheet`/`FeedbackSheet`/`GroupSheet`) — two designs for one page; in the mounted page, three rows (Download sources/Release notes/Source code) all just leave the app via the same LinkPage pattern (#98–#100).
  - 1-step candidate: keep mounted page; retire the unwired twin; group external links under one "Project" card header.
  - Risk/decision needed: none.
  - Priority: Low — mounted page works; twin is code hygiene.
  - Done (2026-12-23, local uncommitted): mounted `AboutPage` kept as the one page — facts card unchanged (Check for updates/Device/Android/Storage/Shiina data), then one `GroupLabel("Project")` card holding Download sources/Release notes/Send feedback/Source code/Guide (same `Feature.*` targets; Download-sources subtitle corrected from `SOURCE_URL` to its real `NIM_URL` target); unwired `settings2/AboutRoot.kt` twin (incl. `ShiinaLinks` + its four sheets) deleted, zero external references; `Route.About`, `SettingsRoute.About`, search `About`, settings-home row, `open_*` self-screen, and Licenses untouched; no build verified locally (CI-only).

## Feature settings pages

- [x] 76. MCP servers — `Feature.MCP` → `McpServersPage` migration shim (`settings/FeaturePages.kt`) mounting the one full editor `McpServersRoot` (`mcpbridge/McpServersRoot.kt`)  <!-- done: dedupe #76; the former simple name+URL editor body is gone — McpServersPage now runs McpServerStore.migrateFromLegacy on IO once (id/name/url/enabled → id/name/endpoint/enabled, transport "http", existing ids win, legacy shiina_mcp key cleared only after the servers.json write succeeds, idempotent) then mounts McpServersRoot as the only editor (transport chips, sealed headers/OAuth, real McpProbe handshake, delete confirm, enabled switch); Feature.MCP stays in Feature.all and the SettingsHome/SettingsHomeRoot rows keep working via McpServers.countLabel/count, now the id-union of legacy + McpServerStore so a not-yet-migrated server counts once and a migrated one is not double-counted; McpConnections/PhoneToolsHost already read McpServerStore, unchanged; no new persistence keys/formats (writes existing servers.json + existing legacy key), no core change -->
  - Purpose: connect MCP tool servers to Shiina.
  - Current flow: Settings home "MCP servers" row / shell destination / `open_*` commands → `Feature.MCP` → migration shim → `McpServersRoot`: "+ Add MCP server" (Name, Endpoint URL, Streamable HTTP / Legacy SSE chips, sealed Headers lines, sealed OAuth token, Save/Cancel), per-server Probe (real core `HttpMcpEndpoint`/`LegacySseMcpEndpoint` initialize + tools/list, result persisted via `recordProbe`), Edit, Delete (confirm dialog), enabled switch read live from `McpServerStore` (`filesDir/mcp/servers.json`; enabled servers connect per run via `McpConnections`).
  - Friction: none remaining; the duplicate editors are gone.
  - 1-step candidate: done — mount `McpServersRoot` as the single editor and retire `McpServersPage`'s body (kept only as the migration shim so `Feature.MCP` still resolves).
  - Risk/decision needed: the fuller root reads/writes the same logical servers — confirmed: `McpConnections` and `PhoneToolsHost` both read `McpServerStore`, and legacy servers migrate losslessly by id before the editor shows; sealed-header/OAuth values round-trip through `SecretEnvelope` unchanged.
  - Priority: High — addressed; header secrets now have a mounted editor.

- [x] 77. Persona — `Feature.PERSONA` → `PersonaPage` (`settings/FeaturePages.kt`)  <!-- done: dedupe #77; the second persona editor (AdvancedModelPage's name-only field + "Save persona" button, writing the same SettingsPrefs personaName key) is gone — AdvancedModelPage now has one Persona ListRow linking to PersonaPage (value = state.personaName, blank → "Default"), and the one save lives in a private savePersona() helper (normalizes blank name → "Default", the same sentinel ChatModels/ChatLoopRunner check, writes both personaName + personaText through the single snapshot path, mirrors both into SettingsState incl. personaText which nothing wrote before; PersonaPage adopts the normalized name back into its field); the former raw write in PersonaPage (name passed through verbatim, state normalized) is gone so home row, prefs and prompt see one value; no new persistence keys/formats (writes existing personaName/personaText), no core change; settings2 inert Home rows unchanged (paused wheel) -->
  - Purpose: name + instructions defining Shiina's identity in new chats.
  - Current flow: Settings home "Persona" row / shell destination / `open_feature_persona` → `Feature.PERSONA` → `PersonaPage`: Name + Persona instructions (multiline), Save normalizing blank→"Default" via `savePersona` (both prefs keys + `SettingsState`); Advanced model settings opens the same page through its Persona row.
  - Friction: none remaining; the duplicate editors are gone.
  - 1-step candidate: done — `PersonaPage` is the single editor; `AdvancedModelPage` links to it.
  - Risk/decision needed: none. The settings2 plain-Home `Identity & memory` / Memory rows stay inert per the paused wheel — ungating them is a separate checklist item.
  - Priority: Low — done.

- [x] 78. Network proxy — `Feature.PROXY` → `NetworkProxyPage` (`settings/FeaturePages.kt`)  <!-- done: dedupe #78; before: the generic TextPrefPage (sole caller was PROXY) saved any text verbatim through setNetworkProxy, so a malformed address was sealed at rest then silently ignored (NetProxy parse→null = no proxy) with no feedback; the Advanced hub row also showed the stored text raw, leaking embedded user:password@ on screen, and SettingsState.networkProxy was a dead mirror (zero readers/writers) that forced the #64 hub workaround. After: dedicated NetworkProxyPage validates with the runtime's own ProxyAddress.valid (Save disabled + inline error for non-blank unparseable input; blank saves as clear), uses the shared LabeledField (#81), Clear shown when a value is saved, footer states LAN bypass + https-sandbox-only (ProxyAddress.forApp); Advanced hub row shows proxyRowValue() — credential-free ProxyAddress.display, "Not set" when blank, "Invalid address" for unparseable legacy text, never raw; dead SettingsState.networkProxy deleted. Storage unchanged: same SettingsPrefs.networkProxy sealed snapshot + NetProxy.shared.changed() pool eviction, no new keys/formats; Feature.PROXY stays in Feature.all (49-key parity) and settings2 search/deep-link target (Route.Feature:Network proxy) unchanged. -->
  - Purpose: set the http proxy for model/web requests.
  - Current flow: one validated URL field (label `Proxy address (e.g. http://host:port)`), Save (disabled while invalid), Clear when set; note already applied via `NetProxy.changed()`.
  - Friction: none remaining in the editor; the always-accepted-any-text field and the raw-credential hub label are gone.
  - 1-step candidate: done — field visibility/validity follows the runtime parser (`ProxyAddress.valid`); hub row shows the credential-free display form.
  - Risk/decision needed: none. Hiding/sanitizing the hub label never alters stored state: `setNetworkProxy` still writes the same sealed value verbatim (validation gates the save button, it does not rewrite the text), and every consumer (`NetProxy.sharedSource`, sandbox env, RootfsInstaller) reads the same key as before.
  - Priority: Low — done; smaller copy of the #51/#64 plaintext-display problem resolved.
  - Done (2026-12-23, local uncommitted on main): `settings/FeaturePages.kt` — `Feature.PROXY` now mounts dedicated `NetworkProxyPage` (shared `LabeledField`, `ProxyAddress.valid` gate with inline error, `saved` state for the Clear button, LAN-bypass/https footer); orphaned generic `TextPrefPage` deleted (sole caller was this branch; `PrefTextField` stays for Persona/Voice). `settings/SettingsScreens.kt` — `proxyRowValue(stored)` helper (parse→`display`, blank→"Not set", unparseable→"Invalid address") + Advanced hub row uses it (was raw `getNetworkProxy(...) ?: "Not set"`); dead `SettingsState.networkProxy` mirror deleted. `SettingsPureHelpersTest.proxyRowValueHidesCredentialsAndNeverShowsRaw` covers null/blank/plain/credentialed/socks5/unparseable. No new persistence keys/formats: same `SettingsPrefs.networkProxy` sealed snapshot, same `setNetworkProxy` + `NetProxy.shared.changed()`, `FeaturePages` PROXY door and `Feature.all` / 49-key parity untouched. Deferred: none for this page; the settings2 inert Advanced shell (paused wheel, unmounted) has no proxy editor of its own — its search entry already routes to `Route.Feature:Network proxy` here. No build verified locally (CI-only; compile-checked by inspection). Note: the working tree also carries another agent's uncommitted #64 AdvancedSettings simplification in the same files — preserved verbatim, this change layers on it.

- [x] 79. Operating pace (Feature page) — `Feature.PACE` → `phoneops/PhoneOpsRoot` (`settings/FeaturePages.kt` alias door)
  - Purpose: global operating pace radio choice.
  - Current flow: radio list, tap saves immediately.
  - Friction: page-level minimal, but pace also lives in #70 and #72 — the duplication is counted there.
  - 1-step candidate: already minimal — leave alone as a component; the #70/#72 merge decides which hosting page survives.
  - Risk/decision needed: none.
  - Priority: Low — component is correct.
  - Done (2026-12-23, local uncommitted on main): `Feature.PACE` now mounts the canonical pace-only `phoneops/PhoneOpsRoot` directly (`state`, `onBack`, focus `operating_pace`) — same `SettingsPrefs` global pace + `PhoneOpsPrefs` per-app overrides, no new keys/formats. This is an alias door to Phone operations labeled "Operating pace" (the Feature key/title stays resolvable for saved stacks/deep links; `Feature.all` / 49-key parity untouched). Before: duplicate `SingleChoicePage` radios (`listOf("Standard","Careful","Slow")`) writing the same field. After: one owner. Orphaned `SingleChoicePage` helper deleted (sole caller was this branch). Deferred: none for this door; home/Advanced hub row labels (`SettingsHomeRoot` "Operating pace" value) still read the same field but are presentation, not a second editor — left for the hub owner. No build verified locally (CI-only).

- [x] 80. Web search — `Feature.WEB_SEARCH` → `WebSearchRoot` (`settings2/WebSearchRoot.kt`)  <!-- done: dedupe #80; one editor (WebSearchRoot, already the sole Feature.WEB_SEARCH mount) — home row in SettingsScreens now opens it directly (was Models) with a needs-key/endpoint value via webSearchRowValue(); inside the page the endpoint field shows only for needsEndpoint providers (SearXNG), the key field only for takesKey providers masked like #51 (Show/Hide), and the whole Search-service group shows only in Provider mode (the only mode ChatLoopRunner builds); saves, sealed store, endpoint merge and test unchanged, no new keys/formats; ModelsHub Web-search row + settings2 inert HomeRoot row already pointed here (presentation only, left as-is) -->
  - Purpose: pick search provider/endpoint/key or built-in mode.
  - Current flow: Provider mode radios (Off/Built-in/Provider, tap saves `SettingsPrefs.webSearch` immediately); in Provider mode only — Endpoint URL field (SearXNG only) + saved endpoint row, Search service radios + API key field (key-taking providers only, masked with Show/Hide), "Saved search service" problem row, Save search service (sealed `websearch.json` via `WebSearchStore.save`); Test endpoint button always reachable (reachability HEAD via shared proxy client, `saveEndpoint` merge-seals legacy plaintext); footer notes reachability only.
  - Friction: none remaining in the editor; the always-visible endpoint/key pair for providers that need neither is gone, and the hub-row misroute to Models is gone.
  - 1-step candidate: done — field visibility follows the picked provider (`needsEndpoint`/`takesKey` in core `WebSearchProvider`); hub row shows the blocking problem (`Provider · <problem>`) via the existing `WebSearchStore.problem` read.
  - Risk/decision needed: key masking parity with #51 — done (masked by default, Show/Hide toggle, sealed storage unchanged; key prefill still opens the sealed value as before, now masked on screen). Hiding fields never clears in-memory state: every save still writes the same `StoredWebSearchConfig(searchProvider, endpoint, searchKey)`, and the runner gate (`getWebSearch == "Provider"` + `buildWebSearch`/`buildWebFetch`, ChatLoopRunner) is untouched.
  - Priority: Med — done; smaller copy of the #51 problem resolved.
  - Done (2026-12-23, local uncommitted on main): `settings/SettingsScreens.kt` — `webSearchRowValue(mode, problem)` helper + `SettingsHome` row now `onPlaceholder(Feature.WEB_SEARCH)` (was `SettingsRoute.Models`) with value `Provider · <problem>` when blocked, bare mode otherwise (Off/Built-in verbatim); `settings2/WebSearchRoot.kt` — `pickedProvider` from the existing wire, endpoint field gated on `needsEndpoint`, key field gated on `takesKey` with `PasswordVisualTransformation` + Show/Hide (the #51 vendor-form pattern), Endpoint/Search-service/Save groups gated on `provider == "Provider"`. No new persistence keys/formats: same `SettingsPrefs.webSearch`, same `filesDir/settings/websearch.json` fields (`provider`/`endpoint`/`apiKeySealed`), same `WebSearchStore.save`/`saveEndpoint`/`probeEndpoint`, no core change, `FeaturePages.kt` untouched (its `WEB_SEARCH → WebSearchRoot` door already canonical). Deferred: `ModelsHub` "Web search" row (already `Feature.WEB_SEARCH` ✓) could adopt the same `webSearchRowValue` for parity — presentation-only, left for that file's owner; `settings2/SettingsHomeRoot` inert row (paused wheel, unmounted) likewise. No build verified locally (CI-only; compile-checked by inspection).

- [x] 81. Environment variables — `Feature.ENV_VARS` → `EnvVarsRoot` (`settings2/EnvVarsRoot.kt`, `ui/components/Controls.kt`)
  - Purpose: sealed name/value pairs for scripts and tools.
  - Current flow: saved list (masked values, Delete per row); Add form (name + value fields), "Save variable".
  - Friction: add-form fields stay open/visible structure per page conventions — acceptable; main cost is a third "sealed values" editor (cf. MCP headers #76, key pools #54) with its own conventions.
  - 1-step candidate: adopt the shared sealed-field component once (#76/#54 fixes land); keep list + add-form shape.
  - Risk/decision needed: values are secrets — masking and delete semantics must not regress.
  - Priority: Low — shape is fine; component-level dedupe.
  - Done (2026-12-23, local uncommitted on main except EnvVarsRoot/Controls swept into 1758faf): one shared field pair in `ui/components/Controls.kt` — `LabeledField` (caption-over-field) + `SecretField` (Show/Hide toggle, masked by default, monospace when revealed) — adopted by `EnvVarsRoot`'s Add form; the private `EnvField` helper and the inline masked value field (with its own `showValue` state) are deleted. Deleting a saved variable now asks first (`pendingDelete` AlertDialog naming the variable; row tap only opens it, confirm runs the same `deleteEnv` + reload) per TEST-163 — before, the row tap deleted immediately with no confirmation. Same `filesDir/settings/env.json` + `SecretEnvelope`/`KeystoreKeyCipher` sealing, same `loadValues` consumer (ChatLoopRunner/PluginTools), same duplicate-name refusal and fail-closed save; no new keys/formats. `Feature.ENV_VARS` stays in `Feature.all` (49-key parity) and `settings2` EnvVars search/deep-link target (`Route.Feature:Environment variables`) unchanged. Deferred: the per-project env editor (`chat/DrawerActions.kt` `ProjectEnvDialog`, plain `KEY=value` rows → `ProjectStore` sealed `envSealed`) is a separate scope with its own store/runner path (`ShiinaRunExecutor` project env) and was not merged; adopting the shared fields there + in the MCP/WebSearch inline copies is follow-up for those owners. No build verified locally (CI-only).

- [x] 82. Floating capsule settings — `Feature.FLOATING`/`Feature.CAPSULE_SETTINGS` → `CapsuleSettingsRoot` (`capsule/CapsuleSettingsRoot.kt`)
  - Purpose: enable the floating capsule, hold-to-talk, and shortcut slots.
  - Current flow: overlay-permission card ("Display over other apps" with grant action), Capsule on/off switch, Hold-to-talk switch, Shortcut slots with per-slot Change → SlotPickerDialog listing saved tasks; enabling auto-starts the service.
  - Friction: permission + enable + quit-prompt-free service start in one card flow; slot assignment requires picker dialog per slot (host task picker for saved-task slots).
  - 1-step candidate: slot rows open the saved-task picker inline (same sheet pattern as composer #7) instead of a dialog; keep permission card first.
  - Risk/decision needed: overlay permission is system-gated — the explanatory card must stay before the switch enables.
  - Priority: Med — small page, dialog-per-slot tax.
  - Done (2026-12-23, local uncommitted on main; core landed in 1758faf): one owner for the capsule switch. Before: `SettingsPrefs` snapshot `floatingCapsule` (sealed JSON) and `CapsuleShortcutsPrefs.capsule_enabled` (own prefs file + live flow) were two switches — the settings page/QS tile/service/restore-wish read the latter, the settings home row + self-config narration read the former, and they could disagree. After: capsule prefs are canonical; `SettingsPrefs.getFloatingCapsule` delegates to `CapsuleShortcutsPrefs.isCapsuleEnabled`, `setFloatingCapsule` writes canonical + mirror and returns the written value, and `load`/`save` reconcile via `reconcileCapsule` (existing capsule key wins; mirror seeds it only on first-ever write — one-time migration for old self-config flips/restored backups, seeds `false` on fresh installs). `CapsuleSettingsRoot`'s switch now settles from the write-through result; `SettingsState.floatingCapsule` setter routes through the delegate when bound; `ShiinaApp` hydration reads the delegate; self-config (`chat/PhoneToolsHost.kt`) reads/writes canonical and fires the service toggle; QS tile stays capsule-prefs-only by design (mirror follows on next load/save). JSON `floatingCapsule` field kept read/write-compatible for backup/restore only — no new keys/formats. `FeaturePages.kt` untouched. Deferred: substantive #82 friction (inline saved-task picker replacing `SlotPickerDialog`, permission-card-first flow) not changed — page shape/owner's follow-up; `settings2` search split (`Capsule` vs `CapsuleEntries` in-page entries incl. focus keys with no host row yet) is the settings2 owner's follow-up, not touched here. No build verified locally (CI-only).

- [x] 83. Capsule overlay — `CapsuleContent`/`CapsuleService` (`capsule/CapsuleContent.kt`)
  - Purpose: the floating arc/pill shortcut surface itself.
  - Current flow: half-circle pill with arc slots (`ArcSlotButton`), hold-to-talk affordance; a direct manipulation surface, no forms.
  - Friction: none found at surface level.
  - 1-step candidate: already minimal — leave alone; overlays must be glanceable single-gesture UI.
  - Risk/decision needed: none.
  - Priority: Low — nothing to collapse.

- [x] 84. Connect a computer / Computer access — `Feature.CONNECT`/`Feature.COMPUTER` and `Route.Computer` → `ConnectHubRoot` (`mcpbridge/ConnectHubRoot.kt`), Computer section (`mcpbridge/ComputerRoot.kt` `ComputerSection`)  <!-- done: hub dedupe #84/#103/#104/#105; former `ConnectComputerPage`/`ComputerRoot` pages removed, facts+commands now hub sections -->
  - Purpose: prepare phone-side computer control (debug state, pairing, manual commands).
  - Current flow: two screens — Feature page (device debug states, pairing commands, copy helpers) and ComputerRoot (preference-only banner "gates nothing", "Use from other AIs" entry, developer-option status cards, manual `adb pair`/`adb connect` commands, link to task log); both repeat PhoneSetup (#3) and Developer options (#86) facts.
  - Friction: triple placement — debug/pairing guidance exists in #3, here, and #86; ComputerRoot honestly says its preference gates nothing while presenting as a control page (dead-end-feeling).
  - 1-step candidate: one Computer access page: status cards (linking to #3 steps when incomplete), manual commands, and links onward to Companion (#103) / Use from other AIs (#105) / task log (#106).
  - Risk/decision needed: copyable adb commands are the honest path on phones without pairing glue — keep them verbatim-available.
  - Priority: High — three surfaces teach the same setup three ways.

- [x] 85. Read notifications (Proactive) — `Feature.NOTIFICATIONS` → `ProactiveRoot` (`settings2/ProactiveRoots.kt`): one scroll page (switch, Access deep-links, read-apps picker, producer, Diagnostics + Triage + Recent inbox sections, Needs you, Digest, While you were away, Rules, Recorded notifications)  <!-- done: dedupe #85 + IMP-065; before: diagnostics hid behind an in-page swap (`showDiag` → `ProactiveDiagRoot`), the fuller `NotificationCenterRoot` was orphaned/unreachable, and its `DigestPool()`/`ContactPool()` verdict-0 stub rows implied wired digests. After: one mounted page with diagnostics as sections (no swap; `SettingsPage.ProactiveDiag` row/search already targeted `Route.Feature:Read notifications`, so deep links land here directly — index unchanged), Notification access row deep-links to the system listener page (Post/App-notification/Battery rows on the same Access card, all re-read on ON_RESUME via one `refreshTick`), read-apps row opens an inline picker (candidates = whitelisted ∪ recorded packages, edits via `ProactiveRuntime.setAppReading` — its first UI caller), and `NotificationCenterRoot` is now a thin alias delegating to `ProactiveRoot` (same signature). Whitelist (`proactive-allow.json`), rules (`rules.json` read-time filter), watermarks (`watermarks.json`, now actually written by `mirrorWatermarks`), recorded list (`ShiinaNotificationListener.snapshot()` only) and the switch (persist + `setEnabled`, off = P193 cleanup, kept visible in the Triage card) are the unchanged single owners; no new keys/formats. Needs-you rows go through the new `FeaturePage(onOpenHints)` host callback (ShiinaApp opens the hint talk, same as the capsule). Privacy: gate-before-read, off-state cleanup and honest empty states untouched. -->
  - Purpose: opt into notification-reading digests and inspect its diagnostics.
  - Current flow: explanatory card; switches (Read notifications — requires system Notification access first, Notice producer); Read-apps whitelist ("None chosen"); Diagnostics entry swapping in `ProactiveDiagRoot` (listener state, counts, triage log, Retry failed triage, off-state cleanup); Recent inbox list.
  - Friction: diagnostics is a second screen hidden behind an in-page swap; "grant Notification access first" sends users to Permissions (#67) mid-flow; whitelist choice ("None chosen") has no entry affordance on the row itself in-page.
  - 1-step candidate: Notifications access row deep-links to the system grant and back with state refreshed; diagnostics becomes a linked route, not a swap.
  - Risk/decision needed: notification reading is privacy-sensitive — keep the off-state cleanup behavior and its visibility.
  - Priority: Med — trust surface with a buried diagnostic level.

- [x] 86. Developer options — `Feature.DEV` → `DeveloperOptionsRoot` (`diagnostics/DeveloperOptionsRoot.kt`)
  - Purpose: logging/run-recording toggles and trace export config.
  - Current flow: switches (Verbose loop log, Record run history, Record chat debug transcript → opens `ChatDebugViewerRoot` live viewer, Mock location preference-only, Capture screenshots preference-only); traces fields (endpoint, custom header name/value).
  - Friction: live vs preference-only switches look identical (two switches explicitly do nothing yet); traces header name+value is a raw pair for a niche export; debug viewer is an in-page swap.
  - 1-step candidate: badge preference-only switches "Not wired yet" inline (copy already admits it in comments, not UI), and collapse traces fields behind one "OTLP export" expansion.
  - Risk/decision needed: none — labeling only, no behavior change.
  - Priority: Med — honesty labeling is cheap and immediate.

- [x] 87. Diagnostics — `Feature.DIAGNOSTICS` → `DiagnosticsSheetRoot` (`diagnostics/DiagnosticsSheetRoot.kt`)
  - Purpose: copyable device/log facts for bug reports.
  - Current flow: device facts (Android/App/Storage/Key injection), recent diag-log + agent-screen lists, Clear log (confirm), copy + bundle export.  <!-- done: dedupe #87 + IMP-063 Diagnostics half; one fact set ([DiagnosticsFacts] lines/headerLines/counts + one [formatDiagTime]) backs the sheet rows, the clipboard payload and the bundle (previously three re-derivations, two identical MMM d, HH:mm:ss formatters, and sheet facts re-read in the copy builder); one [RingSection] renderer for both rings (label/empty/rows/stored-count footer); counts everywhere are the full stored sizes ([DiagLog.size], [AgentScreenLog.size]) — dialog/footer/enablement never the capped 50-row display list (IMP-063). Copy is always enabled (facts + both full rings, redacted like the bundle; before: disabled while `DiagLog` was empty, dropping agent-screen + key-injection). Clear's confirm now names both rings' full stored counts and clears both (before: 50-capped count, diag ring only — agent-screen lines survived "Clear log"). Bundle keeps its own last-failed-run section and per-line redaction; sheet empty states, 50-row windows, ring caps/formats and all storage keys untouched, no new persistence. -->
  - Friction: display counts and the confirm dialog restated the capped list size as the stored count; Copy was disabled on an empty diag ring even with agent-screen lines present.
  - 1-step candidate: done — read + copy + clear remains the complete job, now on one fact set.
  - Risk/decision needed: clear-log confirm stays.
  - Priority: Low — done.

- [x] 88. Run records — `Feature.RUN_RECORDS` → `RunRecordsRoot` (`runrecords/RunRecordsRoot.kt`): one page, one "Run statistics" umbrella (`RunStatisticsSection` = records counts + `(metrics)` aggregate subsection), Stored runs list, detail, Send traces (OTLP), Playback  <!-- done: statistics dedupe #88 followup + reload-on-resume (fe5570d); former two stacked "Run statistics" / "Run statistics (metrics)" blocks are now one umbrella so the page reads as one history, both stores still read exactly as before (records.json counts/averages and run-metrics.jsonl ranges/split/export, each keeping its honest empty state), list→detail→playback flow, honest empty states and OTLP copy untouched, stores/formats/keys unchanged, no new persistence -->
  - Purpose: stored run history with detail, playback and export.
  - Current flow: records list; detail (status, duration, started/ended, model, tools, identifiers), Send traces (OTLP), Playback; honest empty state.
  - Friction: none found; read-mostly history with two exit actions.
  - 1-step candidate: already minimal — leave alone; history browsing is correctly list→detail.
  - Risk/decision needed: none.
  - Priority: Low — nothing to collapse.

- [x] 89. Keep-alive — `Feature.KEEPALIVE` → `KeepAliveRoot` (`keepalive/KeepAliveRoot.kt`)  <!-- done: dedupe #89; battery/exact-alarm/notification rows removed (Permissions owns those grants — one owner per system fact), Keep-alive keeps service/manifest rows + Start/Stop + Doze explainer + pointer row; KeepAliveService/readState/tests untouched; search finds it via Permissions keywords -->
  - Purpose: show why Android keeps Shiina's process warm.
  - Current flow: service + manifest rows, pointer to Permissions for battery/exact alarms/notifications, Start/Stop, Doze explainer.
  - Friction: three rows duplicated Permissions verbatim (same reads/intents) — now one owner.
  - 1-step candidate: done — service lifecycle here, grants on Permissions.
  - Risk/decision needed: none — Doze explainer kept; readState fields retained for tests/service, just not re-displayed.
  - Priority: Low — done.

- [x] 90. Backup & data — `Feature.BACKUP` and `Feature.BACKUP_ZIP` (alias key) → `BackupHubRoot` (`backup/BackupHubRoot.kt`): one page, `RestoreGate` pending banner, Portable file (.zip) section, On this phone section, Storage section in one scroll  <!-- done: hub dedupe #90/#91; former `BackupPage` entry-step swap (`showPortable` → `BackupScreen`) removed, both engines are sections now; single `RestoreOverwriteDialog` for both restores; overwrite/sha256/sealed copy kept prominent in both paths; storage sizes/clear kept as its own section; engines/formats/storage untouched, no new persistence -->
  - Priority: Med — data-safety screen; clarity over brevity.

- [x] 91. Portable backup — `Feature.BACKUP_ZIP` (alias) → `BackupHubRoot` (`backup/BackupHubRoot.kt`), portable section (`PortableBackupSection`); `BackupScreen` retained as a thin alias mounting `BackupHubRoot`  <!-- done: hub dedupe #90/#91 with #90; Export/Share/Import rows are now the Portable file section of the one Backup page, Storage cleared in its own section below; "Nothing is overwritten until you confirm; sha256 is verified first" kept as the import gatekeeper copy, engine still refuses unverified zips before swapping -->
  - Priority: Med — rides with #90.

- [x] 92. Token usage — `Feature.TOKEN` → `TokenUsagePage` (`settings/FeaturePages.kt`)  <!-- done: dedupe #92; the third "Summary" row (usageLabel of the same two fields) restating Calls+Tokens verbatim is gone — the page now shows the two facts once (Calls / Tokens, thousands-formatted); the Models hub row and ConversationUsageSheet keep reading the same SettingsPrefs tally, usageLabel kept for them; writer (ChatModels.noteModelUsage → addUsage), keys, snapshot JSON and backup format untouched, no new persistence; core UsageLedger stays the proactive-only budget store (disjoint writer, 400-day prune) — unifying it with this all-time main-chat tally deferred as a format/semantics change, not a display dedupe -->
  - Purpose: local call/token tally (no billing server).
  - Current flow: two read-only rows (Calls, Tokens) + honest footer; hub row subtitle and chat usage sheet show the same tally.
  - Friction: the Summary row duplicated the two rows above it verbatim — now one display.
  - 1-step candidate: done — two labeled facts, footer keeps the no-billing-server scope.
  - Risk/decision needed: none — read-only page; merging the core ledger needs its own owner decision (see deferred).
  - Priority: Low — done.

- [x] 93. Skip splash ads — `Feature.SKIP_ADS` → `phoneops/PhoneSplashAndScreenOffSection` under "Phone control" (`settings/FeaturePages.kt` alias door)
  - Purpose: auto-tap Skip on app splash screens Shiina opens.
  - Current flow: single switch page with description and "Saved on this device" footer; precondition copy notes phone control must be on. The same switch also exists inside Phone operations (#70).
  - Friction: page-level minimal; placement duplicated with #70 (counted there).
  - 1-step candidate: already minimal — leave alone as a component; #70 merge decides the surviving home.
  - Risk/decision needed: none.
  - Priority: Low — component is correct.
  - Done (2026-12-23, local uncommitted on main): `Feature.SKIP_ADS` now mounts the canonical Phone control splash/screen-off group (`phoneops/PhoneSplashAndScreenOffSection`, the same section `PhoneControlRoot` mounts at `Route.PhoneControl`) inside a `PlainPage` titled "Phone control" with the `splash_skip` focus key wired to `focusTargetY` — same `SettingsPrefs.skipSplashAds` field, same screen-off/credential confirmations, no new keys/formats. This is an alias door to Phone control labeled "Skip splash ads" (Feature key/title stays resolvable; `Feature.all` parity untouched). Before: duplicate `TogglePage` switch writing the same field. After: one owner. Orphaned `TogglePage` helper + its sole unqualified `ShiinaSwitch` import deleted (fully-qualified use elsewhere kept). Deferred: `settings2` search `SPLASH_SKIP` already aims at `SettingsPage.PhoneOps`/`Route.PhoneOps` (pace page) — repointing that focus target to Phone control is the settings2 owner's follow-up, not touched here. No build verified locally (CI-only).

- [x] 94. Plugins — `Feature.PLUGINS` → `PluginsPage` → `PluginRegistryRoot` (`settings/FeaturePages.kt`, `pluginsapp/PluginRegistryRoot.kt`)
  - Purpose: import/enable/delete plugins (zip/folder) with disclosure consent.
  - Current flow: summary page (installed count/list, enabled state, "Manage plugins") swaps to registry root: Import plugin zip, folder import, installed list (Details with capabilities, Enable plugin / Keep paused consent, Delete), per-plugin detail dialog.
  - Friction: two-step requirement — summary → Manage → import/enable; consent ("Enable plugin" vs "Keep paused") is a dialog decision inside a detail dialog.
  - 1-step candidate: summary page becomes the registry (import + list + enable inline); consent stays as the enable confirm with capability list shown first.
  - Risk/decision needed: plugin code execution consent is a real security gate — keep capabilities visible before enabling; never one-tap enable from import.
  - Priority: Med — security UX must stay explicit while layers merge.

- [x] 95. Runtime / Sandbox — `Feature.RUNTIME` → `RuntimePage` + internal `SandboxRoot` (`settings/FeaturePages.kt`, `settings2/SandboxRoot.kt`)
  - Purpose: sandbox/workspace facts and settings.
  - Current flow: RuntimePage facts (sandbox port present, workspace path/quota, clear) with an in-page swap to `SandboxRoot` (Allow sandbox networking switch, workspaces list reading state).
  - Friction: facts page + settings sub-page swap for one "sandbox" concept; the home/advanced value ("Present"/"Not included") repeats the probe.
  - 1-step candidate: one Runtime page: status card, networking switch, workspaces list, danger zone (clear) — no swap.
  - Risk/decision needed: clearing workspace is destructive — keep its confirm in the merged page.
  - Priority: Med — small page, obvious merge.

- [x] 96. Root — `Feature.ROOT` → `RootScreen` (`settings/ui/RootScreen.kt`)  <!-- done: dedupe #96; ONE helper row owns the start authorization state — the former inert "Root status" card (ROOT_AVAILABLE + rootStatusLine) restated the same startGrant with a subset subtitle ("Authorized…" / "su was found…"), and the helperRow variant had no caller (sole mount FeaturePages always showed it). After: helper row unconditional (ROOT_START + rootStartLine + tap), dead copy/helperRow removed; su-absent branch, commands switch + warning dialog and every RootControl call (refresh/requestStart/setCommands) unchanged. The "su was found" fact survives in ROOT_NOTE on the same card. No route/key/format change: Feature.ROOT, SettingsPage.Root -> Route.Feature:Root and UiCommands open_root / open_feature_root keep resolving to the same page. -->
  - Purpose: show su availability honestly.
  - Current flow: "su" status row ("No su binary found… root is unavailable" when absent), explanation, Cancel/back; Phone control helper row (tap-to-authorize) + separate Root commands switch.
  - Friction: the inert status card duplicated the helper row's startGrant display — now one display.
  - 1-step candidate: done — one helper row, one commands switch.
  - Risk/decision needed: none — no grant is faked or auto-tapped; commands still need the warning dialog + su answer before RootControl.setCommands(true) runs.
  - Priority: Low — done.

- [x] 97. Messaging channels — `Feature.MESSAGING` → `ChannelSetupRoot`/`ChannelEditorRoot` (`channels/ChannelSetup.kt`)
  - Purpose: connect Telegram/Discord/Slack/WeChat and control owner delivery and groups.
  - Current flow: channel list with status/last-test lines; per-channel editor — credentials fields, Connect switch ("Saving alone does not enable it"), Pairing section (code, invite/DM links), Test message action (gated on Connect on + owner chat set), Owner delivery (channel id field + Bound state), Groups switches.
  - Friction: sequential gating — test requires Connect on AND owner set AND saved, explained only via inline status sentences; credentials + pairing + groups are three jobs in one long editor; four channel types share the editor with vendor-specific fields.
  - 1-step candidate: editor stepper-lite: 1 Credentials → 2 Connect & pair (with the test button enabled as each prerequisite lands, inline) → 3 Delivery/groups, each section collapsible after completion.
  - Risk/decision needed: bot tokens are secrets (sealed) and pairing codes are credentials — keep both explicit; do not auto-enable Connect on save.
  - Priority: High — the most gated single form in the app after #51/#14.

- [x] 98. Source code — `Feature.SOURCE` alias → `ExternalLinkRedirect` (`settings/FeaturePages.kt`); About row opens directly via `SettingsLinks.open` (`settings/SettingsScreens.kt`)  <!-- done: dedupe #98/#99/#102; before: About "Source code" row pushed Route.Feature:Source code, mounting LinkPage which auto-fired ACTION_VIEW then showed an "Opens in" row + Open again button — two steps for one external hop, and the page stayed on the stack behind the browser. After: the row calls SettingsLinks.open(context, SettingsLinks.sourceCode()) directly (one door, one place building the intent); the Feature key stays in Feature.all so saved stacks / UiCommands open_source-code / open_feature_source-code keep resolving — landing on it re-opens once and pops straight back (ExternalLinkRedirect; host onOpenExternalLink override null by default). LinkPage and its private openLink are deleted; SettingsLinks.open is the single intent owner (OpenUrl→ACTION_VIEW, SendEmail→ACTION_SENDTO w/ mailto(), Unavailable→no-op, all runCatching). No new keys/formats, no persistence touched. -->
  - Purpose: open the upstream source in the user's browser.
  - Current flow: About "Source code" row opens the URL directly; a stale `open_source-code` command / saved stack re-opens once and pops back to About.
  - Friction: the LinkPage hop (auto-open page + Open again) is gone — no duplicate page for a one-tap external link.
  - 1-step candidate: done — one tap from About.
  - Risk/decision needed: none — external open only; Unavailable stays an honest no-op.
  - Priority: Low — done (rides with #99/#102 as one family fix).

- [x] 99. Download sources — `Feature.DOWNLOAD` alias → `ExternalLinkRedirect` (`settings/FeaturePages.kt`); About row opens directly via `SettingsLinks.open` (`settings/SettingsScreens.kt`)  <!-- done: dedupe #98/#99/#102; same family fix as #98 with SettingsLinks.downloadSources() (NIM_URL target unchanged, About subtitle already showed NIM_URL). Placement dedupe already counted in #75. -->
  - Purpose: open where Shiina builds can be downloaded.
  - Current flow: About "Download sources" row opens directly; `open_download-sources` / saved-stack alias re-opens once and pops back.
  - Friction: none in-page (placement dedupe counted in #75); the LinkPage hop is gone.
  - 1-step candidate: done — one tap from About.
  - Risk/decision needed: none.
  - Priority: Low — done (rides with #98/#102).

- [x] 100. Release notes — `Feature.RELEASES` → `ReleasesPage` (`settings/FeaturePages.kt`)
  - Purpose: show what changed in Shiina releases.
  - Current flow: FeaturePage branch mounts `ReleasesPage` (internals not line-read this pass); reached from About (#75).
  - Friction: none found at branch level.
  - 1-step candidate: already minimal — leave alone, provisional pending line-read.
  - Risk/decision needed: confirm during implementation whether content is in-app or external (affects #75 grouping).
  - Priority: Low — provisional.

- [x] 101. Update — `Feature.UPDATE` → `UpdateAppPage` (`update/Updater.kt`)  <!-- done: 2026-12-23, local uncommitted, dedupe #101; before: two pipelines for one job — UpdateAppPage (one-tap, UpdateDownloadService foreground download, verifyApk signature gate before install) plus UpdateRootSection on the Releases page (manual check, RadioRow asset picker, in-page downloadAsync leaving the page cancels it, install with no verifyApk gate). After: UpdateRootSection deleted; ReleasesPage mounts UpdateAppPage with the mirrors entry swapped in-page (same UpdateMirrorsRoot swap, now over the canonical page); UpdateAppPage gains only a check-status line (up-to-date via <mirror> / available / failed-on-every-mirror) and an optional "Update mirrors" row — no SignatureGate, copy or flow change; the pipeline itself (mirrors in order -> preferredApk -> service download+verify -> verifyApk -> ACTION_VIEW installer handoff; INSTALL_NOT_ALLOWED_HELP + "Open install permission" deep link; UpdateReadyCapsule + UpdateAvailableDialog unchanged) is untouched. Feature.UPDATE/RELEASES keys, About rows and open_* commands keep resolving. -->
  - Purpose: check, download, verify and install an updated APK in-app.
  - Current flow: About "Check for updates" row (#75) → `Feature.UPDATE` → `UpdateAppPage`: auto-check on open → one swapping primary button (Checking… / Update to <tag> / Install <tag> / Check updates) → `UpdateDownloadService` foreground download (notification progress + Cancel, wake lock, 3 attempts) → `verifyApk` (same package + same signing key + newer) → system installer (`ACTION_VIEW`, never silent). `Feature.RELEASES` mounts the same page with its "Update mirrors" row enabled (`UpdateMirrorsRoot` swapped in-page). Startup popup (`UpdateAutoPromptHost` → `UpdateAvailableDialog`, suppressed while this page is open) and ready capsule (`UpdateReadyCapsule`) share the same service download.
  - Friction: none remaining; one pipeline, one download engine, one signature gate.
  - 1-step candidate: done — one pipeline page; entries deduped (About row + RELEASES alias, both to `UpdateAppPage`).
  - Risk/decision needed: none — install handoff stays a system step (never silent-install); signature verification (`verifyApk` + SHA-256 digest in `Updater.download`) and its copy stay, now enforced on every entry (the deleted section skipped `verifyApk`).
  - Priority: Med — done.

- [x] 102. Send feedback — `Feature.FEEDBACK` alias → `ExternalLinkRedirect` (`settings/FeaturePages.kt`); About row opens directly via `SettingsLinks.open` (`settings/SettingsScreens.kt`)  <!-- done: dedupe #98/#99/#102; same family fix as #98 with SettingsLinks.sendFeedback() (SendEmail→mailto: ACTION_SENDTO, subject from SettingsLinks.mailto unchanged; nothing is sent to a Shiina server). -->
  - Purpose: mail/report to the upstream project.
  - Current flow: About "Send feedback" row opens the mail app directly; `open_send-feedback` / saved-stack alias re-opens once and pops back.
  - Friction: none found; the LinkPage hop is gone.
  - 1-step candidate: done — one tap from About.
  - Risk/decision needed: none.
  - Priority: Low — done (rides with #98/#99).

## Companion, relay, connect-AI

- [x] 103. CLI companion — `Route.Companion` → `ConnectHubRoot` (`mcpbridge/ConnectHubRoot.kt`), companion section (`companion/CompanionRoot.kt` `CompanionSection`)  <!-- done: hub dedupe #84/#103/#104/#105; standalone page removed, token/LAN/port/probe/install now hub sections; drawer item removed -->
  - Purpose: expose this phone's task API to a computer CLI/skill.
  - Current flow: Access token (masked, Rotate), LAN-access switch, Port field (1024–65535, applies next start) + Set, LAN URL + Copy connect command, transport-health/probe status, install section (CLI + Skill folder copy/layout), local server Start/Stop with bound-port/recent-clients facts, links to Relay and Computer pages.
  - Friction: button cluster — token, network, port, copy, install, server controls and two outbound links share one page; port change needs a restart caveat mid-form; "No server holder was passed" honest-but-dead states appear when host wiring is absent.
  - 1-step candidate: two states — Not running (Generate token → Start server, one primary flow) and Running (status, copy command, stop) — with port/LAN under one Advanced expansion.
  - Risk/decision needed: token rotation invalidates clients — keep its confirm/visibility; LAN bind warning copy must stay.
  - Priority: High — developer-facing but the densest button cluster outside #54.

- [x] 104. Relay — `Route.Relay` → `ConnectHubRoot` (`mcpbridge/ConnectHubRoot.kt`), relay section (`mcpbridge/RelayRoot.kt` `RelaySection`)  <!-- done: hub dedupe #84/#103/#104/#105; duplicate Local-server card removed, hub carries the one card -->
  - Purpose: pair this phone with a self-hosted gateway.
  - Current flow: Gateway field, Pair token field, Device name, Pair action (gateway pair call, sealed result), status/probe facts, local-server facts repeated from #103.
  - Friction: overlaps #103's server-status section verbatim in purpose; pairing code entry is a bare field with failure text as the only guidance.
  - 1-step candidate: Relay becomes a section of Companion (#103) — "Gateway pairing" — sharing the server-status block instead of duplicating it.
  - Risk/decision needed: pair tokens are credentials — keep sealed handling and explicit Pair action.
  - Priority: Med — merge candidate with #103.

- [x] 105. Use from other AIs — `Route.ConnectAi` (drawer "connect") → `ConnectHubRoot` (`mcpbridge/ConnectHubRoot.kt`), connect-AI section (`mcpbridge/ConnectAiRoot.kt` `ConnectAiSection`)  <!-- done: hub dedupe #84/#103/#104/#105; drawer "connect" is now the one hub page; route enum retained as alias -->
  - Purpose: let external AIs (Claude Code, claude.ai, etc.) hand tasks to this phone.
  - Current flow: Tailscale path (Sign in / Open sign-in / Open Funnel / Sign out, public address shown), "Other ways" (USB/Wi-Fi/gateway), Add-a-new-AI form (header value, Authorization code; needs public address + remote access on), Connection instructions, Connected AIs list with Remove, capabilities list; repeated "No server holder was passed" caveats.
  - Friction: three connection paths (Tailscale, USB/Wi-Fi, gateway) presented as parallel full flows; the add-AI form's prerequisites are stated after the fields; capabilities list appears on both this page and ComputerRoot (#84).
  - 1-step candidate: choose-your-path segmented control (Tailscale recommended first) with prerequisites as the first card of each path; capabilities list lives here only.
  - Risk/decision needed: Authorization codes are live credentials — keep them masked and per-connection revocable (Remove already exists).
  - Priority: High — the drawer’s first item deserves a path-picker, not three stacked flows.

- [x] 106. Computer task log — `Route.McpTaskLog` → `McpTaskLogRoot` (`mcpbridge/McpTaskLogRoot.kt`)  <!-- done: 2026-12-23, local uncommitted; already-minimal audit screen simplified in place, no route/core/storage change: title "Computer tasks" → "Computer task log" (matches the hub row); intro paragraph + floating "Clear log…" button + bespoke inline confirm (text + 2 buttons) → the Clear action is the trailing danger row of the list card itself, its confirm is the standard AlertDialog idiom (EnvVars/provider-remove shape; dismiss/Keep log changes nothing, confirm runs the same log.clear() + reload tick); empty state is now a ListRow like every sibling list page; the duplicated facts (newest-first/redaction/never-blocks in the intro, file/newest-100 in the footer) merge into one FooterNote. Confirm stays — audit-trail deletion. Core RemoteTaskLog (newest-100, dedupe by taskId, redacted summary), the filesDir/mcp/remote_task_log.json path/format, Route.McpTaskLog and both hub mounts are untouched; no new persistence keys/formats. No local build (CI-only). -->
  - Purpose: audit tasks a computer started on this phone.
  - Current flow: newest-first list (transport, source, goal summary; chat-started tasks excluded, stated) in one card titled "Computer task log"; trailing danger "Clear log" row opens the standard confirm dialog; one merged footer note (file, newest 100, redaction, never-blocks).
  - Friction: none remaining — the clear affordance and its confirm now use the shared danger-row + AlertDialog shapes instead of a bespoke inline confirm.
  - 1-step candidate: done — list + confirmed clear is the whole page; nothing else to collapse.
  - Risk/decision needed: clear-log confirm kept (audit trail deletion); dismiss = keep log, unchanged outcome.
  - Priority: Low — addressed.

## Shared chrome & system

- [x] 107. Shared chrome — `PlainPage`/`TopBar`/`GroupCard`/`ListRow`/`SearchField`/controls (`ui/components/Controls.kt`, row shapes/slots in `ui/components/RowShapes.kt`/`RowSlots.kt`)
  - Purpose: consistent page scaffold, rows, fields and buttons everywhere.
  - Current flow: every settings/feature page composes the same primitives (title/back header, grouped cards, labelled rows, search field, primary button); drawer uses glass variants (`chat/DrawerGlass.kt`).
  - Friction: none found in the primitives themselves; bespoke headers (chat, browser) are justified by their jobs.
  - 1-step candidate: already minimal — leave alone; one design system is the simplification.
  - Risk/decision needed: none — changes here multiply everywhere; treat as frozen unless a primitive is missing.
  - Priority: Low — exemplary consistency.

- [x] 108. Quit prompt — `QuitPrompt` (`ui/components/QuitPrompt.kt`, shown from `ShiinaApp.kt` on root back)
  - Purpose: prevent silently killing running work when leaving the app.
  - Current flow: two-choice dialog — "Move to background" (keeps task running) vs "Close" — with copy that adapts to whether a task is actually running (`stopsWork`).
  - Friction: none found; the one confirm-dialog that earns its existence.
  - 1-step candidate: already minimal — leave alone; consequence-bearing exits warrant a choice.
  - Risk/decision needed: none — preserve the adaptive copy.
  - Priority: Low — model dialog.
