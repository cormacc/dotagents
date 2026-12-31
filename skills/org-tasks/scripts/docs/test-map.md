# TypeScript → `ot` test mapping

Source of truth for the migration. Each TS test file maps to a Babashka namespace under `skills/org-tasks/scripts/test/`. Golden fixtures live under `skills/org-tasks/scripts/test/fixtures/`.

| TS file (pi/extensions/tasks/)   | `ot` namespace                                 | Scope                                                                       |
| -------------------------------- | ---------------------------------------------- | --------------------------------------------------------------------------- |
| `parser.test.ts`                 | `org-tasks.parser-test`                        | Heading / drawer / LOGBOOK / `CLOSED:` parse + round-trip; `#+LINK:` expansion; matched-block task shielding; all pre-extraction facade `:doc` and `:arglists` metadata; lifecycle-derived heading states; canonical insertion of new lifecycle fields. |
| `effective.test.ts`              | `org-tasks.effective-test`                     | `#+SETUPFILE:` chain resolution with cycle + depth guards.                  |
| `lifecycle.test.ts`              | `org-tasks.lifecycle-test`                     | Status transitions, LOGBOOK semantics, `:STARTED:` once-only, `CLOSED:` write/clear. |
| `paths.test.ts`                  | `org-tasks.paths-test`                         | Project-root sandbox: traversal + symlink escape rejection, including a symlinked ancestor above missing directories. |
| `doctor.test.ts`                 | `org-tasks.doctor-test`                        | Doctor finding codes and grouping; matched-block shielding; block-boundary inline-path exclusion. |
| `memory.test.ts`                 | not ported                                     | Cross-file scenario: parent, plan, blockers, summary ordering.              |
| `summary.test.ts`                | not ported                                     | Closure-time `* Summary` refresh detection.                                 |
| `section.test.ts`                | `org-tasks.section-test`                       | `ot section`: source-block shielding, mismatched markers, case-insensitive heading match. |
| `scan.test.ts`                   | `org-tasks.scan-test`                          | `ot scan`: scope, tags, body cap, `hasContext`, plan-task descent.          |
| `insert.test.ts`                 | `org-tasks.insert-test`                        | `ot create`: priority, tags, drawer ordering, idempotency, splice.          |
| expanded overlay model tests     | `org-tasks.tui-test`                           | Standalone TUI: selected-path expansion, movement, collapse, detail scroll, status cycle, row/detail affordances. Covers `org-tasks.tui` plus the extracted `org-tasks.tui.tasks` (state model/bridge) and `org-tasks.tui.dispatch` (nexus actions/effects) namespaces. |
| n/a (new in `ot`)                | `org-tasks.browser-test`                       | Task list and board rules shared with the Herdr app: the scenarios of `test/fixtures/browser/scenarios.json`, which `herdr-app/tests/org-tasks-browser.test.mjs` runs on the Squint output. |
| CLI dispatch smoke               | `org-tasks.cli-test`                           | Help preservation (top-level and per-command `ot <cmd> --help` option rendering), existing subcommand dispatch through command-family namespaces, bare non-TTY selected JSON, bare `--format json` selected JSON. |
| command integration families      | `org-tasks.commands.{archive-publish,create,links,list-show,maintenance,move,record,status}-test` | Focused `ot` command-family integration tests split to mirror `src/org_tasks/commands/*`; shared temp-project fixtures live in `org-tasks.commands.test-util`. |
| n/a (new in `ot`)                | `org-tasks.commands.move-test`                  | `ot move`: reparent, section lift, level re-normalisation, dry-run, every preflight refusal, write conflict, change-record link integrity, byte-identical relocation and move → move-back round trip. |
| n/a (new in `ot`)                | `org-tasks.mutation-locality-test`              | Status, priority, drawer-property, blocker, handoff, and linked-issue writes preserve unrelated target bytes. A new canonical `CLOSED:` line follows the heading before body text, existing drawers, and the import field. Existing properties and LOGBOOK delimiters retain exact case and whitespace on property and STARTED writes. |

## Golden round-trip fixtures

Lives under `skills/org-tasks/scripts/test/fixtures/round-trip/`. Each fixture is an org file the Clojure parser must read and re-emit byte-identically.

