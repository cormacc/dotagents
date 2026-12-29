---
name: herdr-orch
description: "Delegate work to Herdr subagents with the `oh` CLI: spawn, fan out or run a persona (scout, reviewer, worker, ...), then collect, validate and close. For direct Herdr control, use `herdr`. Requires HERDR_ENV=1 or HC_TERMINAL_ID."
---

# Herdr subagents

Use `scripts/oh` to delegate work to subagents. It needs `HERDR_ENV=1` (Herdr TUI) or `HC_TERMINAL_ID` (herdr-app), and refuses an unsuitable runtime. `<skill-dir>` is the directory that holds this file, for example `~/.agents/skills/herdr-orch`.

```sh
OH="<skill-dir>/scripts/oh"
"$OH" task run scout --task 'Locate the implementation and report paths.'   # blocks for the result
"$OH" task start worker --model light --task-file brief.md                 # returns the full task UUID
"$OH" task start --task 'Summarise the build failure.'                     # fresh child without a persona
"$OH" task collect <full-task-uuid> --wait --timeout 600000
"$OH" task collect --any --wait --timeout 1800000                           # fan-in
"$OH" task continue <full-task-uuid> --task '<next assignment>'
"$OH" task close <full-task-uuid>
"$OH" roster --format markdown                                             # personas, traits, models, workflows
"$OH" usage --format text                                                  # remaining quota for each account
```

- Give the complete UUID from the latest `run`, `start` or `continue` of that child. `oh` does not resolve prefixes.
- Run `oh task start` or `run` from the directory where the child must work: the child starts there, and its artifacts go there.
- `oh` adds the persona, identity and publication instructions to your assignment. Do not write them yourself. Use `--prompt-extra` for an exceptional constraint, and `--print-prompt` to preview without a launch.

## Roster and routing

Delegate only when the child saves more of your context than its assignment and result cost. Answer inline when you know the answer or one search finds it.

### Choose a persona

| Persona | Use for |
|---|---|
| `scout` | Facts in this codebase: locations, behaviour, conventions |
| `researcher` | Facts from outside the codebase |
| `planner` | An interactive planning session that writes a change-record |
| `worker` | Implementation of a scoped task |
| `reviewer` | Correctness review of a change, or design review of a plan |
| `simplifier` | Over-engineering review. For both reviews, start one `reviewer` and one `simplifier` on the same range |
| `visual-tester` | Visual checks of a web UI |
| `base-analyst` | Another read-only assessment |
| `advisor` | A consult for a stuck worker |

- A project or home definition can replace a packaged persona. Read the resolved `<name>.md` before its first use: project `.agents/subagents/`, then `~/.agents/subagents/`, then `<skill-dir>/subagents/`.
- If the user names an unknown persona, show the roster and ask.
- Do not give a `worker` a change whose files you cannot name. Run a `scout` first, and pass the locations that it cites. For a broad search, start two scouts with different angles.
- A persona can spawn only what its `spawns:` list allows. `--spawns NAMES` replaces the list for one spawn, and `--spawns none` allows nothing. A child of a child never spawns.
- Add a trait for the type of assignment: `--trait investigate` for debugging (read [references/debugging.md](references/debugging.md) first), `--trait migration`, `--trait refactor`, or `--trait compact` when you need only locations or counts. `#name` in a user's request means `--trait name`.

### Choose a model

`--model` is the only model control for one assignment. Without it, the persona's default applies. It affects that spawn only.

| `--model` value | Effect |
|---|---|
| A tier: `heavy`, `middle`, `light`, `feather` | `oh` chooses the model and account, by rank and remaining quota |
| An alias or canonical ID: `opus`, `anthropic/claude-opus-5-6` | Keeps that model; `oh` chooses the account |
| A named-account ID: `anthropic-1/claude-opus-5-6` | Uses exactly that account, without routing or a quota check. Pi children only |

- Use a tier unless the user names a model. Prefer `light` for well-specified implementation, and `middle` or above for established difficulty. Do not use `feather` for implementation to save cost: Haiku 4.5 did worse in the benchmark, and Haiku 5.5 is not measured.
- `--effort LEVEL` sets the reasoning level. Without it, the persona's level applies, then yours.
- The harness is not a choice for each assignment. It comes from the persona's `kind:`, or else from your own harness. A harness runs only the providers that it supports, and only Pi routes between accounts.
- When no candidate is eligible, `oh` refuses the launch and creates nothing. It never changes to a lower tier. Read the candidates in the error, then choose another model or tell the user.
- Do not predict the resolution. Preview it with `--print-prompt`, or read `model-route` and `model-args` in the `start` result. After `run`, use `oh task status <full-task-uuid>`.

