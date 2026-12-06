# herdr-orch.cli-test triage

Plan task: Triage every herdr-orch.cli-test test, in [2026-12-06-test-suite-runtime.org](../2026-12-06-test-suite-runtime.org).

## Method

- Source: `skills/herdr-orch/scripts/test/herdr_orch/cli_test.clj` at branch `backlog-autonomous-2026-12-06`, 454 `deftest` vars. Times are the per-var wall times of one run of `OT_TEST_TIMING=1000 bb test-clojure herdr-orch.cli-test` on 2026-12-06 (namespace wall time 62.8 s, 20 cores). Parallel vars overlap, so the summed times measure CPU load, not wall time.
- `oh calls` counts the static `oh` subprocess call sites in the test body and in the spawning test helpers that it calls (`call!`, `call-in!`, `fake-start!`, `start-child!`, `spawn-worktree!` and others). A call site in a loop counts once.
- The rows were classified by a rule table over the test names, then corrected by hand where a name was misleading. The scripts are not tracked; the rule table and the overrides are reproduced by this file's rows. A conversion task that reads a test body and disagrees with its row changes the row in the same commit.
- The contract column restates the test name, which each test uses as its contract sentence.
- Plan change (option B in the record): the per-test conversion of the unit rows is cancelled. The `herdr-orch.cli-test` tests run `oh` in-process instead, and the test runner shards them across worker processes. This file remains the map of the kept wiring and process tests, which keep a real `oh` subprocess, and of candidate decision functions, which are extracted only where a test can then drop its fixture processes. The Status column is not maintained after this change.

## Classes

- keep :: The test stays a CLI subprocess test. Either it is the wiring test of a command (exit code, JSON envelope and one effect), or the contract needs real processes, locks, signals or the supervisor, or the test already runs in-process.
- unit :: The contract moves to an in-process test of the function that decides it, in a new namespace `herdr-orch.cli-unit-test` under the same deftest name. A function marked `new:` is extracted from the named `cli.clj` function without behaviour change. A unit test can still use a git or file-system fixture when the deciding function reads that state; it does not start `oh`.
- delete :: The contract is stated by another test, which the row names.

## Totals

| Class | Tests | Summed var time | oh call sites |
|---|---|---|---|
| keep | 89 | 126.8 s | 264 |
| unit | 365 | 595.6 s | 1636 |
| delete | 0 | 0.0 s | 0 |

No row is `delete` after the triage. Several unit rows restate a rule that another row also states (for example the four model-resolution preview rows, and `shipped-default-placement-is-tab-at-every-depth` against `tab-placement-contract` at the root). These become cases of one table-driven unit test; a conversion task deletes a test only after it reads both bodies and names the surviving test in its row.

## Kept wiring test per command

| Command | Wiring test |
|---|---|
| agent (raw group) | `raw-agent-start-accepts-any-nonblank-kind` |
| help | `help-is-human-readable-text` |
| launch preflight refusal leaves no ledger entry and no pane | `preflight-fails-before-ledger-or-mutation` |
| managed modules: start, publish, remove | `managed-modules-prepare-publish-retain-and-remove-recursively` |
| pane (raw group) | `raw-pane-split-targets-the-explicit-source-pane-and-focus` |
| pane current (host selection) | `backend-selection-uses-nearest-ancestor-and-refuses-hc-before-tui-action` |
| roster | `roster-is-a-herdr-free-json-listing` |
| route | `shared-route-works-outside-herdr-and-malformed-requests-have-no-effects` |
| spawn | `spawn-creates-a-tab-and-rejects-personas` |
| task close | `close-closes-a-settled-captured-child-and-records-closed-at` |
| task close --abandon | `close-abandon-retires-a-settled-unpublished-round-without-resuming-the-child` |
| task close --settled | `close-settled-sweeps-each-childs-newest-round-once` |
| task collect --any | `collect-any-captures-the-first-published-child` |
| task collect --close | `collect-close-captures-and-closes-in-one-call` |
| task compact | `compact-drops-the-raw-envelope-and-keeps-the-audit-trail` |
| task continue | `continue-round-policy-governs-the-prompt-and-the-publish-path` |
| task harvest | `harvest-is-read-only-and-usable-as-direct-retro-input` |
| task orphans | `orphans-prune-retires-a-foreign-stale-round-and-spares-live-and-captured-ones` |
| task poke | `poke-reprompts-an-unpublished-round-and-mutates-nothing-else` |
| task prune | `prune-succeeds-on-a-stale-uncaptured-entry-with-no-live-child` |
| task publish | `result-edge-and-publication-contract` |
| task run with stdin assignment | `stdin-assignment-input` |
| task run, task start, task collect, task status, task list | `start-collect-status-and-blocked-contract` |
| usage | `usage-command-reports-every-format-offline` |
| usage errors (exit 2) against runtime failures (exit 1) | `usage-errors-are-distinct-from-runtime-failures` |
| worktree list | `worktree-list-enumerates-recorded-checkouts-with-reconciliation` |
| worktree remove | `worktree-remove-removes-the-checkout-retains-the-branch-and-reports-ancestry-as-information` |
| worktree remove --branch | `worktree-remove-branch-deletes-ancestor-content-and-empty-branches` |

## Decision functions to extract

Each function takes the values that it needs (entry, ledger entries, caller identity, agent listing, clock) and returns a decision or a refusal. The I/O caller keeps its name and calls the extracted function. Ordered by the summed time of the rows that move to it.

| Function | From | Rows | Summed var time |
|---|---|---|---|
| `continuation-refusal` | `cli/reserve-continuation!` | 17 | 26.2 s |
| `launch-plan` | `cli/spawn-interactive!` | 20 | 22.8 s |
| `collect-any-step` | `cli/collect-any!` | 15 | 22.2 s |
| `stop-proof` | `cli/stopped-process-evidence!` | 5 | 19.9 s |
| `publish-refusal` | `cli/assert-publishable!` | 8 | 17.3 s |
| `closable-refusal` | `cli/assert-closable!` | 10 | 16.2 s |
| `worktree-removal-refusal` | `cli/worktree-remove!` | 9 | 14.6 s |
| `poke-refusal` | `cli/assert-pokeable!` | 5 | 12.4 s |
| `discharge-refusal` | `cli/assert-children-discharged!` | 9 | 11.6 s |
| `prune-refusal` | `cli/prune!` | 10 | 9.5 s |
| `orphan-plan` | `cli/orphans!` | 5 | 9.2 s |
| `compact-refusal` | `cli/assert-compactable!` | 3 | 8.7 s |
| `settled-sweep-plan` | `cli/close-settled!` | 5 | 8.0 s |
| `spawn-refusal` | `cli/enforce-spawns!` | 8 | 7.7 s |
| `worktree-listing` | `cli/worktree-list!` | 5 | 6.1 s |
| `publish-target` | `cli/publish-round!` | 5 | 5.8 s |
| `harvest-candidates` | `cli/harvest!` | 2 | 4.4 s |
| `settle-decision` | `cli/settle-then-close!` | 2 | 1.8 s |

## Rows

Status is `open` until a conversion task applies the row; it then becomes `done`.

### (top)

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `fixture-git-refuses-a-missing-or-in-repository-directory` | 0.1 s | 0 | keep | -- | in-process already: no oh process | Fixture git refuses a missing or in repository directory | open |
| `backend-selection-uses-nearest-ancestor-and-refuses-hc-before-tui-action` | 0.8 s | 4 | keep | -- | wiring test: pane current (host selection) | Backend selection uses nearest ancestor and refuses hc before tui action | open |
| `unresolved-hosts-refuse-before-offline-or-raw-dispatch` | 4.6 s | 1 | unit | backend/detect-host!, runtime/require-tui! | -- | Unresolved hosts refuse before offline or raw dispatch | open |
| `supported-hc-allows-offline-extension-entry-paths` | 0.8 s | 1 | unit | backend/detect-host!, runtime/require-tui! | -- | Supported hc allows offline extension entry paths | open |
| `no-host-launch-refuses-but-offline-roster-remains-valid` | 0.7 s | 4 | unit | backend/detect-host!, runtime/require-tui! | -- | No host launch refuses but offline roster remains valid | open |
| `deferred-runtime-delivers-delegation-without-tui-operations` | 1.6 s | 1 | unit | backend/detect-host!, runtime/require-tui! | -- | Deferred runtime delivers delegation without tui operations | open |
| `real-babashka-parent-walk-selects-nearest-host` | 0.9 s | 2 | keep | -- | real processes, locks or signals are the contract | Real babashka parent walk selects nearest host | open |
| `three-source-persona-discovery-contract` | 0.0 s | 0 | keep | -- | in-process already: no oh process | Three source persona discovery contract | open |
| `available-personas-follows-home-roster-symlink` | 0.0 s | 0 | keep | -- | in-process already: no oh process | Available personas follows home roster symlink | open |
| `roster-listing-reports-resolved-roster` | 0.0 s | 0 | keep | -- | in-process already: no oh process | Roster listing reports resolved roster | open |
| `roster-lists-pools-from-a-fixture-config` | 0.0 s | 0 | keep | -- | in-process already: no oh process | Roster lists pools from a fixture config | open |
| `readme-roster-listings-are-current` | 0.0 s | 0 | keep | -- | in-process already: no oh process | Readme roster listings are current | open |
| `preflight-and-vector-argv-contract` | 0.6 s | 2 | unit | new:launch-plan (from cli/spawn-interactive!: argv, env and ledger entry before I/O) | -- | Preflight and vector argv contract | open |

### one checkout target per spawn (task c45b3635)

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `absent-target-with-no-write-sibling-uses-the-shared-checkout-exactly` | 1.0 s | 4 | unit | cli/resolve-worktree-target!, cli/worktree-target-option | git fixture repository | Absent target with no write sibling uses the shared checkout exactly | open |
| `explicit-source-root-from-a-nested-cwd-remains-shared-and-never-mutates-git` | 1.1 s | 4 | unit | cli/resolve-worktree-target!, cli/source-cwd | git fixture repository | Explicit source root from a nested cwd remains shared and never mutates git | open |
| `concurrent-explicit-and-implicit-target-reservations-are-process-atomic` | 1.4 s | 8 | keep | -- | real processes, locks or signals are the contract | Concurrent explicit and implicit target reservations are process atomic | open |
| `absent-target-with-a-live-write-sibling-creates-one-managed-checkout` | 1.2 s | 4 | unit | cli/resolve-worktree-target!, cli/worktree-target-option | git fixture repository | Absent target with a live write sibling creates one managed checkout | open |
| `read-only-persona-does-not-trigger-implicit-creation` | 1.1 s | 4 | unit | cli/resolve-worktree-target! | git fixture repository | Read only persona does not trigger implicit creation | open |
| `concurrent-write-enabled-planner-follows-the-implicit-managed-policy` | 1.0 s | 4 | unit | cli/resolve-worktree-target!, cli/worktree-in-flight? | concurrent means a live sibling, not a race | Concurrent write enabled planner follows the implicit managed policy | open |
| `worktree-new-creates-one-managed-target-and-composes-with-placement` | 0.7 s | 2 | unit | cli/resolve-worktree-target!, cli/placement-policy | git fixture repository | Worktree new creates one managed target and composes with placement | open |
| `live-existing-target-refuses-before-allocation-or-checkout-mutation` | 1.2 s | 4 | unit | cli/resolve-worktree-target!, cli/worktree-target-option | git fixture repository | Live existing target refuses before allocation or checkout mutation | open |
| `sealed-prior-round-allows-existing-target-reuse` | 1.9 s | 8 | unit | cli/resolve-worktree-target!, cli/worktree-target-option | git fixture repository | Sealed prior round allows existing target reuse | open |
| `repeated-or-malformed-target-refuses-before-allocation-or-checkout-mutation` | 1.2 s | 1 | unit | cli/resolve-worktree-target!, cli/worktree-target-option | git fixture repository | Repeated or malformed target refuses before allocation or checkout mutation | open |
| `existing-target-must-be-the-root-of-an-attached-checkout-in-the-same-repository` | 1.4 s | 6 | unit | cli/resolve-worktree-target!, cli/worktree-target-option | git fixture repository | Existing target must be the root of an attached checkout in the same repository | open |
| `worktree-identity-is-persisted-before-managed-checkout-creation` | 0.4 s | 2 | unit | cli/resolve-worktree-target!, cli/worktree-target-option | git fixture repository | Worktree identity is persisted before managed checkout creation | open |
| `worktree-preview-is-mutation-free` | 0.5 s | 2 | unit | cli/resolve-worktree-target!, cli/worktree-target-option | git fixture repository | Worktree preview is mutation free | open |
| `worktree-source-and-assignment-roots-remain-distinct` | 0.8 s | 2 | unit | cli/resolve-worktree-target!, cli/worktree-target-option | git fixture repository | Worktree source and assignment roots remain distinct | open |
| `assignment-root-routing-env-is-identical-for-shared-and-managed-targets` | 1.0 s | 4 | unit | new:launch-plan (child environment) | -- | Assignment root routing env is identical for shared and managed targets | open |
| `assignment-root-routing-env-is-uniform-without-parent-override` | 1.9 s | 4 | unit | new:launch-plan (child environment) | -- | Assignment root routing env is uniform without parent override | open |
| `worktree-child-cwd-still-resolves-the-inherited-assignment-root` | 1.2 s | 4 | unit | cli/resolve-worktree-target!, cli/worktree-target-option | git fixture repository | Worktree child cwd still resolves the inherited assignment root | open |

