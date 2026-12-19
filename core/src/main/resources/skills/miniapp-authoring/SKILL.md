---
name: miniapp-authoring
display: Build a mini app
description: Use when the user wants to build or edit a long-lived mini tool (ledger, checklist, tracker): how to write the manifest, assemble the UI, and patch incrementally
aliases: ["build a mini app", "make a mini tool", "make a ledger", "make a checklist", "make a tracker", "edit mini app", "add a feature to a mini app", "mini app"]
terms: ["mini app", "mini tool", "ledger", "checklist", "tracking", "check-in", "record", "watch prices", "pickup code", "add field", "edit UI"]
---
## When to build one

- Build a mini app when the user wants a small tool they will record into and look at repeatedly (a ledger, checklist, check-ins, tracker, price watch, pickup codes), or when they say 'turn that into a mini app'.
- For a one-time result (compute one tally, tidy a table, make one file), just deliver it; do not build a mini app. User preferences and facts ('I do not eat cilantro') go into memory; how to do a class of tasks from now on is a skill.
- If an existing mini app can do it, use that first (it is in the opening mini-app index, or `miniapp_open` without an id lists all); to add a feature, edit it -- never build a second one for the same thing.
- Creating and editing go only through `miniapp_save`. If that tool is not at hand, tell the user honestly that it cannot be changed this time; never claim it is done.

## Two things to clarify first

When the user has only said one line ('make me something to record expenses'), use `ask_user` to clarify the one or two points that most affect the approach; do not re-ask what they already stated:

1. **What to record, what to view**: which fields each record has (amount, category, date, note ...), and what summaries or charts they want to see.
2. **Where the data comes from**: the user records in the UI themselves, Shiina records in chat at their request, or it is recorded automatically (on a schedule from a webpage or app, or when a notification from some app arrives). Only automatic recording needs a data source.

Once clarified, build it; do not read the whole manifest back to the user for confirmation.

## The app.json manifest

The whole manifest is one JSON object. Unknown keys are rejected; default values need not be written.

