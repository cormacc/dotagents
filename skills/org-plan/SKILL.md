---
name: org-plan
description: "Draft, review, and execute implementation plans as TASKS.org-linked change-records -- owns change-record sections, subtask migration, and closure-time pruning. Use for 'let's plan', design write-ups, retrospective records, or pruning a change-record at closure."
metadata:
  herdr-orch: workflow
---

# Plan

A change-record is an Org file linked from a task with `#+IMPORT:`. It starts as a plan and becomes the record of what shipped. It is the canonical plan: copy the output of a harness plan mode into it, then discard that output.

This skill owns planning, the content of records, execution against a record, and closure. [org-tasks](../org-tasks/SKILL.md) owns the file format, task lifecycle and the `ot` CLI.

| Session | Read |
|---|---|
| Planner: writes or restructures a plan, or writes a retrospective record | [references/drafting.md](references/drafting.md) in full, before the first draft |
| Orchestrator: delivers an accepted plan through workers | *Executing from a change-record*, with [org-execute](../org-execute/SKILL.md) |
| Inline execution | *Executing from a change-record* |
| Closure of a top-level task | [references/closure.md](references/closure.md) |

Section definitions, the skeleton and `#+STATUS:` values are in [references/change-record-format.md](references/change-record-format.md).

An orchestrator that starts a `planner` child gives it the request, the parent task ID and known constraints, and leaves the plan to the planner and the user. The plan is ready for delivery when the record has `#+STATUS: Accepted`, which only the user's acceptance permits.

For a trivial change, the user can choose to have no record: see [references/drafting.md#Trivial changes: inline plan](references/drafting.md#trivial-changes-inline-plan).

## Two layers in one record

- **Record layer** (`* Intent`, `* Summary`, `* Implementation`, optional `* Validation`): durable. It stays after closure.
- **Plan layer** (the tasks in `* Plan`): temporary. Status changes rewrite it, and closure collapses it.

The durable definition of done is therefore `** Acceptance` in `* Summary`, never only the task bodies.

## Executing from a change-record

Before the first task:

1. Confirm that the user accepted the record. If not, return to planning.
2. Resume through [../org-tasks/SKILL.md#Resuming and agent memory](../org-tasks/SKILL.md#resuming-and-agent-memory), and run `ot record session <task-id>` once in this session.
3. Ask whether to collect questions in `* Open questions` or raise them immediately, unless the user already said.
4. If commits changed the plan's target files after acceptance, check its references and main assumptions against `HEAD`, or delegate a plan review.

For delegated delivery, continue with [org-execute](../org-execute/SKILL.md). For inline execution, do this for each plan task:

1. Set it to `STARTED`.
2. Make the smallest change that satisfies it.
3. Verify each of its acceptance criteria.
4. Set it to `DONE`. Add a short result note only when it is useful.
5. Add discovered work as a `TODO` task in `* Plan` or `TASKS.org`, not as prose.

## Updating change-records after discoveries

- Run all `ot` status and lifecycle commands first, then read the file again before you edit it. Those commands rewrite the file.
- Record discovered prerequisites, decisions, blockers, validation gaps and deferred questions. Keep each addition short. Express a prerequisite that is a task elsewhere as a blocker.
- Do not change the accepted scope, acceptance criteria or a `settled:` decision without the user's acceptance. Reopen a `settled:` decision only with new evidence, reported as a conflict on that decision.
- When you amend an accepted record, check `** Decisions` and the out-of-scope list for entries that the amendment makes false. Report them.
- Extend the record while its intent is unchanged and most of the new scope overlaps. Create a new task and record when the intent changes, the work can be delivered separately, or it starts a new durable domain.

### Voice and density

- Write for an engineer who knows the project. Prefer short declarative bullets.
- Write the end state, not how the work got there. Leave out who did what, the order of work, and what the diff or commit already shows.
- Keep `* Summary` (the condensed current state) separate from `* Implementation` (tactical detail).
- Put long supporting material in a folder beside the record with the same name stem, and link to it.
- Measure length in words (`wc -w`) without `* Plan`. Line counts mean nothing, because prose is not hard-wrapped.

## Closure-time refresh and prune

Before you mark a top-level task `DONE`, read [references/closure.md](references/closure.md) and do each step. In short: refresh `* Summary` to what landed; verify every `** Acceptance` item and anti-criterion, and run each `cmd:`; update the affected specs; turn follow-up work into tasks; then prune the plan layer.

Record a reversed criterion as reversed, with its date and reason, and never delete it. If you relax a criterion that you wrote after your own work failed it, get an independent review first.