### lifecycle carry-forward and the reconciliation object (task 47005e8f)

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `continue-carries-worktree-identity-forward-and-drops-an-unlisted-field` | 1.0 s | 4 | unit | new:continuation-refusal (from cli/reserve-continuation!), cli/continuation-prompt | injected agent status | Continue carries worktree identity forward and drops an unlisted field | open |
| `below-root-disallowed-spawn-is-side-effect-free` | 0.3 s | 2 | unit | new:spawn-refusal (from cli/enforce-spawns!), cli/spawns-policy | -- | Below root disallowed spawn is side effect free | open |
| `below-root-worker-scout-is-a-leaf` | 0.5 s | 2 | unit | new:spawn-refusal (from cli/enforce-spawns!), cli/spawns-policy | -- | Below root worker scout is a leaf | open |
| `spawn-kind-is-not-a-flag-and-is-recorded` | 2.4 s | 8 | unit | cli/kind-policy, new:launch-plan | -- | Spawn kind is not a flag and is recorded | open |
| `root-worker-spawn-records-and-injects-frontmatter-policy` | 0.6 s | 2 | unit | cli/spawns-policy, new:launch-plan | -- | Root worker spawn records and injects frontmatter policy | open |
| `worker-spawn-policy-narrows-to-a-leaf` | 1.1 s | 4 | unit | new:spawn-refusal (from cli/enforce-spawns!), cli/spawns-policy | -- | Worker spawn policy narrows to a leaf | open |
| `advisor-strategy-spawn-contract` | 1.7 s | 6 | unit | new:spawn-refusal (from cli/enforce-spawns!), cli/spawns-policy | -- | Advisor strategy spawn contract | open |
| `root-spawns-none-forces-a-leaf` | 0.6 s | 2 | unit | new:spawn-refusal (from cli/enforce-spawns!), cli/spawns-policy | -- | Root spawns none forces a leaf | open |
| `below-root-spawn-validates-target-frontmatter` | 0.3 s | 2 | unit | new:spawn-refusal (from cli/enforce-spawns!), cli/spawns-policy | -- | Below root spawn validates target frontmatter | open |
| `relocated-assignment-root-persona-shadows-packaged-default` | 0.5 s | 2 | unit | cli/persona-directories, cli/available-personas | -- | Relocated assignment root persona shadows packaged default | open |
| `spawns-env-is-identical-for-default-and-explicit-tab` | 1.1 s | 4 | unit | cli/spawns-policy, new:launch-plan | -- | Spawns env is identical for default and explicit tab | open |
| `tab-placement-contract` | 0.7 s | 2 | unit | cli/placement-policy, new:launch-plan | -- | Tab placement contract | open |
| `shipped-default-placement-is-tab-at-every-depth` | 1.2 s | 4 | unit | cli/placement-policy, new:launch-plan | -- | Shipped default placement is tab at every depth | open |
| `tab-placement-start-collect` | 1.1 s | 6 | unit | cli/placement-policy, new:launch-plan | -- | Tab placement start collect | open |
| `tab-placement-partial-start-failure-is-tracked-and-cleaned` | 0.6 s | 2 | unit | cli/safe-cleanup! | injected transport that fails agent start | Tab placement partial start failure is tracked and cleaned | open |
| `persona-system-prompt-dialect` | 1.1 s | 4 | unit | new:launch-plan (from cli/spawn-interactive!: argv, env and ledger entry before I/O) | -- | Persona system prompt dialect | open |
| `fake-herdr-agent-start-native-argument-contract` | 0.2 s | 5 | keep | -- | contract of the fake-herdr fixture itself | Fake herdr agent start native argument contract | open |
| `preflight-fails-before-ledger-or-mutation` | 1.9 s | 2 | keep | -- | wiring test: launch preflight refusal leaves no ledger entry and no pane | Preflight fails before ledger or mutation | open |
| `preflight-accepts-versions-at-or-above-the-floor` | 2.2 s | 2 | unit | new:launch-plan (from cli/spawn-interactive!: argv, env and ledger entry before I/O) | -- | Preflight accepts versions at or above the floor | open |
| `preview-is-side-effect-free` | 0.7 s | 4 | unit | new:launch-plan (from cli/spawn-interactive!: argv, env and ledger entry before I/O) | -- | Preview is side effect free | open |
| `placement-flags-and-preview-contract` | 1.3 s | 3 | unit | cli/placement-policy, new:launch-plan | -- | Placement flags and preview contract | open |
| `a-defaults-config-key-is-refused-before-mutation` | 1.1 s | 2 | unit | cli/model-resolution, core/validate-config-shape! | -- | A defaults config key is refused before mutation | open |
| `configured-harness-extra-args-reach-agent-start` | 2.2 s | 4 | unit | cli/model-resolution, core/validate-config-shape! | -- | Configured harness extra args reach agent start | open |
| `start-collect-status-and-blocked-contract` | 1.9 s | 10 | keep | -- | wiring test: task run, task start, task collect, task status, task list | Start collect status and blocked contract | open |
| `result-edge-and-publication-contract` | 2.3 s | 10 | keep | -- | wiring test: task publish | Result edge and publication contract | open |
| `usage-errors-are-distinct-from-runtime-failures` | 2.8 s | 5 | keep | -- | wiring test: usage errors (exit 2) against runtime failures (exit 1) | Usage errors are distinct from runtime failures | open |
| `unknown-task-options-are-rejected-before-value-parsing` | 1.1 s | 1 | unit | cli/option-map, cli/require-positionals | argument parsing; one table test | Unknown task options are rejected before value parsing | open |
| `failure-publication-instruction-is-invariant` | 1.4 s | 2 | unit | cli/prompt-text, cli/waiting-instruction, cli/publication-guidance, cli/history-compaction-guidance, cli/child-path | -- | Failure publication instruction is invariant | open |
| `retro-gating-is-resolved-and-recorded` | 4.2 s | 13 | unit | cli/retro-policy, cli/retro-instruction | -- | Retro gating is resolved and recorded | open |
| `process-candidates-publish-and-persist` | 2.9 s | 12 | unit | new:publish-refusal (from cli/assert-publishable!), cli/stream-state, core/validate-envelope | -- | Process candidates publish and persist | open |
| `child-session-is-recorded-by-every-hook` | 4.8 s | 18 | unit | cli/record-session! | injected agent listing | Child session is recorded by every hook | open |
| `record-session-corrects-a-resume-mismatch-without-discarding-it` | 0.9 s | 4 | unit | cli/record-session! | injected agent listing | Record session corrects a resume mismatch without discarding it | open |
| `bare-collect-refreshes-a-stale-child-session-after-a-crash-and-resume` | 0.9 s | 4 | unit | cli/record-session! | injected agent listing | Bare collect refreshes a stale child session after a crash and resume | open |
| `status-refreshes-a-stale-child-session-after-a-crash-and-resume` | 0.9 s | 4 | unit | cli/record-session! | injected agent listing | Status refreshes a stale child session after a crash and resume | open |
| `record-session-no-op-observation-writes-nothing-to-the-ledger` | 0.9 s | 4 | unit | cli/record-session! | injected agent listing | Record session no op observation writes nothing to the ledger | open |
| `agent-start-mapped-error-fails-on-first-attempt` | 0.5 s | 2 | unit | new:launch-plan (from cli/spawn-interactive!: argv, env and ledger entry before I/O) | -- | Agent start mapped error fails on first attempt | open |
| `bounded-poll-eventual-publication` | 0.8 s | 2 | unit | cli/timeout-policy, cli/wait-and-capture! (injected clock) | -- | Bounded poll eventual publication | open |
| `bounded-poll-timeout-without-result` | 1.1 s | 2 | unit | cli/timeout-policy, cli/wait-and-capture! (injected clock) | -- | Bounded poll timeout without result | open |
| `bounded-poll-covers-collect-wait` | 1.3 s | 4 | unit | cli/timeout-policy, cli/wait-and-capture! (injected clock) | -- | Bounded poll covers collect wait | open |
| `stdin-assignment-input` | 1.4 s | 2 | keep | -- | wiring test: task run with stdin assignment | Stdin assignment input | open |
| `default-collect-budget` | 0.8 s | 2 | unit | cli/timeout-policy, cli/wait-and-capture! (injected clock) | -- | Default collect budget | open |
| `capture-reports-ownership-and-closes-nothing-for-any-caller` | 1.5 s | 8 | unit | cli/finish-capture!, cli/stream-state, cli/record-item-capture | injected stream state | Capture reports ownership and closes nothing for any caller | open |
| `unresolvable-artifact-rejected-before-publication` | 2.3 s | 2 | unit | new:publish-refusal (from cli/assert-publishable!), cli/stream-state, core/validate-envelope | -- | Unresolvable artifact rejected before publication | open |
| `missing-artifact-is-non-final-and-consumed` | 1.0 s | 4 | unit | new:publish-refusal (from cli/assert-publishable!), cli/stream-state, core/validate-envelope | -- | Missing artifact is non final and consumed | open |

### non-blocking WAITING publication guidance

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `waiting-publication-instruction-is-non-blocking-and-names-its-round` | 1.2 s | 4 | unit | cli/prompt-text, cli/waiting-instruction, cli/publication-guidance, cli/history-compaction-guidance, cli/child-path | -- | Waiting publication instruction is non blocking and names its round | open |
| `an-unknown-task-command-is-refused` | 0.4 s | 2 | unit | cli/option-map, cli/require-positionals | argument parsing; one table test | An unknown task command is refused | open |

### prune

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `prune-succeeds-on-a-stale-uncaptured-entry-with-no-live-child` | 0.9 s | 3 | keep | -- | wiring test: task prune | Prune succeeds on a stale uncaptured entry with no live child | open |
| `prune-makes-the-entry-ineligible-for-collect-any` | 1.3 s | 5 | unit | new:prune-refusal (from cli/prune!), cli/prune-reason | eligibility from entry, stream items, listing and caller | Prune makes the entry ineligible for collect any | open |
| `prune-refuses-when-the-named-child-is-still-live` | 0.9 s | 3 | unit | new:prune-refusal (from cli/prune!), cli/prune-reason | eligibility from entry, stream items, listing and caller | Prune refuses when the named child is still live | open |
| `prune-refuses-an-already-captured-entry` | 1.0 s | 4 | unit | new:prune-refusal (from cli/prune!), cli/prune-reason | eligibility from entry, stream items, listing and caller | Prune refuses an already captured entry | open |
| `prune-refuses-an-already-terminal-entry` | 0.9 s | 4 | unit | new:prune-refusal (from cli/prune!), cli/prune-reason | eligibility from entry, stream items, listing and caller | Prune refuses an already terminal entry | open |
| `prune-refuses-when-any-stream-item-exists-on-disk` | 0.7 s | 3 | unit | new:prune-refusal (from cli/prune!), cli/prune-reason | eligibility from entry, stream items, listing and caller | Prune refuses when any stream item exists on disk | open |
| `prune-refuses-a-foreign-parent-session` | 0.9 s | 3 | unit | new:prune-refusal (from cli/prune!), cli/prune-reason | eligibility from entry, stream items, listing and caller | Prune refuses a foreign parent session | open |
| `prune-refuses-an-unresolvable-caller-identity` | 0.8 s | 3 | unit | new:prune-refusal (from cli/prune!), cli/prune-reason | eligibility from entry, stream items, listing and caller | Prune refuses an unresolvable caller identity | open |
| `prune-refuses-when-agent-list-is-unusable` | 0.8 s | 3 | unit | new:prune-refusal (from cli/prune!), cli/prune-reason | eligibility from entry, stream items, listing and caller | Prune refuses when agent list is unusable | open |
| `prune-requires-a-task-positional` | 0.3 s | 2 | unit | cli/option-map, cli/require-positionals | argument parsing; one table test | Prune requires a task positional | open |
| `prune-does-not-resolve-a-task-id-prefix` | 0.9 s | 3 | unit | cli/own-task, herdr-orch.ledger lookup | exact task id match | Prune does not resolve a task id prefix | open |
| `collect-and-status-do-not-resolve-a-task-id-prefix` | 1.1 s | 3 | unit | cli/own-task, herdr-orch.ledger lookup | exact task id match | Collect and status do not resolve a task id prefix | open |
| `prune-refuses-a-result-published-during-the-liveness-scan` | 1.3 s | 5 | unit | new:prune-refusal (from cli/prune!), cli/prune-reason | eligibility from entry, stream items, listing and caller | Prune refuses a result published during the liveness scan | open |
| `prune-refuses-when-recorded-and-caller-identity-are-both-unresolvable` | 0.9 s | 3 | unit | new:prune-refusal (from cli/prune!), cli/prune-reason | eligibility from entry, stream items, listing and caller | Prune refuses when recorded and caller identity are both unresolvable | open |
| `collect-any-captures-the-first-published-child` | 1.6 s | 4 | keep | -- | wiring test: task collect --any | Collect any captures the first published child | open |
| `collect-any-result-is-the-single-task-shape-plus-remaining` | 1.8 s | 6 | unit | new:collect-any-step (from cli/collect-any!: any-candidates, wait-candidates, capture-first, remaining-candidates) | injected snapshot, listing and clock | Collect any result is the single task shape plus remaining | open |
| `collect-any-candidacy-excludes-failed-captured-and-foreign-entries` | 2.1 s | 9 | unit | new:collect-any-step (from cli/collect-any!: any-candidates, wait-candidates, capture-first, remaining-candidates) | injected snapshot, listing and clock | Collect any candidacy excludes failed captured and foreign entries | open |
| `collect-any-never-discards-a-result-published-inside-the-liveness-window` | 2.6 s | 7 | unit | new:collect-any-step (from cli/collect-any!: any-candidates, wait-candidates, capture-first, remaining-candidates) | injected snapshot, listing and clock | Collect any never discards a result published inside the liveness window | open |
| `collect-any-treats-a-nameless-listing-entry-as-vanished` | 0.9 s | 3 | unit | new:collect-any-step (from cli/collect-any!: any-candidates, wait-candidates, capture-first, remaining-candidates) | injected snapshot, listing and clock | Collect any treats a nameless listing entry as vanished | open |
| `collect-any-degrades-to-polling-when-the-listing-payload-is-unusable` | 1.1 s | 3 | unit | new:collect-any-step (from cli/collect-any!: any-candidates, wait-candidates, capture-first, remaining-candidates) | injected snapshot, listing and clock | Collect any degrades to polling when the listing payload is unusable | open |
| `collect-any-reports-an-unresolvable-caller-distinctly` | 0.7 s | 3 | unit | new:collect-any-step (from cli/collect-any!: any-candidates, wait-candidates, capture-first, remaining-candidates) | injected snapshot, listing and clock | Collect any reports an unresolvable caller distinctly | open |
| `collect-any-with-no-entries-reports-no-candidates` | 0.4 s | 2 | unit | new:collect-any-step (from cli/collect-any!: any-candidates, wait-candidates, capture-first, remaining-candidates) | injected snapshot, listing and clock | Collect any with no entries reports no candidates | open |
| `collect-any-without-wait-polls-once` | 1.0 s | 3 | unit | new:collect-any-step (from cli/collect-any!: any-candidates, wait-candidates, capture-first, remaining-candidates) | injected snapshot, listing and clock | Collect any without wait polls once | open |
| `collect-any-rejects-a-task-positional` | 0.3 s | 2 | unit | cli/option-map, cli/require-positionals | argument parsing; one table test | Collect any rejects a task positional | open |
| `collect-any-timeout-honours-the-poll-interval` | 3.1 s | 7 | unit | new:collect-any-step (from cli/collect-any!: any-candidates, wait-candidates, capture-first, remaining-candidates) | injected snapshot, listing and clock | Collect any timeout honours the poll interval | open |
| `collect-any-all-blocked-candidates-short-circuit` | 1.5 s | 4 | unit | new:collect-any-step (from cli/collect-any!: any-candidates, wait-candidates, capture-first, remaining-candidates) | injected snapshot, listing and clock | Collect any all blocked candidates short circuit | open |
| `collect-any-one-unblocked-sibling-defeats-the-blocked-short-circuit` | 1.8 s | 4 | unit | new:collect-any-step (from cli/collect-any!: any-candidates, wait-candidates, capture-first, remaining-candidates) | injected snapshot, listing and clock | Collect any one unblocked sibling defeats the blocked short circuit | open |
| `collect-any-all-vanished-children-report-no-live-children` | 1.5 s | 4 | unit | new:collect-any-step (from cli/collect-any!: any-candidates, wait-candidates, capture-first, remaining-candidates) | injected snapshot, listing and clock | Collect any all vanished children report no live children | open |

