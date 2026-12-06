# Tasks Extension

The legacy visual extension displays project tasks from `TASKS.org` using an overlay and a compact selected-task widget. The plain-org protocol belongs to [org-tasks](../../../skills/org-tasks/SKILL.md); `ot` owns protocol reads and writes. `/tasks doctor` calls `ot doctor`, visual mutations call the corresponding `ot` commands, and the task graph loads from `ot list --full --format json`. The extension passes canonical full UUIDs to `ot`; CLI prefix resolution is a shell-user convenience. No LLM-facing task tools are registered. Agents use `ot` through their existing shell access, independently of this UI.

## Loading and coexistence

| Load path | Contract |
| --- | --- |
| `tasks/index.ts` (or auto-discovered `tasks/`) | Compatibility entrypoint: retains the visual UI, commands, Alt+T and watchers. |
| `tasks/legacy.ts` | Explicit legacy visual entrypoint with the same behaviour. Load one visual path, not both. |
| [`tasks/agent.ts`](agent.ts) | Non-visual integration: exports prompt helpers, with no commands, tools, UI keybindings, widgets, watchers or event subscriptions. |

The non-visual entrypoint can load alone or with either visual path. Loading both integrations adds no duplicate registrations. This repository's `pi/settings.json` applies the cutover below: the Herdr task surfaces replace Pi's visual UI, and the visual entrypoints stay in the repository for Pi users without Herdr. Keep the sibling `tasks/`, `emacsclient/` and `lib/` directories together so their relative helper imports resolve; the installed whole-tree symlink already does this.

After terminal-Herdr delivery is validated and the user explicitly requests cutover:

1. Exclude the auto-discovered visual entrypoint in `<configured agent directory>/settings.json` with `"extensions": ["-./extensions/tasks/index.ts"]`. Preserve other entries. If the visual path is configured explicitly, remove that entry too.
2. Add `"./extensions/tasks/agent.ts"` to the same `extensions` array, and keep `ot` and the `org-tasks` skill installed. Agent shell access to `ot` needs neither visual entrypoint nor a task tool registration.
3. For temporary coexistence, add `"./extensions/tasks/legacy.ts"` to the same `extensions` array while the compatibility entrypoint stays excluded. Remove that explicit entry to disable Pi's visual surface again.

These are instructions for an explicit user cutover, not an automatic migration. External `ot` or Herdr status changes do not emit Pi's legacy `tasks:status-changed` event.

## Prompt helper API

Import `buildChangeRecordPrompt`, `buildSummaryRefreshPrompt` and `handlePlanEdit` from `tasks/agent.ts` or `tasks/prompts.ts` without importing the visual factory. Prompt text retains the task, path, mode and skill-owned policy contract. Non-visual `handlePlanEdit` uses Pi's prefilled `ctx.ui.editor` for path approval and sends a follow-up after `ot record create`; it does not refresh or start the legacy UI. Opening an existing record retains the sandboxed Emacs-open flow. It needs a UI context when called, but loading it needs none.

Existing imports from `tasks/index.ts` remain supported. Its `handlePlanEdit` wrapper retains the prefilled custom path dialog and legacy refresh after record creation. The visual entrypoint consumes the same prompt builders; only its wrapper owns visual refresh.

`ot` discovery order is:

1. `$PATH` (bbin installs typically land in `~/.local/bin`, Home Manager may expose the in-tree script directly),
2. `<configured agent directory>/skills/org-tasks/scripts/ot` (default: `~/.pi/agent/skills/org-tasks/scripts/ot`),
3. `~/.agents/skills/org-tasks/scripts/ot`,
4. the repo-local `skills/org-tasks/scripts/ot` fallback used by extension tests.

If no candidate is found, the extension surfaces one actionable error:
`ot binary not found. Install via \`bbin install io.github.cormacc/dotagents --as ot\` or place the dotagents skill on PATH.`

## Usage

### Commands

- `/tasks` — Expand the tasks UI
- `/tasks new` — Create a new top-level task without opening the expanded UI
- `/tasks doctor` — Run health checks against the loaded task graph and report findings

Subcommand auto-completion is exposed via `getArgumentCompletions`, so typing
`/tasks ` shows `new` and `doctor` with descriptions in the prompt.

#### Mode contract

Bare `/tasks` opens the full overlay via `ctx.ui.custom()`, which only the
TUI implements; RPC's `custom()` resolves to `undefined` immediately with no
dialog shown. `runTasksCommand` therefore gates the overlay open on
`ctx.mode === "tui"` and reports `/tasks requires TUI mode; use /tasks new
or /tasks doctor` via `ctx.ui.notify(..., "error")` for every other mode,
rather than silently no-oping.

