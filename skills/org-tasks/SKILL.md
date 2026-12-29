---
name: org-tasks
description: "Org-mode task memory for TASKS.org and the `ot` CLI/TUI -- owns task file format and lifecycle (planning belongs to `org-plan`). Use for adding/editing/resuming/archiving tasks, TASKS*.org, #+IMPORT:, #+SELECTED:, :CUSTOM_ID:, :BLOCKED-BY:, :HANDOFF:, linked issues, `ot`, or the ot task-browser TUI."
---

# Org-mode task management and memory protocol

`TASKS.org` in the project root is the durable index of project tasks. A task can link to a change-record with `#+IMPORT:`. [org-plan](../org-plan/SKILL.md) owns the content of change-records: sections, planning, acceptance and closure pruning.

Use the `ot` CLI for every operation that it supports. Do not hand-edit IDs, states, timestamps, blockers, handoffs, selection or task position. A harness can offer wrappers for `ot`; use one only when it is in your tool list.

`ot` works on the `--root` directory, or on the nearest `TASKS.org` at or above the current directory. If there is none, offer `ot init`. Without `ot`, follow [references/bootstrap.md](references/bootstrap.md).

| Session | Uses |
|---|---|
| Planner | *Creating, selecting, and updating tasks*, then the record commands |
| Orchestrator, or inline execution | *Resuming and agent memory*, *Status discipline*, *Session closeout*. For discovered work and body edits, also *Creating, selecting, and updating tasks*. |
| Delegated worker | *Status discipline*, and only for the tasks that the assignment tells it to manage. The orchestrator owns handoffs, parent tasks and closure. |

## Tooling quick reference

```shell
# Resume and inspect
ot selected --format json       # {"selected": null} and exit 0 when nothing is selected
ot list --status-filter STARTED --format json   # {root, selectedId, count, rows}; each row has id, parentId, status, priority, summary
ot show <id>                    # includes the task body
ot ready <id>                   # read the output: it exits 0 when the task is not ready
ot section <record> Summary --format json
ot scan --scope all --max-body-chars 500 --format json   # summaries of prior records

# Plan
ot create "New task" --section Improvements --body 'Text' --tag mytag --linked-issue '[[jira:ABC-1]]'
ot record create <id>           # add --mode retrospective after work has started
ot create "Plan task" --tasks <record-path> --section Plan   # run from the project root
ot create "Subtask" --parent <plan-task-id>
ot record session <id>          # once in each session that edits the record
ot blocker add <id> task:<UUID>

# Execute
ot select <id>
ot status <id> STARTED          # add --no-promote to leave parent tasks unchanged
ot handoff set <id> "<text>"    # also: get, clear
ot doctor --format json

# Close
ot status <id> DONE
ot archive <id> --yes
```

`ot --help` lists the other commands. Before you use `move`, `remove`, `blocker prune`, `unarchive`, `tag`, `spec list` or `tui`, read its section in [references/ot-cli.md](references/ot-cli.md). JSON schemas are in [scripts/docs/contract.md](scripts/docs/contract.md).

- JSON output holds its data under `.result`, for example `.result.rows[].summary`.
- Commands accept a full UUID or a unique prefix of at least four characters. They also find tasks inside imported records, and write to the file that owns the task.
- `ot create` prints the new ID (`.result.id` in JSON). If you cannot parse its output, do not run it again: the task exists, and a second run makes a duplicate.
- Write a full UUID into a link or a blocker only from a `:CUSTOM_ID:` that you read in the same command, for example `ot show <prefix> --format json | jq -r .result.task.id`. Never retype it or extend it from a prefix.

## Protocol summary