### the reconciliation object (task 47005e8f)

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `reconciliation-object-is-identical-across-collect-collect-any-and-status` | 2.4 s | 12 | unit | cli/reconciliation, cli/checkout-reconciliation, cli/scope-report | git fixture repository, no oh process | Reconciliation object is identical across collect collect any and status | open |
| `reconciliation-reports-a-missing-checkout-without-erroring-the-verb` | 1.1 s | 6 | unit | cli/reconciliation, cli/checkout-reconciliation, cli/scope-report | git fixture repository, no oh process | Reconciliation reports a missing checkout without erroring the verb | open |
| `reconciliation-reports-gutted-corrupt-and-wrong-root-checkouts-as-invalid` | 4.2 s | 15 | unit | cli/reconciliation, cli/checkout-reconciliation, cli/scope-report | git fixture repository, no oh process | Reconciliation reports gutted corrupt and wrong root checkouts as invalid | open |
| `reconciliation-reports-against-the-recorded-base-not-live-parent-head` | 1.4 s | 6 | unit | cli/reconciliation, cli/checkout-reconciliation, cli/scope-report | git fixture repository, no oh process | Reconciliation reports against the recorded base not live parent head | open |
| `reconciliation-keeps-committed-and-dirty-paths-distinct` | 0.9 s | 4 | unit | cli/reconciliation, cli/checkout-reconciliation, cli/scope-report | git fixture repository, no oh process | Reconciliation keeps committed and dirty paths distinct | open |
| `scope-reports-undeclared-committed-and-dirty-paths` | 0.7 s | 4 | unit | cli/reconciliation, cli/checkout-reconciliation, cli/scope-report | git fixture repository, no oh process | Scope reports undeclared committed and dirty paths | open |
| `scope-refusals-have-no-mutations` | 1.7 s | 2 | unit | cli/assert-scoped-target! | -- | Scope refusals have no mutations | open |

### explicit teardown: oh worktree list|remove (task 4962846f)

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `worktree-list-enumerates-recorded-checkouts-with-reconciliation` | 2.0 s | 5 | keep | -- | wiring test: worktree list | Worktree list enumerates recorded checkouts with reconciliation | open |
| `worktree-list-all-is-read-only-and-lists-newest-rounds-across-parents` | 2.0 s | 8 | unit | new:worktree-listing (from cli/worktree-list!), cli/unledgered-worktrees | git fixture repository | Worktree list all is read only and lists newest rounds across parents | open |
| `worktree-list-all-reports-unledgered-managed-registrations-and-vanished-checkouts` | 1.5 s | 4 | unit | new:worktree-listing (from cli/worktree-list!), cli/unledgered-worktrees | git fixture repository | Worktree list all reports unledgered managed registrations and vanished checkouts | open |
| `worktree-list-all-displays-reconciled-path-counts-and-excludes-shared-rounds` | 1.0 s | 3 | unit | new:worktree-listing (from cli/worktree-list!), cli/unledgered-worktrees | git fixture repository | Worktree list all displays reconciled path counts and excludes shared rounds | open |
| `worktree-list-all-without-ledger-creates-nothing` | 0.4 s | 2 | unit | new:worktree-listing (from cli/worktree-list!), cli/unledgered-worktrees | git fixture repository | Worktree list all without ledger creates nothing | open |
| `managed-worktree-lock-refuses-forced-git-removal` | 0.6 s | 2 | unit | cli/cleanup-failed-checkout!, cli/failed-checkout-retention | git fixture repository | Managed worktree lock refuses forced git removal | open |
| `failed-worktree-removal-restores-the-lock` | 0.5 s | 1 | unit | cli/cleanup-failed-checkout!, cli/failed-checkout-retention | git fixture repository | Failed worktree removal restores the lock | open |
| `worktree-remove-resolves-symlinked-managed-root` | 2.0 s | 3 | unit | cli/remove-checkout!, cli/resolve-worktree-path | git fixture repository | Worktree remove resolves symlinked managed root | open |
| `worktree-remove-refuses-foreign-lock` | 1.9 s | 4 | unit | new:worktree-removal-refusal (from cli/worktree-remove!: assert-worktree-owned!, assert-managed-worktree-path!, worktree-referenced-by-live-round?, submodule-blockers) | git fixture repository | Worktree remove refuses foreign lock | open |
| `failed-launch-cleanup-respects-lock-ownership` | 1.8 s | 1 | unit | cli/cleanup-failed-checkout!, cli/failed-checkout-retention | git fixture repository | Failed launch cleanup respects lock ownership | open |
| `failed-launch-cleanup-keeps-the-lock-of-a-missing-checkout-a-live-round-references` | 0.5 s | 1 | unit | cli/cleanup-failed-checkout!, cli/failed-checkout-retention | git fixture repository | Failed launch cleanup keeps the lock of a missing checkout a live round references | open |
| `worktree-remove-handles-unlocked-and-missing-checkouts` | 2.5 s | 5 | unit | cli/remove-checkout!, cli/resolve-worktree-path | git fixture repository | Worktree remove handles unlocked and missing checkouts | open |
| `worktree-remove-removes-the-checkout-retains-the-branch-and-reports-ancestry-as-information` | 1.0 s | 3 | keep | -- | wiring test: worktree remove | Worktree remove removes the checkout retains the branch and reports ancestry as information | open |
| `worktree-remove-reports-false-ancestry-when-the-child-branch-diverged` | 1.1 s | 3 | unit | cli/remove-checkout!, cli/resolve-worktree-path | git fixture repository | Worktree remove reports false ancestry when the child branch diverged | open |

### branch integration report (task 9ce9a258)

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `integration-reports-empty-then-absent-then-ancestor-after-a-fast-forward` | 1.5 s | 4 | unit | cli/branch-integration | git fixture repository | Integration reports empty then absent then ancestor after a fast forward | open |
| `integration-reports-content-after-a-squash-and-absent-after-a-later-edit` | 1.4 s | 3 | unit | cli/branch-integration | git fixture repository | Integration reports content after a squash and absent after a later edit | open |
| `integration-reports-branch-missing-in-both-listings` | 1.6 s | 7 | unit | cli/branch-integration | git fixture repository | Integration reports branch missing in both listings | open |
| `integration-reports-unknown-with-a-diagnostic-when-git-fails` | 0.7 s | 3 | unit | cli/branch-integration | git fixture repository | Integration reports unknown with a diagnostic when git fails | open |

### branch retirement: worktree remove --branch (task 4a2b1b54)

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `worktree-remove-branch-deletes-ancestor-content-and-empty-branches` | 2.8 s | 6 | keep | -- | wiring test: worktree remove --branch | Worktree remove branch deletes ancestor content and empty branches | open |
| `worktree-remove-branch-refuses-unintegrated-work-before-removal` | 1.4 s | 4 | unit | cli/assert-branch-retirable!, cli/delete-branch! | git fixture repository | Worktree remove branch refuses unintegrated work before removal | open |
| `worktree-remove-branch-refuses-branch-missing-and-unknown-before-removal` | 1.8 s | 2 | unit | cli/assert-branch-retirable!, cli/delete-branch! | git fixture repository | Worktree remove branch refuses branch missing and unknown before removal | open |
| `worktree-remove-branch-retires-the-branch-of-an-already-removed-checkout` | 1.5 s | 4 | unit | cli/assert-branch-retirable!, cli/delete-branch! | git fixture repository | Worktree remove branch retires the branch of an already removed checkout | open |
| `worktree-remove-branch-refuses-a-branch-checked-out-elsewhere` | 1.2 s | 4 | unit | cli/assert-branch-retirable!, cli/delete-branch! | git fixture repository | Worktree remove branch refuses a branch checked out elsewhere | open |
| `worktree-remove-branch-from-a-subdirectory-ignores-diff-relative` | 1.2 s | 5 | unit | cli/assert-branch-retirable!, cli/delete-branch! | git fixture repository | Worktree remove branch from a subdirectory ignores diff relative | open |
| `worktree-remove-branch-refuses-a-caller-inside-the-recorded-checkout` | 1.2 s | 3 | unit | cli/assert-branch-retirable!, cli/delete-branch! | git fixture repository | Worktree remove branch refuses a caller inside the recorded checkout | open |
| `branch-deletion-refuses-a-branch-that-moved-after-evaluation` | 0.2 s | 0 | unit | cli/assert-branch-retirable!, cli/delete-branch! | git fixture repository | Branch deletion refuses a branch that moved after evaluation | open |
| `worktree-remove-resolves-the-lineages-single-checkout-from-either-rounds-task-id` | 1.3 s | 5 | unit | cli/remove-checkout!, cli/resolve-worktree-path | git fixture repository | Worktree remove resolves the lineages single checkout from either rounds task id | open |
| `worktree-remove-refuses-a-dirty-checkout-and-names-the-dirty-paths` | 0.8 s | 3 | unit | new:worktree-removal-refusal (from cli/worktree-remove!: assert-worktree-owned!, assert-managed-worktree-path!, worktree-referenced-by-live-round?, submodule-blockers) | git fixture repository | Worktree remove refuses a dirty checkout and names the dirty paths | open |
| `worktree-remove-refuses-a-checkout-with-submodules-until-the-module-store-is-gone` | 5.0 s | 11 | unit | new:worktree-removal-refusal (from cli/worktree-remove!: assert-worktree-owned!, assert-managed-worktree-path!, worktree-referenced-by-live-round?, submodule-blockers) | git fixture repository | Worktree remove refuses a checkout with submodules until the module store is gone | open |
| `worktree-remove-reports-ignored-files-without-refusing-removal` | 1.4 s | 5 | unit | cli/remove-checkout!, cli/resolve-worktree-path | git fixture repository | Worktree remove reports ignored files without refusing removal | open |
| `worktree-remove-refuses-a-recorded-path-outside-the-managed-root` | 1.0 s | 3 | unit | new:worktree-removal-refusal (from cli/worktree-remove!: assert-worktree-owned!, assert-managed-worktree-path!, worktree-referenced-by-live-round?, submodule-blockers) | git fixture repository | Worktree remove refuses a recorded path outside the managed root | open |
| `worktree-remove-resolves-symlinks-before-containment-comparison` | 1.1 s | 3 | unit | cli/remove-checkout!, cli/resolve-worktree-path | git fixture repository | Worktree remove resolves symlinks before containment comparison | open |
| `worktree-remove-refuses-while-a-live-round-still-references-the-checkout` | 0.8 s | 3 | unit | new:worktree-removal-refusal (from cli/worktree-remove!: assert-worktree-owned!, assert-managed-worktree-path!, worktree-referenced-by-live-round?, submodule-blockers) | git fixture repository | Worktree remove refuses while a live round still references the checkout | open |
| `worktree-remove-refuses-when-recorded-and-caller-identity-are-both-unresolvable` | 0.9 s | 3 | unit | new:worktree-removal-refusal (from cli/worktree-remove!: assert-worktree-owned!, assert-managed-worktree-path!, worktree-referenced-by-live-round?, submodule-blockers) | git fixture repository | Worktree remove refuses when recorded and caller identity are both unresolvable | open |

### failed-launch checkout cleanup

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `failed-launch-removes-the-pristine-checkout-it-created` | 1.1 s | 4 | unit | cli/cleanup-failed-checkout!, cli/failed-checkout-retention | git fixture repository | Failed launch removes the pristine checkout it created | open |
| `failed-launch-retains-a-checkout-that-holds-content` | 1.4 s | 2 | unit | cli/cleanup-failed-checkout!, cli/failed-checkout-retention | git fixture repository | Failed launch retains a checkout that holds content | open |
| `worktree-remove-recovers-a-checkout-retained-by-a-failed-launch` | 1.0 s | 4 | unit | cli/remove-checkout!, cli/resolve-worktree-path | git fixture repository | Worktree remove recovers a checkout retained by a failed launch | open |
| `failed-launch-never-removes-an-existing-target` | 0.7 s | 2 | unit | cli/cleanup-failed-checkout!, cli/failed-checkout-retention | git fixture repository | Failed launch never removes an existing target | open |
| `failed-launch-cleanup-skips-the-measurement-launch-phase` | 0.0 s | 0 | keep | -- | in-process already: no oh process | Failed launch cleanup skips the measurement launch phase | open |
| `close-never-touches-a-worktree-checkout` | 1.4 s | 5 | unit | cli/close-mutation!, cli/prune! | effect set excludes the checkout | Close never touches a worktree checkout | open |
| `prune-never-touches-a-worktree-checkout` | 0.9 s | 3 | unit | cli/prune! | effect set excludes the checkout | Prune never touches a worktree checkout | open |
| `worktree-remove-requires-a-task-positional` | 0.4 s | 2 | unit | cli/option-map, cli/require-positionals | argument parsing; one table test | Worktree remove requires a task positional | open |
| `worktree-remove-refuses-a-task-with-no-recorded-worktree` | 0.9 s | 3 | unit | new:worktree-removal-refusal (from cli/worktree-remove!: assert-worktree-owned!, assert-managed-worktree-path!, worktree-referenced-by-live-round?, submodule-blockers) | git fixture repository | Worktree remove refuses a task with no recorded worktree | open |
| `worktree-remove-reports-missing-without-erroring-when-the-checkout-is-already-gone` | 1.0 s | 3 | unit | cli/remove-checkout!, cli/resolve-worktree-path | git fixture repository | Worktree remove reports missing without erroring when the checkout is already gone | open |