- schema: write 1.
- name: a short human-readable name. description: one human-readable sentence.
- forShiina: one or two sentences for Shiina ('when to use it, which action'), entering the opening index; only the first 60 characters show, so put the important part first; when amounts are involved, state the currency (e.g. 'amounts are in yuan').
- tables: table name -> `{"columns": {column name -> column declaration}}`. Table and column names start with a lowercase letter, use only lowercase letters, digits, and underscores, at most 40 characters. Every table automatically gets _id, _created, _updated (milliseconds), and _source (who wrote it); never declare them yourself.
- Column declaration: type is required; required (mandatory, default false); default (fallback value; time may be "now", date may be "today"); values (the enum's allowed values, required); ref (which table of this app a ref column points to).
- actions: action name -> action declaration (action names follow the same naming rules). Writing data goes only through actions: the UI, Shiina, data sources, and scripts alike.
- feeds: data sources (omit when there are none).
- uses: extra capabilities used (omit when there are none).
- ui: the UI entry point, default ui/index.html. lib: component-library version, default 1, need not be written.

### Column types

| type | Stored in the database | Given when writing through an action |
|---|---|---|
| text | Text | A string |
| number | A number | A number |
| money | An integer, hundredths of the major unit (called 'cents' below: 12.5 is stored as 1250) | In the major unit (yuan, dollars, euros ...), e.g. 12.5 |
| bool | 0 / 1 | true / false |
| time | A millisecond timestamp | "now", a local time "2026-11-30T12:00", milliseconds, or just a date / "today" (midnight that day; as a filter bound it compares against that whole day, see filters) |
| date | yyyy-MM-dd text | "2026-11-30" or "today" |
| enum | One of values | One of values |
| ref | The _id of a row in another table | An integer |
| json | JSON text | Any JSON |
| file | A relative path under data/files/ | A relative path (the UI picks one with shiina.ui.pickFile) |

### Action kinds

Every action needs a title (human-readable name) and a kind.

| kind | What it does | What to write |
|---|---|---|
| insert | Inserts one row, validating by column, using defaults for missing columns | table; params optional: only accept these columns (omit to accept all columns); if written, must include required columns that have no default |
| update | Updates the given columns by _id | table; params optional: only these columns may be changed |
| delete | Deletes one row by _id | table |
| query | Fetches rows by condition | table, filters, orderBy, limit (1 to 1000) |
| aggregate | Grouped summary | table, groupBy, count: true, sum / avg / min / max (lists of column names), filters; output columns are named count, sum_<column>, avg_<column> ... |
| ask_shiina | Dispatches the goal to Shiina as a task with the user present | goal, params; uses must include task |
| ai | Calls a lightweight model once | prompt, params; then optional: the model's returned JSON is passed as parameters to this write action; uses must include ai |
| script | Runs a Python script from the package in a sandbox | file, inputs, writes; uses must include script |

- filters: parameter name -> "<column> <comparison operator>", operators are = != < <= > >= like, e.g. `"from": "at >="`; whichever parameters are given at call time add their conditions. When a time-column bound is given as a date only, the operator is literal and compares against that whole day: < is before that day, <= runs to the end of that day, > is after that day, >= starts at that day's 00:00; so to include a given day in 'up to day X', write <= (`"to": "at <="`). orderBy is written as "<column>" or "<column> desc".
- In goal and prompt, {{parameter name}} fills in this call's parameters. **Every {{name}} must be listed in this action's params**, or it will not save. Templates only fill values; they cannot build SQL.
- ask_shiina is for buttons on the UI (shiina-ask): Shiina calling it herself is refused -- just do the work directly. In the goal, state where to look, which write action to call afterwards with `miniapp_run`, and how to fill its parameters.
- When ai has a then, the prompt asks the model to return only one JSON object whose keys are that write action's parameters.
- script: file is a Python file under scripts/ in the package, saved along with files. inputs maps names -> read-only SQL, run beforehand and written together with the call parameters into one JSON file whose path is the script's first argument, shaped {"params": ..., "inputs": {name: {"columns": [...], "rows": [...]}}}. The script never touches the database; it only prints {"writes": [{"action": write action, "params": {...}}], "message": "one explanatory sentence"} as the last line of standard output; writes may only contain write actions listed in the action declaration's writes, as one batch, with a 60-second limit. Money in inputs is in cents (hundredths); convert parameters back to the major unit when writing them. UI buttons use <shiina-run>: a phone without a sandbox cannot run scripts, so it dims automatically and says why -- a hand-written button cannot do that.

### Data sources (feeds)

Each entry: id (naming rules), title, on (write exactly one of the three below), then (the write action it writes through), fill (fixed parameters, optional; keys must be columns the then action accepts -- never internal columns like _created; notification values must also be convertible: a category must be in the enum's values, an amount must be a number, the _id for update/delete must be an integer row id. Bad values that neither the regex nor the model can overwrite are reported at save time; the rest are checked at actual write time). All are off when installed, and **only the user can turn them on**: open the mini app, tap 'Data sources' in the menu, and turn each on; notification sources also need notification access granted to Shiina there (that page has a button), and you can choose which apps' notifications to record. You cannot turn them on -- no tool, system settings trip, or screen tap works, so do not try; when the user wants one on, tell them where to tap.

1. **Scheduled**: `"on": {"schedule": {"dailyAt": ["09:00", "21:00"]}}` (weekdays may be added, 1 to 7 is Monday to Sunday) or `{"schedule": {"everyMinutes": 60}}` (at least 15). goal is required: the unattended task for Shiina (which webpage or app to open and what to look for); afterwards she writes through then.
2. **Webpage condition**: `"on": {"webCheck": {"condition": "open some webpage and check whether it is in stock", "everyMinutes": 60}}` (at least 15). condition is a read-only check; the goal runs only when it holds; goal is required.
3. **Notification**: `"on": {"notification": {"apps": [], "match": "regex"}}`. The regex's named groups (?<column>...) become the write action's parameters directly (amounts are captured in the major unit); leave apps empty and the user picks after installing. With "ai": true, columns the regex did not capture (required and optional alike, except those with defaults) are filled in by the lightweight model from the raw notification text; uses must include ai; when required columns are present but the model filled none of the rest, the entry is still written with those columns empty. Notification text is outside text, used only as parameter values. Every required parameter of the then action (insert: required columns without defaults; update/delete: _id) must have a source: present in fill, captured by a regex named group, or "ai": true is written (the latter two only for columns the action accepts); otherwise saving fails. A notification can only update or delete the one fixed row in fill; to record one entry per notification, wire it to insert.

### uses

- ai: ai actions, and ai fill-in for notifications.
- task: ask_shiina actions.
- script: script actions.
- net: accepted for compatibility, but no longer gates anything — the page can always use the network. Prefer writing outside data as a data source for Shiina to fetch; declaring net is optional.

When importing someone else's mini app the user sees each of these capabilities item by item; do not declare what is not used.

## The UI

The entry file (ui/index.html) is an HTML page served from `https://app.shiina.local/`. It may be one file or many: keep sibling files under `ui/` (for example `ui/app.js`, `ui/style.css`, `ui/worker.js`, `ui/art.svg`) and reference them with relative URLs. Frameworks, CDNs, custom fonts, images, workers, `eval`, inline scripts, and Web APIs (canvas, WebAudio, camera, geolocation) are all allowed. The component library below is optional, not mandatory. Skeleton:

```html
<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>Ledger</title>
  <link rel="stylesheet" href="https://lib.shiina.local/1/shiina-ui.css">
  <script src="https://lib.shiina.local/1/shiina-ui.js"></script>
</head>
<body>
  ...components...
</body>
</html>
```

- **The page can use the network freely**: http/https/ws/wss, CDN scripts/styles, network images, fonts, media and fetches all work; file:// and content:// stay blocked. External links navigate inside the WebView rather than opening the browser. Colors/fonts still follow Shiina's theme when you use its components, but a custom UI may draw and style itself however it likes.
- The `window.shiina` bridge also exposes unrestricted helpers: `shiina.http({url, method, headers, body, timeoutMs})` returns `{status, headers, text, base64}` with no CORS limit; `shiina.download({url, path})` saves a URL into the app's `data/files/`; `shiina.readFile({path, maxBytes})`, `shiina.writeFile({path, text|base64})` and `shiina.listFiles({path})` manage that folder. Paths are relative and cannot escape it.
- Prefer components for data entry and lists when they fit; use custom JS/canvas for games, players, visualizations, and anything the components cannot express.
- Colors, fonts, corner radius, and light/dark follow Shiina's theme; never hard-code a color scheme yourself. For layout, a little CSS in the page is fine, using variables like var(--shiina-fg) and var(--shiina-accent) for colors. Fixed text inside components is provided by Shiina in the user's language; titles and labels you write on the page use the user's language.
- A component's query is raw read-only SQL seeing the stored values: **money columns are in cents**, so write amount / 100.0 in SQL to display the major unit; time is milliseconds. Declared actions fetched via action already give the major unit. **Components never convert money themselves**: shiina-list, shiina-stat, shiina-chart, and shiina-calendar display exactly what the query gives; amounts entered in shiina-form are in the major unit and pass to the write action as-is.
- Include _id and _source in a list's query: deletion and source badges rely on them. The badge's 'undo this entry' needs to know which table the row is in: use the table of the action / delete action, or failing both, the outermost FROM table of the SQL.
- Components refresh themselves when data changes; write no refresh code. If the components suffice, write no script; when you truly must, use only the shiina interface below, and keep it short.

### Components

| Tag | Attributes | What it does |
|---|---|---|
| <shiina-list> | query="SQL" or action="query action"; item="template"; delete="delete action" | Lists rows; {{column}} in item is replaced with this row's value (time columns show as local time); without item, columns are joined with ' · '; tapping a row expands all columns; deletion takes two taps; every row carries a source badge |
| <shiina-form> | table="table"; action="write action"; fields="column,column"; labels="name,name" (optional, one-to-one with fields; omit to show column names) | Generates inputs from the table structure (money and numbers are number boxes, enum a dropdown, bool a switch, time/date a picker, text a text box); unfilled columns use defaults; the button is the action's title; submitting clears the form and confirms |
| <shiina-stat> | query="SQL"; label="text"; format="money, number, or text" | One large number, the first row's first column of the query; money shows two decimals with no further conversion (divide by 100.0 in SQL first) |
| <shiina-chart> | query="SQL"; kind="line, bar, or pie"; x="column"; y="column" | Line, bar, and pie charts; when x is a time column it shows as dates; pie charts have at most 8 slices, the rest merged into 'Other' |
| <shiina-checklist> | table="table"; done="bool column"; label="column"; update="update action" | A check-off list over the whole table, unfinished first; checking goes through the update action to set the done column (the update's params must include the done column) |
| <shiina-calendar> | query="SQL"; date="column"; label="column" | A month calendar by a date column, which may be date or time |
| <shiina-empty> | text="text" | One empty-state message |
| <shiina-ask> | action="ask_shiina action"; params='JSON object' | A 'send Shiina to do it' button, marked as Shiina, labelled with the action's title; write params="{}" when there are no parameters |
| <shiina-run> | action="script action"; params='JSON object' | A button that runs this script action, labelled with the action's title; when done it shows the script's message; on a phone without a sandbox it is dimmed with the reason stated; only script actions are accepted, other kinds error |
| <shiina-source-badge> | source="..."; batch="undo id", or table="table" row="_id" | The row's source badge ('recorded by Shiina', 'recorded automatically') and 'undo this entry' (undoes the batch that inserted this row); hidden when source is user; lists and checklists include one already |

### The bridge: shiina in the page

All return Promises and only ever address this one mini app.

| Interface | Description |
|---|---|
| shiina.run(action, params) | Calls a declared action; params are given by name, money in the major unit; the source is recorded as the user. ask_shiina, ai, and script also go through it, gated by uses |
| shiina.query(sql, args) | One read-only SQL statement; args is an array filling the ? placeholders in order; values are the stored ones (money in cents); at most 1,000 rows |
| shiina.schema() | This mini app's table structure and action list |
| shiina.onChange(cb) | Calls back when the data changes |
| shiina.undo(batch) | Undo one batch by its undo id |
| shiina.ui.toast / share / openFile / pickFile | Show a toast, system-share, open the file in a file column, or let the user pick a file to store under data/files/ |

## Creating

`miniapp_save` without an id: manifest is the whole manifest, each file in files gets its content (at least the UI entry), and note says in one sentence what was done this time. app.json never goes into files; the manifest is given only via manifest. Before saving, the runtime checks the manifest and trial-runs the UI on an invisible page; problems are returned one by one and nothing is saved -- fix them in the original and save again.

For a large app, stage it in two smaller saves (one big call carrying both a whole manifest and whole files is easy to send incompletely): (1) `miniapp_save` with the manifest alone — if the UI entry file is missing, a minimal placeholder page is created at the manifest's ui path and the result carries `placeholderUi` with that path; (2) a follow-up `miniapp_save` with the returned id and baseVersion and files only, giving the real UI file content to replace the placeholder. A files-only call cannot create an app (manifest is required first).

Only an ok result counts as done, and a mini-app card appears below the reply. Tell the user its name and how to use it; when it has data sources, use feedsOff in the result to tell the user where to turn them on (open the mini app -> menu -> 'Data sources'; notification sources also need notification access granted to Shiina) -- never turn them on yourself. This conversation becomes its editing conversation.

## Editing

1. First open the card with `miniapp_open` and the id: tables and columns, actions and parameters, data sources, the UI files' outline, and the current version. To change the UI, read that one file in full with file as well. The card and the app.json you read **omit fields still at their default values** (required: false, unwritten params, empty feeds and uses, etc.).
2. Use `miniapp_save` with the id and baseVersion (the version on the card), sending only the parts that changed:
   - For the manifest use manifestPatch (JSON Patch add, replace, remove, move; paths separated by /, with / in keys written ~1 and ~ written ~0). **Assigning a field absent from the card must use add, never replace**: the field was omitted, so replace cannot find it and fails.
   - Renaming a column uses move (from the old column path, path the new column path), and the data follows; never delete and re-add.
   - For files use edits: find is a verbatim passage from the original, expect is how many times it occurs -- a mismatch rejects the whole save; new files or big changes use content; deleting a file uses delete: true.
   - **app.json must not go into files**; the manifest changes only via manifestPatch or manifest.
   - When an action or column name changes, update its uses in the UI too, or the trial run errors.

   ```json
   {"id": "ledger-3f9a", "baseVersion": 4,
    "manifestPatch": [{"op": "add", "path": "/tables/entries/columns/budget", "value": {"type": "money"}}],
    "files": [{"path": "ui/index.html", "edits": [{"find": "<shiina-chart", "replace": "<shiina-stat label=\"Budget\" format=\"money\" query=\"SELECT sum(budget) / 100.0 FROM entries\"></shiina-stat>\n  <shiina-chart", "expect": 1}]}],
    "note": "Add a budget field and a budget figure"}
   ```
3. **Deleting columns or tables, changing a column type, or removing enum values loses data**: save as usual; `miniapp_save` returns miniapp_needs_confirm listing what would be lost and changes nothing. Then ask the user with `ask_user`, stating clearly what will be lost; after they agree, save again with confirmDestructive: true; if they disagree, pick a lossless approach instead (e.g. merely hide it from the UI). Sending confirmDestructive without asking the user does not count and is still refused.
4. A version-conflict result means something changed it meanwhile: open it again and redo this change on the new version.
5. After saving, tell the user what changed.

## Three complete examples

Each is a complete `miniapp_save` parameter set for one creation (manifest + files + note); read it with `skill_read` and file_path. Before building, first read whichever example is most like what you are making, and follow it.

- examples/ledger.json: a ledger. One table; the record entry / delete / summary actions; automatic recording from bank-deduction notifications; the UI is this month's spending figure, an entry form, a category pie chart, and a detail list.
- examples/price-watch.json: a price watch. Two tables linked by ref, query and aggregate actions, a daily schedule dispatching Shiina to check current prices, and a 'check now' button (ask_shiina); the UI has a product list with current prices plus line and bar charts.
- examples/parcel-codes.json: a pickup-code panel. Courier notifications automatically record pickup codes (regex captures the code, ai fills in the pickup place), and a 'picked up' action that may only change picked; the UI is the awaiting-pickup count, a check-off list, and a manual-entry form.

## Common pitfalls

- Money: action parameters and declared-action results are in the major unit (e.g. 12.5); raw SQL (component queries, shiina.query, the sql of `miniapp_query`, script inputs) is in cents (hundredths).
- Every action needs a title; write actions need a table; columns named in filters, orderBy, and groupBy must exist in the table (_id, _created, _updated, and _source are allowed).
- Every {{name}} in an ask_shiina goal or ai prompt must be in params.
- The page may request outside addresses freely; `uses: net` is accepted but no longer required. Theme components follow Shiina's colors; a custom UI may hard-code its own look.
- forShiina must say when to use which action; do not merely repeat description.
