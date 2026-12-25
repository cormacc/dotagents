# Agent guide: developing `herdr-orch` scripts

Use this file for maintainer workflows. User-facing CLI examples belong in `README.md`. Mechanical behaviour belongs in `docs/contract.md`. Design rationale belongs in `../design.org`.

For agent-facing CLI design or review, read [CLI design guidance](../../skill-creator/references/cli-design.md). It links the unchanged AXI reference and states local JSON, channel and workflow exceptions.

## Environment and working directory

Read the process environment and the working directory only through `herdr-orch.call-env`. Its `snapshot!` is the only reader of `System/getenv`, `user.dir` and `user.home`; each entry point binds one snapshot with `call-env/with-snapshot` (the CLI does it in `backend/call-context`), and `call-env/env->settings` turns a snapshot into host, parent, settings and path values. A decision function takes those values as arguments, so a unit test calls it without an environment. `herdr-orch.call-env-test/only-the-edge-reads-the-process-environment` fails on a direct read anywhere else in `src/`.

Start every subprocess with `call-env/process`, and resolve an executable with `call-env/which`. The child then receives the bound snapshot's environment and working directory, and its program resolves on the snapshot's `PATH`. The JVM resolves an argv program on its own `PATH`, so without the adapter an in-process test would reach the real `herdr` or `git` instead of its fixtures. `herdr-orch.call-env-test/only-the-edge-starts-processes` fails on a direct start anywhere else in `src/`.

## Tests

Run the complete repository suite from the repository root or this scripts directory:

```sh
bb test
```

The scripts-local `bb.edn` delegates to the repository-root `test` task. That task runs all discovered Clojure tests and the trait gate. It does not start a live agent.

Run only the main Herdr orchestration namespace from the repository root:

```sh
bb test-clojure herdr-orch.cli-test
```

To iterate on one failing test, select its var: `bb test-clojure herdr-orch.cli-test/<test-name>`. You can give more than one selector. A namespace selector runs the whole namespace, even when a var selector names the same namespace.

To see where suite time goes, set `OT_TEST_TIMING=N`: after the summary, the runner prints the wall time of each namespace and of the N slowest test vars. Under `bb test`, it also prints the wall time of each test command. `bb test` runs its test commands in parallel, each with its own temporary directory, and prints each command's output as one block when the command ends; `OT_SUITE_PARALLELISM=N` limits how many run at once. `herdr-orch.cli-test`, `herdr-orch.hc-test` and `herdr-orch.traits-test` run their vars in parallel (`^{:parallel-tests true}`), so a test there that redefines vars or changes other in-process state must be `^:serial`; the runner refuses an untagged `with-redefs`, `with-redefs-fn` or `alter-var-root`.

Measurement-launch tests are tagged `^:linux-only`, because the contract refuses measurement on every platform other than Linux. On macOS the runner skips them and names them in one `skipped N Linux-only tests` line; a macOS pass is therefore not evidence for measurement behaviour.

The Herdr tests use fake processes and per-test `ORCH_ASSIGNMENT_ROOT` directories. They must not write to the live `<git-root>/.tmp/herdr-orch/` tree.

`bb test` and `bb test-clojure` clear the caller-session variables (`HERDR_*`, which includes `HERDR_ORCH_*`, `HC_*`, and the Pi session variables) before the tests run, and `bb test-clojure` names each variable that it cleared on stderr. A delegated child inherits those variables, and they can hide a test's dependence on them. A test that needs round metadata sets it explicitly. `org-tasks.test-runner-env-test` fails if a test process can see a `HERDR_ORCH_*` variable.

- Resolve a wrapper's delegate to an absolute executable path before prepending wrapper directories to `PATH`.
- Keep runtime and temporary-directory roots outside the checkout for every run, including focused runs and mutation copies: a fixture that must not be a Git repository otherwise finds the enclosing repository. Use short runtime paths for nested Unix sockets. Keep authored runners and evidence under repository `.tmp/`.

## Regenerating README listings

`../README.org` embeds the packaged personas, traits, and models as `oh roster --format org` output. Each `#+CALL: oh-roster[:eval yes](section="...")` line runs the `oh-roster` block in that file's `Generated listings` section, with an empty `HOME` and assignment root so that only the packaged layer appears. The file-level `#+PROPERTY: header-args :eval no` disables every other block, so executing the whole buffer runs only those calls.

Regenerate after a change to a packaged persona (`../subagents/*.md`), a packaged trait (`../traits/`), `../subagents/config.edn`, or the roster renderer in `cli.clj`. Until then, `bb test` fails in `readme-roster-listings-are-current` with "README.org `<section>` listing is stale". Do not edit a `#+RESULTS:` block by hand. The block writes each result in a `:results:` drawer: org replaces only the first element of an undrawered raw result, so a listing that contains a blank line would otherwise keep its old tail.