### capture never closes a pane

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `capture-neither-waits-nor-closes-on-any-path` | 3.0 s | 3 | unit | cli/finish-capture!, cli/stream-state, cli/record-item-capture | injected stream state | Capture neither waits nor closes on any path | open |
| `a-working-child-is-captured-then-settled-and-closed-by-the-close-verb` | 1.3 s | 5 | unit | cli/finish-capture!, cli/stream-state, cli/record-item-capture | injected stream state | A working child is captured then settled and closed by the close verb | open |
| `settle-close-budget-defaults-outlast-the-notify-wait-and-honour-the-override` | 0.9 s | 3 | unit | new:settle-decision (from cli/settle-then-close!), cli/settle-close-ms | injected agent status and clock | Settle close budget defaults outlast the notify wait and honour the override | open |
| `close-settle-wait-ends-early-on-a-blocked-child` | 0.9 s | 3 | unit | new:settle-decision (from cli/settle-then-close!), cli/settle-close-ms | injected agent status and clock | Close settle wait ends early on a blocked child | open |
| `collect-without-a-published-result-never-waits` | 0.9 s | 3 | unit | cli/finish-capture!, cli/stream-state, cli/record-item-capture | injected stream state | Collect without a published result never waits | open |

### advisory parent push at publish time

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `managed-modules-prepare-publish-retain-and-remove-recursively` | 4.3 s | 5 | keep | -- | wiring test: managed modules: start, publish, remove | Managed modules prepare publish retain and remove recursively | open |
| `managed-modules-local-first-and-containing-revision-not-source-head` | 1.7 s | 1 | unit | cli/prepare-managed-modules!, cli/resolve-worktree-target!, cli/relative-module-url | git fixture repository | Managed modules local first and containing revision not source head | open |
| `managed-modules-bootstrap-uninitialised-source-and-relative-urls` | 4.4 s | 5 | unit | cli/prepare-managed-modules!, cli/resolve-worktree-target!, cli/relative-module-url | git fixture repository | Managed modules bootstrap uninitialised source and relative urls | open |
| `managed-modules-relative-url-semantics-match-native-git` | 1.3 s | 0 | keep | -- | in-process already: no oh process | Managed modules relative url semantics match native git | open |
| `managed-modules-fetch-a-missing-commit-in-an-existing-store` | 1.8 s | 1 | unit | cli/prepare-managed-modules!, cli/resolve-worktree-target!, cli/relative-module-url | git fixture repository | Managed modules fetch a missing commit in an existing store | open |
| `managed-modules-incomplete-preparation-refuses-launch-and-cleans-partial-inventory` | 3.4 s | 5 | unit | cli/prepare-managed-modules!, cli/resolve-worktree-target!, cli/relative-module-url | git fixture repository | Managed modules incomplete preparation refuses launch and cleans partial inventory | open |
| `managed-modules-implicit-isolation-and-launch-inside-a-module` | 2.8 s | 5 | unit | cli/prepare-managed-modules!, cli/resolve-worktree-target!, cli/relative-module-url | git fixture repository | Managed modules implicit isolation and launch inside a module | open |
| `managed-modules-concurrent-children-have-independent-branches-and-removal` | 2.5 s | 6 | unit | cli/prepare-managed-modules!, cli/remove-owned-modules! | two children, not a race; git fixture repository | Managed modules concurrent children have independent branches and removal | open |
| `managed-modules-continuation-keeps-the-owned-inventory` | 2.5 s | 5 | unit | cli/reserve-continuation! | git fixture repository | Managed modules continuation keeps the owned inventory | open |
| `managed-modules-branch-retirement-deletes-protected-branches-and-keeps-checked-out-ones` | 4.3 s | 2 | unit | cli/retire-module-branch!, cli/module-branch-references | git fixture repository | Managed modules branch retirement deletes protected branches and keeps checked out ones | open |
| `managed-modules-branch-retirement-deletes-an-unchanged-module-branch-at-its-base` | 3.2 s | 6 | unit | cli/retire-module-branch!, cli/module-branch-references | git fixture repository | Managed modules branch retirement deletes an unchanged module branch at its base | open |
| `managed-modules-branch-retirement-keeps-unprotected-and-ledger-referenced-branches` | 4.8 s | 3 | unit | cli/retire-module-branch!, cli/module-branch-references | git fixture repository | Managed modules branch retirement keeps unprotected and ledger referenced branches | open |
| `managed-modules-read-only-recursive-dirt-has-a-clean-control` | 2.9 s | 5 | unit | cli/verify-owned-checkpoints!, cli/checkpoint-worktree! | git fixture repository | Managed modules read only recursive dirt has a clean control | open |
| `managed-modules-refuse-unknown-or-unsafe-state-before-any-mutation` | 15.0 s | 7 | unit | cli/assert-module-layout!, cli/inspect-owned-module!, cli/remove-owned-modules! | git fixture repository | Managed modules refuse unknown or unsafe state before any mutation | open |
| `managed-modules-interrupted-removal-resumes-after-registration-was-removed` | 2.5 s | 1 | unit | cli/assert-module-layout!, cli/inspect-owned-module!, cli/remove-owned-modules! | git fixture repository | Managed modules interrupted removal resumes after registration was removed | open |
| `managed-modules-checkpoint-failure-and-envelope-failure-retry-preserve-completed-tips` | 4.2 s | 5 | unit | cli/verify-owned-checkpoints!, cli/checkpoint-worktree! | git fixture repository | Managed modules checkpoint failure and envelope failure retry preserve completed tips | open |
| `managed-modules-reconciliation-is-read-only-and-reports-recovery-state` | 3.4 s | 7 | unit | cli/module-reconciliation, cli/module-integration | git fixture repository | Managed modules reconciliation is read only and reports recovery state | open |
| `managed-modules-report-gitlink-integration-without-advancing-source-module-heads` | 3.8 s | 5 | unit | cli/module-reconciliation, cli/module-integration | git fixture repository | Managed modules report gitlink integration without advancing source module heads | open |
| `managed-modules-unavailable-parent-gitlink-is-informational-at-removal` | 2.5 s | 3 | unit | cli/module-reconciliation, cli/module-integration | git fixture repository | Managed modules unavailable parent gitlink is informational at removal | open |
| `managed-modules-ignored-data-is-retained-on-failed-launch-but-reported-on-explicit-removal` | 3.0 s | 3 | unit | cli/assert-module-layout!, cli/inspect-owned-module!, cli/remove-owned-modules! | git fixture repository | Managed modules ignored data is retained on failed launch but reported on explicit removal | open |
| `managed-modules-recheck-before-removing-a-checkout-that-became-dirty` | 2.3 s | 1 | unit | cli/assert-module-layout!, cli/inspect-owned-module!, cli/remove-owned-modules! | git fixture repository | Managed modules recheck before removing a checkout that became dirty | open |
| `managed-modules-failed-nested-preparation-removes-pristine-parent-registration` | 4.1 s | 2 | unit | cli/prepare-managed-modules!, cli/resolve-worktree-target!, cli/relative-module-url | git fixture repository | Managed modules failed nested preparation removes pristine parent registration | open |
| `managed-modules-ignore-settings-cannot-omit-published-gitlinks` | 7.0 s | 5 | unit | cli/verify-owned-checkpoints!, cli/checkpoint-worktree! | git fixture repository | Managed modules ignore settings cannot omit published gitlinks | open |
| `managed-modules-ignore-settings-cannot-hide-read-only-or-reconciliation-dirt` | 5.3 s | 11 | unit | cli/module-reconciliation, cli/module-integration | git fixture repository | Managed modules ignore settings cannot hide read only or reconciliation dirt | open |
| `managed-modules-ignore-settings-cannot-hide-removal-preflight-dirt` | 3.8 s | 6 | unit | cli/assert-module-layout!, cli/inspect-owned-module!, cli/remove-owned-modules! | git fixture repository | Managed modules ignore settings cannot hide removal preflight dirt | open |
| `managed-modules-verify-containing-commits-before-publication` | 10.3 s | 7 | unit | cli/verify-owned-checkpoints!, cli/checkpoint-worktree! | git fixture repository | Managed modules verify containing commits before publication | open |
| `managed-modules-recovery-does-not-hide-indexed-gitlink-changes` | 4.2 s | 1 | unit | cli/module-reconciliation, cli/module-integration | git fixture repository | Managed modules recovery does not hide indexed gitlink changes | open |

### publication checkpoints (task c45b3635)

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `shared-checkout-publication-never-stages-or-commits-dirt` | 1.0 s | 3 | unit | cli/checkpoint-worktree!, cli/checkpoint-one!, cli/assert-stream-capacity!, cli/throttled-waiting | git fixture repository | Shared checkout publication never stages or commits dirt | open |
| `checkpoint-publication-refuses-an-identity-without-repository-witness` | 1.1 s | 3 | unit | cli/checkpoint-worktree!, cli/checkpoint-one!, cli/assert-stream-capacity!, cli/throttled-waiting | git fixture repository | Checkpoint publication refuses an identity without repository witness | open |
| `stream-capacity-refusal-precedes-checkpoint-mutation` | 1.4 s | 5 | unit | cli/checkpoint-worktree!, cli/checkpoint-one!, cli/assert-stream-capacity!, cli/throttled-waiting | git fixture repository | Stream capacity refusal precedes checkpoint mutation | open |
| `worktree-publications-commit-on-waiting-and-carry-the-current-ref-on-clean-retry` | 1.6 s | 5 | unit | cli/checkpoint-worktree!, cli/checkpoint-one!, cli/assert-stream-capacity!, cli/throttled-waiting | git fixture repository | Worktree publications commit on waiting and carry the current ref on clean retry | open |
| `throttled-worktree-publication-mutates-neither-index-nor-history` | 1.3 s | 5 | unit | cli/checkpoint-worktree!, cli/checkpoint-one!, cli/assert-stream-capacity!, cli/throttled-waiting | git fixture repository | Throttled worktree publication mutates neither index nor history | open |
| `append-failure-after-commit-retries-with-the-already-created-ref` | 1.4 s | 5 | unit | cli/checkpoint-worktree!, cli/checkpoint-one!, cli/assert-stream-capacity!, cli/throttled-waiting | git fixture repository | Append failure after commit retries with the already created ref | open |
| `read-only-pre-dirty-existing-target-refuses-before-task-allocation` | 1.2 s | 4 | unit | cli/checkpoint-worktree!, cli/checkpoint-one!, cli/assert-stream-capacity!, cli/throttled-waiting | git fixture repository | Read only pre dirty existing target refuses before task allocation | open |
| `read-only-dirt-refuses-with-a-finding-and-never-commits` | 1.2 s | 6 | unit | cli/checkpoint-worktree!, cli/checkpoint-one!, cli/assert-stream-capacity!, cli/throttled-waiting | git fixture repository | Read only dirt refuses with a finding and never commits | open |
| `publication-checkout-and-git-failures-write-no-result-item` | 4.9 s | 15 | unit | cli/checkpoint-worktree!, cli/checkpoint-one!, cli/assert-stream-capacity!, cli/throttled-waiting | git fixture repository | Publication checkout and git failures write no result item | open |
| `ledger-records-the-parent-pane-at-allocation` | 0.6 s | 1 | unit | new:launch-plan (ledger entry) | -- | Ledger records the parent pane at allocation | open |
| `a-pi-parent-is-never-pushed-because-the-watcher-delivers` | 2.9 s | 3 | unit | cli/push-decision, cli/settled-parent?, cli/notify-parent-now! | injected transport | A pi parent is never pushed because the watcher delivers | open |
| `non-blocking-publish-pushes-one-advisory-prompt-to-a-settled-parent` | 2.2 s | 3 | unit | cli/push-decision, cli/settled-parent? | injected transport | Non blocking publish pushes one advisory prompt to a settled parent | open |
| `blocking-publish-never-probes-or-pushes-to-the-parent` | 0.8 s | 3 | unit | cli/push-decision, cli/settled-parent?, cli/notify-parent-now! | injected transport | Blocking publish never probes or pushes to the parent | open |
| `a-blocked-parent-receives-no-push` | 1.0 s | 3 | unit | cli/push-decision, cli/settled-parent?, cli/notify-parent-now! | injected transport | A blocked parent receives no push | open |
| `a-foreign-parent-session-receives-no-push` | 0.8 s | 3 | unit | cli/push-decision, cli/settled-parent?, cli/notify-parent-now! | injected transport | A foreign parent session receives no push | open |
| `an-unsettled-parent-is-waited-for-then-pushed-once` | 2.3 s | 2 | unit | cli/push-decision, cli/settled-parent?, cli/notify-parent-now! | injected transport | An unsettled parent is waited for then pushed once | open |
| `a-parent-that-never-settles-reports-timed-out-without-pushing` | 0.9 s | 3 | unit | cli/push-decision, cli/settled-parent?, cli/notify-parent-now! | injected transport | A parent that never settles reports timed out without pushing | open |
| `both-gates-are-rechecked-on-the-agent-observed-after-the-wait` | 1.2 s | 3 | unit | cli/push-decision, cli/settled-parent?, cli/notify-parent-now! | injected transport | Both gates are rechecked on the agent observed after the wait | open |
| `collect-reports-the-persisted-push-outcome` | 1.4 s | 5 | unit | cli/push-decision, cli/settled-parent?, cli/notify-parent-now! | injected transport | Collect reports the persisted push outcome | open |
| `a-herdr-failure-on-the-push-path-never-affects-publication` | 4.3 s | 14 | unit | cli/notify-parent-now! | injected transport that fails | A herdr failure on the push path never affects publication | open |

