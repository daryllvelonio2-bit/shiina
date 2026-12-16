# prompts/: prompts shipped with the app

All fixed text the model sees lives here, no longer written as strings in code; everything is read through `core.prompt.Prompts` / `core.prompt.Feedback`.
Placeholders `{{name}}` in the text are filled by the reading code (caps, allowed values, names on screen, etc.); a missing fill is an error.

## Layers

| Directory | What it is | Goes where | Who reads it |
|---|---|---|---|
| `system/identity.md` | P0 identity and stance: act for the user, within the user's authorization, look before acting, no pretending, say when you do not know | Start of the system prompt | `SystemPrompt.identity()` |
| `system/principles.md` | P1 general principles: whose words count, how to do tasks, answer with evidence, obstacles, finding things, safety; holds for every screen and every capability | Right after identity | `SystemPrompt.identity()` |
| `persona/layer.md` | The user persona's fixed head and tail: the persona may change tone, length, wording and format, never evidence, safety, authorization, confirmation or tool rules, and is not a user message nor an authorizer of actions; the body is user-written, entering the `<persona>` block | After the principles and general rules, before capability sections | `PersonaPrompt.layer()` |
| `persona/style.md` | Fixed sentences for persona options (base style, friendly, warm, emoji, titles and lists, answer length, progress notes), one key per entry "option.value"; only says how to speak, never what may be done | Inside the persona block, before user-written instructions | `PersonaPrompt.layer()` |
| `capabilities/` | P2 capability sections, one per capability; `general.md` is the general tools (report failure, ask, confirm) and how tasks end, and the general tools are always present so it always follows the principles; `groups.md` says which entry point the tool groups are reached from (only groups opened in this task); `handover.md` is the hand-to-user and pre-order/send check present once a screen-bearing group is expanded; phone, web and sandbox sections are spliced only after their group expands; `app-access.md` holds the app-access rules, spliced after the phone section only when the user disabled apps | System prompt | `SystemPrompt.assemble()` |
| `tools/` | P3 one description per tool (the description in the tool definition): how to use it, parameters, how to handle results; tools sharing a template note `promptFile` in the tool | Tool definition | The tool itself |
| `entries/` | Short descriptions for entry tools while their group is folded (one or two sentences: what they do, which tools appear after calling); replaced by the full `tools/` text after expansion, parameters unchanged | Tool definition | `ToolRegistry` |
| `feedback/` | Feedback to the model from tool results and the main loop: hints, error explanations (`failure.<code>`), reminders, source tags for reference material; one key per entry | Tool results, context messages | Tools, `AgentLoop` |
| `roles/` | Internal-role prompts: checking, describing screens, locating, memory extraction, route matching, skill drafting, organizing a demonstration into a skill, app-knowledge supplementation, outcome judgement after handing in an answer, small-app ai actions, extracting parameters from notifications as a small-app data source, drafting improvement suggestions for a small app | Each role's own request | Each role |

App, site knowledge and skills are not here; see `knowledge/`, `skills/`.

## Where things go

- The higher up, the more general and neutral: system/ names no specific tool, app or technology; rules holding only for one capability go in that capability's section.
- Text tied to one tool (how to use it, parameter meanings, result handling) goes in `tools/<tool>.md`, never in system/.
- Rules holding only with a capability go in `capabilities/<capability>.md`, under the same switch as that tool group.
  When a section line needs another capability's tool, write at line start `<!-- needs: tool name -->`: the line stays only when that tool is provided.
- system/ names no tool (checked by tests; tap, back and similar English words themselves do not count).
- Explanatory text in tool results goes in `feedback/tools.md`, the main loop's own sends go in `feedback/loop.md`; keys are unique across both files, and every key must be used by code.
- Each feedback entry stands alone: no leading or trailing whitespace, and code never concatenates it with other text (`+` or string templates); to combine, write the separator into the template and fill another entry in with `{{placeholder}}`.
- Within a task the system prompt changes only when a tool group expands (so the cache breaks at most once per group); things that change every turn (step count, time, current app) stay out of this fixed text.

## Format

- `tools/`, `system/`, `capabilities/`, `roles/`: one file is one verbatim passage, trimmed of head/tail whitespace when read.
- `feedback/*.md`: may open with a `<!-- explanation -->`; each entry starts with its own line `## key` (keys use only lowercase letters, digits, `_`, `.`),
  the passage runs to the next entry, multiple lines allowed, head/tail blank lines do not count (so separators' newlines go in the middle of templates).

## Size

Byte counts (UTF-8) per layer are recorded in the golden sample `core/src/test/resources/prompt-surface/sizes.txt`, for reference only, no hard cap:
growth after each change shows in the commit diff. Before adding content, see whether old content can be deleted; when it grows noticeably, say why in the commit.

## After changing

All text the model sees has golden samples: `core/src/test/resources/prompt-surface/` (system prompt, tool definitions, feedback, roles) and
`loop-snapshots/` (fake-model replay message sequences). Regenerate intentional changes with `./gradlew :core:test -PupdateSnapshots`, reviewed together in the commit;
before changing model behavior, run evaluations to compare. The `prompt_version` in run records is a digest of this task's system prompt plus tool definitions,
used to tell prompt versions apart when comparing evaluation results.

## Tool names

- Phone and web each have a screen-tool set (`phone_*`, `web_*`, same verbs and parameters); same-named verbs share a `tools/<verb>.md` template, whose `{{verb}}` is replaced by this set's tool name;
  when one screen needs its own description, use `tools/<screen>_<verb>.md`.
- `capabilities/general.md` names no capability's tools (checked by tests); "which channel to pick" lives in `channels.md`, spliced only with two or more screens.
- Tool names mentioned in knowledge, skills and prompts must all be currently registered (checked by tests). Old names from before a rename are converted by `LegacyNames` by rule,
  used only for reading old things (saved routes, run records, personal skills and practices); when the model calls an old name, only hint the new name, never execute it for them.
