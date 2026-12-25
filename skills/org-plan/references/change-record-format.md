# Change-record format reference

A change-record is an org file linked from a task by `#+IMPORT:`. It starts as a plan and becomes the durable record of what shipped. Prefer `ot record create <task-id>` to scaffold one; use `--mode retrospective` when creating it after work started or finished.

## Contents

- Section order
- Section definitions: required, optional
- Minimal skeleton
- Optional section examples, and acceptance criteria citation
- Spec keyword
- Session keyword
- `#+STATUS:` lifecycle
- Subtask migration

## Section order

`* Intent` → `* Summary` → optional `* User story` → optional `* Behavior` → optional `* Context` → `* Plan` → `* Implementation` → optional `* Validation` → optional `* Open questions`.

Required: `* Intent`, `* Summary`, `* Plan`, `* Implementation`. Optional sections marked above. `* Summary` carries the durable record layer (including `** Acceptance`). `* Plan` is the transient plan layer (see [../SKILL.md#Two layers in one record](../SKILL.md#two-layers-in-one-record)).

## Section definitions

### Required

`* Intent` -- 1--3 sentence durable north-star. *What* we are building and *why*. Stable across the work; this is the constitutional clause that `* Summary` builds on and the premortem stress-tests. Drafted from intent reverse-engineering (see [../SKILL.md#Drafting practices](../SKILL.md#drafting-practices)).

`* Summary` -- condensed evolving memory layer. The cheap reconstruction surface resume tools and humans land on after Intent. Opens with the effort line (see [../SKILL.md#Drafting practices](../SKILL.md#drafting-practices)). Subsections populated as content accrues:

- `** Scope` (required) -- `*** In scope` and `*** Out of scope` lists. Both lists. Out-of-scope items prevent feature creep and feed the premortem ("are we sure we don't need X?").
- `** Acceptance` -- the consolidated ISC (user-confirmed definition of done), grouped into `*** Core functionality`, `*** Edge cases`, `*** Anti-criteria`. See [../SKILL.md#Acceptance criteria](../SKILL.md#acceptance-criteria).
- `** Decisions` -- strategic durable design choices that constrain future work, not every tactical coding call. Captures the chosen approach plus rejected alternatives bulleted underneath. When a decision knowingly conflicts with the project constitution (each `AGENTS.md` that applies, and the relevant skills), record the conflict and rationale explicitly rather than silently diverging. An entry may end with a provenance label: `(settled: user-directed -- over <alternative>)` when the user chose between options shown to them, or `(settled: user-approved)` when the agent proposed with the tradeoff shown and the user assented. No label means agent-inferred. Labelling rules are in [../SKILL.md#Approach exploration](../SKILL.md#approach-exploration).
- `** Shipped` -- user-visible / protocol / code outcomes, populated as work lands. When a planned or discovered contract doc changes, prefix bullets with `ADDED`, `MODIFIED`, or `REMOVED` and name the contract doc. This is the post-hoc outcome, not the planning-time `#+SPEC:` declaration.
- `** Gotchas` -- project-side surprises future implementers should not rediscover. Library/API/protocol facts belong in the relevant skill/reference when one exists.
- `** Risks` -- drafted from premortem; durable risks considered and accepted. Distinct from `** Gotchas` (post-hoc surprise) and `* Open questions` (deferred-not-decided).
- `** Follow-ups` -- pointers to real TODO tasks rather than burying work in prose.

`* Plan` -- executable org TODO headings. Top-level plan tasks are `** TODO ...` so they live under `* Plan` while remaining parseable by task tooling. May be empty in a retrospective record.

`* Implementation` -- tactical decisions, tricky details, maintenance context, and outcomes discovered while executing. If the canonical tactical record lives elsewhere (upstream PR, commit body, vendor doc, RFC), use a concise pointer instead of duplicating it.

`* Validation` *(optional)* -- non-obvious verification evidence worth preserving: manual/exploratory checks, smoke tests, a specific reproduction, performance numbers, or an explicit note that no automated checks were run (and why). Omit it when the only evidence would be that the standard automated suites pass -- green unit/integration tests are an implicit pre-merge requirement, not record-worthy. Closure verifies `** Acceptance` and anti-criteria regardless of whether this section exists.

### Optional

`* User story` -- *As [who], I want [what], so that [why].* Use when there is a real end-user or operator perspective worth preserving -- the "so that" is often the most leaked motivation in any artifact. Skip for refactors, infra, dev-tooling, and observability work; forcing a user story onto those produces filler. Drafting-time aid: closure-prune unless the "so that" still earns its place.

`* Behavior` -- feature-work walkthrough. Two subsections:

- `** Happy path` -- numbered list of steps.
- `** Edge cases` -- bullets of `[case]: [expected behavior]`.

Drafting-time aid: the happy path becomes the implementation; edge cases become anti-criteria or `** Gotchas`. Closure-prune unless the walkthrough preserves something Implementation/Summary do not subsume.

Optionally, when scenario rigour pays for itself (concurrent/stateful edge cases, protocol handshakes, anything where the trigger and outcome are easy to conflate), write a `** Happy path` step or `** Edge cases` bullet in Given/When/Then form instead of the terser default:

```org
** Edge cases
- Given a WAITING task with no :BLOCKED-BY:, when `ot doctor` runs, then it emits `waiting-without-blocker`.
```

This is optional polish, not the default or required form -- do not impose GWT ceremony on straightforward edge cases.

`* Context` -- background, motivation, alternatives, constraints, and trade-offs. **Default to omitting.** Promote only when durable rationale materially exceeds what `* Summary` can carry. At closure, delete Context unless it still earns its place.

`* Open questions` -- deferred questions using heading-text prefixes, not TODO states:

```org
* Open questions
** OPEN Should we batch a follow-up review for related skills?
** DECIDED Should ready-task support add a new fan-in property?
:PROPERTIES:
:DECIDED: [2026-05-02 Sat 11:51]
:END:
Decision: retain `:BLOCKED-BY:`; no `:WAITS_FOR:` field.
```

`OPEN` / `DECIDED` are not task nodes and need no `:CUSTOM_ID:` or lifecycle metadata. Resume tooling surfaces remaining `OPEN` items.

## Minimal skeleton

```org
#+TITLE: Descriptive change-record title
#+DATE: 2026-04-25 Sat
#+PARENT: [[task:01234567-89ab-4def-8123-456789abcdef][Descriptive parent task]]
#+SETUPFILE: ../../TASKS.setup.org
#+STATUS: Draft
#+SESSION: pi:019af3c2-5b7e-7d41-9c2a-3f0e8d6b1a24 workstation [2026-04-25 Sat 09:12]
#+SPEC: [[proj:design/specs/example-domain.org]]

* Intent
One to three sentences. What we are building and why. Stable across the work.

* Summary
*Level:* MVP · *Tests:* smoke · *Docs:* inline

One compact paragraph describing current/final state.

** Scope
*** In scope
- Concrete item 1.
- Relevant contract: `design/specs/example-domain.org` should be reviewed for this change.
*** Out of scope
- Deferred item.

** Acceptance
Consolidated ideal-state checklist (ISC) -- the user-confirmed definition of done. Durable; verified item-by-item at closure (whether or not a `* Validation` section exists).
*** Core functionality
- [ ] Atomic, one-second yes/no criterion.
*** Edge cases
- [ ] Edge criterion.
*** Anti-criteria
- [ ] Must not: side effect we want to prevent.

** Decisions
- Chose Approach X :: Rationale that constrains future work.
  Rejected:
  - Approach Y: brief reason it lost.

** Shipped
- MODIFIED :: `design/specs/example-domain.org` -- concise post-hoc outcome.

** Gotchas
- Project-side surprises future implementers should not rediscover.

** Risks
- Accepted risk (from premortem): mitigation or rationale for accepting.

** Follow-ups
- Pointers to TASKS.org or plan TODOs.

* Plan

** TODO [#A] First executable step :area:
:PROPERTIES:
:CUSTOM_ID: 89abcdef-0123-4567-89ab-cdef01234567
:CREATED: [2026-04-25 Sat 09:10]
:END:
:LOGBOOK:
- Created [2026-04-25 Sat 09:10]
:END:
Acceptance criteria:
- Concrete observable outcome.
- Must not: side effect we want to prevent.

See `src/services/AuthService.ts` `refreshToken` for the existing pattern.

* Implementation
- Tactical outcomes, tricky details, and maintenance context discovered while executing.

* Open questions
** OPEN Should we batch a follow-up review for related skills?
** DECIDED Should ready-task support add a new fan-in property?
:PROPERTIES:
:DECIDED: [2026-05-02 Sat 11:51]
:END:
Decision: retain `:BLOCKED-BY:`; no `:WAITS_FOR:` field.
```

## Optional section examples

```org
* User story
As a [role], I want [capability], so that [outcome].

* Behavior
** Happy path
1. User does X.
2. System responds with Y.
3. Z is persisted.

** Edge cases
- Empty input: return a typed error rather than crashing.
- Concurrent request: last writer wins; no merge attempted.
- Network failure mid-request: client retries with backoff; server idempotent.
```

### Acceptance criteria citation

An `** Acceptance` criterion may optionally cite the spec clause it satisfies and/or the test that asserts it, appended after the criterion text with a `→` separator: `spec:[[proj:PATH]]` and/or `test:` followed by a test reference. Prefer a stable test reference: the file path plus the `deftest`/test name, optionally with a short quoted source anchor from the assertion (`test/widget_test.clj` `dark-mode-render` `"is dark"`). Reserve a bare line number or range for cheap-to-re-derive one-off pointers -- it drifts silently as unrelated tests land above it. Both tokens are optional and independent; citing a spec without a test is fine for `*** Anti-criteria` (the anti-criterion itself is the evidence) but for `*** Core functionality` / `*** Edge cases` a spec-citing criterion should also cite a `test:` -- `ot doctor` nudges (never blocks) when one is missing. Citations are opt-in: an uncited criterion produces no finding.

```org
- [ ] Widget renders in dark mode → spec:[[proj:design/specs/theming.org]] test:`test/widget_test.clj` `dark-mode-render`
```

A criterion may instead, or also, cite a runnable evidence command as `cmd:` followed by an inline-code command, for example ``cmd:`bb test-clojure widget-test` ``. Write it from the request when you draft the criterion, before the plan exists, so that later research or planning cannot narrow what it measures. The command must:

- exit 0 only when the outcome holds;
- measure the outcome itself, not a record that says it is done, such as a checkbox or table cell;
- be read-only and self-contained: no tree mutation, no network, no state outside the repository;
- be able to pass without a person, a paired device or another manual step.

Use no `cmd:` when only a person can observe the outcome. A command that fails before implementation is expected. Closure verification runs each `cmd:`; see [closure.md](closure.md). For `ot doctor`, a `cmd:` counts as evidence in the same way as a `test:`.

The `ot doctor` finding that this feeds is in [../../org-tasks/references/ot-cli.md#Spec keyword and checks](../../org-tasks/references/ot-cli.md#spec-keyword-and-checks).

## Spec keyword

One keyword, `#+SPEC:`, used in two contexts (disambiguated by the file it appears in), always carrying a bare `[[proj:PATH]]` org link (repo-root relative, navigable in Emacs from both TASKS.org and records; the labelled `[[proj:PATH][label]]` form, bare non-link paths, and absolute/`..`-escaping paths are malformed):

- In `TASKS.org` -- *discovery input*: zero or more repeatable declarations of where a project's living specs live (a spec file or a folder, recursive). Project-wide, not per-record. See org-tasks [../../org-tasks/references/ot-cli.md#`ot spec list`](../../org-tasks/references/ot-cli.md#ot-spec-list) for the default root, implicit specs, and rooted/transitive discovery rules. An agent may also honour a `#+SPEC:` in gitignored `TASKS.local.org`; `ot doctor` checks only the `TASKS.org` declarations.
- In a change-record -- *planning-time relevance declaration*: which individual specs from the discovered set are relevant to this particular change; `ot doctor` may nudge at closure if a listed spec is unchanged in git.

Use repeated `#+SPEC:` declarations when work is expected to change durable behaviour, public APIs, protocols, domain models, or agent/operator workflow:

```org
#+SPEC: [[proj:design/specs/data-model.org]]
#+SPEC: [[proj:skills/org-plan/SKILL.md]]
```

Opt out with `#+NO_SPEC: true`. See org-plan [../SKILL.md#Spec planning](../SKILL.md#spec-planning) for when to declare vs opt out, and org-tasks [../../org-tasks/references/ot-cli.md#Spec keyword and checks](../../org-tasks/references/ot-cli.md#spec-keyword-and-checks) for the canonical `ot doctor` findings (`spec-untouched`, `spec-value-malformed`, `spec-path-dangling`).

## Session keyword

`#+SESSION:` names one agent session that edited the record. It is the index from the record into the lossless session log, for detail that the record does not hold. Repeat it, one line for each session:

```org
#+SESSION: pi:019af3c2-5b7e-7d41-9c2a-3f0e8d6b1a24 workstation [2026-04-25 Sat 09:12]
```

- Value syntax :: `pi:<session-id> <host> [<start>]`. `pi:` marks a pi session ID. `<host>` is the short host name of the machine that ran the session. `<start>` is the session start as an inactive org timestamp in local time, `[YYYY-MM-DD Day HH:MM]`.
- Position :: in the header, before `* Intent`, with the `#+SESSION:` lines together in start order. The writer adds a line after the last `#+SESSION:` line, or after the last header keyword when the record has none.
- Writer :: `ot record session <task-id>` appends the current session and does nothing when the record already names it; `ot record create` writes the line when a session is known. See org-tasks [../../org-tasks/references/ot-cli.md#Session references](../../org-tasks/references/ot-cli.md#session-references).
- The session log stays on the host that ran the session. The reference does not copy, check in or sync the log. On another host the reference still dates the work, and the host name tells the reader where the log is.
- `ot` refuses to write a value outside this syntax. `ot doctor` reports a malformed value, for example one written by hand, as the advisory `session-value-malformed`; it reads only records that hold at least one plan task. A session log that is absent from the current host is not a finding.
- The `session-recall` skill finds and reads the referenced sessions.

## `#+STATUS:` lifecycle

`#+STATUS:` is advisory only. Task-level state remains owned by org-tasks. Advance it manually as the record matures -- `Draft` while planning, `Review` when handing off for sign-off, `Accepted` once approved, `Active` during execution, `Complete` at closure. Nothing enforces these transitions. Set `Accepted` when the user accepts the draft: `org-execute` delivers only an accepted record.

| Status | Meaning |
|--------|---------|
| Draft | Under development; not ready for execution |
| Review | Ready for human / agent review |
| Accepted | Approved; ready to execute |
| Active | Execution in progress |
| Complete | Record deliverable complete; parent closure still governed by TASKS.org |
| Archived | Superseded or cancelled at record level |

## Subtask migration

When a TASKS.org parent already has subtasks and a new proactive record is created, `ot record create` moves those subtask trees into the record under `* Plan`, preserving their `:CUSTOM_ID:` values and nesting. The parent keeps `#+IMPORT:` and loses the local subtask trees, so the graph has one canonical writable node per UUID.

Before:

```org
** TODO Implement authentication
:PROPERTIES:
:CUSTOM_ID: parent-id
:END:
*** TODO Add login endpoint
:PROPERTIES:
:CUSTOM_ID: child-id
:END:
```

After:

```org
** TODO Implement authentication
:PROPERTIES:
:CUSTOM_ID: parent-id
:END:
#+IMPORT: [[plan:authentication.org]]
```

```org
* Plan
** TODO Add login endpoint
:PROPERTIES:
:CUSTOM_ID: child-id
:END:
```

`ot record create` does not modify existing record files during migration. If a record already exists, move any remaining duplicated subtasks manually and run `ot doctor`.

Fresh plan-only tasks get new UUIDs via `ot uuid` or `ot create`. Never invent UUIDs in prose.
