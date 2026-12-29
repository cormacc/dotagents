# Drafting a change-record

Read this in full before you write or restructure a plan. The planner uses it interactively with the user. The section definitions and the skeleton are in [change-record-format.md](change-record-format.md).

Contents: drafting flow; intent; effort line; specs; prior records; discovery; approaches; acceptance criteria; premortem; plan tasks; blocking facts; voice; trivial changes; existing subtasks; retrospective records.

## Drafting flow

1. Read the context. Propose a file name to the user, because the default comes from the task summary and can be long. Scaffold with `ot record create <task-id> --path <file>`, which also records the session, and add `#+STATUS: Draft`.
2. Confirm the intent, scope and effort line with the user.
3. Find the affected specs and the prior records.
4. Explore approaches. The user chooses.
5. Agree the acceptance criteria with the user, before you write plan tasks.
6. Run the premortem.
7. Set `#+STATUS: Review`, show the record, and ask for sign-off.
8. Write the `* Plan` tasks. Run `ot doctor` and fix its findings, except `spec-untouched`, which is normal before implementation.
9. Show the tasks. Set `#+STATUS: Accepted` only when the user accepts the plan. If the user is not available, leave it at `Review`.

Keep a stage short when the change is simple. Stop when the plan is actionable: a 40-item checklist for a prototype, or extension points that nobody asked for, is too much.

## Intent reverse-engineering

Before you write `* Intent`, answer these for yourself:

1. *Explicit asks:* what did the user say?
2. *Implicit needs:* what do they want but did not say? "Add login" implies sessions, logout and errors.
3. *Out of scope:* what do they not want?
4. *Obvious not-wanted:* a quick fix does not want a refactor.
5. *Speed:* "quick" or "just" means minutes. "Properly" or "thoroughly" means take the time needed.

Write one to three sentences of intent from the answers. Items 2 and 3 feed `** Scope`, and item 5 feeds the effort line. Put what you cannot resolve in `* Open questions`.

## Effort line

Put one line at the head of `* Summary`, with one value for each dimension:

```org
*Level:* prototype | MVP | production | critical · *Tests:* none / smoke / thorough / comprehensive · *Docs:* none / inline / README / full
```

It sets how strict the acceptance criteria are, and how much the closure prune keeps.

## Spec discovery (`#+SPEC:`)

`#+SPEC:` names specification documents as bare `[[proj:PATH]]` links. In `TASKS.org` it declares where the project's living specs are (files or folders). In a record it lists the specs that this task can affect: cite **individual sub-specs**, not broad roots or folders.