In Emacs:

1. Visit `../README.org`.
2. Load the shell backend once in the session: `M-: (require 'ob-shell)`, or add `(shell . t)` to `org-babel-load-languages`.
3. Type `C-c C-v b` (`org-babel-execute-buffer`) and accept each evaluation prompt. To regenerate one listing, type `C-c C-c` on its `#+CALL:` line.
4. Save the buffer.

From a shell, run `bb readme-roster` at the repository root. It runs the same calls in `emacs --batch -Q` and saves the file. It refuses while an Emacs `.#README.org` lock exists, because writing under a visiting buffer can discard unsaved edits.

An agent with an Emacs evaluation tool first checks whether the user's Emacs visits `README.org`. If it does, regenerate in that buffer with `(require 'ob-shell)` and `(let ((org-confirm-babel-evaluate nil)) (org-babel-execute-buffer))`, and leave the save to the user when the buffer had unsaved changes before. Otherwise run `bb readme-roster`. Then run `bb test-clojure herdr-orch.cli-test` to confirm the listings are current.

## Live smoke

Run the live smoke only from the repository root and from a Herdr-managed pane. Confirm that Herdr injected `HERDR_ENV=1`. Then run:

```sh
ORCH_LIVE_SMOKE=1 ORCH_LIVE_SMOKE_MODEL=<model> bb smoke-subagent
```

The `context-modes` path has its own approval gate and limits: read [docs/context-smoke.md](docs/context-smoke.md) before you propose it.

A smoke leg that tests inherited or forwarded context gives the child a task that appears nowhere in the inherited history, and requires an answer that only that context supplies, such as a generated code word.

The live smoke starts an agent. Do not run it in CI. Maintainer rationale and smoke coverage notes are in `../design.org`.

## Fixture identity

A standalone `fake-herdr` probe inherits the delegated shell identity. Set `HERDR_PANE_ID=w:p` to use the fixture parent pane.

A nested probe also needs an anchored `FAKE_PARENT_LABEL`. Use a value such as `worker-1-light`, with the `<HERDR_ORCH_PERSONA>-<index>` prefix.

Unset `HERDR_ORCH_PERSONA` to simulate a root CLI caller. This variable is the depth discriminator. See `docs/contract.md` section Spawn gating.

The following variables do not classify a call as below-root by themselves:

- `HERDR_ORCH_SPAWNS`
- `HERDR_ORCH_TASK`
- `HERDR_ORCH_RESULT`
- `HERDR_ORCH_CHILD`

Clear those variables only when a test requires absent inherited round metadata.

## Test-authoring guardrails

- `call!` and `call-in!` in `cli_test.clj` run `oh` in the test process: `cli/run` under a `call-env` snapshot of the fixture environment, with the `herdr-orch.fixture-cli` transport. This removes one babashka start per call; the git and fake-herdr children stay real processes. A test that states a command's process wiring (exit code, envelope and one effect), or needs a real `oh` process, runs its body through `as-process`, in which the first call of each command (its first two arguments) starts a real `oh` process and later calls run in-process. Each command keeps one such test; the list is in `design/log/2026-12-06-test-suite-runtime/cli-test-triage.md`, section 'Kept wiring test per command'.
- `fake-env` and `fixture-git-repo!` copy a seeded repository that the test process builds once (`seed-repo!`). Do not add per-fixture `git init` or seed commits; extend `seed-kinds` instead.
- Check the exit status before you read a produced file. `call!` returns `{:exit :out :err}` in both modes. A refused spawn can otherwise appear as `FileNotFoundException: .../ledger/.json`.
- Put every expected-hang probe behind a per-call timeout or a stub. Never run an unbounded hang probe inside a test namespace.
- Prove that a verb made no call of a kind by comparing `(count (calls log))` before and after that call. The fixture's call log is cumulative, so the log tail and the whole log also match calls made before the verb under test.
- Break a guard for a negative control in a copy, not in place: extract the repository with `git archive HEAD | tar -x -C <dir>`, copy the changed files, break the guard there, and run `bb test-clojure <ns>/<var>` from that root. Both the in-process calls and the `as-process` launcher then load the copy's `src`, so no tracked file changes.
- Do not use auto-resolved `::keywords` in `cli_test.clj`. Its namespace enables parallel tests. The source parser rejects these keywords and reports the error against `test_runner.clj`. Use a plain keyword. The same parser rejects syntax-quote, so write a helper as a function that takes a thunk, not as a macro.