- States are `TODO`, `STARTED`, `WAITING`, `DONE` and `CANCELLED`. Priorities are `[#A]` to `[#D]`.
- Each task and subtask has a UUID v4 `:CUSTOM_ID:`. Get it from `ot create` or `ot uuid`; never invent one.
- `TASKS.local.org` is gitignored. It holds the selected task (`#+SELECTED:`) and local draft tasks.
- `#+SPEC:` names specification documents; see [org-plan](../org-plan/references/drafting.md#spec-discovery-spec).
- Do not hard-wrap. Each paragraph and each list item is one line. Keep line breaks in headings, drawers, keywords, tables and blocks.

Before you repair Org structure by hand, read [references/protocol.md](references/protocol.md).

## Resuming and agent memory

Org files are the durable memory; the conversation is not. Load only the task index and the change-record of the selected task. Load another import when it is on the active path, or when a blocker or linked issue names it.

1. Run `ot selected --format json`. Do not read `TASKS*.org` by hand, and do not use `ot show selected`, which fails when nothing is selected.
   - `selected` and `selectedId` are both null: nothing is selected. List the `STARTED` tasks, or ask the user.
   - Only `selected` is null: the pointer is stale. Run `ot select --clear-stale`, or select another task.
2. Read `task` and `ancestors` for the subtree, body, handoff, blockers and linked issues.
3. If `record.path` is present, read the `Summary` section with `ot section`. Read `Context` only when `record.hasContext` is true.
4. Report the handoff note and the open questions immediately. `record.hasOpenQuestions` is true whenever the section exists, so read the section before you say that a question is open.
5. Read `* Implementation`, completed plan tasks and acceptance details only when you need them.

If the record does not hold a detail, such as an exact error or the reason for a rejected approach, follow its `#+SESSION:` lines with the [session-recall](../session-recall/SKILL.md) skill.

If a record becomes too large to read at each resume, split it or archive completed history. Do not omit `* Summary` or truncate the record silently.

## Status discipline

- Set `STARTED` when substantial work begins.
- Set `DONE` only when the work is implemented and verified.
- Use `WAITING` with a blocker for blocked work. A `TODO` task can also have blockers, to show its prerequisites.
- Use `CANCELLED` for work that is intentionally abandoned.
- `STARTED` on a child also starts its `TODO` parents. If your assignment says to leave parent statuses unchanged, add `--no-promote`.

### Session closeout

When a top-level task is complete:

1. Refresh and prune its change-record: [org-plan](../org-plan/SKILL.md#closure-time-refresh-and-prune).
2. Clear its handoff, set it to `DONE`, and archive it with `ot archive <id> --yes`.
3. Stage the `TASKS.org`, `TASKS.archive.org` and change-record edits in the commit that completes the work. Do not make a separate close commit unless the user asks.
4. Check for the friction signals that [retro](../retro/SKILL.md) defines. An unscanned child `PROCESS` candidate is such a signal: it is lost with the session. Offer one retro when there are signals, and none when there are not.
5. Run `bb <session-recall-skill-dir>/scripts/sessions.bb due --root <repo> --exclude-id "$PI_SESSION_ID"`. If it says `due`, offer one wide retro, separately and at most once in a session. Record a declined offer as [retro](../retro/references/wide-scope.md) says.

When you stop before the task is complete, save its status and a handoff note first.

## Creating, selecting, and updating tasks

- Make each task one concrete outcome that can become `DONE`.
- Keep `TASKS.org` high-level. Put checklists, history and acceptance criteria in the change-record.
- Add discovered work as a new `TODO` task, not as prose. If it does not block the current top-level task, make it a separate top-level task: a child is archived with its parent.
- With `--parent <id>`, a new task goes in the file that owns the parent. For a top-level task that has a record, that file is `TASKS.org`, so use `--tasks <record-path> --section Plan` instead.
- `ot record create` moves existing child tasks into the `* Plan` section of a new record. It does not change an existing record: move remaining duplicates by hand, then run `ot doctor`.
- Edit body prose directly in the file, because `ot` has no command for it. Then check with `ot show <id>` and `ot doctor`. If the edit spans a heading, copy the heading exactly from your latest read. Use `ot retitle` to change heading text.
- In a body, cite a stable symbol, heading or path, not a line number ([org-plan](../org-plan/references/drafting.md#body-discipline)).
- Before you rely on a stored body, check the symbols and paths that it cites. Before you design for a constraint that it states, confirm with the requester that the constraint still applies.
