---
name: org-plan
description: "Draft, review, and execute implementation plans as TASKS.org-linked change-records -- owns change-record sections, subtask migration, and closure-time pruning. Use for 'let's plan', design write-ups, retrospective records, or pruning a change-record at closure."
metadata:
  herdr-orch: workflow
---

# Plan

Use this skill when the user asks for a plan. A plan is the leading content of a change-record -- a separate org file linked from a task via `#+IMPORT:` that begins life as a plan and becomes the record of what shipped as work proceeds.

This skill owns planning methodology and change-record section conventions. `org-tasks` (`../org-tasks/SKILL.md`) owns file format, task lifecycle, persistence rules, and the `ot` CLI. Prefer `ot record create <task-id>` to scaffold a change-record before filling the sections below; use `ot record create <task-id> --mode retrospective` after work has started or completed. The default file name comes from the task summary and can be long. Before you scaffold an interactive plan, propose the file name to the user, then pass it with `--path`. If the generated scaffold predates the current section contract, add/reorder sections before filling them.

The change-record is the canonical plan: copy any harness plan-mode output into it, then discard that output.

Detailed skeletons, `#+STATUS:` values, `#+SPEC:` / `#+NO_SPEC:` examples, and subtask-migration examples live in `references/change-record-format.md`.

## Drafting flow

1. Read the context, and propose the file name. Scaffold with `ot record create`, then record the session (*Session references*).
2. Confirm intent, scope and the effort line with the user (*Intent reverse-engineering*, *Effort line*).
3. Find the affected specs and the prior records (*Spec planning*, *Prior records*).
4. Agree the acceptance criteria with the user (*Acceptance criteria*).
5. Explore approaches; the user chooses (*Approach exploration*).
6. Run the premortem (*Premortem*).
7. Write the `* Plan` tasks (*Body discipline*).
8. Run `ot doctor`, fix its findings, and show the draft. Set `#+STATUS: Accepted` only when the user accepts it.

Keep a stage short when the change is simple. For a trivial change, see *Trivial changes: inline plan*.

## Executing from a change-record

For delegated delivery of an accepted record, use [org-execute](../org-execute/SKILL.md). It coordinates assignment selection, batching, review gates, integration and recovery through `herdr-orch`; this skill retains the canonical plan, acceptance, decisions and closure rules. Inline execution keeps the loop below.