`/tasks new` and `/tasks doctor` only use `ctx.ui.input`/`ctx.ui.notify`
(no custom component), which RPC does implement, so both remain
RPC-capable — gated on `ctx.hasUI` (true in TUI and RPC, false in `json`
and `print`) rather than `ctx.mode`.

### Keybindings

| Chord   | Action              | Event        |
| ------- | ------------------- | ------------ |
| `Alt+T` | Expand the tasks UI | `tasks:show` |

The shortcut dispatches `tasks:show` on the pi event bus rather than
submitting the `/tasks` slash command, so opening the tasks UI never
overwrites text already entered in the prompt. The slash commands
(`/tasks`, `/tasks new`, `/tasks doctor`) remain available and dispatch
the same events.

On macOS, the terminal must be configured to send Alt as Meta (e.g.
iTerm2: "Use Option as Meta"; kitty: `macos_option_as_alt yes`). Users
can rebind via `<configured agent directory>/keybindings.json` (default:
`~/.pi/agent/keybindings.json`) once pi exposes the extension's shortcut id;
in the meantime the binding is fixed in `index.ts`.

### Compact selected-task widget

When a task UUID is recorded in `TASKS.local.org` (via `#+SELECTED: <UUID>`), a
compact widget is reserved above the editor. It shows the containing top-level
task tree, with the selected task highlighted inside it. The widget:

- Appears on startup if `TASKS.local.org` already contains a `#+SELECTED:` entry.
- Hides while the tasks UI is expanded, then returns after the expanded UI closes.
- Refreshes automatically when `TASKS.org` or any linked plan file is modified on disk (for example after saving from Emacs via the `e` keybinding). No need to reopen `/tasks`.
- Does not take keyboard focus, so normal input keeps working.
- Reserves layout space instead of covering conversation scrollback.
- Shows at most 6 lines, with a single full-width divider at the top and no bottom divider.
- When truncating, completed subtasks are elided first as `… N completed subtasks`, so the selected task and next pending subtasks stay visible.
- Shows the selected top-level task's linked plan path, for example `./relative/path/to/plan.org`, when loaded plan children are present.

### Status colors

Status and metadata tokens use a fixed palette across the expanded tasks UI and the compact selected-task widget.
Tags are styled separately from task titles. This palette is extension-local; `ot --format text` uses bling's own documented palette / closest equivalents instead of attempting byte-level ANSI parity with these colours.

| Status    | Color  |
| --------- | ------ |
| `TODO`      | yellow |
| `WAITING`   | orange |
| `STARTED`   | blue   |
| `DONE`      | green  |
| `CANCELLED` | red    |

| Priority | Meaning  | Color  |
| -------- | -------- | ------ |
| `[#A]`   | Critical | orange |
| `[#B]`   | High     | yellow |
| `[#C]`   | Medium   | green  |
| `[#D]`   | Low      | blue   |

### Expanded UI controls

The expanded UI is a centered split pane — task tree on the left, details for the selected task on the right. The details pane starts with the cursor task's status and title, followed by plan metadata and the task description.

| Key                       | Action                             |
| ------------------------- | ---------------------------------- |
| `↑` / `k`                 | Move cursor up                     |
| `↓` / `j`                 | Move cursor down                   |
| `→` / `l`                 | Cycle status forward               |
| `←` / `h`                 | Cycle status back                  |
| `Ctrl-d` / `Ctrl-u`       | Scroll description pane            |
| `Enter` / `Space` / `Tab` | Toggle collapse                    |
| `s`                       | Toggle selection on current task   |
| `e`                       | Edit in Emacs at task              |
| `p`                       | Edit the task's linked plan in Emacs, or start agent-assisted plan creation |
| `n`                       | Create a new sibling task          |
| `N`                       | Create a new child task            |
| `r`                       | Retitle the current task through `ot retitle` |
| `m`                       | Move the current subtree to a parent, existing section, before or after a task |
| `D` (shift-d)             | Preview and remove the current non-top-level task subtree |
| `A` (shift-a)             | Archive the top-level task (must be `DONE` or `CANCELLED`) |
| `P` (shift-p)             | Publish local task → `TASKS.org` (local tasks only)        |
| `U` (shift-u)             | Unpublish task → `TASKS.local.org` (top-level shared tasks only) |
| `J` (shift-j)             | Open linked-issue URLs in the browser (see *Linked external issues* below) |
| `Esc` / `Alt+T`           | Close (Alt+T toggles)              |