| File                                    | Covers                                                                 |
| --------------------------------------- | ---------------------------------------------------------------------- |
| `closed-above-drawer.org`               | Org-native `CLOSED:` line between heading and `:PROPERTIES:`.          |
| `logbook-lifecycle.org`                 | LOGBOOK drawer with `- Created` and `- State` entries; body preserved. |
| `linked-issues-mixed.org`               | `:LINKED_ISSUES:` mixing typed link + raw URL org-link tokens.         |
| `unknown-keywords-and-properties.org`   | Unknown `#+` keywords and `:NS_*:` drawer properties round-trip.       |
| `import-link-forms.org`                 | `#+IMPORT:` bare path, `[[file:...]]`, and `[[plan:...]]` forms.       |
| `nested-subtree.org`                    | Multi-level subtask tree with siblings, preserving non-task content.   |
| `setupfile-chain/TASKS.org`             | Drives the chained setupfile resolution test (paired with siblings).   |
| `setupfile-chain/TASKS.local.org`       | Local overrides win over shared.                                       |
| `setupfile-chain/TASKS.setup.org`       | Shared defaults (`#+LINK: plan file:design/log/%s`).                   |

## Test harness

- `bb test` invokes `org-tasks.test-runner/run` which uses `clojure.test` and discovers every namespace under `scripts/test/`. An explicit namespace argument must be in that discovered set. Option-like and unknown arguments fail before namespace loading.
- A namespace opts in to parallel deftest execution with `^{:parallel-tests true}` ns metadata (currently `herdr-orch.cli-test`, `herdr-orch.hc-test` and `herdr-orch.traits-test`, whose fixtures spawn real subprocesses). Every other namespace still runs exactly as before. Before pooling, the runner source-parses opted-in namespaces with Babashka's bundled Edamame reader and rejects an untagged `deftest` containing `with-redefs`, `with-redefs-fn`, or `alter-var-root`. Within an opted-in namespace, vars marked `^:serial` run first, sequentially, before the rest run on a bounded thread pool (default `Runtime/availableProcessors`, override with `OT_TEST_PARALLELISM`). `OT_TEST_TIMING=N` prints each namespace's wall time and the N slowest vars after the summary.
- The runner runs the selected tests in `OT_TEST_WORKERS` worker processes (default 10; `1` runs everything in one process), because one process that starts many subprocesses contends on process creation. It spreads the vars of each parallel namespace across the workers, and keeps every other namespace in one worker. A `^:serial` var guards in-process state, so it can run in any worker; it still runs serially within that worker. The plan uses the var times of the last sharded run, in the gitignored `.tmp/test-var-timings.edn`: it balances the serial vars and whole namespaces, which add their full time to a worker, apart from the parallel vars, which overlap on the worker's pool, places the heaviest first, and lets each worker start its slowest vars first. Without that file it deals the vars in source order. Each worker is `bb test-clojure --worker-result <path> <selectors>`; the coordinating process prints each worker's output whole, then one combined summary and timing report, and fails when a worker fails or writes no result. A namespace split across workers reports the wall time of its slowest worker. A selection that fills only one worker runs in the calling process.
- A var marked `^:linux-only` tests behaviour that the code supports only on Linux, for example `oh` measurement launch, which needs `setsid` and `/proc`. On any other `os.name` the runner does not run it and prints `test-runner: skipped N Linux-only tests on <os>: <vars>`. Tag a test only when the contract itself refuses the platform, not to hide a portability defect.
- Round-trip tests read fixture content, run `parse-tasks` → `serialize-tasks-preserving-file`, and assert byte equality with the original.
- Where the TS test directly constructs a `Task` via TS object literal, the Clojure equivalent constructs a `task` map from the same data and asserts serializer output.
- TUI tests avoid brittle full-ANSI snapshots. Pure state/layout functions are tested directly. CLI tests assert stdout remains machine JSON for non-TTY default invocations.

## Cutover gate

Per the Migration Strategy decision, each pi extension command switches to `ot` only when both:

1. The corresponding `org-tasks.<cmd>-test` namespace passes via `bb test`.
2. The relevant round-trip fixture diffs are clean.