### --task identity override

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `publish-appends-waiting-items-with-refusal-and-throttle-rules` | 3.1 s | 16 | unit | new:publish-refusal (from cli/assert-publishable!), cli/stream-state, core/validate-envelope | -- | Publish appends waiting items with refusal and throttle rules | open |
| `publish-refuses-any-item-after-an-uncaptured-terminal-item` | 1.9 s | 9 | unit | new:publish-refusal (from cli/assert-publishable!), cli/stream-state, core/validate-envelope | -- | Publish refuses any item after an uncaptured terminal item | open |
| `terminal-with-a-later-artifact-still-seals-before-collection` | 1.7 s | 9 | unit | new:publish-refusal (from cli/assert-publishable!), cli/stream-state, core/validate-envelope | -- | Terminal with a later artifact still seals before collection | open |
| `collect-any-bounds-stream-items-per-snapshot` | 1.0 s | 4 | unit | new:collect-any-step (from cli/collect-any!: any-candidates, wait-candidates, capture-first, remaining-candidates) | injected snapshot, listing and clock | Collect any bounds stream items per snapshot | open |
| `a-refused-publish-still-toasts-the-operator` | 2.3 s | 8 | unit | new:publish-refusal (from cli/assert-publishable!), cli/stream-state, core/validate-envelope | -- | A refused publish still toasts the operator | open |
| `per-item-capture-consumes-streams-and-states-terminality` | 5.1 s | 24 | unit | cli/finish-capture!, cli/stream-state, cli/record-item-capture | injected stream state | Per item capture consumes streams and states terminality | open |
| `fake-herdr-wait-publishes-a-waiting-then-terminal-stream` | 1.2 s | 4 | keep | -- | contract of the fake-herdr fixture itself | Fake herdr wait publishes a waiting then terminal stream | open |
| `publish-task-override-resolves-result-and-policy-from-the-named-entry` | 1.0 s | 3 | unit | new:publish-target (from cli/publish-round!), cli/task-identity | -- | Publish task override resolves result and policy from the named entry | open |
| `publish-task-override-refuses-another-childs-assignment` | 1.3 s | 4 | unit | new:publish-target (from cli/publish-round!), cli/task-identity | -- | Publish task override refuses another childs assignment | open |
| `publish-refuses-an-explicit-task-that-names-no-ledger-entry` | 1.0 s | 5 | unit | new:publish-target (from cli/publish-round!), cli/task-identity | -- | Publish refuses an explicit task that names no ledger entry | open |
| `a-hand-driven-publish-with-no-ledger-entry-still-writes-its-result` | 0.4 s | 2 | keep | -- | publish without a ledger entry: the hand-run CLI path | A hand driven publish with no ledger entry still writes its result | open |
| `a-stale-publish-identity-refuses-the-superseded-round` | 1.3 s | 5 | unit | new:publish-target (from cli/publish-round!), cli/task-identity | -- | A stale publish identity refuses the superseded round | open |
| `a-stale-publish-identity-names-the-latest-successor` | 1.2 s | 5 | unit | new:publish-target (from cli/publish-round!), cli/task-identity | -- | A stale publish identity names the latest successor | open |

### oh task continue and oh task close

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `continue-allocates-a-fresh-round-inheriting-the-childs-identity` | 1.0 s | 1 | unit | new:continuation-refusal (from cli/reserve-continuation!), cli/continuation-prompt | injected agent status | Continue allocates a fresh round inheriting the childs identity | open |
| `continue-prompt-names-the-round-and-its-exact-publish-command` | 0.8 s | 1 | unit | cli/continuation-prompt | -- | Continue prompt names the round and its exact publish command | open |
| `continue-round-policy-governs-the-prompt-and-the-publish-path` | 3.4 s | 9 | keep | -- | wiring test: task continue | Continue round policy governs the prompt and the publish path | open |
| `continue-retires-its-entry-when-the-prompt-fails` | 1.2 s | 5 | unit | new:continuation-refusal (from cli/reserve-continuation!), cli/continuation-prompt | injected agent status | Continue retires its entry when the prompt fails | open |
| `a-failed-continuation-round-does-not-block-closing-the-prior-round` | 1.3 s | 5 | unit | new:continuation-refusal (from cli/reserve-continuation!), cli/continuation-prompt | injected agent status | A failed continuation round does not block closing the prior round | open |
| `close-settled-ignores-a-retired-continuation-round` | 1.5 s | 5 | unit | new:settled-sweep-plan (from cli/close-settled!) | -- | Close settled ignores a retired continuation round | open |
| `continue-is-root-only-and-refuses-before-any-mutation` | 0.8 s | 3 | unit | new:continuation-refusal (from cli/reserve-continuation!), cli/continuation-prompt | injected agent status | Continue is root only and refuses before any mutation | open |
| `poke-reprompts-an-unpublished-round-and-mutates-nothing-else` | 1.0 s | 3 | keep | -- | wiring test: task poke | Poke reprompts an unpublished round and mutates nothing else | open |
| `poke-reprompts-a-captured-waiting-only-round` | 1.5 s | 6 | unit | new:poke-refusal (from cli/assert-pokeable!), cli/poke-prompt | injected agent status | Poke reprompts a captured waiting only round | open |
| `poke-refuses-a-published-or-unownable-round` | 6.2 s | 24 | unit | new:poke-refusal (from cli/assert-pokeable!), cli/poke-prompt | injected agent status | Poke refuses a published or unownable round | open |
| `poke-refuses-a-child-it-cannot-observe-as-settled` | 2.9 s | 9 | unit | new:poke-refusal (from cli/assert-pokeable!), cli/poke-prompt | injected agent status | Poke refuses a child it cannot observe as settled | open |
| `poke-refuses-an-item-published-during-the-settle-wait` | 0.9 s | 3 | unit | new:poke-refusal (from cli/assert-pokeable!), cli/poke-prompt | injected agent status | Poke refuses an item published during the settle wait | open |
| `poke-holds-child-lock-through-final-check-prompt-and-update` | 0.0 s | 0 | keep | -- | in-process already: no oh process | Poke holds child lock through final check prompt and update | open |
| `poke-treats-a-legacy-unconfirmed-dispatch-field-as-dispatched` | 1.0 s | 3 | unit | new:poke-refusal (from cli/assert-pokeable!), cli/poke-prompt | injected agent status | Poke treats a legacy unconfirmed dispatch field as dispatched | open |
| `continue-refuses-an-unusable-prior-round` | 3.3 s | 12 | unit | new:continuation-refusal (from cli/reserve-continuation!), cli/continuation-prompt | injected agent status | Continue refuses an unusable prior round | open |
| `continue-accepts-a-captured-blocked-round` | 0.9 s | 1 | unit | new:continuation-refusal (from cli/reserve-continuation!), cli/continuation-prompt | injected agent status | Continue accepts a captured blocked round | open |
| `continue-refuses-unless-the-live-child-matches-and-is-settled` | 3.5 s | 12 | unit | new:continuation-refusal (from cli/reserve-continuation!), cli/continuation-prompt | injected agent status | Continue refuses unless the live child matches and is settled | open |
| `continue-refuses-a-second-open-round-or-a-stale-one` | 1.2 s | 5 | unit | new:continuation-refusal (from cli/reserve-continuation!), cli/continuation-prompt | injected agent status | Continue refuses a second open round or a stale one | open |
| `continue-refuses-a-closed-child-and-an-arity-error` | 1.6 s | 7 | unit | new:continuation-refusal (from cli/reserve-continuation!), cli/require-positionals | -- | Continue refuses a closed child and an arity error | open |
| `a-continued-round-is-an-ordinary-collect-any-candidate` | 1.4 s | 3 | unit | new:continuation-refusal (from cli/reserve-continuation!), cli/continuation-prompt | injected agent status | A continued round is an ordinary collect any candidate | open |

### oh task close

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `close-closes-a-settled-captured-child-and-records-closed-at` | 0.8 s | 3 | keep | -- | wiring test: task close | Close closes a settled captured child and records closed at | open |
| `close-never-focuses-caller` | 2.7 s | 11 | unit | cli/close-mutation! | injected transport records calls | Close never focuses caller | open |
| `close-refuses-an-uncaptured-entry` | 0.8 s | 3 | unit | new:closable-refusal (from cli/assert-closable!), cli/stale-round-refusal, cli/unconsumed-items | injected caller and listing | Close refuses an uncaptured entry | open |
| `close-abandon-resolves-a-stuck-round-without-taking-its-pane` | 3.8 s | 12 | unit | cli/assert-abandonable-unpublished!, cli/observed-agent-status-refusal, new:stop-proof (from cli/stopped-process-evidence!) | injected process evidence | Close abandon resolves a stuck round without taking its pane | open |
| `stream-lifecycle-close-requires-every-item-and-allows-an-unsealed-round` | 3.5 s | 12 | unit | new:closable-refusal (from cli/assert-closable!), cli/stale-round-refusal, cli/unconsumed-items | injected caller and listing | Stream lifecycle close requires every item and allows an unsealed round | open |
| `continue-allows-a-fully-captured-unsealed-round` | 1.6 s | 6 | unit | new:continuation-refusal (from cli/reserve-continuation!), cli/continuation-prompt | injected agent status | Continue allows a fully captured unsealed round | open |
| `close-refuses-an-item-published-during-the-settle-wait` | 1.7 s | 7 | unit | new:closable-refusal (from cli/assert-closable!), cli/stale-round-refusal, cli/unconsumed-items | injected caller and listing | Close refuses an item published during the settle wait | open |
| `continue-refuses-an-item-published-during-the-settle-wait` | 1.6 s | 7 | unit | new:continuation-refusal (from cli/reserve-continuation!), cli/continuation-prompt | injected agent status | Continue refuses an item published during the settle wait | open |