Before you write or debug a model override, read [scripts/docs/contract.md#Model resolution](scripts/docs/contract.md#model-resolution). Account selection is in [scripts/docs/contract.md#Routing](scripts/docs/contract.md#routing).

## Executor tier and advisor strategy

`worker` is the only persona that implements. Change its tier with `--model`, not with a different persona.

A worker consults `advisor` only when it is stuck: after repeated failed attempts, or on an ambiguous high-stakes decision that source cannot settle. There is no routine review before a worker publishes. To raise one consult, tell the worker with `--prompt-extra` to run `oh task run advisor --model heavy`.

## Invocation policy

- **Context:** the default is `--context fresh`, and "spawn" means fresh. "Fork" means `--context fork`. Before a fork or a measurement, read [references/context-modes.md#Launch modes](references/context-modes.md#launch-modes).
- **Waiting:** `run` blocks for one result. `start` returns when the prompt is submitted. `collect --wait` stops after 10 minutes unless you set `--timeout`; a `worker` can need 30 minutes and a `reviewer` 20. A wait timeout is not a failure, so do not respawn. If `child-status` is `working`, collect again. For another status, read [references/recovery.md](references/recovery.md).
- **Number of children:** keep at most two root children in flight unless the user sets another limit. Collect with `--any --wait`, and start the next child when one is captured. When several children depend on one untested design or benchmark premise, run one of them first. A child runs one blocking child of its own at a time.
- **Notifications:** a pushed message about a published result is advisory. Collect the result; do not treat the message as the result.
- **Isolation:** a second concurrent child that can write gets its own managed checkout, unless `--worktree` names one. Keep the edit sets of siblings disjoint. Never ask a child to switch branches. Before you use a worktree or integrate its result, read [references/worktrees.md](references/worktrees.md): `oh` never merges, rebases or pushes.
- **Placement:** each child gets its own tab. This is the user's standing request.
- **Continue or respawn:** continue only when the next assignment needs the child's context. Respawn for unrelated work, another persona or independent validation. Before you continue a child, read [references/context-modes.md#Continuation](references/context-modes.md#continuation).
- **Close:** capture does not close a child. After each capture, close or continue it. Use `collect --close` when you already know. Whoever spawns a child closes it.

Recipes for staged delegation, separate regression-test authors, decision reviews, baseline checkouts, measurements and isolated servers are in [references/workflow-recipes.md](references/workflow-recipes.md). Read the section before you start one.

## Assignment premises

- Name the base commit of a review or implementation, measured with `git log` and `git status` when you write the assignment.
- When you set the scope of an implementation, apply the engineering stance in [traits/simple/prompt.md](traits/simple/prompt.md) yourself. A `worker` already has it.
- State where questions go: to the user in the child's pane, or back to you. A `planner` always asks the user.
- Do not state an unmeasured baseline, failure cause or suspicion as fact. Verify it first, or label it `unverified:` and tell the child to establish it.
- An error message that names its own cause is also unverified. Reproduce the failure with and without the suspected flag before you blame an account, a provider or a plan limit.
- Measure a baseline on the tree before the change. Measure again after any edit or configuration change.

## Completion and pane safety

The only completion signal is a validated terminal item that `collect` returns. Pane text, terminal history, a visible summary and a `WAITING` item are never completion.

- `COMPLETE`: judge the result (*Trusting a result*).
- `BLOCKED`: the child needs a decision or a dependency, for example more scope. Decide, then continue or respawn. This is not a failure.
- `FAILED`: the child could not recover. Read the summary before you respawn.
- An invalid or missing result, a failed spawn, `poke` or `--abandon`: read [references/recovery.md](references/recovery.md) first.

Safety rules:

- Capture before you close or continue. Report useful `artifact-links` to the user before you discard the child.
- Never close panes of the user or of other agents, kill a parent, or stop or restart a runtime server.
- Never run `hc update`, and never bypass a blocked prompt with `hc send --force`.
- Never bulk-delete the shared ledger.
- Use explicit IDs, never the focused pane or a label.

## Trusting a result

Validation proves who published and in what form. It does not prove that the content is true. Check each claim by its consequence.

- **Class A, transient:** a claim that only guides your next step. Accept it unless other evidence conflicts.
- **Class B, persisted or load-bearing:** a claim that goes into a task, record, commit message or user report. Make up to three targeted checks first: run a command again, count again, or open the cited file. If you cannot check it, attribute it to the child or mark it uncertain. If a check fails, stop relying on the claim. A figure that you derive from a child's figure is a new claim: measure it.
- **Class C, destructive or closing:** a destructive action, feature closeout or closure of a top-level task. Validate it yourself, or with a validator **spawned fresh for that closeout**. The implementing worker and a continued child are never independent. A worker never closes the parent task or prunes the final record.

For Class C, prefer two fresh `reviewer` children with different lenses, for example conformance to requirements and correctness. Two copies of one assignment share blind spots. One approval does not cancel the other validator's finding: settle it against source, or ask the user. A lone approval means "not falsified", not "validated".

When a finding contradicts existing documentation, check the authoritative source before you change either. A child's inference from file names or layout is weaker evidence than a curated statement.

Verify each identifier at the point where you use it, whatever the class.

## Process retrospectives

A result can carry `PROCESS:` candidates. They are testimony for your own retro, not approved changes. A child never persists them; you verify, deduplicate, get approval and persist. Before you use them, or override the policy with `--retro` or `--no-retro`, read [references/workflow-recipes.md#Process retrospectives](references/workflow-recipes.md#process-retrospectives).

## Manual fallback

If `oh` is unavailable, stop delegation and read [references/recovery.md#Manual fallback](references/recovery.md#manual-fallback).

## Other references

| Before you | Read |
|---|---|
| Control panes, tabs or agents directly, or use `oh spawn` | [scripts/README.md#Raw passthrough](scripts/README.md#raw-passthrough), and the 'Safety and coordination rules' of the `herdr` skill (or of `herdr --skill`) |
| Clean up orphans, stale ledger entries or many children | [references/recovery.md#Housekeeping](references/recovery.md#housekeeping) |
| Write a trait, or debug persona composition | [references/traits.md](references/traits.md) |
| Add a workflow skill to the catalogue | [scripts/docs/contract.md#Workflow skill discovery](scripts/docs/contract.md#workflow-skill-discovery) |
| Install the plugins or mods, or fix "`oh` or `ot` not installed" | [references/install-surfaces.md](references/install-surfaces.md) |
| Need exact CLI, ledger or exit-code behaviour | [scripts/docs/contract.md](scripts/docs/contract.md). It is large: find the heading with `rg -n '^## '`, then read that range |
