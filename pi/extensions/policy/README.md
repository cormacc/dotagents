# policy

A `tool_call` policy for Pi. It blocks or asks before tool calls that touch paths that an agent should leave alone. It is an accident guard, not a security boundary: Pi's `docs/security.md` places that boundary in OS, container or VM isolation, and a `bash` command can reach any path that the user can reach.

## Default rules

`policy.default.json` beside this README:

- `ssh-dir` (deny) :: any path under `~/.ssh`, for every tool.
- `dotenv` (deny) :: a file named `.env` or `.env.*`, for every tool. `.envrc` is not matched.
- `outside-root` (ask) :: an `edit` or `write` whose target is outside the policy root.

The policy root is the outermost superproject of the working directory's Git repository, else its Git root, else the working directory. A session in a submodule, such as `agents/` in `~/dotfiles`, can therefore write anywhere in the superproject without a prompt.

## User rules

The optional file `policy.json` in Pi's agent directory (`~/.pi/agent/policy.json` by default) has the same shape. A user rule with the `id` of a default rule replaces it, and `"action": "off"` removes it. A file that does not parse, and a rule that is not valid, are ignored with a warning that names the file, so a broken file cannot weaken the defaults.

```json
{ "rules": [
  { "id": "pem", "action": "deny", "names": ["*.pem"], "reason": "Private keys." },
  { "id": "outside-root", "action": "off" }
] }
```

Rule fields: `id`, `action` (`deny`, `ask` or `off`), and at least one of `paths` (a path and everything below it; `~` and `$HOME` expand), `names` (basename globs, `*` only) or `outsideRoot: true`. `tools` limits a rule to the named tools; without it the rule applies to every tool. `reason` is added to the block message.

## Matching

- Tools with a `path` or `file` argument: the argument is resolved against the working directory as in the file tools of pi 1.11.0 and later: a leading `@` is part of the path, and a `file://` URL is decoded. A rule matches the lexical path or its real path, so a symlink into `~/.ssh` is denied, and a symlink from outside into the policy root counts as inside.
- `bash`: each word of the command text, split at whitespace, quotes, redirections, `=` and `,`, is treated as a path, without a leading `@` (`curl -d @file`). This gives false positives (a commit message that names `.env`) and false negatives (a path built at run time). `outsideRoot` rules do not apply to `bash`.
- Calls nested in `codemode` pass through `tool_call` like model-issued calls, so the same rules apply.
- A deny wins over an ask in the same call.

## Ask

An ask shows a dialog with "Allow once", "Allow this directory for the session" and "Deny". It is a deny, with no dialog, in two cases:

- a delegated herdr-orch child (`HERDR_ORCH_TASK`, `HERDR_ORCH_CHILD` or `HERDR_ORCH_RESULT` is set): its TUI has nobody to answer, so the call fails at once with the rule as the reason;
- a session without UI (print and JSON modes).

## Tests

```sh
pi/extensions/policy/test.sh
```

The script type-checks the extension, runs the rule unit tests against a fixture tree (a home directory, a superproject with a submodule, and a directory outside both), and runs Pi RPC and print-mode integration tests with a scripted fake model. A control run without the extension shows that the same calls succeed.

## Compatibility review

Last review: 2026-12-10, against pi 1.8.0.

- Checks: `test.sh`, and `pi --mode rpc` load with empty stderr.