### per-child exclusion (task b96cb5da)

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `publish-and-close-contend-for-one-child-lock` | 3.3 s | 5 | keep | -- | real processes, locks or signals are the contract | Publish and close contend for one child lock | open |
| `continue-waits-for-a-held-child-lock` | 3.3 s | 3 | keep | -- | real processes, locks or signals are the contract | Continue waits for a held child lock | open |
| `lifecycle-sweeps-skip-rounds-with-unconsumed-stream-items` | 3.8 s | 12 | unit | new:closable-refusal (from cli/assert-closable!), cli/stale-round-refusal, cli/unconsumed-items | injected caller and listing | Lifecycle sweeps skip rounds with unconsumed stream items | open |
| `single-terminal-round-regression-matrix` | 1.2 s | 6 | keep | -- | end-to-end regression matrix over run, close and compact | Single terminal round regression matrix | open |
| `close-refuses-a-stale-round` | 0.8 s | 3 | unit | new:closable-refusal (from cli/assert-closable!), cli/stale-round-refusal, cli/unconsumed-items | injected caller and listing | Close refuses a stale round | open |
| `close-refuses-when-an-uncaptured-newer-round-names-the-child` | 0.7 s | 3 | unit | new:closable-refusal (from cli/assert-closable!), cli/stale-round-refusal, cli/unconsumed-items | injected caller and listing | Close refuses when an uncaptured newer round names the child | open |
| `close-refuses-any-caller-that-is-not-the-recorded-owner` | 1.7 s | 9 | unit | new:closable-refusal (from cli/assert-closable!), cli/stale-round-refusal, cli/unconsumed-items | injected caller and listing | Close refuses any caller that is not the recorded owner | open |
| `close-reports-gone-and-never-closes-a-replaced-occupant` | 1.0 s | 3 | unit | cli/monitor-decision, cli/pane-absence, cli/pane-reclaimable?, cli/pane-busy-foreground? | injected pane facts | Close reports gone and never closes a replaced occupant | open |
| `close-falls-back-to-the-shell-pid-witness-for-a-resumed-child` | 1.0 s | 3 | unit | cli/monitor-decision, cli/pane-absence, cli/pane-reclaimable?, cli/pane-busy-foreground? | injected pane facts | Close falls back to the shell pid witness for a resumed child | open |
| `close-shell-pid-fallback-still-requires-a-settled-occupant` | 0.9 s | 3 | unit | cli/monitor-decision, cli/pane-absence, cli/pane-reclaimable?, cli/pane-busy-foreground? | injected pane facts | Close shell pid fallback still requires a settled occupant | open |
| `close-shell-pid-fallback-retains-a-pane-with-a-busy-non-agent-foreground` | 0.9 s | 3 | unit | cli/monitor-decision, cli/pane-absence, cli/pane-reclaimable?, cli/pane-busy-foreground? | injected pane facts | Close shell pid fallback retains a pane with a busy non agent foreground | open |
| `close-reports-pane-absent-for-a-genuinely-vanished-pane` | 1.0 s | 3 | unit | cli/monitor-decision, cli/pane-absence, cli/pane-reclaimable?, cli/pane-busy-foreground? | injected pane facts | Close reports pane absent for a genuinely vanished pane | open |
| `close-refuses-when-the-recorded-pane-is-not-the-childs-pane` | 1.0 s | 3 | unit | new:closable-refusal (from cli/assert-closable!), cli/stale-round-refusal, cli/unconsumed-items | injected caller and listing | Close refuses when the recorded pane is not the childs pane | open |
| `close-retains-an-unsettled-child-and-stays-retryable` | 1.3 s | 5 | unit | cli/monitor-decision, cli/pane-absence, cli/pane-reclaimable?, cli/pane-busy-foreground? | injected pane facts | Close retains an unsettled child and stays retryable | open |
| `close-refuses-an-already-closed-round` | 1.2 s | 5 | unit | new:closable-refusal (from cli/assert-closable!), cli/stale-round-refusal, cli/unconsumed-items | injected caller and listing | Close refuses an already closed round | open |
| `close-refuses-when-the-agent-list-is-unusable` | 1.0 s | 3 | unit | new:closable-refusal (from cli/assert-closable!), cli/stale-round-refusal, cli/unconsumed-items | injected caller and listing | Close refuses when the agent list is unusable | open |
| `close-argument-arity` | 1.2 s | 5 | unit | cli/option-map, cli/require-positionals | argument parsing; one table test | Close argument arity | open |
| `close-settled-sweeps-each-childs-newest-round-once` | 2.0 s | 5 | keep | -- | wiring test: task close --settled | Close settled sweeps each childs newest round once | open |
| `close-settled-reports-per-child-outcomes-without-aborting` | 2.0 s | 5 | unit | new:settled-sweep-plan (from cli/close-settled!) | -- | Close settled reports per child outcomes without aborting | open |
| `close-settled-skips-a-child-whose-newest-round-is-uncaptured` | 1.0 s | 3 | unit | new:settled-sweep-plan (from cli/close-settled!) | -- | Close settled skips a child whose newest round is uncaptured | open |
| `close-settled-skips-an-invalid-capture` | 1.7 s | 4 | unit | new:settled-sweep-plan (from cli/close-settled!) | -- | Close settled skips an invalid capture | open |
| `close-settled-skips-foreign-and-already-closed-entries` | 1.8 s | 6 | unit | new:settled-sweep-plan (from cli/close-settled!) | -- | Close settled skips foreign and already closed entries | open |
| `mechanical-cli-groups-dispatch-to-herdr` | 0.0 s | 0 | keep | -- | in-process already: no oh process | Mechanical cli groups dispatch to herdr | open |
| `raw-agent-start-accepts-any-nonblank-kind` | 2.4 s | 6 | keep | -- | wiring test: agent (raw group) | Raw agent start accepts any nonblank kind | open |
| `raw-agent-prompt-wait-options-reach-the-same-herdr-call` | 2.1 s | 9 | unit | cli/raw-agent!, cli/raw-pane! (injected transport) | -- | Raw agent prompt wait options reach the same herdr call | open |
| `raw-pane-split-targets-the-explicit-source-pane-and-focus` | 0.9 s | 6 | keep | -- | wiring test: pane (raw group) | Raw pane split targets the explicit source pane and focus | open |
| `spawn-creates-a-tab-and-rejects-personas` | 0.8 s | 4 | keep | -- | wiring test: spawn | Spawn creates a tab and rejects personas | open |
| `help-is-human-readable-text` | 3.3 s | 5 | keep | -- | wiring test: help | Help is human readable text | open |
| `empty-workflow-section-test` | 0.0 s | 0 | keep | -- | in-process already: no oh process | Empty workflow section test | open |
| `roster-discovers-workflow-skills-without-herdr-test` | 2.2 s | 7 | unit | cli/roster-listing, cli/roster-text | -- | Roster discovers workflow skills without herdr test | open |
| `roster-is-a-herdr-free-json-listing` | 2.5 s | 7 | keep | -- | wiring test: roster | Roster is a herdr free json listing | open |
| `shipped-config-invariants` | 0.0 s | 0 | keep | -- | in-process already: no oh process | Shipped config invariants | open |
| `effort-print-prompt-reports-flag-then-frontmatter-then-parent-then-default` | 1.7 s | 8 | unit | cli/effort-policy, new:launch-plan | -- | Effort print prompt reports flag then frontmatter then parent then default | open |
| `a-blank-effort-flag-fails-before-any-mutation` | 0.3 s | 2 | unit | cli/option-map, cli/require-positionals | argument parsing; one table test | A blank effort flag fails before any mutation | open |
| `spawned-child-receives-effort-args-and-env` | 0.5 s | 2 | unit | cli/effort-policy, new:launch-plan | -- | Spawned child receives effort args and env | open |
| `spawn-ledger-and-envelope-report-the-previewed-routing` | 1.9 s | 2 | unit | new:launch-plan (preview and spawn share one plan) | -- | Spawn ledger and envelope report the previewed routing | open |
| `preview-reports-effort-args` | 0.4 s | 2 | unit | cli/effort-policy, new:launch-plan | -- | Preview reports effort args | open |
| `every-packaged-persona-declares-a-model` | 0.0 s | 0 | keep | -- | in-process already: no oh process | Every packaged persona declares a model | open |
| `config-loader-precedence-and-deployment-modes` | 0.0 s | 0 | keep | -- | in-process already: no oh process | Config loader precedence and deployment modes | open |
| `definition-model-is-translated-for-the-declared-kind` | 0.4 s | 2 | unit | cli/model-resolution, core/validate-config-shape! | -- | Definition model is translated for the declared kind | open |
| `kindless-model-is-honoured-for-any-resolved-kind` | 0.4 s | 2 | unit | cli/model-resolution, core/validate-config-shape! | -- | Kindless model is honoured for any resolved kind | open |
| `preview-shows-canonical-and-translated-model` | 0.3 s | 2 | unit | cli/model-resolution, core/validate-config-shape! | -- | Preview shows canonical and translated model | open |
| `relocated-assignment-root-resolves-project-config-override` | 0.4 s | 2 | unit | cli/model-resolution, core/validate-config-shape! | -- | Relocated assignment root resolves project config override | open |
| `invalid-roster-override-fails-before-ledger-or-mutation` | 0.3 s | 2 | unit | cli/model-resolution, core/validate-config-shape! | -- | Invalid roster override fails before ledger or mutation | open |
| `preview-reports-post-alias-canonical-model` | 0.4 s | 2 | unit | cli/route-model, cli/model-resolution, herdr-orch.routing | -- | Preview reports post alias canonical model | open |
| `project-override-alias-model-key-overlap-fails-before-ledger-or-mutation` | 0.4 s | 2 | unit | cli/model-resolution, core/validate-config-shape! | -- | Project override alias model key overlap fails before ledger or mutation | open |
| `project-override-alias-chain-fails-before-ledger-or-mutation` | 0.3 s | 2 | unit | cli/model-resolution, core/validate-config-shape! | -- | Project override alias chain fails before ledger or mutation | open |
| `project-override-ranked-alias-violations-fail-before-ledger-or-mutation` | 2.5 s | 2 | unit | cli/model-resolution, core/validate-config-shape! | -- | Project override ranked alias violations fail before ledger or mutation | open |
| `project-override-merged-violations-name-the-project-file` | 1.6 s | 2 | unit | cli/model-resolution, core/validate-config-shape! | -- | Project override merged violations name the project file | open |
| `merged-config-violations-name-the-defining-layer-across-files` | 0.0 s | 0 | keep | -- | in-process already: no oh process | Merged config violations name the defining layer across files | open |

### publisher-owned WORK-ROOT (task ed6d67bf)

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `work-root-is-the-pane-cwd-recorded-and-injected` | 1.2 s | 2 | unit | new:launch-plan, cli/publication-guidance | -- | Work root is the pane cwd recorded and injected | open |
| `work-root-is-immutable-across-a-continued-round` | 1.8 s | 8 | unit | new:continuation-refusal (from cli/reserve-continuation!), cli/continuation-prompt | injected agent status | Work root is immutable across a continued round | open |
| `a-child-cannot-author-or-override-work-root` | 1.4 s | 5 | unit | core/validate-envelope, cli/publication-body | -- | A child cannot author or override work root | open |
| `capture-refuses-an-envelope-naming-a-different-work-root` | 0.9 s | 3 | unit | cli/finish-capture!, cli/stream-state, cli/record-item-capture | injected stream state | Capture refuses an envelope naming a different work root | open |

### portable Markdown artifact links

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `collect-returns-existence-validated-artifact-links` | 1.2 s | 5 | unit | core/artifact-real-path!, core/artifact-relative-path, cli/artifact-advisory | filesystem fixture | Collect returns existence validated artifact links | open |
| `empty-and-invalid-artifact-lists-produce-no-links` | 1.6 s | 6 | unit | core/artifact-real-path!, core/artifact-relative-path, cli/artifact-advisory | filesystem fixture | Empty and invalid artifact lists produce no links | open |
| `collect-refuses-an-artifact-that-escapes-the-work-root-through-a-symlink` | 2.2 s | 9 | unit | core/artifact-real-path!, core/artifact-relative-path, cli/artifact-advisory | filesystem fixture | Collect refuses an artifact that escapes the work root through a symlink | open |
| `collect-any-carries-artifact-links-without-widening-its-shape` | 1.6 s | 6 | unit | new:collect-any-step (from cli/collect-any!: any-candidates, wait-candidates, capture-first, remaining-candidates) | injected snapshot, listing and clock | Collect any carries artifact links without widening its shape | open |
| `publication-advisory-lists-declared-artifacts-as-pending-validation` | 1.1 s | 3 | unit | core/artifact-real-path!, core/artifact-relative-path, cli/artifact-advisory | filesystem fixture | Publication advisory lists declared artifacts as pending validation | open |
| `publication-advisory-omits-an-empty-artifact-section` | 1.2 s | 3 | unit | core/artifact-real-path!, core/artifact-relative-path, cli/artifact-advisory | filesystem fixture | Publication advisory omits an empty artifact section | open |
| `a-consumed-item-keeps-its-captured-artifact-links` | 1.2 s | 5 | unit | core/artifact-real-path!, core/artifact-relative-path, cli/artifact-advisory | filesystem fixture | A consumed item keeps its captured artifact links | open |
| `a-nul-byte-artifact-is-refused-at-publication` | 0.8 s | 3 | unit | core/artifact-real-path!, core/artifact-relative-path, cli/artifact-advisory | filesystem fixture | A nul byte artifact is refused at publication | open |
| `the-advisory-drops-and-counts-an-artifact-it-cannot-render` | 0.0 s | 0 | keep | -- | in-process already: no oh process | The advisory drops and counts an artifact it cannot render | open |

### phase 2: agent-facing output

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `collect-omits-the-raw-envelope-unless-raw-is-requested` | 1.2 s | 5 | unit | cli/task-listing, cli/listing-entries, cli/entries-text, cli/home-view, cli/without-raw-text | -- | Collect omits the raw envelope unless raw is requested | open |
| `status-and-list-omit-the-stored-envelope-text-unless-raw` | 1.9 s | 6 | unit | cli/task-listing, cli/listing-entries, cli/entries-text, cli/home-view, cli/without-raw-text | -- | Status and list omit the stored envelope text unless raw | open |
| `routine-listings-are-compact-with-counts-and-full-opt-in` | 3.2 s | 12 | unit | cli/task-listing, cli/listing-entries, cli/entries-text, cli/home-view, cli/without-raw-text | -- | Routine listings are compact with counts and full opt in | open |
| `home-view-is-bounded-scoped-and-read-only` | 0.7 s | 4 | unit | cli/task-listing, cli/listing-entries, cli/entries-text, cli/home-view, cli/without-raw-text | -- | Home view is bounded scoped and read only | open |
| `home-view-does-not-create-an-absent-ledger` | 0.3 s | 2 | unit | cli/task-listing, cli/listing-entries, cli/entries-text, cli/home-view, cli/without-raw-text | -- | Home view does not create an absent ledger | open |
| `collection-hints-only-appear-for-unfinished-work` | 0.0 s | 0 | keep | -- | in-process already: no oh process | Collection hints only appear for unfinished work | open |
| `empty-routine-listings-have-explicit-zero-counts` | 1.9 s | 1 | unit | cli/task-listing, cli/listing-entries, cli/entries-text, cli/home-view, cli/without-raw-text | -- | Empty routine listings have explicit zero counts | open |
| `list-format-text-is-one-line-per-child` | 1.4 s | 4 | unit | cli/task-listing, cli/listing-entries, cli/entries-text, cli/home-view, cli/without-raw-text | -- | List format text is one line per child | open |
| `failed-launches-are-hidden-only-from-routine-listings` | 3.8 s | 13 | unit | cli/task-listing, cli/listing-entries, cli/entries-text, cli/home-view, cli/without-raw-text | -- | Failed launches are hidden only from routine listings | open |
| `collect-and-status-render-lines-under-format-text` | 1.1 s | 5 | unit | cli/task-listing, cli/listing-entries, cli/entries-text, cli/home-view, cli/without-raw-text | -- | Collect and status render lines under format text | open |
| `format-text-capture-states-terminality` | 1.9 s | 6 | unit | cli/finish-capture!, cli/stream-state, cli/record-item-capture | injected stream state | Format text capture states terminality | open |
| `an-unknown-output-format-fails-loudly-and-an-empty-listing-says-none` | 0.6 s | 4 | unit | cli/option-map, cli/require-positionals | argument parsing; one table test | An unknown output format fails loudly and an empty listing says none | open |

### phase 2: collect --close

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `collect-close-captures-and-closes-in-one-call` | 0.9 s | 3 | keep | -- | wiring test: task collect --close | Collect close captures and closes in one call | open |
| `collect-any-close-closes-the-child-it-captured` | 1.1 s | 3 | unit | new:collect-any-step (from cli/collect-any!: any-candidates, wait-candidates, capture-first, remaining-candidates) | injected snapshot, listing and clock | Collect any close closes the child it captured | open |
| `collect-close-returns-the-validated-result-when-closure-refuses` | 1.0 s | 3 | unit | cli/capture-close! | closure after a validated capture | Collect close returns the validated result when closure refuses | open |
| `collect-close-closes-nothing-without-a-validated-capture` | 1.9 s | 6 | unit | cli/capture-close! | closure after a validated capture | Collect close closes nothing without a validated capture | open |

### phase 2: publish-side ownership discharge

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `publish-refuses-a-caller-that-still-owns-an-open-child` | 1.9 s | 6 | unit | new:discharge-refusal (from cli/assert-children-discharged!), cli/outstanding-children, cli/pane-reclaimable? | injected live index | Publish refuses a caller that still owns an open child | open |
| `publish-succeeds-once-the-caller-has-closed-its-children` | 0.9 s | 3 | unit | new:discharge-refusal (from cli/assert-children-discharged!), cli/outstanding-children, cli/pane-reclaimable? | injected live index | Publish succeeds once the caller has closed its children | open |

