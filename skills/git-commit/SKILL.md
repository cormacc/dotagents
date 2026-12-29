---
name: git-commit
description: "Write conventional commit messages from staged diffs, and MR/PR descriptions. Use to commit, draft or prepare a commit message, or describe a merge or pull request."
---

# Git Commit Message Writer

Format: `<type>[(scope)][!]: <description>` followed by an optional body and footers. Conventional Commits spec applies; assume the model knows it. The notes below are the project-specific bits worth restating.

## Workflow

1. Inspect the worktree:
   ```bash
   git status --short
   git diff --staged    # prefer staged when present
   git diff HEAD        # otherwise all tracked
   ```
   `git diff HEAD` does *not* include untracked files; check `git status` for them.

   If a requested standalone commit depends on other uncommitted work, surface the dependency and propose dependency-ordered commits instead; verify each intermediate tree (e.g. run the test suite) before committing it.

   Reconcile `git status` against the change's expected file set and stage those paths explicitly. A worktree shared with subagents, other agent sessions, or the user may hold unrelated edits; never `git add -A`/`.` there, and surface anything foreign you deliberately left unstaged. Omit a path already staged as a deletion: it no longer exists in the worktree, and `git add` validates every pathspec first, so one stale path stages nothing.

   To stage only part of a file without interaction, write the wanted content to a file under `.tmp/` and stage that: `git update-index --cacheinfo <mode>,$(git hash-object -w --path=<path> <tmp-file>),<path>`, where `--path` applies the clean filters, with `<mode>` from `git ls-files -s <path>`. Do not hand-edit a patch for `git apply --cached`.

   When you split work into several commits, or rewrite existing commits, first record the end state in a backup ref. For committed work, use `git branch backup/<name>`. For uncommitted work, stage only the task's paths, then run `git update-ref refs/backup/<name> $(git commit-tree $(git write-tree) -p HEAD -m backup)`. Build each partial commit with the `update-index` recipe, not with `git stash` and `pop`, which can conflict, or `git checkout <sha> -- .`, which keeps files that `<sha>` deleted. You are finished only when `git diff <backup-ref> HEAD` shows nothing except an intended change. Then delete the ref.

2. Pick the type:
   - `feat` -- new functionality
   - `fix` -- bug fix
   - `docs`, `style`, `refactor`, `test`, `chore`, `perf`, `ci`, `build`, `revert`
   - Breaking: append `!` before the colon or add a `BREAKING CHANGE:` footer.

3. Pick a scope (optional noun for the area touched), then write the subject:
   - Match the project's capitalisation after the colon. Aim for 50 characters or fewer.
   - Imperative mood ("add", not "added"), no trailing period, ≤72 chars.

4. **Body -- only what's needed.** What's changed and why. Prompt the user for the *why* if it's not evident from the diff. Refer to associated design change-records rather than restating their content.

   Always include a body for a breaking change, a security fix, a data migration, or a revert, even when the subject seems sufficient.

   Wrap the body at 72 characters. Use `-` for bullets. Put issue references (`Closes #42`, `Refs #17`) at the end.

   Do **not** include:
   - Test run details / output
   - Abandoned approaches or failed experiments
   - Co-author / generation attribution footers unless the user asks
   - Narration of the diff: "This commit does X", "I", "we", "now", "currently", or a file name that the scope already gives. The diff shows *what* changed; the body says *why*.

5. Show the proposed message to the user and wait for explicit approval before running `git commit`. In a delegated session, do not ask: commit when the assignment grants approval; otherwise leave the change staged and put the draft message in the result.

## Merge request descriptions

The same body rules apply to an MR (or PR) description, except the 72-character wrap: write one line for each paragraph and list item. Reviewers read the individual commits for detail; the description gives only the shape of the change.

- Title: the change in plain words, not a conventional-commit subject.
- Open with one short paragraph: what changed and why. Link the change-record.
- Use a small call tree, diff sketch or diagram only when it explains the change more clearly than the opening paragraph; omit decorative visuals. For a risky change, state whether rollback is practical and which consumers or data it can affect. Keep execution evidence in the linked record rather than copying test output here.
- Name each renamed or removed identifier that callers will meet.
- Then, only if needed, a short list of changes that the commit subjects do not make obvious: changed IDs or API shapes, cross-cutting clean-ups, a regression fixed on the way. One line each, with the reason.
- State a known gap in one sentence and point to its follow-up.
- Do not include test results (the merge gate enforces a passing suite), file or per-function inventories, added/removed ledgers, or detail that one commit already carries.
- Do not state the MR's stacking or retargeting ("Stacked on !N; retarget to `develop` after it merges"). The forge shows the target branch and dependency, and the statement becomes false when the stack changes.
- Do not flag unreviewed translations or other review debt that applies to the whole codebase. A release gate handles it, not the MR.

Show the full draft for approval, as for a commit. The user may post it manually.

## Examples

```
feat(auth): add OAuth2 login with Google

Implements Google OAuth2 flow using the existing session management
system.

Closes #142
```

```
fix(api): handle null response from payment provider
```

```
feat(api)!: change response envelope

BREAKING CHANGE: API responses now wrap payloads in a `data` object.
```

MR description:

```
Dispatch async effect continuations from one interceptor

Async effects used to dispatch their own :then, and some also handled their own :on-error. Both continuations now live in one nexus interceptor: an effect returns its promise, and the interceptor does the rest. Design and decisions: design/log/2026-10-06-async-effect-interceptor.org.

`error-dispatch-interceptor` is renamed `async-effect-interceptor`.

Additional changes
- A datahike connect failure is notified as :datahike.fx/connect, not :datahike/connect.
- The webserial and webbluetooth wrappers return promises instead of taking :on-success/:on-error callbacks, for consistency.
```