### Retitling tasks

Press `r` while the expanded overlay has focus. It closes temporarily and opens Pi's editor prefilled with the current title; `Enter` submits. The extension sends the trimmed title to `ot retitle`, which keeps the state, priority, tags and body and rejects a title that would change the heading structure. A cancelled, blank or unchanged title performs no write. The refreshed overlay reopens with the cursor task retained.

### Moving tasks

Press `m` while the expanded overlay has focus. It closes temporarily so Pi's standard dialogs can show a relation picker followed by a same-file task picker, or an input for an existing section name. Task destinations exclude the source subtree. `Before task` places the moved subtree immediately before the anchor; `After task subtree` places it after the anchor's descendants. Both infer the anchor's parent and heading depth. `Last child of task` appends beneath the chosen parent. Sections must already exist in the owning file.

The extension delegates the move to `ot move`; it does not edit Org content. Cancelling either dialog performs no move. Success, cancellation and errors reopen the refreshed overlay with the cursor task retained where possible. Moves cannot change file locality; use publish/unpublish for that.

### Task removal

Pressing `D` is available only while the expanded tasks overlay has focus; it
is not a global pi shortcut. The overlay closes temporarily, runs
`ot remove <id> --dry-run --prune-blockers`, and presents Pi's standard
confirmation dialog with the target subtree/statuses, unchecked criteria,
inbound blockers, selection effect, and affected files. Confirming delegates
the write to `ot remove <id> --yes --prune-blockers`; the extension performs
no Org editing itself. Cancelling or a core error reopens a refreshed overlay,
and a successful removal refreshes the graph and selection before reopening.

`ot` refuses protocol top-level roots. Inbound task blockers are explicitly
pruned as part of this one preflighted core operation, never by a separate UI
write.

### Local tasks

Tasks stored in the gitignored `TASKS.local.org` file appear at the bottom of
the task tree, separated by a `⊠  Local drafts` divider. They are rendered
with a magenta `⊠` marker instead of the standard `•`/`▶`/`▼`, and their
summary text is magenta-tinted to distinguish them from shared tasks.

`TASKS.local.org` may contain any mix of `#+SELECTED:`, task headings, and
`#+IMPORT:` keywords alongside the selection keyword — all coexist in the
same file.

- **`P`** — publish the local task under the cursor to `TASKS.org` (makes it
  git-tracked and shared). Prompts for confirmation.
- **`U`** — unpublish the top-level shared task under the cursor to
  `TASKS.local.org` (removes it from git tracking). Top-level only.
- Local tasks cannot be archived — publish first.
- Creating a new task (`n`/`N`) while the cursor is on a local task writes
  the new task to `TASKS.local.org` rather than `TASKS.org`.

### Selection

Pressing `s` marks the task under the cursor as the *selected* task. This:

- Writes `#+SELECTED: <UUID>` to the gitignored `TASKS.local.org` (single-select — any prior selection is cleared).
- Lets the selected marker move down into subtasks while keeping the selected path visible.
- Auto-collapses sibling subtrees by default, so the view focuses on the current workstream rather than only the selected leaf.
- Highlights the selected task with a `★` marker and renders the selected top-level tree with a side bar.

Press `s` again on the selected task to clear the selection and return to the default top-level collapsed view.

### Default collapse behaviour

On open, the expanded UI starts compact:

- With no selected task, top-level tasks are shown and task subtrees are collapsed.
- With a selected task, the path to the selected task is expanded so the selected row is visible.
- Sibling subtrees are collapsed by default.
- Completed (`DONE`/`CANCELLED`) subtrees are collapsed unless they must be expanded to reveal the selected task.

Manual expand/collapse using Enter, Space, or Tab applies for the lifetime of the expanded UI session.

### Archiving

Pressing `A` (shift-a) archives the top-level task containing the cursor's task. Archiving:

- Requires the top-level task's status to be `DONE` or `CANCELLED` — other statuses are refused with a notification, to avoid archiving active work by accident.
- Prompts for confirmation before writing anything.
- Removes the task (and all its subtasks and content) from `TASKS.org`.
- Transfers the task as-is into `TASKS.archive.org`, preserving its `#+IMPORT:` link. Plan file contents are not inlined.
- Re-sorts `TASKS.archive.org` by `CLOSED:` time on each archive operation, falling back to `:ARCHIVED:` time when a task has no `CLOSED:` stamp.
- Adds an `:ARCHIVED: [timestamp]` property to the archived heading. The timestamp uses the task's `CLOSED` value when present, otherwise the current time.
- Clears `TASKS.local.org` selection when the selected task is archived, so the compact widget doesn't point at a task that no longer exists.
- Preserves the `#+IMPORT:` link in the archived copy; plan file contents are **not** inlined. The archive entry is a faithful copy of the task as it stood in `TASKS.org`.
- Resolves `#+IMPORT: [[plan:...]]` through every in-project `#+SETUPFILE:` declaration recursively at its declaration point. Cycles, repeated targets, unreadable files, out-of-project paths, and targets beyond depth 8 are ignored; the first effective `#+LINK:` declaration therefore wins during archive-time parent-link rewrites.

Task creation, plan path approval, and archive confirmation prompts temporarily close the expanded UI so input/confirmation dialogs remain visible. After create/archive flows complete or are cancelled, the expanded UI reopens with a refreshed task tree. When creating a new plan, the path prompt is prefilled from the `#+LINK: plan file:design/log/%s` abbreviation (usually supplied by `TASKS.setup.org`); accepting it scaffolds and links the file, then sends an agent prompt to develop the plan interactively.

### Change-records (proactive and retrospective)

The file linked from a task via `#+IMPORT:` is called a *change-record*. The [format reference](../../../skills/org-plan/references/change-record-format.md) owns its section contract. Both flows use `ot record path` and `ot record create`; the extension prompts for the path and sends task-specific context to an agent following the `org-plan` and `org-tasks` skills. Pi sets `PI_SESSION_ID` only for its `bash` tool's child processes, so the extension passes the session ID from `ctx.sessionManager` to `ot record create`, which then writes a `#+SESSION:` line for the session that created the record.

**Proactive flow** — press `p` on a task that has no `#+IMPORT:`, accept the path prompt, and the agent helps draft `* Summary` and `* Plan` up front (promoting `* Context` only when needed). As work proceeds, plan tasks transition `TODO -> STARTED -> DONE`; `* Implementation` and `* Summary` are refreshed along the way.

**Retrospective flow** — cycle a task to `DONE` (via `→` / `l`) when it has no `#+IMPORT:` already attached. The extension prompts for a path, scaffolds the change-record file, attaches `#+IMPORT:` to the parent task, and sends the agent a prompt to draft `* Summary` and `* Implementation` (and `* Context` if rationale warrants it) from `git log` scoped to the task's `:STARTED:` and `CLOSED:` timestamps. The user-facing behaviour:

- Triggers only on `TODO -> DONE` and `STARTED -> DONE`. `CANCELLED` does not trigger; cycling away from `DONE` does not trigger.
- Triggers only when the parent task has no `#+IMPORT:` yet. Tasks with an existing change-record (planned or retrospective) skip the prompt.
- An existing record file is left byte-identical. Its task receives the import link, but local subtasks remain on the parent; migration occurs only when a new record is created.
- Cancelling the path prompt leaves the task `DONE` with no record attached. The user can attach one later via the `p` keybinding.

**Closure-time `* Summary` refresh** — cycling a task with an existing `#+IMPORT:` to `DONE` triggers a parallel check: the extension reads the linked change-record and, when the file either lacks `* Summary` or has not been touched since the parent task's `:STARTED:` timestamp, sends the agent a prompt to author or refresh `* Summary` per the `org-plan` skill's closure policy. The check is sandboxed to the project root and silently skips when the change-record cannot be read.

**Setting:** `<configured agent directory>/tasks-ext.json` (default:
`~/.pi/agent/tasks-ext.json`)

```json
{
  "changeRecordOnDone": true,
  "summaryOnDone": true
}
```

Both default to `true`. Setting `changeRecordOnDone` to `false` suppresses the retrospective scaffold flow; setting `summaryOnDone` to `false` suppresses the closure-time `* Summary` refresh prompt. The two flows are mutually exclusive (no `#+IMPORT:` triggers the first; with `#+IMPORT:` triggers the second).

### Timestamps

- **`:CREATED:`** — written on every new task created via `/tasks new`,
  `n`, or `N`, in `[YYYY-MM-DD Day HH:MM]` format. Existing tasks are
  not backfilled.
- **`:STARTED:`** — written the first time a task moves into `STARTED`.
  Subsequent `DONE -> STARTED` re-opens preserve the original value.
  Used by the retrospective change-record flow as a fast lower-bound
  cache for `git log`.
