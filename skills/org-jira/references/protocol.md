# Jira protocol details

Reference material for the `org-jira` skill. Load when you need exact regexes, file-format edge cases, or cloudId / token-filter rules.

## File-format conventions

### Issue keys

Jira keys are stored as typed org links in the generic `:LINKED_ISSUES:` drawer property defined by the `tasks` extension:

```org
#+LINK: jira https://your-org.atlassian.net/browse/%s

* TODO Refactor stim driver
:PROPERTIES:
:CUSTOM_ID: 01234567-89ab-4def-8123-456789abcdef
:LINKED_ISSUES: [[jira:MBFW-123]] [[jira:MBE-45]]
:END:
```

- The `jira:` prefix resolves through the file's `#+LINK: jira <base>/browse/%s` declaration (usually inherited from `TASKS.setup.org`). Without that declaration `[[jira:KEY]]` tokens parse but cannot be opened or rendered as badges. The `tasks` extension surfaces a hard error, so it catches the missing declaration early.
- Link-target key validation regex: `^[A-Z][A-Z0-9_]+-\d+$`.
- Org-link tokens are whitespace-separated. `:LINKED_ISSUES:` is multi-valued.
- A single task may link to many issues; mixing Jira typed links with raw URL org-link tokens (e.g. `[[https://github.com/.../issues/42][gh#42]]`) in the same drawer line is supported. Typed `[[jira:KEY]]` keeps the issue key portable across checkouts.
- Bare `PROJ-NNN` tokens are not part of the protocol (one-time migration sweep complete).
- The property is created on first link only -- never auto-backfilled on existing tasks (mirrors `:STARTED:` behaviour).

### File-level keywords

`TASKS.setup.org` (overridable in `TASKS.local.org`):

```org
#+LINK: jira https://your-org.atlassian.net/browse/%s
#+JIRA_CLOUDID: 00000000-0000-4000-8000-000000000000
#+JIRA_PROJECT: MBFW
```

| Keyword            | Owner   | Purpose                                                    |
| ------------------ | ------- | ---------------------------------------------------------- |
| `#+LINK: jira`     | `tasks` | Org link abbreviation for badges, `J` open, raw-URL filtering, base URL derivation. |
| `#+JIRA_CLOUDID`   | `jira`  | MCP routing -- skips `getAccessibleAtlassianResources`.     |
| `#+JIRA_PROJECT`   | `jira`  | Default project for `/jira create`; short-key disambiguation. |

`TASKS.local.org` overrides any of these (last-write-wins, mirroring `#+SELECTED:`).

### Trust boundary

`#+LINK:` and `#+JIRA_*` keywords are project-local trusted configuration. Values from `TASKS.local.org` are part of the user's checkout-local trust boundary, not untrusted remote input. Non-HTTPS issue URL bases are allowed; opener implementations must pass URLs as arguments rather than shell-interpolated command strings.

## Identifying Jira tokens within `:LINKED_ISSUES:`

`/jira *` commands that need Jira-shaped tokens only apply this filter:

1. **Typed Jira link** `[[jira:KEY]]`, where `KEY` matches `/^[A-Z][A-Z0-9_]+-\d+$/` → Jira key.
2. **Raw org-link token** `[[url][label]]` whose target host matches the base URL derived from `#+LINK: jira .../browse/%s` → Jira key.

Jira workflows silently ignore tokens that match neither -- a task that carries `[[jira:MBFW-123]] [[https://github.com/foo/bar/issues/42][gh#42]]` exposes only `MBFW-123` to a Jira workflow such as auto-transition.

## cloudId resolution

Prefer `#+JIRA_CLOUDID` from the file. If absent:

1. Call `getAccessibleAtlassianResources` (pi: `mcp__atlassian__getAccessibleAtlassianResources`).
2. Read `data.resources[]` and pick the resource whose `url` field equals the base URL derived from `#+LINK: jira .../browse/%s`. The same site can be listed more than once (once per scope set), so de-duplicate by `cloudId`.
3. Without a `#+LINK: jira` base URL, use the only distinct `cloudId`; with several, ask the user to set `#+JIRA_CLOUDID`.
4. Use that `cloudId` for subsequent calls.

## Requirements exploration

Requirements exploration uses the same site resolution above. The [exploration reference](atlassian-exploration.md#portable-procedure) owns conditional graph discovery, source reads, call budgets and failure handling. It does not change Jira-token selection or create new task/graph links.

## Auto-transition mapping

When mirroring a local status change on Jira (manually after `ot status`, or from the pi `tasks:status-changed` event):

1. List the transitions with `listJiraIssueTransitions`. It is not a Primary tool in Atlassian MCP v2, so call it through `executeRead` with `{name: "listJiraIssueTransitions", cloudId, inputs: {issueIdOrKey}}` (pi: `mcp__atlassian__executeRead`). See [../SKILL.md#Deferred operations](../SKILL.md#deferred-operations).
2. Match by name, case-insensitive, trying the names in order:
   - `STARTED` to "Start Progress", then "In Progress".
   - `DONE` to "Done", then "Closed", then "Resolved".
3. If no match, surface a chooser instead of guessing, and do nothing for that key.

LOGBOOK is durable audit history; live status changes are the trigger for Jira writes. Do not replay historical `:LOGBOOK:` entries as queued Jira transitions.

## Clone outcomes

`ot create ... --linked-issue "[[jira:KEY]]"` writes the local task (see the Clone workflow in `SKILL.md`). Its error codes:

- `duplicate-linked-issue` -- the same `:LINKED_ISSUES:` token already appears in `TASKS.org` / `TASKS.local.org` / their imports. Cite the existing task and refuse to re-clone.
- `section-not-found` -- ask whether to retry with `--allow-create-section` or correct the section name.
- any other code -- surface the message verbatim.

The pi `jira_clone` tool reports the same outcomes as `status` values: `inserted`, `duplicate` (with `existingId`), `section_not_found`, `error`.
