# `ot` CLI reference

Contents: install; machine output; common commands; task bodies; status transitions; tags; headings; moving; blockers and issues; removing and pruning; archiving; interactive TUI; root resolution; change-record scaffolding; session references; spec keyword and checks; `ot spec list`.

`ot` is the Babashka org-tasks protocol engine under `skills/org-tasks/scripts/`. It owns durable graph reads and writes: parsing, serialization, setupfile/link resolution, lifecycle writes, archive mechanics, selection, linked issues, blockers, handoff notes, section reads, summary scans, change-record scaffolding, and a standalone terminal task browser.

Bare `ot` launches the standalone TUI when an interactive terminal is available. `ot --help`, `ot -h`, and `ot help` render the command index; `ot <command> --help` (or `ot help <command>`) renders that command's specific options plus the globals. For a two-word command give both words, as in `ot handoff set --help`: the first word alone renders the index. Bare non-TTY `ot` and bare `ot --format json` emit the persisted selected-task JSON envelope without launching the TUI.

Text output uses ANSI styling only with an attached terminal console. Redirected or piped output is plain text. `--no-color` or a non-blank `NO_COLOR` disables automatic styling; the TUI retains its explicit colour setting.

The pi tasks extension remains a pi-specific UI/event wrapper around `ot`: overlay rendering, keybindings, prompts, confirmations, file watching, compact widgets, and agent follow-up prompts stay in pi; durable protocol mutations go through `ot`.

## Install

```shell
bbin install io.github.cormacc/dotagents --as ot --latest-sha
```

In-tree development options and testing: [`../scripts/README.md`](../scripts/README.md).

## Machine output

Use `--format json` for agents and scripts. JSON/EDN commands use schema `org-tasks/v1`:

```json
{"ok": true, "schema": "org-tasks/v1", "result": {}, "warnings": []}
```

Errors use:

```json
{"ok": false, "schema": "org-tasks/v1", "error": {"code": "...", "message": "..."}}
```

Field-level examples live in `scripts/docs/contract.md`.

The envelope is shared. The `result` payload is per command, so never infer one command's shape from another's. `show`/`selected`/`status` return a task object under `result.task`, while `create` returns a *locator* -- `{"id", "file", "line", "sectionCreated"}` -- with no task object at all. Two consequences for scripted callers: reading `result.task` from a `create` response raises rather than returning nil, and that raised parse error says nothing about whether the mutation happened. It did. Re-running the command on a parse failure creates a duplicate, and a duplicate top-level task cannot be withdrawn with `ot remove` (which refuses protocol roots) -- it needs `ot status <id> CANCELLED` plus `ot archive <id> --yes`.

## Common commands

