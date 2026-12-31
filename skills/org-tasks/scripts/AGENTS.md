# Agent guide: developing `ot`

Rules and workflows for agents modifying the `ot` codebase. For *using* `ot` against a project's task memory, load the [`org-tasks` skill](../SKILL.md) instead. Architecture and namespace map: [`docs/DESIGN.org`](docs/DESIGN.org). Doc ownership: [README.md#Documentation map](README.md#documentation-map).

## Invariants (verify before committing)

- **Contract-bound machine output.** Every key, field, and value in `--format json|edn` output is contract: [`docs/contract.md`](docs/contract.md). Behaviour changes require a contract update in the same change; silent envelope drift is a P1 regression (it has happened -- mutation-command envelopes are now golden-tested).
- **Compatibility policy.** Keep backward compatibility when you read or update existing `TASKS.org` and imported Org files. The skill, the `ot` CLI, the pi integrations and the JSON/EDN envelopes are one repository-internal surface: they can change together when code, documentation and tests change in the same repository change. `org-tasks/v1` is not an external compatibility promise.
- **Round-trip fidelity.** `test/fixtures/round-trip/` must survive parse→serialize byte-identically. Do not "clean up" serializer output.
- **`serialize-tasks-preserving-file` normalises supplied roots.** It re-emits every supplied root task in serialized form, normalising intra-subtree blank lines -- which is why `nested-subtree.org` is excluded from the `fixture-round-trip` byte-identity set. Changes that relocate or rewrite org structure must be validated against a canonical-spacing fixture (blank separators between siblings *and* between top-level tasks), never a compact one. When validating an append-semantics operation round-trips, derive the witness from current file state (the actual last child / last task in the section) and state the append semantics in the assertion, so a failure can only mean a regression.
- **`ot doctor` output is order-stable.** Finding order and wording are golden-tested; new checks append to the ordered check vector in `doctor.clj`.
- **bb-compatible only.** No JVM-only dependencies. Everything runs under Babashka. New deps go in the repo-root `bb.edn` *and* the `scripts/ot` wrapper fallback `-Sdeps` (bb.edn is the source of truth).
- **Shared colour palette.** All colours derive from `styling/palette-256` (bling codes pinned by test; TUI builds charm colours from the same map). Never hardcode ANSI codes elsewhere.
- **Canonical cycle orders** (status, priority) live in `lifecycle.clj`. UIs (TUI, pi overlay) pass only a direction.
- **Path resolution is sandboxed.** All import/link target resolution goes through `org-tasks.links` → `paths.clj`. Do not re-derive base-dir selection at call sites; do not modify `paths.clj` semantics.

For agent-facing CLI design or review, read [CLI design guidance](../../skill-creator/references/cli-design.md). It links the unchanged AXI reference and states local JSON, channel and workflow exceptions.

## Workflows

- **Command-result changes**: Before changing a command-result shape, inventory LSP references and CLI consumers. Update and test both in-process and external callers together.
- **Run `bb run ot` from the repo root.** `bb test` from either skill's `scripts/` directory delegates to the repository-root test task. To exercise `ot` against a scratch project, prefer `ot --root <dir>` over `cd`-ing into it.
- **Adding a command**: handler in the right `commands/*` family namespace → entry in `commands/registry.clj` (spec, `:args->opts`, `:summary`, optional `:tui-key`) → contract section in `docs/contract.md` → family test in `test/org_tasks/commands/`. Dispatch, `ot --help`, per-command `--help`, `dispatch-coerce`, and TUI exposure are all derived from the registry -- no other wiring.
- **Adding an option**: extend the command's spec in the registry. Coercion and help are derived. Enum options use the `enum-opt` helper.
- **Tree traversal**: use `org-tasks.tree` (children + import-children). `insert` intentionally walks parsed-file children only (`{:imports? false}`).
- **File writes**: use `loader/atomic-write` / `loader/safe-slurp`.
- **TUI changes**: view/glue in `tui.clj`, state/bridge in `tui/tasks.clj`, nexus actions in `tui/dispatch.clj` (charm-free). The tree, prompt, board-card and key-table code in `browser.cljc` also runs in the Herdr app, compiled by Squint: after a change of it, run `bb scripts/herdr-app-build.bb` and `bb scripts/test-herdr-app.bb` in the repository root. Pane geometry rules (`stacked-layout?`, `tree-pane-height`) are shared between rendering and scroll math -- change them together. In the key map, a charm.clj 0.2.126 key name matches only the unmodified key; name the modifiers to match a modified key (`shift+left`). The board has no cursor of its own: it uses the list cursor, kept on a top-level task.
- **Parity**: user-visible mutations should stay available in both the TUI and the pi overlay (`pi/extensions/tasks/`), each dispatching through the same `ot` command. Ownership split: [`docs/boundary.md`](docs/boundary.md). Exception: `ot record session` is agent-only. The standalone TUI has no Pi session, and agents add their session as they work; the overlay instead passes its session to `ot record create` (decided 2026-12-06 in [`design/log/2026-12-06-session-recall-refinements.org`](../../../design/log/2026-12-06-session-recall-refinements.org)).
- **Skill docs**: user-visible CLI/TUI changes must update [`../references/ot-cli.md`](../references/ot-cli.md) (and [`../SKILL.md`](../SKILL.md) when workflows change) in the same change -- `ot doctor`'s spec check only warns when a record declares the path.