### no-publication retirement (task 08fba41e)

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `close-abandon-retires-a-settled-unpublished-round-without-resuming-the-child` | 1.4 s | 5 | keep | -- | wiring test: task close --abandon | Close abandon retires a settled unpublished round without resuming the child | open |
| `close-abandon-accepts-proof-that-the-child-process-stopped` | 1.8 s | 4 | unit | cli/assert-abandonable-unpublished!, cli/observed-agent-status-refusal, new:stop-proof (from cli/stopped-process-evidence!) | injected process evidence | Close abandon accepts proof that the child process stopped | open |
| `close-abandon-refuses-a-child-that-is-not-provably-stopped` | 8.2 s | 10 | unit | cli/assert-abandonable-unpublished!, cli/observed-agent-status-refusal, new:stop-proof (from cli/stopped-process-evidence!) | injected process evidence | Close abandon refuses a child that is not provably stopped | open |
| `close-abandon-refuses-stale-ownership-newer-rounds-and-existing-items` | 4.8 s | 16 | unit | cli/assert-abandonable-unpublished!, cli/observed-agent-status-refusal, new:stop-proof (from cli/stopped-process-evidence!) | injected process evidence | Close abandon refuses stale ownership newer rounds and existing items | open |
| `close-abandon-preserves-a-publication-that-wins-the-race` | 1.3 s | 4 | unit | cli/assert-abandonable-unpublished!, cli/observed-agent-status-refusal, new:stop-proof (from cli/stopped-process-evidence!) | injected process evidence | Close abandon preserves a publication that wins the race | open |
| `close-abandon-of-an-unpublished-round-unblocks-the-parents-publication` | 1.7 s | 7 | unit | new:discharge-refusal (from cli/assert-children-discharged!), cli/outstanding-children, cli/pane-reclaimable? | injected live index | Close abandon of an unpublished round unblocks the parents publication | open |
| `publish-is-not-blocked-by-a-retired-or-superseded-round` | 0.9 s | 3 | unit | new:discharge-refusal (from cli/assert-children-discharged!), cli/outstanding-children, cli/pane-reclaimable? | injected live index | Publish is not blocked by a retired or superseded round | open |
| `publish-discharges-a-captured-child-that-has-vanished-and-says-so` | 1.9 s | 6 | unit | new:discharge-refusal (from cli/assert-children-discharged!), cli/outstanding-children, cli/pane-reclaimable? | injected live index | Publish discharges a captured child that has vanished and says so | open |
| `publish-is-blocked-by-a-vanished-child-whose-pane-is-still-reclaimable-by-shell-pid` | 0.9 s | 3 | unit | new:discharge-refusal (from cli/assert-children-discharged!), cli/outstanding-children, cli/pane-reclaimable? | injected live index | Publish is blocked by a vanished child whose pane is still reclaimable by shell pid | open |
| `publish-is-blocked-by-a-vanished-childs-unconsumed-terminal-item` | 0.9 s | 3 | unit | new:discharge-refusal (from cli/assert-children-discharged!), cli/outstanding-children, cli/pane-reclaimable? | injected live index | Publish is blocked by a vanished childs unconsumed terminal item | open |
| `a-childless-or-unidentifiable-publisher-is-never-blocked` | 1.7 s | 6 | unit | new:discharge-refusal (from cli/assert-children-discharged!), cli/outstanding-children, cli/pane-reclaimable? | injected live index | A childless or unidentifiable publisher is never blocked | open |
| `a-publisher-is-never-blocked-by-its-own-round` | 0.8 s | 3 | unit | new:discharge-refusal (from cli/assert-children-discharged!), cli/outstanding-children, cli/pane-reclaimable? | injected live index | A publisher is never blocked by its own round | open |

### explicit teardown continued: foreign!-dependent worktree tests (task 4962846f)

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `worktree-list-scopes-to-the-callers-own-session` | 1.4 s | 4 | unit | new:worktree-listing (from cli/worktree-list!), cli/unledgered-worktrees | git fixture repository | Worktree list scopes to the callers own session | open |
| `worktree-remove-refuses-a-foreign-parent-session` | 0.9 s | 3 | unit | new:worktree-removal-refusal (from cli/worktree-remove!: assert-worktree-owned!, assert-managed-worktree-path!, worktree-referenced-by-live-round?, submodule-blockers) | git fixture repository | Worktree remove refuses a foreign parent session | open |
| `orphans-prune-retires-a-foreign-stale-round-and-spares-live-and-captured-ones` | 2.0 s | 5 | keep | -- | wiring test: task orphans | Orphans prune retires a foreign stale round and spares live and captured ones | open |
| `orphans-refuses-close-and-prune-together` | 0.3 s | 2 | unit | cli/option-map, cli/require-positionals | argument parsing; one table test | Orphans refuses close and prune together | open |
| `orphans-lists-only-captured-rounds-owned-by-another-session` | 2.0 s | 5 | unit | new:orphan-plan (from cli/orphans!) | injected attached owners | Orphans lists only captured rounds owned by another session | open |
| `orphans-close-closes-only-on-a-live-child-and-pane-match` | 3.7 s | 12 | unit | new:orphan-plan (from cli/orphans!), cli/attached-owners | injected attached owners | Orphans close closes only on a live child and pane match | open |
| `orphans-close-refuses-an-unresolvable-caller-before-touching-anything` | 0.9 s | 3 | unit | new:orphan-plan (from cli/orphans!), cli/attached-owners | injected attached owners | Orphans close refuses an unresolvable caller before touching anything | open |
| `orphans-listing-refuses-an-unresolvable-caller` | 0.9 s | 3 | unit | new:orphan-plan (from cli/orphans!), cli/attached-owners | injected attached owners | Orphans listing refuses an unresolvable caller | open |
| `orphans-is-root-only` | 1.8 s | 2 | unit | new:orphan-plan (from cli/orphans!), cli/attached-owners | injected attached owners | Orphans is root only | open |
| `orphans-rejects-a-task-positional` | 0.3 s | 2 | unit | cli/option-map, cli/require-positionals | argument parsing; one table test | Orphans rejects a task positional | open |

### phase 2: retention

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `compact-drops-the-raw-envelope-and-keeps-the-audit-trail` | 1.9 s | 9 | keep | -- | wiring test: task compact | Compact drops the raw envelope and keeps the audit trail | open |
| `compact-drops-raw-envelope-text-from-every-stream-item` | 2.5 s | 10 | unit | cli/compactable?, cli/compacted-entry, new:compact-refusal (from cli/assert-compactable!) | -- | Compact drops raw envelope text from every stream item | open |
| `compact-refuses-a-foreign-owner-and-a-round-still-in-play` | 3.4 s | 12 | unit | cli/compactable?, cli/compacted-entry, new:compact-refusal (from cli/assert-compactable!) | -- | Compact refuses a foreign owner and a round still in play | open |
| `compact-closed-sweeps-only-the-callers-own-retired-rounds` | 2.7 s | 8 | unit | cli/compactable?, cli/compacted-entry, new:compact-refusal (from cli/assert-compactable!) | -- | Compact closed sweeps only the callers own retired rounds | open |
| `compact-argument-arity` | 0.7 s | 4 | unit | cli/option-map, cli/require-positionals | argument parsing; one table test | Compact argument arity | open |

### phase 2: persona timeout: frontmatter

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `persona-timeout-frontmatter-resolves-flag-then-frontmatter-then-default` | 2.2 s | 8 | unit | cli/timeout-policy, cli/wait-and-capture! (injected clock) | -- | Persona timeout frontmatter resolves flag then frontmatter then default | open |
| `an-invalid-timeout-declaration-or-flag-fails-before-any-mutation` | 1.2 s | 1 | unit | cli/option-map, cli/require-positionals | argument parsing; one table test | An invalid timeout declaration or flag fails before any mutation | open |
| `a-recorded-budget-is-inherited-by-collect-wait-and-by-a-continued-round` | 1.8 s | 6 | unit | new:continuation-refusal (from cli/reserve-continuation!), cli/continuation-prompt | injected agent status | A recorded budget is inherited by collect wait and by a continued round | open |

### phase 2: retro candidate harvest

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `harvest-returns-this-sessions-candidates-deduplicated-with-their-sources` | 3.1 s | 9 | unit | new:harvest-candidates (from cli/harvest!) | -- | Harvest returns this sessions candidates deduplicated with their sources | open |
| `harvest-is-read-only-and-usable-as-direct-retro-input` | 0.8 s | 3 | keep | -- | wiring test: task harvest | Harvest is read only and usable as direct retro input | open |
| `harvest-refuses-an-unresolvable-caller-and-says-none-when-empty` | 1.4 s | 7 | unit | new:harvest-candidates (from cli/harvest!), cli/harvest-text | -- | Harvest refuses an unresolvable caller and says none when empty | open |
| `model-is-inherited-one-level-from-the-spawning-agent` | 1.8 s | 0 | unit | cli/parent-model, cli/model-resolution | -- | Model is inherited one level from the spawning agent | open |

### context modes: persona-less delegation and identity foundation

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `persona-less-launch-carries-no-synthetic-role` | 0.6 s | 2 | unit | cli/resolve-launch, cli/context-policy, cli/inherited-role | -- | Persona less launch carries no synthetic role | open |
| `persona-less-preview-reports-the-resolved-context` | 0.3 s | 2 | unit | cli/resolve-launch, cli/context-policy, cli/inherited-role | -- | Persona less preview reports the resolved context | open |
| `persona-less-explicit-traits-compose-without-a-persona` | 1.0 s | 4 | unit | cli/resolve-launch, cli/context-policy, cli/inherited-role | -- | Persona less explicit traits compose without a persona | open |
| `named-launch-records-an-immutable-role-snapshot` | 0.5 s | 2 | unit | cli/resolve-launch, cli/inherited-role | -- | Named launch records an immutable role snapshot | open |
| `below-root-absent-role-launch-is-refused-before-allocation` | 0.6 s | 2 | unit | cli/resolve-launch, cli/context-policy, cli/inherited-role | -- | Below root absent role launch is refused before allocation | open |
| `a-roster-persona-named-anonymous-is-distinct-from-an-absent-role` | 0.4 s | 2 | unit | cli/resolve-launch, cli/context-policy, cli/inherited-role | -- | A roster persona named anonymous is distinct from an absent role | open |
| `anonymous-callers-are-below-root-for-every-guard` | 1.8 s | 10 | unit | cli/resolve-launch, cli/context-policy, cli/inherited-role | -- | Anonymous callers are below root for every guard | open |
| `subject-marked-invocations-fail-before-identity-fallback` | 3.9 s | 3 | unit | cli/refuse-subject! | subject-environment refusal | Subject marked invocations fail before identity fallback | open |
| `ledger-entries-without-context-metadata-read-as-fresh-interactive` | 0.8 s | 4 | unit | cli/resolve-launch, cli/context-policy, cli/inherited-role | -- | Ledger entries without context metadata read as fresh interactive | open |
| `continue-retains-context-and-role-provenance` | 1.3 s | 6 | unit | new:continuation-refusal (from cli/reserve-continuation!), cli/continuation-prompt | injected agent status | Continue retains context and role provenance | open |

### context modes: fork integration

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `publication-prompts-pin-baselines-and-distinguish-checkout-types` | 0.0 s | 0 | keep | -- | in-process already: no oh process | Publication prompts pin baselines and distinguish checkout types | open |
| `child-path-exposes-the-org-tasks-launcher` | 0.7 s | 2 | unit | cli/prompt-text, cli/waiting-instruction, cli/publication-guidance, cli/history-compaction-guidance, cli/child-path | -- | Child path exposes the org tasks launcher | open |
| `child-path-is-unchanged-without-an-org-tasks-launcher` | 0.0 s | 0 | keep | -- | in-process already: no oh process | Child path is unchanged without an org tasks launcher | open |
| `history-compaction-guidance-is-pi-only-and-names-the-round` | 0.0 s | 0 | keep | -- | in-process already: no oh process | History compaction guidance is pi only and names the round | open |
| `history-compaction-guidance-follows-the-resolved-kind-through-spawn-and-continue` | 1.6 s | 4 | unit | cli/prompt-text, cli/waiting-instruction, cli/publication-guidance, cli/history-compaction-guidance, cli/child-path | -- | History compaction guidance follows the resolved kind through spawn and continue | open |
| `fork-bootstrap-separates-current-work-from-inherited-context` | 0.0 s | 0 | keep | -- | in-process already: no oh process | Fork bootstrap separates current work from inherited context | open |
| `fork-from-an-unnamed-root-invents-no-role` | 0.6 s | 2 | unit | cli/resolve-launch, cli/context-policy, cli/inherited-role | -- | Fork from an unnamed root invents no role | open |
| `fork-with-an-explicit-persona-replaces-the-role` | 0.5 s | 2 | unit | cli/resolve-launch, cli/context-policy, cli/inherited-role | -- | Fork with an explicit persona replaces the role | open |
| `below-root-no-overlay-fork-follows-the-recorded-role-and-the-allow-list` | 3.0 s | 11 | unit | cli/resolve-launch, cli/context-policy, cli/inherited-role | -- | Below root no overlay fork follows the recorded role and the allow list | open |
| `below-root-overlay-replaces-the-snapshot-without-changing-authority` | 0.9 s | 3 | unit | new:spawn-refusal (from cli/enforce-spawns!), cli/spawns-policy | -- | Below root overlay replaces the snapshot without changing authority | open |
| `inherited-workflow-cannot-grant-nesting-or-parent-publication` | 2.2 s | 8 | unit | new:spawn-refusal (from cli/enforce-spawns!), new:publish-refusal | -- | Inherited workflow cannot grant nesting or parent publication | open |
| `fork-needs-a-pi-child-and-a-readable-caller-session` | 1.5 s | 4 | unit | cli/fork-source!, cli/context-policy | -- | Fork needs a pi child and a readable caller session | open |
| `fork-launched-with-worktree-new-targets-that-checkout` | 0.5 s | 2 | unit | cli/resolve-launch, cli/context-policy, cli/inherited-role | -- | Fork launched with worktree new targets that checkout | open |
| `failed-fork-launch-removes-only-its-session-and-pane` | 0.9 s | 4 | unit | cli/discard-fork!, cli/safe-cleanup! | injected transport that fails agent start | Failed fork launch removes only its session and pane | open |
| `fork-preview-reports-source-and-rule-without-side-effects` | 0.4 s | 2 | unit | cli/resolve-launch, cli/context-policy, cli/inherited-role | -- | Fork preview reports source and rule without side effects | open |
| `continuation-retains-fork-provenance-without-forking-again` | 1.0 s | 4 | unit | new:continuation-refusal (from cli/reserve-continuation!), cli/continuation-prompt | injected agent status | Continuation retains fork provenance without forking again | open |
| `fork-launch-through-the-real-installed-pi-adapter` | 1.5 s | 2 | keep | -- | real processes, locks or signals are the contract | Fork launch through the real installed pi adapter | open |