```shell
ot                    # TUI on TTY; selected JSON on non-TTY
ot --format json     # selected-task envelope, non-interactive
ot init
ot root
ot list --format json
ot list --levels 0
ot selected --format json  # the selection query: {"selected": null} + exit 0 when nothing
                        # is selected, so it is the safe resume probe
ot compact --format json   # compact selected-task view model for native widgets;
                        # text prints the TUI compact lines (--width, default 80)
ot board                   # top-level tasks by status column, with counts
ot board --format json     # board view model for native hosts
ot tree --format json      # task tree view model for native hosts, with bodies as Markdown
ot edit <id> [--plan]      # open the task, or its change-record, in a terminal editor
ot edit <id> --window      # the same in an open Emacs or VS Code window, if there is one
ot show <id-or-selected>  # text mode appends a non-empty task body after metadata
                        # JSON/EDN retain the Task.description payload
                        # strict: `show selected` exits 1 when nothing is selected
ot create "New task" --section Improvements --linked-issue '[[jira:ABC-1]]'
ot create "New child"   --parent <id>                     # nested under <id>, in the file that owns it
ot create "New sibling" --relative-to <id> --as sibling   # after <id>, same level
ot create "New child"   --relative-to <id> --as child     # nested under <id>
                                                          # (derives local/source from the anchor)
ot move <id> --parent <dest-id>            # reparent an existing subtree (last child)
ot move <id> --section Improvements        # lift an existing subtree back to top level
ot status <id> STARTED
ot status <id> --cycle forward   # or: --cycle back (order owned by ot)
ot status <id> STARTED --no-promote  # leave ancestor statuses unchanged
ot status <id> --cycle forward --no-promote
ot priority <id> B               # set the priority cookie (A|B|C|D)
ot priority <id> --cycle forward # unset → A → B → C → D → unset; back reverses (unset → D)
ot priority <id> --clear
ot retitle <id> "New heading text"   # replace only the title text; add --dry-run to preview
ot select <id>        # or: ot select --clear / ot select --clear-stale
ot remove <id> --yes  # non-top-level subtree only; preview with --dry-run
                        # pass --prune-blockers only to remove reported inbound task blockers
ot archive <id> --yes
ot unarchive <id> [--section <name>]
ot publish <id>       # TASKS.local.org -> TASKS.org
ot unpublish <id>     # TASKS.org -> TASKS.local.org
ot doctor --format json # includes spec warnings for #+SPEC: declarations and records that declare #+SPEC:
ot spec list --format json   # report-only: discovered spec set + root provenance (alias: spec discover)
ot backfill            # add :CUSTOM_ID: / :CREATED: to hand-authored tasks missing IDs
ot section design/log/foo.org Summary --format json
ot scan --scope all --max-body-chars 500 --format json
ot record path <id>
ot record create <id>
ot record create <id> --mode retrospective
ot record session <id>   # add the current pi session to the record as #+SESSION:
ot issue list|urls <id>
ot issue add|remove <id> <token>
ot blocker list <id>
ot blocker add|remove <id> <token>
ot blocker prune --dry-run  # actual pruning requires --yes
ot tag add|remove <id> <tag>
ot ready <id>
ot handoff get|set|clear <id> [...]
ot uuid --count 3
```

Surplus positional arguments fail with `argument-error` and exit 2 before the command runs. Blocker and issue add/remove each take one token. Options can precede the command or follow its expected positionals, but options after surplus input are not parsed: put `--root` and `--format` before that input. Errors use an already-parsed format, or text if no format was parsed. Options followed by `-- <summary>` remain valid for create, including dash-led summaries.

List output includes a next-step hint for `ot show <id>`, carrying explicit protocol-path selectors. JSON/EDN hints live in a top-level `help` array, outside `result`; text mode prints `Next:` lines. Argument errors include concise command help when the command is resolved. Domain errors and self-contained confirmations remain unchanged.

## Task bodies from `ot create`

`--body` text loses its leading and trailing blank lines. A body line that would parse as an Org heading (stars at column 0, then whitespace) is indented by one space, so a markdown `* item` bullet from another tracker becomes a list item instead of a new heading. Pass a body that can start with `-` as `--body=<text>`: the separate-argument form `--body "- item"` is read as options and remains unsupported. Registry text inputs preserve numeric-looking strings: `ot create 1e3`, `ot create "x" --body=1e3`, and `ot handoff set <id> 1e3` keep `1e3` as text. Explicit boolean, numeric, enum, and repeatable option types are unchanged.

## Status transitions

A STARTED status transition promotes TODO ancestors by default. Pass boolean `--no-promote` with an explicit status or `--cycle` to keep ancestors unchanged; the result contains `promoted: []`. Imported tasks still write to their own file, without touching the importing TASKS.org. `--dry-run` writes nothing. Doctor can still report `stale-parent-status` for an intentional TODO ancestor.

## Editing existing task tags

`ot tag add <id> <tag>` and `ot tag remove <id> <tag>` mutate the trailing Org heading tags of an existing task. IDs accept the standard full UUID or unique prefix, and the task is written back to its owning `TASKS.org`, `TASKS.local.org`, or imported plan file. `--dry-run` returns the proposed tag list without writing.