- **`CLOSED:`** — written on transition to `DONE` or `CANCELLED`.
  Emitted on its own line above the `:PROPERTIES:` drawer (matches
  `org-todo`'s native behaviour). The parser accepts `CLOSED:` in
  either position and serializes back above the drawer. Reopening a
  closed task clears current `CLOSED:`; re-closing writes a fresh value.
- **`:LOGBOOK:`** — task-local lifecycle history written after
  `:PROPERTIES:` and before task body text. New tasks get a
  `- Created [timestamp]` entry; every status transition appends a
  `- State "NEW" from "OLD" [timestamp]` entry. LOGBOOK is append-only
  audit history; `CLOSED:` and heading status remain current-state
  caches.

### Linked external issues

Tasks may reference issues in external trackers (Jira, GitHub, Linear,
etc.) via a generic, tracker-agnostic mechanism owned by this extension.

**Drawer property `:LINKED_ISSUES:`** — multi-valued, whitespace-separated list of org-link tokens. Each token is either:

1. **Typed link** (canonical) — `[[jira:MBFW-123]]`, resolved through an org-native `#+LINK:` abbreviation declared in the file preamble.
2. **Raw URL org link** — `[[https://github.com/foo/bar/issues/42][gh#42]]`, resolved directly and rendered as its label.

The two forms can mix freely on a single line:

```org
#+LINK: jira https://your-org.atlassian.net/browse/%s

:PROPERTIES:
:CUSTOM_ID: 01234567-…
:LINKED_ISSUES: [[jira:MBFW-123]] [[jira:MBE-45]] [[https://github.com/foo/bar/issues/42][gh#42]]
:END:
```

The property is created on first link only — never auto-backfilled on existing tasks or pre-created on new tasks (mirroring `:STARTED:`). Bare keys are not part of the protocol; existing adopting repos were migrated to typed links in a one-time sweep.

**File keyword `#+LINK:`** — org-native link abbreviation used to resolve typed links. The URL template uses `%s` as the encoded target placeholder:

```org
#+LINK: jira https://your-org.atlassian.net/browse/%s
#+LINK: gh https://github.com/%s
```

Non-HTTPS schemes are intentionally permitted because issue link templates are project-local trusted configuration. `TASKS.local.org` may override the keyword (last-write-wins, mirroring `#+SELECTED:`) as part of the user's checkout-local trust boundary.

**Rendering** — each linked issue appears as a cyan badge prefixed with
`⤴`, immediately before the tags suffix on the task row. Badges show
in both the expanded UI and the compact selected-task widget. Tasks
with no `:LINKED_ISSUES:` are rendered unchanged.

**`J` keybinding (expanded UI)** — opens every resolvable URL on the cursor task in the user's browser, capped at 5 with a notification when exceeded. Empty/absent property is a silent no-op. Typed links whose prefix has no matching `#+LINK:` declaration trigger a notification naming the missing prefix. Browser is invoked via `open` (macOS) or `xdg-open` (Linux/other), passing each URL as a separate argv element rather than through shell interpolation.

**Tracker-specific workflows** (claim, transition, comment, create) are
intentionally *not* part of this extension. They live in companion
extensions like `jira` that contribute slash commands and use
`getDrawerProperty` / `setDrawerProperty` / `getLinkedIssues` from this
extension's parser to read and write the property.

## Cross-extension primitives and CLI replacements

The extension no longer registers LLM-facing task/org tools. Agents should use the `ot` CLI directly:

- Create tasks: `ot create "Summary" --section Improvements --linked-issue ... --format json`.
- Read change-record sections: `ot section design/log/foo.org Summary --format json`.
- Scan prior work: `ot scan --scope all --max-body-chars 500 --format json`.

Cross-extension JS callers that need deterministic org insertion should import `insertTaskIntoFile` from `./insert.ts` directly. The helper delegates UUID/`:CREATED:` rendering, duplicate `:LINKED_ISSUES:` checks and project-root sandboxing to `ot`; the `jira_clone` tool of the `jira` extension uses that direct import path without loading either task entrypoint.

## Cross-extension events

The extension uses a small set of events on the shared pi event bus
(`pi.events.emit/on`) so other extensions can trigger or react without coupling:

| Event                   | Payload                                                              | When                                                |
| ----------------------- | -------------------------------------------------------------------- | --------------------------------------------------- |
| `tasks:show`            | optional `{ ctx }`                                                   | Open the expanded tasks UI.                         |
| `tasks:new`             | optional `{ ctx }`                                                   | Create a new top-level task.                        |
| `tasks:doctor`          | optional `{ ctx }`                                                   | Run health checks against the loaded task graph.    |
| `tasks:status-changed`  | `{ id, status, prevStatus, summary, closed }`                        | A task's status is cycled via `→`/`←` / `l`/`h`.    |
| `emacs:open`            | `{ file, line }`                                                     | The user presses `e` or `p` to edit in Emacs.       |

`tasks:status-changed` is intended for integrations like `jira`'s
auto-transition: it fires after the on-disk update is persisted so
file-watcher listeners see the new state before consumers act. The
payload is a plain JSON-serialisable object — consumers must not
mutate it.

External edits to TASKS.org / TASKS.local.org (e.g. via Emacs) trigger
a file-watcher reload but do *not* currently emit
`tasks:status-changed`; this event reflects in-overlay status cycles
only. Diff-based detection on reload is a possible future addition.

## File format

File-format details (heading syntax, properties, `#+IMPORT:`,
`#+SETUPFILE:`, `#+SELECTED:`, change-record sections) live
in the `org-tasks` skill: `skills/org-tasks/SKILL.md`. The
extension implements that protocol; this README only covers the UI
and extension-specific behaviour.

Extension-specific notes:

- **Round-trip preservation**: in `TASKS.org`, file-level metadata,
  preamble, and non-task category headings stay in place; only
  parsed task subtrees are rewritten. Within task subtrees,
  `:PROPERTIES:` and `:LOGBOOK:` drawers are preserved structurally.
  In linked change-records, sections like `#+TITLE`, `#+TODO`,
  `* Summary`, `* Context`, `** Design decisions`, `* Plan`,
  `* Implementation`, and `* Open questions` are preserved; only
  parsed task subtrees are rewritten.
- **Permissive parsing**: actionable task headings may appear
  anywhere in a linked change-record. Using `* Plan` is the
  recommended convention but not required.
- **`#+IMPORT:` link form**: canonical change-record imports use
  `[[plan:<file.org>]]`, resolved through `#+LINK: plan file:design/log/%s`.
  Bare paths, `[[file:...]]`, and `[[file:...][label]]` remain valid for other
  imports. Whichever form is on disk is preserved exactly. New change-records
  scaffolded by `p` are written in `[[plan:...]]` form when they live under the
  configured plan directory.
- **`#+PARENT:` link form**: change-record parent pointers use
  `[[task:<uuid>][summary]]` for live tasks and `[[archive:<uuid>][summary]]`
  after archival. The archive flow rewrites only the link prefix from `task:`
  to `archive:`; it does not rewrite relative file paths.
- **Subtask absorption**: for a newly created record, `ot` moves local subtasks into its `* Plan` section and removes their parent-local copies. The UI displays them through the import; it does not persist a second plain-text summary.

## Tests

Run `./test.sh`. It discovers every co-located `*.test.ts` and runs the shared path, locked-launcher and event-subscription tests. The suites cover parsing, insertion, graph reconstruction, CLI adapters, sandboxing, move destinations, picker cancellation, removal, and summary-refresh detection.

`separation.test.ts` covers non-visual-only, legacy-only and both combined load orders, repeated shutdown/replacement, real watcher cleanup and shutdown during an in-flight refresh. `discovery.test.ts` starts installed Pi in offline RPC mode with disposable settings and task roots, checks actual auto-discovery and explicit legacy loading across reloads, verifies shell/CLI access, and makes no provider requests. `prompts.test.ts` checks non-visual record creation, cancellation, validation and prompt text. The shared event suite cycles a task through the real legacy overlay callback and checks durable status-event payloads and Jira follow-up semantics.

`record.test.ts` exercises the real `ot` record adapter: custom paths, migrated IDs, existing-file preservation, local source owners, sandbox refusal, and skill-owned prompt policy. `pi-integration.test.ts` uses the [shared RPC harness](../test/README.md) and retains framing, environment-isolation, response-correlation, early-load-failure, spawn-error, and stdin-error checks.

## Dependencies

None beyond `@earendil-works/pi-coding-agent` and
`@earendil-works/pi-tui`.

## Compatibility review

Last review: 2026-10-29, against pi 1.4.0.

- Babashka 1.13.228 runs `ot`.
- Checks: `test.sh` (including the pi RPC integration suite), type-check against the pi 1.4.0 declarations, and `pi --mode rpc` load with empty stderr and `/tasks` registered.