### context modes: headless measurement

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `managed-modules-fork-launch-uses-the-prepared-checkout` | 1.4 s | 2 | unit | cli/prepare-managed-modules!, cli/resolve-worktree-target!, cli/relative-module-url | git fixture repository | Managed modules fork launch uses the prepared checkout | open |
| `managed-modules-measurement-prepares-and-checkpoints-nested-output` | 4.6 s | 2 | keep | -- | supervisor process writes nested output | Managed modules measurement prepares and checkpoints nested output | open |
| `successful-measurement-publishes-supervisor-owned-evidence-without-a-pane` | 2.7 s | 0 | keep | -- | supervisor process lifecycle | Successful measurement publishes supervisor owned evidence without a pane | open |
| `context-policy-refuses-the-measurement-option-matrix` | 0.0 s | 0 | keep | -- | in-process already: no oh process | Context policy refuses the measurement option matrix | open |
| `measurement-option-matrix-is-refused-before-allocation` | 2.9 s | 1 | unit | cli/context-policy, cli/resolve-measurement | refusal before any supervisor starts | Measurement option matrix is refused before allocation | open |
| `invalid-context-options-fail-before-allocation` | 1.5 s | 3 | unit | cli/option-map, cli/require-positionals | argument parsing; one table test | Invalid context options fail before allocation | open |
| `measurement-preview-reports-the-exact-treatment-without-side-effects` | 0.3 s | 0 | keep | -- | in-process already: no oh process | Measurement preview reports the exact treatment without side effects | open |
| `measurement-success-needs-exit-zero-valid-evidence-and-expected-outputs` | 7.4 s | 0 | keep | -- | supervisor process lifecycle | Measurement success needs exit zero valid evidence and expected outputs | open |
| `pre-existing-expected-output-is-refused-before-launch` | 0.3 s | 0 | keep | -- | in-process already: no oh process | Pre existing expected output is refused before launch | open |
| `measurement-hard-limit-fails-after-owned-process-cleanup` | 2.5 s | 0 | keep | -- | real processes, locks or signals are the contract | Measurement hard limit fails after owned process cleanup | open |
| `missing-setsid-fails-before-any-subject-launch` | 1.9 s | 1 | keep | -- | real processes, locks or signals are the contract | Missing setsid fails before any subject launch | open |
| `unsupported-detachment-fails-before-any-subject-launch` | 0.0 s | 0 | keep | -- | real processes, locks or signals are the contract | Unsupported detachment fails before any subject launch | open |
| `headless-single-result-waiting-follows-execution-liveness` | 4.8 s | 4 | keep | -- | supervisor process lifecycle | Headless single result waiting follows execution liveness | open |
| `headless-fan-in-waits-while-an-eligible-execution-is-live` | 3.9 s | 4 | keep | -- | supervisor process lifecycle | Headless fan in waits while an eligible execution is live | open |
| `concurrent-measurements-publish-independently-of-open-siblings` | 3.0 s | 4 | keep | -- | real processes, locks or signals are the contract | Concurrent measurements publish independently of open siblings | open |
| `invoker-process-group-termination-leaves-an-acknowledged-sample-collectable` | 1.0 s | 4 | keep | -- | real processes, locks or signals are the contract | Invoker process group termination leaves an acknowledged sample collectable | open |
| `supervisor-loss-is-diagnosable-and-prune-needs-the-owned-session-stopped` | 2.4 s | 6 | keep | -- | real processes, locks or signals are the contract | Supervisor loss is diagnosable and prune needs the owned session stopped | open |
| `measurement-lifecycle-verbs-are-execution-aware` | 4.2 s | 18 | keep | -- | supervisor process lifecycle | Measurement lifecycle verbs are execution aware | open |
| `measurement-monitor-is-separate-read-only-and-replacement-safe` | 5.0 s | 12 | keep | -- | real processes, locks or signals are the contract | Measurement monitor is separate read only and replacement safe | open |
| `worktree-teardown-refuses-a-checkout-of-a-live-measurement` | 2.4 s | 9 | unit | new:worktree-removal-refusal, cli/execution-state | git fixture repository | Worktree teardown refuses a checkout of a live measurement | open |
| `process-start-identity-prevents-ownership-after-pid-reuse` | 0.0 s | 1 | keep | -- | real processes, locks or signals are the contract | Process start identity prevents ownership after pid reuse | open |
| `measurement-through-the-real-installed-pi-adapter` | 1.4 s | 1 | keep | -- | real processes, locks or signals are the contract | Measurement through the real installed pi adapter | open |
| `subject-side-orchestration-is-refused-in-the-recorded-subject-environment` | 2.9 s | 1 | unit | cli/refuse-subject! | subject-environment refusal | Subject side orchestration is refused in the recorded subject environment | open |

### measurement lifecycle repair (task 8a0e5d7c review)

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `headless-fan-in-captures-a-result-published-at-the-liveness-boundary` | 0.9 s | 0 | keep | -- | supervisor process lifecycle | Headless fan in captures a result published at the liveness boundary | open |
| `stale-launch-snapshots-honour-the-current-acknowledgement` | 1.6 s | 3 | keep | -- | supervisor process lifecycle | Stale launch snapshots honour the current acknowledgement | open |
| `orphan-prune-rechecks-execution-inside-its-final-update` | 0.1 s | 0 | keep | -- | in-process already: no oh process | Orphan prune rechecks execution inside its final update | open |
| `a-launch-refresh-error-is-not-proof-of-death` | 0.1 s | 0 | keep | -- | supervisor process lifecycle | A launch refresh error is not proof of death | open |
| `slow-launch-preparation-is-owned-by-its-live-launcher` | 2.5 s | 6 | keep | -- | real processes, locks or signals are the contract | Slow launch preparation is owned by its live launcher | open |
| `a-round-retired-during-launch-is-never-resurrected` | 0.5 s | 0 | keep | -- | supervisor process lifecycle | A round retired during launch is never resurrected | open |
| `a-dead-launcher-leaves-a-prunable-not-started-round` | 0.5 s | 4 | keep | -- | real processes, locks or signals are the contract | A dead launcher leaves a prunable not started round | open |
| `publication-failure-is-pruned-as-such-with-its-evidence` | 1.2 s | 2 | unit | cli/prune-reason | evidence directory fixture | Publication failure is pruned as such with its evidence | open |
| `orphaned-captured-measurement-closes-only-once-its-owner-has-ended` | 5.8 s | 8 | keep | -- | supervisor process lifecycle | Orphaned captured measurement closes only once its owner has ended | open |
| `execution-publication-validates-the-body-before-checkpointing` | 0.7 s | 2 | unit | cli/checkpoint-worktree!, cli/checkpoint-one!, cli/assert-stream-capacity!, cli/throttled-waiting | git fixture repository | Execution publication validates the body before checkpointing | open |
| `an-early-supervisor-failure-names-its-stderr` | 0.1 s | 0 | keep | -- | real processes, locks or signals are the contract | An early supervisor failure names its stderr | open |

### subscription routing and direct HTTP fixture evidence

| Test | Time | oh calls | Class | Function | Note | Contract | Status |
|---|---|---|---|---|---|---|---|
| `usage-command-reports-every-format-offline` | 3.6 s | 15 | keep | -- | wiring test: usage | Usage command reports every format offline | open |
| `usage-distinguishes-named-accounts-in-every-format` | 3.5 s | 11 | unit | herdr-orch.usage, cli/usage-tree, cli/usage-markdown | -- | Usage distinguishes named accounts in every format | open |
| `usage-rendering-reports-owned-provider-evidence` | 1.2 s | 8 | unit | herdr-orch.usage, cli/usage-tree, cli/usage-markdown, cli/usage-status | -- | Usage rendering reports owned provider evidence | open |
| `usage-status-renders-one-line-for-a-status-bar` | 2.1 s | 1 | unit | herdr-orch.usage, cli/usage-tree, cli/usage-markdown, cli/usage-status | -- | Usage status renders one line for a status bar | open |
| `usage-status-markers-cover-every-state` | 0.0 s | 0 | keep | -- | in-process already: no oh process | Usage status markers cover every state | open |
| `usage-unknown-provider-fails-before-any-credential-read-or-request` | 0.7 s | 4 | unit | herdr-orch.usage, cli/usage-tree, cli/usage-markdown, cli/usage-status | -- | Usage unknown provider fails before any credential read or request | open |
| `reporting-and-routing-select-the-requested-harness-store` | 1.4 s | 3 | unit | cli/route-model, cli/model-resolution, herdr-orch.routing | -- | Reporting and routing select the requested harness store | open |
| `usage-reuses-owned-cache-until-fresh-request` | 1.0 s | 1 | unit | herdr-orch.usage, cli/usage-tree, cli/usage-markdown, cli/usage-status | -- | Usage reuses owned cache until fresh request | open |
| `vector-alias-preview-reports-the-routed-choice` | 1.6 s | 2 | unit | cli/route-model, cli/model-resolution, herdr-orch.routing | -- | Vector alias preview reports the routed choice | open |
| `routing-filters-candidates-by-the-resolved-kind` | 1.0 s | 4 | unit | cli/route-model, cli/model-resolution, herdr-orch.routing | -- | Routing filters candidates by the resolved kind | open |
| `routed-start-records-the-route-and-injects-the-chosen-canonical` | 1.3 s | 6 | unit | cli/route-model, cli/model-resolution, herdr-orch.routing | -- | Routed start records the route and injects the chosen canonical | open |
| `routed-launch-without-credentials-refuses-before-mutation` | 0.4 s | 2 | unit | cli/route-model, cli/model-resolution, herdr-orch.routing | -- | Routed launch without credentials refuses before mutation | open |
| `a-missing-fixture-response-never-falls-through-to-the-network` | 0.3 s | 2 | unit | cli/route-model, cli/model-resolution, herdr-orch.routing | -- | A missing fixture response never falls through to the network | open |
| `routed-refusal-names-each-candidate-and-mutates-nothing` | 1.2 s | 6 | unit | cli/route-model, cli/model-resolution, herdr-orch.routing | -- | Routed refusal names each candidate and mutates nothing | open |
| `reserve-excludes-a-candidate-at-or-below-it` | 0.4 s | 2 | unit | cli/route-model, cli/model-resolution, herdr-orch.routing | -- | Reserve excludes a candidate at or below it | open |
| `explicit-models-and-inherited-canonical-ids-bypass-usage-entirely` | 3.6 s | 3 | unit | cli/route-model, cli/model-resolution, herdr-orch.routing | -- | Explicit models and inherited canonical ids bypass usage entirely | open |
| `measurement-launch-routes-before-allocation` | 1.1 s | 0 | keep | -- | in-process already: no oh process | Measurement launch routes before allocation | open |
| `direct-model-selects-a-named-account-without-changing-model` | 1.6 s | 4 | unit | cli/route-model, cli/model-resolution, herdr-orch.routing | -- | Direct model selects a named account without changing model | open |
| `direct-persona-defaults-route-and-exhaustion-refuses-before-mutation` | 2.3 s | 3 | unit | cli/route-model, cli/model-resolution, herdr-orch.routing | -- | Direct persona defaults route and exhaustion refuses before mutation | open |
| `direct-model-uses-shared-authentication-evidence-and-reserve-rules` | 1.4 s | 2 | unit | cli/route-model, herdr-orch.routing | -- | Direct model uses shared authentication evidence and reserve rules | open |
| `named-account-preview-ledger-launch-and-inheritance` | 1.7 s | 6 | unit | cli/route-model, cli/model-resolution, herdr-orch.routing | -- | Named account preview ledger launch and inheritance | open |
| `named-account-fork-routing-and-expired-account-exclusion` | 1.4 s | 4 | unit | cli/route-model, cli/model-resolution, herdr-orch.routing | -- | Named account fork routing and expired account exclusion | open |
| `pi-child-receives-its-launch-weight-alias-only` | 1.1 s | 4 | unit | cli/route-model, cli/model-resolution, herdr-orch.routing | -- | Pi child receives its launch weight alias only | open |
| `inventory-refresh-precedes-usage-collection` | 0.5 s | 2 | unit | cli/route-model, cli/model-resolution, herdr-orch.routing | -- | Inventory refresh precedes usage collection | open |
| `malformed-alias-reasoning-refuses-before-collection` | 0.5 s | 2 | unit | cli/route-model, cli/model-resolution, herdr-orch.routing | -- | Malformed alias reasoning refuses before collection | open |
| `shared-route-works-outside-herdr-and-malformed-requests-have-no-effects` | 1.9 s | 2 | keep | -- | wiring test: route | Shared route works outside herdr and malformed requests have no effects | open |
| `cached-route-forecast-never-fetches-or-grants-expired-credit` | 1.1 s | 4 | unit | cli/route-model, cli/model-resolution, herdr-orch.routing | -- | Cached route forecast never fetches or grants expired credit | open |
| `secret-probe-detects-a-planted-token` | 0.2 s | 0 | keep | -- | in-process already: no oh process | Secret probe detects a planted token | open |
| `repository-home-override-keeps-the-kind-provider-filter` | 0.0 s | 0 | keep | -- | in-process already: no oh process | Repository home override keeps the kind provider filter | open |
| `root-spawn-names-the-callers-tab-once` | 3.2 s | 8 | unit | cli/name-root-tab-for! | injected transport | Root spawn names the callers tab once | open |