Tags are ASCII letters, digits, and underscores (`[A-Za-z0-9_]+`). Surrounding whitespace and one conventional `:tag:` wrapper are normalised. Whitespace inside a tag, colons, and other characters are rejected. Add is idempotent and preserves existing tag order. Remove is idempotent, and removing the final tag leaves no dangling colon suffix. These commands alter only the owning heading. The task UUID, status, priority, drawers, body, sibling order, and unrelated file content are preserved. Imported owners use the normal atomic optimistic-concurrency write and fail with `conflict` if changed on disk.

## Changing a task heading

`ot retitle <id> <summary>` replaces only the heading title text and preserves the state, priority, tags and everything below the heading. The summary must be one non-empty line that cannot change heading structure: no leading `*`, state keyword or `[#X]` cookie, and no trailing `:tag:`. See [scripts/docs/contract.md#`ot retitle <id> <summary>`](../scripts/docs/contract.md#ot-retitle-id-summary).

## Moving existing tasks

`ot move <id>` relocates an existing task subtree **inside its own file** and takes exactly one destination:

- `--parent <dest-id>` reparents the subtree as the destination task's last child, re-normalising heading depth for the whole subtree.
- `--section <name>` returns it to a level-2 heading at the end of an existing level-1 section (the depth `ot create` gives a top-level task). Create the section heading in the owning file before moving into a new section.
- `--before <anchor-id>` inserts it as the anchor's preceding sibling, at the anchor's depth.
- `--after <anchor-id>` inserts it as a sibling after the anchor's whole subtree, at the anchor's depth.

Relative destinations infer the anchor's in-file parent. Do not combine them with `--parent` or `--section`.

The subtree's source lines move verbatim apart from heading stars, so `:CUSTOM_ID:`, `:CREATED:` / `:STARTED:`, `CLOSED:`, `:LOGBOOK:`, `#+IMPORT:`, unknown drawer properties, bodies, descendant order, and intra-subtree blank lines all survive byte-for-byte, and the rest of the file is left untouched. `:CUSTOM_ID:` never changes, so `#+IMPORT:` links and a change-record's `#+PARENT: [[task:<uuid>]]` keep resolving. Use it to group existing tasks under a new parent instead of hand-editing org.

`move` is in-file only. Locality changes belong to `ot publish` / `ot unpublish` and the archive to `ot archive` / `ot unarchive`, so a destination in another file is refused rather than silently creating a second writable node for a UUID. It also refuses an archived source, a destination that is the task itself or one of its descendants, an unknown `--section`, and supplying multiple destinations or none. `--dry-run` runs every preflight and reports the proposed move without writing.

## Blocker and issue mutations

Blocker and issue add/remove are singular: pass one token per call. Repeating an add for the existing normalised stored token succeeds without saving or changing the token list; text output says `already present` and JSON/EDN result shapes are unchanged. Historical duplicates remain, and different reference spellings are not resolved as equivalent. Removing an absent token remains a successful no-op.

`ot blocker add` stores a token that is one org task link, `[[task:<UUID>]]` or `[[task:<UUID>][label]]`, as `task:<UUID>`. It rejects any other token that contains `[[task:`, such as two links or a link inside text, with a `validation` error and writes nothing.

## Removing a task subtree and pruning blockers

`ot remove <id>` is preview-first: `--dry-run` returns the complete subtree (ids, summaries, statuses), unchecked `- [ ]` criteria with source context, inbound task blockers outside the subtree, affected files, selection impact, and `dryRun: true` without writing. A non-dry-run call requires `--yes`; otherwise it returns a `confirmation-required` error carrying the same impact. Protocol top-level graph roots are refused (`top-level-root`) so use `CANCELLED`/`DONE` plus `ot archive` for history-preserving lifecycle closure.

Inbound task blockers prevent removal with `inbound-blockers`. Pass `--prune-blockers --yes` only after reviewing the projection: it removes exactly blockers that resolve into the target subtree in the same preflighted source-root write. A selected target or descendant is cleared. Imported and local nested tasks persist to their own owning file. Every known affected baseline is checked before the first write, then each file is atomically replaced. This is optimistic concurrency, not a filesystem transaction.

`ot blocker prune --dry-run` reports unresolved explicit `task:` and legacy bare-full-UUID blockers across the active graph. `ot blocker prune --yes` removes only those entries; valid or ambiguous task references and human, URL, Jira, and other blockers remain. Both commands use compact `org-tasks/v1` envelopes and the global `--dry-run`.

## Archiving

Only top-level `DONE` and `CANCELLED` tasks can be archived. `ot archive <id> --yes` moves the subtree to `TASKS.archive.org` and keeps its ID, content, LOGBOOK and import link. A relative link is rewritten so that it still names the same record from the new file; `unarchive`, `publish` and `unpublish` do the same. To reopen a restored task, use `ot status`.

Native Emacs `org-archive-subtree` may leave `#+SELECTED:` pointing at the archived active subtree because that local keyword is outside the archived file. Queries stay read-only: use `ot selected`/`ot doctor` to observe it, then `ot select --clear-stale` to atomically clear only an unresolved pointer. Normal `ot archive` already clears a selected archived subtree itself.

`ot archive` leaves unrelated imported records byte-identical and does not write them. Its write set is limited to the task's source file, the archive, its own linked record for the parent-link rewrite, and `TASKS.local.org` when clearing a selection inside the archived subtree. Archiving the source file's last task still removes that task; `--dry-run` writes nothing.

`ot show <id>` resolves only the active graph (`TASKS.org`, local tasks, and linked imports), so a successfully archived id returns `unknown-task`. Verify archive visibility with `ot scan --scope archived --format json`; use `ot unarchive` when the archived subtree itself must be restored for active-graph inspection or mutation.

`ot unarchive <id>` resolves exact IDs and unique prefixes from `TASKS.archive.org` only. It restores the archived subtree into an existing shared `TASKS.org` level-1 section, preferring explicit `--section` over the `:ARCHIVE_OLPATH:` stamped by `ot archive`; legacy entries and roots archived from a file-level `#+IMPORT:` record carry no `:ARCHIVE_OLPATH:`, so they require `--section` rather than being guessed. It removes `:ARCHIVED:` / `:ARCHIVE_OLPATH:`, reverses a matching linked record parent from `archive:` to `task:`, and does not change status, `CLOSED:`, or LOGBOOK. `--dry-run` reports the source, destination, section, and proposed parent rewrite without writing.

## Interactive TUI

Bare `ot` on an interactive terminal launches the standalone task browser. It is harness-agnostic: any human or agent with a TTY can use it -- no pi extension required. The pi tasks extension is a pi-specific overlay with the same currently-exposed key map; both surfaces dispatch their exposed mutations through the same `ot` commands (`status --cycle`, `priority --cycle`, `select`, `archive`, and others). Both expose removal on `D`: the standalone TUI previews the impact and requires a second `D` on the same cursor task, while pi uses its modal confirmation. Confirmed `D` removal requests inbound-blocker pruning; neither UI exposes a separate blocker-prune key.

Layout: task tree (status, id prefix, priority, summary) plus a details pane. The details pane stacks below the tree by default; `--layout auto` renders it beside the tree on landscape terminals, stacking only when the terminal is narrow (< 80 columns) or portrait (width < height × 2, correcting for the ~1:2 cell aspect). Each pane shows a scrollbar in its right-hand column when its content exceeds its height. Colours are shared with `ot list` via `styling/palette-256`.

Key map:

| Keys | Action |
|------|--------|
| `↑↓` / `j k` | move cursor |
| `←→` / `h l` | cycle status back/forward |
| `⇧←` `⇧→` | cycle priority (unset→A forward, unset→D back) |
| `Enter` / `Space` / `Tab` | collapse/expand subtree |
| `b` | switch between list and board |
| `s` | select / deselect task |
| `m` | move: choose parent, existing section, before or after |
| `D` | preview removal; press `D` again on the same task to remove and prune reported inbound blockers |
| `n` / `N` | new sibling / child task |
| `r` | retitle: edit the current title, then `ot retitle` |
| `e` / `p` | edit task / edit linked plan |
| `A` | archive (closed top-level tasks) |
| `P` / `U` | publish / unpublish |
| `J` | open linked-issue URLs |
| `Ctrl-d` / `Ctrl-u` | scroll details pane |
| `Esc` / `Alt-t` | quit |

`b` switches to the board view of expanded mode (the list is the default). It shows the top-level tasks as cards in the status columns of `ot board`. The current card is the current task; from a subtask, the board goes to its top-level task. The footer shows the keys of the current view. These keys differ from the list:

| Keys | Board action |
|------|--------------|
| `←→` / `h l` | go to the next column that has a card |
| `↑↓` / `j k` | move within the column |
| `H` / `L` | move the card one column left or right (`ot status <id> <STATUS>`); no wrap |
| `A` | archive the card, then go to a neighbour in the column |
| `Enter` | show the card in the list |
| `b` | back to the list |

`Space`, `Tab`, `Ctrl-d` and `Ctrl-u` do nothing on the board. The other keys act on the current card as in the list; `D` shows the `ot remove` refusal for a protocol top-level task. Columns that do not fit scroll sideways, and `‹` or `›` shows that more exist on that side. A long column scrolls to keep the current card visible. A terminal that is too small for the list view shows the same small view for both.

`r` opens a one-line prompt (standalone TUI) or Pi's editor (pi overlay), prefilled with the cursor task's title. A blank or unchanged title, or `Esc`, cancels without a write; otherwise both browsers send the trimmed title to `ot retitle` and show its validation error if it refuses.

`m` opens a relation picker followed by a same-file task destination picker, or an input for an existing section name. The task list excludes the source subtree. `Enter` confirms a choice; `Esc` cancels without a move. Both browsers send the chosen destination to `ot move`, refresh the graph and retain the cursor task where possible. The core CLI validates the destination again before writing.

`n`/`N` mirror the pi overlay: with a cursor they create a sibling/child of the current task (inheriting its file/`--local` routing). With an empty list they create a top-level task under the default section.

Editor launches (`e`, and `p` on an existing plan) go through a configurable resolver: the `--editor` option, then `OT_EDITOR`, then `EDITOR`, defaulting to `emacsclient`. `emacsclient`/Vim use `+LINE file`; VS Code (`code`/`vscodium`/`cursor`) uses `--goto file:line`. For the Emacs editor the TUI ensures a server is reachable, starting `emacs --daemon` if needed (override binaries via `EMACSCLIENT_BINARY` / `EMACS_BINARY`).

Exit contract: the TUI reserves stdout for a final org-tasks/v1 selected-task envelope, so scripts can run it interactively and still consume machine output afterwards. Exiting without pressing `s` returns the persisted selection, not the cursor row.

### Compact and embedded use

`ot tui --mode compact` opens the shared passive selected-task view. It shows the selected task, its top-level parent, every `STARTED` descendant, and then the next pending descendant. Each task row starts with its colour-coded status; descendant rows start with `... `. The first `STARTED` row shows the right-justified descendant completion as `completed/total`; when no descendant has started, the selected row shows it. The next-task row ends with a right-justified `...` when more pending descendants are hidden. `STARTED` descendants are current; the selected task is current when no descendant has started. Current text uses the terminal's default foreground; other text uses the theme's muted colour. In both modes, the TUI sets the terminal title (OSC 2) to `Tasks :: <project folder> :: <plan file>`, with the home directory shortened to `~`; it omits `:: <plan file>` when the selected task has no linked plan. `Esc`, `Alt-t` or `Ctrl-c` exits; expand through the embedding snapshot to browse or mutate. Standalone `ot tui` defaults to expanded mode and accepts `--root` like other commands. Expanded mode stacks the details pane below the task tree; `--layout auto` puts it beside the tree on wide landscape terminals. `--exit-on-select` makes the browser exit after a successful `s` (select or clear).

`ot compact --format json` returns the same view as data, for hosts that draw it natively, such as the herdr-app widget: [../scripts/docs/contract.md#`ot compact [--width <n>]`](../scripts/docs/contract.md#ot-compact---width-n).

### Board

`ot board` shows each top-level task as a card in the column of its status; subtasks and archived tasks are not cards. Change a card with the ordinary task commands, such as `ot status` and `ot archive`. The JSON view model is [../scripts/docs/contract.md#`ot board`](../scripts/docs/contract.md#ot-board).

A host can run `ot tui --context-file /absolute/private/context.json --instance <instance-id>` in its owned terminal. The JSON snapshot supplies source directory, compact/expanded mode, availability, context identity, a renewable lease and optional key hints, which compact mode shows, centred and muted, at the foot of the view. The shared TUI owns root resolution, graph refresh and safe switching; the host owns source selection, placement and focus. There are no host-specific task-rendering calls. Exact producer requirements and fixtures: [../scripts/docs/contract.md#Embedded TUI context contract](../scripts/docs/contract.md#embedded-tui-context-contract).

External task, local selection and imported-plan edits refresh without reopening either TUI mode. Create inputs, move pickers and armed removal confirmations retain their original root and show a pending project switch until completion or cancellation. Invalid, lost, stale or remote context blocks mutations; cancelling an interaction remains possible. Missing task memory is displayed, never initialised by a context update. Embedded exit has no final stdout payload; standalone exit retains the selected-task JSON contract.

## Root resolution

`ot` resolves the project root from explicit `--root` first. Without `--root`, it starts at the process current working directory and walks parent directories to the nearest `TASKS.org`, falling back to the current directory when none exists. The walk continues to the filesystem root. The nearest ancestor may be outside `$HOME`. `ot init` follows the same rule: inside an existing project it adds missing protocol files at the ancestor. To start separate task memory for a sub-project, pass `--root .`.

The in-tree, directory-symlink, and bare-skill launchers preserve the caller's working directory. A relative `--root` therefore resolves from that caller directory in every launcher form.

`ot root` prints the resolved absolute project root on one line. Only `--root` changes that value: `--tasks <path>` and `--archive <path>` override protocol file paths exposed by `ot list`, not project-root resolution. There is no global `--local <path>` override. `ot create "New task" --local` selects `<root>/TASKS.local.org`; parent/after/relative-to anchors still determine the owning file. An option not accepted by the selected command, such as `ot list --local`, fails with `argument-error` and exit 2.

`ot list --format json` returns `{root, selectedId, count, rows}`. Rows contain only `id`, `parentId`, `status`, `priority`, and `summary`; `count` is the number of returned rows after filters. EDN has the same compact default. Text output includes a task count. Use `--full` for full task rows, the nested `tree`, shared `sources`, and absolute protocol `files`:

`ot list --full --format json` includes:

```json
{
  "root": "/path/to/project",
  "files": {
    "tasks": "/path/to/project/TASKS.org",
    "local": "/path/to/project/TASKS.local.org",
    "archive": "/path/to/project/TASKS.archive.org"
  }
}
```

The pi tasks extension shares CLI root resolution by spawning `ot list --full` from the workspace cwd and using these returned `root` / `files` fields.

ID-accepting commands accept full `:CUSTOM_ID:` values or any unique prefix of at least four characters. `ot list` and `ot scan` print the first 8 characters of each id as an `id` column; that prefix can be pasted back into any id-accepting command. Ambiguous values fail with `ambiguous-id` and include matching candidates. For blockers, write `task:<UUID>`; existing bare full-UUID tokens also resolve as task dependencies without being rewritten, while all other bare text remains opaque.

## Change-record scaffolding

`ot record create <id>` creates the plan file when missing, attaches `#+IMPORT:` to the parent task, and migrates existing child task trees from the parent into the new record's `* Plan` section. Imported child targets are preserved as rebased source-relative `file:` links; an unresolved target fails before either file is written. Existing record files are not modified for migration. The scaffold emits the org-plan required sections (`* Intent`, `* Summary`, `* Plan`, `* Implementation`); optional sections such as `* Validation` are added by the author only when they earn their place. `ot doctor` checks spec-aware records for the required four and warns on a present-but-empty `* Validation`.

`--mode retrospective` also computes the `git log` scope from `:STARTED:`/`CLOSED:` and returns it in the JSON result for the prompting layer to use.

When a session is known, `ot record create` also writes a `#+SESSION:` line for it, through the same writer as `ot record session`. When no session is known it writes no line and still exits 0.

## Session references

`ot record session <id>` adds one `#+SESSION: pi:<session-id> <host> [<start>]` line to the change-record that the task imports. The syntax and its purpose are in org-plan [../../org-plan/references/change-record-format.md#Session keyword](../../org-plan/references/change-record-format.md#session-keyword).

- Defaults :: the session ID comes from `PI_SESSION_ID`; the host is the short system host name; the start time comes from the `PI_SESSION_FILE` name (pi names the file with its UTC start time), converted to local time, or the current time when that name does not carry a start for the session ID.
- Overrides :: `--session <id>`, `--host <name>` and `--at <timestamp>`. `--at` takes an org timestamp body such as `2026-12-06 Sun 00:17`, with or without brackets. `ot record create` takes the same options.
- Position :: after the last `#+SESSION:` line, or after the last header keyword when the record has none.
- Idempotence :: when the record already names the session ID, the command leaves the file byte-identical and reports `added: false`.
- Errors :: `argument-error` without `<id>`, `no-record` when the task has no `#+IMPORT:`, `validation` when the import does not resolve to an existing file or when the session ID, host or start time does not fit the `#+SESSION:` syntax (nothing is written; `ot record create` checks the same before it writes), and `no-session` when no session ID is known.

`ot` writes and checks the syntax of a reference. It never reads session logs, and a log that is absent from the current host is not an error.

## Spec keyword and checks

`#+SPEC:` is a single keyword naming relevant specification documents, used in two contexts (disambiguated by file) and always carrying its value as a bare `[[proj:PATH]]` org link (repo-root relative, so the path is directly navigable in Emacs from TASKS.org and from records):

- In `TASKS.org` it declares where the project's living specs live -- the *discovery input*: repeatable, optional, each value a `[[proj:PATH]]` link to a spec file or folder. See [#`ot spec list`](#ot-spec-list) for the discovery model.
- In a change-record it lists the specs relevant to that change (cite individual sub-specs). Whether each was actually impacted is a closeout determination recorded in `** Shipped`. `ot doctor` reconciles the list against git only as an advisory nudge:

```org
#+SPEC: [[proj:skills/org-plan/SKILL.md]]
#+SPEC: [[proj:design/specs/data-model.org]]
```

Use `#+NO_SPEC: true` when the project has no durable contract layer, the task is below the spec threshold, or the contract is intentionally unaffected. Any truthy value (`true`/`t`/`yes`/`y`/`on`/`1`) is accepted. `#+NO_SPEC:` suppresses only the `spec-untouched` nudge -- a malformed `#+SPEC:` value in the same record is still reported.

## `ot spec list`

`ot spec list` (alias `ot spec discover`) is a read-only report of the discovery traversal that org-plan uses: `#+SPEC:` roots declared in TASKS.org, or the default root `./design/SPEC.org` when none are declared; implicit specs (root `README.*`, `AGENTS.md`, the skills directory); folder roots expanded recursively; org `[[file:...]]`/`[[proj:...]]` links, Markdown `[text](path)` links, and org `#+INCLUDE:` directives all followed transitively, relative to the linking document (`[[proj:...]]` stays repo-root relative), with a visited-set cycle guard (external `http`/`https` targets are never followed). Complete segments `.git`, `.direnv`, `.devenv`, `.cache`, `node_modules`, `target`, `build`, `dist`, and `.next` are excluded. Candidates with a NUL byte are omitted. Invalid control-data targets yield non-fatal `spec-link-invalid` warnings with source and raw target, and `ot doctor` emits the same ordered warning finding. Prints the discovered path set with root provenance (e.g. `#+SPEC: ...`, `default root: ...`, `implicit: ...`, `link from ...`).

`ot doctor` emits these task, change-record, and spec findings:

- `opaque-task-blocker` -- one warn-level finding for each `:BLOCKED-BY:` value that is not a `task:` or `url:` blocker but contains a full UUID, such as an org link `[[task:<UUID>]]`, two links on one line, or `human: [[task:<UUID>]]`. `ot ready` reports such a value as `opaque` and does not enforce the dependency. The message names the task and the suggested `task:<UUID>` tokens.
- `done-with-unchecked-criteria` -- one warn-level finding for each `DONE` task with one or more exact `- [ ] criterion` lines. The message includes the task summary and count. `CANCELLED` and open tasks do not produce this finding.
- `spec-untouched` -- a `#+SPEC:` path declared in a record has not been touched in the current git working tree/index, and -- for a record whose importing task is `DONE`/`CANCELLED` -- was not changed by any commit that touched the record either. The committed-history basis applies only to closed records, so a completed record stops warning once its spec work lands, while an open record must still show that work in the working tree. A nudge, not a gate; it cannot infer omitted specs that were never declared.
- `spec-value-malformed` -- a `#+SPEC:` value is not a bare `[[proj:PATH]]` link: a plain path, the labelled `[[proj:PATH][label]]` form, or a path that is absolute, escapes the repo root (`..`), or is whitespace-padded.
- `session-value-malformed` -- a `#+SESSION:` value in a change-record does not match `pi:<session-id> <host> [<start>]`. Advisory; a session log that is absent from the current host is not a finding. Like the other change-record checks, it reads only records that hold at least one parsed task.
- `spec-path-dangling` -- a `#+SPEC:` link in TASKS.org points at a path that does not resolve on disk (file or folder).
- `inline-path-dangling` -- a single-token Markdown-backtick or Org-verbatim repo-relative path citation in a change-record has an existing first path segment but does not resolve on disk. The check ignores URLs, absolute paths, globs/placeholders, basename-only tokens, source/example blocks, and illustrative roots; it is advisory and existence-only.
- `spec-citation-untested` -- an `** Acceptance` criterion cites `spec:` (see org-plan [../../org-plan/references/drafting.md#Spec/test citation on acceptance criteria](../../org-plan/references/drafting.md#spectest-citation-on-acceptance-criteria)) but no `test:` or `cmd:` evidence, and is not under `*** Anti-criteria` (which is its own evidence). A nudge only; a criterion with no citation at all produces no finding.
- `spec-stale` ("declared-but-stale") -- a `#+SPEC:` path declared in a record is unchanged in the current git working tree/index (widened with the record's own commit history for a closed record, as above) while code it transitively links to (per the `ot spec list` traversal) did change. A lightweight local echo of SOTA drift gates -- still advisory, never blocking; does not fire when the spec itself also changed, or when nothing it links to changed.
