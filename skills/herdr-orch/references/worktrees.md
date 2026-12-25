# Worktrees

Read before you isolate a child in a worktree, integrate its result or retire its checkout.

## Isolation

- Use `--worktree <path>` for an existing checkout or `--worktree new` for a managed checkout.
- Managed checkouts are Git-locked and prepare recorded submodules recursively as linked worktrees of shared module repositories before launch.
- Local objects avoid fetching; unavailable content refuses launch.
- Use `oh worktree remove` for guarded deepest-first teardown, not deinit or force.
- Published module tips and branches remain protected after removal; legacy private stores still refuse.
- See [../scripts/docs/contract.md#Explicit teardown](../scripts/docs/contract.md#explicit-teardown).
- `oh worktree list --all --format json` lists every managed checkout under the assignment root with its state, without a caller session, for sidebars and housekeeping.
- A second concurrent write-enabled child gets a managed checkout unless `--worktree` names one; pass `--worktree <repo-root>` when siblings share a tree.
- Automatic isolation does not make overlapping edits compose safely.
- Keep sibling edit sets disjoint, name unavoidable overlap, and re-measure the combined parent tree after integration.
- Create the branch and worktree that a child must deliver on before the spawn and name it with `--worktree <path>`, or use `--worktree new`, which creates both at launch.
- Never ask a child to switch the branch of its worktree: the ledger records the launch branch, and a later publication is refused (`recorded worktree branch does not match the checkout's attached branch`).
- `oh` refuses a detached-HEAD worktree (`git symbolic-ref --quiet --short HEAD failed`) and a linked worktree that a live round still references (`worktree target refused: a live round still references the checkout`), so run one live round per linked worktree.
- The `--worktree <repo-root>` sharing override is not refused.
- Managed worktrees share repository-local Git config; see [workflow-recipes.md#Guard shared repository config and the devShell](workflow-recipes.md#guard-shared-repository-config-and-the-devshell).

## Integration

- Treat a worktree publication's `CHECKPOINT` as the child's branch tip at that gate.
- Owned modules checkpoint deepest-first before their containing gitlinks; `CHECKPOINT` stays the superproject tip.
- Inspect recursive reconciliation, resolve remaining dirt, and integrate explicitly.
- Module result integration is judged from parent gitlinks, not module main branches.
- Retained refs are local protection, not remote publication.
- `oh` never merges, rebases or pushes.
- Read `reconciliation.integration` (`empty`, `ancestor`, `content` or `absent` against your `HEAD`); after integration, `oh worktree remove <full-task-uuid> --branch` removes the checkout and deletes its branch, and unreferenced module branches, only when the work is in `HEAD`.
- See [../scripts/README.md#Retire an integrated branch](../scripts/README.md#retire-an-integrated-branch).