Run `ot spec list --format json` for the discovered set. It contains the declared roots (default `./design/SPEC.org`), root `README.*`, `AGENTS.md`, the skills directory, and everything that they link to. Traversal rules: [../../org-tasks/references/ot-cli.md#`ot spec list`](../../org-tasks/references/ot-cli.md#ot-spec-list).

## Spec planning

Do this for MVP, production or critical work that can change durable behaviour, a public API, a protocol, a domain model or an agent or operator workflow.

1. Find the contracts that the change affects. Use a `scout` when the repository is large, and a `researcher` for an external capability.
2. Add one `#+SPEC:` line for each at the top of the record:

   ```org
   #+SPEC: [[proj:skills/org-plan/SKILL.md]]
   #+SPEC: [[proj:design/specs/data-model.org]]
   ```

3. Repeat them as readable `*** In scope` bullets.
4. Propose a new spec only for a durable new domain that has no contract. If code or a document already holds the contract, cite that.
5. Use `#+NO_SPEC: true` for a prototype, a trivial fix that changes no contract, or a project without contracts. Do not use it to avoid updating a stale document.

## Prior records

For non-trivial work, search `** Gotchas` and `** Decisions` in `design/log/` for the identifiers of the area, before you explore approaches. Use `rg` first, or a `scout` when the area is broad. Cite each applicable finding, with a link, in `** Decisions` or `** Risks`. Do not create a separate store of learnings.

## Discovery and incoming requests

For an incoming request, ambiguous terms, decisions that need several sessions, a prototype that answers a question, or a costly interface choice, read [discovery.md](discovery.md). Use it only to remove a real planning blocker.

## Approach exploration

For a non-trivial change, list two or three plausible approaches with their real trade-offs. Record the choice and the rejected alternatives:

```org
** Decisions
- Chose Approach A (in-process adapter) :: cheapest path; ships first.
  Rejected:
  - Approach B (separate service): unnecessary process boundary for the expected load.
  - Approach C (rewrite): scope explodes; no payoff against ISC.
```

An entry can carry a `settled:` label (forms: [change-record-format.md](change-record-format.md)). Only the user's choice or assent in the conversation creates one. Never label a proposal that the user has not examined, and never change bare assent to `user-directed`. Challenge an unexamined directive from the user once. If you find new evidence against a settled choice, keep the choice and add an `OPEN` question. A label never lowers the severity of a defect finding.

## Acceptance criteria

The **ideal-state checklist (ISC)** is the definition of done for the whole change, and the user confirms it. Each criterion is atomic, answers yes or no, and can be checked in one second. Put it in `** Acceptance`, grouped into core functionality, edge cases and anti-criteria. Each plan task then carries the part that it satisfies.

For a dependency pinned to a commit, make the required content at that commit the criterion. Require a branch merge or a release only when the user or project policy does.

### Splitting test

Check each criterion before you keep it:

- It contains "and", "with" or "including", or part A can pass while part B fails: split it.
- It contains "all", "every" or "complete": list what that means.
- It names alternatives ("A, B or C"): cite one test for each, and confirm each with a separate mutation.
- It names a set ("candidates", "members"): say which operation the set applies to. If one word can govern two behaviours, write both or split the criterion.

### Anti-criteria

When a non-goal is easy to violate by accident, add it as a criterion that starts with `Must not:`. Example: *Must not: introduce a new top-level dependency.*

When a `Must not:` check compares with a fixed commit, for example `git diff --quiet <commit> -- <paths>`, exclude each path that a prerequisite task in `:BLOCKED-BY:` will change.

### Spec/test citation on acceptance criteria

A criterion can end with `→` and its evidence: `spec:[[proj:PATH]]`, `test:` with a test reference, or `cmd:` with a command that exits 0 only when the outcome holds. Citations are optional. Write a `cmd:` from the request when you draft the criterion, so that later research cannot narrow what it measures. Before you add one, read [change-record-format.md#Acceptance criteria citation](change-record-format.md#acceptance-criteria-citation).

## Premortem

Skip this for a trivial change. Otherwise assume that the plan failed, and find out why:

1. *Riskiest assumptions:* two to five that are untested, implicit and load-bearing. What happens if each is wrong?
2. *Failure modes:* two to five realistic ones, such as the wrong thing built, or a break only in production.
3. *Stages:* if the plan has stages (versions, migrations, environments), check what each one requires on entry, especially the last. A requirement that holds at the first stage can change later.
4. *Project constitution:* does the plan conflict with an `AGENTS.md` that applies, or with a relevant skill? Resolve the conflict, or record it. Do not create a separate constitution file.

Turn the high-impact items into plan tasks. Record the others in `** Risks`.

## Plan tasks

- Make each task executable and verifiable alone. Keep the mechanical results of a change (renamed references, call sites, fixtures) in the task that causes them. If a task cannot meet its criteria until a later task lands, the split is wrong.
- Work that edits the same function or form belongs in one task, even when its criteria are separate: two tasks could not run concurrently.
- Create top-level plan tasks with `ot create "<summary>" --tasks <record-path> --section Plan`, and subtasks with `--parent <plan-task-id>`. Add a blocker only for a real dependency. Never invent a UUID.

### Body discipline

A worker reads the task without this conversation. Its body is an `Acceptance criteria:` list, plus only what the worker cannot easily find: one pointer or code sketch, a non-obvious constraint, or an unusual test command.

- Write each criterion as an observable outcome ("X renders"), not as a step.
- Point to a similar existing pattern by file path and symbol, never by line number. Without a pattern, add a short code sketch. A missing example makes the worker come back with questions.
- Write a repository path as one inline-code token, such as `skills/org-tasks/SKILL.md`, so that `ot doctor` can check it. Use an absolute or `~/` path for a file outside the repository.

## Delegation

When a missing fact blocks a planning decision:

| Situation | Action |
|---|---|
| A preference (scope, effort, UX) | Ask the user |
| A codebase fact that you have not verified | `scout` |
| External knowledge | `researcher` |
| You can answer from context | Answer |
| It does not block a decision | Add it to `* Open questions` |

Wait for the child before you continue the section, and put its findings in the record. The orchestrator, not the planner, starts a `reviewer` for a finished draft and applies only approved findings. Do not give review-only work to a persona that can write.

## Voice

Follow [../SKILL.md#Voice and density](../SKILL.md#voice-and-density). Leave out `* Context` unless durable rationale does not fit in `* Summary`. Do not write a preamble, marketing language or prose that repeats a heading.

## Trivial changes: inline plan

For one task that changes one or two files, has a one-sentence design and is easy to undo, the user can choose to have no record. Write the approach, acceptance bullets and anti-criteria in the task body in `TASKS.org`. Create a record when decisions, evidence or several plan tasks need a durable home.

## Existing subtasks

`ot record create` moves existing subtasks into a new record. For an existing record, read [change-record-format.md#Subtask migration](change-record-format.md#subtask-migration) first.

## Retrospective change-records

This is a record written after the work started or finished. It is not the [retro](../../retro/SKILL.md) workflow, and does not start one.

- Scaffold with `ot record create <id> --mode retrospective`, which returns the `git log` range.
- Set finished work to `DONE`, current work to `STARTED` and follow-ups to `TODO`.
- Write `* Summary` from the delivered state. Add `* Validation` only for evidence that is not a routine green suite.
- Do not make the history look planned. Keep the LOGBOOK entries.