Before starting, ask whether questions should be batched in `* Open questions` for final review or raised immediately. Then resume via [../org-tasks/SKILL.md#Resuming and agent memory](../org-tasks/SKILL.md#resuming-and-agent-memory). If commits touching the plan's target surface landed after the record was accepted, re-verify its pinned references and load-bearing assumptions against HEAD (or delegate a plan review) before implementing -- stale pins and drifted contracts are cheaper to catch before code exists.

For each plan task:

1. Mark it `STARTED` when beginning now.
2. Implement the smallest change that satisfies the task.
3. Verify the change.
4. Mark it `DONE` and add a short result note only when useful.
5. Add newly discovered follow-up work as TODO tasks under `* Plan` or `TASKS.org`, not as inline prose.
6. Handle questions per the agreed mode: append to `* Open questions` or raise immediately.

## Updating change-records after discoveries

When an update combines `ot` lifecycle mutations with direct record edits, run all `ot` mutations first, then re-read the owning file before composing edits. Lifecycle writes rewrite the record and invalidate earlier exact-text snapshots.

Update the record when implementation reveals durable work or rationale: prerequisites, decisions, validation gaps, refactors, blockers, or deferred questions. Keep additions concise and task-shaped.

For discovered prerequisites that are tasks elsewhere in the graph, express the dependency via `:BLOCKED-BY:` / `:BLOCKED-BY+:`; see `org-tasks` for ready-task semantics.

When amending an accepted record, re-scan `** Decisions` and `** Scope`'s out-of-scope list for premises the amendment invalidates, and surface them yourself. An amendment that changes the mechanism usually falsifies a rejection or an exclusion recorded against the old one, and those entries read as still-current until someone notices.

## Closure-time refresh and prune

Before you mark a top-level task `DONE`, read [references/closure.md](references/closure.md) and do each step. In short: refresh `* Summary` to what landed; verify every `** Acceptance` item and anti-criterion, and run each `cmd:`; update the affected specs; turn follow-up work into tasks; then prune the plan layer. Record a reversed criterion as reversed, with its date and reason, and never delete it. Relaxing a criterion that you authored after your own work failed it needs independent review.

## Two layers in one record

A change-record fuses two layers with different lifecycles in one file:

- **Record layer** (`* Intent`, `* Summary`, `* Implementation`, optional `* Validation`) -- durable memory. Accretes and survives past closure. Owned by this skill.
- **Plan layer** (`* Plan` TODO tasks) -- execution scaffolding. Churns through status/`:LOGBOOK:` writes and collapses at closure. Lifecycle owned by `org-tasks`.

Keeping both in one file preserves a single `#+IMPORT:` resume surface. The cost is that status churn rewrites the file and plan-task bodies are transient -- so the durable definition of done lives in the record layer (`** Acceptance`), never only in task bodies. At closure the plan layer collapses; see *Closure-time refresh and prune*.

## Planning principles

- Prefer plans that can be executed and verified task-by-task. A plan task is useful only when its acceptance criteria are observable. Keep the mechanical fallout of a change in the same task as its cause (renamed references, updated call sites, adjusted fixtures); a task whose acceptance criteria cannot be met until a later task lands is mis-split.
- Keep `* Summary` (condensed final/current state) and `* Implementation` (detailed tactical ledger) distinct. They serve different readers. Add `* Validation` only when there is non-obvious verification evidence to preserve (see its section).
- Capture durable design decisions in `* Summary` or a promoted `* Context` so later sessions do not reverse-engineer them from `git log`.
- Keep the change-record `.org` file canonical. If durable supporting resources are too verbose or awkward for the record body (research reports, screenshots, transcripts, generated audits), put them in an optional same-stem folder beside the record (for `design/log/YYYY-slug.org`, use `design/log/YYYY-slug/`) and link/summarise them from the record.
- For non-trivial work with durable behavioural/API/protocol/domain impact, identify the living contract docs up front and record them with `#+SPEC:` before implementation (see *Spec planning*).
- Stop planning once the plan is actionable. A 40-item ISC for a prototype is over-spec; a `** Decisions` list that pre-commits to extension points no one has asked for is gold-plating.

## Voice and density

Plans are written for engineers with project context. Optimise for signal density, not narrative.

- Assume the reader knows the codebase, terminology, and motivation that led to the task.
- Prefer terse declarative bullets over paragraphs. Use paragraphs only when a bullet cannot carry the rationale.
- Default to omitting `* Context`. Promote it only when durable rationale materially exceeds what `* Summary` can carry.
- Plan-task bodies are acceptance criteria plus, at most, one pointer or non-obvious constraint.
- Avoid preamble, marketing tone, future-tense implementation narrative after work lands, and prose that restates task headings.
- Write the end state, not the journey to it. A record describes what now exists and why it is that way; it is not a chronicle of how it got built. Delivery mechanics -- which agent did what, task sequencing, what was tried first -- are not durable. Do not re-enumerate what the diff and commit already carry: name a changed contract because a reader must know its shape changed, not to inventory files.
- Do not hard-wrap ([../org-tasks/SKILL.md#Protocol summary](../org-tasks/SKILL.md#protocol-summary)). Line counts therefore say nothing about density: measure prose in words (`wc -w`), and exclude the `* Plan` scaffolding.
- At closure, delete spike-style `* Implementation` subsections such as `*** What worked`, `*** What's awkward`, or `*** Implications for task N`; condense durable findings into Summary decisions/gotchas or implementation outcomes.

## Change-record sections

Read [references/change-record-format.md](references/change-record-format.md) before creating or restructuring a record. It owns required and optional sections, section order, the skeleton, and format examples. Keep drafting and closure policy here; do not copy section definitions into prompts or adapters.

### Session references

Each session that edits a record runs `ot record session <task-id>` once. It adds one `#+SESSION:` line, the index from the record into the session log, and does nothing when the record already names the session. Syntax: [references/change-record-format.md#Session keyword](references/change-record-format.md#session-keyword).

## Acceptance criteria

For commit-pinned dependencies, specify the required content at that revision as the implementation acceptance criterion. Add branch-merge or release-state gates only when the user or project policy explicitly requires them.

### Ideal-state checklist (ISC) vs acceptance criteria

The **ideal-state checklist (ISC)** is the consolidated, user-confirmed definition of done for the whole change: atomic, binary, one-second-verifiable criteria grouped into core functionality, edge cases, and anti-criteria. It is a planning artefact, drafted and signed off before the executable plan exists, and it lives in `** Acceptance` under `* Summary` so it survives closure-time pruning of task bodies.

**Acceptance criteria** are the per-task projection of the ISC: each plan task carries the slice it satisfies, as the `Acceptance criteria:` list described below.

For non-trivial plan tasks, put a short `Acceptance criteria:` bullet list at the top of the task body. Each bullet is a single concrete observable outcome ("X renders", "Y round-trips byte-identically") rather than an implementation step -- yes/no verifiable in one second.

### Spec/test citation on acceptance criteria

A criterion can end with `→` and the evidence for it: `spec:[[proj:PATH]]`, `test:` with a test reference, or `cmd:` with a runnable command that exits 0 only when the outcome holds. Citations are optional. Write a `cmd:` from the request when you draft the criterion, before the plan exists, so that later research or planning cannot narrow what it measures. Before you add a citation, read [references/change-record-format.md#Acceptance criteria citation](references/change-record-format.md#acceptance-criteria-citation): it holds the forms and the conditions that a `cmd:` must meet.

### Splitting test

Before committing a criterion, scan it:

- Contains "and" / "with" / "including"? → split into two.
- Can part A pass while part B fails? → separate them.
- Contains "all" / "every" / "complete"? → enumerate what "all" means.
- Names alternatives ("A, B or C", "X or Y")? → cite one test for each alternative, and confirm each by a separate mutation.
- Names a *set* ("candidates", "members", "the sealed items")? → say which operation it scopes. An implementer collapses a single noun that governs two consumers into one behaviour. Where one word could govern two behaviours, write both or split the criterion.

Splitting acts on criteria, not on edit sites: work that must edit the same function or form belongs in one task even when its criteria are separately observable, since separate tasks cannot then be executed concurrently.

### Anti-criteria

When a non-goal would be easy to violate by accident, capture it as an anti-criterion in the same list, prefixed `Must not:` (or under a dedicated `Anti-criteria:` heading for plan tasks with several). Examples: *Must not: write to the production database. Must not: introduce a new top-level dependency. Must not: change the public API signature.*

When a `Must not:` check compares with a fixed commit (for example `git diff --quiet <commit> -- <paths>`), exclude each path that a task in the parent's `:BLOCKED-BY:` chain will change. Otherwise the planned change of the prerequisite fails the check.

### Body discipline

Each plan task's body is the criteria list plus, at most, one pointer or non-obvious constraint. Prefer a stable symbol reference (file path plus function or var name) to a similar existing pattern -- never a bare line number or range, which drifts between planning and execution -- or an inline code sketch when no reference fits. For a repo-relative file pointer, use a single inline-code token such as `skills/org-tasks/SKILL.md`; `ot doctor` advises when a constrained citation under an existing root does not resolve. Cite a file outside the repository with an absolute or `~/` path, because `ot doctor` resolves a relative inline path against the repository root. Skipping examples leads to workers reporting back for clarification -- spend the 30 seconds now.

## Drafting practices

These are process notes, not new sections. They feed the section content above.

### Intent reverse-engineering

Before writing `* Intent`, internally answer:

1. *Explicit asks* -- what the user concretely said.
2. *Implicit needs* -- what they want but did not say ("add login" implies sessions, logout, errors).
3. *Out of scope* -- what they explicitly do not want.
4. *Obvious not-wanted* -- a quick fix does not want a refactor.
5. *Speed* -- "quick" / "just" → minutes; "properly" / "thoroughly" → take the time needed.

Distil these into 1--3 Intent sentences. Surface unresolved items as `* Open questions` rather than papering over them. Items 2 and 3 feed `** Scope`. Item 5 feeds the effort line.

### Effort line

Single line at the head of `* Summary`:

```org
*Level:* prototype | MVP | production | critical · *Tests:* none / smoke / thorough / comprehensive · *Docs:* none / inline / README / full
```

Pick one value per dimension. Calibrates ISC tightness, plan-task acceptance criteria detail, and the closure-prune bar.

### Spec discovery (`#+SPEC:`)

`#+SPEC:` names specification documents as bare `[[proj:PATH]]` links. In `TASKS.org` it declares where the project's living specs are (files or folders). In a change-record it lists the specs relevant to that task: cite **individual sub-specs**, not broad roots or folders.

Run `ot spec list --format json` for the discovered set: the declared roots (default `./design/SPEC.org`), root `README.*`, `AGENTS.md`, the skills directory, and everything that they link to. With no declaration and no default file, only the implicit specs apply. Traversal rules: [../org-tasks/references/ot-cli.md#`ot spec list`](../org-tasks/references/ot-cli.md#ot-spec-list).

### Spec planning

For MVP / production / critical work that can change durable behaviour, public APIs, protocols, domain models, or agent/operator workflow, identify impacted living contracts before drafting the executable plan.

1. Prefer a codebase-scout subagent when the question is "which in-repo docs/specs/schemas does this codebase change touch?" Use a research subagent when the trigger is external knowledge or a new external capability.
2. Identify relevant individual specs from the set discovered per *Spec discovery* above, then record task-relevant specs as repeated `[[proj:PATH]]` keywords near the top of the record:

   ```org
   #+SPEC: [[proj:skills/org-plan/SKILL.md]]
   #+SPEC: [[proj:design/specs/data-model.org]]
   ```

3. Mirror the relevance in human-readable `*** In scope` bullets so implementers work the checklist.
4. Propose a new spec only when scope introduces a durable new domain with no existing contract home. If a canonical contract already exists in code or docs (for example a skill file, OpenAPI document, schema namespace, or migration set), couple to that artifact directly instead of creating a duplicate under `design/specs/`.
5. Skip this step with `#+NO_SPEC: true` for prototype work, trivial/single-file fixes that do not alter a contract, or projects with no durable contract layer. Do not use the opt-out to avoid updating stale docs.

### Discovery and incoming requests

For an incoming request, overloaded terminology, unresolved multi-session decisions, a question-first prototype or a costly interface choice, read [references/discovery.md](references/discovery.md). Use its intake checks and bounded discovery only where they remove a real planning blocker; keep this skill's record, acceptance and approval contracts.

### Prior records

For non-trivial work, search `design/log/` `** Gotchas` and `** Decisions` for the area's identifiers before approach exploration: `rg` first, a read-only `scout` when the area is broad. Cite each applicable finding with its record link in `** Decisions` or `** Risks`. Do not create a separate learnings store.

### Approach exploration

Before drafting `* Plan` for non-trivial changes, list 2--3 plausible approaches with real tradeoffs. Pick one; record the chosen approach in `** Decisions` with rejected alternatives bulleted underneath:

```org
** Decisions
- Chose Approach A (in-process adapter) :: cheapest path; ships first.
  Rejected:
  - Approach B (separate service): unnecessary process boundary for the expected load.
  - Approach C (rewrite): scope explodes; no payoff against ISC.
```

This preserves the rejected paths when re-litigation happens later.

A `** Decisions` entry may carry a `settled:` label (see [references/change-record-format.md](references/change-record-format.md)). Only the user's choice or assent in the conversation creates one: never label a proposal that the user has not examined, and never upgrade bare assent to `user-directed`. Reopen a labelled decision only with new evidence, reported as a conflict on that decision; changing it needs the user's acceptance. Challenge an unexamined user directive once, during approach exploration or the premortem. A label never lowers the severity of a defect finding.

### Premortem

Before drafting `* Plan`, assume the plan has failed. Work backwards:

1. *Riskiest assumptions* -- 2--5 untested + load-bearing + implicit assumptions. For each: what happens if it is wrong?
2. *Failure modes* -- 2--5 realistic ways this fails (built the wrong thing; works locally, breaks in prod; blocked by dependency).
3. *Staged-plan entry requirements* -- when the plan advances through stages (version stops, migrations, environments), check what each stage *requires on entry*, especially the last one. Establishing a requirement at the first stage and generalising it across the plan hides a requirement that only a later stage has.
4. *Constitution conformance* -- does the plan conflict with the project constitution: each `AGENTS.md` that applies (project and portable) and the relevant skills? Do not create a separate constitution file. If so, treat it as a failure mode: resolve it or record the conflict explicitly.

Triage: mitigate the high-impact ones (turn into plan tasks); accept the rest and capture under `** Risks`. Skip the premortem for trivial changes (single file, easy rollback, pure exploration).

### Delegation

When a fact is blocking a planning decision, decide deliberately:

| Situation | Action |
|-----------|--------|
| User-preference question (scope, effort, UX) | Ask the user. |
| Codebase fact you have not verified | Spawn a `scout`-style subagent. |
| External knowledge you do not have | Spawn a `researcher`-style subagent. |
| Draft change-record needs review | Spawn a read-only `reviewer`; the orchestrator applies only approved findings. |
| You can answer from context in 30 seconds | Just answer. |
| The gap is not blocking a decision | Note it under `* Open questions`, move on. |

Wait for any spawned subagent before continuing the section. Fold findings into `** Decisions` / `* Context` / `* Implementation` as appropriate. Do not assign review-only change-record work to a write-enabled worker.

### Update vs new change

Extend the current task/record when the original intent still holds and most of the new scope overlaps the current plan. Spawn a new task/record when the intent changes, scope explodes, the original work is independently completable, or the follow-on would force unrelated contract/spec impacts into one record. Rule of thumb: update for unchanged intent + majority overlap; new change for changed intent, separable delivery, or a new durable domain.

### Trivial changes: inline plan

For a trivial single-task change -- one or two files, a one-sentence design, easy rollback -- the user may opt out of a change-record: document the agreed approach, acceptance bullets, and anti-criteria inline in the TASKS.org task body and implement directly. This is a deliberate, scoped exception to keeping TASKS.org high-level; a few bullets only. Create a record as usual whenever decisions, validation evidence, or multiple plan tasks need a durable home.

## Plan task metadata and status

Plan task headings may nest deeper than level 2. Status discipline, including parent propagation, `:STARTED:`, `CLOSED:`, and `:LOGBOOK:`, is owned by `org-tasks` and should be changed through `ot status` or pi tooling.

Hand-authored skeletons may omit `:LOGBOOK:` until the first automated status write. Fresh plan-only tasks get UUIDs via `ot uuid` or `ot create`; never invent UUIDs in prose.

To add a task inside an existing change-record, use `ot create <summary> --parent <plan-task-id>`: the anchor resolves through the `#+IMPORT:` link and the new task is written to the record that owns it. For a new top-level task in a record's `* Plan` section, target the record directly with `ot create <summary> --tasks <record-path> --section Plan`.

## Subtask migration from TASKS.org

Before you migrate existing subtasks into a change-record, read [references/change-record-format.md#Subtask migration](references/change-record-format.md#subtask-migration). `ot record create` does the migration for a new record. The reference gives the manual steps for an existing record.

New plan-only work units that have no TASKS.org analogue also get fresh UUIDs and `:CREATED:` properties.

## Retrospective change-records

Here "retrospective" means an after-the-fact project change-record reconstructed from delivered work and history. It is distinct from the [`retro`](../retro/SKILL.md) end-of-session learning workflow. Creating or closing this record does not itself trigger retro.

When drafting after work has started or completed:

- Scaffold with `ot record create <id> --mode retrospective` so the tool returns the `git log` scope derived from `:STARTED:` and `CLOSED:`.
- Mark already-completed work `DONE`, current work `STARTED`, and remaining follow-ups `TODO`.
- Draft `* Summary` from the delivered/current state, not from wishful planning language.
- Record key implementation outcomes in `* Implementation`; add `* Validation` only for non-obvious verification evidence (not routine green suites).
- Do not rewrite history to look planned in advance. Preserve LOGBOOK history emitted by tooling.
